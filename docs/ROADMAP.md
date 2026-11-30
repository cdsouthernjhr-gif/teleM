# Implementation roadmap and status

| Phase | Content | Status |
|---|---|---|
| 1 | Project setup, dependency audit ([report](DEPENDENCY_REPORT.md)) | ✅ Builds; lint clean |
| 2 | Room database (12 entities, indices, FKs, Flow DAOs), `UnifiedChannel` | ✅ |
| 3 | Parsers (M3U/M3U8, JSON, MPD, PLS, XSPF, direct, Xtream) and Playlist Manager (add, edit, rename, delete, enable, refresh, auto-refresh, merge, duplicates, import/export, document picker/USB, streaming parse) | ✅ Unit and Robolectric tests |
| 4 | Streaming engine: single `PlayerManager`, per-item headers, retry/back-off, live edge, network recovery, track selection, aspect ratio, decoder mode, buffering profiles, stats | ✅ No device test yet (see COMPATIBILITY) |
| 5 | Live TV 3-pane UI, D-pad focus, zapping, channel number entry, full-screen player | ✅ UI smoke test (Robolectric API 23) |
| 6 | EPG: XMLTV (gz) and JSON, mapping, now/next, search, reminders, auto-refresh, caching | ✅ |
| 7 | Movies, Series (lazy Xtream episodes, resume), Radio (background media session) | ✅ |
| 8 | DRM detection and compatibility report; official licence-server playback; catch-up | ✅ Evaluator tested; real DRM playback not device-tested |
| 9 | Performance: bounded caches, DB paging, background parsing, low-memory release, single decoder | ✅ Implemented; memory not measured on hardware |
| 10 | Tests, CI, APK, docs | ✅ 32 JVM/Robolectric tests; APK by GitHub Actions |

"✅" means implemented and covered by automated tests on the JVM or Robolectric (Android 6 / API 23 runtime). Testing on real TV boxes is still to be done; see [COMPATIBILITY.md](COMPATIBILITY.md).
