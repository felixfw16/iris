"""Membuat notebook Colab evaluation/yolo26_depth_colab.ipynb.

Notebook mereplikasi alur "Ukur jarak" IRIS 0.5.0 di foto biasa:
YOLOv8n Open Images V7 (601 kelas) + YOLO26n-depth, letterbox 640, ROI 40% tengah,
dan aturan VisionMath.reliableDepth. Format GROUND_TRUTH dan CSV sama dengan
notebook MoGe-2 agar hasilnya bisa dibandingkan.

Jalankan:  python scripts/build_yolo_depth_notebook.py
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
# Uji jarak YOLO26n-depth (alur IRIS 0.5.0)

Notebook ini meniru tombol **Ukur jarak** di IRIS, tetapi untuk foto:

1. **YOLOv8n Open Images V7** (601 kelas) mencari objek. Threshold 0,4, NMS lintas kelas IoU 0,5, maksimal 10 objek.
2. **YOLO26n-depth** membuat peta kedalaman metrik (meter) dari foto yang di-letterbox ke 640×640 (isi abu-abu 114).
3. Jarak diambil dari **40% tengah kotak**, lalu disaring dengan aturan IRIS (`VisionMath.reliableDepth`):
   - minimal 70% sampel berada di 0,5–5 m;
   - median absolute deviation ≤ maks(0,25 m; 20% median).

Bedanya dengan aplikasi: IRIS mengambil **3 pembacaan** berturut-turut dari kamera dan hanya menerima hasil yang konsisten. Di notebook ini satu foto = satu pembacaan.

Format `GROUND_TRUTH` dan CSV sama dengan notebook MoGe-2, jadi hasil keduanya bisa dibandingkan untuk foto yang sama.

**Cara pakai:** `Runtime → Run all`, upload foto, isi jarak meteran di `GROUND_TRUTH`, lalu jalankan ulang sel pengukuran.
""")

code("""
!pip -q install ultralytics==8.4.150 pillow-heif
""")

code("""
import hashlib, urllib.request
import numpy as np, pandas as pd, torch, matplotlib.pyplot as plt, matplotlib.patches as patches
from pathlib import Path
from PIL import Image, ImageOps
from pillow_heif import register_heif_opener
from ultralytics import YOLO

register_heif_opener()
SIZE = 640
# Bobot resmi yang sama dengan IRIS (scripts/prepare_depth.py dan prepare_objects.py).
WEIGHTS = {
    "yolo26n-depth.pt": ("https://github.com/ultralytics/assets/releases/download/v8.4.0/yolo26n-depth.pt",
                         "befed1b8561d8b2eaa66274b070cdfc9c44853bda6d6d62a04759f9383af74e9"),
    "yolov8n-oiv7.pt": ("https://github.com/ultralytics/assets/releases/download/v8.2.0/yolov8n-oiv7.pt",
                        "3851dfbf39ed2a076b1f39215cc22dba64eb5646f282bf964703785b0bed6a41"),
}
for name, (url, sha) in WEIGHTS.items():
    if not Path(name).exists():
        urllib.request.urlretrieve(url, name)
    actual = hashlib.sha256(Path(name).read_bytes()).hexdigest()
    assert actual == sha, f"Checksum {name} tidak cocok"

detector = YOLO("yolov8n-oiv7.pt")
assert len(detector.names) == 601
depth_model = YOLO("yolo26n-depth.pt", task="depth").model.float().eval()
depth_model.fuse()
# Cabang export resmi menyertakan kalibrasi metrik dan upsampling ke ukuran input (sama dengan ONNX di IRIS).
depth_model.model[-1].export = True
print("Model siap")
""")

