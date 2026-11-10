"""Membuat notebook Colab evaluation/moge2_distance_colab.ipynb.

Notebook menguji MoGe-2 (litert-community/MoGe-2-LiteRT) untuk mengukur jarak
dan tinggi objek dalam meter dari foto biasa, misalnya foto iPhone.

Jalankan:  python scripts/build_moge_notebook.py
"""
import json
from pathlib import Path

CELLS = []


def md(text):
    CELLS.append({"cell_type": "markdown", "metadata": {}, "source": text.strip("\n").splitlines(keepends=True)})


def code(text):
    CELLS.append({"cell_type": "code", "metadata": {}, "execution_count": None, "outputs": [],
                  "source": text.strip("\n").splitlines(keepends=True)})


md("""
# Uji jarak MoGe-2 untuk IRIS

Notebook ini menjalankan **MoGe-2 ViT-S (LiteRT)**, model yang sama dengan demo browser, lalu menampilkan **angka meter**:

- **Jarak** ke objek (median jarak titik 3D di 40% tengah kotak).
- **Tinggi objek** (rentang vertikal titik yang kedalamannya dekat dengan objek).

Kotak objek dicari otomatis dengan **YOLOv8n** (80 kelas COCO). Kotak manual juga bisa ditambahkan.

**Cara pakai**
1. `Runtime → Run all`.
2. Upload foto saat diminta (JPG/PNG/HEIC dari iPhone).
3. Isi `GROUND_TRUTH` dengan jarak hasil meteran, lalu jalankan ulang sel pengukuran untuk melihat error.
4. Unduh `hasil_moge2.csv` untuk tabel skripsi.

**Catatan:** foto diubah ke 448×448 seperti contoh di model card (aspek gambar ikut berubah). Hasil adalah estimasi model dan harus dibandingkan dengan meteran.
""")

code("""
!pip -q install ai-edge-litert ultralytics huggingface_hub pillow-heif
""")

code("""
import numpy as np, pandas as pd, matplotlib.pyplot as plt, matplotlib.patches as patches
from PIL import Image, ImageOps
from pillow_heif import register_heif_opener
from huggingface_hub import hf_hub_download
from ai_edge_litert.interpreter import Interpreter
from scipy.optimize import least_squares
from ultralytics import YOLO

register_heif_opener()
SIZE = 448
# FP32 untuk CPU; model card menyebut versi FP16 sangat lambat di CPU (XNNPACK).
model_path = hf_hub_download("litert-community/MoGe-2-LiteRT", "moge.tflite")
moge = Interpreter(model_path=model_path, num_threads=4)
moge.allocate_tensors()
moge_in = moge.get_input_details()[0]
moge_out = moge.get_output_details()
print("input :", moge_in["shape"])
for o in moge_out:
    print("output:", o["name"], o["shape"])
yolo = YOLO("yolov8n.pt")
""")

