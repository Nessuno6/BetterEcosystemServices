import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";
import { ApprovalStore, DEFAULT_TTL_MS } from "./approval-store.mjs";
import { BesPeer } from "./bes-peer.mjs";
import { getApprovalsPath, loadConfig, saveConfig } from "./config.mjs";

const approvalsPath = getApprovalsPath();
const config = loadConfig();
const store = new ApprovalStore();
store.loadFromFile(approvalsPath);

const peer = new BesPeer({
  config,
  store,
  saveConfig,
  saveStore: () => store.saveToFile(approvalsPath),
});

function formatRecord(rec, extra = {}) {
  if (!rec) return { status: "unknown", ...extra };
  const out = {
    id: rec.id,
    status: rec.status,
    createdAt: rec.createdAt,
    expiresAt: rec.expiresAt,
  };
  if (rec.answeredAt !== null) out.answeredAt = rec.answeredAt;
  if (rec.answeredByDeviceName) out.device = rec.answeredByDeviceName;
  if (rec.answeredByDeviceId) out.deviceId = rec.answeredByDeviceId;
  return { ...out, ...extra };
}

const server = new McpServer({
  name: "bes-approval",
  version: "1.0.0",
});

// Strictly two tools only: send an approval request, and check its status.
server.registerTool(
  "request_approval",
  {
    description:
      "Send an end-to-end encrypted Approve/Reject approval request notification to the user's paired Android devices (Galaxy S25 Ultra / Tab S12 Ultra). Approve requires device unlock. First answer wins; dismiss/timeout/disconnect never counts as approved.",
    inputSchema: {
      title: z.string().min(1).max(200).describe("Short notification title."),
      text: z.string().min(1).max(4000).describe("Full approval question shown when expanded."),
      id: z.string().min(1).max(128).optional().describe("Optional single-use ID. Auto-generated if omitted."),
      ttl_seconds: z
        .number()
        .int()
        .min(5)
        .max(86400)
        .optional()
        .describe("Expiry in seconds (default 1800 = 30 minutes)."),
      wait: z
        .boolean()
        .optional()
        .describe("If true (default), wait until approved, rejected, expired, or wait_timeout_seconds elapses."),
      wait_timeout_seconds: z
        .number()
        .int()
        .min(1)
        .max(1800)
        .optional()
        .describe("Maximum seconds to wait when wait=true (default 300)."),
    },
  },
  async ({ title, text, id, ttl_seconds, wait = true, wait_timeout_seconds = 300 }) => {
    if (!peer.isPaired) {
      return {
        isError: true,
        content: [
          {
            type: "text",
            text: JSON.stringify({
              error: "not_paired",
              message: "Run `npm.cmd run setup` in mcp-approval-bridge to configure your BES pairing code.",
            }),
          },
        ],
      };
    }

    const ttlMs = ttl_seconds !== undefined ? ttl_seconds * 1000 : DEFAULT_TTL_MS;
    const created = store.createRequest({ id, title, text, ttlMs });
    if (!created.ok) {
      return {
        isError: true,
        content: [
          {
            type: "text",
            text: JSON.stringify({ error: created.reason }),
          },
        ],
      };
    }
    store.saveToFile(approvalsPath);

    const reached = await peer.sendApprovalRequest(created.record);
    if (!wait) {
      return {
        content: [
          {
            type: "text",
            text: JSON.stringify(
              formatRecord(created.record, { deliveredOnlinePeers: reached.length }),
            ),
          },
        ],
      };
    }

    const { record, timedOutWaiting } = await store.waitForResolution(
      created.record.id,
      wait_timeout_seconds * 1000,
    );
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify(
            formatRecord(record, {
              deliveredOnlinePeers: reached.length,
              timedOutWaiting,
            }),
          ),
        },
      ],
    };
  },
);

server.registerTool(
  "get_approval_status",
  {
    description:
      "Read the status (pending, approved, rejected, expired, or unknown) of a previously sent approval request ID.",
    inputSchema: {
      id: z.string().min(1).max(128).describe("The approval request ID to inspect."),
    },
  },
  async ({ id }) => {
    const before = store.records.get(id.trim())?.status;
    const rec = store.getStatus(id);
    if (rec && before === "pending" && rec.status === "expired") {
      store.saveToFile(approvalsPath);
    }
    const payload = rec ? formatRecord(rec) : { id: id.trim(), status: "unknown" };
    return {
      content: [{ type: "text", text: JSON.stringify(payload) }],
    };
  },
);

let shuttingDown = false;
async function shutdown() {
  if (shuttingDown) return;
  shuttingDown = true;
  try {
    await peer.stop();
  } catch (err) {
    console.error(`[mcp] shutdown error: ${err.message}`);
  }
  process.exit(0);
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
process.stdin.on("close", shutdown);

async function main() {
  await peer.start();
  const transport = new StdioServerTransport();
  await server.connect(transport);
  console.error("[mcp] bes-approval server ready (tools: request_approval, get_approval_status)");
}

main().catch((err) => {
  console.error(`[mcp] fatal: ${err.message || err}`);
  process.exit(1);
});
