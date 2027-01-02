import crypto from "node:crypto";
import net from "node:net";
import { Bonjour } from "bonjour-service";
import { BesCrypto, TcpFrameDecoder, encodeTcpFrame } from "./crypto.mjs";
import { FirebaseRelay } from "./firebase-relay.mjs";

const SERVICE_TYPE = "notifsync";
const MAX_CLOCK_SKEW_MS = 10 * 60 * 1000;
const EXPIRY_SWEEP_MS = 15_000;
const ALLOWED_INBOUND_TYPES = new Set(["hello", "apps", "approvalAns", "approvalCancel"]);

/**
 * Minimal, approval-only Better Ecosystem Services peer engine.
 * Supports LAN TCP (with mDNS _notifsync._tcp discovery) and Firebase RTDB relay,
 * all end-to-end encrypted with AES-256-GCM using the pairing code.
 */
export class BesPeer {
  /**
   * @param {{
   *   config: object,
   *   store: import("./approval-store.mjs").ApprovalStore,
   *   saveConfig?: (cfg: object) => void,
   *   saveStore?: () => void,
   *   disableMdns?: boolean,
   *   relayFactory?: (opts: object) => object,
   *   clock?: () => number,
   * }} opts
   */
  constructor(opts) {
    this.config = opts.config;
    this.store = opts.store;
    this.saveConfig = opts.saveConfig ?? (() => {});
    this.saveStore = opts.saveStore ?? (() => {});
    this.disableMdns = Boolean(opts.disableMdns);
    this.relayFactory = opts.relayFactory ?? ((o) => new FirebaseRelay(o));
    this.clock = opts.clock ?? (() => Date.now());

    this.crypto = this.config.pairingSecret ? new BesCrypto(this.config.pairingSecret) : null;
    this.myId = this.config.deviceId;
    this.myName = this.config.deviceName;
    this.peers = { ...(this.config.peers ?? {}) };
    /** @type {Map<string, { host: string|null, port: number, lanSeen: number, cloudSeen: number }>} */
    this.links = new Map();
    /** @type {Map<string, true>} */
    this.seenMessageIds = new Map();

    /** @type {net.Server|null} */
    this.server = null;
    this.port = 0;
    /** @type {Bonjour|null} */
    this.bonjour = null;
    this.browser = null;
    this.publishedService = null;
    /** @type {FirebaseRelay|null} */
    this.relay = null;
    this.expiryTimer = null;
    this.running = false;
  }

  get isPaired() {
    return this.crypto !== null;
  }

  get myServiceName() {
    return this.crypto ? `ns-${this.crypto.groupId}-${this.myId.slice(0, 8)}` : "";
  }

  async start() {
    if (this.running) return;
    if (!this.crypto) {
      console.error("[peer] not paired yet; run `npm.cmd run setup` to configure pairing code");
      return;
    }
    this.running = true;

    // 1. Start local TCP listener on an ephemeral port
    this.server = net.createServer((socket) => this.#handleSocket(socket));
    await new Promise((resolve, reject) => {
      this.server.once("error", reject);
      this.server.listen(0, () => {
        const addr = this.server.address();
        this.port = typeof addr === "object" && addr ? addr.port : 0;
        resolve();
      });
    });

    // 2. Start mDNS advertise & browse (_notifsync._tcp)
    if (!this.disableMdns) {
      this.#startMdns();
    }

    // 3. Start Firebase relay if configured
    if (this.config.firebase?.refreshToken && this.config.firebase?.uid) {
      this.relay = this.relayFactory({
        uid: this.config.firebase.uid,
        refreshToken: this.config.firebase.refreshToken,
        roomId: this.crypto.roomId,
        deviceId: this.myId,
        deviceName: this.myName,
        onFrame: (frame) => this.#onRelayFrame(frame),
        onConnected: () => {
          this.sendHello(false).catch(() => {});
        },
        onPeerOnline: (peerId) => {
          this.#sendHelloAndApps(peerId).catch(() => {});
        },
        onTokenRotated: (newToken) => {
          this.config.firebase = { ...this.config.firebase, refreshToken: newToken };
          this.saveConfig(this.config);
        },
      });
      await this.relay.start();
    }

    // 4. Periodic expiry sweep so waiters unblock promptly even without new messages
    this.expiryTimer = setInterval(() => {
      const expired = this.store.expireOverdue();
      if (expired.length > 0) this.saveStore();
    }, EXPIRY_SWEEP_MS);
    if (typeof this.expiryTimer.unref === "function") this.expiryTimer.unref();
  }

  async stop() {
    this.running = false;
    if (this.expiryTimer) {
      clearInterval(this.expiryTimer);
      this.expiryTimer = null;
    }
    try {
      this.browser?.stop?.();
    } catch {}
    try {
      this.publishedService?.stop?.();
    } catch {}
    try {
      this.bonjour?.destroy?.();
    } catch {}
    this.browser = null;
    this.publishedService = null;
    this.bonjour = null;

    if (this.relay) {
      await this.relay.stop();
      this.relay = null;
    }
    if (this.server) {
      await new Promise((resolve) => this.server.close(() => resolve()));
      this.server = null;
      this.port = 0;
    }
  }

  #startMdns() {
    try {
      const bonjour = new Bonjour();
      this.bonjour = bonjour;
      const prefix = `ns-${this.crypto.groupId}-`;
      const selfName = this.myServiceName;

      this.publishedService = bonjour.publish({
        name: selfName,
        type: SERVICE_TYPE,
        protocol: "tcp",
        port: this.port,
      });

      this.browser = bonjour.find({ type: SERVICE_TYPE, protocol: "tcp" }, (service) => {
        const name = service?.name ?? "";
        if (!name.startsWith(prefix) || name.startsWith(selfName)) return;
        const addrs = Array.isArray(service.addresses) ? service.addresses : [];
        const host =
          addrs.find((a) => net.isIPv4(a) && !a.startsWith("127.")) ??
          addrs.find((a) => net.isIPv4(a)) ??
          addrs[0] ??
          service.host;
        if (!host || !service.port) return;
        this.#helloAt(host, service.port).catch(() => {});
      });
    } catch (err) {
      console.error(`[mdns] failed to start: ${err.message}`);
    }
  }

