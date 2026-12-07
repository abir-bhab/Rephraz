# FixPop UI Build — Final Report

Everything in the UI build is **complete, pushed to `origin/feat/ui-build`, and verified 100% green on GitHub Actions CI** (no merge performed — report only).

---

## 1. Branch, Commits & CI Verification

- **Branch**: `feat/ui-build` (branched from `main` @ `642cc77`; verified `applicationId = "com.abirhasanakib.fixpop"` and Kotlin package `com.abirhasanakib.fixpop` before starting)
- **Commits** (all follow the plain-description commit rule — zero stage numbering, zero legacy names):
  1. `d246311` — `Add Calm Dark UI foundation, app shell, ViewModels, and history speedMode tracking`
  2. `c460358` — `Add bundled fonts, third-party licences, and FixPop launcher icon`
  3. `8b7aceb` — `Build Commands, Playground, and Snippets screens`
  4. `4f01d0f` — `Build Settings, Onboarding, and History screens`
  5. `791b67f` — `Build Home and Keys screens`
  6. `474b10a` — `Polish Keys screen toast label resolution and composable lambdas`
- **Latest CI Run (`474b10a`)**: https://github.com/abir-bhab/TextFix/actions/runs/47904044015 — **SUCCESS**
  - `unit-test-and-build` (2m 3s): **78/78 unit tests PASSED** (0 failures, 0 errors, 0 skipped) + `assembleDebug` clean (all existing tests including `RequestContractTest` and `AiEngineRoutingAndFallbackTest` pass, plus new unit tests in `app/src/test/java/com/abirhasanakib/fixpop/engine/EngineStateAndSetupTest.kt`, `app/src/test/java/com/abirhasanakib/fixpop/data/local/CommandsTransferCodecTest.kt`, and `app/src/test/java/com/abirhasanakib/fixpop/data/local/DatabaseSeederRestoreTest.kt`).
  - `emulator-instrumentation-test` (5m 28s, API 34 Pixel 6): **4/4 instrumentation tests PASSED** (`SameIdUpgradeProofTest` + `FixPopEmulatorStressTest`), **Same-ID Upgrade Proof PASSED**, and `FixPop-Debug-APK` artifact uploaded.
  - Prior checkpoint (`791b67f`) also passed 100% green: https://github.com/abir-bhab/TextFix/actions/runs/47900947228.
- **Engine Off-Limits Integrity**: Only `app/src/main/java/com/abirhasanakib/fixpop/engine/EngineStateRepository.kt` was touched in the engine (D1 `speedMode`). Zero edits to `AiProviderClient.kt`, `QuotaErrorClassifier.kt`, fallback routing, per-family thinking rules, `ModelCatalog.kt`, `ModelPreferences.kt`, `QuotaTracker.kt`, `SetupManager.kt`, `KeyManager.kt`, `service/`, or `RequestContractTest.kt`.

---

## 2. Full Screen & State Coverage Table (18 Design Screens / States)

> Stitch project `7983912757963262716` contains 17 screen nodes + embedded states (`Snippets — Empty` and `Add Custom Command — Expanded`) + 1 Design System canvas node. Writing Modes was already absent and was not built.

