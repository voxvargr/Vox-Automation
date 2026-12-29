"""Package approved artwork and render transparent vector icon variants.

Run from the repository root. Requires the FOSS resvg-py/Pillow packages under
build/icon-preview-deps. This does not change manifest, Java, or build settings.
The image is copied byte-for-byte; only Android drawable layout adds safe margins.
"""
import base64
import hashlib
import json
import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parents[1]
V1 = ROOT.parent / "icon-review-v1"
RES = REPO / "app" / "src" / "main" / "res"
sys.path.insert(0, str(REPO / "build" / "icon-preview-deps"))
import resvg_py
from PIL import Image

A = "{http://schemas.android.com/apk/res/android}"
S = "{http://www.w3.org/2000/svg}"
source_svg = ET.parse(V1 / "notification-icon.svg").getroot()
base_paths = [p.get("d") for p in source_svg.iter(S + "path")]
assert len(base_paths) == 3
ARROWS = "M18.2,22.2 V18.4 M17.2,19.4 L18.2,18.4 L19.2,19.4 M21.2,17.9 V22.2 M20.2,21.2 L21.2,22.2 L22.2,21.2"

def write_if_changed(path, content):
    data = content.replace("\n", os.linesep).encode("utf-8") if isinstance(content, str) else content
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)

plain_symbol = (
    '<g fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">'
    + "".join(f'<path d="{p}"/>' for p in base_paths[:2])
    + f'</g><path fill="currentColor" d="{base_paths[2]}"/>'
)
transfer_symbol = (
    plain_symbol
    + f'<path d="{ARROWS}" fill="none" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round"/>'
)
transfer_svg = f'''<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" color="#FFFFFF" role="img" aria-labelledby="title desc">
  <title id="title">Vox transfer notification icon</title>
  <desc id="desc">The complete approved white orbital sphere with small up/down arrows near the lower-right corner; no background or cutout.</desc>
  {transfer_symbol}
</svg>
'''
(ROOT / "notification-icon.svg").write_bytes((V1 / "notification-icon.svg").read_bytes())
(ROOT / "notification-transfer-icon.svg").write_text(transfer_svg, encoding="utf-8")

def native_path(path, width=None):
    attrs = f'android:fillColor="{ "#00000000" if width else "#FFFFFFFF" }"'
    if width:
        attrs += f' android:strokeColor="#FFFFFFFF" android:strokeWidth="{width}" android:strokeLineCap="round" android:strokeLineJoin="round"'
    return f'<path {attrs} android:pathData="{path}" />'

transfer_xml = f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="24" android:viewportHeight="24">
    {native_path(base_paths[0], "1.6")}
    {native_path(base_paths[1], "1.6")}
    {native_path(base_paths[2])}
    {native_path(ARROWS, "1.2")}
</vector>
'''
drawable = RES / "drawable"
drawable.mkdir(parents=True, exist_ok=True)
write_if_changed(drawable / "ic_stat_vox.xml", (V1 / "ic_stat_vox.xml").read_bytes())
(drawable / "ic_stat_vox_transfer.xml").write_text(transfer_xml, encoding="utf-8")
(ROOT / "ic_stat_vox_transfer.xml").write_text(transfer_xml, encoding="utf-8")

# Fractional insets scale with the drawable bounds at every launcher density.
# 18/108 on each side leaves the original artwork in the central 72/108 area.
insets = 'android:insetLeft="16.666667%" android:insetTop="16.666667%" android:insetRight="16.666667%" android:insetBottom="16.666667%"'
write_if_changed(drawable / "ic_launcher_foreground.xml", f'''<?xml version="1.0" encoding="utf-8"?>
<inset xmlns:android="http://schemas.android.com/apk/res/android" {insets}>
    <bitmap android:src="@drawable/ic_launcher_artwork" android:gravity="fill" android:filter="true" />
</inset>
''')
write_if_changed(drawable / "ic_launcher_background.xml", '''<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <solid android:color="#030305" />
</shape>
''')
write_if_changed(drawable / "ic_launcher_monochrome.xml", f'''<?xml version="1.0" encoding="utf-8"?>
<inset xmlns:android="http://schemas.android.com/apk/res/android" {insets}
    android:drawable="@drawable/ic_stat_vox" />
