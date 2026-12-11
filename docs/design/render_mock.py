"""Render the purple-black theme preview for the realtime salary app.

Outputs:
  docs/design/theme-preview.png   (two 1080x2340 screens side by side)
Prints WCAG contrast ratios for the palette.

This is a design mock rendered with Pillow, not an app screenshot.
"""

from __future__ import annotations

import os
from PIL import Image, ImageDraw, ImageFont

BG = "#000000"
SURFACE = "#0B0612"
SURFACE_2 = "#160D22"
STROKE = "#2A1B3D"
PURPLE = "#A855F7"
PURPLE_DEEP = "#7C3AED"
PURPLE_SOFT = "#C084FC"
TEXT = "#F4F0FA"
TEXT_2 = "#9A8FB0"
TEXT_3 = "#6B6078"
TIFFANY = "#0ABAB5"

W, H = 1080, 2340
PAD = 72
GAP = 48


def _lin(c: float) -> float:
    c = c / 255.0
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def luminance(hex_color: str) -> float:
    h = hex_color.lstrip("#")
    r, g, b = (int(h[i : i + 2], 16) for i in (0, 2, 4))
    return 0.2126 * _lin(r) + 0.7152 * _lin(g) + 0.0722 * _lin(b)


def contrast(fg: str, bg: str) -> float:
    a, b = luminance(fg), luminance(bg)
    hi, lo = max(a, b), min(a, b)
    return (hi + 0.05) / (lo + 0.05)


def find_font(*names: str) -> str:
    root = os.path.join(os.environ.get("WINDIR", r"C:\Windows"), "Fonts")
    for name in names:
        p = os.path.join(root, name)
        if os.path.exists(p):
            return p
    raise FileNotFoundError(names)


REG = find_font("msyh.ttc", "msyh.ttf", "simhei.ttf")
BOLD = find_font("msyhbd.ttc", "msyhbd.ttf", "simhei.ttf")


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(BOLD if bold else REG, size)


def text(d, xy, s, size, color, bold=False, anchor="la"):
    d.text(xy, s, font=font(size, bold), fill=color, anchor=anchor)


def rounded(d, box, r, fill=None, outline=None, width=2):
    d.rounded_rectangle(box, radius=r, fill=fill, outline=outline, width=width)


def top_gradient(img, height=760, top="#170C26"):
    """Very soft vertical wash so the black background is not flat."""
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    tr, tg, tb = (int(top[i : i + 2], 16) for i in (1, 3, 5))
    for y in range(height):
        t = (1 - y / height) ** 2.2
        d.line((0, y, W, y), fill=(tr, tg, tb, int(52 * t)))
    img.alpha_composite(layer)


def triangle(d, x, y, size, color, direction=1):
    d.polygon(
        [(x, y - size), (x, y + size), (x + direction * size * 1.4, y)],
        fill=color,
    )


def bottom_nav(img, d, active: int):
    y = H - 148
    labels = ["首页", "统计", "设置"]
    xs = [W * 0.5 - 300, W * 0.5, W * 0.5 + 300]
    for i, (x, label) in enumerate(zip(xs, labels)):
        on = i == active
        color = PURPLE if on else TEXT_3
        d.ellipse((x - 9, y - 19, x + 9, y - 1), fill=color)
        text(d, (x, y + 12), label, 28, color, anchor="ma")


