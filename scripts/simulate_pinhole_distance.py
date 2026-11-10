"""Simulasi Monte Carlo estimasi jarak dengan rumus pinhole.

    jarak = focal_px * tinggi_asli_m / tinggi_bbox_px

Tujuan: melihat seberapa besar error rumus pinhole sebelum diuji di HP, dari
dua sumber ketidakpastian:
  1. Tinggi asli objek berbeda dari nilai tabel (orang tidak semuanya 1,65 m).
  2. Bounding box YOLO tidak pas (terlalu besar/kecil beberapa persen).

Semua parameter di bawah adalah ASUMSI dan dapat diubah. Hasilnya bukan bukti
akurasi di dunia nyata; validasi tetap harus memakai meteran.

Jalankan:  python scripts/simulate_pinhole_distance.py
Keluaran:  tabel di terminal + evaluation/pinhole_simulation.svg
"""
import math
import random
import statistics
from pathlib import Path

SEED = 42
TRIALS = 3000

# Kamera (asumsi kamera utama HP, orientasi potret, frame analisis 960x1280).
IMAGE_HEIGHT_PX = 1280
VERTICAL_FOV_DEG = 66.0  # sisi panjang; di aplikasi hitung dari CameraCharacteristics
FOCAL_PX = (IMAGE_HEIGHT_PX / 2) / math.tan(math.radians(VERTICAL_FOV_DEG / 2))

# Error bounding box YOLO (asumsi): relatif 5% + 2 px.
BBOX_REL_SD = 0.05
BBOX_ABS_SD_PX = 2.0
MIN_BBOX_PX = 24  # objek terlalu kecil dianggap tidak terbaca

# Tinggi tabel yang dipakai aplikasi vs sebaran tinggi asli (asumsi).
OBJECTS = {
    #           tinggi_tabel, mean_asli, sd_asli
    "orang":    (1.65, 1.62, 0.09),
    "pintu":    (2.00, 2.00, 0.05),
    "kursi":    (0.85, 0.85, 0.08),
    "mobil":    (1.50, 1.52, 0.12),
    "botol":    (0.25, 0.25, 0.05),
}
DISTANCES = [0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0, 4.5, 5.0]


def estimate(true_distance, table_h, real_mean, real_sd, rng):
    real_h = max(0.05, rng.gauss(real_mean, real_sd))
    true_px = FOCAL_PX * real_h / true_distance
    if true_px > IMAGE_HEIGHT_PX * 0.98:
        return None  # objek terpotong frame, rumus tidak berlaku
    measured_px = true_px * (1 + rng.gauss(0, BBOX_REL_SD)) + rng.gauss(0, BBOX_ABS_SD_PX)
    if measured_px < MIN_BBOX_PX:
        return None
    return FOCAL_PX * table_h / measured_px


def percentile(values, q):
    values = sorted(values)
    k = (len(values) - 1) * q
    lo, hi = math.floor(k), math.ceil(k)
    return values[lo] + (values[hi] - values[lo]) * (k - lo)


def simulate(name, rng):
    table_h, mean, sd = OBJECTS[name]
    rows = []
    for d in DISTANCES:
        est = [e for e in (estimate(d, table_h, mean, sd, rng) for _ in range(TRIALS)) if e is not None]
        valid = len(est) / TRIALS
        if not est:
            rows.append((d, valid, None, None, None, None, None))
            continue
        rel = [abs(e - d) / d for e in est]
        rows.append((d, valid, statistics.median(est), percentile(est, .1), percentile(est, .9),
                     statistics.median(rel), sum(r <= .2 for r in rel) / len(rel)))
    return rows


def print_table(name, rows):
    print(f"\n== {name} (tinggi tabel {OBJECTS[name][0]} m) ==")
    print(" jarak  valid  median  P10-P90        err_median  dalam±20%")
    for d, valid, med, p10, p90, err, within in rows:
        if med is None:
            print(f" {d:4.1f} m  {valid:4.0%}   objek terpotong/terlalu kecil")
            continue
        print(f" {d:4.1f} m  {valid:4.0%}  {med:5.2f}  {p10:4.2f}-{p90:4.2f} m   {err:6.1%}     {within:5.0%}")


