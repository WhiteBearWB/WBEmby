import os, glob
from PIL import Image

SRC = os.path.join(os.environ["USERPROFILE"], ".dsh", "attachments", "v1", "objects", "92",
                   "928046d16f81004040ac66427b3b684fd5b1a98c1e6a78496380f40edd9fcbdb")
RES = r"E:\WhiteBear Emby\app\src\main\res"

im = Image.open(SRC).convert("RGB")  # 原图原样，白底黑线

# 清掉上一版生成的自适应图标与前景（不再做任何裁剪/居中/透明化）
drop = []
for d in glob.glob(os.path.join(RES, "mipmap-anydpi-v26")):
    for f in glob.glob(os.path.join(d, "ic_launcher*.xml")):
        drop.append(f)
for f in glob.glob(os.path.join(RES, "drawable", "ic_launcher_foreground.png")):
    drop.append(f)
for f in drop:
    os.remove(f)
for d in glob.glob(os.path.join(RES, "mipmap-anydpi-v26")):
    try:
        os.rmdir(d)
    except OSError:
        pass

# 直接缩放原图，不做任何加工
sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for dpi, s in sizes.items():
    d = os.path.join(RES, "mipmap-" + dpi)
    os.makedirs(d, exist_ok=True)
    im.resize((s, s), Image.LANCZOS).save(os.path.join(d, "ic_launcher.png"))
    rp = os.path.join(d, "ic_launcher_round.png")
    if os.path.exists(rp):
        os.remove(rp)

print("removed:", len(drop), "written:", len(sizes))
