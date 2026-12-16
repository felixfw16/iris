import { focalPx, floorScale, measure, narrate } from './distance.js';

const $ = (id) => document.getElementById(id);
const canvas = $('canvas'), ctx = canvas.getContext('2d');
const vision = new Worker('vision-worker.js', { type: 'module' });
const llm = new Worker('llm-worker.js', { type: 'module' });
const NAMES = { gemma: 'Gemma 4 E2B', qwen: 'Qwen3.5-0.8B' };
const PROMPTS = {
  jelaskan: 'Jelaskan isi foto ini dalam dua kalimat pendek Bahasa Indonesia untuk pengguna tunanetra. Sebutkan objek utama dan posisinya.',
  tulisan: 'Bacakan semua tulisan yang terlihat di foto ini persis seperti tertulis. Jangan menambahkan apa pun.',
  halangan: 'Saya tunanetra. Apakah ada halangan di depan saya? Jawab singkat dalam Bahasa Indonesia. Jika tidak yakin, katakan tidak yakin.',
};

let labels = [];
let frame = { bitmapBlob: null, width: 0, height: 0, objects: [], map: null, geo: null, rows: [] };
let visionId = 0, requestCounter = 0, lastSpoken = '';
const pending = new Map();
const benchResults = [];

// --- Suara keluar ---
function speak(text) {
  if (!text) return;
  lastSpoken = text;
  speechSynthesis.cancel();
  const utterance = new SpeechSynthesisUtterance(text);
  utterance.lang = 'id-ID';
  utterance.rate = 0.9;
  utterance.voice = speechSynthesis.getVoices().find((v) => v.lang.toLowerCase().startsWith('id')) ?? null;
  speechSynthesis.speak(utterance);
}

// --- Gambar dan YOLO ---
const position = (centerX) => (centerX < 0.35 ? 'kiri' : centerX > 0.65 ? 'kanan' : 'depan');
const camera = () => ({ height: +$('cam-height').value, pitch: +$('cam-pitch').value });

async function setImage(source) {
  const bitmap = await createImageBitmap(source);
  const longest = Math.max(bitmap.width, bitmap.height);
  const scale = Math.min(1, 1280 / longest);
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();
  // Kedua LLM menerima berkas yang sama persis agar perbandingannya adil.
  const llmCanvas = new OffscreenCanvas(...fit(canvas.width, canvas.height, 768));
  llmCanvas.getContext('2d').drawImage(canvas, 0, 0, llmCanvas.width, llmCanvas.height);
  frame = { bitmapBlob: await llmCanvas.convertToBlob({ type: 'image/jpeg', quality: 0.9 }), width: canvas.width, height: canvas.height, objects: [], map: null, geo: null, rows: [] };
  frame.base = await createImageBitmap(canvas);
  $('vision-status').textContent = 'Menjalankan YOLO…';
  renderObjects();
  visionId += 1;
  const copy = await createImageBitmap(canvas);
  vision.postMessage({ id: visionId, bitmap: copy, width: canvas.width, height: canvas.height }, [copy]);
  return new Promise((resolve) => { frame.resolve = resolve; });
}
const fit = (w, h, max) => { const s = Math.min(1, max / Math.max(w, h)); return [Math.round(w * s), Math.round(h * s)]; };

vision.onmessage = ({ data }) => {
  if (data.id !== visionId) return;
  if (data.type === 'error') {
    $('vision-status').textContent = `Gagal: ${data.message}`;
    frame.resolve?.();
  } else if (data.type === 'objects') {
    frame.objects = data.objects;
    frame.geo = data.geo;
    frame.yoloMs = data.yoloMs;
    $('vision-status').textContent = `YOLO ${data.yoloMs.toFixed(0)} ms, ${data.objects.length} objek. Menjalankan depth…`;
    renderObjects();
    speak(templateSentence());
  } else {
    frame.map = data.map;
    frame.depthMs = data.depthMs;
    renderObjects();
    frame.resolve?.();
  }
};

function templateSentence() {
  if (!frame.objects.length) return 'Belum ada objek yang dikenali. Ini tidak berarti area di depan kosong atau aman.';
  return frame.objects.map((o) => `${labels[o.classId]} di ${position((o.left + o.right) / 2 / frame.width)}`).join(', ') + '.';
}

