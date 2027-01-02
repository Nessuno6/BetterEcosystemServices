import crypto from "node:crypto";

const NONCE_LEN = 12;
const TAG_LEN = 16;
const AAD = Buffer.from("notifsync-v1", "utf8");
export const MAX_FRAME_BYTES = 2 * 1024 * 1024;

/**
 * Matches plugin-api/.../Crypto.kt normalize():
 * trim, uppercase, remove hyphens and spaces.
 */
export function normalizeSecret(input) {
  return String(input ?? "")
    .trim()
    .toUpperCase()
    .replace(/[-\s]/g, "");
}

export function isValidSecret(input) {
  return normalizeSecret(input).length > 0;
}

/**
 * Exact byte-for-byte port of Better Ecosystem Services Crypto.kt.
 * Derives AES-256-GCM key, mDNS groupId, and Firebase roomId via HMAC-SHA256.
 */
export class BesCrypto {
  /** @param {string} secret */
  constructor(secret) {
    const normalized = normalizeSecret(secret);
    if (!normalized) {
      throw new Error("Pairing secret must not be empty");
    }
    const secretBytes = Buffer.from(normalized, "utf8");
    const derive = (label) =>
      crypto.createHmac("sha256", secretBytes).update(label, "utf8").digest();

    this.key = derive("notifsync-key-v1"); // 32 bytes for AES-256
    this.groupId = derive("notifsync-group-v1").subarray(0, 4).toString("hex"); // 8 hex chars
    this.roomId = derive("notifsync-room-v1").subarray(0, 16).toString("hex"); // 32 hex chars
  }

  /**
   * Seals plaintext into [12-byte nonce][ciphertext][16-byte GCM tag].
   * Matches javax.crypto AES/GCM/NoPadding with 128-bit tag and AAD "notifsync-v1".
   * @param {Buffer|Uint8Array|string} plain
   * @returns {Buffer}
   */
  seal(plain) {
    const plainBuf = Buffer.isBuffer(plain) ? plain : Buffer.from(plain);
    const nonce = crypto.randomBytes(NONCE_LEN);
    const cipher = crypto.createCipheriv("aes-256-gcm", this.key, nonce, {
      authTagLength: TAG_LEN,
    });
    cipher.setAAD(AAD);
    const ciphertext = Buffer.concat([cipher.update(plainBuf), cipher.final()]);
    const tag = cipher.getAuthTag();
    return Buffer.concat([nonce, ciphertext, tag]);
  }

  /**
   * Opens a sealed frame, returning plaintext Buffer or null if invalid/tampered.
   * @param {Buffer|Uint8Array} data
   * @returns {Buffer|null}
   */
  open(data) {
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data);
    if (buf.length <= NONCE_LEN + TAG_LEN) return null;
    try {
      const nonce = buf.subarray(0, NONCE_LEN);
      const tag = buf.subarray(buf.length - TAG_LEN);
      const ciphertext = buf.subarray(NONCE_LEN, buf.length - TAG_LEN);
      const decipher = crypto.createDecipheriv("aes-256-gcm", this.key, nonce, {
        authTagLength: TAG_LEN,
      });
      decipher.setAAD(AAD);
      decipher.setAuthTag(tag);
      return Buffer.concat([decipher.update(ciphertext), decipher.final()]);
    } catch {
      return null;
    }
  }
}

/**
 * Encodes a sealed frame as [int32 BE length][sealed bytes].
 * @param {Buffer} sealed
 * @returns {Buffer}
 */
export function encodeTcpFrame(sealed) {
  const header = Buffer.allocUnsafe(4);
  header.writeInt32BE(sealed.length, 0);
  return Buffer.concat([header, sealed]);
}

/**
 * Incremental decoder for [int32 BE length][sealed bytes] TCP streams.
 */
export class TcpFrameDecoder {
  constructor(maxFrameBytes = MAX_FRAME_BYTES) {
    this.maxFrameBytes = maxFrameBytes;
    this.buffer = Buffer.alloc(0);
  }

  /**
   * Feeds a raw TCP chunk and returns an array of complete frame Buffers.
   * Throws an Error if an invalid or oversized frame length header is seen.
   * @param {Buffer} chunk
   * @returns {Buffer[]}
   */
  push(chunk) {
    this.buffer =
      this.buffer.length === 0 ? Buffer.from(chunk) : Buffer.concat([this.buffer, chunk]);
    const frames = [];
    while (this.buffer.length >= 4) {
      const len = this.buffer.readInt32BE(0);
      if (len <= 0 || len > this.maxFrameBytes) {
        this.buffer = Buffer.alloc(0);
        throw new Error(`Invalid frame length: ${len}`);
      }
      if (this.buffer.length < 4 + len) break;
      frames.push(Buffer.from(this.buffer.subarray(4, 4 + len)));
      this.buffer = this.buffer.subarray(4 + len);
    }
    return frames;
  }
}
