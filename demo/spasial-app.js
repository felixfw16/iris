import { focalPx } from './distance.js';
import { buildScene, direction, fitFloor, floorFrame, lanes, LANE_HALF, measureObject, navigationPrompt, planeFromCamera, range } from './spatial.js';

const $ = (id) => document.getElementById(id);
const canvas = $('canvas'), ctx = canvas.getContext('2d');
const top = $('topdown'), topCtx = top.getContext('2d');
const vision = new Worker('vision-worker.js', { type: 'module' });
const depthWorker = new Worker('depth-anything-worker.js', { type: 'module' });
const llm = new Worker('llm-worker.js', { type: 'module' });

let labels = [];
let frame = null, result = null, imageId = 0, requestCounter = 0;
const pending = new Map();

function speak(text) {
  if (!text) return;
  speechSynthesis.cancel();
  const utterance = new SpeechSynthesisUtterance(text);
  utterance.lang = 'id-ID';
  utterance.rate = 0.9;
  utterance.voice = speechSynthesis.getVoices().find((v) => v.lang.toLowerCase().startsWith('id')) ?? null;
  speechSynthesis.speak(utterance);
}

const fit = (w, h, max) => { const s = Math.min(1, max / Math.max(w, h)); return [Math.round(w * s), Math.round(h * s)]; };
const once = (worker, id) => new Promise((resolve) => {
  const listener = ({ data }) => {
    if (data.id !== id || data.type === 'depth') return;
    worker.removeEventListener('message', listener);
    resolve(data);
  };
  worker.addEventListener('message', listener);
});

// --- Foto -> YOLO + Depth Anything V2 (paralel) ---
async function setImage(source) {
  const bitmap = await createImageBitmap(source);
  const [width, height] = fit(bitmap.width, bitmap.height, 1280);
  canvas.width = width; canvas.height = height;
  ctx.drawImage(bitmap, 0, 0, width, height);
  bitmap.close();
  const llmCanvas = new OffscreenCanvas(...fit(width, height, 768));
  llmCanvas.getContext('2d').drawImage(canvas, 0, 0, llmCanvas.width, llmCanvas.height);
  const id = ++imageId;
  frame = { id, width, height, base: await createImageBitmap(canvas), blob: await llmCanvas.convertToBlob({ type: 'image/jpeg', quality: 0.9 }) };
  result = null;
  $('status').textContent = 'Menjalankan YOLO dan Depth Anything V2…';

  const forYolo = await createImageBitmap(canvas), forDepth = await createImageBitmap(canvas);
  const yoloDone = once(vision, id), depthDone = once(depthWorker, id);
  vision.postMessage({ id, bitmap: forYolo, width, height, depth: false }, [forYolo]);
  depthWorker.postMessage({ id, bitmap: forDepth }, [forDepth]);
  const [objects, depth] = await Promise.all([yoloDone, depthDone]);
  if (id !== imageId) return;
  if (objects.type === 'error' || depth.error) {
    $('status').textContent = `Gagal: ${objects.message ?? depth.error}`;
    return;
  }
  Object.assign(frame, { objects: objects.objects, yoloMs: objects.yoloMs, depth });
  analyse();
}

function analyse() {
  if (!frame?.depth) return;
  const { width, height, depth: d } = frame;
  const geo = d.geo;
  const depth = { map: d.map, width: d.width, height: d.height, f: focalPx(width, height, +$('cam-fov').value) * geo.scale, cx: geo.left + geo.w / 2, cy: geo.top + geo.h / 2 };
  const area = { left: geo.left, top: geo.top, width: geo.w, height: geo.h };
  const manual = { height: +$('cam-height').value, pitch: +$('cam-pitch').value };

  const fitted = $('auto-floor').checked ? fitFloor(depth, area) : null;
  // Koreksi skala: tinggi kamera dari depth dibandingkan tinggi sebenarnya.
  const scale = fitted && $('fix-scale').checked ? manual.height / fitted.d : 1;
  const plane = fitted ? { ...fitted, d: fitted.d * scale } : planeFromCamera(manual.height, manual.pitch);
  const floor = floorFrame(plane);

  const clamp = (v, max) => Math.min(max - 1, Math.max(0, Math.round(v)));
  const toMap = (x, y) => [clamp(x * geo.scale + geo.left, d.width), clamp(y * geo.scale + geo.top, d.height)];
  const objects = frame.objects.map((o) => ({ label: labels[o.classId], box: o, m: measureObject(depth, floor, o, toMap, scale) }));
  const laneResult = lanes(depth, floor, area, scale);
  const scaleNote = fitted
    ? scale === 1 ? `Lantai ditemukan (${Math.round(fitted.support * 100)}% titik bawah), skala belum dikoreksi.` : `Skala dikoreksi ×${scale.toFixed(2)} dari tinggi kamera.`
    : 'Lantai tidak ditemukan; tinggi dan sudut kamera diisi manual.';
  const scene = buildScene({ frame: floor, objects, laneResult, scaleNote });
  result = { depth, geo, floor, objects, laneResult, scene, fitted, scale };

  render();
  $('status').textContent = `YOLO ${frame.yoloMs.toFixed(0)} ms (CPU), Depth Anything V2 ${d.depthMs.toFixed(0)} ms (${d.provider}${d.loadMs > 50 ? `, muat ${(d.loadMs / 1000).toFixed(1)} dtk` : ''}). ` +
    (fitted ? `Lantai: kamera ${floor.height.toFixed(2)} m, menunduk ${floor.pitch.toFixed(0)}°.` : 'Lantai tidak ditemukan, memakai slider manual.') +
    (scale !== 1 ? ` Skala ×${scale.toFixed(2)}.` : '');
  $('scene-json').textContent = JSON.stringify(scene, null, 2);
  $('prompt-preview').textContent = navigationPrompt(scene, $('question').value.trim());
}

