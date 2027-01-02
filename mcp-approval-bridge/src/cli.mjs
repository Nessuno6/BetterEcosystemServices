import { ApprovalStore } from "./approval-store.mjs";
import { BesPeer } from "./bes-peer.mjs";
import { getApprovalsPath, loadConfig, saveConfig } from "./config.mjs";
import { runSetup } from "./setup.mjs";

function parseArgs(argv) {
  const out = { _: [] };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a.startsWith("--")) {
      const key = a.slice(2);
      const next = argv[i + 1];
      if (next !== undefined && !next.startsWith("--")) {
        out[key] = next;
        i++;
      } else {
        out[key] = true;
      }
    } else {
      out._.push(a);
    }
  }
  return out;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const cmd = args._[0] ?? "status";

  if (cmd === "setup") {
    await runSetup({
      secret: typeof args.secret === "string" ? args.secret : undefined,
      name: typeof args.name === "string" ? args.name : undefined,
      noFirebase: Boolean(args["no-firebase"]),
    });
    return;
  }

  const config = loadConfig();
  const approvalsPath = getApprovalsPath();
  const store = new ApprovalStore();
  store.loadFromFile(approvalsPath);
  const peer = new BesPeer({
    config,
    store,
    saveConfig,
    saveStore: () => store.saveToFile(approvalsPath),
  });

  if (cmd === "status") {
    await peer.start();
    if (peer.isPaired) {
      await new Promise((r) => setTimeout(r, 4_000));
    }
    console.log(JSON.stringify(peer.getStatusSnapshot(), null, 2));
    await peer.stop();
    return;
  }

  if (cmd === "test-send") {
    if (!peer.isPaired) {
      throw new Error("Not paired yet. Run `npm.cmd run setup` first.");
    }
    const title = typeof args.title === "string" ? args.title : "BES approval test";
    const text =
      typeof args.text === "string"
        ? args.text
        : "Tap Approve (requires unlock) or Reject on your phone or tablet.";
    const ttlSec = args.ttl ? Number(args.ttl) : 1800;
    const wait = Boolean(args.wait);

    await peer.start();
    // Brief window for mDNS / Firebase presence discovery
    await new Promise((r) => setTimeout(r, 3_000));

    const created = store.createRequest({ title, text, ttlMs: ttlSec * 1000 });
    if (!created.ok) throw new Error(`Failed to create request: ${created.reason}`);
    store.saveToFile(approvalsPath);

    const reached = await peer.sendApprovalRequest(created.record);
    console.log(JSON.stringify({ event: "sent", id: created.record.id, reached }, null, 2));

    if (wait) {
      const timeoutSec = args["wait-timeout"] ? Number(args["wait-timeout"]) : 300;
      const result = await store.waitForResolution(created.record.id, timeoutSec * 1000);
      console.log(JSON.stringify({ event: "result", ...result }, null, 2));
    }
    await peer.stop();
    return;
  }

  console.error("Usage: node src/cli.mjs <setup|status|test-send>");
  process.exitCode = 1;
}

main().catch((err) => {
  console.error(err.message || err);
  process.exit(1);
});