def sitting_person_case():
    # Kegagalan sistematis: orang duduk (~1,25 m) dihitung dengan tinggi berdiri 1,65 m.
    print("\n== Kasus gagal: orang DUDUK, rumus memakai tinggi berdiri ==")
    for d in (1.0, 2.0, 3.0):
        est = FOCAL_PX * 1.65 / (FOCAL_PX * 1.25 / d)
        print(f" jarak asli {d:.1f} m -> estimasi {est:.2f} m (lebih jauh {est / d - 1:.0%})")


def write_svg(rows, path):
    w, h, pad = 640, 420, 60
    x = lambda v: pad + (v / 5.5) * (w - 2 * pad)
    y = lambda v: h - pad - (v / 7.0) * (h - 2 * pad)
    pts = [r for r in rows if r[2] is not None]
    band = " ".join(f"{x(r[0]):.1f},{y(r[4]):.1f}" for r in pts) + " " + \
        " ".join(f"{x(r[0]):.1f},{y(r[3]):.1f}" for r in reversed(pts))
    median = " ".join(f"{x(r[0]):.1f},{y(r[2]):.1f}" for r in pts)
    ticks = "".join(
        f'<line x1="{x(t)}" y1="{h - pad}" x2="{x(t)}" y2="{h - pad + 5}" stroke="#333"/>'
        f'<text x="{x(t)}" y="{h - pad + 20}" font-size="12" text-anchor="middle">{t}</text>'
        for t in range(0, 6)) + "".join(
        f'<line x1="{pad - 5}" y1="{y(t)}" x2="{pad}" y2="{y(t)}" stroke="#333"/>'
        f'<text x="{pad - 10}" y="{y(t) + 4}" font-size="12" text-anchor="end">{t}</text>'
        for t in range(0, 8))
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" font-family="sans-serif">
<rect width="100%" height="100%" fill="white"/>
<text x="{w / 2}" y="28" font-size="16" font-weight="bold" text-anchor="middle">Simulasi pinhole: objek "orang" ({TRIALS} percobaan/jarak)</text>
<line x1="{pad}" y1="{h - pad}" x2="{w - pad}" y2="{h - pad}" stroke="#333"/>
<line x1="{pad}" y1="{pad}" x2="{pad}" y2="{h - pad}" stroke="#333"/>
{ticks}
<polygon points="{band}" fill="#80efce" fill-opacity="0.45"/>
<line x1="{x(0)}" y1="{y(0)}" x2="{x(5.5)}" y2="{y(5.5)}" stroke="#999" stroke-dasharray="6 4"/>
<polyline points="{median}" fill="none" stroke="#0a7d63" stroke-width="2.5"/>
<text x="{w / 2}" y="{h - 15}" font-size="13" text-anchor="middle">Jarak sebenarnya (m)</text>
<text x="18" y="{h / 2}" font-size="13" text-anchor="middle" transform="rotate(-90 18 {h / 2})">Jarak estimasi (m)</text>
<rect x="{pad + 15}" y="{pad}" width="14" height="10" fill="#80efce" fill-opacity="0.45"/>
<text x="{pad + 35}" y="{pad + 10}" font-size="12">rentang P10–P90</text>
<line x1="{pad + 15}" y1="{pad + 24}" x2="{pad + 29}" y2="{pad + 24}" stroke="#0a7d63" stroke-width="2.5"/>
<text x="{pad + 35}" y="{pad + 28}" font-size="12">median estimasi</text>
<line x1="{pad + 15}" y1="{pad + 42}" x2="{pad + 29}" y2="{pad + 42}" stroke="#999" stroke-dasharray="6 4"/>
<text x="{pad + 35}" y="{pad + 46}" font-size="12">ideal (estimasi = asli)</text>
</svg>'''
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(svg, encoding="utf-8")


def main():
    rng = random.Random(SEED)
    print(f"focal_px = {FOCAL_PX:.0f} px (tinggi frame {IMAGE_HEIGHT_PX} px, FOV vertikal {VERTICAL_FOV_DEG}°)")
    results = {name: simulate(name, rng) for name in OBJECTS}
    for name, rows in results.items():
        print_table(name, rows)
    sitting_person_case()
    out = Path(__file__).resolve().parent.parent / "evaluation" / "pinhole_simulation.svg"
    write_svg(results["orang"], out)
    print(f"\nGrafik: {out}")


if __name__ == "__main__":
    main()
