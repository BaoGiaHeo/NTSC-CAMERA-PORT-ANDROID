# Changelog — 1.2.0

- Added CameraX live preview and actual still-photo / MP4 video capture.
- Added Camera and microphone runtime permission flow.
- Added MediaStore photo/video saving and Android document picker access for imported video.
- Added camera ID enumeration and physical ultra-wide lens selection for Fisheye mode.
- Added hardware camera zoom from 1x up to the camera-reported maximum, capped at 24x.
- Added actual torch activation with pale-green Night Vision overlay.
- Integrated ntsc-rs 0.9.7 through a Rust JNI library for captured-photo processing.
- Packaged the user-provided Real VHS font and used it for OSD.
- Added OSD 1/2 preview overlays and composited OSD into photos.
- Added effect-strength control, VHS/Clean presets, Reset, corrected screen proportions, and a new generated launcher icon.
- Added author credit baoaka06 and Vietnamese / English / Japanese settings.

## Limitations
- Recorded MP4 video is captured by CameraX with audio but does not yet contain the NTSC filter or OSD burn-in.
- Fisheye is only available when a rear ultra-wide logical or physical camera ID is exposed by the device.
- Digital zoom is clamped to the real camera hardware maximum.

- Added CameraX OverlayEffect targeted to VIDEO_CAPTURE to burn OSD 1 / OSD 2, battery, SP timer, date/time and Real VHS font into MP4 frames.
- Synced OSD/date toggles from Settings to the recording overlay. NTSC signal/noise processing of video frames remains a future item; still photos are NTSC-processed.


# Changelog — 1.3.1

- Recreate CameraX OverlayEffect and its handler thread after every camera unbind/rebind to prevent reusing a closed effect during camera switching.
- Restore the previous camera/lens when a rebind fails instead of reporting a false successful switch.
- Place the pale-green Night Vision tint above the transparent WebView, constrained to the preview bounds.
- Increase Real VHS OSD typography on preview/video and still photos; widen the fixed OSD 2 zoom indicator.
- Throttle rapid zoom slider events and surface camera-switch/photo-capture failures in the UI.
- Validate JNI NTSC output size before converting it back into a Bitmap.
- Clarify that realtime video uses a CameraX overlay approximation; full ntsc-rs per-pixel video processing is not yet implemented.
