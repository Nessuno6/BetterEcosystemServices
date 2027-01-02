import crypto from "node:crypto";
import fs from "node:fs";
import { atomicWriteJson } from "./config.mjs";

export const DEFAULT_TTL_MS = 30 * 60 * 1000;
export const MIN_TTL_MS = 5_000;
export const MAX_TTL_MS = 24 * 60 * 60 * 1000;
export const MAX_RECORDS = 500;

/**
 * State-machine mirror of Android's ApprovalStore.kt.
 * Enforces single-use IDs, expiry (default 30 min), first-answer-wins,
 * fail-closed semantics, and paired-peer verification for remote answers.
 */
export class ApprovalStore {
  /** @param {{ clock?: () => number }} [opts] */
  constructor(opts = {}) {
    this.clock = opts.clock ?? (() => Date.now());
    /** @type {Map<string, object>} */
    this.records = new Map();
    /** @type {Map<string, Set<(record: object) => void>>} */
    this.waiters = new Map();
  }

  /**
   * @param {{ id?: string, title: string, text: string, ttlMs?: number }} params
   */
  createRequest({ id, title, text, ttlMs = DEFAULT_TTL_MS }) {
    const cleanId =
      id !== undefined && id !== null && String(id).trim() !== ""
        ? String(id).trim()
        : `mcp-${crypto.randomUUID()}`;
    const cleanTitle = String(title ?? "").trim();
    const cleanText = String(text ?? "").trim();

    if (!cleanId) return { ok: false, reason: "missing_id" };
    if (!cleanTitle) return { ok: false, reason: "missing_title" };
    if (!cleanText) return { ok: false, reason: "missing_text" };
    if (this.records.has(cleanId)) return { ok: false, reason: "duplicate_id" };

    const now = this.clock();
    const rawTtl = Number.isFinite(ttlMs) ? Math.floor(ttlMs) : DEFAULT_TTL_MS;
    const effectiveTtl = Math.min(Math.max(rawTtl, MIN_TTL_MS), MAX_TTL_MS);

    const record = {
      id: cleanId,
      title: cleanTitle,
      text: cleanText,
      createdAt: now,
      expiresAt: now + effectiveTtl,
      status: "pending",
      answeredAt: null,
      answeredByDeviceId: null,
      answeredByDeviceName: null,
    };
    this.records.set(cleanId, record);
    this.#pruneIfNeeded(now);
    return { ok: true, record: { ...record } };
  }

  getStatus(id) {
    const cleanId = String(id ?? "").trim();
    const existing = this.records.get(cleanId);
    if (!existing) return null;
    const updated = this.#refreshExpiry(existing, this.clock());
    if (updated !== existing) {
      this.records.set(cleanId, updated);
      this.#notifyWaiters(cleanId, updated);
    }
    return { ...updated };
  }

  answerRemote({ id, decision, senderId, senderName, isPaired, via, trustedPeerIds }) {
    const cleanId = String(id ?? "").trim();
    const now = this.clock();
    const existing = this.records.get(cleanId);
    let statusHint = "unknown";
    if (existing) {
      const refreshed = this.#refreshExpiry(existing, now);
      if (refreshed !== existing) {
        this.records.set(cleanId, refreshed);
        this.#notifyWaiters(cleanId, refreshed);
      }
      statusHint = refreshed.status;
    }

    if (decision !== "approved" && decision !== "rejected") {
      return { ok: false, reason: "invalid_decision", currentStatus: statusHint };
    }
    if (!isPaired) {
      return { ok: false, reason: "not_paired", currentStatus: statusHint };
    }
    if (!via || via === "offline") {
      return { ok: false, reason: "unauthenticated_transport", currentStatus: statusHint };
    }
    const cleanSender = String(senderId ?? "").trim();
    if (!cleanSender || !trustedPeerIds || !trustedPeerIds.has(cleanSender)) {
      return { ok: false, reason: "untrusted_peer", currentStatus: statusHint };
    }

    const current = this.records.get(cleanId);
    if (!current) {
      return { ok: false, reason: "unknown_id", currentStatus: "unknown" };
    }
    if (current.status === "expired") {
      return { ok: false, reason: "expired", currentStatus: "expired" };
    }
    if (current.status !== "pending") {
      return { ok: false, reason: "already_resolved", currentStatus: current.status };
    }

    const accepted = {
      ...current,
      status: decision,
      answeredAt: now,
      answeredByDeviceId: cleanSender,
      answeredByDeviceName: String(senderName ?? "").trim() || "Paired device",
    };
    this.records.set(cleanId, accepted);
    this.#notifyWaiters(cleanId, accepted);
    return { ok: true, record: { ...accepted } };
  }

