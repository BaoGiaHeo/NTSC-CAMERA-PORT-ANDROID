# NTSC Cam Beta 1.3

## Main updates
- OSD no longer displays HI-FI, TAPE, zoom magnification or camera ID labels.
- OSD mode cycles in this order: **OSD 1 full** → **OSD 2 date/time only** → **OSD OFF** → repeat.
- OSD is composited into the processed RGBA frame, so it appears in the live preview, saved still photos and recorded videos.
- T/W press-and-hold zoom uses a software crop with filtered bitmap sampling and per-frame easing, rather than stepping the camera hardware zoom by one pixel.
- Flash control cycles Flash OFF → Flash ON → Night Vision → Flash OFF.
- Night Vision uses a raised pale-green monochrome grade, not dark green.
- VHS ambience is generated continuously through a streaming AudioTrack with live random tape hiss and motor noise; it does not replay a short looped WAV.
- New generated NTSC/VHS launcher artwork is packaged as an adaptive icon plus legacy density mipmaps.

## OSD
Full mode: cassette, battery, TBC, LP, recording timer, date and time.
OSD 2: date and time only.
Off: no OSD content.

Developer credit: Baoaka06.