| # | Screen / State | Status | Evidence |
|---|---|---|---|
| 1 | Home — Dashboard | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HomeScreen.kt` — Status card (Active/Disabled, configured key + Working state, `"Last worked … · App"`), Today's Limit card, Systems Self-Check, History row |
| 2 | Home — No Key | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HomeScreen.kt` — No-Key banner (`onNavigateToKeys`) obeying One-Problem-One-Message rule (Status card never repeats banner; Systems Check never reports key issues) |
| 3 | Home — Limit & Attention | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HomeScreen.kt` — Amber nearing-limit (`>=80%`) and limit-reached states, total shown only when `dailyLimit` is known, `Switch Model` -> Settings, Systems Check issue + `Fix` action |
| 4 | Keys — API Keys | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/KeysScreen.kt` — 4 separate providers (`Google Gemini`, `Groq`, `OpenAI`, `Ollama`), `"•••••••• 7K9A"` mono mask, `Working`/`Invalid`/`Checking` states, `Test`/`Replace`/`Delete`, encryption note, `LazyColumn` (contract test passed) |
| 5 | Keys — Empty | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/KeysScreen.kt` — Calm empty-state card + quick-add provider pills when zero keys are saved |
| 6 | Commands (incl. Add Custom Command collapsed/expanded) | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/CommandsScreen.kt` — Built-in (`?fix`, `?cut`, `?undo`, `?redo` only; no Edit/Delete), flat preset + custom list (`Test`/`Edit`/soft-red `Delete`), collapsed Add Custom Command (no Speed field, D3), Export/Import JSON (`fixpop-commands.json`), Restore default commands |
| 7 | Commands — Import Error | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/CommandsScreen.kt` + `app/src/main/java/com/abirhasanakib/fixpop/data/local/CommandsTransferCodec.kt` — Exact error `"This is not a valid FixPop commands file."` with dismiss action |
| 8 | Commands — Playground | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/PlaygroundPanel.kt` — Full Playground screen wired to every testable command's `Test` button, real engine execution, Before -> After card + Copy, zero latency timers, no Writing Modes |
| 9 | Commands — Snippets | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SnippetsSection.kt` — Offline banner, category filters, snippet cards (`Edit` / soft-red `Delete`), `+ Add Snippet` |
| 10 | Snippets — Empty (embedded state) | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SnippetsSection.kt` — Calm empty-state card with `Add Snippet` CTA when no snippets exist |
| 11 | Snippets — Add Snippet | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/AddSnippetScreen.kt` — Back header, mono `Code` (`?email`), multiline `Text it expands to` (`hello@example.com`), `Save` (plus edit & delete when editing) |
| 12 | Settings | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SettingsScreen.kt` — Scrollable `LazyColumn` live `ModelCatalog` picker (every model selectable), `Fast`/`Balanced`/`Quality` Speed, Privacy (`Clear History`), About (`FixPop`, `Version 1.0`, MIT attribution, `Copy Diagnostics`, `Guided Setup`) |
| 13 | Onboarding (Step 1) | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt` — Welcome / Add API key step, `Skip for now`, progress dots, `Continue` |
| 14 | Onboarding — Step 2 (1-Row) | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt` — Single `Turn on FixPop` accessibility row via `SetupManager` when restricted settings does not apply (or dismissed), auto-detects live service on `ON_RESUME` |
| 15 | Onboarding — Step 2 (2-Row) | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt` — `Allow Restricted Settings` row shown only when `SetupManager` requires it, exact escape link `"This option isn't on my phone."`, exact `App Info` + `Accessibility Settings` system intents |
| 16 | Onboarding — Step 3 | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/OnboardingScreen.kt` — `Try it` Before (`i has a meeting tommorow?fix`) -> After (`I have a meeting tomorrow.`) card and `Get Started` |
| 17 | History | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HistoryScreen.kt` — Opened from Home; app + relative time, Before -> After previews, D1 meta badge (`command · speed` or `command`), D2 **Copy** button ONLY (no Restore, no Re-run) |
| 18 | History — Empty | **DONE** | `app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HistoryScreen.kt` — Exact empty-state text `"Nothing here yet — the texts you fix will live here."` |

---

## 3. Bundled Fonts & Third-Party Licences

- **Total bundled font asset size**: **350,800 bytes (342.58 KB)** — well under the ~600 KB budget (5 official static TTFs in `app/src/main/res/font/`):
  - `wix_madefor_display_semibold.ttf` — 81.87 KB (600)
  - `instrument_sans_regular.ttf` — 47.48 KB (400)
  - `instrument_sans_medium.ttf` — 47.59 KB (500)
  - `instrument_sans_semibold.ttf` — 47.59 KB (600)
  - `source_code_pro_medium.ttf` — 118.05 KB (500)
- **Third-party licences confirmed in `third_party_licenses/`**:
  - `third_party_licenses/WixMadeforDisplay-OFL.txt` (SIL OFL 1.1 verbatim)
  - `third_party_licenses/InstrumentSans-OFL.txt` (SIL OFL 1.1 verbatim)
  - `third_party_licenses/SourceCodePro-OFL.txt` (SIL OFL 1.1 verbatim)
  - `third_party_licenses/SwiftSlate-MIT-LICENSE.txt` (upstream MIT License verbatim, `Copyright (c) 2026 Musheer Alam`)

---

## 4. Playground Option Built

- **Full `Commands — Playground` screen built** (`app/src/main/java/com/abirhasanakib/fixpop/ui/screen/PlaygroundPanel.kt`), NOT the fallback inline panel.
- Every testable command's `Test` button on `CommandsScreen.kt` pre-selects that trigger in `CommandsViewModel.kt` and switches directly into Playground to run real transformations through the existing engine path.

---

## 5. D1 Confirmation (`ReplacementHistoryEntry.speedMode`)

- Added nullable `val speedMode: SpeedMode? = null` to `ReplacementHistoryEntry` in `app/src/main/java/com/abirhasanakib/fixpop/engine/EngineStateRepository.kt`.
- New AI replacement entries automatically record the active `modelPreferences.getSpeedMode()` (static/local snippet replacements record `null`).
- Legacy persisted JSON entries missing `speedMode` deserialize cleanly as `null`, and `HistoryScreen.kt` displays `"command · speed"` when non-null and `"command"` only when `null`.
- Verified by unit tests in `app/src/test/java/com/abirhasanakib/fixpop/engine/EngineStateAndSetupTest.kt`.

---

## 6. Settings Behaviour & Privacy Inventory (Decision D4)

| Section | Row | Status | Reason / Engine Backing |
|---|---|---|---|
| **Model** | Provider & live Model Picker (`ModelCatalog`) + Refresh models | **BUILT** | Backed by `KeyManager`, `ModelPreferences`, `ModelCatalog`, `AiProviderClient` |
| **Writing** | Speed (`Fast` / `Balanced` / `Quality`) | **BUILT** | Backed by `ModelPreferences.setSpeedMode()` |
| **Writing** | Writing Modes | **OMITTED** | Cut by user (7 Dec 2026) |
| **Behaviour** | Trigger Symbol (`?` / `/`) | **OMITTED** | `TriggerEngine` hardcodes `?`/`/` with no preference store |
| **Behaviour** | Preview Before Replace | **OMITTED** | Explicitly forbidden (no Preview feature, no overlay permission) & no engine backing |
| **Privacy** | Clear History | **BUILT** | Backed by `EngineStateRepository.clearHistory()` (with confirmation dialog) |
| **Privacy** | Save History toggle | **OMITTED** | Engine always records bounded 50-entry history; no opt-out flag |
| **Privacy** | Excluded Apps (Blacklist) | **OMITTED** | Explicitly forbidden by capability gate (no blacklist UI) |
| **About** | FixPop + `Version 1.0` + MIT attribution + `Copy Diagnostics` + `Guided Setup` | **BUILT** | Backed by `ServiceDiagnostics.exportReport()` and Onboarding route |
| **About** | Check for updates | **OMITTED** | No update checker or endpoint in engine |

---

## 7. Definitive Same-ID Upgrade Preservation Result

- **PASSED** on API 34 Pixel 6 emulator in CI run [`47904044015`](https://github.com/abir-bhab/TextFix/actions/runs/47904044015) (`SameIdUpgradeProofTest`):
  1. Installed the finished `FixPop-Debug-APK` (`com.abirhasanakib.fixpop.debug`).
  2. Seeded an encrypted API key (`KeyManager`), a custom AI command (`?upgcmd`), and a custom snippet (`?upgsnip`).
  3. Reinstalled the **same** build over it via `adb install -r`.
  4. Verified all three (encrypted key, custom command, and snippet) survived intact.

---

## 8. Launcher Icon Confirmation

- **Original source stored at**: `design/icon-source.png` (1024×1024 lossless PNG converted from uploaded image).
- **Adaptive icon**:
  - Background colour `#0B0B0E` in `app/src/main/res/values/ic_launcher_background.xml`.
  - Cropped full-bleed split-card artwork centered strictly inside the 66dp adaptive safe zone (`30.50dp` max radial extent on 108dp canvas) across `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.png`.
  - `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` & `ic_launcher_round.xml` wired to `@color/ic_launcher_background` and `@mipmap/ic_launcher_foreground`.