''')
art_dest = RES / "drawable-nodpi" / "ic_launcher_artwork.png"
art_dest.parent.mkdir(parents=True, exist_ok=True)
write_if_changed(art_dest, (V1 / "app-icon-master.png").read_bytes())
assert art_dest.read_bytes() == (V1 / "app-icon-master.png").read_bytes()
for api in (26, 33):
    directory = RES / f"mipmap-anydpi-v{api}"
    directory.mkdir(parents=True, exist_ok=True)
    themed = '\n    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />' if api == 33 else ""
    adaptive = f'''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />{themed}
</adaptive-icon>
'''
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        write_if_changed(directory / name, adaptive)

# Independently compare SVG and Android geometry; the globe stays complete.
native = ET.parse(drawable / "ic_stat_vox_transfer.xml").getroot()
assert [p.get(A + "pathData") for p in native.iter("path")] == base_paths + [ARROWS]
assert list(native.iter("clip-path")) == []
assert len(native.findall("path")) == 4
assert (drawable / "ic_stat_vox.xml").read_bytes() == (V1 / "ic_stat_vox.xml").read_bytes()
render_checks = {}
for stem in ("notification-icon", "notification-transfer-icon"):
    for size in (24, 48, 512):
        target = ROOT / f"{stem}-{size}.png"
        target.write_bytes(resvg_py.svg_to_bytes(svg_path=str(ROOT / f"{stem}.svg"), width=size, height=size))
        with Image.open(target) as im:
            assert im.mode == "RGBA"
            alpha = im.getchannel("A")
            assert all(alpha.getpixel(p) == 0 for p in ((0, 0), (0, size - 1), (size - 1, 0), (size - 1, size - 1)))
            assert alpha.getpixel((size // 2, size // 2)) > 200
            assert all(r == g == b == 255 for r, g, b, a in im.getdata() if a)
            bounds = alpha.getbbox()
            assert min(bounds[:2]) >= size * .04 and max(bounds[2:]) <= size * .96
            render_checks[f"{stem}-{size}"] = {"bounds": bounds, "transparent_fraction": round(sum(a == 0 for a in alpha.getdata()) / (size * size), 4)}

art = base64.b64encode(art_dest.read_bytes()).decode("ascii")
sheet = f'''<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="1120" height="790" viewBox="0 0 1120 790">
<defs>
  <symbol id="plain" viewBox="0 0 24 24">{plain_symbol}</symbol>
  <symbol id="transfer" viewBox="0 0 24 24">{transfer_symbol}</symbol>
  <image id="art" width="320" height="320" xlink:href="data:image/png;base64,{art}"/>
  <clipPath id="circle"><circle cx="160" cy="160" r="160"/></clipPath>
  <clipPath id="round"><rect width="320" height="320" rx="74"/></clipPath>
  <clipPath id="squircle"><path d="M160 0C290 0 320 30 320 160C320 290 290 320 160 320C30 320 0 290 0 160C0 30 30 0 160 0Z"/></clipPath>
