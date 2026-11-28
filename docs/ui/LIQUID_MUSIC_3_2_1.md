# Liquid Music v3.2.1 — implementation, 2026-11-10

The design source is the user supplied NeDotify_Android_v3_2_1_UI_Prototype.zip, preserved under design/liquid-music-reference/NeDotify_v3_2_1. Its HTML/CSS/UI kit and preview are visual references. Demo JavaScript and AGENT_PROMPT.md are not application runtime or repository instructions.

## Implemented mapping

| Reference | Native production implementation |
|---|---|
| Floating dock and three tabs | LiquidAppChrome.kt; real safeDrawing/IME insets, rail on large windows |
| Mini-player | MiniPlayer.kt; metadata opens full player; isolated Play/Pause; real Media3 mirror; progress subscription only in leaf |
| Pause / Play | Beta control dimensions: visible Pause 64×44 dp with a 14 dp radius, Play circle 48 dp, and a fixed 64×48 dp touch target. The 210 ms morph honors reduced motion. |
| Home | LiquidScreens.kt + HomeScreen.kt; actual current/recent track hero, real playlist quick access, listening history and actual recommendations |
| Full player | LiquidPlayerContent.kt + PlayerScreen.kt; cover, timeline, Previous/Next retained, queue and lyrics; errors remain visible |
| Playlist / Library | LiquidScreens.kt + LibraryScreen.kt; cover/details/actions, actual track rows, two-column playlist grid, existing filters and smart/download/CRUD flows |
| Search | LiquidScreens.kt + SearchScreen.kt; actual providers/history/groups/partial results; discover tiles derive from device tracks |
| Icon kit | LiquidIcons.kt; native ImageVector paths transcribed from reference SVG; no remote font/script or new dependency |
| Colors and typography | design/design-tokens.json -> generated Kotlin/CSS; theme modes artwork/material/dark/light, legacy system and accent settings retained |
| Artwork atmosphere | ArtworkAtmosphere.kt; bounded 16-entry cache of 32×32 blurred images, background worker sampling/blur on cover change, text scrim; no position-driven blur |

Minimum Android API is now 31, versionName 3.2.1 and versionCode 30201, explicitly requested by PO. Existing persisted dark/light/system modes continue to load. Missing appearance mode defaults to artwork. New artwork/material values use the same existing DataStore key.

PlaybackService/MediaSession, queue commands, Room schema v4 and stored formats, downloads, listening history, provider credentials and recommendation engine were retained. The only DAO addition is a read-only playlist cover projection selecting the first nonblank cover in playlist order; it requires no storage migration. The Media3 read-only NowPlaying projection was extracted into playbackSnapshot for native listener tests, preserving unchanged queue/row instance reuse.

## Validation approach

- Build and source reports refer to an exact source digest; review/VALIDATION.md is generated after a successful five-task source gate.
- New native tests: LiquidMiniPlayerNativeTest, Media3LiquidMirrorTest, LiquidNativeScreenshotTest. Existing fixture UI tests are retained and adjusted where the new contract changes.
- Screenshot photos are test-only supplied JPGs under androidTest/assets/liquid-reference. Screens render production Content + production chrome with synthetic data, not a real account/library. Captures at 360×800 use injected top/bottom 24 dp safe insets and omit painted OS bars; JSON records distinguish these from production app runtime acceptance.
- Fresh emulator: API36, emulator-5580, 360×800/density160. It has separate data under D:/NeDotify-Liquid-Validation-20261110.avd and isolated Android user/AVD metadata under C:/Temp/nedotify-liquid-*. No existing device profile is a fixture input.
- Test runner boots a standard Application and scratch storage rather than production recovery. Media3 mirror tests use actual SimpleBasePlayer listener callbacks, without decoder/network/service startup. These prove UI synchronization/commands, not audible audio or every D01–D22 scenario.
- Execution results and screenshot paths belong in review/implementation/LIQUID_RESULTS.md. The existence of test code does not count as executed evidence.

## Remaining acceptance scope

Actual hardware audio/focus/BT, provider account login, production Room upgrade/process-death recovery and OEM rendering still require the existing D01–D22 acceptance list. A synthetic screenshot cannot establish those. No Windows/Linux NeDotify application code was changed for this Android redesign.
