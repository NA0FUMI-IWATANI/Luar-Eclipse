#!/usr/bin/env python3
"""Ícones Eclipse/Luar no tema BESTZONE clean verde com branco.
Eclipse: disco verde-escuro (lua) sobre disco verde (sol) com anel.
Luar: lua crescente verde + estrela.
Gera densidades mdpi..xxxhdpi + foreground adaptativo 432px."""
import math
import os
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GREEN = (34, 229, 132, 255)       # neon BESTZONE
GREEN_DARK = (11, 107, 58, 255)   # #0B6B3A
GREEN_DEEP = (13, 59, 36, 255)    # #0D3B24
GREEN_LIGHT = (18, 53, 36, 255)     # chip escuro
WHITE = (7, 19, 12, 255)            # fundo gamer escuro
AMBER = (255, 179, 0, 255)

DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def eclipse(size, transparent_bg=False):
    s = size * 4  # supersampling
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0) if transparent_bg else WHITE)
    d = ImageDraw.Draw(img)
    cx = cy = s / 2
    # Sol (disco verde) deslocado para a direita
    r_sun = s * 0.34
    d.ellipse([cx - r_sun + s * 0.07, cy - r_sun, cx + r_sun + s * 0.07, cy + r_sun],
              fill=GREEN)
    # Anel de coroa
    r_ring = s * 0.40
    d.ellipse([cx - r_ring + s * 0.07, cy - r_ring, cx + r_ring + s * 0.07, cy + r_ring],
              outline=AMBER, width=int(s * 0.022))
    # Lua (disco verde-escuro) cobrindo a esquerda do sol
    r_moon = s * 0.30
    d.ellipse([cx - r_moon - s * 0.10, cy - r_moon, cx + r_moon - s * 0.10, cy + r_moon],
              fill=GREEN_DEEP)
    # Brilho da borda da lua
    d.arc([cx - r_moon - s * 0.10, cy - r_moon, cx + r_moon - s * 0.10, cy + r_moon],
          start=-70, end=70, fill=GREEN_LIGHT, width=int(s * 0.018))
    return img.resize((size, size), Image.LANCZOS)


def luar(size, transparent_bg=False):
    s = size * 4
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0) if transparent_bg else WHITE)
    d = ImageDraw.Draw(img)
    cx = cy = s / 2
    # Círculo de fundo verde-claro
    r_bg = s * 0.42
    if not transparent_bg:
        d.ellipse([cx - r_bg, cy - r_bg, cx + r_bg, cy + r_bg], fill=GREEN_LIGHT)
    # Lua crescente: disco verde menos disco deslocado
    moon = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    md = ImageDraw.Draw(moon)
    r = s * 0.32
    md.ellipse([cx - r - s * 0.04, cy - r, cx + r - s * 0.04, cy + r], fill=GREEN)
    md.ellipse([cx - r + s * 0.16, cy - r - s * 0.06, cx + r + s * 0.16, cy + r - s * 0.06],
               fill=(0, 0, 0, 0))
    # O recorte acima não apaga em RGBA direto; usa máscara.
    mask = Image.new("L", (s, s), 0)
    mk = ImageDraw.Draw(mask)
    mk.ellipse([cx - r - s * 0.04, cy - r, cx + r - s * 0.04, cy + r], fill=255)
    mk.ellipse([cx - r + s * 0.16, cy - r - s * 0.06, cx + r + s * 0.16, cy + r - s * 0.06],
               fill=0)
    crescent = Image.new("RGBA", (s, s), GREEN)
    img.paste(crescent, (0, 0), mask)
    d = ImageDraw.Draw(img)
    # Estrela de 4 pontas
    sx, sy, sr = cx + s * 0.24, cy - s * 0.22, s * 0.075
    pts = []
    for i in range(8):
        ang = math.pi / 2 * (i / 2) - math.pi / 2
        rad = sr if i % 2 == 0 else sr * 0.32
        pts.append((sx + rad * math.cos(ang), sy + rad * math.sin(ang)))
    d.polygon(pts, fill=AMBER)
    return img.resize((size, size), Image.LANCZOS)


def rounded(img, radius_frac=0.22):
    size = img.size[0]
    mask = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(mask)
    d.rounded_rectangle([0, 0, size, size], radius=int(size * radius_frac), fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out


def save_set(module, draw_fn):
    base = os.path.join(ROOT, module, "src/main/res")
    for density, size in DENSITIES.items():
        folder = os.path.join(base, f"mipmap-{density}")
        os.makedirs(folder, exist_ok=True)
        rounded(draw_fn(size)).save(os.path.join(folder, "ic_launcher.png"))
        # Ícone redondo
        img = draw_fn(size)
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse([0, 0, size, size], fill=255)
        out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        out.paste(img, (0, 0), mask)
        out.save(os.path.join(folder, "ic_launcher_round.png"))
    # Foreground adaptativo (432px, símbolo na zona segura)
    folder = os.path.join(base, "mipmap-xxxhdpi")
    fg = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
    symbol = draw_fn(300, transparent_bg=True)
    fg.paste(symbol, (66, 66), symbol)
    fg.save(os.path.join(folder, "ic_launcher_foreground.png"))
    print(module, "ícones gerados")


if __name__ == "__main__":
    save_set("eclipse", eclipse)
    save_set("luar", luar)
