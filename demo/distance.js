// Fusi jarak IRIS. Murni matematika (tanpa DOM) agar bisa diuji dengan Node: node demo/distance.test.mjs

// id kelas Open Images -> tinggi tipikal (m), simpangan relatif, dan apakah objek berdiri di lantai.
// sd orang sengaja 20%, jauh di atas variasi tinggi badan, agar pose duduk tidak menarik hasil fusi.
const PERSON = { h: 1.62, sd: 0.2, floor: true };
export const CLASS_SIZE = {
  381: PERSON, 322: PERSON, 594: PERSON,
  63: { h: 1.3, sd: 0.25, floor: true }, 216: { h: 1.3, sd: 0.25, floor: true },
  90: { h: 1.5, sd: 0.1, floor: true }, 522: { h: 1.5, sd: 0.1, floor: true }, 564: { h: 2.0, sd: 0.12, floor: true },
  73: { h: 3.2, sd: 0.12, floor: true }, 558: { h: 3.0, sd: 0.25, floor: true },
  342: { h: 1.1, sd: 0.12, floor: true }, 42: { h: 1.0, sd: 0.12, floor: true },
  104: { h: 0.85, sd: 0.15, floor: true }, 136: { h: 0.85, sd: 0.15, floor: true }, 499: { h: 0.85, sd: 0.15, floor: true },
  514: { h: 0.75, sd: 0.12, floor: true }, 153: { h: 0.75, sd: 0.1, floor: true }, 290: { h: 0.75, sd: 0.1, floor: true },
  164: { h: 2.05, sd: 0.05, floor: true }, 419: { h: 1.6, sd: 0.2, floor: true }, 41: { h: 0.85, sd: 0.15, floor: true },
  538: { h: 0.75, sd: 0.1, floor: true }, 583: { h: 0.95, sd: 0.15, floor: true }, 576: { h: 0.9, sd: 0.3, floor: true },
  160: { h: 0.5, sd: 0.4, floor: true }, 96: { h: 0.25, sd: 0.2, floor: true },
  203: { h: 0.12, sd: 0.3, floor: true },
  57: { h: 0.25, sd: 0.3, floor: false }, 304: { h: 0.23, sd: 0.15, floor: false }, 345: { h: 0.1, sd: 0.15, floor: false },
  128: { h: 0.4, sd: 0.25, floor: false }, 527: { h: 0.7, sd: 0.35, floor: false },
};

const RAD = Math.PI / 180;
export const median = (values) => {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = sorted.length >> 1;
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
};

/** Fokus dalam piksel dari FOV sisi panjang. Di Android ambil dari CameraCharacteristics. */
export const focalPx = (width, height, longFovDeg) => Math.max(width, height) / 2 / Math.tan((longFovDeg / 2) * RAD);

export function pinhole(box, size, f, imageHeight) {
  const px = box.bottom - box.top;
  // Kotak terpotong tepi atas/bawah berarti tinggi aslinya tidak terlihat.
  if (!size || px < 24 || box.top <= imageHeight * 0.01 || box.bottom >= imageHeight * 0.99) return null;
  const bboxSd = 0.05 + 2 / px;
  return { d: (f * size.h) / px, sd: Math.hypot(size.sd, bboxSd), method: 'pinhole' };
}

/** Jarak mendatar titik lantai pada baris v: d = H / tan(pitch + atan((v - cy) / f)). */
export function groundDistance(v, cy, f, camHeight, pitchDeg) {
  const angle = pitchDeg * RAD + Math.atan((v - cy) / f);
  return angle > 2 * RAD ? camHeight / Math.tan(angle) : null;
}

export function groundPlane(box, f, imageHeight, cam, size) {
  // Hanya kelas yang berdiri di lantai. Wajah atau botol di meja tidak punya titik sentuh lantai.
  if (!size?.floor) return null;
  if (box.bottom >= imageHeight * 0.99) return null; // titik sentuh lantai di luar foto
  const d = groundDistance(box.bottom, imageHeight / 2, f, cam.height, cam.pitch);
  if (d === null) return null;
  const angle = Math.atan2(cam.height, d);
  // Ralat dari pitch (±2°) dan tinggi kamera (±7%): dd/d = dθ / (sinθ cosθ) dan dH/H.
  const sd = Math.hypot((2 * RAD) / (Math.sin(angle) * Math.cos(angle)), 0.07);
  return { d, sd, method: 'lantai' };
}

/** Pelabuhan VisionMath.reliableDepth: 70% sampel 0,5-5 m dan MAD <= maks(0,25 m; 20% median). */
export function reliableDepth(values, minRange = 0.5, maxRange = 5) {
  const valid = values.filter((v) => Number.isFinite(v) && v >= minRange && v <= maxRange);
  if (!values.length || valid.length < values.length * 0.7) return null;
  const center = median(valid);
  const deviation = median(valid.map((v) => Math.abs(v - center)));
  return deviation <= Math.max(0.25, center * 0.2) ? center : null;
}

/** Sampel 40% tengah kotak pada peta depth 640x640, sama seperti DepthVision.sample. */
export function sampleBox(map, geo, box) {
  const toX = (x) => Math.min(639, Math.max(0, Math.trunc(x * geo.scale + geo.left)));
  const toY = (y) => Math.min(639, Math.max(0, Math.trunc(y * geo.scale + geo.top)));
  const w = box.right - box.left, h = box.bottom - box.top;
  const values = [];
  for (let y = toY(box.top + h * 0.3); y <= toY(box.bottom - h * 0.3); y += 2) {
    for (let x = toX(box.left + w * 0.3); x <= toX(box.right - w * 0.3); x += 2) values.push(map[y * 640 + x]);
  }
  return values;
}

