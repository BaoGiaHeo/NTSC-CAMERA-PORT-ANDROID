# NTSC CAMERA PORT ANDROID

**Author:** baoaka06  
**Version:** 1.0.0  
**Repository visibility:** Public

## Build the APK with GitHub Actions

The Android project is stored directly in this repository. Every push to `main` that changes the app source or build configuration starts the APK workflow.

1. Open the **Actions** tab.
2. Select **Build Android APK**.
3. Open the latest run and wait for the job to finish.
4. When it succeeds, open **Artifacts** and download `ntsc-camera-port-android-1.0.0-debug`.
5. Extract the ZIP and install `app-debug.apk` on an Android device. This is a debug build, so Android may ask you to allow installation from the browser or file manager.

You can also use **Actions → Build Android APK → Run workflow** to start a build manually.

## App details

- Landscape-only retro VHS camera UI prototype.
- Settings language options: Vietnamese, English, and Japanese.
- Author credit shown in Settings: **baoaka06**.
- Battery percentage is read from Android's BatteryManager.
- UI includes OSD 1 / OSD 2 settings, LP standby, SP recording-timer display, and pale-green Night Vision styling.

**Scope of version 1.0.0:** This is a UI/WebView prototype with an intentionally blank preview area. Real camera preview, photo capture, video recording, NTSC processing, and embedding OSD into exported media are not implemented yet. The generated APK will therefore install and display the prototype UI; it is not yet a functioning camera app.

## Copyright and permitted use

Copyright © 2026 **baoaka06**. All rights reserved for the first-party app code, UI, design, and project materials.

**Personal, non-commercial use only.** Without prior written permission from the copyright holder, you may not sell, rent, sublicense, commercially exploit, or include this app in a paid or revenue-generating product. You may not present this app, its original code/UI, or a derivative as a product or work created by you. Do not rebrand the app, remove the author credit, or remove copyright notices.

Third-party components retain their own licences. These first-party app restrictions do not replace or override third-party licence rights. See `LICENSE` and `NOTICE` for details.
