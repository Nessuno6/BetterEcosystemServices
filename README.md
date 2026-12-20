# Better Ecosystem Services

An open-source, end-to-end encrypted cross-device ecosystem suite for Android (Samsung One UI 9 design) and Windows.

## Architecture

Better Ecosystem Services is split into a **core app** (`:app`) and **5 standalone installable plugin APKs** that communicate with the core over a signature-protected AIDL IPC bridge (`:plugin-api`):

| Module | Package ID | Release Asset | Purpose |
|---|---|---|---|
| `:app` | `com.deangelis.betterecosystemservices` | `bes-core.apk` | Hub, AES-256-GCM pairing, LAN/Wi-Fi Direct/Firebase relay, Settings, Plugin Manager & GitHub Updater |
| `:plugin-notifications` | `com.deangelis.betterecosystemservices.plugin.notifications` | `bes-plugin-notifications.apk` | Notification sync, Live Updates, Samsung Now Bar, media controls, Gemini Nano replies |
| `:plugin-calendar` | `com.deangelis.betterecosystemservices.plugin.calendar` | `bes-plugin-calendar.apk` | Smart Calendar Sync, daily summaries & PC AI assistant |
| `:plugin-sharing` | `com.deangelis.betterecosystemservices.plugin.sharing` | `bes-plugin-sharing.apk` | Full-screen mirroring & single-app virtual display casting with touchback |
| `:plugin-second-screen` | `com.deangelis.betterecosystemservices.plugin.secondscreen` | `bes-plugin-second-screen.apk` | Miracast wireless display sink for Windows (`Win+K`) & Samsung DeX |
| `:plugin-storage` | `com.deangelis.betterecosystemservices.plugin.storage` | `bes-plugin-storage.apk` | Encrypted LAN file browser & transfer |

## Installing Plugins & Updates

- Install `bes-core.apk` from [GitHub Releases](https://github.com/Nessuno6/BetterEcosystemServices/releases/latest).
- Open **Home** (or **About → Plugins**) to install, update, or uninstall any of the 5 plugins directly from the main repository's latest GitHub Release.
- Open **About → Check for updates** to check for core app and plugin updates with SHA-256 verification via `manifest.json`.

## Building from Source

Requires Android SDK 37 (`compileSdk = 37`, `minSdk = 36`) and JDK 21 (Android Studio JBR).

```bash
./gradlew assembleDebug testDebugUnitTest
```

## License

This project is licensed under the **MIT + NO CLAUDE License (MITNC-1.0)** — see [LICENSE](LICENSE) for details.
Copyright (c) 2026 IlDea (github.com/Nessuno6). Third-party libraries retain their respective licenses.