</defs>
<rect width="1120" height="790" fill="#10151c"/>
<g font-family="Segoe UI, sans-serif">
<text x="42" y="48" fill="#f4f6f8" font-size="26" font-weight="600">Vox Automation · Approved icons and transfer badge</text>
<text x="42" y="78" fill="#9caabd" font-size="15">Original app artwork preserved · transparent native notification vectors</text>
<text x="42" y="122" fill="#ffbd60" font-size="18" font-weight="600">APP ICON</text>
<text x="403" y="122" fill="#ffbd60" font-size="18" font-weight="600">PLAIN STATUS</text>
<text x="760" y="122" fill="#ffbd60" font-size="18" font-weight="600">TRANSFER STATUS</text>
<rect x="40" y="140" width="324" height="300" rx="20" fill="#191f29"/>
<rect x="394" y="140" width="324" height="300" rx="20" fill="#191f29"/>
<rect x="748" y="140" width="332" height="300" rx="20" fill="#191f29"/>
<g transform="translate(82 165) scale(.75)" clip-path="url(#round)"><use xlink:href="#art"/></g>
<use xlink:href="#plain" x="436" y="165" width="240" height="240" color="#ffffff"/>
<use xlink:href="#transfer" x="794" y="165" width="240" height="240" color="#ffffff"/>
<text x="42" y="476" fill="#e7ebf0" font-size="16" font-weight="600">Launcher mask previews</text>
<g transform="translate(52 497) scale(.27)" clip-path="url(#circle)"><use xlink:href="#art"/></g>
<g transform="translate(162 497) scale(.27)" clip-path="url(#round)"><use xlink:href="#art"/></g>
<g transform="translate(272 497) scale(.27)" clip-path="url(#squircle)"><use xlink:href="#art"/></g>
<g fill="#9caabd" font-size="13" text-anchor="middle"><text x="95" y="607">Circle</text><text x="205" y="607">Rounded square</text><text x="315" y="607">Squircle</text></g>
<text x="403" y="476" fill="#e7ebf0" font-size="16" font-weight="600">Actual 24 px · plain / transfer</text>
<rect x="403" y="497" width="677" height="48" rx="12" fill="#090b10"/>
<text x="423" y="528" fill="#ffffff" font-size="17">9:41</text>
<use xlink:href="#plain" x="486" y="509" width="24" height="24" color="#ffffff"/>
<use xlink:href="#transfer" x="530" y="509" width="24" height="24" color="#ffffff"/>
<text x="584" y="527" fill="#9caabd" font-size="14">General notifications / files and call transcripts</text>
<rect x="403" y="560" width="677" height="48" rx="12" fill="#ecf0f5"/>
<text x="423" y="591" fill="#12151b" font-size="17">9:41</text>
<use xlink:href="#plain" x="486" y="572" width="24" height="24" color="#12151b"/>
<use xlink:href="#transfer" x="530" y="572" width="24" height="24" color="#12151b"/>
<text x="584" y="590" fill="#394552" font-size="14">Android applies the foreground tint</text>
<text x="42" y="660" fill="#c4cdd8" font-size="15">Transfer arrows: no background, full globe, small clear gap near the bottom-right corner.</text>
<text x="42" y="688" fill="#9caabd" font-size="14">Adaptive launcher: original artwork at 72/108 size; monochrome theme uses the approved globe.</text>
<path d="M42 718H1078" stroke="#2e3948"/>
<text x="42" y="754" fill="#c4cdd8" font-size="14">Host-rendered artwork preview · Android rendering and phone behavior require separate checks</text>
</g></svg>'''
(ROOT / "icon-preview.svg").write_text(sheet, encoding="utf-8")
(ROOT / "icon-preview.png").write_bytes(resvg_py.svg_to_bytes(svg_string=sheet))

with Image.open(art_dest) as im:
    # Bound meaningful bright-gold subject pixels inside the 66dp safe circle.
    max_radius = 0
    for y in range(im.height):
        for x in range(im.width):
            r, g, b = im.getpixel((x, y))[:3]
            if r > 100 and r > b * 1.6 and g > b * 1.25:
                dx = (x + .5 - im.width / 2) / im.width * 72
                dy = (y + .5 - im.height / 2) / im.height * 72
                max_radius = max(max_radius, (dx * dx + dy * dy) ** .5)
    assert max_radius < 33, max_radius

resource_paths = [drawable / n for n in ("ic_stat_vox.xml", "ic_stat_vox_transfer.xml", "ic_launcher_foreground.xml", "ic_launcher_background.xml", "ic_launcher_monochrome.xml")]
resource_paths += [art_dest]
resource_paths += [RES / f"mipmap-anydpi-v{api}" / name for api in (26, 33) for name in ("ic_launcher.xml", "ic_launcher_round.xml")]
report = {
    "approved_app_image_byte_identical": True,
    "approved_plain_vector_byte_identical": True,
    "svg_android_transfer_geometry_identical": True,
    "transfer_has_background_or_cutout": False,
    "transfer_arrow_stroke_width_px": 1.2,
    "transfer_arrow_layout": {"up_tip": [18.2, 18.4], "down_tip": [21.2, 22.2], "minimum_edge_padding_px": 1.2},
    "launcher_artwork_fraction": "72/108",
    "launcher_gold_subject_max_radius_dp": round(max_radius, 3),
    "launcher_safe_circle_radius_dp": 33,
    "notification_render_checks": render_checks,
    "evidence": "Host resvg rendering and resource geometry checks; not Android/device proof",
    "sha256": {str(p.relative_to(REPO)).replace('\\', '/'): hashlib.sha256(p.read_bytes()).hexdigest() for p in resource_paths},
}
(ROOT / "verification.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