def main_screen() -> Image.Image:
    img = Image.new("RGBA", (W, H), BG)
    top_gradient(img)
    d = ImageDraw.Draw(img)

    text(d, (PAD, 92), "12月8日 星期一", 34, TEXT_2)
    pill_w, pill_h = 132, 58
    rounded(d, (W - PAD - pill_w, 86, W - PAD, 86 + pill_h), 29, fill=SURFACE_2, outline=STROKE)
    text(d, (W - PAD - pill_w / 2, 86 + pill_h / 2 - 2), "月薪制", 28, PURPLE_SOFT, anchor="mm")

    text(d, (PAD, 232), "本次已赚", 32, TEXT_2)
    text(d, (PAD, 292), "¥", 68, TEXT_2)
    text(d, (PAD + 62, 262), "123.45", 148, TEXT, bold=True)

    text(d, (PAD, 466), "今日累计", 30, TEXT_3)
    text(d, (PAD, 502), "¥506.33", 44, TEXT, bold=True)
    text(d, (PAD + 250, 512), "标准时薪 ¥63.29", 28, TEXT_3)

    text(d, (PAD, 588), "01:23:45", 78, PURPLE, bold=True)

    track_y = 726
    rounded(d, (PAD, track_y, W - PAD, track_y + 20), 10, fill=SURFACE_2)
    rounded(d, (PAD, track_y, PAD + int((W - 2 * PAD) * 0.174), track_y + 20), 10, fill=PURPLE)
    text(d, (PAD, track_y + 40), "今日进度 1:23 / 8:00", 28, TEXT_3)
    text(d, (W - PAD, track_y + 40), "17%", 28, PURPLE_SOFT, anchor="ra")

    text(d, (PAD, 862), "当天倍率", 30, TEXT_2)
    chips = ["1.0", "1.5", "2.0", "3.0"]
    cw, ch, gapc = 198, 92, 24
    for i, c in enumerate(chips):
        x = PAD + i * (cw + gapc)
        box = (x, 912, x + cw, 912 + ch)
        if i == 0:
            rounded(d, box, 46, fill=PURPLE_DEEP, outline=PURPLE, width=3)
            text(d, (x + cw / 2, 912 + ch / 2 - 2), c + "×", 38, TEXT, bold=True, anchor="mm")
        else:
            rounded(d, box, 46, outline=STROKE, width=2)
            text(d, (x + cw / 2, 912 + ch / 2 - 2), c + "×", 38, TEXT_2, anchor="mm")

    card = (PAD, 1112, W - PAD, 1408)
    rounded(d, card, 32, fill=SURFACE, outline=STROKE)
    stats = [("已工作", "1:23"), ("今日目标", "8:00"), ("目标金额", "¥506.33")]
    for i, (k, v) in enumerate(stats):
        x = PAD + 44 + i * 306
        text(d, (x, 1152), k, 26, TEXT_3)
        text(d, (x, 1194), v, 44, TEXT, bold=True)
    d.line((PAD + 32, 1288, W - PAD - 32, 1288), fill="#1C1229")
    text(d, (PAD + 44, 1318), "还差 ¥382.88", 32, TEXT_2)
    text(d, (W - PAD - 44, 1318), "已完成 17%", 30, TIFFANY, anchor="ra")

    by = 1504
    rounded(d, (PAD, by, W / 2 - 12, by + 124), 62, fill=PURPLE_DEEP, outline=PURPLE, width=2)
    text(d, (W / 4 - 6, by + 60), "暂停", 42, TEXT, bold=True, anchor="mm")
    rounded(d, (W / 2 + 12, by, W - PAD, by + 124), 62, outline=TIFFANY, width=3)
    text(d, (W * 0.75, by + 60), "结束", 42, TIFFANY, bold=True, anchor="mm")

    text(d, (PAD, 1690), "今日记录", 30, TEXT_2)
    text(d, (W - PAD, 1690), "查看全部", 28, TEXT_3, anchor="ra")
    rows = [
        ("09:00 - 12:00", "1.0×", "¥189.87", False),
        ("13:30 - 14:20", "1.0×", "¥52.74", False),
        ("15:05 - 现在", "1.5×", "进行中", True),
    ]
    ry = 1746
    for start, mul, amt, running in rows:
        text(d, (PAD, ry), start, 32, TEXT_2)
        tw = d.textlength(mul, font=font(24))
        rounded(d, (PAD + 250, ry - 4, PAD + 250 + tw + 40, ry + 44), 24,
                fill=SURFACE_2 if not running else "#1B1030", outline=None)
        text(d, (PAD + 250 + (tw + 40) / 2, ry + 20), mul, 24,
             PURPLE_SOFT if running else TEXT_3, anchor="mm")
        text(d, (W - PAD, ry), amt, 32, PURPLE if running else TEXT,
             bold=running, anchor="ra")
        ry += 104
    bottom_nav(img, d, 0)
    return img