code("""
def to_hwc(t, channels):
    t = np.asarray(t)[0]
    if t.shape[0] == channels and t.shape[-1] != channels:  # NCHW -> HWC
        t = np.moveaxis(t, 0, -1)
    return t.reshape(SIZE, SIZE, channels)


def uv_grid(aspect=1.0):
    # Koordinat bidang gambar ternormalisasi (relatif setengah diagonal), seperti di repo MoGe.
    span_x = aspect / np.sqrt(1 + aspect ** 2)
    span_y = 1 / np.sqrt(1 + aspect ** 2)
    u = np.linspace(-span_x * (SIZE - 1) / SIZE, span_x * (SIZE - 1) / SIZE, SIZE)
    v = np.linspace(-span_y * (SIZE - 1) / SIZE, span_y * (SIZE - 1) / SIZE, SIZE)
    return np.stack(np.meshgrid(u, v), -1), span_x


def recover_shift(points, valid, step=7):
    # Point map MoGe bersifat affine (kedalaman bisa bergeser). Cari shift z dan focal
    # yang membuat proyeksi titik paling cocok dengan posisi piksel (pendekatan repo MoGe).
    uv_all, _ = uv_grid()
    keep = valid[::step, ::step]
    uv = uv_all[::step, ::step][keep]
    p = points[::step, ::step][keep]
    xy, z = p[:, :2], p[:, 2]

    def residual(s):
        proj = xy / (z + s[0])[:, None]
        f = (proj * uv).sum() / np.square(proj).sum()
        return (f * proj - uv).ravel()

    shift = float(least_squares(residual, x0=[0.0], ftol=1e-3, method="lm").x[0])
    proj = xy / (z + shift)[:, None]
    focal = float((proj * uv).sum() / np.square(proj).sum())
    return shift, focal


def run_moge(img):
    x = np.asarray(img.resize((SIZE, SIZE), Image.BILINEAR), np.float32) / 255.0
    moge.set_tensor(moge_in["index"], x.transpose(2, 0, 1)[None])
    moge.invoke()
    outs = [moge.get_tensor(o["index"]) for o in moge_out]
    triples, mask, scale = [], None, None
    for t in outs:
        if t.size == 1:
            scale = float(t.reshape(-1)[0])
        elif t.size == SIZE * SIZE:
            mask = t.reshape(SIZE, SIZE)
        else:
            triples.append(to_hwc(t, 3))
    # Output normal punya panjang vektor 1; sisanya adalah point map.
    unit_error = [np.abs(np.linalg.norm(t, axis=-1) - 1).mean() for t in triples]
    normal = triples[int(np.argmin(unit_error))]
    points = triples[1 - int(np.argmin(unit_error))].astype(np.float64)
    if mask.min() < 0 or mask.max() > 1:
        mask = 1 / (1 + np.exp(-mask))
    if scale <= 0:
        scale = float(np.exp(scale))
    valid = mask > 0.5
    shift, focal = recover_shift(points, valid)
    points[..., 2] += shift
    points *= scale
    valid &= points[..., 2] > 0
    _, span_x = uv_grid()
    info = {"scale": scale, "shift": shift, "fov_x_deg": float(np.degrees(2 * np.arctan(span_x / focal)))}
    return points, valid, info


def measure(points, valid, box, width, height):
    sx, sy = SIZE / width, SIZE / height
    x1, y1, x2, y2 = box
    gx1, gx2 = int(x1 * sx), max(int(x1 * sx) + 1, int(x2 * sx))
    gy1, gy2 = int(y1 * sy), max(int(y1 * sy) + 1, int(y2 * sy))
    bw, bh = gx2 - gx1, gy2 - gy1
    # 40% tengah kotak, sama seperti aturan ROI di IRIS.
    cx1, cx2 = gx1 + int(bw * .3), gx2 - int(bw * .3)
    cy1, cy2 = gy1 + int(bh * .3), gy2 - int(bh * .3)
    core = points[cy1:cy2 + 1, cx1:cx2 + 1][valid[cy1:cy2 + 1, cx1:cx2 + 1]]
    if len(core) < 20:
        return None
    dist = np.linalg.norm(core, axis=-1)
    med_dist, med_z = float(np.median(dist)), float(np.median(core[:, 2]))
    spread = float(np.median(np.abs(dist - med_dist)))
    # Tinggi: hanya titik yang kedalamannya dekat objek, supaya tembok di belakang tidak ikut.
    region = points[gy1:gy2, gx1:gx2][valid[gy1:gy2, gx1:gx2]]
    near = region[np.abs(region[:, 2] - med_z) <= max(.3, .25 * med_z)]
    obj_h = float(np.percentile(near[:, 1], 98) - np.percentile(near[:, 1], 2)) if len(near) > 50 else None
    # Titik terdekat objek (persentil 5 agar satu piksel noise tidak menentukan hasil).
    nearest = float(np.percentile(np.linalg.norm(region, axis=-1), 5)) if len(region) > 50 else None
    touches_edge = y1 <= 2 or y2 >= height - 2
    return {"jarak_m": med_dist, "terdekat_m": nearest, "kedalaman_m": med_z, "sebaran_m": spread,
            "tinggi_m": obj_h, "terpotong_frame": touches_edge}
""")

md("""
## Upload foto
""")

code("""
from google.colab import files
uploaded = files.upload()
PHOTOS = list(uploaded.keys())
print(PHOTOS)
""")

md("""
## Isi data meteran (opsional) dan kotak manual

- `GROUND_TRUTH`: `{"nama_file": {"label": jarak_meter}}`. Label memakai nama hasil YOLO (Inggris), misalnya `person`, `chair`.
- `MANUAL_BOXES`: `{"nama_file": [("label", x1, y1, x2, y2)]}` dalam piksel foto asli, untuk objek yang tidak terdeteksi YOLO.
""")

code("""
GROUND_TRUTH = {
    # "IMG_0001.HEIC": {"person": 2.0, "chair": 1.5},
}
MANUAL_BOXES = {
    # "IMG_0001.HEIC": [("pintu", 100, 50, 400, 1200)],
}
YOLO_CONF = 0.4
""")

