"""Gemma 4 E2B as a tiny local HTTP service for the detection simulation.

.tools/litert-test-venv/Scripts/python.exe demo/deteksi/gemma_server.py   (port 8792)

Runs in its own Python (LiteRT-LM needs 3.13) and keeps the engine loaded between requests.
POST /generate  {"system": str, "text": str, "image_b64": str|null, "max_tokens": int}
             -> {"text": str, "ms": int, "backend": str}
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import base64
import json
import tempfile
import threading
import time

from litert_lm import Backend, Content, Contents, Engine

ROOT = Path(__file__).resolve().parents[2]
MODEL = ROOT / ".models/gemma-4-E2B-it.litertlm"
LOCK = threading.Lock()
ENGINE = None
BACKEND = None


def engine():
    """GPU (WebGPU on desktop) first, CPU as fallback, loaded once."""
    global ENGINE, BACKEND
    if ENGINE is None:
        for name, backend in (("GPU", Backend.GPU()), ("CPU", Backend.CPU())):
            try:
                ENGINE = Engine(str(MODEL), backend=backend, vision_backend=backend, max_num_tokens=2048,
                                max_num_images=1, cache_dir=str(ROOT / "build/gemma-runtime-cache"))
                ENGINE.__enter__()
                BACKEND = name
                break
            except Exception as error:  # noqa: BLE001 - try the next backend
                print(f"Gemma on {name} failed: {error}", flush=True)
                ENGINE = None
        if ENGINE is None:
            raise RuntimeError("Gemma tidak dapat dimuat")
    return ENGINE


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):  # noqa: N802 - http.server API
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        started = time.monotonic()
        with LOCK:
            parts = []
            image_path = None
            if body.get("image_b64"):
                handle = tempfile.NamedTemporaryFile(suffix=".jpg", delete=False)
                handle.write(base64.b64decode(body["image_b64"]))
                handle.close()
                image_path = handle.name
                parts.append(Content.ImageFile(image_path))
            parts.append(Content.Text(body["text"]))
            with engine().create_conversation(system_message=body.get("system")) as conversation:
                reply = conversation.send_message(Contents.of(*parts), max_output_tokens=body.get("max_tokens", 256))
            if image_path:
                Path(image_path).unlink(missing_ok=True)
        text = "".join(part.get("text", "") for part in reply.get("content", []))
        payload = json.dumps({"text": text, "ms": int((time.monotonic() - started) * 1000), "backend": BACKEND}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *_):
        pass


if __name__ == "__main__":
    started = time.monotonic()
    engine()
    print(f"Gemma 4 E2B siap di {BACKEND} ({time.monotonic() - started:.1f} s), port 8792", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 8792), Handler).serve_forever()