- **Legacy mipmaps**: Generated `ic_launcher.png` and circular `ic_launcher_round.png` across all 5 densities (`mdpi` through `xxxhdpi`); removed obsolete `app/src/main/res/drawable/ic_launcher_foreground.xml`. Manifest `@mipmap/ic_launcher` and `@mipmap/ic_launcher_round` preserved. Zero non-launcher raster images in `res/drawable*`.

---

## 9. Deviations from Stitch Design (and Why)

1. **App name (`FixPop`)**: Every `"TextFix"` slot in Stitch rendered as `"FixPop"` (and import error updated to `"This is not a valid FixPop commands file."` per user-approved rename deviation).
2. **Bottom navigation tab order**: Built as `Home, Commands, Keys, Settings` (matching the user prompt) instead of Stitch HTML's `Home, Keys, Commands, Settings`.
3. **D1 (`speedMode` on History)**: Added nullable `speedMode` on `ReplacementHistoryEntry` so new entries display `command · speed` truthfully and legacy entries (`null`) display `command` only.
4. **D2 (History Copy-only)**: Built only the `Copy` button on history cards — omitted `Restore` and `Re-run` (pre-approved; entries store 180-char previews) and omitted top-right in-app `Undo`/`Redo` buttons (cannot mutate external app text fields).
5. **D3 (Add Custom Command — no Speed field)**: Omitted per-command Speed dropdown since global Speed governs and per-command speed is not persisted.
6. **D4 (Settings Behaviour/Privacy/About pruning)**: Omitted unbacked/forbidden rows (`Trigger Symbol`, `Preview Before Replace`, `Save History`, `Excluded Apps`, `Check for updates`) and kept `Clear History`, `Copy Diagnostics`, `Guided Setup`, `"Version 1.0"`, and required MIT attribution line.
7. **Built-in commands `Test` button**: Shown on `?fix` (AI transform); omitted on `?cut`, `?undo`, and `?redo` because those are local accessibility editor actions rather than AI text transforms testable in Playground.

