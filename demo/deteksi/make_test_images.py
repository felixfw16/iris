"""Synthetic test cards for the agent's money and medicine plans: demo/deteksi/uji/*.jpg

python demo/deteksi/make_test_images.py

The money cards only carry the printed words a reader needs (BANK INDONESIA, the number, RUPIAH) on a
plain card stamped SPESIMEN UJI; they do not copy any banknote design. Real photos of real notes and
medicine packs are still needed for the evaluation (see testcases.json, "manual" cases).
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent / "uji"


def font(size, bold=False):
    for name in (("arialbd.ttf" if bold else "arial.ttf"), "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default(size=size)


def money_card(value, words, colour):
    card = Image.new("RGB", (620, 300), colour)
    draw = ImageDraw.Draw(card)
    draw.rectangle([8, 8, 611, 291], outline=(255, 255, 255), width=4)
    draw.text((28, 22), "BANK INDONESIA", fill=(255, 255, 255), font=font(34, True))
    draw.text((28, 90), f"{value:,}".replace(",", "."), fill=(255, 255, 255), font=font(88, True))
    draw.text((28, 200), f"{words} RUPIAH", fill=(255, 255, 255), font=font(30, True))
    draw.text((430, 250), "SPESIMEN UJI", fill=(255, 255, 255), font=font(22))
    return card


def scene(cards, size=(1280, 720)):
    """Cards on a wooden-ish table, slightly apart, so the detector sees separate objects."""
    picture = Image.new("RGB", size, (150, 112, 78))
    draw = ImageDraw.Draw(picture)
    for y in range(0, size[1], 24):
        draw.line([(0, y), (size[0], y + 8)], fill=(138, 102, 70), width=3)
    x = 60
    for card in cards:
        picture.paste(card, (x, (size[1] - card.height) // 2))
        x += card.width + 40
    return picture


def medicine(name, lines, colour=(31, 91, 163)):
    label = Image.new("RGB", (900, 640), (234, 228, 218))
    draw = ImageDraw.Draw(label)
    draw.rounded_rectangle([60, 50, 840, 590], 24, fill=(248, 248, 244), outline=colour, width=6)
    draw.rectangle([63, 53, 837, 150], fill=colour)
    draw.text((90, 72), name, fill=(255, 255, 255), font=font(54, True))
    y = 180
    for text, size, bold in lines:
        draw.text((95, y), text, fill=(25, 25, 25), font=font(size, bold))
        y += size + 26
    return label


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    scene([money_card(50000, "LIMA PULUH RIBU", (46, 110, 140))]).save(OUT / "uang_50000.jpg", quality=92)
    scene([money_card(100000, "SERATUS RIBU", (176, 52, 58)), money_card(20000, "DUA PULUH RIBU", (62, 128, 76))],
          (1400, 720)).save(OUT / "uang_100000_20000.jpg", quality=92)
    # A price tag: a number with RUPIAH-like context but no BANK INDONESIA; must not be read as money.
    tag = Image.new("RGB", (620, 300), (250, 240, 120))
    d = ImageDraw.Draw(tag)
    d.text((30, 40), "HARGA PROMO", fill=(20, 20, 20), font=font(40, True))
    d.text((30, 120), "Rp 25.000", fill=(200, 20, 20), font=font(80, True))
    scene([tag]).save(OUT / "label_harga.jpg", quality=92)
    medicine("AMOXICILLIN 500 mg", [
        ("Antibiotik - harus dengan resep dokter", 32, False),
        ("Dosis: 3 kali sehari 1 kapsul", 36, True),
        ("Habiskan sesuai resep dokter", 32, False),
        ("Kedaluwarsa: 20 Juni 2027", 40, True),
        ("Isi: 10 kapsul", 30, False),
    ]).save(OUT / "obat_amoxicillin.jpg", quality=92)
    medicine("OBAT BATUK SIRUP", [
        ("Meredakan batuk berdahak", 32, False),
        ("Dosis dewasa: 3 kali sehari 1 sendok takar", 32, True),
        ("Kocok dahulu sebelum diminum", 32, False),
        ("Kedaluwarsa: 05 Januari 2024", 40, True),
        ("Isi: 60 ml", 30, False),
    ], (140, 60, 40)).save(OUT / "obat_kedaluwarsa.jpg", quality=92)
    # A corridor sign, for "bacakan tulisan" and "toiletnya di mana".
    sign = Image.new("RGB", (1280, 720), (205, 205, 200))
    d = ImageDraw.Draw(sign)
    d.rectangle([260, 170, 1020, 550], fill=(20, 70, 140))
    d.text((310, 200), "TOILET", fill=(255, 255, 255), font=font(110, True))
    d.text((310, 350), "Belok kanan", fill=(255, 255, 255), font=font(60))
    d.text((310, 440), "Lantai 2", fill=(255, 255, 255), font=font(60))
    sign.save(OUT / "papan_toilet.jpg", quality=92)
    # A dark room with one lit lamp at the top right, and the same room with the lamp off.
    import random
    random.seed(1)
    for name, lit in (("ruang_lampu_menyala.jpg", True), ("ruang_gelap.jpg", False)):
        room = Image.new("RGB", (1280, 720), (28, 26, 30))
        d = ImageDraw.Draw(room)
        for _ in range(4000):
            x, y = random.randrange(1280), random.randrange(720)
            g = random.randrange(15, 45)
            d.point((x, y), fill=(g, g, g))
        if lit:
            for r, c in ((150, 70), (110, 140), (80, 210), (50, 255)):
                d.ellipse([1000 - r, 120 - r, 1000 + r, 120 + r], fill=(c, c, int(c * .9)))
        room.save(OUT / name, quality=92)
    # A product held up to the camera: a milk carton label.
    carton = Image.new("RGB", (1280, 720), (120, 120, 118))
    d = ImageDraw.Draw(carton)
    d.rectangle([420, 90, 860, 650], fill=(250, 250, 245), outline=(90, 60, 30), width=6)
    d.rectangle([420, 90, 860, 230], fill=(110, 70, 40))
    d.text((450, 115), "SUSU UHT", fill=(255, 255, 255), font=font(64, True))
    d.text((450, 260), "Rasa Cokelat", fill=(60, 40, 20), font=font(48, True))
    d.text((450, 340), "250 ml", fill=(60, 40, 20), font=font(44))
    d.text((450, 560), "Baik digunakan sebelum", fill=(60, 40, 20), font=font(26))
    d.text((450, 595), "10 Januari 2027", fill=(60, 40, 20), font=font(30, True))
    carton.save(OUT / "produk_susu.jpg", quality=92)
    # A red T-shirt laid flat in the middle, for "baju ini warna apa".
    shirt = Image.new("RGB", (1280, 720), (215, 210, 200))
    d = ImageDraw.Draw(shirt)
    d.polygon([(470, 140), (560, 110), (720, 110), (810, 140), (930, 260), (850, 330), (790, 280), (790, 640),
               (490, 640), (490, 280), (430, 330), (350, 260)], fill=(196, 30, 45))
    d.ellipse([590, 100, 690, 160], fill=(215, 210, 200))
    shirt.save(OUT / "baju_merah.jpg", quality=92)
    print("ditulis:", ", ".join(sorted(p.name for p in OUT.glob("*.jpg"))))
