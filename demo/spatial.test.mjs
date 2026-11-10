// node demo/spatial.test.mjs
import assert from 'node:assert/strict';
import { buildScene, direction, fitFloor, floorFrame, lanes, measureObject, planeFromCamera, range } from './spatial.js';

/** Ruangan sintetis: lantai, dinding 8 m, dan kotak 60×80 cm (lebar×tinggi) di jalur tengah pada 2,5 m. */
function scene({ height = 1.3, pitch = 20, width = 90, rows = 120, f = 80, box = true } = {}) {
  const s = Math.sin(pitch * Math.PI / 180), c = Math.cos(pitch * Math.PI / 180);
  const map = new Float32Array(width * rows);
  for (let v = 0; v < rows; v++) {
    for (let u = 0; u < width; u++) {
      const x = (u - width / 2) / f, y = (v - rows / 2) / f;
      // arah dunia (X kanan, Y atas, Z depan) dari sinar kamera (x, y, 1)
      const dir = [x, -s - y * c, c - y * s];
      let t = 8 / dir[2];
      if (dir[1] < 0) t = Math.min(t, height / -dir[1]);
      if (box) {
        const tb = 2.5 / dir[2], X = dir[0] * tb, Y = height + dir[1] * tb;
        if (dir[2] > 0 && Math.abs(X) < 0.3 && Y >= 0 && Y <= 0.8) t = Math.min(t, tb);
      }
      map[v * width + u] = t; // komponen z kamera sinar = 1, jadi t = depth planar
    }
  }
  return { depth: { map, width, height: rows, f, cx: width / 2, cy: rows / 2 }, area: { left: 0, top: 0, width, height: rows } };
}

{
  const { depth, area } = scene({ box: false });
  const plane = fitFloor(depth, area);
  assert.ok(plane, 'lantai harus ditemukan');
  const frame = floorFrame(plane);
  assert.ok(Math.abs(frame.height - 1.3) < 0.05, `tinggi ${frame.height}`);
  assert.ok(Math.abs(frame.pitch - 20) < 1.5, `pitch ${frame.pitch}`);
}

{
  const { depth, area } = scene();
  const frame = floorFrame(fitFloor(depth, area));
  const { lanes: result } = lanes(depth, frame, area);
  assert.ok(Math.abs(result.tengah.nearest - 2.5) < 0.25, `tengah ${result.tengah.nearest}`);
  assert.ok(Math.abs(result.kiri.nearest - 8) < 0.3, `jalur kiri hanya terhalang dinding 8 m, dapat ${result.kiri.nearest}`);
  assert.ok(result.kiri.visibleFloor > 3, `lantai kiri ${result.kiri.visibleFloor}`);

  // Kotak YOLO pada piksel kotak: jarak mendatar ±2,5 m, arah depan jam 12.
  const toMap = (x, y) => [Math.round(x), Math.round(y)];
  const cols = [], rowsHit = [];
  for (let v = 0; v < depth.height; v++) for (let u = 0; u < depth.width; u++) {
    if (Math.abs(depth.map[v * depth.width + u] - 2.5 / Math.cos(0)) < 0.6 && v < depth.height * 0.8) { cols.push(u); rowsHit.push(v); }
  }
  const box = { left: 36, right: 54, top: Math.min(...rowsHit.filter((_, i) => cols[i] >= 36 && cols[i] <= 54)), bottom: Math.max(...rowsHit.filter((_, i) => cols[i] >= 36 && cols[i] <= 54)) };
  const m = measureObject(depth, frame, box, toMap);
  assert.ok(m && Math.abs(m.d - 2.5) < 0.4, `objek ${m?.d}`);
  assert.equal(direction(m.fwd, m.lat).clock, 12);

  const json = buildScene({ frame, objects: [{ label: 'kotak', m }], laneResult: { lanes: result }, scaleNote: '' });
  assert.equal(json.objek[0].arah, 'depan');
  assert.ok(json.jalur.tengah.halangan_terdekat_m[0] <= 2.5 && json.jalur.tengah.halangan_terdekat_m[1] >= 2.5);
}

// Fallback slider sama dengan geometri kamera.
{
  const frame = floorFrame(planeFromCamera(1.4, 15));
  assert.ok(Math.abs(frame.pitch - 15) < 1e-9);
  assert.ok(Math.abs(frame.project([0, 0, 0]).h - 1.4) < 1e-9, 'kamera berada 1,4 m di atas lantai');
}

// Dinding tegak tidak boleh lolos sebagai lantai.
{
  const width = 60, rows = 80, map = new Float32Array(width * rows).fill(3);
  assert.equal(fitFloor({ map, width, height: rows, f: 60, cx: 30, cy: 40 }, { left: 0, top: 0, width, height: rows }), null);
}

assert.deepEqual(direction(2, -2).words, 'kiri depan');
assert.equal(direction(1, 3).words, 'kanan');
assert.deepEqual(range(3.2, 0.15), [2.5, 3.5]);
console.log('spatial: semua tes lulus');
