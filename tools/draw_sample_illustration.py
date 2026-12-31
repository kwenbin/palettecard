"""从原始示例插画生成 App 使用的资源（1440×960 PNG）。

原图 tools/sample_illustration_source.jpg 为本项目用图像生成模型得到的原创插画
（拱窗海景、陶罐花束与色卡扇面），不含第三方照片素材。
需要 Pillow：python3 -m pip install pillow
在项目根目录运行：python3 tools/draw_sample_illustration.py
"""

from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "tools" / "sample_illustration_source.jpg"
OUTPUTS = [
    ROOT / "tools" / "sample_illustration.png",
    ROOT / "app" / "src" / "main" / "res" / "drawable-nodpi" / "sample_illustration.png",
]

image = Image.open(SOURCE).convert("RGB").resize((1440, 960), Image.Resampling.LANCZOS)
for output in OUTPUTS:
    image.save(output, optimize=True)
print("saved", image.size)
