import { FIREBASE_API_KEY, FIREBASE_DB_URL } from "./config.mjs";

const IN_TRANSIT_MS = 30_000;
const MAX_AGE_MS = 2 * 60 * 1000;
const MEMBER_REFRESH_MS = 20_000;
const TOKEN_REFRESH_MARGIN_MS = 5 * 60 * 1000;

/**
 * Pure SSE parser for Firebase Realtime Database text/event-stream responses.
 * Calls onEvent({ event, data }) for each complete SSE message.
 */
export class SseParser {
  /** @param {(ev: { event: string, data: string }) => void} onEvent */
  constructor(onEvent) {
    this.onEvent = onEvent;
    this.buffer = "";
    this.currentEvent = "message";
    this.dataLines = [];
  }

  /** @param {string} chunk */
  push(chunk) {
    this.buffer += chunk;
    let idx;
    while ((idx = this.buffer.indexOf("\n")) !== -1) {
      let line = this.buffer.slice(0, idx);
      this.buffer = this.buffer.slice(idx + 1);
      if (line.endsWith("\r")) line = line.slice(0, -1);
      this.#handleLine(line);
    }
  }

  #handleLine(line) {
    if (line === "") {
      if (this.dataLines.length > 0) {
        this.onEvent({ event: this.currentEvent, data: this.dataLines.join("\n") });
      }
      this.currentEvent = "message";
      this.dataLines = [];
      return;
    }
    if (line.startsWith(":")) return;
    const colon = line.indexOf(":");
    const field = colon === -1 ? line : line.slice(0, colon);
    let value = colon === -1 ? "" : line.slice(colon + 1);
    if (value.startsWith(" ")) value = value.slice(1);
    if (field === "event") {
      this.currentEvent = value;
    } else if (field === "data") {
      this.dataLines.push(value);
    }
  }
}

/**
 * Direct Firebase Realtime Database relay matching Android's CloudSync.kt and database.rules.json.
 * Uses only REST + SSE (no heavy browser SDK required on Node).
 */
export class FirebaseRelay {
  /**
   * @param {{
   *   dbUrl?: string,
   *   apiKey?: string,
   *   uid: string,
   *   refreshToken: string,
   *   roomId: string,
   *   deviceId: string,
   *   deviceName: string,
   *   onFrame: (frame: Buffer) => void,
   *   onConnected?: () => void,
   *   onPeerOnline?: (peerId: string) => void,
   *   onTokenRotated?: (refreshToken: string) => void,
   *   fetchImpl?: typeof fetch,
   *   clock?: () => number,
   * }} opts
   */
  constructor(opts) {
    this.dbUrl = (opts.dbUrl ?? FIREBASE_DB_URL).replace(/\/+$/, "");
    this.apiKey = opts.apiKey ?? FIREBASE_API_KEY;
    this.uid = opts.uid;
    this.refreshToken = opts.refreshToken;
    this.roomId = opts.roomId;
    this.deviceId = opts.deviceId;
    this.deviceName = opts.deviceName;
    this.onFrame = opts.onFrame;
    this.onConnected = opts.onConnected ?? (() => {});
    this.onPeerOnline = opts.onPeerOnline ?? (() => {});
    this.onTokenRotated = opts.onTokenRotated ?? (() => {});
    this.fetchImpl = opts.fetchImpl ?? globalThis.fetch;
    this.clock = opts.clock ?? (() => Date.now());

    this.idToken = null;
    this.tokenExpiresAt = 0;
    this.running = false;
    this.connected = false;
    /** @type {Set<string>} */
    this.online = new Set();
    /** @type {Map<string, string>} */
    this.members = new Map();
    /** @type {Set<string>} */
    this.seenPushKeys = new Set();

    /** @type {AbortController|null} */
    this.inboxAbort = null;
    /** @type {AbortController|null} */
    this.presenceAbort = null;
    /** @type {Set<ReturnType<typeof setTimeout>>} */
    this.timers = new Set();
    this.memberInterval = null;
    this.tokenRefreshTimer = null;
    this.inboxBackoffMs = 2_000;
    this.presenceBackoffMs = 2_000;
  }

  get isConnected() {
    return this.connected;
  }

