"""Export TIPSv2-B/14 DPT metric depth (NYU Depth V2 head) to a fixed Android ONNX contract.

PYTHONPATH=.tools/tips-python .tools/venv311/Scripts/python.exe scripts/prepare_tips_depth.py [IMAGE ...]
Set TIPS_SIZE=224 for the faster walking-mode export (default 448).

Input  : RGB float32 [0, 1] NCHW [1, 3, S, S], resized directly (no crop, no mean/std).
Output : depth [1, 1, S, S] in metres.
Checks ONNX against PyTorch, times CPU inference and prints depth statistics per image.
"""
from pathlib import Path
import hashlib
import json
import os
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
SIZE = int(os.environ.get("TIPS_SIZE", "448"))
OUT = ROOT / (".models/depth_tipsv2_b14.onnx" if SIZE == 448 else f".models/depth_tipsv2_b14_{SIZE}.onnx")
REPO, REVISION = "google/tipsv2-b14-dpt", "da81b552538c453432e7a1efea39737c89580424"


def main():
    import numpy as np
    import onnxruntime as ort
    import torch
    from PIL import Image
    from transformers import AutoModel

    # torch 2.4.0 on Windows CPU gave run-to-run differences and NaN with several threads
    # (same workaround as prepare_objects.py).
    torch.set_num_threads(1)
    torch.backends.mkldnn.enabled = False
    model = AutoModel.from_pretrained(REPO, revision=REVISION, trust_remote_code=True).eval()

    class Depth(torch.nn.Module):
        def __init__(self, inner):
            super().__init__()
            self.inner = inner

        def forward(self, pixel_values):
            return self.inner.predict_depth(pixel_values)

    wrapper = Depth(model).eval()
    sample = torch.rand(1, 3, SIZE, SIZE)
    with torch.no_grad():
        reference = wrapper(sample)
        # The backbone resizes its position embedding with antialiased bilinear interpolation,
        # which ONNX Resize cannot express (2.4 m error). The input size is fixed, so compute
        # the 448 px embedding once in PyTorch and freeze it; forward then skips interpolation.
        encoder = model.vision_encoder
        grid = (SIZE // encoder.patch_size) ** 2
        tokens = torch.zeros(1, grid + 1, encoder.pos_embed.shape[-1])
        if encoder.pos_embed.shape[1] != grid + 1:
            encoder.pos_embed = torch.nn.Parameter(encoder.interpolate_pos_encoding(tokens, SIZE, SIZE).detach())
        frozen = wrapper(sample)
    print(f"frozen position embedding error {float((frozen - reference).abs().max()):.6f} m", flush=True)
    print("torch output", tuple(reference.shape), float(reference.min()), float(reference.max()), flush=True)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    torch.onnx.export(wrapper, sample, str(OUT), input_names=["pixel_values"], output_names=["depth"], opset_version=17,
                      do_constant_folding=True)
    session = ort.InferenceSession(str(OUT), providers=["CPUExecutionProvider"])
    exported = session.run(None, {"pixel_values": sample.numpy()})[0]
    error = float(np.abs(exported - reference.numpy()).max())
    print(f"onnx max abs error {error:.5f} m", flush=True)
    assert error < 1e-2, "ONNX does not match PyTorch"
    started = time.perf_counter()
    for _ in range(3):
        session.run(None, {"pixel_values": sample.numpy()})
    print(f"desktop onnx {1000 * (time.perf_counter() - started) / 3:.0f} ms", flush=True)
    for path in sys.argv[1:]:
        image = Image.open(path).convert("RGB").resize((SIZE, SIZE), Image.BILINEAR)
        tensor = np.asarray(image, dtype=np.float32).transpose(2, 0, 1)[None] / 255
        depth = session.run(None, {"pixel_values": tensor})[0][0, 0]
        center = depth[SIZE * 2 // 5: SIZE * 3 // 5, SIZE * 2 // 5: SIZE * 3 // 5]
        print(f"{Path(path).name}: min {depth.min():.2f} median {np.median(depth):.2f} max {depth.max():.2f} "
              f"centre {np.median(center):.2f} m", flush=True)
    digest = hashlib.sha256(OUT.read_bytes()).hexdigest()
    print(json.dumps({"file": OUT.name, "size": OUT.stat().st_size, "sha256": digest, "source": f"{REPO}@{REVISION}",
                      "license": "Apache-2.0"}), flush=True)


if __name__ == "__main__":
    main()
