// Adegan spasial dari peta depth metrik (Depth Anything V2) + kotak YOLO. Murni matematika: node demo/spatial.test.mjs
//
// Sistem kamera: x kanan, y bawah, z depan. Depth model adalah depth planar (z), jadi titik 3D = ((u-cx)z/f, (v-cy)z/f, z).
// Lantai dicari sebagai bidang dominan di bagian bawah foto. Bidang itu memberi tinggi kamera, sudut menunduk,
// arah "depan" yang sejajar lantai, dan tinggi setiap titik di atas lantai.

import { median, reliableDepth } from './distance.js';

const RAD = Math.PI / 180;
export const LANE_HALF = 0.45; // jalur tengah ±45 cm, kira-kira lebar bahu + ayunan tongkat
const LANE_OUTER = 1.5;
const OBSTACLE_MIN = 0.15, OBSTACLE_MAX = 2.0; // tinggi di atas lantai yang dianggap halangan

const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const norm = (a) => { const l = Math.hypot(...a); return a.map((v) => v / l); };
const cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];

/** Bidang lantai dari tinggi dan sudut menunduk (dipakai jika fitting gagal atau dimatikan). */
export function planeFromCamera(height, pitchDeg) {
  return { n: [0, -Math.cos(pitchDeg * RAD), -Math.sin(pitchDeg * RAD)], d: height, source: 'slider' };
}

/** Ubah satu piksel peta menjadi titik 3D. `depth` = { map, width, height, f, cx, cy }. */
export function point(depth, mx, my) {
  const z = depth.map[my * depth.width + mx];
  return [((mx - depth.cx) * z) / depth.f, ((my - depth.cy) * z) / depth.f, z];
}

/** Bingkai lantai: tinggi di atas lantai, maju sejajar lantai, dan geser ke kanan. */
export function floorFrame(plane) {
  const up = plane.n;
  const forward = norm([0 - up[0] * up[2], 0 - up[1] * up[2], 1 - up[2] * up[2]]);
  const right = cross(up, forward).map((v) => -v); // up × forward menunjuk ke kiri pada sistem y-bawah
  return {
    ...plane,
    height: plane.d,
    pitch: Math.asin(-up[2]) / RAD,
    project: (p) => ({ h: dot(up, p) + plane.d, fwd: dot(forward, p), lat: dot(right, p) }),
  };
}

/** Kuadrat terkecil y = a·x + b·z + c, lalu dijadikan bidang dengan normal menunjuk ke atas. */
function leastSquares(points) {
  const m = [[0, 0, 0], [0, 0, 0], [0, 0, 0]], r = [0, 0, 0];
  for (const [x, y, z] of points) {
    const row = [x, z, 1];
    for (let i = 0; i < 3; i++) { r[i] += row[i] * y; for (let j = 0; j < 3; j++) m[i][j] += row[i] * row[j]; }
  }
  const det = (q) => q[0][0] * (q[1][1] * q[2][2] - q[1][2] * q[2][1]) - q[0][1] * (q[1][0] * q[2][2] - q[1][2] * q[2][0]) + q[0][2] * (q[1][0] * q[2][1] - q[1][1] * q[2][0]);
  const base = det(m);
  if (Math.abs(base) < 1e-9) return null;
  const solve = (k) => det(m.map((row, i) => row.map((v, j) => (j === k ? r[i] : v)))) / base;
  const [a, b, c] = [solve(0), solve(1), solve(2)];
  const length = Math.hypot(a, 1, b);
  return { n: [a / length, -1 / length, b / length], d: c / length };
}

/**
 * Cari lantai dengan RANSAC pada 45% bawah foto. Ditolak jika bidangnya tidak mendatar (miring > 50° dari
 * arah atas kamera), tinggi kamera tidak masuk akal, atau titik pendukungnya terlalu sedikit.
 */
