#!/usr/bin/env python3
"""Prévia ilustrativa das telas principais do Eclipse e do Luar,
no tema BESTZONE clean verde com branco (desenhada a partir da UI real
dos apps; não é captura de aparelho)."""
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BG = (242, 248, 243)
WHITE = (255, 255, 255)
GREEN = (14, 138, 74)
GREEN_DARK = (11, 107, 58)
TEXT = (13, 59, 36)
MUTED = (109, 128, 115)
CHIP = (217, 242, 226)
BORDER = (216, 232, 220)
DARK = (20, 26, 22)

BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
MONO = "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf"


def font(path, size):
    return ImageFont.truetype(path, size)


def rr(d, box, radius, fill=None, outline=None, width=1):
    d.rounded_rectangle(box, radius=radius, fill=fill, outline=outline, width=width)


def text(d, xy, s, fnt, fill=TEXT, anchor="la"):
    d.text(xy, s, font=fnt, fill=fill, anchor=anchor)


def phone_frame(d, box, radius=44):
    rr(d, box, radius, fill=DARK)
    inner = [box[0] + 10, box[1] + 10, box[2] - 10, box[3] - 10]
    rr(d, inner, radius - 8, fill=BG)
    return inner


def chip(d, x, y, label):
    f = font(BOLD, 20)
    w = d.textlength(label, font=f) + 36
    rr(d, [x, y, x + w, y + 38], 19, fill=CHIP)
    text(d, (x + w / 2, y + 19), label, f, GREEN_DARK, "mm")
    return w


def card(d, box):
    rr(d, box, 28, fill=WHITE, outline=BORDER, width=2)


def eclipse_screen(img, box):
    d = ImageDraw.Draw(img)
    x0, y0, x1, y1 = box
    pad = 34
    icon = Image.open(os.path.join(
        ROOT, "eclipse/src/main/res/mipmap-xxxhdpi/ic_launcher.png")).resize((84, 84))
    img.paste(icon, (x0 + pad, y0 + 36), icon)
    text(d, (x0 + pad + 104, y0 + 44), "Eclipse", font(BOLD, 52))
    text(d, (x0 + pad + 104, y0 + 104), "host · este celular transmite",
         font(REG, 23), MUTED)

    cy = y0 + 168
    card(d, [x0 + pad, cy, x1 - pad, cy + 236])
    chip(d, x0 + pad + 28, cy + 26, "HOST")
    text(d, (x0 + pad + 28, cy + 86), "Aguardando o Luar conectar…",
         font(BOLD, 25))
    text(d, (x0 + pad + 28, cy + 128), "PIN  4 8 2 1", font(MONO, 54), GREEN_DARK)
    text(d, (x0 + pad + 28, cy + 200), "IP na rede local: 192.168.0.10 · porta 8790",
         font(REG, 22), MUTED)

    cy += 262
    card(d, [x0 + pad, cy, x1 - pad, cy + 138])
    text(d, (x0 + pad + 28, cy + 24), "Controle por toque", font(BOLD, 27))
    text(d, (x0 + pad + 28, cy + 66),
         "Acessibilidade ativa: o Luar consegue\ntocar e gesticular aqui.",
         font(REG, 23), GREEN_DARK)

    cy += 162
    card(d, [x0 + pad, cy, x1 - pad, cy + 188])
    text(d, (x0 + pad + 28, cy + 24), "Qualidade do vídeo", font(BOLD, 27))
    for i, (label, sel) in enumerate([
            ("Econômica — até 960p", False),
            ("Automática — até 1600p", True),
            ("Alta — até 2400p", False)]):
        ry = cy + 76 + i * 40
        d.ellipse([x0 + pad + 30, ry + 4, x0 + pad + 54, ry + 28],
                  outline=GREEN, width=3)
        if sel:
            d.ellipse([x0 + pad + 37, ry + 11, x0 + pad + 47, ry + 21], fill=GREEN)
        text(d, (x0 + pad + 70, ry), label, font(REG, 24))

    by = y1 - 128
    rr(d, [x0 + pad, by, x1 - pad, by + 84], 24, fill=GREEN)
    text(d, ((x0 + x1) / 2, by + 42), "Parar transmissão",
         font(BOLD, 30), WHITE, "mm")


