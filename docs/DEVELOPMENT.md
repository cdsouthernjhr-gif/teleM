# Development guide

## Modules (package `com.smartiptv.multiplayer`)

| Package | Responsibility |
|---|---|
| `model` | `UnifiedChannel`, `StreamType`, `DrmScheme`, `CatchupInfo`, stable ids |
| `playlist.parser` | `FormatDetector` (content sniffing), `M3uParser` (streaming), `JsonPlaylistParser`, `SimpleParsers` (PLS, XSPF, MPD, direct) |
| `playlist.xtream` | Retrofit `XtreamApi`, `XtreamImporter`, credential-free `xtream://` placeholders |
| `data.db` | Room entities, DAOs, `AppDatabase` (schema exported to `app/schemas`) |
| `data.repo` | `PlaylistImporter` (download → temp file → detect → parse → batched transaction), `PlaylistRepository`, `ContentRepository` |
| `epg` | `XmltvParser` (XmlPullParser), `JsonEpgParser`, `EpgTime`, `EpgRepository` (mapping, now/next, search) |
| `player` | `PlayerManager` (single ExoPlayer), `PlaybackResolver`, `StreamProbe`, `PlaybackService` |
| `drm` | `DrmInspector` (manifest), `DeviceDrmProbe` (MediaDrm/MediaCodecList), `DrmCompatibility` (evaluator) |
| `catchup` | `CatchupResolver` (default, append, shift, flussonic, xc) |
| `work` | WorkManager workers (playlist and EPG refresh, reminders) |
| `ui` | Activities and fragments (native Views + RecyclerView) |
| `core` | `Http` (OkHttp with retry), `Settings`, `SecureStore`, `UrlSafety`, `DiagLog` |

## Adding a playlist format

1. Detect it in `FormatDetector.detect`.
2. Write a parser that pushes `UnifiedChannel` into a `ChannelSink`. Stream the input; don't load it into memory if you can avoid it.
3. Dispatch it in `PlaylistImporter.importFile`.
4. Add a test in `app/src/test`.

## Database migrations

1. Bump `version` in `AppDatabase`.
2. Add a `Migration(n, n+1)` to `AppDatabase.MIGRATIONS`.
3. Commit the exported schema JSON from `app/schemas/`.

## Security rules

- Never log URLs or headers without passing them through `UrlSafety.redact`; `DiagLog` does this for you.
- Credentials go only to `SecureStore` (Android Keystore). Room stores `xtream://` placeholders.
- DRM only through `MediaItem.DrmConfiguration` with a licence URL. Never accept key material.

## Tests

```bash
./gradlew testDebugUnitTest
```

This runs the JVM tests plus the Robolectric tests on an API 23 runtime: Room, importer with MockWebServer, Xtream, EPG, and UI smoke.

```bash
./gradlew lintRelease
```

Lint includes the NewApi checks for minSdk 23.

```bash
python3 scripts/validate_db.py
```

Validates the built-in channel list. To re-test its streams, use `scripts/check_streams.py`.
