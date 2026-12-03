# NTSC CAMERA PORT ANDROID

**Version:** 1.3.1  
**Author:** baoaka06  
**Repository:** Public

A landscape-only VHS-style Android camera app prototype using CameraX and the native `ntsc-rs 0.9.7` image-processing core.

## Version 1.3.1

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
- OSD 1 and OSD 2 use larger Real VHS typography and are drawn by CameraX on the live preview and recorded MP4 frames.
- Realtime VHS pass on preview and MP4: scanlines, chroma streaks and tape noise, with strength and VHS/Clean/Reset controls.
- Recent-media Album replaces Import and lists the latest 24 photos/videos created by the app, with thumbnails and open-in-app support.
- Safer camera controls: asynchronous zoom/torch error handling, guarded camera switching, and surfaced errors instead of uncaught WebView bridge calls.
- Filter strength control with Reset.
- Settings languages: Vietnamese, English, and Japanese.
- Author credit in Settings: **baoaka06**.
- Generated NTSC-themed Android launcher icon.

## Known limitations of 1.3.1

The preview and MP4 path receive a realtime CameraX overlay pass for scanlines, chroma streaks and tape noise, and OSD is composited into the MP4. This visual overlay is a realtime VHS approximation; the full ntsc-rs signal/noise processor is still applied to captured still photos only, not every video pixel. Camera switching recreates CameraX effects after unbinding to avoid reusing a closed effect. Fisheye still requires the Android camera HAL to expose an actual rear ultra-wide logical or physical camera ID.

The zoom slider is limited by the camera's reported hardware range and capped at 24x. Rapid slider updates are throttled before reaching CameraX. Some devices expose a lower optical/digital maximum or do not provide an ultra-wide lens. The Album currently lists the recent media created by this app, not every item from the device's entire gallery.
  
## Build APK with GitHub Actions

1. Open the [Actions tab](https://github.com/BaoGiaHeo/NTSC-CAMERA-PORT-ANDROID/actions).
2. Select **Build Android APK**.
3. Open the latest successful run.
4. Download the artifact `ntsc-camera-port-android-1.3.1-debug`.
5. Extract the ZIP and install `app-debug.apk` on Android. This is a debug APK; Android may ask to allow installation from your browser or file manager.

A push to `main` that changes source, app resources, the build workflow, or encoded app assets starts a new build. The workflow builds the Rust NTSC native library for ARM64, ARMv7 and x86_64 before assembling the APK.

## Copyright and use restrictions

Copyright © 2026 **baoaka06**. All rights reserved for the first-party app source, interface, design and project materials.

**Personal, non-commercial use only.** Without prior written permission from the copyright holder, you may not sell, rent, sublicense, commercially exploit, or include this app in a paid or revenue-generating product. You may not claim this app, its first-party source/UI, or a derivative as a product or work created by you. Do not rebrand the app, remove the author credit, or remove copyright notices.

Third-party software and font files retain their own licences. These app-specific restrictions apply only to first-party materials and do not override rights granted by upstream licences. See [LICENSE](LICENSE) and [NOTICE](NOTICE). The Real VHS Font archive supplied for this project declares **Freeware, Non-Commercial**.