function renderObjects() {
  const { width, height, objects, map, geo } = frame;
  if (frame.base) ctx.drawImage(frame.base, 0, 0);
  const cam = camera();
  const f = width ? focalPx(width, height, +$('cam-fov').value) : 1;
  const scale = map ? floorScale(map, geo, f, width, height, cam, objects) : null;
  const rows = objects.map((o) => {
    const result = measure(o, map, geo, f, width, height, cam, scale);
    return { o, label: labels[o.classId], position: position((o.left + o.right) / 2 / width), result };
  });
  frame.rows = rows;
  frame.scale = scale;
  const tbody = $('objects').tBodies[0];
  tbody.replaceChildren(...rows.map((row) => {
    const tr = document.createElement('tr');
    const by = (prefix) => row.result.estimates?.find((e) => e.method.startsWith(prefix))?.d;
    const m = (v) => (v ? `${v.toFixed(1)} m` : '–');
    const fused = row.result.d === null ? '–' : `${row.result.d.toFixed(1)} m (${row.result.level})`;
    for (const [i, text] of [row.label + ` ${(row.o.score * 100).toFixed(0)}%`, row.position, m(by('pinhole')), m(by('lantai')), map ? m(by('depth')) : '…', fused, narrate(row.label, row.position, row.result)].entries()) {
      const td = document.createElement('td');
      td.textContent = text;
      if (i >= 2 && i <= 4) td.className = 'num';
      tr.append(td);
    }
    return tr;
  }));
  ctx.lineWidth = Math.max(2, width / 400);
  ctx.font = `600 ${Math.max(14, width / 50)}px system-ui`;
  for (const row of rows) {
    const { left, top, right, bottom } = row.o;
    ctx.strokeStyle = '#80efce';
    ctx.strokeRect(left, top, right - left, bottom - top);
    const text = row.result.d ? `${row.label} ${row.result.d.toFixed(1)} m` : row.label;
    const w = ctx.measureText(text).width + 8, h = Math.max(20, width / 40);
    ctx.fillStyle = '#80efce';
    ctx.fillRect(left, Math.max(0, top - h), w, h);
    ctx.fillStyle = '#06231b';
    ctx.fillText(text, left + 4, Math.max(h, top) - h * 0.25);
  }
  if (map) {
    const scaleText = scale ? `skala lantai ×${scale.scale.toFixed(2)}` : 'skala lantai ditolak, depth mentah dipakai';
    $('vision-status').textContent = `YOLO ${frame.yoloMs.toFixed(0)} ms, depth ${frame.depthMs.toFixed(0)} ms (CPU 1 thread), ${scaleText}.`;
  }
}

function yoloContext() {
  if (!frame.rows.length) return 'Detektor tidak menemukan objek.';
  return 'Hasil detektor: ' + frame.rows.map((r) => `${r.label} di ${r.position}`).join(', ') + '. Detektor bisa keliru.';
}

// --- LLM ---
function ask(name, promptOverride, imageOverride) {
  return new Promise((resolve, reject) => {
    const requestId = ++requestCounter;
    const card = $(`card-${name}`);
    card.querySelector('.answer').textContent = '';
    card.querySelector('.answer').classList.add('pending');
    card.querySelector('.metrics').replaceChildren();
    card.querySelector('.speak').hidden = true;
    let prompt = promptOverride ?? $('prompt').value.trim();
    if ($('use-yolo').checked && frame.objects.length) prompt = `${yoloContext()}\n\n${prompt}`;
    pending.set(requestId, { name, resolve, reject, card, loadMs: null });
    llm.postMessage({ type: 'generate', requestId, name, prompt, imageBlob: imageOverride ?? frame.bitmapBlob, maxTokens: 200 });
  });
}