code("""
def letterbox(img):
    # Sama dengan Ultralytics LetterBox: skala tetap aspek, padding tengah warna 114.
    W, H = img.size
    r = min(SIZE / W, SIZE / H)
    nw, nh = round(W * r), round(H * r)
    left, top = round((SIZE - nw) / 2 - .1), round((SIZE - nh) / 2 - .1)
    canvas = Image.new("RGB", (SIZE, SIZE), (114, 114, 114))
    canvas.paste(img.resize((nw, nh), Image.BILINEAR), (left, top))
    return canvas, r, left, top


def run_depth(img):
    boxed, r, left, top = letterbox(img)
    x = torch.from_numpy(np.asarray(boxed, np.float32) / 255.0).permute(2, 0, 1)[None]
    with torch.no_grad():
        out = depth_model(x)
    out = out[0] if isinstance(out, (list, tuple)) else out
    depth = out.reshape(SIZE, SIZE).cpu().numpy()
    return depth, (r, left, top)


def reliable_depth(values):
    # Port langsung VisionMath.reliableDepth dari IRIS. Mengembalikan (meter | None, alasan).
    valid = values[np.isfinite(values) & (values >= .5) & (values <= 5)]
    if len(values) == 0 or len(valid) < len(values) * .7:
        return None, f"hanya {len(valid) / max(1, len(values)):.0%} sampel di 0,5–5 m"
    center = float(np.median(valid))
    deviation = float(np.median(np.abs(valid - center)))
    if deviation > max(.25, center * .2):
        return None, f"sebaran {deviation:.2f} m terlalu besar"
    return center, "ok"


def measure(depth, geometry, box):
    r, left, top = geometry
    x1, y1, x2, y2 = [v * r for v in box]
    x1, x2, y1, y2 = x1 + left, x2 + left, y1 + top, y2 + top
    w, h = x2 - x1, y2 - y1
    # ROI 40% tengah, stride 2, persis seperti DepthVision.sample.
    l = int(np.clip(x1 + w * .3, 0, SIZE - 1)); rr = int(np.clip(x2 - w * .3, l, SIZE - 1))
    t = int(np.clip(y1 + h * .3, 0, SIZE - 1)); b = int(np.clip(y2 - h * .3, t, SIZE - 1))
    samples = depth[t:b + 1:2, l:rr + 1:2].ravel()
    iris, reason = reliable_depth(samples)
    full = depth[int(max(0, y1)):int(min(SIZE, y2)), int(max(0, x1)):int(min(SIZE, x2))].ravel()
    return {
        "jarak_iris_m": iris,                       # yang akan dibacakan IRIS (sebelum pembulatan 0,5 m)
        "dibacakan_iris": None if iris is None else round(iris * 2) / 2,
        "median_mentah_m": float(np.median(samples)),  # tanpa filter, untuk perbandingan
        "terdekat_m": float(np.percentile(full, 5)) if len(full) else None,
        "status_iris": reason,
    }


def position(box, width):
    cx = (box[0] + box[2]) / 2 / width
    return "kiri" if cx < .35 else "kanan" if cx > .65 else "depan"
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

- `GROUND_TRUTH`: `{"nama_file": {"label": jarak_meter}}`. Label memakai nama kelas Open Images (Inggris), misalnya `Laptop`, `Person`, `Chair`. Lihat label di gambar hasil.
- `MANUAL_BOXES`: `{"nama_file": [("label", x1, y1, x2, y2)]}` dalam piksel foto asli.
""")

code("""
GROUND_TRUTH = {
    # "IMG_0001.HEIC": {"Laptop": 0.80},
}
MANUAL_BOXES = {
    # "IMG_0001.HEIC": [("pintu", 100, 50, 400, 1200)],
}
""")

md("""
## Ukur
""")

