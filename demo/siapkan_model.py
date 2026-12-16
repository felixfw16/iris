"""Ekspor YOLOv8n Open Images dan YOLO26n-depth ke demo/models tanpa menyentuh aset Android.

Kontrak dan checksum sama dengan scripts/prepare_objects.py dan scripts/prepare_depth.py.

objek: .tools/venv311/Scripts/python demo/siapkan_model.py objek
depth: $env:PYTHONPATH='.tools/depth-python'; .tools/venv311/Scripts/python demo/siapkan_model.py depth
depth-anything: $env:PYTHONPATH='.tools/da2-python'; .tools/venv311/Scripts/python demo/siapkan_model.py depth-anything
"""
from pathlib import Path
import hashlib
import json
import shutil
import sys
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / '.models'
OUT = ROOT / 'demo/models'
SOURCES = {
    'objek': ('yolov8n-oiv7.pt', 'https://github.com/ultralytics/assets/releases/download/v8.2.0/yolov8n-oiv7.pt',
              '3851dfbf39ed2a076b1f39215cc22dba64eb5646f282bf964703785b0bed6a41'),
    'depth': ('yolo26n-depth.pt', 'https://github.com/ultralytics/assets/releases/download/v8.4.0/yolo26n-depth.pt',
              'befed1b8561d8b2eaa66274b070cdfc9c44853bda6d6d62a04759f9383af74e9'),
}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fetch(kind):
    name, url, expected = SOURCES[kind]
    CACHE.mkdir(exist_ok=True)
    weights = CACHE / name
    if not weights.exists():
        partial = weights.with_suffix('.part')
        with urllib.request.urlopen(url, timeout=120) as source, partial.open('wb') as target:
            shutil.copyfileobj(source, target)
        partial.replace(weights)
    assert digest(weights) == expected, f'Checksum {name} tidak cocok'
    return weights


def export_objects():
    from ultralytics import YOLO
    model = YOLO(str(fetch('objek')))
    assert len(model.names) == 601
    output = Path(model.export(format='onnx', imgsz=640, opset=17, simplify=False, dynamic=False,
                               half=False, device='cpu', batch=1))
    shutil.move(str(output), OUT / 'objects_oiv7.onnx')
    translations = json.loads((ROOT / 'scripts/object_labels_id.json').read_text(encoding='utf-8'))
    labels = [translations[model.names[i]] for i in range(601)]
    (OUT / 'objects_labels.json').write_text(json.dumps(labels, ensure_ascii=False), encoding='utf-8')


def export_depth():
    import numpy as np
    import torch
    import ultralytics
    from ultralytics import YOLO
    assert ultralytics.__version__ == '8.4.150', 'Pakai PYTHONPATH=.tools/depth-python'
    model = YOLO(str(fetch('depth')), task='depth').model.float().eval()
    model.fuse()
    model.requires_grad_(False)
    # Cabang ekspor resmi menyertakan kalibrasi metrik dan upsampling 4x.
    model.model[-1].export = True
    sample = torch.from_numpy(np.random.default_rng(7).random((1, 3, 640, 640), dtype=np.float32))
    with torch.no_grad():
        torch.onnx.export(model, sample, str(OUT / 'depth_yolo26n.onnx'), input_names=['image'],
                          output_names=['depth'], opset_version=17, do_constant_folding=True)


DA2_ID = 'depth-anything/Depth-Anything-V2-Metric-Indoor-Small-hf'
DA2_REVISION = '8078d68a9c75a972131914f6afd0c1723be0da7f'


def export_depth_anything():
    """Depth Anything V2 Small metrik indoor (Hypersim, maks 20 m, Apache-2.0).

    Kode transformers mengubah ukuran patch menjadi int, sehingga ukuran input terkunci saat tracing.
    Karena itu ada dua berkas 3:4 dengan sisi pendek 518 (sama dengan preprocessor resmi).
    """
    import numpy as np
    import onnxruntime
    import torch
    from transformers import AutoModelForDepthEstimation
    model = AutoModelForDepthEstimation.from_pretrained(DA2_ID, revision=DA2_REVISION).float().eval()
    for name, (height, width) in {'potret': (686, 518), 'lanskap': (518, 686)}.items():
        target = OUT / f'depth_anything_v2_indoor_{name}.onnx'
        sample = torch.from_numpy(np.random.default_rng(7).standard_normal((1, 3, height, width), dtype=np.float32))
        with torch.no_grad():
            torch.onnx.export(model, sample, str(target), input_names=['pixel_values'], output_names=['predicted_depth'],
                              opset_version=17, do_constant_folding=True)
            expected = model(pixel_values=sample).predicted_depth.numpy()
        actual = onnxruntime.InferenceSession(str(target)).run(None, {'pixel_values': sample.numpy()})[0]
        assert actual.shape == (1, height, width), actual.shape
        print(name, 'selisih maks ONNX vs PyTorch:', float(np.abs(actual - expected).max()), 'm')


if __name__ == '__main__':
    OUT.mkdir(parents=True, exist_ok=True)
    {'objek': export_objects, 'depth': export_depth, 'depth-anything': export_depth_anything}[sys.argv[1]]()
    print('Selesai:', sorted(p.name for p in OUT.iterdir()))