  /** @returns {Map<string, string>} */
  getMembers() {
    return new Map(this.members);
  }

  /** @returns {Set<string>} */
  getOnlineIds() {
    return new Set(this.online);
  }

  async start() {
    if (this.running) return;
    this.running = true;
    try {
      await this.refreshIdToken();
      await this.publishPresenceAndMember();
      await this.refreshMembers();
      this.connected = true;
      this.onConnected();
      this.#startInboxStream();
      this.#startPresenceStream();
      this.memberInterval = setInterval(() => {
        if (this.running) {
          this.refreshMembers().catch((err) =>
            console.error(`[firebase] member refresh failed: ${err.message}`),
          );
        }
      }, MEMBER_REFRESH_MS);
      if (typeof this.memberInterval.unref === "function") this.memberInterval.unref();
    } catch (err) {
      this.connected = false;
      console.error(`[firebase] start failed: ${err.message}`);
      this.#schedule(() => {
        if (this.running) {
          this.running = false;
          this.start();
        }
      }, 10_000);
    }
  }

  async stop() {
    this.running = false;
    this.connected = false;
    for (const t of this.timers) clearTimeout(t);
    this.timers.clear();
    if (this.memberInterval) {
      clearInterval(this.memberInterval);
      this.memberInterval = null;
    }
    if (this.tokenRefreshTimer) {
      clearTimeout(this.tokenRefreshTimer);
      this.tokenRefreshTimer = null;
    }
    this.inboxAbort?.abort();
    this.inboxAbort = null;
    this.presenceAbort?.abort();
    this.presenceAbort = null;
    if (this.idToken) {
      try {
        await this.fetchImpl(this.#dbUrl(`presence/${this.uid}/${this.deviceId}`), {
          method: "DELETE",
        });
      } catch {
        // Best-effort presence cleanup
      }
    }
    this.online.clear();
  }

  async refreshIdToken() {
    const body = new URLSearchParams({
      grant_type: "refresh_token",
      refresh_token: this.refreshToken,
    });
    const res = await this.fetchImpl(
      `https://securetoken.googleapis.com/v1/token?key=${encodeURIComponent(this.apiKey)}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: body.toString(),
      },
    );
    if (!res.ok) {
      const text = await res.text().catch(() => "");
      throw new Error(`Firebase token refresh failed (${res.status}): ${text.slice(0, 200)}`);
    }
    const data = await res.json();
    this.idToken = data.id_token;
    const expiresInSec = Number(data.expires_in ?? 3600);
    this.tokenExpiresAt = this.clock() + expiresInSec * 1000;
    if (data.refresh_token && data.refresh_token !== this.refreshToken) {
      this.refreshToken = data.refresh_token;
      this.onTokenRotated(this.refreshToken);
    }
    if (this.tokenRefreshTimer) clearTimeout(this.tokenRefreshTimer);
    if (this.running) {
      const delay = Math.max(60_000, expiresInSec * 1000 - TOKEN_REFRESH_MARGIN_MS);
      this.tokenRefreshTimer = setTimeout(() => {
        if (this.running) {
          this.refreshIdToken().catch((err) =>
            console.error(`[firebase] background token refresh failed: ${err.message}`),
          );
        }
      }, delay);
      if (typeof this.tokenRefreshTimer.unref === "function") this.tokenRefreshTimer.unref();
    }
    return this.idToken;
  }

  async #ensureToken() {
    if (!this.idToken || this.clock() >= this.tokenExpiresAt - 60_000) {
      await this.refreshIdToken();
    }
  }

  async publishPresenceAndMember() {
    await this.#ensureToken();
    await Promise.all([
      this.fetchImpl(this.#dbUrl(`presence/${this.uid}/${this.deviceId}`), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ".sv": "timestamp" }),
      }),
      this.fetchImpl(
        this.#dbUrl(`users/${this.uid}/rooms/${this.roomId}/members/${this.deviceId}`),
        {
          method: "PUT",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ n: this.deviceName, t: { ".sv": "timestamp" } }),
        },
      ),
    ]);
  }

  async refreshMembers() {
    await this.#ensureToken();
    const res = await this.fetchImpl(
      this.#dbUrl(`users/${this.uid}/rooms/${this.roomId}/members`),
    );
    if (!res.ok) return;
    const data = await res.json();
    const next = new Map();
    if (data && typeof data === "object") {
      for (const [id, info] of Object.entries(data)) {
        if (!id) continue;
        next.set(id, typeof info?.n === "string" && info.n ? info.n : "Device");
      }
    }
    this.members = next;
  }

  /**
   * Sends a sealed frame to the specified peer IDs that are currently online on Firebase.
   * Returns array of peer IDs to which the frame was posted.
   * @param {Buffer} sealedFrame
   * @param {Iterable<string>} targetPeerIds
   * @returns {Promise<string[]>}
   */
  async send(sealedFrame, targetPeerIds) {
    if (!this.running || !this.idToken) return [];
    const targets = [];
    for (const id of targetPeerIds) {
      if (id && id !== this.deviceId && this.online.has(id)) {
        targets.push(id);
      }
    }
    if (targets.length === 0) return [];
    await this.#ensureToken();
    const payload = JSON.stringify({
      f: this.deviceId,
      d: sealedFrame.toString("base64"),
      t: { ".sv": "timestamp" },
    });
    const delivered = [];
    await Promise.all(
      targets.map(async (peerId) => {
        const inboxPath = `users/${this.uid}/rooms/${this.roomId}/inbox/${peerId}`;
        try {
          const res = await this.fetchImpl(this.#dbUrl(inboxPath), {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: payload,
          });
          if (!res.ok) return;
          delivered.push(peerId);
          const body = await res.json().catch(() => null);
          const pushKey = body?.name;
          if (typeof pushKey === "string" && pushKey) {
            this.#schedule(() => {
              if (!this.idToken) return;
              this.fetchImpl(this.#dbUrl(`${inboxPath}/${pushKey}`), {
                method: "DELETE",
              }).catch(() => {});
            }, IN_TRANSIT_MS);
          }
        } catch (err) {
          console.error(`[firebase] send to ${peerId} failed: ${err.message}`);
        }
      }),
    );
    return delivered;
  }

  /**
   * Handles a parsed Firebase SSE inbox event (exported for unit tests).
   * @param {string} eventType
   * @param {string} rawData
   */
  handleInboxEvent(eventType, rawData) {
    if (eventType !== "put" && eventType !== "patch") return;
    let payload;
    try {
      payload = JSON.parse(rawData);
    } catch {
      return;
    }
    if (!payload || payload.data === null || payload.data === undefined) return;
    const p = String(payload.path ?? "/");
    if (p === "/") {
      if (typeof payload.data === "object" && !Array.isArray(payload.data)) {
        for (const [key, entry] of Object.entries(payload.data)) {
          this.#processInboxEntry(key, entry);
        }
      }
    } else {
      const key = p.replace(/^\/+/, "").split("/")[0];
      if (key) this.#processInboxEntry(key, payload.data);
    }
  }

  #processInboxEntry(key, entry) {
    if (!key || this.seenPushKeys.has(key)) return;
    this.seenPushKeys.add(key);
    if (this.seenPushKeys.size > 500) {
      const oldest = this.seenPushKeys.values().next().value;
      this.seenPushKeys.delete(oldest);
    }

    // Always delete from Firebase immediately (hand-off only, matching CloudSync.kt).
    this.fetchImpl(
      this.#dbUrl(`users/${this.uid}/rooms/${this.roomId}/inbox/${this.deviceId}/${key}`),
      { method: "DELETE" },
    ).catch(() => {});

    if (!entry || typeof entry !== "object") return;
    const data = entry.d;
    if (typeof data !== "string" || !data) return;
    const sent = Number(entry.t ?? 0);
    if (sent > 0 && this.clock() - sent > MAX_AGE_MS) {
      return;
    }
    try {
      const buf = Buffer.from(data, "base64");
      if (buf.length > 0) this.onFrame(buf);
    } catch {
      // Ignore malformed base64
    }
  }

  /**
   * Handles a parsed Firebase SSE presence event (exported for unit tests).
   * @param {string} eventType
   * @param {string} rawData
   */
  handlePresenceEvent(eventType, rawData) {
    if (eventType !== "put" && eventType !== "patch") return;
    let payload;
    try {
      payload = JSON.parse(rawData);
    } catch {
      return;
    }
    if (!payload) return;
    const p = String(payload.path ?? "/");
    const newlyOnline = [];
    if (p === "/") {
      const prev = this.online;
      const next = new Set();
      if (payload.data && typeof payload.data === "object") {
        for (const [id, val] of Object.entries(payload.data)) {
          if (val !== null && val !== undefined) {
            next.add(id);
            if (!prev.has(id) && id !== this.deviceId) newlyOnline.push(id);
          }
        }
      }
      this.online = next;
    } else {
      const id = p.replace(/^\/+/, "").split("/")[0];
      if (!id) return;
      if (payload.data === null || payload.data === undefined) {
        this.online.delete(id);
      } else {
        const wasOnline = this.online.has(id);
        this.online.add(id);
        if (!wasOnline && id !== this.deviceId) newlyOnline.push(id);
      }
    }
    for (const id of newlyOnline) {
      this.onPeerOnline(id);
    }
  }

  #startInboxStream() {
    this.#runSseLoop({
      name: "inbox",
      getPath: () => `users/${this.uid}/rooms/${this.roomId}/inbox/${this.deviceId}`,
      setAbort: (c) => {
        this.inboxAbort = c;
      },
      onEvent: (ev, data) => this.handleInboxEvent(ev, data),
      getBackoff: () => this.inboxBackoffMs,
      setBackoff: (ms) => {
        this.inboxBackoffMs = ms;
      },
    });
  }

  #startPresenceStream() {
    this.#runSseLoop({
      name: "presence",
      getPath: () => `presence/${this.uid}`,
      setAbort: (c) => {
        this.presenceAbort = c;
      },
      onEvent: (ev, data) => this.handlePresenceEvent(ev, data),
      getBackoff: () => this.presenceBackoffMs,
      setBackoff: (ms) => {
        this.presenceBackoffMs = ms;
      },
    });
  }

  async #runSseLoop(cfg) {
    while (this.running) {
      const controller = new AbortController();
      cfg.setAbort(controller);
      try {
        await this.#ensureToken();
        const res = await this.fetchImpl(this.#dbUrl(cfg.getPath()), {
          headers: { Accept: "text/event-stream" },
          signal: controller.signal,
        });
        if (res.status === 401 || res.status === 403) {
          this.connected = false;
          await this.refreshIdToken();
          continue;
        }
        if (!res.ok || !res.body) {
          throw new Error(`SSE ${cfg.name} HTTP ${res.status}`);
        }
        cfg.setBackoff(2_000);
        this.connected = true;

        let authRevoked = false;
        const parser = new SseParser(({ event, data }) => {
          if (event === "auth_revoked") {
            authRevoked = true;
            controller.abort();
            return;
          }
          if (event === "cancel") {
            controller.abort();
            return;
          }
          cfg.onEvent(event, data);
        });

        const reader = res.body.getReader();
        const decoder = new TextDecoder("utf-8");
        while (this.running && !authRevoked) {
          const { done, value } = await reader.read();
          if (done) break;
          parser.push(decoder.decode(value, { stream: true }));
        }
        if (authRevoked && this.running) {
          await this.refreshIdToken();
        }
      } catch (err) {
        if (!this.running) return;
        const delay = cfg.getBackoff();
        cfg.setBackoff(Math.min(delay * 2, 30_000));
        if (err?.name !== "AbortError") {
          console.error(`[firebase] ${cfg.name} stream reconnecting in ${delay}ms: ${err.message}`);
        }
        await new Promise((resolve) => this.#schedule(resolve, delay));
      }
    }
  }

  #dbUrl(dbPath) {
    const auth = this.idToken ? `?auth=${encodeURIComponent(this.idToken)}` : "";
    return `${this.dbUrl}/${dbPath}.json${auth}`;
  }

  #schedule(fn, ms) {
    const t = setTimeout(() => {
      this.timers.delete(t);
      fn();
    }, ms);
    if (typeof t.unref === "function") t.unref();
    this.timers.add(t);
    return t;
  }
}
