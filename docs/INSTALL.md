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

## Release signing

Android only installs an update when it is signed with the **same key** as the installed app. Otherwise it shows "App not installed – package conflicts with an existing package".

Since **2.1.1**, every build (local and GitHub Actions) is signed with the fixed project key in `signing/smartiptv-release.jks` (certificate SHA-256 `14:75:F5:B9:92:29:66:91:6A:62:40:80:B2:09:8F:F2:E9:25:D0:31:F3:4D:C2:02:5D:92:5D:E2:A7:D6:08:4B`). Releases 2.0.0 and 2.1.0 were signed with throw-away CI debug keys, so they cannot be updated:

1. In the old app: **Playlist Manager → Export** to save your playlists and settings (Xtream passwords are not exported; enter them again afterwards).
2. Uninstall the old SMART IPTV MULTIPLAYER.
3. Install 2.1.1 or newer, then **Playlist Manager → Import** the saved file.

From 2.1.1 on, new versions install over the old one and keep all data.

The key is committed on purpose (personal-use app, chosen by the owner). Because the repository is public, anyone could sign an APK with it: only install APKs from this repository's Releases page.

To use a private key instead, create `key.properties` in the project root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; never commit it) or set the repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Changing the key again means one more uninstall/reinstall.
