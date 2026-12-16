"""Desktop probe for Gemma 4 E2B prompts, using the same LiteRT-LM release as Android.

python scripts/probe_gemma.py IMAGE "pertanyaan" [system-prompt-file]
Prints the raw reply and its latency so prompt changes can be compared before a device build.
"""
from pathlib import Path
import sys
import time

from litert_lm import Backend, Content, Contents, Engine

ROOT = Path(__file__).resolve().parents[1]
MODEL = ROOT / ".models/gemma-4-E2B-it.litertlm"


def main():
    image, question = Path(sys.argv[1]), sys.argv[2]
    system = Path(sys.argv[3]).read_text(encoding="utf-8") if len(sys.argv) > 3 else None
    started = time.monotonic()
    with Engine(str(MODEL), backend=Backend.CPU(), vision_backend=Backend.CPU(), max_num_tokens=2048,
                max_num_images=1, cache_dir=str(ROOT / "build/gemma-runtime-cache")) as engine:
        print(f"loaded {time.monotonic() - started:.1f}s", flush=True)
        with engine.create_conversation(system_message=system) as conversation:
            asked = time.monotonic()
            reply = conversation.send_message(Contents.of(Content.ImageFile(str(image.resolve())), Content.Text(question)), max_output_tokens=300)
            print(f"reply {time.monotonic() - asked:.1f}s", flush=True)
            print(reply, flush=True)


if __name__ == "__main__":
    main()
