# -*- coding: utf-8 -*-
"""
排期模式线框图生成脚本。纯线条 + 文字，不填充颜色。

数值全部由计划书 docs/排期模式实现计划书.md 第 3.9 节的公式算出，
不在脚本里手写常量，避免图上的数字与实现口径不一致。
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = r"E:\RealTimeSalary"
# 输出目录可用第一个命令行参数覆盖；默认写 docs/design。
OUTDIR = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "docs", "design")
FONT_REG = r"C:\Windows\Fonts\msyh.ttc"
FONT_BOLD = r"C:\Windows\Fonts\msyhbd.ttc"

W, H = 1080, 2340
CAP_H = 150
S = 2.5                      # 每 dp 的像素数，1080px 约合 432dp
INK = (0, 0, 0)
PAPER = (255, 255, 255)

_fc = {}


def F(sp, bold=False):
    k = (sp, bold)
    if k not in _fc:
        _fc[k] = ImageFont.truetype(FONT_BOLD if bold else FONT_REG,
                                    max(10, int(round(sp * S))))
    return _fc[k]


def P(dp):
    return int(round(dp * S))


def panel():
    img = Image.new("RGB", (W, H), PAPER)
    return img, ImageDraw.Draw(img)


def rrect(d, x0, y0, x1, y1, r=12, wd=3, fill=PAPER):
    d.rounded_rectangle([x0, y0, x1, y1], radius=P(r), outline=INK, width=wd, fill=fill)


def txt(d, x, y, s, sp, bold=False, anchor="lt"):
    d.text((x, y), s, font=F(sp, bold), fill=INK, anchor=anchor)


def tw(d, s, sp, bold=False):
    return d.textlength(s, font=F(sp, bold))


def th(d, s, sp, bold=False):
    """文本实际占用的高度，用于按真实字高推进布局，避免固定偏移造成重叠。"""
    box = d.textbbox((0, 0), s, font=F(sp, bold))
    return box[3] - box[1]


def hairline(d, x0, x1, y, wd=2):
    d.line([(x0, y), (x1, y)], fill=INK, width=wd)


def reverse_symbol(d, cx, cy, h, wd=3):
    """逆转符号：两根方向相反的箭头，表示这一格下面有两个页面。"""
    w = h * 0.46
    x1, x2 = cx - w / 2, cx + w / 2
    top, bot = cy - h / 2, cy + h / 2
    head = h * 0.30
    hw = h * 0.24
    # 左箭头向上
    d.line([(x1, bot), (x1, top)], fill=INK, width=wd)
    d.polygon([(x1, top), (x1 - hw, top + head), (x1 + hw, top + head)],
              outline=INK, fill=PAPER, width=wd)
    # 右箭头向下
    d.line([(x2, top), (x2, bot)], fill=INK, width=wd)
    d.polygon([(x2, bot), (x2 - hw, bot - head), (x2 + hw, bot - head)],
              outline=INK, fill=PAPER, width=wd)


def bottom_bar(d, y_top, selected=0):
    d.line([(0, y_top), (W, y_top)], fill=INK, width=2)
    bar_h = P(56)
    col_w = W // 3
    for i, label in enumerate(["首页", "统计", "设置"]):
        cx = col_w * i + col_w // 2
        cy = y_top + bar_h // 2
        r = P(4)
        dot_cy = cy - P(11)
        if i == selected:
            d.ellipse([cx - r, dot_cy - r, cx + r, dot_cy + r], fill=INK)
        else:
            d.ellipse([cx - r, dot_cy - r, cx + r, dot_cy + r], outline=INK, width=2)
        bold = (i == selected)
        f = F(13, bold)
        label_w = d.textlength(label, font=f)
        sym = P(15) if i == 0 else 0
        gap = P(4) if i == 0 else 0
        total = label_w + gap + sym
        lx = cx - total / 2
        ly = cy + P(7)
        d.text((lx, ly), label, font=f, fill=INK, anchor="lm")
        if i == 0:
            reverse_symbol(d, lx + label_w + gap + sym / 2, ly, P(14),
                           wd=3 if bold else 2)


# ---------------------------------------------------------------- 计算公式

D_WAGE = 10000.0 / (21.75 - 2)          # 日工资 506.32911392405066
W_HOURS = 8.0                            # 当日窗口总时长
H_EFF = D_WAGE / W_HOURS                 # 排期时薪 63.29113924050633
PER_SEC = H_EFF / 3600.0                 # 每秒跳动


def seg_amount(minutes, mult):
    return (minutes / 60.0) * H_EFF * mult


SEG1 = seg_amount(180, 1.0)                          # 09:00-12:00 满 3 小时
SEG2_DONE_MIN = 45                                    # 13:45 时第 2 段已过 45 分钟
SEG2 = seg_amount(SEG2_DONE_MIN, 1.5)
TODAY = SEG1 + SEG2
# 当日窗口全额按计划书 6.3 第 3 项取 D，即 W × H_eff，与倍率无关。
# 2026-12-11 主人裁定：取 D，不取含倍率满额，使「还差」的参照值不随倍率改变。
WINDOW_FULL = D_WAGE
# 含倍率满额仅作参考，不进概览卡的主口径。
FULL_WITH_MULTIPLIER = seg_amount(180, 1.0) + seg_amount(300, 1.5)
REST = WINDOW_FULL - TODAY
DONE_MIN = 180 + SEG2_DONE_MIN                        # 今日已过窗口分钟


def money(v, d=2):
    return "¥" + format(round(v, d), ".%df" % d)


def hm(m):
    return "%d:%02d" % (m // 60, m % 60)


def hms(m):
    return "%02d:%02d:%02d" % (m // 60, m % 60, 0)


def caption(img, text):
    """在图下方写标题条。"""
    d = ImageDraw.Draw(img)
    d.line([(0, H), (W, H)], fill=INK, width=3)
    txt(d, W // 2, H + CAP_H // 2, text, 15, anchor="mm")
    return img


# ---------------------------------------------------------------- 图一 排期页

def draw_schedule_home(scrim=False):
    img, d = panel()
    x0, x1 = P(20), W - P(20)
    y = P(6)

    txt(d, x0, y + P(4), "12月11日 星期五", 13)
    label = "月薪制"
    lw = tw(d, label, 13)
    ph = P(26)
    px1 = x1
    px0 = px1 - lw - P(20)
    rrect(d, px0, y, px1, y + ph, r=13, wd=2)
    txt(d, (px0 + px1) / 2, y + ph / 2, label, 13, anchor="mm")
    y += ph + P(16)

    txt(d, x0, y, "今日已赚", 13)
    y += th(d, "今日已赚", 13) + P(6)
    amt = money(TODAY)
    txt(d, x0, y, amt, 48, bold=True)
    y += th(d, amt, 48, bold=True) + P(10)

    txt(d, x0, y, "当日窗口全额 " + money(D_WAGE), 13)
    r = "排期时薪 " + money(H_EFF)
    txt(d, x1 - tw(d, r, 13), y, r, 13)
    y += th(d, "当日窗口全额", 13) + P(16)

    txt(d, x0, y, "第 2 段 已过", 13)
    y += th(d, "第 2 段 已过", 13) + P(4)
    clk = hms(SEG2_DONE_MIN)
    txt(d, x0, y, clk, 32, bold=True)
    y += th(d, clk, 32, bold=True) + P(10)

    pct = int(DONE_MIN / (W_HOURS * 60) * 100)
    txt(d, x0, y, "当日窗口进度 " + hm(DONE_MIN) + " / " + hm(W_HOURS * 60), 13)
    r = "%d%%" % pct
    txt(d, x1 - tw(d, r, 13), y, r, 13)
    y += P(24)
    bh = P(10)
    rrect(d, x0, y, x1, y + bh, r=5, wd=2)
    fw = int((x1 - x0) * DONE_MIN / (W_HOURS * 60))
    if fw > P(4):
        rrect(d, x0, y, x0 + fw, y + bh, r=5, wd=0,
              fill=INK)
    y += bh + P(22)

    txt(d, x0, y, "当前段倍率（只读，点按进设置页修改）", 13)
    y += P(20)
    chip_labels = ["1.0×", "1.5×", "2.0×", "3.0×"]
    chip_w = P(62)
    gap = P(10)
    for i, cl in enumerate(chip_labels):
        cx0 = x0 + i * (chip_w + gap)
        selected = (i == 1)
        rrect(d, cx0, y, cx0 + chip_w, y + P(32), r=16, wd=4 if selected else 2)
        txt(d, cx0 + chip_w / 2, y + P(16), cl, 13, bold=selected, anchor="mm")
    y += P(32) + P(18)

    card_top = y
    card_h = P(120)
    rrect(d, x0, card_top, x1, card_top + card_h, r=12, wd=3)
    colw = (x1 - x0) / 3
    heads = ["已工作", "当日窗口", "今日已赚"]
    vals = [hm(DONE_MIN), hm(W_HOURS * 60), money(TODAY)]
    for i in range(3):
        cx = x0 + colw * i + colw / 2
        txt(d, cx, card_top + P(12), heads[i], 13, anchor="mt")
        txt(d, cx, card_top + P(36), vals[i], 15, bold=True, anchor="mt")
    hairline(d, x0 + P(16), x1 - P(16), card_top + P(68))
    txt(d, x0 + P(16), card_top + P(80), "还差 " + money(REST), 13)
    r = "完成 %d%%" % pct
    txt(d, x1 - P(16) - tw(d, r, 13), card_top + P(80), r, 13)
    y = card_top + card_h + P(16)

    st_h = P(66)
    rrect(d, x0, y, x1, y + st_h, r=12, wd=3)
    txt(d, x0 + P(16), y + P(12), "第 2 段 上班中", 15, bold=True)
    txt(d, x0 + P(16), y + P(36), "13:00 - 18:00，距下班还有 04:15:00", 13)
    y += st_h + P(18)

    txt(d, x0, y, "今日各段", 13)
    y += th(d, "今日各段", 13) + P(10)
    rows = [
        ("第 1 段", "09:00 - 12:00", "1.0×", money(SEG1), "已结束"),
        ("第 2 段", "13:00 - 18:00", "1.5×", "", "进行中"),
    ]
    for nm, span, mult, amt, state in rows:
        txt(d, x0, y, nm, 13)
        txt(d, x0 + P(56), y, span, 13)
        txt(d, x0 + P(190), y, mult, 13)
        right = amt if amt else state
        txt(d, x1 - tw(d, right, 13), y, right, 13, bold=(state == "进行中"))
        y += th(d, nm, 13) + P(12)
    y += P(14)
    txt(d, x0, y, "全段结束前每秒跳动 " + ("%.4f" % PER_SEC) + " 元", 13)
    y += th(d, "全段结束前每秒跳动", 13)

    bar_top = max(y + P(20), H - P(56))
    bottom_bar(d, bar_top)
    total_h = bar_top + P(56) + CAP_H

    if scrim:
        body = Image.new("RGB", (W, total_h), PAPER)
        body.paste(img, (0, 0))
        hatch = Image.new("RGB", (W, total_h), PAPER)
        hd = ImageDraw.Draw(hatch)
        step = P(12)
        for off in range(-total_h, W + total_h, step):
            hd.line([(off, 0), (off + total_h, total_h)], fill=INK, width=1)
        dlg = dialog_rect()
        mask = Image.new("L", (W, total_h), 255)
        md = ImageDraw.Draw(mask)
        md.rounded_rectangle(dlg, radius=P(14), fill=0)
        md.rectangle([0, total_h - CAP_H, W, total_h], fill=255)
        body.paste(hatch, (0, 0), mask)
        d = ImageDraw.Draw(body)
        rrect(d, dlg[0], dlg[1], dlg[2], dlg[3], r=14, wd=5, fill=PAPER)
        draw_dialog_body(d, dlg)
        img = body

    img = img.crop((0, 0, W, total_h))
    return caption(img, "图一  排期页（新增首页，底栏「首页」右侧带逆转符号）"
                        if not scrim else "图二  切换锁定提示（在排期页点底栏「首页」时弹出）")


def dialog_rect():
    return [P(40), P(300), W - P(40), P(300) + P(356)]


def draw_dialog_body(d, box):
    x0, y0, x1, y1 = box
    inner = P(24)
    ty = y0 + inner
    txt(d, x0 + inner, ty, "排期正在计数", 20, bold=True)
    ty += th(d, "排期正在计数", 20, bold=True) + P(14)
    body = [
        "当前处于第 2 段（13:00 - 18:00）",
        "的上班时间内，暂不能切换到实时页。",
        "",
        "离开该时间段后即可切换：",
        "    午休 12:00 - 13:00",
        "    下班 18:00 之后",
    ]
    for line in body:
        if line:
            txt(d, x0 + inner, ty, line, 13)
        ty += th(d, "当前处于第 2 段", 13) + P(12)
    ty += P(6)
    txt(d, x0 + inner, ty, "本提示只有一个按钮，不提供「结束今日」", 13)
    btn_y = y1 - inner - P(40)
    rrect(d, x1 - inner - P(110), btn_y, x1 - inner, btn_y + P(40), r=20, wd=3)
    txt(d, x1 - inner - P(55), btn_y + P(20), "知道了", 15, bold=True, anchor="mm")


# ---------------------------------------------------------------- 图三 设置页

def draw_schedule_settings():
    img, d = panel()
    x0, x1 = P(20), W - P(20)
    y = P(14)

    txt(d, x0, y + P(6), "<", 20, bold=True)
    txt(d, x0 + P(34), y, "排期设置", 20, bold=True)
    y += P(46)

    txt(d, x0, y, "工作段数", 13)
    y += P(22)
    rrect(d, x0, y, x1, y + P(52), r=12, wd=3)
    txt(d, x0 + P(22), y + P(26), "-", 20, bold=True, anchor="lm")
    txt(d, (x0 + x1) / 2, y + P(26), "2 段", 15, bold=True, anchor="mm")
    txt(d, x1 - P(22), y + P(26), "+", 20, bold=True, anchor="rm")
    y += P(52) + P(8)
    txt(d, x0, y, "可选 1 至 6 段，每段一条独立的上下班时间", 13)
    y += P(34)

    segs = [("第 1 段", "09:00", "12:00", 0),
            ("第 2 段", "13:00", "18:00", 1)]
    for nm, st, en, sel in segs:
        ch = P(150)
        rrect(d, x0, y, x1, y + ch, r=12, wd=3)
        txt(d, x0 + P(16), y + P(14), nm, 13, bold=True)
        by = y + P(40)
        txt(d, x0 + P(16), by + P(14), "上班", 13, anchor="lm")
        bw, bhh = P(88), P(32)
        bx = x0 + P(60)
        rrect(d, bx, by, bx + bw, by + bhh, r=8, wd=2)
        txt(d, bx + bw / 2, by + bhh / 2, st, 15, bold=True, anchor="mm")
        txt(d, bx + bw + P(14), by + P(14), "下班", 13, anchor="lm")
        bx2 = bx + bw + P(48)
        rrect(d, bx2, by, bx2 + bw, by + bhh, r=8, wd=2)
        txt(d, bx2 + bw / 2, by + bhh / 2, en, 15, bold=True, anchor="mm")
        cy = y + P(84)
        txt(d, x0 + P(16), cy + P(15), "倍率", 13, anchor="lm")
        cw, cgap = P(62), P(9)
        for i, cl in enumerate(["1.0×", "1.5×", "2.0×", "3.0×"]):
            cx0 = x0 + P(60) + i * (cw + cgap)
            on = (i == 1) if sel == 1 else (i == 0)
            rrect(d, cx0, cy, cx0 + cw, cy + P(30), r=15, wd=4 if on else 2)
            txt(d, cx0 + cw / 2, cy + P(15), cl, 13, bold=on, anchor="mm")
        y += ch + P(14)

    y += P(4)
    ch = P(184)
    rrect(d, x0, y, x1, y + ch, r=12, wd=3)
    txt(d, x0 + P(16), y + P(12), "折算预览", 13)
    colw = (x1 - x0) / 2
    items = [
        ("窗口总时长", hm(W_HOURS * 60)),
        ("排期时薪", money(H_EFF)),
        ("每秒跳动", "%.4f" % PER_SEC),
        ("小数位", "2 位（自适应）"),
    ]
    for i, (k, v) in enumerate(items):
        cx = x0 + P(16) + colw * (i % 2)
        cy = y + P(40) + P(52) * (i // 2)
        txt(d, cx, cy, k, 13)
        txt(d, cx, cy + P(20), v, 15, bold=True)
    note = "当日窗口全额 " + money(WINDOW_FULL) + "，含倍率满额仅作参考 " + money(FULL_WITH_MULTIPLIER)
    txt(d, x0 + P(16), y + ch - P(34), note, 13)
    y += ch + P(22)

    btn_h = P(52)
    rrect(d, x0, y, x1, y + btn_h, r=12, wd=4)
    txt(d, (x0 + x1) / 2, y + btn_h / 2, "保存", 15, bold=True, anchor="mm")
    y += btn_h + P(28)

    hairline(d, x0, x1, y)
    y += P(24)
    rrect(d, x0, y, x1, y + P(50), r=12, wd=4)
    txt(d, (x0 + x1) / 2, y + P(25), "今日作废", 15, bold=True, anchor="mm")
    y += P(50) + P(10)
    txt(d, x0, y, "删除当日已记录的金额，次日零点恢复正常计算，不做撤销", 13)
    y += th(d, "删除当日已记录的金额", 13)

    total_h = y + P(24) + CAP_H
    img = img.crop((0, 0, W, total_h))
    return caption(img, "图三  排期设置页（压栈，从排期页第 6 项或状态行进入）")


def main():
    os.makedirs(OUTDIR, exist_ok=True)
    outs = [
        (draw_schedule_home(False), "schedule-1-home.png"),
        (draw_schedule_home(True), "schedule-2-lock-dialog.png"),
        (draw_schedule_settings(), "schedule-3-settings.png"),
    ]
    for img, name in outs:
        p = os.path.join(OUTDIR, name)
        img.save(p)
        print("saved", p, img.size)
    yuan = "\u00a5"
    print("--- values ---")
    print("D     =", repr(D_WAGE))
    print("H_eff =", repr(H_EFF), "->", yuan + format(H_EFF, ".2f"))
    print("per s =", "%.6f" % PER_SEC)
    print("SEG1  =", repr(SEG1), "->", yuan + format(SEG1, ".2f"))
    print("SEG2  =", repr(SEG2), "->", yuan + format(SEG2, ".2f"))
    print("TODAY =", repr(TODAY), "->", yuan + format(TODAY, ".2f"))
    print("FULL   =", repr(FULL_WITH_MULTIPLIER), "->", yuan + format(FULL_WITH_MULTIPLIER, ".2f"), "(仅参考)")
    print("REST  =", repr(REST), "->", yuan + format(REST, ".2f"))
    print("pct   =", int(DONE_MIN / (W_HOURS * 60) * 100))


if __name__ == "__main__":
    main()
