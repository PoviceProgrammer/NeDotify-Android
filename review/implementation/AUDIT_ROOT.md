# Root audit verification — 2026-11-11

The redesign baseline is local commit faf070a. Follow-up fixes are a separate working tree. Each source/test/device verdict below is evidence-scoped; implementation is not full Android acceptance.

## Root-owned findings

| ID | Source action | Executed evidence / pending work |
|---|---|---|
| BUG-023 | SDK path uses Java properties escape decoding; catalog check exits 0 explicitly; caller initializes native exit state. Existing temporary local.properties rewrite already restored exact bytes, so the audit claim of permanent replacement is rejected. | Reproduced both original failures. New 13/13 infrastructure cases pass. Fresh Windows PowerShell with SDK env removed: verify.ps1 -Tasks :app:help exits 0 and local.properties SHA-256 is unchanged. Full five-task gate still recorded separately. |
| BUG-026 | Align existing kotlinx.serialization modules to BOM 1.8.1; update actual compile/runtime lock graphs. This is a justified version alignment, not a new serialization subsystem. Android test runtime resolves consistently with the tested APK, so test-only BOM was insufficient; both graphs are aligned. | Dependency graph reports have no FAILED edges after alignment; five native migration tests still pending current APK execution. |
| BUG-053 | Required CI build now runs minifyReleaseWithR8 and retains mapping evidence. Local release assembly/signing-for-test/smoke is separate from publication; AGENTS only restricts publication, not local R8 validation. | Release R8 and native smoke pending. No release publication authorized or attempted. |
| BUG-057 | ListeningReportsDaoTest explicitly returns Unit. Pause checkpoint test drives DualDeckPlayer rather than its private delegate. Playback owner snapshots initial bridge state before handover. | Original audit runtime failures retained as repro evidence; current native run pending. |
| BUG-062 | Generated snapshot will be refreshed after all writers freeze. Provider action publication, effects control calls and removed blocking resolver seam are addressed by feature owners. | Snapshot on redesign baseline passed for 362 files. Current follow-up snapshot pending final source gate. |

## Source check history

- Original Liquid source: debug/release Kotlin, 635 JVM tests, lint 0/8 and instrumentation compile PASS; 362-file snapshot verified.
- Reset regression captured RED: 6 tests / 1 failure, PreferencesResetTest.acknowledgingOneOfTwoDurableNoticesKeepsTheOtherAcrossRestart line42; gradle-4996-073818.log.
- Follow-up JVM run: 664 tests / 1 failure (obsolete SoundCloud fixture URL); both durable-reset tests PASS. Fixture corrected while production URL policy stayed strict. Final full run pending.

## Isolated infrastructure

All emulator state and fixture caches belong to this task. A file-backed Quick Boot RAM image consumed 2.6 GiB on C:. Only task-created scratch artifacts were relocated to D:, and QuickbootFileBacked is disabled for the next run. No production library or desktop profile was deleted or used as a fixture. output is now an ignored workspace junction to D:/NeDotify-Android-Output-20261111, preserving existing download links.

## Release gate

D01-D22 remains the production/hardware/account acceptance contract. Native synthetic tests and captures prove their explicit scenarios only. Actual audible sound, Bluetooth/OEM behavior and personal provider account authorization cannot be inferred from a green compiler or a fixture screenshot.
