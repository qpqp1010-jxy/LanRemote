"""生成两个 App 的启动图标与通知栏小图标（纯 Pillow，无外部素材）。"""
import os
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SS = 4  # 超采样倍数


def gradient(size, top, bottom):
    img = Image.new("RGBA", (size, size))
    d = ImageDraw.Draw(img)
    for y in range(size):
        t = y / float(size - 1)
        color = tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)) + (255,)
        d.line([(0, y), (size, y)], fill=color)
    return img


def rounded_mask(size, radius):
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=radius, fill=255)
    return mask


def base_icon(size):
    size4 = size * SS
    bg = gradient(size4, (27, 79, 134), (11, 42, 74))
    bg.putalpha(rounded_mask(size4, int(size4 * 0.22)))
    return bg


def draw_wifi(d, cx, cy, radius, color, width):
    for factor in (0.42, 0.72, 1.0):
        r = radius * factor
        d.arc([cx - r, cy - r, cx + r, cy + r], start=205, end=335, fill=color, width=width)
    dot = radius * 0.11
    d.ellipse([cx - dot, cy - dot, cx + dot, cy + dot], fill=color)


def host_icon(size):
    img = base_icon(size)
    d = ImageDraw.Draw(img)
    s = size * SS
    white = (255, 255, 255, 255)
    accent = (79, 195, 247, 255)
    # 显示器外框
    left, top, right, bottom = s * 0.17, s * 0.24, s * 0.83, s * 0.63
    width = max(2, int(s * 0.030))
    d.rounded_rectangle([left, top, right, bottom], radius=int(s * 0.05), outline=white, width=width)
    # 屏幕里的 Wi-Fi
    draw_wifi(d, s * 0.5, s * 0.55, s * 0.16, accent, max(2, int(s * 0.022)))
    # 支架
    d.rectangle([s * 0.46, s * 0.63, s * 0.54, s * 0.73], fill=white)
    d.rectangle([s * 0.34, s * 0.73, s * 0.66, s * 0.78], fill=white)
    return img.resize((size, size), Image.LANCZOS)


def client_icon(size):
    img = base_icon(size)
    d = ImageDraw.Draw(img)
    s = size * SS
    white = (255, 255, 255, 255)
    accent = (255, 196, 87, 255)
    # 手机外框
    width = max(2, int(s * 0.030))
    d.rounded_rectangle([s * 0.31, s * 0.13, s * 0.69, s * 0.87],
                        radius=int(s * 0.07), outline=white, width=width)
    # 屏幕
    d.rounded_rectangle([s * 0.36, s * 0.20, s * 0.64, s * 0.76],
                        radius=int(s * 0.02), fill=(232, 241, 250, 255))
    # 信号条
    bars = [(0.40, 0.60), (0.47, 0.50), (0.54, 0.40), (0.61, 0.30)]
    for x, top in bars:
        d.rectangle([s * (x - 0.025), s * top, s * (x + 0.005), s * 0.70], fill=(11, 107, 203, 255))
    d.ellipse([s * 0.465, s * 0.80, s * 0.535, s * 0.84], fill=accent)
    return img.resize((size, size), Image.LANCZOS)


def stat_icon(size):
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    white = (255, 255, 255, 255)
    # 白色“信号”字形，用于通知栏
    d.ellipse([s * 0.40, s * 0.66, s * 0.60, s * 0.86], fill=white)
    for factor in (0.55, 0.85, 1.15):
        r = s * 0.42 * factor
        cx, cy = s * 0.5, s * 0.76
        d.arc([cx - r, cy - r, cx + r, cy + r], start=205, end=335,
              fill=white, width=max(2, int(s * 0.09)))
    return img.resize((size, size), Image.LANCZOS)


def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, "PNG")
    print("wrote", os.path.relpath(path, ROOT))


MIPMAPS = [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]
STAT = [("mdpi", 24), ("hdpi", 36), ("xhdpi", 48), ("xxhdpi", 72)]

for module, maker in (("host", host_icon), ("client", client_icon)):
    for density, size in MIPMAPS:
        path = os.path.join(ROOT, module, "src", "main", "res",
                            "mipmap-" + density, "ic_launcher.png")
        save(maker(size), path)

for density, size in STAT:
    path = os.path.join(ROOT, "host", "src", "main", "res",
                        "drawable-" + density, "ic_stat_server.png")
    save(stat_icon(size), path)