// --- Gambar ---
const fmt = (r) => (r[0] === r[1] ? `${r[0]}` : `${r[0]}–${r[1]}`).replaceAll('.', ',');

function render() {
  const { width, height } = frame;
  const { depth, geo, laneResult, objects } = result;
  ctx.drawImage(frame.base, 0, 0);
  if ($('show-depth').checked) {
    const image = new ImageData(geo.w, geo.h);
    for (let y = 0; y < geo.h; y++) for (let x = 0; x < geo.w; x++) {
      const z = depth.map[(y + geo.top) * depth.width + x + geo.left];
      const t = 1 - Math.min(1, Math.max(0, Math.log(z / 0.5) / Math.log(20)));
      const i = (y * geo.w + x) * 4; // jet sederhana, skala log 0,5–10 m: dekat merah, jauh biru
      image.data[i] = 255 * Math.min(1, Math.max(0, 1.5 - Math.abs(4 * t - 1)));
      image.data[i + 1] = 255 * Math.min(1, Math.max(0, 1.5 - Math.abs(4 * t - 2)));
      image.data[i + 2] = 255 * Math.min(1, Math.max(0, 1.5 - Math.abs(4 * t - 3)));
      image.data[i + 3] = 130;
    }
    const layer = new OffscreenCanvas(geo.w, geo.h);
    layer.getContext('2d').putImageData(image, 0, 0);
    ctx.drawImage(layer, 0, 0, width, height);
  }
  const dot = Math.max(2, width / 320);
  for (const p of laneResult.points) {
    if (p.kind === 'floor' && Math.abs(p.lat) > LANE_HALF) continue;
    ctx.fillStyle = p.kind === 'floor' ? 'rgba(128,239,206,.55)' : 'rgba(255,180,84,.8)';
    ctx.fillRect((p.mx - geo.left) / geo.scale - dot / 2, (p.my - geo.top) / geo.scale - dot / 2, dot, dot);
  }
  ctx.lineWidth = Math.max(2, width / 400);
  ctx.font = `600 ${Math.max(14, width / 48)}px system-ui`;
  for (const o of objects) {
    const { left, top: y, right, bottom } = o.box;
    ctx.strokeStyle = '#ff6b8a';
    ctx.strokeRect(left, y, right - left, bottom - y);
    const text = o.m ? `${o.label} · ${fmt(range(o.m.d, o.m.rel))} m` : o.label;
    const w = ctx.measureText(text).width + 10, h = Math.max(22, width / 36);
    ctx.fillStyle = '#ff6b8a';
    ctx.fillRect(left, Math.max(0, y - h), w, h);
    ctx.fillStyle = '#2b0610';
    ctx.fillText(text, left + 5, Math.max(h, y) - h * 0.28);
  }
  renderTopDown();
  renderLanes();
  renderTable();
}

