# Device compatibility report

The matrix below separates two things:
- **API-level compatibility**: what the code supports, verified by lint and by Robolectric tests on an API 23 runtime.
- **Hardware capability**: decoders, Widevine level and memory. These depend on each device and **have not yet been tested on physical devices**.

## API level

| | Android 6.0 (23) | 7.0 (24) | 7.1 (25) | 8.0–9 (26–28) | 10+ (29+) | Android TV |
|---|---|---|---|---|---|---|
| Install / launch | ✅ minSdk 23 (lint + Robolectric API 23) | ✅ | ✅ | ✅ | ✅ | ✅ Leanback launcher + banner |
| Playlist import (all formats) | ✅ tested on API 23 runtime | ✅ | ✅ | ✅ | ✅ | ✅ |
| Document picker / USB | ✅ (SAF since API 19) | ✅ | ✅ | ✅ | ✅ | ⚠ some TV boxes ship no file picker |
| HLS / DASH / TS / MP4 / MKV | ✅ Media3 1.5.1 | ✅ | ✅ | ✅ | ✅ | ✅ |
| EPG / reminders | ✅ (notification permission requested on 13+) | ✅ | ✅ | ✅ | ✅ | ✅ |
| Subtitles / audio tracks | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Widevine CENC | ✅ if the device has Widevine | ✅ | ✅ | ✅ | ✅ | ✅ |
| Widevine CBCS | ❌ requires API 25, reported as such | ❌ | ✅ | ✅ | ✅ | ✅ |
| PlayReady | device-dependent | | | | | mostly Android TV certified devices |
| FairPlay | ❌ Apple only | | | | | |
| Background radio | ✅ MediaSessionService | ✅ | ✅ | ✅ | ✅ (foreground service type on 14+) | ✅ |
| Let's Encrypt HTTPS | ✅ ISRG roots bundled | ✅ | ✅ | ✅ | ✅ | ✅ |

## Hardware (record results here after testing)

Fill this table on each device. The in-app **Settings → DRM compatibility report** shows that device's DRM schemes, Widevine level, HDCP and decoders.

| Device | Android | Install | Launch | Playlist | HLS | DASH | EPG | Audio | Subtitle | DRM (scheme/level) | Memory (PSS) | Stability |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| _not yet tested_ | | | | | | | | | | | | |

To measure memory, run this while playing:

```bash
adb shell dumpsys meminfo com.smartiptv.multiplayer
```

The target is under 300 MB PSS on 2 GB boxes.
