# NTSC Cam Beta 1.2

A VHS-camcorder-inspired Android camera interface built on the existing NTSC Android project.

## UI layout
- Left control rail: configuration and physical-style zoom rocker.
- Center: 4:3 camera preview with VCR OSD composited as a preview overlay.
- Narrow side strip: aspect ratio, tuning, frame-rate and resolution indicators.
- Right rail: camera switch, flash, shutter, photo/video mode and filter controls.
- Import control removed from the camera screen.

## Gestures and controls
- Hold **T** to zoom in.
- Hold **W** to zoom out.
- Swipe upward over the preview to increase Tracking and Composite Noise.
- Swipe downward over the preview to decrease both effects.
- Zoom remains limited by the active camera's reported maximum.

## VHS presentation
- VCR OSD Mono typeface.
- Cassette/battery and TBC indicators, LP and recording timer, TAPE label, date/time and camera status.
- Optional low-level VHS tape hiss ambience, plus short UI/shutter sound effects.
- OSD is displayed over the live preview. It is not yet burned into saved still photos or video.

## Notes
- Available lens, zoom, resolution and frame rate depend on the device camera hardware.
- VHS hiss is generated as a local audio asset and does not require network access.
- Developer credit: Baoaka06.