function renderTopDown() {
  const W = top.width, H = top.height, maxFwd = 8, maxLat = 2.5;
  const sx = (lat) => W / 2 + (lat / maxLat) * (W / 2), sy = (fwd) => H - 30 - (fwd / maxFwd) * (H - 50);
  topCtx.fillStyle = '#0b171c';
  topCtx.fillRect(0, 0, W, H);
  topCtx.strokeStyle = '#2a3f48'; topCtx.fillStyle = '#b5c8d0'; topCtx.font = '12px system-ui';
  for (let m = 1; m <= maxFwd; m++) {
    topCtx.beginPath(); topCtx.moveTo(0, sy(m)); topCtx.lineTo(W, sy(m)); topCtx.stroke();
    topCtx.fillText(`${m} m`, 4, sy(m) - 3);
  }
  topCtx.setLineDash([6, 5]); topCtx.strokeStyle = '#80efce';
  for (const lat of [-LANE_HALF, LANE_HALF]) { topCtx.beginPath(); topCtx.moveTo(sx(lat), sy(0)); topCtx.lineTo(sx(lat), sy(maxFwd)); topCtx.stroke(); }
  topCtx.setLineDash([]);
  for (const p of result.laneResult.points) {
    if (p.fwd > maxFwd) continue;
    topCtx.fillStyle = p.kind === 'floor' ? 'rgba(128,239,206,.18)' : 'rgba(255,180,84,.75)';
    topCtx.fillRect(sx(p.lat) - 1.5, sy(p.fwd) - 1.5, 3, 3);
  }
  for (const o of result.objects) {
    if (!o.m || o.m.fwd > maxFwd) continue;
    topCtx.fillStyle = '#ff6b8a';
    topCtx.beginPath(); topCtx.arc(sx(o.m.lat), sy(o.m.fwd), 6, 0, Math.PI * 2); topCtx.fill();
    topCtx.fillStyle = '#eef6f4'; topCtx.fillText(o.label, sx(o.m.lat) + 9, sy(o.m.fwd) + 4);
  }
  topCtx.fillStyle = '#eef6f4';
  topCtx.beginPath(); topCtx.moveTo(W / 2, sy(0) - 12); topCtx.lineTo(W / 2 - 9, sy(0) + 6); topCtx.lineTo(W / 2 + 9, sy(0) + 6); topCtx.fill();
  topCtx.fillText('kamu', W / 2 + 12, sy(0) + 4);
}

function laneText(lane) {
  if (lane.halangan_terdekat_m) return { text: `halangan ${fmt(lane.halangan_terdekat_m)} m`, warn: true };
  if (lane.kosong_terlihat_sampai_m) return { text: `kosong ±${fmt([lane.kosong_terlihat_sampai_m, lane.kosong_terlihat_sampai_m])} m`, warn: false };
  return { text: 'tidak terlihat', warn: false };
}

function renderLanes() {
  $('lanes').replaceChildren(...['kiri', 'tengah', 'kanan'].map((name) => {
    const { text, warn } = laneText(result.scene.jalur[name]);
    const div = document.createElement('div');
    div.className = `lane${warn ? ' warn' : ''}`;
    div.innerHTML = `<span>Jalur ${name}</span><strong></strong>`;
    div.querySelector('strong').textContent = text;
    return div;
  }));
}

function renderTable() {
  $('objects').tBodies[0].replaceChildren(...result.scene.objek.map((o) => {
    const tr = document.createElement('tr');
    for (const text of [o.nama, `${o.arah} (jam ${o.jam})`, `${fmt(o.jarak_m)} m`, o.yakin]) {
      const td = document.createElement('td'); td.textContent = text; tr.append(td);
    }
    return tr;
  }));
}

/** Narasi template tanpa LLM, sebagai pembanding dan cadangan. */
function templateSentence() {
  if (!result) return 'Belum ada foto.';
  const { jalur, objek } = result.scene;
  const center = jalur.tengah;
  const first = center.halangan_terdekat_m ? `Ada halangan di depan, sekitar ${fmt(center.halangan_terdekat_m)} meter.`
    : center.kosong_terlihat_sampai_m ? `Lantai di depan terlihat kosong sampai sekitar ${fmt([center.kosong_terlihat_sampai_m, center.kosong_terlihat_sampai_m])} meter.`
    : 'Lantai di depan tidak terlihat.';
  const rest = objek.slice(0, 3).map((o) => `${o.nama} di ${o.arah}, ${fmt(o.jarak_m)} meter`).join('. ');
  return `${first} ${rest ? `${rest}.` : ''}`.replace(/\.\./g, '.');
}

// --- Gemma ---
async function askGemma() {
  if (!result) { $('status').textContent = 'Ambil foto dulu.'; return; }
  const releaseId = `release-${++requestCounter}`;
  const released = once(depthWorker, releaseId);
  depthWorker.postMessage({ type: 'release', id: releaseId });
  await released;
  const card = $('card'), answer = card.querySelector('.answer'), bar = card.querySelector('progress');
  const prompt = navigationPrompt(result.scene, $('question').value.trim());
  $('prompt-preview').textContent = prompt;
  answer.textContent = 'Menyiapkan Gemma…'; answer.classList.add('pending');
  card.querySelector('.metrics').replaceChildren();
  card.querySelector('.speak').hidden = true;
  const requestId = ++requestCounter;
  pending.set(requestId, { answer, bar, card, loadMs: null });
  $('run').disabled = true;
  llm.postMessage({ type: 'generate', requestId, name: 'gemma', prompt, imageBlob: $('send-image').checked ? frame.blob : null, maxTokens: 150 });
}

