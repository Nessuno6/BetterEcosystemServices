# Handoff: search in the Android app (Better Ecosystem Services)

Read this first. It's written for a new session picking up where the last one stopped (16 Oct 2026).

## What to build next

A search feature in the **Android app**, like Samsung's Settings search or Finder: type in plain words
(English or Italian), get the right setting and jump straight to it. Built in layers; do **layers 1–3
now**, layer 4 later, once the user has tried it.

1. **One registry of everything searchable.** Every setting, screen and action (about 90 keyed rows exist
   today, `item(key = "…")` in the screens). Each entry: id, title, summary, path ("Settings → Notification
   sync → Replies"), the route (screen key used by `navigate()` in `MainActivity.kt`), the row's item key,
   and keywords/synonyms in English and Italian ("appunti" → Clipboard sync). Add a JVM unit test
   (`app/src/test/...`) that checks every entry's route exists, so new settings can't be forgotten.
2. **Instant search as you type**, no AI: tolerant of typos and accents, synonyms, ranking by
   title > keywords > summary. Tapping a result navigates to the screen, **scrolls to the row and
   highlights it** briefly (as Samsung does). Works on every device.
   - `OneUiScreen` (`ui/OneUiComponents.kt`, line ~92) creates its own `rememberLazyListState()` and
     doesn't expose it: add an optional parameter (e.g. the key to scroll to / highlight) to support this.
   - `OneUiSearchField(value, onValueChange, placeholder)` already exists (used by SummariesScreen).
   - Entry points: a search field at the top of the **Settings** tab (`SettingsHomeScreen` in `Hub.kt`),
     and probably Home.
3. **Natural language on top**: after a short pause in typing, Gemini Nano (on device, ML Kit GenAI,
   already used for reply suggestions in `SmartReplies.kt`: `Generation.getClient()`, `FeatureStatus`,
   `download()`) gets the query plus the **top ~20 candidates from layer 2** (its input limit is about
   4,000 tokens, so never the whole registry or history) and returns the best matches (JSON ids).
   Results update in place; if Nano isn't available, layer 2's results stay. Both of the user's devices
   report `ai_status` = 1 (DOWNLOADABLE: supported, one-time model download on first use).
4. **Later, Finder-style content search**: notification History (30 days, on device), past Summaries,
   devices. Nano turns a question ("what did Marco write about dinner last week") into filters (person,
   app, date range, words) as JSON, applied locally. Not now.

Present it to the user when done: what it does, what was tested, what wasn't seen live. They like
settings for tunables, short clear summaries, and things installed on their devices.

## The projects

- Android: `C:\Users\deang\Software\Projects\Android\NotificationSync` (package
  `com.deangelis.betterecosystemservices`, sources in `app/src/main/java/com/deangelis/notificationsync`).
  Version 3.0 (versionCode 30). Branch `smart-calendar-sync`. No git remote.
- Windows app: `C:\Users\deang\Software\Projects\Windows\Better Ecosystem Services` (WinUI, .NET 9,
  `src/BetterEcosystemServices`, tests in `tests/BetterEcosystemServices.Tests`, xUnit, 142 tests).
  Branch `smart-calendar-sync`. No git remote.

Android code map:
- `MainActivity.kt`: navigation (`App()`: `parentOf()`, `navigate()`, `Screen(s)` route table), most
  settings screens (General, Notification sync settings, Trusted networks, Devices, History, Apps…).
- `Hub.kt`: `Service` enum (Notification sync, Smart Calendar Sync, Screen sharing, Second screen,
  Storage), Home, Settings home, About, Developer home.
- `CalendarScreens.kt`: Smart Calendar Sync page, its settings, review, summaries, developer test card.
- `ui/OneUiComponents.kt`: OneUiScreen, OneUiRow, OneUiSwitchRow, OneUiGroup, sectionHeader, footnote,
  OneUiSearchField, OneUiDialog…
- `SyncPrefs.kt` settings; `Changelog.kt` (add to the 3.0 entry or a new release only when releasing).

## Conventions

- Commit messages: a descriptive title, a body explaining why, ending with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Commit only when the user asks.
- Version bump and changelog entry only at release commits (as 2.5 and 3.0 were).
- Code style: comments explain why, in plain sentences; match the surrounding code.

## Building, installing, testing

- Gradle needs `export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"`, then
  `./gradlew.bat :app:assembleDebug :app:testDebugUnitTest --console=plain -q`.
- Devices over **wireless adb**: phone S25 Ultra `adb-R3CY60D7PEZ-9MEQYz._adb-tls-connect._tcp`, tablet
  Tab S12 Ultra `adb-R5GL80QVQRZ-yMXMRy._adb-tls-connect._tcp` (serials can change; check `adb devices -l`).
  Install with `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk`.
- **Never run `connectedAndroidTest`**: it uninstalls the app afterwards and wipes its pairing. Build the
  test APK (`:app:assembleDebugAndroidTest`), install it with `adb install -r -t`, run it with
  `adb shell am instrument -w -e class <Class> com.deangelis.betterecosystemservices.test/androidx.test.runner.AndroidJUnitRunner`,
  then `adb uninstall com.deangelis.betterecosystemservices.test` (only the test package).
- The phone has **App lock** on (biometrics), so the real UI can't be driven. To see screens, render them
  in a temporary instrumented test: `ActivityScenario.launch(ComponentActivity::class.java)`, `setContent`,
  then `InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()`, saved to
  `getExternalFilesDir("shots")` and pulled with `adb exec-out cat` (in Git Bash set `MSYS_NO_PATHCONV=1`).
  The Compose test rule (`createComposeRule`) fails on Android 17 (old Espresso:
  `InputManager.getInstance` missing). Delete such temporary tests afterwards.
- The tablet has no app lock but the user may be using it: don't take over its screen without asking.

Windows app (only if touched): `dotnet test tests/BetterEcosystemServices.Tests`; the installed app is a
copy of `dotnet publish src/BetterEcosystemServices/BetterEcosystemServices.csproj -c Release -r win-x64
-p:Platform=x64 --self-contained -o <dir>` copied over `%LOCALAPPDATA%\Programs\Better Ecosystem
Services` (stop the process first, restart it after). Run test builds from `bin\x64\Release\...` (the Debug
path has a Windows Firewall block rule). Its log: `%LOCALAPPDATA%\Better Ecosystem Services\log.txt`.

## What the last session did (all committed and installed)

Windows: internet sync notices a phone that left the LAN (probes, failed hellos); relay re-auth with fresh
tokens; AI limits as settings (Thinking, Context, Longest answer, Time limit); loads only the context a
run needs and puts what doesn't fit on the GPU in system RAM (measured via Windows GPU counters); daily
summary in parts plus notes taken during hourly runs; summary language setting; PC shows only the apps
chosen to sync (others kept for Smart Calendar Sync).
Android: probes for devices that left the Wi-Fi; Smart Calendar Sync as its own service; 3.0 changelog;
marks non-selected apps "show": false for the PC.

Open, not urgent: the hourly "notes for the summary" haven't been seen live yet (look for
`daily summary: noted N notifications for later` in the PC log); "Only conversations" seems off on the PC
(runs read stock alerts and weather); `dist/` in the Windows repo still has the old 0.4 test package.