llm.onmessage = ({ data }) => {
  const job = pending.get(data.requestId);
  if (!job) return;
  const answer = job.card?.querySelector('.answer');
  const bar = job.card?.querySelector('progress');
  if (data.type === 'progress') {
    bar.hidden = false;
    bar.value = data.percent;
    answer.textContent = `Memuat ${NAMES[data.name]}: ${data.percent.toFixed(0)}% dari ${(data.total / 1e9).toFixed(2)} GB`;
  } else if (data.type === 'loaded') {
    bar.hidden = true;
    job.loadMs = data.loadMs;
    answer.textContent = 'Memproses gambar…';
  } else if (data.type === 'token') {
    if (answer.classList.contains('pending')) { answer.classList.remove('pending'); answer.textContent = ''; }
    answer.textContent += data.chunk;
  } else if (data.type === 'done') {
    answer.classList.remove('pending');
    answer.textContent = data.answer || '(jawaban kosong)';
    const m = data.metrics;
    const rows = [
      ['Muat model', job.loadMs === null ? 'sudah di memori' : `${(job.loadMs / 1000).toFixed(1)} dtk`],
      ['Token pertama', m.ttftMs === null ? '–' : `${(m.ttftMs / 1000).toFixed(1)} dtk`],
      ['Kecepatan', m.tokensPerSec ? `${m.tokensPerSec.toFixed(1)} token/dtk` : '–'],
      ['Token masuk/keluar', `${m.inputTokens} / ${m.outputTokens}`],
      ['Waktu total', `${(m.totalMs / 1000).toFixed(1)} dtk`],
    ];
    job.card.querySelector('.metrics').replaceChildren(...rows.flatMap(([k, v]) => {
      const dt = document.createElement('dt'), dd = document.createElement('dd');
      dt.textContent = k; dd.textContent = v;
      return [dt, dd];
    }));
    const button = job.card.querySelector('.speak');
    button.hidden = false;
    button.onclick = () => speak(data.answer);
    pending.delete(data.requestId);
    job.resolve({ answer: data.answer, metrics: m, loadMs: job.loadMs });
  } else if (data.type === 'transcript') {
    pending.delete(data.requestId);
    job.resolve(data);
  } else if (data.type === 'error') {
    if (answer) { answer.classList.remove('pending'); answer.textContent = `Gagal: ${data.message}`; }
    if (bar) bar.hidden = true;
    pending.delete(data.requestId);
    job.reject(new Error(data.message));
  }
};

const setBusy = (busy) => {
  for (const id of ['run-gemma', 'run-qwen', 'run-both', 'benchmark']) $(id).disabled = busy || !navigator.gpu;
};
async function guarded(work) {
  setBusy(true);
  try { return await work(); } catch (error) { console.error(error); } finally { setBusy(false); }
}
const requireImage = () => {
  if (frame.bitmapBlob) return true;
  $('vision-status').textContent = 'Pilih gambar dulu.';
  speak('Pilih gambar dulu.');
  return false;
};

// --- Suara masuk ---
let recorder = null;
async function toggleMic() {
  if (recorder) { recorder.stop(); return; }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1 } });
    const chunks = [];
    recorder = new MediaRecorder(stream);
    recorder.ondataavailable = (e) => chunks.push(e.data);
    recorder.onstop = async () => {
      stream.getTracks().forEach((t) => t.stop());
      recorder = null;
      $('mic').setAttribute('aria-pressed', 'false');
      $('mic').textContent = 'Mulai bicara';
      const audioContext = new AudioContext({ sampleRate: 16000 });
      const decoded = await audioContext.decodeAudioData(await new Blob(chunks).arrayBuffer());
      await audioContext.close();
      await handleAudio(decoded.getChannelData(0));
    };
    recorder.start();
    $('mic').setAttribute('aria-pressed', 'true');
    $('mic').textContent = 'Selesai bicara';
    $('voice-status').textContent = 'Merekam…';
  } catch (error) {
    $('voice-status').textContent = `Mikrofon gagal: ${error.message}`;
  }
}

async function handleAudio(audio) {
  $('voice-status').textContent = 'Whisper sedang mentranskripsi…';
  const requestId = ++requestCounter;
  const done = new Promise((resolve, reject) => pending.set(requestId, { resolve, reject }));
  llm.postMessage({ type: 'transcribe', requestId, audio });
  const { text, ms } = await done;
  $('voice-status').textContent = `Terdengar (${(ms / 1000).toFixed(1)} dtk): “${text}”`;
  await runCommand(text);
}

/** Pemetaan sama dengan parseCommand di lib/domain.dart, ditambah jalur pertanyaan bebas. */
async function runCommand(speech) {
  const words = new Set(speech.toLowerCase().replace(/[^a-z\s]/g, ' ').trim().split(/\s+/));
  const has = (...list) => list.some((w) => words.has(w));
  if (has('berhenti', 'stop')) { stopAll(); return 'stop'; }
  if (has('ulangi')) { speak(lastSpoken); return 'repeat'; }
  if (has('jarak')) {
    speak(frame.rows.length ? frame.rows.slice(0, 3).map((r) => narrate(r.label, r.position, r.result)).join(' ') : 'Belum ada objek untuk diukur.');
    return 'distance';
  }
  if (has('pindai', 'objek')) { speak(templateSentence()); return 'objects'; }
  if (!requireImage()) return 'no-image';
  const prompt = has('tulisan', 'teks') ? PROMPTS.tulisan : has('jelaskan', 'deskripsi') ? PROMPTS.jelaskan : `${speech}\nJawab singkat dalam Bahasa Indonesia berdasarkan foto ini. Jika tidak yakin, katakan tidak yakin.`;
  $('prompt').value = prompt;
  await guarded(async () => speak((await ask('gemma', prompt)).answer));
  return 'llm';
}

