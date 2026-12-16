// Depth Anything V2 Small metrik indoor. WebGPU jika ada, CPU (WASM) jika tidak.
import * as ort from 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.22.0/dist/ort.webgpu.min.mjs';

ort.env.wasm.wasmPaths = 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.22.0/dist/';
ort.env.wasm.numThreads = 1;

// Ukuran input terkunci saat ekspor (lihat siapkan_model.py), jadi ada satu berkas per orientasi.
const SHAPES = { potret: [686, 518], lanskap: [518, 686] };
const MEAN = [0.485, 0.456, 0.406], STD = [0.229, 0.224, 0.225];
const sessions = {};
let provider = null;

async function session(name) {
  if (sessions[name]) return sessions[name];
  const url = `models/depth_anything_v2_indoor_${name}.onnx`;
  for (const executionProviders of navigator.gpu ? [['webgpu'], ['wasm']] : [['wasm']]) {
    try {
      sessions[name] = await ort.InferenceSession.create(url, { executionProviders });
      provider = executionProviders[0];
      return sessions[name];
    } catch (error) {
      if (executionProviders[0] === 'wasm') throw error;
    }
  }
}

/** Letterbox ke 3:4 atau 4:3 dengan warna rata-rata ImageNet (bernilai 0 setelah normalisasi). */
function prepare(bitmap) {
  const orientation = bitmap.height >= bitmap.width ? 'potret' : 'lanskap';
  const [height, width] = SHAPES[orientation];
  const scale = Math.min(width / bitmap.width, height / bitmap.height);
  const w = Math.round(bitmap.width * scale), h = Math.round(bitmap.height * scale);
  const left = (width - w) >> 1, top = (height - h) >> 1;
  const canvas = new OffscreenCanvas(width, height);
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  ctx.fillStyle = 'rgb(124,116,104)';
  ctx.fillRect(0, 0, width, height);
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(bitmap, left, top, w, h);
  const { data } = ctx.getImageData(0, 0, width, height);
  const plane = width * height, tensor = new Float32Array(3 * plane);
  for (let i = 0; i < plane; i++) {
    for (let c = 0; c < 3; c++) tensor[c * plane + i] = (data[i * 4 + c] / 255 - MEAN[c]) / STD[c];
  }
  return { orientation, tensor, width, height, geo: { scale, left, top, w, h } };
}

self.onmessage = async ({ data }) => {
  // Gemma memakai hampir seluruh VRAM 4 GB. Sesi depth dilepas dulu agar GPU tidak menukar memori.
  if (data.type === 'release') {
    for (const name of Object.keys(sessions)) { await sessions[name].release(); delete sessions[name]; }
    self.postMessage({ id: data.id, released: true });
    return;
  }
  try {
    const { orientation, tensor, width, height, geo } = prepare(data.bitmap);
    data.bitmap.close();
    const loadStart = performance.now();
    const model = await session(orientation);
    const loadMs = performance.now() - loadStart;
    const start = performance.now();
    const output = await model.run({ pixel_values: new ort.Tensor('float32', tensor, [1, 3, height, width]) });
    const map = new Float32Array(output.predicted_depth.data); // salinan, agar aman dipindahkan antar-thread
    self.postMessage({ id: data.id, map, width, height, geo, provider, loadMs, depthMs: performance.now() - start }, [map.buffer]);
  } catch (error) {
    self.postMessage({ id: data.id, error: String(error?.message ?? error) });
  }
};
