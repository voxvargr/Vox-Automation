"""Draws the cartoon blue AI-face (JARVIS-inspired) tray icon with alpha.
GPL-3.0-or-later. Supersampled 2048px, downscaled into a multi-size .ico.
"""
from PIL import Image, ImageDraw

S = 2048
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)

CYAN = (64, 199, 255, 255)        # main glow
LIGHT = (150, 228, 255, 255)      # highlight ring
DARK = (13, 27, 42, 255)          # face plate

# Face plate (dark disc) with transparent margin
pad = S // 14
d.ellipse([pad, pad, S - pad, S - pad], fill=DARK)

# Outer HUD ring (thick cyan)
d.ellipse([pad, pad, S - pad, S - pad], outline=CYAN, width=S // 72)

# Inner thin ring
p2 = pad + S // 8
d.ellipse([p2, p2, S - p2, S - p2], outline=LIGHT, width=S // 170)

# Eyes: two rounded glowing bars
eye_w, eye_h = S // 11, S // 4
cx1, cx2 = S // 2 - S // 6, S // 2 + S // 6
cy = S // 2 - S // 12
for cx in (cx1, cx2):
    d.rounded_rectangle([cx - eye_w // 2, cy - eye_h // 2, cx + eye_w // 2, cy + eye_h // 2],
                        radius=eye_w // 3, fill=CYAN)

# Mouth: calm smile arc
d.arc([S // 2 - S // 8, S // 2 + S // 14, S // 2 + S // 8, S // 2 + S // 5],
      start=20, end=160, fill=CYAN, width=S // 85)

# Chin arc-reactor dot
d.ellipse([S // 2 - S // 32, S * 3 // 4 - S // 32, S // 2 + S // 32, S * 3 // 4 + S // 32],
          outline=LIGHT, width=S // 200)

base = img.resize((256, 256), Image.LANCZOS)
base.save(r"F:\Vox-Automation\vox-tray-switch\vox-tray-icon.ico",
          sizes=[(256, 256), (64, 64), (48, 48), (32, 32), (24, 24), (16, 16)])
base.save(r"F:\Vox-Automation\vox-tray-switch\vox-tray-icon.png")
print("icon written")