md("""
## Ukur
""")

code("""
rows = []
for name in PHOTOS:
    img = ImageOps.exif_transpose(Image.open(name)).convert("RGB")  # rotasi iPhone
    W, H = img.size
    points, valid, info = run_moge(img)
    found = []
    for b in yolo(img, conf=YOLO_CONF, verbose=False)[0].boxes:
        found.append((yolo.names[int(b.cls)], *[float(v) for v in b.xyxy[0]], float(b.conf)))
    for label, *box in MANUAL_BOXES.get(name, []):
        found.append((label, *box, 1.0))

    fig, ax = plt.subplots(1, 2, figsize=(12, 7))
    ax[0].imshow(img); ax[0].set_title(name); ax[0].axis("off")
    depth = np.where(valid, points[..., 2], np.nan)
    shown = ax[1].imshow(depth, cmap="turbo"); ax[1].set_title("Kedalaman MoGe-2 (m)"); ax[1].axis("off")
    plt.colorbar(shown, ax=ax[1], fraction=.046)
    for label, x1, y1, x2, y2, conf in found:
        m = measure(points, valid, (x1, y1, x2, y2), W, H)
        truth = GROUND_TRUTH.get(name, {}).get(label)
        row = {"foto": name, "objek": label, "conf": round(conf, 2), **(m or {}),
               "jarak_asli_m": truth, **info}
        if m and truth:
            row["error_%"] = round(100 * (m["jarak_m"] - truth) / truth, 1)
        rows.append(row)
        text = f"{label}: " + (f"{m['jarak_m']:.2f} m (terdekat {m['terdekat_m']:.2f} m)" if m and m["terdekat_m"] else
                               f"{m['jarak_m']:.2f} m" if m else "tidak terukur")
        if m and m["tinggi_m"]:
            text += f", tinggi {m['tinggi_m']:.2f} m"
        ax[0].add_patch(patches.Rectangle((x1, y1), x2 - x1, y2 - y1, fill=False, color="lime", lw=2))
        ax[0].text(x1, max(0, y1 - 8), text, color="black", backgroundcolor="lime", fontsize=9)
    plt.tight_layout(); plt.show()
    print(f"scale={info['scale']:.3f}  shift={info['shift']:.3f}  FOV horizontal≈{info['fov_x_deg']:.0f}°")

result = pd.DataFrame(rows)
pd.set_option("display.precision", 2)
result
""")

md("""
## Ringkasan error dan ekspor CSV
""")

code("""
if "error_%" in result:
    scored = result.dropna(subset=["error_%"])
    print("Jumlah objek dengan data meteran:", len(scored))
    print("Median |error|:", scored["error_%"].abs().median(), "%")
    print("Dalam ±20%:", (scored["error_%"].abs() <= 20).mean() * 100, "%")
result.to_csv("hasil_moge2.csv", index=False)
files.download("hasil_moge2.csv")
""")

md("""
## Cara membaca hasil

- **jarak_m**: jarak lurus kamera ke bagian tengah objek. **terdekat_m**: jarak ke bagian objek yang paling dekat (misalnya tepi depan keyboard). **kedalaman_m**: jarak sumbu kamera (yang dipakai YOLO26n-depth di IRIS).
- **sebaran_m** besar berarti titik di tengah kotak tidak konsisten (objek tipis, tembus pandang, atau tertutup).
- **terpotong_frame = True**: objek menyentuh tepi atas/bawah foto, jadi tinggi tidak bisa dipercaya.
- **FOV horizontal** yang jauh dari kamera asli menandakan geometri kurang tepat. Pengubahan foto ke 448×448 juga memengaruhi FOV.
- Jika semua jarak meleset dengan rasio yang sama (misal selalu 20% terlalu jauh), masalahnya ada di skala dan bisa dikoreksi dengan kalibrasi.
""")

notebook = {
    "cells": CELLS,
    "metadata": {"kernelspec": {"display_name": "Python 3", "name": "python3"},
                 "language_info": {"name": "python"}, "colab": {"provenance": []}},
    "nbformat": 4, "nbformat_minor": 4,
}
out = Path(__file__).resolve().parent.parent / "evaluation" / "moge2_distance_colab.ipynb"
out.write_text(json.dumps(notebook, ensure_ascii=False, indent=1), encoding="utf-8")
print(out)
