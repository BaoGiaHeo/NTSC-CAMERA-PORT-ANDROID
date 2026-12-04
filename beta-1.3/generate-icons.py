from pathlib import Path
from PIL import Image

res = Path("ntsc-android/app/src/main/res")
src = Path("beta-1.3/assets/ic_launcher_foreground.webp")
foreground = Image.open(src).convert("RGBA")

folder = res / "drawable-nodpi"
folder.mkdir(parents=True, exist_ok=True)
foreground.save(folder / "ic_launcher_foreground.webp", "WEBP", quality=92, method=6)

for density, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
    output = res / ("mipmap-" + density)
    output.mkdir(parents=True, exist_ok=True)
    layer = foreground.resize((px, px), Image.Resampling.LANCZOS)
    icon = Image.new("RGBA", (px, px), (5, 7, 10, 255))
    icon.alpha_composite(layer)
    icon.convert("RGB").save(output / "ic_launcher.png", optimize=True)
    icon.convert("RGB").save(output / "ic_launcher_round.png", optimize=True)

adaptive = res / "mipmap-anydpi-v26"
adaptive.mkdir(parents=True, exist_ok=True)
xml = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
</adaptive-icon>
'''
(adaptive / "ic_launcher.xml").write_text(xml)
(adaptive / "ic_launcher_round.xml").write_text(xml)
values = res / "values"
values.mkdir(parents=True, exist_ok=True)
(values / "ic_launcher_background.xml").write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<resources><color name="ic_launcher_background">#05070A</color></resources>\n'
)
print("Generated adaptive icon and all density mipmaps with centered safe-area art.")
