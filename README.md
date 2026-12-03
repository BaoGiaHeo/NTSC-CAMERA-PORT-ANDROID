# NTSC CAMERA PORT ANDROID

**Version:** 1.2.0  
**Author:** baoaka06  
**Repository:** Public

A landscape-only VHS-style Android camera app prototype using CameraX and the native `ntsc-rs 0.9.7` image-processing core.

## Version 1.2.0

- Requests Android Camera permission when opening the app and microphone permission when video recording needs audio.
- CameraX live preview in the central 4:3 area, with a 16:9 option.
- Photo capture saves to `Pictures/NTSC Camera`.
- MP4 video capture with microphone audio saves to `Movies/NTSC Camera`.
- Zoom uses the active camera's real CameraX zoom range, capped at 24x. Devices may expose a lower hardware maximum.
- Camera switching between rear and front cameras.
- Fisheye mode scans `CameraManager.cameraIdList` and physical camera IDs for an actual rear ultra-wide lens. It binds that camera instead of digitally cropping the main lens. Fisheye is unavailable on devices that do not expose a suitable ultra-wide ID; its optical field of view is shown as approximately 0.5x/0.6x where detected.
- Flash control enables the actual camera torch where supported and applies a pale-green Night Vision preview tint.
- NTSC processing through the bundled JNI bridge to `ntsc-rs` 0.9.7 for captured photos.
- Real VHS Font is packaged in the app and used for OSD.
- OSD 1 and OSD 2 appear on the live preview and are composited into captured photos.
- Filter strength control with Reset.
- Settings languages: Vietnamese, English, and Japanese.
- Author credit in Settings: **baoaka06**.
- Generated NTSC-themed Android launcher icon.

## Known limitations of 1.2.0

The camera preview, photo capture, video capture, audio permission, device camera enumeration, hardware zoom and ultra-wide lens switching are implemented. NTSC processing and OSD are applied to still photos. CameraX video is recorded as MP4 with microphone audio. OSD 1 / OSD 2, battery indicator, SP recording timer, date/time and Real VHS font are composited into MP4 frames through CameraX OverlayEffect. The ntsc-rs signal/noise effect is **not yet applied to the recorded MP4 video**; it is currently applied to captured still photos.

Zoom is limited by the camera's reported hardware range even though the UI maximum is 24x. Fisheye requires the Android camera HAL to expose an ultra-wide logical or physical camera ID; the app will not simulate fisheye with a crop if the lens is unavailable.

The app does not request broad storage access. Import uses Android's document picker, and photos/videos are written through MediaStore.

## Build APK with GitHub Actions

1. Open the [Actions tab](https://github.com/BaoGiaHeo/NTSC-CAMERA-PORT-ANDROID/actions).
2. Select **Build Android APK**.
3. Open the latest successful run.
4. Download the artifact `ntsc-camera-port-android-1.2.0-debug`.
5. Extract the ZIP and install `app-debug.apk` on Android. This is a debug APK; Android may ask to allow installation from your browser or file manager.

A push to `main` that changes source, app resources, the build workflow, or encoded app assets starts a new build. The workflow builds the Rust NTSC native library for ARM64, ARMv7 and x86_64 before assembling the APK.

## Copyright and use restrictions

Copyright © 2026 **baoaka06**. All rights reserved for the first-party app source, interface, design and project materials.

**Personal, non-commercial use only.** Without prior written permission from the copyright holder, you may not sell, rent, sublicense, commercially exploit, or include this app in a paid or revenue-generating product. You may not claim this app, its first-party source/UI, or a derivative as a product or work created by you. Do not rebrand the app, remove the author credit, or remove copyright notices.

Third-party software and font files retain their own licences. These app-specific restrictions apply only to first-party materials and do not override rights granted by upstream licences. See [LICENSE](LICENSE) and [NOTICE](NOTICE). The Real VHS Font archive supplied for this project declares **Freeware, Non-Commercial**.
