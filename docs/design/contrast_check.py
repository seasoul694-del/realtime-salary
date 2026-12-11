def lin(c):
    c = c / 255.0
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def lum(h):
    h = h.lstrip("#")
    r, g, b = (int(h[i:i + 2], 16) for i in (0, 2, 4))
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)


def cr(a, b):
    x, y = lum(a), lum(b)
    hi, lo = max(x, y), min(x, y)
    return (hi + 0.05) / (lo + 0.05)


PAIRS = [
    ("#F4F0FA", "#7C3AED"),
    ("#7C3AED", "#000000"),
    ("#2A1B3D", "#000000"),
    ("#160D22", "#000000"),
    ("#0B0612", "#000000"),
    ("#F87171", "#000000"),
    ("#0ABAB5", "#7C3AED"),
    ("#A855F7", "#0B0612"),
]
for fg, bg in PAIRS:
    print(f"{fg} on {bg}: {cr(fg, bg):.2f}:1")
