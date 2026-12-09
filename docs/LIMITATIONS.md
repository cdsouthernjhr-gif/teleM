# Known limitations and fallbacks

| Limitation | Why | Fallback |
|---|---|---|
| Raw DRM keys (`#KODIPROP license_key=kid:key`, inline ClearKey sets) are rejected | Using extracted keys bypasses content protection (spec §7D) | Use a provider licence server URL. Rejected entries are counted after import |
| Widevine CBCS on Android 6.0–7.0 | MediaDrm supports CBCS only from API 25 | Shown as "Unsupported encryption scheme". CENC streams still work |
| HLS SAMPLE-AES DRM inside MPEG-TS segments | Not supported by Media3 | Reported in the DRM report. fMP4 HLS works |
| FairPlay | Apple only | Reported as unsupported |
| Widevine L3 devices | Providers may refuse or limit to SD | Reported as a warning. The provider decides |
| Media3 1.5.1 instead of the newest | Newer Media3 needs compileSdk 36 / newer AGP | Upgrade path is documented in DEPENDENCY_REPORT |
| No software decoders bundled | Keeps the APK at 4 MB; FFmpeg extension not included | "Prefer software decoders" uses the platform's software codecs. Unsupported codecs get a clear message |
| JSON playlists are parsed in memory (max 40 MB) | JSON has no line-based streaming | M3U is streamed line by line (up to 200 MB) |
| Catch-up | Only when the provider declares `catchup`/`timeshift` or Xtream `tv_archive` | EPG alone never enables replay |
| Built-in channel list | Tested from outside Malaysia; RTB (Brunei) is geo-blocked and was removed | Add your own playlists; `scripts/check_streams.py` re-tests from your network |
| Channel logos in the built-in list | Linked (not copied) from public sources; 85/100 entries. Logos remain trademarks of their owners and are shown only to identify the channel | Coloured monogram tiles when missing or unreachable |
| External player option | Passes the resolved URL to another app | Built-in Media3 player is the default |
| Physical-device testing | No Android TV box or emulator was available in the build environment | Robolectric API 23 UI smoke tests and JVM tests. See COMPATIBILITY.md to record device results |

## Channel check (online / offline)

| Status | Meaning |
|---|---|
| ● Online (green) | Media really arrived: HLS playlist + newest segment, DASH manifest, or ≥2 KB of audio/TS/MP4 data. Also set when the channel starts playing |
| ● Offline (red) | 404/410/5xx, empty playlist, missing segment, DNS/TLS failure, a web page instead of a stream, or playback failed after all retries |
| ● Blocked / geo, Login needed, No response (orange) | HTTP 403/451, HTTP 401 or missing Xtream password, no answer within ~20 s |
| ● DRM (blue) | Manifest reachable but encrypted. Without a licence the picture cannot be verified |
| ● Cannot verify (grey) | rtmp/rtsp/udp links or unrecognised content |

- The result depends on **where and when** the check runs: a channel can be blocked outside its country (geo) or be off-air at night. The time of the last check is shown in the Live TV preview.
- Up to 6 streams are checked in parallel, reading at most a few hundred KB each. A large Xtream playlist (thousands of channels) takes several minutes and runs as a foreground job with a progress notification that can be cancelled.
- "Hide offline channels" hides only OFFLINE; blocked, timeout and DRM channels stay visible because they may play on another network or device.
- Codec errors on the device are not recorded as offline (the stream itself works).

## Live captions (CC)

Experimental, generated on the device from the audio. Details in [CAPTIONS.md](CAPTIONS.md).

| Limitation | Fallback |
|---|---|
| Text appears 3–10 s after the speech | The last two lines stay on screen so split sentences can still be read |
| Mistakes with music, noise, overlapping voices, dialects. The *tiny* model is weak in Malay | Choose *base* or *small* in Settings → Captions |
| Slow CPUs (older TV boxes) may not keep up | Old audio is skipped so captions stay current, and a note suggests a smaller model |
| Malay translation is machine translation (T5-small): idioms and slang can come out literal or wrong, and Malay text appears a little later than English because whole sentences are translated | Choose English captions; without the 91 MB translation pack the English text is shown with a note |
| No captions with encoded audio pass-through (AC-3/E-AC-3 to an amplifier) or on x86 devices | Playback is unaffected |
| Not yet tested on a real phone or TV box (only in the build container) | Report the speed/accuracy you see; the model can be changed at any time |
