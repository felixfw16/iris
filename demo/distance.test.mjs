// node demo/distance.test.mjs
import assert from 'node:assert/strict';
import { CLASS_SIZE, floorScale, focalPx, fuse, groundDistance, groundPlane, narrate, pinhole, reliableDepth, timeToContact } from './distance.js';

const W = 960, H = 1280;
const f = focalPx(W, H, 69);
const cam = { height: 1.3, pitch: 10 };
const close = (a, b, tol = 0.02) => assert.ok(Math.abs(a - b) <= tol, `${a} != ${b}`);

// Pinhole: orang 1,62 m pada 3 m.
{
  const px = (f * 1.62) / 3;
  const e = pinhole({ top: 300, bottom: 300 + px }, CLASS_SIZE[381], f, H);
  close(e.d, 3);
  assert.equal(pinhole({ top: 0, bottom: 800 }, CLASS_SIZE[381], f, H), null, 'kotak terpotong ditolak');
}

// Lantai: proyeksikan titik pada 2 m lalu pulihkan.
{
  const v = H / 2 + f * Math.tan(Math.atan2(1.3, 2) - (10 * Math.PI) / 180);
  close(groundDistance(v, H / 2, f, 1.3, 10), 2);
  assert.equal(groundDistance(H / 2 - 400, H / 2, f, 1.3, 10), null, 'di atas horizon ditolak');
  assert.equal(groundPlane({ bottom: H }, f, H, cam, CLASS_SIZE[381]), null, 'bawah kotak di tepi foto ditolak');
  assert.equal(groundPlane({ bottom: 900 }, f, H, cam, CLASS_SIZE[57]), null, 'botol di meja tidak memakai lantai');
  assert.equal(groundPlane({ bottom: 900 }, f, H, cam, undefined), null, 'kelas tanpa tabel seperti wajah tidak memakai lantai');
}

// Skala lantai: depth model 1,4x terlalu besar harus menghasilkan skala 1/1,4.
{
  const geo = { scale: 640 / H, left: (640 - W * (640 / H)) / 2, top: 0 };
  const map = new Float32Array(640 * 640);
  for (let y = 0; y < 640; y++) {
    const v = y / geo.scale;
    const alpha = Math.atan((v - H / 2) / f);
    const theta = (10 * Math.PI) / 180 + alpha;
    const z = theta > 0.02 ? (1.3 / Math.sin(theta)) * Math.cos(alpha) : 8;
    for (let x = 0; x < 640; x++) map[y * 640 + x] = z * 1.4;
  }
  close(floorScale(map, geo, f, W, H, cam).scale, 1 / 1.4);
  // Dinding datar: rasio tidak seragam sehingga skala ditolak.
  assert.equal(floorScale(new Float32Array(640 * 640).fill(2), geo, f, W, H, cam), null);
}

// Filter depth setara VisionMath.reliableDepth.
close(reliableDepth([1, 1.1, 1.2, 1, 1.1, 1, 1.2, 1.1, 1, 1.1]), 1.1, 0.06);
assert.equal(reliableDepth([0.1, 0.1, 0.1, 2, 2]), null);

// Fusi: metode sepakat vs bertentangan.
{
  const ok = fuse([{ d: 2, sd: 0.15 }, { d: 2.2, sd: 0.2 }]);
  assert.equal(ok.level, 'baik');
  assert.ok(ok.d > 2 && ok.d < 2.2);
  assert.equal(fuse([{ d: 1, sd: 0.15 }, { d: 3, sd: 0.2 }]).level, 'bertentangan');
  assert.equal(fuse([null]).d, null);
}

// Time-to-contact: kotak membesar 10% dalam 1 detik berarti ±10 detik.
close(timeToContact(100, 110, 1), 10, 0.01);
assert.equal(timeToContact(100, 100, 1), Infinity);

// Narasi tidak pernah memberi angka saat metode bertentangan.
assert.equal(narrate('kursi', 'depan', { d: 2, level: 'bertentangan' }), 'kursi di depan, jarak belum pasti.');
assert.equal(narrate('kursi', 'kiri', { d: 2.1, level: 'baik' }), 'kursi di kiri, sekitar 2 meter.');
assert.equal(narrate('kursi', 'kiri', { d: 2.6, level: 'baik' }), 'kursi di kiri, sekitar 2,5 meter.');
assert.equal(narrate('pintu', 'depan', { d: 0.7, level: 'baik' }), 'pintu di depan, kurang dari satu meter.');
assert.equal(narrate('meja', 'depan', { d: null }), 'meja di depan, jarak belum dapat diperkirakan.');

console.log('Semua tes jarak lulus.');