---

## 10. What Remains / Needs an On-Phone Check

Nothing remains unbuilt or failing in CI (`feat/ui-build` is ready for review/merge when you choose). The following items still need a **physical on-phone check** (install `FixPop-Debug-APK` from CI run [`47904044015`](https://github.com/abir-bhab/TextFix/actions/runs/47904044015)):

1. **Launcher icon visual check**: Verify adaptive icon crop/masking across your phone's launcher shape (circle/squircle/rounded-square) and app drawer.
2. **Onboarding Step 2 adaptive flow**: Confirm on Android 13+ sideloaded install that the 2-row `Allow Restricted Settings` step appears, `Open App Info` and `Open Accessibility Settings` jump to the exact OEM screens, `"This option isn't on my phone."` transitions cleanly to 1-row, and enabling FixPop auto-detects on resume.
3. **Real API key + live model picker + Playground**: Add a real key on Keys, confirm `"•••••••• XXXX"` masking and `Working` badge, scroll through the full live fetched `ModelCatalog` list in Settings, and run a real command test in Playground.
4. **Export / Import JSON via Android SAF**: Export `fixpop-commands.json`, verify zero keys inside the JSON, import a valid file and an invalid file (confirm `"This is not a valid FixPop commands file."`), and test `Restore default commands`.
5. **End-to-end live typing + History**: Trigger `?fix` in a real messaging/notes app, return to Home to verify `"Last worked … · App"` and Today's Limit counter, then open History to verify `command · speed` and `Copy`.
