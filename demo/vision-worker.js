// Inferensi YOLO dan depth di CPU (WASM), dekat dengan kondisi ONNX Runtime di HP.
import * as ort from 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.22.0/dist/ort.wasm.min.mjs';

ort.env.wasm.wasmPaths = 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.22.0/dist/';
ort.env.wasm.numThreads = 1;

const SIZE = 640, CLASSES = 601, ANCHORS = 8400, MAX_RESULTS = 10, MIN_SCORE = 0.4;
const sessions = {};
const session = async (name, file) => (sessions[name] ??= await ort.InferenceSession.create(`models/${file}`, { executionProviders: ['wasm'] }));

function letterbox(bitmap) {
  const scale = Math.min(SIZE / bitmap.width, SIZE / bitmap.height);
  const w = Math.round(bitmap.width * scale), h = Math.round(bitmap.height * scale);
  const left = (SIZE - w) >> 1, top = (SIZE - h) >> 1;
  const canvas = new OffscreenCanvas(SIZE, SIZE);
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  ctx.fillStyle = 'rgb(114,114,114)';
  ctx.fillRect(0, 0, SIZE, SIZE);
  ctx.drawImage(bitmap, left, top, w, h);
  const { data } = ctx.getImageData(0, 0, SIZE, SIZE);
  const tensor = new Float32Array(3 * SIZE * SIZE);
  for (let i = 0; i < SIZE * SIZE; i++) {
    tensor[i] = data[i * 4] / 255;
    tensor[SIZE * SIZE + i] = data[i * 4 + 1] / 255;
    tensor[2 * SIZE * SIZE + i] = data[i * 4 + 2] / 255;
  }
  return { tensor, geo: { scale, left, top, w, h } };
}

const overlap = (a, b) => {
  const inter = Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left)) * Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
  const union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter;
  return union > 0 ? inter / union : 0;
};

/** Sama dengan ObjectDecoder.decode: skor tertinggi per anchor lalu NMS lintas kelas IoU 0,5. */
function decode(output, geo, width, height) {
  const candidates = [];
  for (let a = 0; a < ANCHORS; a++) {
    let score = MIN_SCORE, classId = -1;
    for (let c = 0; c < CLASSES; c++) {
      const value = output[(c + 4) * ANCHORS + a];
      if (value <= 1 && value >= score) { score = value; classId = c; }
    }
    if (classId < 0) continue;
    const x = output[a], y = output[ANCHORS + a], w = output[2 * ANCHORS + a], h = output[3 * ANCHORS + a];
    if (w <= 0 || h <= 0) continue;
    const clamp = (v, max) => Math.min(max, Math.max(0, v));
    candidates.push({
      classId, score,
      left: clamp((x - w / 2 - geo.left) / geo.scale, width), right: clamp((x + w / 2 - geo.left) / geo.scale, width),
      top: clamp((y - h / 2 - geo.top) / geo.scale, height), bottom: clamp((y + h / 2 - geo.top) / geo.scale, height),
    });
  }
  const kept = [];
  for (const candidate of candidates.sort((p, q) => q.score - p.score).slice(0, 300)) {
    if (!kept.some((k) => overlap(k, candidate) > 0.5)) kept.push(candidate);
    if (kept.length === MAX_RESULTS) break;
  }
  return kept;
}

self.onmessage = async ({ data }) => {
  try {
    const { bitmap, width, height } = data;
    const { tensor, geo } = letterbox(bitmap);
    bitmap.close();
    const input = new ort.Tensor('float32', tensor, [1, 3, SIZE, SIZE]);

    const yolo = await session('yolo', 'objects_oiv7.onnx');
    let start = performance.now();
    const out = await yolo.run({ [yolo.inputNames[0]]: input });
    const objects = decode(out[yolo.outputNames[0]].data, geo, width, height);
    const yoloMs = performance.now() - start;
    self.postMessage({ type: 'objects', id: data.id, objects, geo, yoloMs });
    if (data.depth === false) return; // halaman spasial memakai Depth Anything V2

    const depth = await session('depth', 'depth_yolo26n.onnx');
    start = performance.now();
    const result = await depth.run({ [depth.inputNames[0]]: input });
    const map = result[depth.outputNames[0]].data;
    self.postMessage({ type: 'depth', id: data.id, map, geo, depthMs: performance.now() - start });
  } catch (error) {
    self.postMessage({ type: 'error', id: data.id, message: String(error?.message ?? error) });
  }
};