  pendingRequestsForDelivery() {
    this.expireOverdue();
    const out = [];
    for (const rec of this.records.values()) {
      if (rec.status === "pending") out.push({ ...rec });
    }
    return out;
  }

  expireOverdue() {
    const now = this.clock();
    const expired = [];
    for (const [id, existing] of this.records.entries()) {
      const updated = this.#refreshExpiry(existing, now);
      if (updated !== existing) {
        this.records.set(id, updated);
        this.#notifyWaiters(id, updated);
        expired.push({ ...updated });
      }
    }
    return expired;
  }

  /**
   * Waits until the request resolves (approved/rejected/expired) or timeoutMs elapses.
   * Never treats a timeout or disconnect as approved.
   */
  waitForResolution(id, timeoutMs) {
    const cleanId = String(id ?? "").trim();
    const current = this.getStatus(cleanId);
    if (!current) {
      return Promise.resolve({ record: null, timedOutWaiting: false });
    }
    if (current.status !== "pending") {
      return Promise.resolve({ record: current, timedOutWaiting: false });
    }
    const maxWait = Math.max(0, Math.min(timeoutMs, Math.max(0, current.expiresAt - this.clock())));
    return new Promise((resolve) => {
      let settled = false;
      const done = (rec, timedOut) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        const set = this.waiters.get(cleanId);
        if (set) {
          set.delete(onUpdate);
          if (set.size === 0) this.waiters.delete(cleanId);
        }
        resolve({ record: rec ? { ...rec } : null, timedOutWaiting: timedOut });
      };
      const onUpdate = (rec) => {
        if (rec.status !== "pending") done(rec, false);
      };
      if (!this.waiters.has(cleanId)) this.waiters.set(cleanId, new Set());
      this.waiters.get(cleanId).add(onUpdate);
      const timer = setTimeout(() => {
        const latest = this.getStatus(cleanId);
        if (latest && latest.status !== "pending") {
          done(latest, false);
        } else {
          done(latest, true);
        }
      }, maxWait);
      if (typeof timer.unref === "function") timer.unref();
    });
  }

  toJson() {
    return {
      records: Array.from(this.records.values()),
    };
  }

  loadFromJson(root) {
    this.records.clear();
    const arr = Array.isArray(root?.records) ? root.records : [];
    for (const o of arr) {
      if (!o || typeof o.id !== "string" || !o.id.trim()) continue;
      if (!["pending", "approved", "rejected", "expired"].includes(o.status)) continue;
      this.records.set(o.id.trim(), {
        id: o.id.trim(),
        title: String(o.title ?? ""),
        text: String(o.text ?? ""),
        createdAt: Number(o.createdAt ?? 0),
        expiresAt: Number(o.expiresAt ?? 0),
        status: o.status,
        answeredAt: o.answeredAt === null || o.answeredAt === undefined ? null : Number(o.answeredAt),
        answeredByDeviceId: o.answeredByDeviceId || null,
        answeredByDeviceName: o.answeredByDeviceName || null,
      });
    }
    this.expireOverdue();
  }

  loadFromFile(filePath) {
    if (!fs.existsSync(filePath)) return;
    try {
      const raw = fs.readFileSync(filePath, "utf8");
      this.loadFromJson(JSON.parse(raw));
    } catch (err) {
      console.error(`[store] failed to load ${filePath}: ${err.message}`);
    }
  }

  saveToFile(filePath) {
    atomicWriteJson(filePath, this.toJson());
  }

  #refreshExpiry(record, now) {
    if (record.status === "pending" && now >= record.expiresAt) {
      return { ...record, status: "expired" };
    }
    return record;
  }

  #notifyWaiters(id, record) {
    const set = this.waiters.get(id);
    if (!set) return;
    for (const fn of Array.from(set)) {
      fn(record);
    }
  }

  #pruneIfNeeded(now) {
    if (this.records.size <= MAX_RECORDS) return;
    for (const [id, rec] of this.records.entries()) {
      const updated = this.#refreshExpiry(rec, now);
      if (updated !== rec) this.records.set(id, updated);
    }
    for (const [id, rec] of this.records.entries()) {
      if (this.records.size <= MAX_RECORDS) break;
      if (rec.status !== "pending") this.records.delete(id);
    }
  }
}