function stopAll() {
  speechSynthesis.cancel();
  llm.postMessage({ type: 'stop' });
}

// --- Benchmark ---
async function benchmark() {
  const images = [['bus', 'samples/bus.jpg'], ['orang', 'samples/zidane.jpg'], ['label obat', 'samples/label_obat.jpg']];
  const table = $('bench-table');
  table.hidden = false;
  benchResults.length = 0;
  table.tBodies[0].replaceChildren();
  for (const name of ['qwen', 'gemma']) {
    for (const [imageName, url] of images) {
      await setImage(await (await fetch(url)).blob());
      for (const [promptName, prompt] of Object.entries(PROMPTS)) {
        $('bench-status').textContent = `${NAMES[name]}: ${imageName}, ${promptName}…`;
        const { answer, metrics, loadMs } = await ask(name, prompt);
        benchResults.push({ model: name, image: imageName, prompt: promptName, answer, metrics, loadMs });
        const tr = document.createElement('tr');
        for (const [i, text] of [imageName, promptName, NAMES[name], answer, metrics.tokensPerSec?.toFixed(1) ?? '–', `${(metrics.totalMs / 1000).toFixed(1)} dtk`].entries()) {
          const td = document.createElement('td');
          td.textContent = text;
          if (i >= 4) td.className = 'num';
          tr.append(td);
        }
        table.tBodies[0].append(tr);
      }
    }
  }
  $('bench-status').textContent = `Selesai: ${benchResults.length} jawaban.`;
  $('export').hidden = false;
  return benchResults;
}

// --- Pengikatan UI ---
async function init() {
  labels = await (await fetch('models/objects_labels.json')).json();
  $('gpu-status').textContent = navigator.gpu
    ? 'WebGPU tersedia. Gemma dan Qwen memakai GPU laptop, sehingga kecepatannya bukan kecepatan HP.'
    : 'WebGPU tidak tersedia di browser ini. YOLO dan jarak tetap jalan; Gemma dan Qwen butuh Chrome atau Edge terbaru.';
  setBusy(false);
  $('prompt').value = PROMPTS.jelaskan;

  $('file').addEventListener('change', (e) => { if (e.target.files[0]) setImage(e.target.files[0]); });
  document.querySelectorAll('[data-sample]').forEach((b) => b.addEventListener('click', async () => setImage(await (await fetch(b.dataset.sample)).blob())));
  document.querySelectorAll('[data-prompt]').forEach((b) => b.addEventListener('click', () => { $('prompt').value = b.dataset.prompt; }));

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
      $('vision-status').textContent = `Kamera gagal: ${error.message}`;
    }
  });
  $('camera-shot').addEventListener('click', () => setImage($('video')));

  const sliders = [['cam-height', 'height-out'], ['cam-pitch', 'pitch-out'], ['cam-fov', 'fov-out']];
  for (const [input, output] of sliders) {
    $(output).textContent = $(input).value;
    $(input).addEventListener('input', () => { $(output).textContent = $(input).value; if (frame.base) renderObjects(); });
  }

  $('speak-objects').addEventListener('click', () => speak(frame.rows.length ? frame.rows.map((r) => narrate(r.label, r.position, r.result)).join(' ') : templateSentence()));
  $('run-gemma').addEventListener('click', () => requireImage() && guarded(() => ask('gemma')));
  $('run-qwen').addEventListener('click', () => requireImage() && guarded(() => ask('qwen')));
  $('run-both').addEventListener('click', () => requireImage() && guarded(async () => { await ask('qwen'); await ask('gemma'); }));
  $('stop').addEventListener('click', stopAll);
  $('mic').addEventListener('click', toggleMic);
  $('benchmark').addEventListener('click', () => guarded(benchmark));
  $('export').addEventListener('click', () => {
    const link = document.createElement('a');
    link.href = URL.createObjectURL(new Blob([JSON.stringify(benchResults, null, 2)], { type: 'application/json' }));
    link.download = 'hasil_benchmark.json';
    link.click();
  });
}

init();
// Kait untuk pengujian otomatis dari konsol.
window.iris = { setImage, ask, benchmark, runCommand, handleAudio, frame: () => frame, results: () => benchResults };