export function fitFloor(depth, area, { iterations = 300, seed = 7 } = {}) {
  const candidates = [];
  const step = Math.max(2, Math.round(area.width / 60));
  for (let my = Math.round(area.top + area.height * 0.55); my < area.top + area.height; my += step) {
    for (let mx = area.left; mx < area.left + area.width; mx += step) {
      const p = point(depth, mx, my);
      if (p[2] > 0.1 && p[2] < 15 && p[1] > 0) candidates.push(p);
    }
  }
  if (candidates.length < 30) return null;
  let state = seed;
  const random = () => { state = (state * 1103515245 + 12345) % 2147483648; return state / 2147483648; };
  const tolerance = (p) => 0.03 + 0.02 * p[2];
  let best = null;
  for (let i = 0; i < iterations; i++) {
    const [a, b, c] = [0, 1, 2].map(() => candidates[Math.floor(random() * candidates.length)]);
    let n = cross(b.map((v, k) => v - a[k]), c.map((v, k) => v - a[k]));
    if (Math.hypot(...n) < 1e-9) continue;
    n = norm(n);
    if (n[1] > 0) n = n.map((v) => -v);
    if (-n[1] < Math.cos(50 * RAD)) continue;
    const d = -dot(n, a);
    if (d < 0.3 || d > 2.2) continue;
    let count = 0;
    for (const p of candidates) if (Math.abs(dot(n, p) + d) < tolerance(p)) count++;
    if (!best || count > best.count) best = { n, d, count };
  }
  if (!best || best.count < Math.max(30, candidates.length * 0.25)) return null;
  const inliers = candidates.filter((p) => Math.abs(dot(best.n, p) + best.d) < tolerance(p));
  const refined = leastSquares(inliers) ?? best;
  if (refined.d < 0.3 || refined.d > 2.2 || -refined.n[1] < Math.cos(50 * RAD)) return null;
  return { n: refined.n, d: refined.d, source: 'depth', support: inliers.length / candidates.length };
}

const roundHalf = (m) => Math.max(0.5, Math.round(m * 2) / 2);
export const range = (d, rel) => {
  const low = roundHalf(d * (1 - rel)), high = roundHalf(d * (1 + rel));
  return high > low ? [low, high] : [low, low + 0.5];
};

/** Arah jam (12 = lurus) dan kata arah dari sudut mendatar. */
export function direction(fwd, lat) {
  const angle = Math.atan2(lat, Math.max(fwd, 0.01)) / RAD;
  let clock = Math.round(angle / 30) % 12;
  if (clock <= 0) clock += 12;
  const words = Math.abs(lat) <= LANE_HALF ? 'depan' : angle < -50 ? 'kiri' : angle > 50 ? 'kanan' : lat < 0 ? 'kiri depan' : 'kanan depan';
  return { clock, words };
}

/** Jarak satu objek: titik 40% tengah kotak, diproyeksikan ke lantai, lalu disaring seperti VisionMath.reliableDepth. */
export function measureObject(depth, frame, box, toMap, scale = 1) {
  const [l, t] = toMap(box.left + (box.right - box.left) * 0.3, box.top + (box.bottom - box.top) * 0.3);
  const [r, b] = toMap(box.right - (box.right - box.left) * 0.3, box.bottom - (box.bottom - box.top) * 0.3);
  const step = Math.max(1, Math.round((r - l) / 12));
  const ground = [], fwds = [], lats = [];
  for (let my = t; my <= b; my += step) {
    for (let mx = l; mx <= r; mx += step) {
      const p = point(depth, mx, my).map((v) => v * scale);
      const q = frame.project(p);
      ground.push(Math.hypot(q.fwd, q.lat)); fwds.push(q.fwd); lats.push(q.lat);
    }
  }
  if (!ground.length) return null;
  const strict = reliableDepth(ground, 0.2, 20);
  const d = strict ?? median(ground.filter(Number.isFinite));
  if (!d) return null;
  const sorted = [...ground].sort((p, q) => p - q);
  const iqr = sorted[Math.floor(sorted.length * 0.75)] - sorted[Math.floor(sorted.length * 0.25)];
  const rel = Math.min(0.4, Math.max(0.15, iqr / (2 * d)));
  return { d, rel, level: strict ? (rel <= 0.2 ? 'sedang' : 'rendah') : 'rendah', fwd: median(fwds), lat: median(lats) };
}