def luar_screen(img, box):
    d = ImageDraw.Draw(img)
    x0, y0, x1, y1 = box
    # "Vídeo" do host: cena de jogo ilustrativa em verde
    rr(d, box, 36, fill=(16, 42, 28))
    # colinas / grade simples
    for i in range(6):
        gy = y0 + 120 + i * 64
        d.line([x0 + 30, gy, x1 - 30, gy], fill=(24, 66, 42), width=2)
    d.ellipse([x0 + 520, y0 + 90, x0 + 700, y0 + 270], fill=(30, 92, 56))
    d.ellipse([x0 + 700, y0 + 140, x0 + 830, y0 + 270], fill=(24, 76, 46))
    text(d, ((x0 + x1) / 2, y0 + 300), "tela do celular host (vídeo WebRTC)",
         font(REG, 24), (170, 220, 190), "mm")

    # Barra superior
    labels = ["←", "⌂", "▦", "🎮", "✏ Editar", "✕ Sair"]
    widths = [56, 56, 56, 64, 128, 104]
    total = sum(widths) + 12 * (len(widths) - 1) + 24
    bx = (x0 + x1) / 2 - total / 2
    by = y0 + 22
    rr(d, [bx - 12, by - 8, bx + total + 12, by + 58], 33, fill=(255, 255, 255))
    for label, w in zip(labels, widths):
        rr(d, [bx, by, bx + w, by + 50], 25, fill=CHIP)
        text(d, (bx + w / 2, by + 25), label.replace("🎮", "◉").replace("✏", "✎"),
             font(BOLD, 24), GREEN_DARK, "mm")
        bx += w + 12

    # Gamepad virtual
    def btn(cx, cy, r, label):
        d.ellipse([cx - r, cy - r, cx + r, cy + r],
                  fill=(255, 255, 255), outline=GREEN, width=3)
        text(d, (cx, cy), label, font(BOLD, int(r * 0.8)), GREEN_DARK, "mm")

    def stick(cx, cy, r, dx, dy):
        d.ellipse([cx - r, cy - r, cx + r, cy + r],
                  fill=(255, 255, 255), outline=GREEN, width=3)
        kr = r * 0.45
        kx, ky = cx + dx * r * 0.5, cy + dy * r * 0.5
        d.ellipse([kx - kr, ky - kr, kx + kr, ky + kr], fill=GREEN, outline=WHITE, width=3)

    h = y1 - y0
    w = x1 - x0
    stick(x0 + w * 0.13, y0 + h * 0.74, 74, 0.5, -0.4)
    stick(x0 + w * 0.72, y0 + h * 0.80, 74, -0.3, 0.2)
    btn(x0 + w * 0.13, y0 + h * 0.36, 34, "▲")
    btn(x0 + w * 0.13, y0 + h * 0.52, 34, "▼")
    btn(x0 + w * 0.065, y0 + h * 0.44, 34, "◀")
    btn(x0 + w * 0.195, y0 + h * 0.44, 34, "▶")
    btn(x0 + w * 0.885, y0 + h * 0.42, 42, "Y")
    btn(x0 + w * 0.82, y0 + h * 0.57, 42, "X")
    btn(x0 + w * 0.95, y0 + h * 0.57, 42, "B")
    btn(x0 + w * 0.885, y0 + h * 0.72, 42, "A")
    for frac, label in [(0.08, "L1"), (0.20, "L2"), (0.80, "R2"), (0.92, "R1")]:
        btn(x0 + w * frac, y0 + h * 0.16, 36, label)
    btn(x0 + w * 0.42, y0 + h * 0.92, 30, "SEL")
    btn(x0 + w * 0.58, y0 + h * 0.92, 30, "STA")


def main():
    W, H = 1900, 1300
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    text(d, (70, 52), "Luar + Eclipse", font(BOLD, 64))
    text(d, (70, 132),
         "Moonlight + Sunshine para Android: um celular transmite, o outro controla e joga.",
         font(REG, 30), MUTED)
    chip(d, 70, 196, "TEMA BESTZONE · VERDE COM BRANCO")

    # Eclipse (retrato)
    box = [70, 280, 640, 1240]
    inner = phone_frame(d, box)
    eclipse_screen(img, inner)
    d = ImageDraw.Draw(img)
    text(d, (355, 1146), "", font(BOLD, 26), TEXT, "mm")

    # Luar (paisagem)
    box2 = [720, 330, 1830, 954]
    inner2 = phone_frame(d, box2)
    luar_screen(img, inner2)
    d = ImageDraw.Draw(img)
    icon = Image.open(os.path.join(
        ROOT, "luar/src/main/res/mipmap-xxxhdpi/ic_launcher.png")).resize((72, 72))
    img.paste(icon, (720, 1000), icon)
    text(d, (812, 1006), "Luar — controle", font(BOLD, 40))
    text(d, (812, 1058),
         "Vídeo em tela cheia, gamepad virtual editável, toque direto e controle físico.",
         font(REG, 26), MUTED)
    text(d, (720, 1116), "Prévia ilustrativa das telas (não é captura de aparelho).",
         font(REG, 22), MUTED)

    out = os.path.join(ROOT, "previa.png")
    img.save(out)
    print(out, img.size)


if __name__ == "__main__":
    main()
