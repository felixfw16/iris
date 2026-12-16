"""Compare Gemma Guide prompt variants on desktop: how often every object carries box_2d.

python scripts/probe_gemma_guide.py
"""
from pathlib import Path
import json
import re
import sys
import time

from litert_lm import Backend, Content, Contents, Engine

ROOT = Path(__file__).resolve().parents[1]
MODEL = ROOT / ".models/gemma-4-E2B-it.litertlm"
CASES = [("bus.jpg", "di depan saya ini ada apa ada barang apa"), ("bus.jpg", "orangnya di mana?"),
         ("zidane.jpg", "di depan saya ada apa?"), ("zidane.jpg", "ada kursi tidak?")]


def boxes_ok(text):
    match = re.search(r"\{.*\}", text, re.S)
    if not match:
        return False, None
    try:
        data = json.loads(match.group(0))
    except ValueError:
        return False, None
    objects = data.get("objects", [])
    return all(isinstance(o.get("box_2d"), list) and len(o["box_2d"]) == 4 for o in objects), data.get("answer")


def main():
    system = Path(sys.argv[1]).read_text(encoding="utf-8")
    template = sys.argv[2] if len(sys.argv) > 2 else "Pertanyaan: {q}"
    with Engine(str(MODEL), backend=Backend.CPU(), vision_backend=Backend.CPU(), max_num_tokens=2048,
                max_num_images=1, cache_dir=str(ROOT / "build/gemma-runtime-cache")) as engine:
        for image, question in CASES:
            with engine.create_conversation(system_message=system) as conversation:
                started = time.monotonic()
                reply = conversation.send_message(Contents.of(Content.ImageFile(str(ROOT / "demo/samples" / image)),
                                                              Content.Text(template.format(q=question))), max_output_tokens=320)
                text = reply["content"][0]["text"]
                ok, answer = boxes_ok(text)
                print(f"[{'OK ' if ok else 'BAD'}] {time.monotonic() - started:.1f}s {image} | {question}\n  {text!r}", flush=True)


if __name__ == "__main__":
    main()