/** Halangan terdekat per jalur: titik 15 cm–2 m di atas lantai. k-terkecil, bukan minimum, agar satu piksel salah tidak menentukan. */
export function lanes(depth, frame, area, scale = 1) {
  const step = Math.max(2, Math.round(area.width / 90));
  const lanesOut = { kiri: { obstacles: [], floor: [] }, tengah: { obstacles: [], floor: [] }, kanan: { obstacles: [], floor: [] } };
  const points = [];
  for (let my = area.top; my < area.top + area.height; my += step) {
    for (let mx = area.left; mx < area.left + area.width; mx += step) {
      const p = point(depth, mx, my).map((v) => v * scale);
      if (!(p[2] > 0.1)) continue;
      const q = frame.project(p);
      if (q.fwd < 0.3 || Math.abs(q.lat) > LANE_OUTER) continue;
      const lane = q.lat < -LANE_HALF ? 'kiri' : q.lat > LANE_HALF ? 'kanan' : 'tengah';
      const kind = Math.abs(q.h) < 0.1 ? 'floor' : q.h > OBSTACLE_MIN && q.h < OBSTACLE_MAX ? 'obstacles' : null;
      if (kind) { lanesOut[lane][kind].push(q.fwd); points.push({ ...q, kind, mx, my }); }
    }
  }
  const result = {};
  for (const [name, lane] of Object.entries(lanesOut)) {
    const obstacles = lane.obstacles.sort((a, b) => a - b);
    const floor = lane.floor.sort((a, b) => a - b);
    const nearest = obstacles.length >= 8 ? obstacles[7] : null;
    const visibleFloor = floor.length >= 8 ? floor[Math.floor(floor.length * 0.9)] : null;
    result[name] = { nearest, visibleFloor };
  }
  return { lanes: result, points };
}

const one = (m) => Math.round(m * 10) / 10;

/** JSON yang dikirim ke Gemma. Angka dibulatkan agar model tidak tergoda membacakan presisi palsu. */
export function buildScene({ frame, objects, laneResult, scaleNote }) {
  const jalur = {};
  for (const [name, lane] of Object.entries(laneResult.lanes)) {
    jalur[name] = lane.nearest !== null
      ? { halangan_terdekat_m: range(lane.nearest, 0.2) }
      : lane.visibleFloor !== null ? { kosong_terlihat_sampai_m: roundHalf(Math.min(lane.visibleFloor, 10)) } : { tidak_terlihat: true };
  }
  return {
    kamera: { tinggi_m: one(frame.height), menunduk_derajat: Math.round(frame.pitch), sumber_lantai: frame.source === 'depth' ? 'dihitung dari depth' : 'diisi manual' },
    jalur,
    objek: objects
      .filter((o) => o.m)
      .sort((a, b) => a.m.d - b.m.d)
      .slice(0, 8)
      .map((o) => {
        const dir = direction(o.m.fwd, o.m.lat);
        return { nama: o.label, arah: dir.words, jam: dir.clock, jarak_m: range(o.m.d, o.m.rel), yakin: o.m.level };
      }),
    catatan: `Depth Anything V2 metrik indoor + bidang lantai. ${scaleNote} Kaca, cermin, dan tangga turun tidak terbaca oleh depth.`,
  };
}

export function navigationPrompt(scene, question) {
  return [
    'Kamu asisten navigasi untuk pengguna tunanetra. DATA di bawah adalah hasil pengukuran (YOLO + Depth Anything V2) dari foto ini.',
    'Aturan:',
    '1. Semua angka jarak HANYA boleh diambil dari DATA. Jangan menebak atau menghitung angka sendiri.',
    '2. Kalimat pertama WAJIB tentang jalur tengah (halangan terdekat atau sejauh mana kosong). Lalu objek penting lain. Paling banyak 3 kalimat pendek, tanpa menyebut warna atau tulisan kecuali ditanya.',
    '3. Pakai arah dari DATA (kiri, depan, kanan, atau arah jam).',
    '4. Depth tidak bisa melihat kaca, cermin, atau tangga turun. Jika di foto terlihat pintu atau dinding kaca, tangga, lubang, atau kabel di lantai, sebutkan tanpa angka jarak.',
    '5. Jangan pernah mengatakan jalan aman. Jawab dalam Bahasa Indonesia.',
    '',
    `DATA: ${JSON.stringify(scene)}`,
    '',
    question || 'Jelaskan apa yang ada di depan saya dan apa yang perlu saya hindari.',
  ].join('\n');
}
