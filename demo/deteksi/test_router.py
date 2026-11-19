"""Router checks without models: python demo/deteksi/test_router.py (each line: question -> plan, object)."""
from agent import route

CASES = [
    ("ada berapa buah apel disini", "hitung", "apel"),        # "buah" is a classifier here, not fruit
    ("ada berapa buah", "hitung jenis", "buah"),             # the fruit category: every kind with its count
    ("berapa jenis buah yang ada", "hitung jenis", "buah"),
    ("berapa ekor kucing di sana", "hitung", "kucing"),
    ("hitung jumlah kursi merah", "hitung", "kursi merah"),
    ("berapa orang", "hitung", "orang"),
    ("berapa sih mobilnya", "hitung", "mobil"),
    ("ada berapa kendaraan", "hitung jenis", "kendaraan"),
    ("berapa macam kue ya", "hitung jenis", "kue"),
    ("ada berapa uangnya", "uang", None),
    ("jam berapa sekarang", "waktu", None),
    ("di mana kunci saya", "cari benda", "kunci"),
    ("di mana ya pintunya", "cari benda", "pintu"),
    ("cari botol air dong", "cari benda", "botol air"),
    ("apelnya ada berapa", "hitung", "apel"),                 # object before "berapa"
    ("jumlah kursi di sini berapa", "hitung", "kursi"),
    ("apakah ada anggur di gambar ini", "cari benda", "anggur"),
    ("ada kucing nggak", "cari benda", "kucing"),
    ("ada apa di sekitar saya", "suasana", None),
    ("kalau anggur ada berapa", "hitung", "anggur"),           # spoken lead-in is not part of the name
    ("coba hitung apelnya", "hitung", "apel"),
    ("buahnya apa aja", "suasana", None),
]

if __name__ == "__main__":
    failed = 0
    for question, plan, name in CASES:
        steps, got = route(question)
        objects = [a.get("object") for a in steps or [] if a.get("object")]
        ok = got == plan and (name is None or name in objects)
        failed += not ok
        print(("PASS" if ok else "FAIL"), f"{question!r} -> {got} {objects}")
    print(f"{len(CASES) - failed}/{len(CASES)} lulus")
    raise SystemExit(1 if failed else 0)
