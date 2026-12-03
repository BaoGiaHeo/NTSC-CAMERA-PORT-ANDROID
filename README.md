# NTSC CAMERA PORT ANDROID

**Author: baoaka06**  
**Version: 1.0.0**  
**Visibility: Public**

## Build APK with GitHub Actions

This repository is prepared to build the Android debug APK on GitHub-hosted runners. No Android Studio or computer is required on your phone.

1. Download **NTSC-CAMERA-PORT-ANDROID-1.0.0-UPDATED.zip** from the ChatGPT conversation.
2. In this repository, choose **Add file → Upload files**.
3. Upload that ZIP file itself to the repository root. Keep the filename exactly:
   `NTSC-CAMERA-PORT-ANDROID-1.0.0-UPDATED.zip`
4. Commit the upload to the `main` branch.
5. Open **Actions → Build Android APK**. The upload triggers the workflow automatically.
6. When the run succeeds, download the artifact **ntsc-camera-port-android-1.0.0-debug**, extract it, and install `app-debug.apk`.

You can also start the workflow manually from **Actions → Build Android APK → Run workflow** after uploading the source archive.

## App details

- Landscape-only retro VHS camera UI prototype.
- Settings language options: Vietnamese, English, and Japanese.
- Author credit shown in Settings: **baoaka06**.
- Real device battery percentage is read from Android BatteryManager.
- OSD 1 / OSD 2 layout samples, LP standby, SP recording timer, and pale-green Night Vision UI.

**Important:** Version 1.0.0 is a UI/WebView prototype. The camera preview is intentionally blank. Real photo capture, video recording, NTSC processing, and burning OSD into exported media are not yet implemented.

## Copyright and permitted use

Copyright © 2026 **baoaka06**. All rights reserved for the original app code, UI, design, and project materials.

Personal, non-commercial use only. You may not sell, rent, sublicense, commercially exploit, or include this app in a paid or revenue-generating product without prior written permission. You may not claim this app, its original code/UI, or a derivative as a product or work created by you. Do not rebrand the app, remove the author credit, or remove copyright notices.

Third-party components retain their own licences. The app-specific restrictions do not replace or override third-party licence rights. See the full `LICENSE`, `NOTICE`, and `THIRD_PARTY_LICENSES/` documents inside the source archive.
