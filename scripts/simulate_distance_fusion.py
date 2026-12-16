"""Simulasi Monte Carlo: pinhole, geometri lantai, depth mentah, depth + skala lantai, dan fusi.

Melanjutkan simulate_pinhole_distance.py. Semua parameter ralat adalah ASUMSI, bukan hasil ukur,
sehingga keluarannya hanya menunjukkan sensitivitas dan urutan kasar antarmetode. Akurasi sebenarnya
harus diukur dengan meteran (evaluation/distance_trials.csv).

Jalankan: python scripts/simulate_distance_fusion.py
"""
import math
import random
import statistics

SEED = 42
TRIALS = 4000
IMAGE_H = 1280
FOCAL = (IMAGE_H / 2) / math.tan(math.radians(69 / 2))
CY = IMAGE_H / 2
DISTANCES = [1.0, 1.5, 2.0, 3.0, 4.0, 5.0]

CAM_HEIGHT = 1.30
CAM_HEIGHT_REL_SD = 0.07  # dari tinggi badan pengguna saat onboarding
PITCH_DEG = 10.0
PITCH_SD_DEG = 2.0  # sensor rotation vector saat HP digenggam
BBOX_REL_SD, BBOX_PX_SD = 0.05, 2.0
BOTTOM_PX_SD = 6.0  # tepi bawah kotak YOLO
DEPTH_SCENE_SD = 0.25  # bias skala model depth monokular per adegan (log)
DEPTH_LOCAL_SD = 0.08  # ralat lokal setelah bias skala
SCALE_RESIDUAL_SD = 0.06  # sisa ralat kalibrasi skala lantai

SCENARIOS = {
    # nama: tabel_h, tabel_sd_relatif, h_asli_mean, h_asli_sd, floor_offset_m, pitch_bias_deg
    # Orang memakai sd tabel 20% agar pose duduk tidak menarik hasil fusi terlalu jauh.
    "orang berdiri": (1.62, 0.20, 1.62, 0.09, 0.0, 0.0),
    "orang duduk (tabel salah)": (1.62, 0.20, 1.25, 0.06, 0.0, 0.0),
    "kursi": (0.85, 0.15, 0.85, 0.10, 0.0, 0.0),
    "lantai naik 15 cm (tangga)": (1.62, 0.20, 1.62, 0.09, 0.15, 0.0),
    "pitch sensor bias 5 derajat": (1.62, 0.20, 1.62, 0.09, 0.0, 5.0),
}


def trial(d, scenario, rng):
    table_h, table_sd, mean_h, sd_h, floor_offset, pitch_bias = scenario
    real_h = max(0.1, rng.gauss(mean_h, sd_h))
    true_pitch = rng.gauss(PITCH_DEG, 0.5)
    true_cam = CAM_HEIGHT * rng.gauss(1, 0.03)
    measured_pitch = true_pitch + rng.gauss(0, PITCH_SD_DEG) + pitch_bias
    measured_cam = CAM_HEIGHT * rng.gauss(1, CAM_HEIGHT_REL_SD)

    # Citra sebenarnya: titik kaki pada jarak d, lantai setinggi floor_offset dari asumsi.
    foot_angle = math.atan2(true_cam - floor_offset, d)
    foot_v = CY + FOCAL * math.tan(foot_angle - math.radians(true_pitch))
    bottom_visible = foot_v < IMAGE_H * 0.99
    px = FOCAL * real_h / d
    in_frame = px < IMAGE_H * 0.9 and bottom_visible

    result = {}
    if in_frame:
        measured_px = px * (1 + rng.gauss(0, BBOX_REL_SD)) + rng.gauss(0, BBOX_PX_SD)
        if measured_px > 24:
            result["pinhole"] = (FOCAL * table_h / measured_px, math.hypot(table_sd, BBOX_REL_SD))
    if bottom_visible:
        angle = math.radians(measured_pitch) + math.atan((foot_v + rng.gauss(0, BOTTOM_PX_SD) - CY) / FOCAL)
        if angle > math.radians(2):
            ground = measured_cam / math.tan(angle)
            sd = math.hypot(math.radians(PITCH_SD_DEG) / (math.sin(angle) * math.cos(angle)), CAM_HEIGHT_REL_SD)
            result["lantai"] = (ground, sd)

    scene_bias = math.exp(rng.gauss(0, DEPTH_SCENE_SD))
    raw = d * scene_bias * math.exp(rng.gauss(0, DEPTH_LOCAL_SD))
    result["depth mentah"] = (raw, 0.35)
    # Skala lantai menghapus bias adegan, tetapi mewarisi ralat geometri kamera di titik acuan.
    reference_angle = math.radians(PITCH_DEG + 25)
    geometry_error = (measured_cam / true_cam) * math.tan(reference_angle) / math.tan(reference_angle + math.radians(measured_pitch - true_pitch))
    calibrated = d * geometry_error * math.exp(rng.gauss(0, DEPTH_LOCAL_SD) + rng.gauss(0, SCALE_RESIDUAL_SD))
    result["depth+skala"] = (calibrated, 0.2)
    return result


def fuse(estimates):
    # Depth mentah dan depth+skala memakai peta yang sama, jadi hanya satu yang dihitung.
    chosen = [estimates[k] for k in ("pinhole", "lantai", "depth+skala") if k in estimates]
    weight = sum(1 / (s * s) for _, s in chosen)
    value = math.exp(sum(math.log(v) / (s * s) for v, s in chosen) / weight)
    values = [v for v, _ in chosen]
    return value, max(values) / min(values) > 1.6


def summarize(rows):
    errors = [abs(v - d) / d for v, d in rows]
    return statistics.median(errors), sum(e <= 0.2 for e in errors) / len(errors)


def main():
    rng = random.Random(SEED)
    methods = ["pinhole", "lantai", "depth mentah", "depth+skala", "fusi"]
    print(f"{TRIALS} percobaan per jarak, jarak {DISTANCES[0]}-{DISTANCES[-1]} m. Semua ralat adalah asumsi.\n")
    print(f"{'skenario':30}" + "".join(f"{m:>16}" for m in methods) + f"{'fusi+tolak':>16}{'ditolak':>9}")
    print(f"{'':30}" + "   err med/±20%" * 6)
    for name, scenario in SCENARIOS.items():
        rows = {m: [] for m in methods}
        kept, rejected, total = [], 0, 0
        for d in DISTANCES:
            for _ in range(TRIALS):
                est = trial(d, scenario, rng)
                for key, value in est.items():
                    rows[key].append((value[0], d))
                fused, conflict = fuse(est)
                rows["fusi"].append((fused, d))
                total += 1
                if conflict:
                    rejected += 1
                else:
                    kept.append((fused, d))
        cells = ""
        for m in methods:
            err, within = summarize(rows[m]) if rows[m] else (float("nan"), float("nan"))
            cells += f"{err:>9.0%}/{within:>5.0%}"
        err, within = summarize(kept)
        print(f"{name:30}{cells}{err:>9.0%}/{within:>5.0%}{rejected / total:>9.0%}")

    print("\nKepekaan jalur lantai terhadap ralat pitch 2 derajat (H = 1,3 m):")
    for d in DISTANCES:
        theta = math.atan2(CAM_HEIGHT, d)
        print(f"  {d:.1f} m: ±{math.radians(PITCH_SD_DEG) / (math.sin(theta) * math.cos(theta)):.0%}")


if __name__ == "__main__":
    main()
