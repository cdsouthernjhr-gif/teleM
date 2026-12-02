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
