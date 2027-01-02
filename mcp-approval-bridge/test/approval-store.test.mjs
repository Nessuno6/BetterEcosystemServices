import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { describe, it } from "node:test";
import { ApprovalStore, DEFAULT_TTL_MS } from "../src/approval-store.mjs";

describe("ApprovalStore", () => {
  it("uses 30-minute default expiry and rejects late answers", () => {
    let now = 1_700_000_000_000;
    const store = new ApprovalStore({ clock: () => now });

    const created = store.createRequest({ id: "req-1", title: "Deploy", text: "Ship it?" });
    assert.equal(created.ok, true);
    assert.equal(created.record.expiresAt, now + DEFAULT_TTL_MS);
    assert.equal(DEFAULT_TTL_MS, 30 * 60 * 1000);

    now += DEFAULT_TTL_MS - 1;
    assert.equal(store.getStatus("req-1").status, "pending");
    assert.deepEqual(
      store.pendingRequestsForDelivery().map((r) => r.id),
      ["req-1"],
    );

    now += 1;
    assert.equal(store.getStatus("req-1").status, "expired");
    assert.deepEqual(store.pendingRequestsForDelivery(), []);

    const late = store.answerRemote({
      id: "req-1",
      decision: "approved",
      senderId: "phone-1",
      senderName: "Galaxy S25 Ultra",
      isPaired: true,
      via: "lan",
      trustedPeerIds: new Set(["phone-1"]),
    });
    assert.equal(late.ok, false);
    assert.equal(late.reason, "expired");
    assert.equal(store.getStatus("req-1").status, "expired");
  });

  it("enforces first-answer-wins and single-use IDs", () => {
    let now = 10_000;
    const store = new ApprovalStore({ clock: () => now });

    assert.equal(store.createRequest({ id: "r1", title: "T", text: "B" }).ok, true);
    assert.equal(store.createRequest({ id: "r1", title: "T2", text: "B2" }).reason, "duplicate_id");

    const first = store.answerRemote({
      id: "r1",
      decision: "approved",
      senderId: "phone-1",
      senderName: "S25 Ultra",
      isPaired: true,
      via: "lan",
      trustedPeerIds: new Set(["phone-1", "tab-1"]),
    });
    assert.equal(first.ok, true);
    const firstAt = first.record.answeredAt;

    now += 5_000;
    const second = store.answerRemote({
      id: "r1",
      decision: "rejected",
      senderId: "tab-1",
      senderName: "Tab S12 Ultra",
      isPaired: true,
      via: "internet",
      trustedPeerIds: new Set(["phone-1", "tab-1"]),
    });
    assert.equal(second.ok, false);
    assert.equal(second.reason, "already_resolved");
    assert.equal(second.currentStatus, "approved");

    const status = store.getStatus("r1");
    assert.equal(status.status, "approved");
    assert.equal(status.answeredAt, firstAt);
    assert.equal(status.answeredByDeviceId, "phone-1");

    // Reusing resolved ID is rejected
    assert.equal(store.createRequest({ id: "r1", title: "T3", text: "B3" }).reason, "duplicate_id");
  });

  it("rejects unknown IDs and unpaired, untrusted, or offline answers", () => {
    const store = new ApprovalStore({ clock: () => 100_000 });
    assert.equal(store.getStatus("unknown"), null);

    const unknownAns = store.answerRemote({
      id: "unknown",
      decision: "approved",
      senderId: "phone-1",
      senderName: "Phone",
      isPaired: true,
      via: "lan",
      trustedPeerIds: new Set(["phone-1"]),
    });
    assert.equal(unknownAns.ok, false);
    assert.equal(unknownAns.reason, "unknown_id");
    assert.equal(store.getStatus("unknown"), null);

    store.createRequest({ id: "s1", title: "T", text: "B" });
    assert.equal(
      store.answerRemote({
        id: "s1",
        decision: "approved",
        senderId: "phone-1",
        senderName: "Phone",
        isPaired: false,
        via: "lan",
        trustedPeerIds: new Set(["phone-1"]),
      }).reason,
      "not_paired",
    );
    assert.equal(
      store.answerRemote({
        id: "s1",
        decision: "approved",
        senderId: "rogue",
        senderName: "Rogue",
        isPaired: true,
        via: "lan",
        trustedPeerIds: new Set(["phone-1"]),
      }).reason,
      "untrusted_peer",
    );
    assert.equal(
      store.answerRemote({
        id: "s1",
        decision: "approved",
        senderId: "phone-1",
        senderName: "Phone",
        isPaired: true,
        via: "offline",
        trustedPeerIds: new Set(["phone-1"]),
      }).reason,
      "unauthenticated_transport",
    );
    assert.equal(store.getStatus("s1").status, "pending");
  });

  it("persists JSON round-trip and never approves on wait timeout", async () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "bes-store-test-"));
    const file = path.join(tmpDir, "approvals.json");
    try {
      const store = new ApprovalStore();
      const created = store.createRequest({ id: "w1", title: "Wait", text: "Body", ttlMs: 10_000 });
      assert.equal(created.ok, true);
      store.saveToFile(file);

      const reloaded = new ApprovalStore();
      reloaded.loadFromFile(file);
      assert.equal(reloaded.getStatus("w1").status, "pending");

      // Wait timeout returns pending + timedOutWaiting=true (never approved)
      const timedOut = await reloaded.waitForResolution("w1", 40);
      assert.equal(timedOut.timedOutWaiting, true);
      assert.equal(timedOut.record.status, "pending");

      // Waiting resolves immediately when answered
      const waitPromise = reloaded.waitForResolution("w1", 5_000);
      setTimeout(() => {
        reloaded.answerRemote({
          id: "w1",
          decision: "rejected",
          senderId: "phone-1",
          senderName: "S25 Ultra",
          isPaired: true,
          via: "internet",
          trustedPeerIds: new Set(["phone-1"]),
        });
      }, 20);
      const resolved = await waitPromise;
      assert.equal(resolved.timedOutWaiting, false);
      assert.equal(resolved.record.status, "rejected");
    } finally {
      fs.rmSync(tmpDir, { recursive: true, force: true });
    }
  });
});
