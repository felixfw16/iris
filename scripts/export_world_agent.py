"""Exports open-vocabulary YOLO-World for the phone agent, without CLIP on the phone.

YOLO_CONFIG_DIR=.models/yolo-config .tools/sim-venv/Scripts/python.exe scripts/export_world_agent.py

Writes to android/app/src/main/assets/models/:
- agent_world.onnx        YOLOv8s-WorldV2 whose class text embeddings are an INPUT:
                          image [1,3,640,640] RGB/255 letterboxed (gray 114), text [1,8,512] (L2-normalised CLIP
                          ViT-B/32 text features) -> [1,12,8400] (cx,cy,w,h in input pixels, 8 class scores).
                          The head fixes the class count at export, so there are 8 slots; unused slots repeat a
                          used embedding and their scores are ignored.
- agent_world_vocab.bin   float16 [V,512] CLIP text features of every vocabulary name (same order as below).
- agent_world_vocab.json  the V names (LVIS 1203 + Objects365 365 + IRIS extras, lower case, de-duplicated).
The phone asks Gemma for an English name and looks it up here; CLIP itself never runs on the phone.
Checked against ultralytics' own YOLO-World prediction on demo/samples/bus.jpg.
"""
from pathlib import Path
import json

import numpy as np
import onnxruntime as ort
import torch
import yaml
from PIL import Image
from ultralytics import YOLOWorld
import ultralytics

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "android/app/src/main/assets/models"
SLOTS = 8
EXTRA = ["person", "man", "woman", "child", "door", "table", "chair", "shoe", "sandal", "bag", "bottle", "cup", "glass",
         "laptop", "phone", "book", "shelf", "sink", "bed", "pillow", "cabinet", "trash can", "fan", "lamp", "monitor",
         "rug", "clothes", "towel", "box", "plastic bag", "cable", "backpack", "window", "curtain", "mirror", "stairs",
         "rice cooker", "plate", "bowl", "faucet", "shoe rack", "television", "sofa", "refrigerator", "wall clock",
         "remote control", "car", "motorcycle", "bicycle", "bus", "truck", "traffic light", "traffic sign", "pole",
         "tree", "potted plant", "sidewalk", "crosswalk", "bench", "dog", "cat", "umbrella", "fence", "cart",
         "traffic cone", "pothole", "puddle", "hole", "step", "banknote", "money", "medicine box", "pill bottle",
         "medicine", "wallet", "key", "glasses", "watch", "spoon", "fork", "knife", "toothbrush", "charger", "jacket",
         "building", "wall", "floor", "road", "stroller", "wheelchair", "elevator", "escalator", "ramp", "gate"]


class Agentic(torch.nn.Module):
    def __init__(self, world):
        super().__init__()
        self.world = world

    def forward(self, image, text):
        return self.world.predict(image, txt_feats=text)


def names():
    base = Path(ultralytics.__file__).parent / "cfg/datasets"
    found = list(EXTRA)
    for name in ("lvis.yaml", "Objects365.yaml"):
        data = yaml.safe_load((base / name).read_text(encoding="utf-8"))
        found += [str(v) for v in data["names"].values()]
    clean = []
    for n in found:
        n = n.lower().replace("_", " ").replace("/", " ").strip()
        n = " ".join(n.split())
        if n and n not in clean:
            clean.append(n)
    return clean


def letterbox(image):
    scale = min(640 / image.width, 640 / image.height)
    w, h = round(image.width * scale), round(image.height * scale)
    canvas = Image.new("RGB", (640, 640), (114, 114, 114))
    canvas.paste(image.resize((w, h), Image.BILINEAR), ((640 - w) // 2, (640 - h) // 2))
    return np.asarray(canvas, np.float32).transpose(2, 0, 1)[None] / 255, scale, (640 - w) // 2, (640 - h) // 2


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    model = YOLOWorld(str(ROOT / ".models/yolov8s-worldv2.pt"))
    vocabulary = names()
    model.set_classes(vocabulary[:SLOTS])  # loads CLIP, sets nc = 8
    clip_model = model.model.clip_model
    import clip
    with torch.no_grad():
        feats = torch.cat([clip_model.encode_text(clip.tokenize(vocabulary[i:i + 256])).float() for i in range(0, len(vocabulary), 256)])
        feats = feats / feats.norm(dim=-1, keepdim=True)
    (OUT / "agent_world_vocab.bin").write_bytes(feats.numpy().astype(np.float16).tobytes())
    (OUT / "agent_world_vocab.json").write_text(json.dumps(vocabulary, ensure_ascii=False), encoding="utf-8")

    world = model.model.float().eval()
    for m in world.modules():
        if hasattr(m, "export"):
            m.export, m.format = True, "onnx"
    world.model[-1].nc = SLOTS
    image = Image.open(ROOT / "demo/samples/bus.jpg").convert("RGB")
    pixels, scale, left, top = letterbox(image)
    index = [vocabulary.index(n) for n in ("person", "bus", "shoe", "bag")]
    text = feats[index + index[:1] * (SLOTS - len(index))][None]
    target = OUT / "agent_world.onnx"
    torch.onnx.export(Agentic(world), (torch.from_numpy(pixels), text), str(target), opset_version=17,
                      input_names=["image", "text"], output_names=["output"])
    out = ort.InferenceSession(str(target)).run(None, {"image": pixels, "text": text.numpy()})[0]
    print("onnx output", out.shape, f"{target.stat().st_size / 1e6:.1f} MB, vocab {len(vocabulary)} names")
    scores = out[0, 4:4 + len(index)]
    for k, name in enumerate(("person", "bus", "shoe", "bag")):
        print(f"  onnx {name}: {(scores[k] > .25).sum()} anchors > 0.25, max {scores[k].max():.2f}")
    reference = YOLOWorld(str(ROOT / ".models/yolov8s-worldv2.pt"))
    reference.set_classes(["person", "bus", "shoe", "bag"])
    r = reference.predict(image, conf=.25, verbose=False)[0]
    print("  ultralytics:", {n: int((r.boxes.cls == k).sum()) for k, n in enumerate(("person", "bus", "shoe", "bag"))})