code("""
rows = []
for name in PHOTOS:
    img = ImageOps.exif_transpose(Image.open(name)).convert("RGB")
    W, H = img.size
    depth, geometry = run_depth(img)
    found = []
    pred = detector(img, imgsz=SIZE, conf=.4, iou=.5, agnostic_nms=True, max_det=10, verbose=False)[0]
    for b in pred.boxes:
        found.append((detector.names[int(b.cls)], *[float(v) for v in b.xyxy[0]], float(b.conf)))
    for label, *box in MANUAL_BOXES.get(name, []):
        found.append((label, *box, 1.0))

    fig, ax = plt.subplots(1, 2, figsize=(12, 7))
    ax[0].imshow(img); ax[0].set_title(name); ax[0].axis("off")
    r, left, top = geometry
    crop = depth[top:top + round(H * r), left:left + round(W * r)]  # buang padding letterbox
    shown = ax[1].imshow(crop, cmap="turbo"); ax[1].set_title("Kedalaman YOLO26n-depth (m)"); ax[1].axis("off")
    plt.colorbar(shown, ax=ax[1], fraction=.046)
    for label, x1, y1, x2, y2, conf in found:
        m = measure(depth, geometry, (x1, y1, x2, y2))
        truth = GROUND_TRUTH.get(name, {}).get(label)
        row = {"foto": name, "objek": label, "posisi": position((x1, y1, x2, y2), W), "conf": round(conf, 2),
               **m, "jarak_asli_m": truth}
        if truth:
            row["error_mentah_%"] = round(100 * (m["median_mentah_m"] - truth) / truth, 1)
            if m["jarak_iris_m"] is not None:
                row["error_iris_%"] = round(100 * (m["jarak_iris_m"] - truth) / truth, 1)
        rows.append(row)
        if m["jarak_iris_m"] is not None:
            text = f"{label}: {m['jarak_iris_m']:.2f} m (terdekat {m['terdekat_m']:.2f})"
            color = "lime"
        else:
            text = f"{label}: ditolak IRIS ({m['status_iris']}), mentah {m['median_mentah_m']:.2f} m"
            color = "orange"
        ax[0].add_patch(patches.Rectangle((x1, y1), x2 - x1, y2 - y1, fill=False, color=color, lw=2))
        ax[0].text(x1, max(0, y1 - 8), text, color="black", backgroundcolor=color, fontsize=9)
    plt.tight_layout(); plt.show()

result = pd.DataFrame(rows)
pd.set_option("display.precision", 2)
result
""")

md("""
## Ringkasan error dan ekspor CSV
""")

code("""
for column in ["error_mentah_%", "error_iris_%"]:
    if column in result:
        scored = result[column].dropna()
        if len(scored):
            print(f"{column}: n={len(scored)}, median |error|={scored.abs().median():.1f}%, "
                  f"dalam ±20%={(scored.abs() <= 20).mean() * 100:.0f}%")
if "jarak_asli_m" in result:
    tested = result.dropna(subset=["jarak_asli_m"])
    if len(tested):
        print(f"Ditolak filter IRIS: {tested['jarak_iris_m'].isna().mean() * 100:.0f}% dari objek yang diuji")
result.to_csv("hasil_yolo26_depth.csv", index=False)
files.download("hasil_yolo26_depth.csv")
""")

md("""
## Cara membaca hasil

- **jarak_iris_m**: jarak setelah filter IRIS. **dibacakan_iris**: nilai yang akan diucapkan (dibulatkan 0,5 m).
- **Kotak oranye / ditolak**: IRIS akan mengatakan "jarak belum dapat diperkirakan". Penyebab umum: objek lebih dekat dari 0,5 m, atau 40% tengah kotak berisi latar belakang.
- **median_mentah_m**: nilai sebelum filter, berguna untuk melihat apakah filter terlalu ketat.
- **Kedalaman** YOLO26n-depth adalah jarak sumbu kamera (Z). Untuk objek di tengah foto nilainya hampir sama dengan jarak lurus; untuk objek di pinggir sedikit lebih kecil.
- Bandingkan dengan `hasil_moge2.csv` dari notebook MoGe-2 untuk foto dan `jarak_asli_m` yang sama.
""")

notebook = {
    "cells": CELLS,
    "metadata": {"kernelspec": {"display_name": "Python 3", "name": "python3"},
                 "language_info": {"name": "python"}, "colab": {"provenance": []}},
    "nbformat": 4, "nbformat_minor": 4,
}
out = Path(__file__).resolve().parent.parent / "evaluation" / "yolo26_depth_colab.ipynb"
out.write_text(json.dumps(notebook, ensure_ascii=False, indent=1), encoding="utf-8")
print(out)
