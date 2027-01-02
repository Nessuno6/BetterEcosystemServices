import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { ApprovalStore } from "../src/approval-store.mjs";
import { BesPeer } from "../src/bes-peer.mjs";
import { BesCrypto } from "../src/crypto.mjs";
import { FirebaseRelay, SseParser } from "../src/firebase-relay.mjs";

describe("BesPeer", () => {
  it("drops approvalAns from unknown peers, ignores non-approval types, and flushes pending on hello", async () => {
    const now = 1_700_000_000_000;
    const secret = "TEST-PAIR-SECRET-1234";
    const crypto = new BesCrypto(secret);
    const store = new ApprovalStore({ clock: () => now });
    const sentFrames = [];

    const mockRelay = {
      isConnected: true,
      getMembers: () => new Map([["phone-1", "Galaxy S25 Ultra"]]),
      getOnlineIds: () => new Set(["phone-1"]),
      send: async (frame, targets) => {
        const msg = JSON.parse(crypto.open(frame).toString("utf8"));
        sentFrames.push({ targets, msg });
        return targets;
      },
      start: async () => {},
      stop: async () => {},
    };

    const peer = new BesPeer({
      config: {
        deviceId: "pc-1",
        deviceName: "Desktop",
        pairingSecret: secret,
        firebase: { uid: "u1", refreshToken: "rt1", email: "me@example.com" },
        peers: {},
      },
      store,
      disableMdns: true,
      clock: () => now,
      relayFactory: () => mockRelay,
    });
    peer.relay = mockRelay;

    const req = store.createRequest({ id: "req-42", title: "Run?", text: "Allow step 2" }).record;

    // 1. approvalAns from unknown/unpaired peer is dropped before registering peer
    peer.handleMessage(
      {
        t: "approvalAns",
        reqId: req.id,
        decision: "approved",
        from: "rogue-1",
        name: "Rogue",
        ts: now,
        id: "m1",
      },
      null,
    );
    assert.equal(store.getStatus(req.id).status, "pending");
    assert.equal(peer.peers["rogue-1"], undefined);

    // 2. Non-approval message types (post, sync, media) are completely ignored
    for (const [idx, type] of ["post", "sync", "media"].entries()) {
      peer.handleMessage(
        { t: type, from: "phone-x", name: "Phone", ts: now, id: `ig-${idx}` },
        null,
      );
    }
    assert.equal(peer.peers["phone-x"], undefined);

    // 3. Valid hello registers peer and re-delivers pending approvalReq
    peer.handleMessage(
      { t: "hello", reply: false, from: "phone-1", name: "Galaxy S25 Ultra", ts: now, id: "m-hello" },
      null,
    );
    await new Promise((r) => setTimeout(r, 20));
    assert.ok(peer.peers["phone-1"]);
    const deliveredTypes = sentFrames.map((f) => f.msg.t);
    assert.ok(deliveredTypes.includes("hello"));
    assert.ok(deliveredTypes.includes("apps"));
    assert.ok(deliveredTypes.includes("approvalReq"));

    // 4. Valid approvalAns from paired peer resolves request and broadcasts approvalCancel
    sentFrames.length = 0;
    peer.handleMessage(
      {
        t: "approvalAns",
        reqId: req.id,
        decision: "approved",
        from: "phone-1",
        name: "Galaxy S25 Ultra",
        ts: now,
        id: "m-ans",
      },
      null,
    );
    await new Promise((r) => setTimeout(r, 20));
    const finalRec = store.getStatus(req.id);
    assert.equal(finalRec.status, "approved");
    assert.equal(finalRec.answeredByDeviceId, "phone-1");
    assert.ok(sentFrames.some((f) => f.msg.t === "approvalCancel" && f.msg.reqId === req.id));
  });
});

describe("FirebaseRelay", () => {
  it("parses SSE events, deletes inbox entries, drops stale frames, and posts outgoing relay frames", async () => {
    const now = 1_700_000_000_000;
    const calls = [];
    const receivedFrames = [];
    const peerOnline = [];
    const rotated = [];

    const mockFetch = async (url, init = {}) => {
      calls.push({ url: String(url), method: init.method ?? "GET", body: init.body });
      if (String(url).includes("securetoken.googleapis.com")) {
        return new Response(
          JSON.stringify({ id_token: "tok-123", expires_in: "3600", refresh_token: "rt-new" }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }
      if (init.method === "POST") {
        return new Response(JSON.stringify({ name: "-pushKey1" }), { status: 200 });
      }
      return new Response("{}", { status: 200 });
    };

    const relay = new FirebaseRelay({
      uid: "uid-1",
      refreshToken: "rt-old",
      roomId: "room-abc",
      deviceId: "pc-1",
      deviceName: "Desktop",
      onFrame: (buf) => receivedFrames.push(buf),
      onPeerOnline: (id) => peerOnline.push(id),
      onTokenRotated: (rt) => rotated.push(rt),
      fetchImpl: mockFetch,
      clock: () => now,
    });
    relay.running = true;

    await relay.refreshIdToken();
    assert.equal(relay.idToken, "tok-123");
    assert.deepEqual(rotated, ["rt-new"]);

    await relay.publishPresenceAndMember();
    assert.ok(calls.some((c) => c.method === "PUT" && c.url.includes("/presence/uid-1/pc-1.json")));
    assert.ok(calls.some((c) => c.method === "PUT" && c.url.includes("/members/pc-1.json")));

    // Presence SSE event marks phone online
    relay.handlePresenceEvent("put", JSON.stringify({ path: "/", data: { "phone-1": now } }));
    assert.deepEqual(peerOnline, ["phone-1"]);

    // Fresh inbox entry is delivered and deleted immediately
    const freshBuf = Buffer.from("hello-sealed");
    relay.handleInboxEvent(
      "put",
      JSON.stringify({
        path: "/k1",
        data: { f: "phone-1", d: freshBuf.toString("base64"), t: now - 1000 },
      }),
    );
    assert.deepEqual(receivedFrames, [freshBuf]);
    assert.ok(calls.some((c) => c.method === "DELETE" && c.url.includes("/inbox/pc-1/k1.json")));

    // Stale inbox entry (> 2 min old) is deleted unread
    receivedFrames.length = 0;
    relay.handleInboxEvent(
      "put",
      JSON.stringify({
        path: "/k2",
        data: { f: "phone-1", d: Buffer.from("old").toString("base64"), t: now - 180_000 },
      }),
    );
    assert.equal(receivedFrames.length, 0);
    assert.ok(calls.some((c) => c.method === "DELETE" && c.url.includes("/inbox/pc-1/k2.json")));

    // Outgoing send only posts to online peers
    const delivered = await relay.send(Buffer.from("out-frame"), ["phone-1", "offline-peer", "pc-1"]);
    assert.deepEqual(delivered, ["phone-1"]);
    const postCall = calls.find((c) => c.method === "POST" && c.url.includes("/inbox/phone-1.json"));
    assert.ok(postCall);
    await relay.stop();
  });

  it("parses chunked SSE stream events cleanly", () => {
    const events = [];
    const parser = new SseParser((ev) => events.push(ev));
    parser.push("event: put\nda");
    parser.push('ta: {"path":"/","data":{"a":1}}\n\n');
    parser.push(": keep-alive\n\n");
    assert.deepEqual(events, [{ event: "put", data: '{"path":"/","data":{"a":1}}' }]);
  });
});
