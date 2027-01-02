# BES Approval MCP Bridge

A minimal, headless desktop Better Ecosystem Services (BES) peer and MCP stdio server whose **only scope** is sending approval requests (`Approve` / `Reject`) and reading their answers.

- Speaks the native BES **AES-256-GCM** encrypted wire protocol over:
  - **LAN** (`_notifsync._tcp` mDNS + length-prefixed TCP)
  - **Firebase Realtime Database relay** (end-to-end encrypted, same room & rules as Android `CloudSync.kt`)
- Exposes **only two MCP tools**:
  1. `request_approval` — creates a single-use approval request, sends it to paired devices, and optionally waits for resolution.
  2. `get_approval_status` — reads `pending`, `approved`, `rejected`, `expired`, or `unknown` for a request ID.
- Cannot read other notifications, send replies, control media, access files, or run shell/`adb` commands.
- Local state & credentials live in `%USERPROFILE%\.bes-approval-mcp\` (`config.json` and `approvals.json`).

## Setup

```powershell
cd C:\Users\deang\.gemini\antigravity\scratch\BetterEcosystemServices\mcp-approval-bridge
npm.cmd install
npm.cmd run setup
```

`setup` asks for your BES pairing code and optionally opens your browser to sign in with Google/Firebase so internet relay works when your phone is off LAN.

## Check status / manual test

```powershell
npm.cmd run status
node src/cli.mjs test-send --title "Test approval" --text "Approve or reject from your phone." --wait
```

## MCP configuration (`~/.gemini/config/mcp_config.json`)

```json
{
  "mcpServers": {
    "bes-approval": {
      "command": "node",
      "args": [
        "C:\\Users\\deang\\.gemini\\antigravity\\scratch\\BetterEcosystemServices\\mcp-approval-bridge\\src\\mcp-server.mjs"
      ]
    }
  }
}
```