/**
 * Skala otomatis: bandingkan depth model pada piksel lantai dengan depth yang diharapkan dari
 * geometri kamera. Piksel di dalam kotak objek dilewati. null jika tidak ada lantai yang konsisten.
 */
export function floorScale(map, geo, f, imageWidth, imageHeight, cam, boxes = []) {
  const ratios = [], logs = [];
  const cy = imageHeight / 2;
  for (let v = imageHeight * 0.72; v < imageHeight * 0.98; v += imageHeight / 40) {
    for (let u = imageWidth * 0.25; u < imageWidth * 0.75; u += imageWidth / 24) {
      if (boxes.some((b) => u >= b.left && u <= b.right && v >= b.top && v <= b.bottom)) continue;
      const alpha = Math.atan((v - cy) / f);
      const theta = cam.pitch * RAD + alpha;
      if (theta <= 3 * RAD) continue;
      const expectedZ = (cam.height / Math.sin(theta)) * Math.cos(alpha);
      const modelZ = map[Math.trunc(v * geo.scale + geo.top) * 640 + Math.trunc(u * geo.scale + geo.left)];
      if (modelZ > 0.1 && Number.isFinite(modelZ)) {
        ratios.push(expectedZ / modelZ);
        logs.push([Math.log(expectedZ), Math.log(modelZ)]);
      }
    }
  }
  if (ratios.length < 12) return null;
  const scale = median(ratios);
  const spread = median(ratios.map((r) => Math.abs(r - scale))) / scale;
  // Pada lantai asli depth mengikuti geometri (kemiringan log-log ±1). Dinding memberi kemiringan ±0.
  const meanX = logs.reduce((s, p) => s + p[0], 0) / logs.length;
  const meanY = logs.reduce((s, p) => s + p[1], 0) / logs.length;
  const varX = logs.reduce((s, p) => s + (p[0] - meanX) ** 2, 0);
  const slope = varX > 0 ? logs.reduce((s, p) => s + (p[0] - meanX) * (p[1] - meanY), 0) / varX : 0;
  return spread <= 0.2 && slope >= 0.5 && slope <= 1.5 && scale > 0.4 && scale < 2.5 ? { scale, spread, slope } : null;
}

/** Gabungan bobot invers-varians dalam ruang log, karena ralatnya bersifat relatif. */
export function fuse(estimates) {
  const usable = estimates.filter((e) => e && Number.isFinite(e.d) && e.d > 0);
  if (!usable.length) return { d: null, level: 'tidak-ada', estimates: usable };
  let sum = 0, weight = 0;
  for (const e of usable) {
    const w = 1 / (e.sd * e.sd);
    sum += w * Math.log(e.d);
    weight += w;
  }
  const d = Math.exp(sum / weight);
  const sd = Math.sqrt(1 / weight);
  const ds = usable.map((e) => e.d);
  const ratio = Math.max(...ds) / Math.min(...ds);
  // Metode yang bertentangan lebih jujur dinyatakan belum pasti daripada dirata-ratakan.
  const level = usable.length > 1 && ratio > 1.6 ? 'bertentangan'
    : usable.length === 1 || sd > 0.3 ? 'rendah' : 'baik';
  return { d, sd, low: d * Math.exp(-sd), high: d * Math.exp(sd), level, estimates: usable };
}

/** Time-to-contact dari pembesaran kotak. Tidak butuh tinggi asli maupun kalibrasi. */
export function timeToContact(h1, h2, dt) {
  const growth = h2 / h1 - 1;
  return growth > 0.01 ? dt / growth : Infinity;
}

const fmt = (m) => m.toFixed(m < 10 ? 1 : 0).replace('.', ',').replace(',0', '');
const roundHalf = (m) => Math.max(0.5, Math.round(m * 2) / 2);

/** Kalimat TTS. Rentang dipakai kecuali estimasinya meyakinkan. */
export function narrate(label, position, result) {
  const where = `${label} di ${position}`;
  if (result.d === null) return `${where}, jarak belum dapat diperkirakan.`;
  if (result.level === 'bertentangan') return `${where}, jarak belum pasti.`;
  if (result.d < 1) return `${where}, kurang dari satu meter.`;
  if (result.level === 'rendah') {
    return `${where}, sekitar ${fmt(roundHalf(result.low))} sampai ${fmt(roundHalf(Math.max(result.high, result.low + 0.5)))} meter.`;
  }
  return `${where}, sekitar ${fmt(roundHalf(result.d))} meter.`;
}

export function measure(obj, map, geo, f, imageWidth, imageHeight, cam, scale) {
  const size = CLASS_SIZE[obj.classId];
  const list = [pinhole(obj, size, f, imageHeight), groundPlane(obj, f, imageHeight, cam, size)];
  if (map) {
    const values = sampleBox(map, geo, obj);
    if (scale) {
      const z = reliableDepth(values.map((v) => v * scale.scale), 0.3, 12);
      if (z) list.push({ d: z, sd: 0.2, method: 'depth+skala lantai' });
    } else {
      const z = reliableDepth(values);
      if (z) list.push({ d: z, sd: 0.35, method: 'depth mentah' });
    }
  }
  return fuse(list);
}
