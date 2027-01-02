import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

// Public Firebase client configuration from app/google-services.json
export const FIREBASE_DB_URL =
  "https://notification-sync-2cce1a98-default-rtdb.europe-west1.firebasedatabase.app";
export const FIREBASE_API_KEY = "AIzaSyDelUhp-b8q0d513OMkSj_M61_R7m0vHrc";
export const FIREBASE_AUTH_DOMAIN = "notification-sync-2cce1a98.firebaseapp.com";
export const FIREBASE_PROJECT_ID = "notification-sync-2cce1a98";

export function getHomeDir() {
  const override = process.env.BES_APPROVAL_HOME?.trim();
  if (override) return path.resolve(override);
  return path.join(os.homedir(), ".bes-approval-mcp");
}

export function getConfigPath() {
  return path.join(getHomeDir(), "config.json");
}

export function getApprovalsPath() {
  return path.join(getHomeDir(), "approvals.json");
}

export function generateDeviceId() {
  return crypto.randomUUID().replaceAll("-", "");
}

export function atomicWriteJson(filePath, data) {
  const dir = path.dirname(filePath);
  fs.mkdirSync(dir, { recursive: true });
  const tmpPath = `${filePath}.${process.pid}.${Date.now()}.tmp`;
  fs.writeFileSync(tmpPath, `${JSON.stringify(data, null, 2)}\n`, {
    encoding: "utf8",
    mode: 0o600,
  });
  fs.renameSync(tmpPath, filePath);
}

export function defaultConfig() {
  return {
    deviceId: generateDeviceId(),
    deviceName: os.hostname() || "Windows PC",
    pairingSecret: null,
    firebase: null, // { refreshToken, uid, email }
    peers: {}, // id -> { id, name, enabled, blocksUs, tablet, pc, account, lastSeen }
  };
}

export function loadConfig() {
  const filePath = getConfigPath();
  if (!fs.existsSync(filePath)) return defaultConfig();
  try {
    const raw = fs.readFileSync(filePath, "utf8");
    const parsed = JSON.parse(raw);
    return {
      ...defaultConfig(),
      ...parsed,
      deviceId:
        typeof parsed.deviceId === "string" && parsed.deviceId.trim()
          ? parsed.deviceId.trim()
          : generateDeviceId(),
      deviceName:
        typeof parsed.deviceName === "string" && parsed.deviceName.trim()
          ? parsed.deviceName.trim()
          : os.hostname() || "Windows PC",
      peers:
        parsed.peers && typeof parsed.peers === "object" && !Array.isArray(parsed.peers)
          ? parsed.peers
          : {},
    };
  } catch (err) {
    console.error(`[config] failed to read ${filePath}: ${err.message}`);
    return defaultConfig();
  }
}

export function saveConfig(config) {
  atomicWriteJson(getConfigPath(), config);
}