llm.onmessage = ({ data }) => {
  const job = pending.get(data.requestId);
  if (!job) return;
  const { answer, bar, card } = job;
  if (data.type === 'progress') {
    bar.hidden = false; bar.value = data.percent;
    answer.textContent = `Memuat Gemma: ${data.percent.toFixed(0)}% dari ${(data.total / 1e9).toFixed(2)} GB`;
  } else if (data.type === 'loaded') {
    bar.hidden = true; job.loadMs = data.loadMs; answer.textContent = 'Memproses foto dan data…';
  } else if (data.type === 'token') {
    if (answer.classList.contains('pending')) { answer.classList.remove('pending'); answer.textContent = ''; }
    answer.textContent += data.chunk;
  } else if (data.type === 'done' || data.type === 'error') {
    pending.delete(data.requestId);
    $('run').disabled = !navigator.gpu;
    answer.classList.remove('pending'); bar.hidden = true;
    if (data.type === 'error') { answer.textContent = `Gagal: ${data.message}`; return; }
    answer.textContent = data.answer || '(jawaban kosong)';
    const m = data.metrics;
    const rows = [
      ['Muat model', job.loadMs === null ? 'sudah di memori' : `${(job.loadMs / 1000).toFixed(1)} dtk`],
      ['Token pertama', m.ttftMs === null ? '–' : `${(m.ttftMs / 1000).toFixed(1)} dtk`],
      ['Token masuk/keluar', `${m.inputTokens} / ${m.outputTokens}`],
      ['Waktu total', `${(m.totalMs / 1000).toFixed(1)} dtk`],
    ];
    card.querySelector('.metrics').replaceChildren(...rows.flatMap(([k, v]) => {
      const dt = document.createElement('dt'), dd = document.createElement('dd');
      dt.textContent = k; dd.textContent = v;
      return [dt, dd];
    }));
    const button = card.querySelector('.speak');
    button.hidden = false; button.onclick = () => speak(data.answer);
    speak(data.answer);
  }
};

// --- UI ---
async function init() {
  labels = await (await fetch('models/objects_labels.json')).json();
  $('gpu-status').textContent = navigator.gpu
    ? 'WebGPU tersedia: Depth Anything V2 dan Gemma memakai GPU laptop, jadi kecepatannya bukan kecepatan HP.'
    : 'WebGPU tidak tersedia. Depth Anything V2 jalan di CPU (lebih lambat); Gemma butuh Chrome atau Edge terbaru.';
  $('run').disabled = !navigator.gpu;

  $('file').addEventListener('change', (e) => { if (e.target.files[0]) setImage(e.target.files[0]); });
  $('camera-toggle').addEventListener('click', async () => {
    const video = $('video');
    if (video.srcObject) {
      video.srcObject.getTracks().forEach((t) => t.stop());
      video.srcObject = null; video.hidden = true; $('camera-shot').hidden = true;
      $('camera-toggle').textContent = 'Buka kamera';
      return;
    }
    try {
      video.srcObject = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
      await video.play();
      video.hidden = false; $('camera-shot').hidden = false;
      $('camera-toggle').textContent = 'Tutup kamera';
    } catch (error) {
      $('status').textContent = `Kamera gagal: ${error.message}`;
    }
  });
  $('camera-shot').addEventListener('click', () => setImage($('video')));

  for (const [input, output] of [['cam-fov', 'fov-out'], ['cam-height', 'height-out'], ['cam-pitch', 'pitch-out']]) {
    $(output).textContent = $(input).value;
    $(input).addEventListener('input', () => { $(output).textContent = $(input).value; analyse(); });
  }
  for (const id of ['auto-floor', 'fix-scale']) $(id).addEventListener('change', analyse);
  $('show-depth').addEventListener('change', () => result && render());
  $('question').addEventListener('input', () => { if (result) $('prompt-preview').textContent = navigationPrompt(result.scene, $('question').value.trim()); });
  document.querySelectorAll('[data-question]').forEach((b) => b.addEventListener('click', () => { $('question').value = b.dataset.question; $('question').dispatchEvent(new Event('input')); }));
  $('speak-template').addEventListener('click', () => speak(templateSentence()));
  $('run').addEventListener('click', askGemma);
  $('stop').addEventListener('click', () => { speechSynthesis.cancel(); llm.postMessage({ type: 'stop' }); });
}

init();
// Kait untuk pengujian dari konsol.
window.spasial = { setImage, analyse, result: () => result, templateSentence, direction };
