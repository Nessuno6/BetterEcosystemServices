import assert from "node:assert/strict";
import crypto from "node:crypto";
import { describe, it } from "node:test";
import { BesCrypto, TcpFrameDecoder, encodeTcpFrame, normalizeSecret } from "../src/crypto.mjs";

describe("BesCrypto", () => {
  it("normalizes secrets identically to Android Crypto.kt", () => {
    assert.equal(normalizeSecret(" abcd-ef12 3456 "), "ABCDEF123456");
    const a = new BesCrypto("abcd-1234-ef56");
    const b = new BesCrypto("ABCD 1234 EF56");
    assert.equal(a.groupId, b.groupId);
    assert.equal(a.roomId, b.roomId);
    assert.deepEqual(a.key, b.key);
  });

  it("derives exact HMAC-SHA256 vectors matching Crypto.kt", () => {
    const secret = "TESTCODE1234";
    const c = new BesCrypto(secret);
    const mac = (label) =>
      crypto.createHmac("sha256", Buffer.from(secret, "utf8")).update(label, "utf8").digest();

    assert.equal(c.groupId, mac("notifsync-group-v1").subarray(0, 4).toString("hex"));
    assert.equal(c.roomId, mac("notifsync-room-v1").subarray(0, 16).toString("hex"));
    assert.deepEqual(c.key, mac("notifsync-key-v1"));
    assert.equal(c.groupId.length, 8);
    assert.equal(c.roomId.length, 32);
  });

  it("seals and opens AES-256-GCM frames and rejects wrong key or tampering", () => {
    const c1 = new BesCrypto("AAAA-BBBB-CCCC-DDDD");
    const c2 = new BesCrypto("AAAA-BBBB-CCCC-DDDE");
    const plain = Buffer.from(JSON.stringify({ t: "approvalReq", reqId: "1" }), "utf8");

    const sealed = c1.seal(plain);
    assert.equal(sealed.length, 12 + plain.length + 16);
    assert.deepEqual(c1.open(sealed), plain);

    // Wrong key
    assert.equal(c2.open(sealed), null);

    // Tampered nonce, ciphertext, and auth tag
    for (const idx of [0, 12, sealed.length - 1]) {
      const bad = Buffer.from(sealed);
      bad[idx] ^= 0xff;
      assert.equal(c1.open(bad), null);
    }

    // Too short
    assert.equal(c1.open(Buffer.alloc(12)), null);
  });

  it("encodes and decodes split and concatenated TCP frames", () => {
    const decoder = new TcpFrameDecoder();
    const f1 = Buffer.from("first-frame");
    const f2 = Buffer.from("second-frame-longer");
    const stream = Buffer.concat([encodeTcpFrame(f1), encodeTcpFrame(f2)]);

    const got = [];
    for (let i = 0; i < stream.length; i += 3) {
      got.push(...decoder.push(stream.subarray(i, i + 3)));
    }
    assert.deepEqual(got, [f1, f2]);

    assert.throws(() => decoder.push(Buffer.from([0, 0, 0, 0])));
  });
});