  #handleSocket(socket) {
    socket.setTimeout(15_000);
    const decoder = new TcpFrameDecoder();
    const remoteHost = socket.remoteAddress?.replace(/^::ffff:/, "") ?? null;

    socket.on("data", (chunk) => {
      let frames;
      try {
        frames = decoder.push(chunk);
      } catch {
        socket.destroy();
        return;
      }
      for (const frame of frames) {
        if (!this.crypto) return;
        const plain = this.crypto.open(frame);
        if (!plain) {
          console.error(`[lan] dropped frame from ${remoteHost}: bad key`);
          socket.destroy();
          return;
        }
        let msg;
        try {
          msg = JSON.parse(plain.toString("utf8"));
        } catch {
          return;
        }
        this.handleMessage(msg, remoteHost);
      }
    });
    socket.on("timeout", () => socket.destroy());
    socket.on("error", () => socket.destroy());
  }

  #onRelayFrame(frame) {
    if (!this.crypto) return;
    const plain = this.crypto.open(frame);
    if (!plain) {
      console.error("[firebase] dropped relayed frame: bad key");
      return;
    }
    let msg;
    try {
      msg = JSON.parse(plain.toString("utf8"));
    } catch {
      return;
    }
    this.handleMessage(msg, null);
  }

  #stamp(payload, to = null) {
    const stamped = {
      ...payload,
      from: this.myId,
      name: this.myName,
      port: this.port,
      ts: this.clock(),
      id: crypto.randomUUID(),
    };
    if (to) stamped.to = to;
    if (stamped.t === "apps") {
      stamped.installed = [];
      stamped.allowed = [];
      stamped.off = Object.values(this.peers)
        .filter((p) => p.enabled === false)
        .map((p) => p.id);
      stamped.pc = true;
      stamped.tablet = false;
      stamped.account = this.config.firebase?.email ?? null;
    }
    return stamped;
  }

  #writeTcp(host, port, frame) {
    return new Promise((resolve, reject) => {
      const socket = net.createConnection({ host, port });
      const packet = encodeTcpFrame(frame);
      const timer = setTimeout(() => {
        socket.destroy();
        reject(new Error("TCP write timeout"));
      }, 6_000);
      if (typeof timer.unref === "function") timer.unref();

      socket.once("error", (err) => {
        clearTimeout(timer);
        reject(err);
      });
      socket.once("connect", () => {
        socket.end(packet, () => {
          clearTimeout(timer);
          resolve();
        });
      });
    });
  }

  async #helloAt(host, port, reply = false) {
    if (!this.crypto) return;
    const frame = this.crypto.seal(JSON.stringify(this.#stamp({ t: "hello", reply }, null)));
    try {
      await this.#writeTcp(host, port, frame);
    } catch {
      // Ignore unreachable peer
    }
  }

  async sendHello(reply = false, to = null) {
    if (to) {
      await this.sendToPeer(to, { t: "hello", reply });
    } else {
      await this.sendToAll({ t: "hello", reply });
    }
  }

  async #sendApps(to = null) {
    if (to) {
      await this.sendToPeer(to, { t: "apps" });
    } else {
      await this.sendToAll({ t: "apps" });
    }
  }

  async #sendHelloAndApps(peerId) {
    await this.sendToPeer(peerId, { t: "hello", reply: false });
    await this.sendToPeer(peerId, { t: "apps" });
  }

  /**
   * Sends a message to a specific peer (LAN TCP first, Firebase relay fallback).
   * Returns true if delivered over LAN or Firebase.
   */
  async sendToPeer(peerId, payload) {
    if (!this.crypto || !peerId || peerId === this.myId) return false;
    const msg = this.#stamp(payload, peerId);
    const frame = this.crypto.seal(JSON.stringify(msg));

    const link = this.links.get(peerId);
    if (link?.host && link.port > 0) {
      try {
        await this.#writeTcp(link.host, link.port, frame);
        return true;
      } catch {
        this.links.set(peerId, { ...link, host: null });
      }
    }
    if (this.relay) {
      const delivered = await this.relay.send(frame, [peerId]);
      return delivered.includes(peerId);
    }
    return false;
  }

  /**
   * Sends a message to all active known peers (plus online relay members for control frames).
   * Returns array of peer IDs reached.
   */
  async sendToAll(payload) {
    if (!this.crypto) return [];
    const type = payload.t;
    const isControl = type === "hello" || type === "apps";
    const candidates = new Set([
      ...Object.keys(this.peers),
      ...this.links.keys(),
      ...(this.relay ? this.relay.getMembers().keys() : []),
      ...(this.relay ? this.relay.getOnlineIds() : []),
    ]);
    candidates.delete(this.myId);

    const targets = [];
    for (const id of candidates) {
      const p = this.peers[id];
      const active = p ? p.enabled !== false && !p.blocksUs : true;
      if (isControl || active) targets.push(id);
    }
    if (targets.length === 0) return [];

    const msg = this.#stamp(payload, null);
    const frame = this.crypto.seal(JSON.stringify(msg));
    const reached = [];
    const viaRelay = [];

    for (const id of targets) {
      const link = this.links.get(id);
      if (link?.host && link.port > 0) {
        try {
          await this.#writeTcp(link.host, link.port, frame);
          reached.push(id);
          continue;
        } catch {
          this.links.set(id, { ...link, host: null });
        }
      }
      viaRelay.push(id);
    }

    if (viaRelay.length > 0 && this.relay) {
      const relayed = await this.relay.send(frame, viaRelay);
      reached.push(...relayed);
    }
    return reached;
  }

  /**
   * Sends an approval request to all active paired devices.
   * Sends hello/apps first to any online peers so Android registers the PC before approvalReq.
   */
  async sendApprovalRequest(record) {
    if (!this.crypto) return [];
    const payload = {
      t: "approvalReq",
      reqId: record.id,
      title: record.title,
      text: record.text,
      createdAt: record.createdAt,
      expiresAt: record.expiresAt,
    };
    const onlineIds = new Set([
      ...Array.from(this.links.entries())
        .filter(([, l]) => l.host)
        .map(([id]) => id),
      ...(this.relay ? this.relay.getOnlineIds() : []),
    ]);
    onlineIds.delete(this.myId);

    // Ensure freshly discovered peers know this PC before receiving approvalReq
    for (const id of onlineIds) {
      if (!this.peers[id]) {
        await this.#sendHelloAndApps(id);
      }
    }
    return this.sendToAll(payload);
  }

  /**
   * Processes a decrypted inbound BES JSON message.
   * Strictly ignores all non-approval message types (post, sync, media, etc.).
   * @param {object} msg
   * @param {string|null} fromHost null when received via Firebase relay
   */
  handleMessage(msg, fromHost) {
    if (!msg || typeof msg !== "object") return;
    const senderId = String(msg.from ?? "");
    if (!senderId || senderId === this.myId) return;
    const to = msg.to ? String(msg.to) : "";
    if (to && to !== this.myId) return;

    const now = this.clock();
    const ts = Number(msg.ts ?? 0);
    if (!Number.isFinite(ts) || Math.abs(now - ts) > MAX_CLOCK_SKEW_MS) {
      return;
    }

    const msgId = String(msg.id ?? "");
    if (msgId) {
      if (this.seenMessageIds.has(msgId)) return;
      this.seenMessageIds.set(msgId, true);
      if (this.seenMessageIds.size > 500) {
        const oldest = this.seenMessageIds.keys().next().value;
        this.seenMessageIds.delete(oldest);
      }
    }

    const t = String(msg.t ?? "");
    if (!ALLOWED_INBOUND_TYPES.has(t)) return;

    const known = this.peers[senderId];
    // Never auto-register an unknown/unpaired peer from an approvalAns frame.
    if (!known && t === "approvalAns") {
      console.error(`[peer] dropped approvalAns from unknown/unpaired peer ${senderId}`);
      return;
    }

    const via = fromHost ? "lan" : "internet";
    const name = String(msg.name ?? "Device");
    const prevLink = this.links.get(senderId) ?? { host: null, port: 0, lanSeen: 0, cloudSeen: 0 };
    this.links.set(
      senderId,
      fromHost
        ? { ...prevLink, host: fromHost, port: Number(msg.port ?? 0), lanSeen: now }
        : { ...prevLink, cloudSeen: now },
    );

    if (!known || known.name !== name || now - (known.lastSeen ?? 0) > 60_000) {
      this.peers[senderId] = {
        id: senderId,
        name,
        enabled: known?.enabled ?? true,
        blocksUs: known?.blocksUs ?? false,
        tablet: known?.tablet ?? false,
        pc: known?.pc ?? false,
        account: known?.account ?? null,
        lastSeen: now,
      };
      this.config.peers = { ...this.peers };
      this.saveConfig(this.config);
    }

    if (t === "hello") {
      if (!msg.reply) {
        this.sendHello(true, senderId).catch(() => {});
      }
      this.#sendApps(senderId).catch(() => {});
      // Re-deliver any still-pending, non-expired approval requests on reconnect
      for (const rec of this.store.pendingRequestsForDelivery()) {
        this.sendToPeer(senderId, {
          t: "approvalReq",
          reqId: rec.id,
          title: rec.title,
          text: rec.text,
          createdAt: rec.createdAt,
          expiresAt: rec.expiresAt,
        }).catch(() => {});
      }
      return;
    }

    if (t === "apps") {
      const off = Array.isArray(msg.off) ? msg.off.map(String) : [];
      const blocksUs = off.includes(this.myId);
      const cur = this.peers[senderId];
      this.peers[senderId] = {
        ...cur,
        blocksUs,
        tablet: Boolean(msg.tablet),
        pc: Boolean(msg.pc),
        account: typeof msg.account === "string" && msg.account ? msg.account : cur?.account ?? null,
      };
      this.config.peers = { ...this.peers };
      this.saveConfig(this.config);
      return;
    }

    if (t === "approvalAns") {
      const reqId = String(msg.reqId ?? "").trim();
      const decision = String(msg.decision ?? "").toLowerCase();
      if (!reqId) return;

      const trustedPeerIds = new Set(
        Object.values(this.peers)
          .filter((p) => p.enabled !== false && !p.blocksUs)
          .map((p) => p.id),
      );
      const res = this.store.answerRemote({
        id: reqId,
        decision,
        senderId,
        senderName: name,
        isPaired: this.isPaired,
        via,
        trustedPeerIds,
      });

      if (res.ok || res.reason === "expired") {
        this.saveStore();
      }
      if (res.ok) {
        this.sendToAll({ t: "approvalCancel", reqId }).catch(() => {});
      } else if (
        this.isPaired &&
        trustedPeerIds.has(senderId) &&
        (res.reason === "already_resolved" || res.reason === "expired")
      ) {
        this.sendToPeer(senderId, { t: "approvalCancel", reqId }).catch(() => {});
      }
    }
  }

  getStatusSnapshot() {
    const now = this.clock();
    const peerList = Object.values(this.peers).map((p) => {
      const l = this.links.get(p.id);
      const via = l?.host
        ? "lan"
        : l && now - l.cloudSeen < 10 * 60 * 1000
          ? "internet"
          : this.relay?.getOnlineIds().has(p.id)
            ? "internet"
            : "offline";
      return {
        id: p.id,
        name: p.name,
        tablet: Boolean(p.tablet),
        pc: Boolean(p.pc),
        active: p.enabled !== false && !p.blocksUs,
        via,
      };
    });
    return {
      paired: this.isPaired,
      deviceId: this.myId,
      deviceName: this.myName,
      port: this.port,
      firebaseConfigured: Boolean(this.config.firebase?.refreshToken),
      firebaseEmail: this.config.firebase?.email ?? null,
      firebaseConnected: Boolean(this.relay?.isConnected),
      peers: peerList,
      pendingApprovals: this.store.pendingRequestsForDelivery().length,
    };
  }
}
