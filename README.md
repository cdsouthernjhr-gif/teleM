# SMART IPTV MULTIPLAYER

A native **Kotlin** IPTV and streaming player for **Android TV, TV boxes, phones and tablets**. The minimum supported version is **Android 6.0 (API 23)**.

It plays playlists you are authorised to use, plus a built-in list of tested free-to-air channels from Malaysia, Indonesia and Singapore. It is a media player, not a content service: no pirated lists, no DRM circumvention and no raw DRM keys.

| | |
|---|---|
| Engine | AndroidX Media3 ExoPlayer 1.5.1 (HLS, DASH, MPEG-TS, MP4, MKV, audio), one shared player instance |
| Playlists | M3U/M3U8, JSON, MPD, PLS, XSPF, direct stream URL, Xtream Codes account. Sources: URL, local file or USB (document picker), pasted text |
| Data | Room/SQLite (13 entities, migrations from v1), streaming parsers, batched transactional imports |
| Screens | Home, Live TV (categories \| channels \| preview + Now/Next), Movies, Series, Radio, EPG Guide, Favorites, Recently Played, Playlist Manager, Settings, DRM report |
| EPG | XMLTV (also `.gz`) and JSON, remote URL or local file, auto-refresh, search, reminders, catch-up |
| DRM | Official MediaDrm/Media3 only (Widevine, PlayReady, ClearKey via a licence server). Device and manifest compatibility report |
| Channel check | Online/offline status for every live channel and radio station, in the built-in list **and** user playlists. Coloured dot per channel (Live TV, Radio, Favorites), per-playlist summary, "Check channels" / "Check all", optional daily check, optional hiding of offline channels. A real check, not HTTP 200: HLS must load the newest segment, audio/TS must deliver data. Real playback also updates the status |
| Captions (CC) | Experimental live captions for every channel, made on the device from the audio with whisper.cpp: original language, English, or Bahasa Melayu (on-device English→Malay T5 model). One-time downloads: speech model 31–182 MB, Malay translation pack 91 MB. See [docs/CAPTIONS.md](docs/CAPTIONS.md) |
| TV | D-pad focus, ▲▼/CH± zapping, number entry, Leanback launcher banner |

## Build

```bash
./gradlew testDebugUnitTest lintRelease assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. On Windows, use `build.ps1`.

GitHub Actions builds `SMART_IPTV_MULTIPLAYER.apk` on every push, and **Actions → Release APK** publishes a GitHub Release.

## Documentation

| | |
|---|---|
| [docs/INSTALL.md](docs/INSTALL.md) | Install on TV box or phone, build from source, signing |
| [docs/ROADMAP.md](docs/ROADMAP.md) | The 10 development phases and their status |
| [docs/DEPENDENCY_REPORT.md](docs/DEPENDENCY_REPORT.md) | Environment audit and API 23 dependency compatibility |
| [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) | Device compatibility matrix (API level vs hardware) |
| [docs/CAPTIONS.md](docs/CAPTIONS.md) | Live captions: how they work, models, what was tested |
| [docs/LIMITATIONS.md](docs/LIMITATIONS.md) | Known limitations and the fallback for each |
| [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) | Architecture, modules, adding parsers, DB migrations, tests |
| [docs/DATABASE.md](docs/DATABASE.md) | Managing the built-in channel list (`database/`) |
| [docs/STREAM_VERIFICATION.md](docs/STREAM_VERIFICATION.md) / [docs/SOURCES.md](docs/SOURCES.md) | How built-in links are verified, and their sources |
