"""Render review layouts from original artwork and the native vector proposal.

Uses FOSS resvg-py for SVG rendering and Pillow only for pixel inspection.
Run from the repository root after installing these into build/icon-preview-deps.
"""
import base64
import hashlib
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parents[1] / "build" / "icon-preview-deps"))
import resvg_py
from PIL import Image

SVG = "{http://www.w3.org/2000/svg}"
ANDROID = "{http://schemas.android.com/apk/res/android}"
svg = ET.parse(ROOT / "notification-icon.svg").getroot()
vector = ET.parse(ROOT / "ic_stat_vox.xml").getroot()
paths = list(svg.iter(SVG + "path"))
native_paths = list(vector)
assert len(paths) == len(native_paths) == 3
assert all(a.get("d") == b.get(ANDROID + "pathData") for a, b in zip(paths, native_paths))
assert vector.get(ANDROID + "viewportWidth") == "24"
assert vector.get(ANDROID + "viewportHeight") == "24"
for p in native_paths[:2]:
    assert p.get(ANDROID + "fillColor") == "#00000000"
    assert p.get(ANDROID + "strokeColor") == "#FFFFFFFF"
    assert p.get(ANDROID + "strokeWidth") == "1.6"
assert native_paths[2].get(ANDROID + "fillColor") == "#FFFFFFFF"

render_checks = {}
for size in (24, 48, 512):
    output = ROOT / f"notification-icon-{size}.png"
    output.write_bytes(resvg_py.svg_to_bytes(svg_path=str(ROOT / "notification-icon.svg"), width=size, height=size))
    with Image.open(output) as im:
        assert im.mode == "RGBA", im.mode
        alpha = im.getchannel("A")
        assert all(alpha.getpixel(pos) == 0 for pos in ((0, 0), (size - 1, 0), (0, size - 1), (size - 1, size - 1)))
        assert alpha.getpixel((size // 2, round(size * .25))) == 0
        assert alpha.getpixel((size // 2, size // 2)) > 200
        assert all(r == g == b == 255 for r, g, b, a in im.get_flattened_data() if a)
        bbox = alpha.getbbox()
        assert bbox[0] >= size * .075 and bbox[1] >= size * .075
        assert bbox[2] <= size * .925 and bbox[3] <= size * .925
        render_checks[str(size)] = {"bounds": bbox, "transparent_fraction": round(sum(a == 0 for a in alpha.get_flattened_data()) / (size * size), 4)}

art = base64.b64encode((ROOT / "app-icon-master.png").read_bytes()).decode("ascii")
outline, orbit, core = [p.get("d") for p in paths]
symbol = f'<g fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="{outline}"/><path d="{orbit}"/></g><path fill="currentColor" d="{core}"/>'
sheet = f'''<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="1120" height="820" viewBox="0 0 1120 820">
<defs>
  <image id="art" width="320" height="320" xlink:href="data:image/png;base64,{art}"/>
  <symbol id="status" viewBox="0 0 24 24">{symbol}</symbol>
  <clipPath id="large"><rect width="320" height="320" rx="74"/></clipPath>
  <clipPath id="circle"><circle cx="160" cy="160" r="160"/></clipPath>
  <clipPath id="round"><rect width="320" height="320" rx="74"/></clipPath>
</defs>
<rect width="1120" height="820" fill="#10151c"/>
<g font-family="Segoe UI, sans-serif">
<text x="42" y="48" fill="#f4f6f8" font-size="27" font-weight="600">Vox Automation · Icon proposal</text>
<text x="42" y="77" fill="#9caabd" font-size="15">Inspired by your gold holographic globe and orbital rings</text>
<text x="42" y="121" fill="#ffbd60" font-size="19" font-weight="600">APP ICON</text>
<text x="574" y="121" fill="#ffbd60" font-size="19" font-weight="600">STATUS BAR ICON</text>
<rect x="40" y="139" width="490" height="370" rx="20" fill="#191f29"/>
<rect x="554" y="139" width="526" height="370" rx="20" fill="#191f29"/>
<g transform="translate(125 163)" clip-path="url(#large)"><use xlink:href="#art"/></g>
<use xlink:href="#status" x="697" y="177" width="240" height="240" color="#ffffff"/>
<text x="817" y="471" fill="#aab6c6" font-size="16" text-anchor="middle">Enlarged · white on transparent</text>

<text x="42" y="546" fill="#e7ebf0" font-size="16" font-weight="600">Launcher shape and small-size previews</text>
<g transform="translate(62 565) scale(.3)" clip-path="url(#circle)"><use xlink:href="#art"/></g>
<g transform="translate(207 565) scale(.3)" clip-path="url(#round)"><use xlink:href="#art"/></g>
<g transform="translate(356 589) scale(.15)" clip-path="url(#round)"><use xlink:href="#art"/></g>
<g transform="translate(447 595) scale(.1125)" clip-path="url(#round)"><use xlink:href="#art"/></g>
<g fill="#9caabd" font-size="13" text-anchor="middle">
<text x="110" y="689">Circle</text><text x="255" y="689">Rounded square</text><text x="380" y="689">48 px</text><text x="465" y="689">36 px</text>
</g>

<text x="574" y="546" fill="#e7ebf0" font-size="16" font-weight="600">Status bar mockups · icon at 24 px</text>
<rect x="574" y="565" width="486" height="48" rx="12" fill="#090b10"/>
<text x="594" y="596" fill="#ffffff" font-size="17">9:41</text>
<use xlink:href="#status" x="651" y="577" width="24" height="24" color="#ffffff"/>
<path d="M969 583h3v13h-3z M975 580h3v16h-3z M981 577h3v19h-3z" fill="#ffffff"/>
<rect x="999" y="580" width="25" height="14" rx="3" fill="none" stroke="#ffffff" stroke-width="1.5"/><rect x="1002" y="583" width="17" height="8" rx="1" fill="#ffffff"/><path d="M1026 584v6" stroke="#ffffff" stroke-width="2"/>
<rect x="574" y="627" width="486" height="48" rx="12" fill="#ecf0f5"/>
<text x="594" y="658" fill="#12151b" font-size="17">9:41</text>
<use xlink:href="#status" x="651" y="639" width="24" height="24" color="#12151b"/>
<path d="M969 645h3v13h-3z M975 642h3v16h-3z M981 639h3v19h-3z" fill="#12151b"/>
<rect x="999" y="642" width="25" height="14" rx="3" fill="none" stroke="#12151b" stroke-width="1.5"/><rect x="1002" y="645" width="17" height="8" rx="1" fill="#12151b"/><path d="M1026 646v6" stroke="#12151b" stroke-width="2"/>
<text x="574" y="705" fill="#9caabd" font-size="13">Android applies the foreground tint for light / dark surfaces.</text>
<path d="M42 741H1078" stroke="#2e3948"/>
<text x="42" y="777" fill="#c4cdd8" font-size="15">Review only · app resources unchanged · pending your approval</text>
</g></svg>'''
(ROOT / "icon-preview.svg").write_text(sheet, encoding="utf-8")
(ROOT / "icon-preview.png").write_bytes(resvg_py.svg_to_bytes(svg_string=sheet))
with Image.open(ROOT / "app-icon-master.png") as im:
    master_size = list(im.size)
report = {"app_master_size": master_size, "notification_render_checks": render_checks, "svg_android_paths_identical": True, "preview_only": True}
report["sha256"] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (ROOT / "app-icon-master.png", ROOT / "notification-icon.svg", ROOT / "ic_stat_vox.xml", ROOT / "icon-preview.png")}
(ROOT / "verification.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
