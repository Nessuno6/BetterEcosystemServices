import { execFile, execFileSync } from "node:child_process";
import crypto from "node:crypto";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import readline from "node:readline/promises";
import { fileURLToPath } from "node:url";
import {
  FIREBASE_API_KEY,
  FIREBASE_AUTH_DOMAIN,
  FIREBASE_PROJECT_ID,
  getConfigPath,
  loadConfig,
  saveConfig,
} from "./config.mjs";
import { BesCrypto, isValidSecret, normalizeSecret } from "./crypto.mjs";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const MCP_ENTRY = path.join(__dirname, "mcp-server.mjs");

function openBrowser(url) {
  if (process.platform === "win32") {
    execFile("cmd.exe", ["/c", "start", "", url], { windowsHide: true }, () => {});
  } else if (process.platform === "darwin") {
    execFile("open", [url], () => {});
  } else {
    execFile("xdg-open", [url], () => {});
  }
}

function lockDownConfigFile(filePath) {
  if (process.platform !== "win32") return;
  const user = process.env.USERNAME;
  if (!user) return;
  try {
    execFileSync("icacls", [filePath, "/inheritance:r", "/grant:r", `${user}:(R,W)`], {
      stdio: "ignore",
      windowsHide: true,
    });
  } catch {
    // Best-effort permission tightening
  }
}

function buildSignInHtml(nonce) {
  const firebaseConfig = JSON.stringify({
    apiKey: FIREBASE_API_KEY,
    authDomain: FIREBASE_AUTH_DOMAIN,
    projectId: FIREBASE_PROJECT_ID,
  });
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>BES Approval MCP — Sign in</title>
  <style>
    body { font-family: system-ui, -apple-system, sans-serif; display: grid; place-items: center; min-height: 100vh; margin: 0; background: #0f1115; color: #f2f4f8; }
    .card { max-width: 420px; width: 90%; background: #1a1d24; border-radius: 20px; padding: 28px; box-shadow: 0 12px 40px rgba(0,0,0,0.4); }
    h1 { font-size: 20px; margin: 0 0 8px; }
    p { font-size: 14px; color: #a7b0be; line-height: 1.5; margin: 0 0 20px; }
    button { background: #387aff; color: #fff; border: 0; border-radius: 999px; padding: 12px 22px; font-size: 15px; font-weight: 600; cursor: pointer; width: 100%; }
    button:disabled { opacity: 0.6; cursor: default; }
    #status { margin-top: 16px; font-size: 13px; color: #9ec0ff; word-break: break-word; }
  </style>
</head>
<body>
  <div class="card">
    <h1>Sign in for Firebase relay</h1>
    <p>Sign in with the same Google account used in Better Ecosystem Services on your phone and tablet so approvals work even when off LAN.</p>
    <button id="btn">Sign in with Google</button>
    <div id="status"></div>
  </div>
  <script type="module">
    import { initializeApp } from "https://www.gstatic.com/firebasejs/11.0.2/firebase-app.js";
    import { getAuth, GoogleAuthProvider, signInWithPopup } from "https://www.gstatic.com/firebasejs/11.0.2/firebase-auth.js";

    const app = initializeApp(${firebaseConfig});
    const auth = getAuth(app);
    const btn = document.getElementById("btn");
    const status = document.getElementById("status");

    btn.addEventListener("click", async () => {
      btn.disabled = true;
      status.textContent = "Opening Google sign-in…";
      try {
        const result = await signInWithPopup(auth, new GoogleAuthProvider());
        const user = result.user;
        const resp = await fetch("/callback", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            nonce: ${JSON.stringify(nonce)},
            uid: user.uid,
            email: user.email || "",
            refreshToken: user.refreshToken,
          }),
        });
        if (!resp.ok) throw new Error(await resp.text());
        status.textContent = "Signed in as " + (user.email || user.uid) + ". You can close this tab and return to PowerShell.";
      } catch (err) {
        status.style.color = "#ff8585";
        status.textContent = "Sign-in failed: " + (err?.message || err);
        btn.disabled = false;
      }
    });
  </script>
</body>
</html>`;
}

export async function runBrowserFirebaseSignIn() {
  const nonce = crypto.randomBytes(24).toString("hex");
  const html = buildSignInHtml(nonce);

  return new Promise((resolve, reject) => {
    let settled = false;
    const finish = (fn, val) => {
      if (settled) return;
      settled = true;
      clearTimeout(timeout);
      server.close(() => fn(val));
    };

    const server = http.createServer((req, res) => {
      if (req.method === "GET" && req.url === "/") {
        res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
        res.end(html);
        return;
      }
      if (req.method === "POST" && req.url === "/callback") {
        let body = "";
        req.on("data", (c) => {
          body += c;
          if (body.length > 64 * 1024) req.destroy();
        });
        req.on("end", () => {
          try {
            const data = JSON.parse(body);
            if (data.nonce !== nonce) {
              res.writeHead(403);
              res.end("Invalid nonce");
              return;
            }
            if (!data.uid || !data.refreshToken) {
              res.writeHead(400);
              res.end("Missing uid or refreshToken");
              return;
            }
            res.writeHead(200, { "Content-Type": "text/plain" });
            res.end("ok");
            finish(resolve, {
              uid: String(data.uid),
              email: String(data.email ?? ""),
              refreshToken: String(data.refreshToken),
            });
          } catch (err) {
            res.writeHead(400);
            res.end(err.message);
          }
        });
        return;
      }
      res.writeHead(404);
      res.end("Not found");
    });

    const timeout = setTimeout(() => {
      finish(reject, new Error("Firebase sign-in timed out after 3 minutes"));
    }, 3 * 60 * 1000);

    server.listen(0, "127.0.0.1", () => {
      const addr = server.address();
      const port = typeof addr === "object" && addr ? addr.port : 0;
      const url = `http://localhost:${port}/`;
      console.log(`\nOpen this URL in your browser to sign in with Google:\n  ${url}\n`);
      console.log(
        "Note: if Google says the domain isn't authorized, add 'localhost' under Firebase Console -> Authentication -> Settings -> Authorized domains.",
      );
      openBrowser(url);
    });
  });
}

