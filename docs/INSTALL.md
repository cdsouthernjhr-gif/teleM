# Installation

## Install the APK

1. Download **SMART_IPTV_MULTIPLAYER.apk** from the repository's **Releases** page, or from the **Actions → Build APK** artifact.
2. Install it using one of these:
   - **Android TV box:** enable *Developer options → USB/Network debugging*, then from a computer run:

     ```bash
     adb connect <TV-IP>:5555
     ```

     ```bash
     adb install -r SMART_IPTV_MULTIPLAYER.apk
     ```

   - **USB stick:** copy the APK and open it with a file manager. Allow "Unknown sources" for that file manager.
   - **Phone:** open the downloaded APK and allow installs from your browser or file app.
3. The app appears on the Android TV home row (banner) and in the phone launcher.

On first start, the built-in list of tested free-to-air channels is loaded from GitHub. If GitHub cannot be reached, the copy inside the APK is used. Add your own playlists in **Playlist Manager**.

## Remote control

| Key | Effect |
|---|---|
| D-pad / OK | Move focus / open |
| ▲▼ (player, controls hidden), CH+/CH− | Change channel |
| 0–9 | Enter a channel number |
| OK (player) | Show controls |
| MENU / INFO (player) | Audio, subtitles, quality, aspect ratio, statistics, DRM report, go live, favourite |
| BACK | Close panel / leave player / return to Home |

## Build from source

You need JDK 17+ and the Android SDK (platform 35, build-tools 35); Android Studio provides both.

```bash
./gradlew testDebugUnitTest lintRelease assembleRelease
```

The output is `app/build/outputs/apk/release/app-release.apk`. On Windows:

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

This produces `dist\SMART_IPTV_MULTIPLAYER.apk`.

## Release signing (optional)

Without a key, the release APK is signed with the debug key. That is fine for personal use but not for the Play Store. To sign with your own key, first create one:

```bash
keytool -genkey -v -keystore release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias smartiptv
```

Then use it in one of these ways:
- **Locally:** create `key.properties` in the project root with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Never commit it.
- **CI:** add the repository secrets `ANDROID_KEYSTORE_BASE64` (the output of `base64 -w0 release.jks`), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`.
