"""Unduh berkas q4f16 Gemma dan Qwen ke demo/hf agar demo tidak bergantung pada cache browser.

python demo/unduh_llm.py        (±4 GB, bisa dilanjutkan jika terputus)
"""
from pathlib import Path
import json
import urllib.request

OUT = Path(__file__).resolve().parent / 'hf'
REPOS = {
    'onnx-community/gemma-4-E2B-it-ONNX': '6f21c99d7e18237f8d2ce92aadfdbfeba877f63a',
    'onnx-community/Qwen3.5-0.8B-ONNX': '8fe9dbe3fb39fe902e18df9be84b6a0ac77ae0f6',
}


def wanted(path):
    return '/' not in path and not path.endswith('.md') and not path.startswith('.') or '_q4f16.onnx' in path


def download(repo, revision, path, size):
    target = OUT / repo / path
    target.parent.mkdir(parents=True, exist_ok=True)
    have = target.stat().st_size if target.exists() else 0
    if have == size:
        return
    request = urllib.request.Request(f'https://huggingface.co/{repo}/resolve/{revision}/{path}',
                                     headers={'Range': f'bytes={have}-'} if have else {})
    print(f'{repo.split("/")[1]}/{path} {size / 1e6:.0f} MB', flush=True)
    with urllib.request.urlopen(request, timeout=120) as source, target.open('ab') as sink:
        while chunk := source.read(1 << 20):
            sink.write(chunk)
    assert target.stat().st_size == size, f'Ukuran {path} tidak cocok'


def main():
    for repo, revision in REPOS.items():
        url = f'https://huggingface.co/api/models/{repo}/tree/{revision}?recursive=true'
        files = json.load(urllib.request.urlopen(url, timeout=60))
        for item in files:
            if item['type'] == 'file' and wanted(item['path']):
                download(repo, revision, item['path'], item['size'])
    print('Selesai.')


if __name__ == '__main__':
    main()