export async function runSetup(args = {}) {
  const config = loadConfig();
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  try {
    console.log("BES Approval MCP Bridge — Setup");
    console.log(`Config path: ${getConfigPath()}\n`);

    let secret = args.secret;
    if (!secret) {
      const hint = config.pairingSecret ? " (press Enter to keep existing)" : "";
      const entered = await rl.question(`BES pairing code${hint}: `);
      secret = entered.trim() || config.pairingSecret || "";
    }
    if (!isValidSecret(secret)) {
      throw new Error("A non-empty BES pairing code is required.");
    }
    const normalized = normalizeSecret(secret);
    const derived = new BesCrypto(normalized);
    config.pairingSecret = normalized;

    let name = args.name;
    if (!name) {
      const enteredName = await rl.question(`Device name [${config.deviceName || os.hostname()}]: `);
      name = enteredName.trim() || config.deviceName || os.hostname() || "Windows PC";
    }
    config.deviceName = name;

    if (!args.noFirebase) {
      const currentEmail = config.firebase?.email
        ? ` (currently signed in as ${config.firebase.email})`
        : "";
      const answer = await rl.question(
        `Sign in to Google/Firebase for internet relay${currentEmail}? [Y/n]: `,
      );
      const wantSignIn = !answer.trim() || /^y(es)?$/i.test(answer.trim());
      if (wantSignIn) {
        rl.close();
        const fb = await runBrowserFirebaseSignIn();
        config.firebase = fb;
        console.log(`Signed in as ${fb.email || fb.uid}.`);
      }
    }

    saveConfig(config);
    lockDownConfigFile(getConfigPath());

    console.log("\nSetup saved!");
    console.log(`  Device ID:   ${config.deviceId}`);
    console.log(`  Device name: ${config.deviceName}`);
    console.log(`  Group tag:   ${derived.groupId}`);
    console.log(`  Firebase:    ${config.firebase?.email ?? (config.firebase ? "configured" : "not configured (LAN only)")}`);
    console.log("\nAdd this entry to ~/.gemini/config/mcp_config.json:\n");
    console.log(
      JSON.stringify(
        {
          mcpServers: {
            "bes-approval": {
              command: "node",
              args: [MCP_ENTRY],
            },
          },
        },
        null,
        2,
      ),
    );
  } finally {
    rl.close();
  }
}
