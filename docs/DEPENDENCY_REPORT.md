# Phase 1: environment audit and dependency report

## Build environment (audited 2026-11-30)

| Item | Found | Used |
|---|---|---|
| JDK | OpenJDK 21.0.12 | Toolchain target JVM 17 (CI uses Temurin 17) |
| Gradle | 8.14.3 installed | Wrapper **8.10.2** (required by AGP 8.7) |
| Android SDK | platform 35, build-tools 35.0.0 | compileSdk 35, targetSdk 35, **minSdk 23** |
| Android Gradle Plugin | — | **8.7.3** (supports compileSdk 35, JDK 17+) |
| Kotlin | 2.0.21 | Kotlin 2.0.21 + KSP 2.0.21-1.0.28 |

All versions live in `gradle/libs.versions.toml` (Gradle Version Catalog).

## API 23 compatibility

The minSdk column was read from each library's `AndroidManifest.xml` inside the published AAR, not assumed.

| Library | Chosen | minSdk | Notes |
|---|---|---|---|
| Media3 ExoPlayer / HLS / DASH / UI / Session / OkHttp DS | **1.5.1** | 21 | Media3 1.9+ raised minSdk to 23 and needs compileSdk 36, so 1.5.1 is the stable choice for AGP 8.7 |
| Room (runtime, ktx, compiler) | **2.6.1** | 21 | Room 2.8.x is minSdk 23 but needs newer AGP/KSP |
| WorkManager | 2.9.1 | 21 | |
| AndroidX core 1.13.1, appcompat 1.7.0, activity 1.9.3, fragment 1.8.5, lifecycle 2.8.7, recyclerview 1.3.2, preference 1.2.1 | | ≤ 21 | |
| Material Components | 1.12.0 | 21 | |
| security-crypto (EncryptedSharedPreferences) | 1.0.0 | **23** | Keystore AES-256; minSdk equals ours |
| Retrofit 2.11 + kotlinx-serialization converter, OkHttp 4.12 | | 21 (OkHttp) | OkHttp 5 is avoided |
| kotlinx-coroutines 1.8.1, kotlinx-serialization 1.7.3 | | JVM | |
| Coil | 2.7.0 | 21 | Image cache bounded to 12% of memory and 80 MB disk |

## API 23 rules enforced in code

- No `java.time`, which needs API 26. EPG times are parsed with a hand-written parser (`EpgTime`), because `SimpleDateFormat` 'X' needs API 24.
- No `registerDefaultNetworkCallback`, which needs API 24. `registerNetworkCallback(NetworkRequest)` is used instead.
- No `Map.putIfAbsent`, which needs API 24 and was caught by lint.
- Widevine **CBCS** requires API 25. The DRM evaluator reports it as unsupported on API 23–24.
- Let's Encrypt (ISRG) roots are bundled through `network_security_config`, because Android 6 lacks them.
- Lint `NewApi` runs in CI and fails the build on any API > 23 call.