def stats_screen() -> Image.Image:
    img = Image.new("RGBA", (W, H), BG)
    top_gradient(img, 620)
    d = ImageDraw.Draw(img)

    triangle(d, W / 2 - 210, 130, 16, TEXT_3, -1)
    triangle(d, W / 2 + 210, 130, 16, TEXT_3, 1)
    text(d, (W / 2, 96), "2026年12月", 46, TEXT, bold=True, anchor="ma")

    card = (PAD, 208, W - PAD, 528)
    rounded(d, card, 32, fill=SURFACE, outline=STROKE)
    text(d, (PAD + 48, 248), "本月合计", 30, TEXT_2)
    text(d, (PAD + 48, 292), "¥10,126.60", 86, TIFFANY, bold=True)
    cols = [("总工时", "158h"), ("出勤", "20 天"), ("日均", "¥506.33")]
    for i, (k, v) in enumerate(cols):
        x = PAD + 48 + i * 300
        text(d, (x, 428), k, 26, TEXT_3)
        text(d, (x, 462), v, 36, TEXT, bold=True)

    days = [
        ("12-08", 506.33), ("12-07", 189.87), ("12-05", 696.20),
        ("12-04", 442.00), ("12-03", 506.33), ("12-02", 331.60),
        ("12-01", 506.33), ("11-30", 268.40), ("11-29", 0.00),
        ("11-28", 615.40), ("11-27", 380.20), ("11-26", 512.10),
    ]
    top = max(v for _, v in days)
    y = 580
    row_h = 118
    bar_x0, bar_x1 = 286, 806
    for i, (day, amt) in enumerate(days):
        is_max = abs(amt - top) < 1e-6
        text(d, (PAD, y + 22), day, 34, TEXT_2)
        rounded(d, (bar_x0, y + 26, bar_x1, y + 58), 16, fill=SURFACE_2)
        w = int((bar_x1 - bar_x0) * (amt / top))
        if w > 4:
            rounded(d, (bar_x0, y + 26, bar_x0 + w, y + 58), 16, fill=TIFFANY if is_max else PURPLE)
        text(d, (W - PAD, y + 20), f"¥{amt:,.2f}", 34, TIFFANY if is_max else TEXT,
             bold=is_max, anchor="ra")
        if i < len(days) - 1:
            d.line((PAD, y + row_h - 6, W - PAD, y + row_h - 6), fill="#14101C")
        y += row_h

    text(d, (PAD, y + 10), "最高一天 12-05   ¥696.20", 28, TEXT_3)
    bottom_nav(img, d, 1)
    return img


def main() -> None:
    print("WCAG contrast on #000000 background")
    for name, color in [
        ("TEXT", TEXT), ("TEXT_2", TEXT_2), ("TEXT_3", TEXT_3),
        ("PURPLE", PURPLE), ("PURPLE_SOFT", PURPLE_SOFT), ("TIFFANY", TIFFANY),
    ]:
        print(f"  {name:12s} {color}  {contrast(color, BG):5.2f}:1")
    print("WCAG contrast on SURFACE #0B0612")
    for name, color in [("TEXT", TEXT), ("TEXT_2", TEXT_2), ("TIFFANY", TIFFANY), ("PURPLE", PURPLE)]:
        print(f"  {name:12s} {color}  {contrast(color, SURFACE):5.2f}:1")

    canvas = Image.new("RGBA", (W * 2 + GAP, H), "#050308")
    canvas.paste(main_screen(), (0, 0))
    canvas.paste(stats_screen(), (W + GAP, 0))
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "theme-preview.png")
    canvas.convert("RGB").save(out, quality=95)
    print("saved", out, canvas.size)


if __name__ == "__main__":
    main()
