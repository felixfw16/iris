"""Agentic loop for IRIS: Gemma 4 decides which tool runs next.

Stack: YOLOv8s-WorldV2 (open-vocabulary boxes: Gemma names what to look for, CLIP turns it into a
class) -> FastSAM-s (masks, matched to each YOLO box by IoU) -> Gemma 4 E2B (planner and VLM).

1. Plan router (regex, no LLM): known question shapes get a fixed plan.
     "ada berapa X" / "hitung X"           DETECT X -> COUNT
     "lebih banyak X atau Y"               DETECT X -> DETECT Y -> COMPARE
     "jelaskan X yang paling besar"        DETECT X -> CROP largest -> VLM
     "ada apa di depan / sekitar saya"     DETECT_EACH -> VLM on the annotated photo
2. Anything else goes to the loop: Gemma reads the question and the context (text only, so each
   planning call is fast), returns one JSON action, the tool runs, its result goes into the context.
   At most MAX_STEPS steps; then Gemma answers from what it has.
Final answers for counts and comparisons come from templates, so numbers are never made up.
"""
import io
import json
import re
import time

from PIL import Image, ImageDraw, ImageFont

MAX_STEPS = 5
# No second planner round after this many seconds; the answer comes from what was gathered (one short
# text-only call). Laptop seconds: the tablet is about twice as slow and its budget is 12 s.
BUDGET_S = 6.0
_OCR = None  # RapidOCR, loaded on the first money question
PALETTE = [(255, 99, 71), (65, 105, 225), (60, 179, 113), (255, 215, 0), (186, 85, 211), (0, 206, 209),
           (255, 140, 0), (220, 20, 60), (124, 252, 0), (255, 105, 180), (70, 130, 180), (210, 105, 30)]
NUMBERS = ["tidak ada", "satu", "dua", "tiga", "empat", "lima", "enam", "tujuh", "delapan", "sembilan", "sepuluh"]

PLANNER = """Anda otak IRIS, asisten kamera untuk pengguna tunanetra. Anda TIDAK melihat foto; Anda memilih alat.
Balas HANYA satu objek JSON, tanpa teks lain. Aksi yang tersedia:
{"action":"DETECT","object":"gelas","object_en":"glass"}  cari satu jenis benda (di potongan aktif bila ada)
{"action":"DETECT_EACH"}  sebutkan dan cari semua jenis benda di foto
{"action":"CROP","object":"meja","which":"largest"}  potong satu benda yang sudah terdeteksi (largest, left, right, center)
{"action":"VLM","question":"apa warna gelas itu?"}  lihat foto (atau potongan aktif) untuk detail yang tidak bisa dideteksi
{"action":"READ_MONEY"}  baca nominal uang kertas rupiah (setiap lembar) dan jumlahkan
{"action":"READ_MEDICINE"}  baca label obat: nama, kegunaan, dosis, aturan pakai, kedaluwarsa
{"action":"DONE","answer":"jawaban singkat Bahasa Indonesia"}  selesai, jawab hanya dari hasil yang ada
Langkah 1 selalu LOOK: Gemma sudah melihat foto mentah dan menjawab pertanyaan apa adanya.
Langkah 2 selalu VERIFY: benda yang disebut LOOK sudah dideteksi (jumlah dan arah ada di hasilnya).
Jika jumlah atau arah dari VERIFY berbeda dengan LOOK, pakai angka dan arah dari VERIFY dalam jawaban.
Aturan:
- Jika jawaban LOOK sudah menjawab pertanyaan, langsung DONE dengan jawaban itu (boleh dirapikan, jangan ditambah).
- Pakai DETECT/CROP hanya bila perlu: hitungan pasti, posisi kiri/kanan yang pasti, atau detail benda kecil yang
  tidak dijelaskan LOOK. Setelah CROP, VLM melihat potongan itu.
- Untuk "di dekat"/"di atas" benda lain, DETECT kedua benda, lalu DONE berdasarkan arah dan posisinya.
- Jika benda tidak ditemukan detektor (misalnya gedung, jalan, langit), percayai LOOK.
- Jangan ulangi aksi yang sama; jangan sebut jarak dalam meter.
Contoh. Pertanyaan: gedung itu warna apa? Langkah: LOOK -> gedung bercat putih dengan atap kubah -> {"action":"DONE","answer":"Gedungnya berwarna putih dengan atap kubah."}
Contoh. Pertanyaan: orang paling kanan pakai baju apa? Langkah: LOOK -> ada tiga orang di depan bus -> {"action":"DETECT","object":"orang","object_en":"person"}
Langkah: ..., DETECT orang -> orang: 3 (kiri, kanan) -> {"action":"CROP","object":"orang","which":"right"}
Langkah: ..., CROP -> potongan aktif: orang -> {"action":"VLM","question":"orang ini memakai baju apa dan warnanya apa?"}
Langkah: ..., VLM -> kemeja biru -> {"action":"DONE","answer":"Orang paling kanan memakai kemeja biru."}"""

MENTIONED = ("Dari kalimat berikut, sebutkan jenis benda fisik yang disebut, maksimal 6, satu kali per jenis. "
             'Pria, wanita, anak, atau orang ditulis sebagai {"id":"orang","en":"person"}. Pakaian, bagian tubuh, '
             "dinding, lantai, langit, dan jalan tidak dihitung sebagai benda. "
             'Balas HANYA JSON list [{"id":"nama Indonesia","en":"english name"}].')

LOOK = ("Anda IRIS, pemandu untuk pengguna tunanetra. Jawab pertanyaan tentang foto dalam Bahasa Indonesia yang "
        "jelas dan alami, sebagai kalimat lisan tanpa daftar bernomor atau format markdown.")
# The loop's first look also names the objects on a last line, so VERIFY needs no extra Gemma call.
LOOK_NAMED = ("Anda IRIS, pemandu untuk pengguna tunanetra. Jawab pertanyaan tentang foto dalam Bahasa Indonesia yang "
        "jelas dan alami, 1 sampai 3 kalimat lisan, tanpa daftar bernomor atau format markdown. Lalu tulis satu baris "
        "terakhir 'BENDA: ' berisi benda fisik yang Anda sebut, maksimal 6, format nama Indonesia=nama Inggris dipisah "
        "koma, misalnya 'BENDA: meja=table, kursi=chair, orang=person'. Pria, wanita, dan anak ditulis orang=person. "
        "Dinding, lantai, langit, jalan, pakaian, dan bagian tubuh tidak ditulis.")

# Words that sit between "berapa" and the object: classifiers ("berapa buah apel", "berapa ekor kucing") and
# fillers. "ada berapa buah apel" was counted as "buah" (fruit) instead of apples.
CLASSIFIERS = {"buah", "ekor", "biji", "butir", "helai", "lembar", "batang", "potong", "unit", "bungkus", "pasang",
               "set", "porsi", "keping", "pucuk", "bidang", "tangkai"}
FILLERS = {"banyak", "jumlah", "jumlahnya", "total", "totalnya", "sih", "ya", "kah", "dong", "nih", "deh", "kok", "ada",
           "saja", "aja", "semua", "semuanya", "sebenarnya", "kira", "kirakira", "sekiranya", "sebetulnya", "yg",
           # Spoken lead-ins: "kalau anggur ada berapa" was counted as "kalau anggur".
           "kalau", "kalo", "klo", "terus", "trus", "lalu", "kemudian", "juga", "nah", "oke", "ok", "coba", "tolong",
           "mohon", "kak", "kakak", "bang", "eh", "jadi", "sekarang"}
# Where the object phrase ends: "berapa apel di meja", "berapa kursi yang kosong".
STOPS = {"di", "disini", "disitu", "disana", "sini", "situ", "sana", "yang", "yg", "dalam", "pada", "dekat", "ini",
         "itu", "dari", "ke", "untuk", "dan", "atau", "foto", "gambar", "kamera", "depan", "sekarang", "tersebut",
         "saya", "aku", "ku", "kamu", "mu", "apa"}
# A group word asks for every kind in it: "ada berapa buah" (fruit), "berapa kendaraan".
CATEGORIES = {"buah", "buahan", "sayur", "sayuran", "kendaraan", "hewan", "binatang", "makanan", "minuman", "barang",
              "benda", "mainan", "alat", "perabot", "perabotan", "furnitur", "peralatan", "kue", "jajanan", "elektronik"}

HAZARD = ("Anda IRIS, pemandu jalan untuk pengguna tunanetra. Lihat jalur di depan kamera. Sebut rintangan atau bahaya "
          "(tangga, undakan, lubang, genangan, tiang, kendaraan, orang, benda di lantai, pintu kaca) beserta arahnya "
          "(kiri, depan, kanan), lalu katakan apakah jalan lurus tampak aman. 1 sampai 3 kalimat lisan, tanpa jarak meter.")

TRAFFIC = ("Anda IRIS. Lihat lampu lalu lintas atau lampu penyeberangan di foto. Sebut warnanya (merah, kuning, hijau) dan "
           "untuk siapa (pejalan kaki atau kendaraan). Jika tidak terlihat jelas, katakan tidak terlihat jelas. 1 sampai 2 kalimat.")

VLM = ("Anda IRIS, pemandu untuk pengguna tunanetra. Jawab dalam Bahasa Indonesia, 1 sampai 3 kalimat pendek, "
       "hanya tentang yang terlihat di gambar. Garis berwarna dan nomor hanya penanda, BUKAN warna benda. "
       "Jangan menyebut jarak dalam meter.")

LISTING = ("Sebutkan jenis benda yang terlihat jelas di foto, maksimal 6, yang penting bagi pengguna tunanetra "
           "(orang, perabot, barang, kendaraan, rintangan). Balas HANYA JSON list objek "
           '[{"id":"nama Indonesia","en":"english name"}], tanpa dinding, lantai, langit.')


MONEY_LOOK = ("Anda IRIS, membantu pengguna tunanetra. Lihat foto dan nilai BENDA FISIKNYA, bukan tulisannya. Uang kertas "
              "rupiah asli punya gambar wajah pahlawan, motif cetak halus berwarna-warni (garis dan ornamen rumit), lambang "
              "Garuda, atau gambar pemandangan dan tarian di sisi belakang. Kartu, kertas, layar, atau label yang hanya "
              "bertuliskan angka seperti 'Rp 100.000' BUKAN uang walaupun angkanya sama dengan nominal uang. Balas HANYA JSON "
              "{\"benda\": \"uang kertas\" atau \"kartu\" atau \"kertas bertulisan\" atau \"layar\" atau \"label harga\" atau "
              "\"lain\", \"wajah_pahlawan\": true/false, \"motif_cetak_rumit\": true/false, \"nominal\": angka satu lembar tanpa "
              "titik atau 0, \"lembar\": jumlah lembar uang}.")
DENOMINATIONS = {1000: "seribu", 2000: "dua ribu", 5000: "lima ribu", 10000: "sepuluh ribu", 20000: "dua puluh ribu",
                 50000: "lima puluh ribu", 75000: "tujuh puluh lima ribu", 100000: "seratus ribu"}
MEDICINE = ("Baca label obat di gambar persis seperti tertulis, jangan menambah informasi. Balas HANYA JSON: "
            '{"nama": "", "kegunaan": "", "dosis": "", "aturan": "", "kedaluwarsa": "", "peringatan": ""}. '
            "Kosongkan bagian yang tidak tertulis. Jika tidak ada label obat, balas {}.")
MONTHS = {"januari": 1, "februari": 2, "maret": 3, "april": 4, "mei": 5, "juni": 6, "juli": 7, "agustus": 8,
          "september": 9, "oktober": 10, "november": 11, "desember": 12}


def expiry(text):
    """'12 Maret 2028' or '05/2027' -> date (end of month when no day is written), else None."""
    import calendar
    import datetime
    t = text.lower()
    if m := re.search(r"(\d{1,2})\s+([a-z]+)\s+(\d{4})", t):
        if m.group(2) in MONTHS:
            return datetime.date(int(m.group(3)), MONTHS[m.group(2)], int(m.group(1)))
    if m := re.search(r"([a-z]+)\s+(\d{4})", t):
        if m.group(1) in MONTHS:
            year, month = int(m.group(2)), MONTHS[m.group(1)]
            return datetime.date(year, month, calendar.monthrange(year, month)[1])
    if m := re.search(r"(\d{1,2})[/-](\d{4})", t):
        year, month = int(m.group(2)), int(m.group(1))
        if 1 <= month <= 12:
            return datetime.date(year, month, calendar.monthrange(year, month)[1])
    return None


def first_json(text, opener="{"):
    closer = "}" if opener == "{" else "]"
    start = text.find(opener)
    end = text.rfind(closer)
    if start < 0 or end <= start:
        return None
    try:
        return json.loads(text[start:end + 1])
    except json.JSONDecodeError:
        return None


def side(box, width):
    centre = (box[0] + box[2]) / 2 / width
    return "kiri" if centre < .33 else "kanan" if centre > .66 else "depan"


def contained(inner, outer):
    """Share of [inner]'s area that lies inside [outer]."""
    w = min(inner[2], outer[2]) - max(inner[0], outer[0])
    h = min(inner[3], outer[3]) - max(inner[1], outer[1])
    area = (inner[2] - inner[0]) * (inner[3] - inner[1])
    return w * h / area if w > 0 and h > 0 and area > 0 else 0


def iou(a, b):
    w = min(a[2], b[2]) - max(a[0], b[0])
    h = min(a[3], b[3]) - max(a[1], b[1])
    if w <= 0 or h <= 0:
        return 0
    inter = w * h
    return inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter)


def subject(rest):
    """(object phrase, asks for kinds) from the words after "berapa"/"hitung". Fillers are skipped; a classifier
    is skipped when a noun follows ("buah apel" -> apel) and is the object itself when none does ("berapa buah"
    -> buah, the category). "jenis"/"macam" asks for the kinds. At most two words ("kursi merah")."""
    words = [w for w in rest.split() if w]
    kinds = False
    i = 0
    while i < len(words) and words[i] in FILLERS:
        i += 1
    if i < len(words) and words[i] in ("jenis", "macam", "tipe"):
        kinds, i = True, i + 1
        while i < len(words) and words[i] in FILLERS:
            i += 1
    if i < len(words) and words[i] in CLASSIFIERS:
        j = i + 1
        while j < len(words) and words[j] in FILLERS:
            j += 1
        if j < len(words) and words[j] not in STOPS:
            i = j
    phrase = []
    while i < len(words) and len(phrase) < 2 and words[i] not in STOPS and words[i] not in FILLERS:
        phrase.append(words[i])
        i += 1
    return " ".join(phrase), kinds


def route(query):
    """Plan router: a fixed plan for known question shapes, None for the agentic loop."""
    q = " " + re.sub(r"[^a-z0-9 ]", " ", query.lower()) + " "
    q = re.sub(r"\s+", " ", q)
    # "uangnya", "obatnya", "orangnya": the -nya ending hid the word, so "ada berapa uangnya" was
    # counted as an object called "uangnya" instead of being read as money.
    q = re.sub(r"(\w{3,})nya(?= )", r"\1", q)
    if re.search(r" jam berapa | pukul berapa | tanggal berapa | hari apa | hari ini tanggal | sekarang tanggal ", q):
        return [{"action": "CLOCK"}], "waktu"
    if re.search(r" (cuaca|hujan|berita|kurs|harga emas|skor|pertandingan) ", q) and not re.search(r" (foto|kamera|lihat|depan) ", q):
        return [{"action": "OFFLINE"}], "tanpa internet"
    if re.search(r" (uang|rupiah|duit|nominal)(ku|mu)? ", q):
        return [{"action": "READ_MONEY"}], "uang"
    if re.search(r" (obat|dosis|aturan pakai|kedaluwarsa|kadaluarsa|kadaluwarsa|expired|kapsul|tablet|sirup)(ku|mu)? ", q):
        return [{"action": "READ_MEDICINE"}], "obat"
    if re.search(r" lampu lalu lintas | lampu merah | lampu hijau | lampu penyeberangan | (nyebrang|menyeberang|menyebrang|zebra) ", q):
        return [{"action": "TRAFFIC"}], "lampu lalu lintas"
    if re.search(r" lampu (nyala|menyala|hidup|mati|padam) | (terang|gelap|redup|cahaya) ", q):
        return [{"action": "LIGHT"}], "cahaya"
    if re.search(r" (baca|bacakan|tulisan|teks|label|papan|menu|layar|struk|nota|harga) ", q):
        return [{"action": "READ_TEXT", "question": query}], "baca tulisan"
    if re.search(r" (aman|bahaya|berbahaya|halangan|hambatan|rintangan|tangga|lubang|licin|genangan|nabrak|menabrak|jalan lurus|bisa jalan) ", q):
        return [{"action": "HAZARD", "question": query}], "bahaya"
    if m := re.search(r" (?:lebih banyak|mana yang lebih banyak) (\w+) (?:atau|dari|daripada|vs) (\w+) ", q):
        return [{"action": "DETECT", "object": m.group(1)}, {"action": "DETECT", "object": m.group(2)},
                {"action": "COMPARE", "a": m.group(1), "b": m.group(2)}], "bandingkan"
    if m := re.search(r" (?:berapa|hitung|hitungkan) (.*)", q):
        name, kinds = subject(m.group(1))
        if not name:
            # The object comes first: "apelnya ada berapa", "jumlah kursi di sini berapa".
            name, kinds = subject(q[:m.start()])
        if name:
            if kinds or name in CATEGORIES:
                return [{"action": "COUNT_KINDS", "object": name, "kinds": kinds}], "hitung jenis"
            return [{"action": "DETECT", "object": name}, {"action": "COUNT", "object": name}], "hitung"
    if m := re.search(r" (?:jelaskan|deskripsikan|gambarkan) (\w+) (?:yang )?paling (?:besar|dekat) ", q):
        return [{"action": "DETECT", "object": m.group(1)}, {"action": "CROP", "object": m.group(1), "which": "largest"},
                {"action": "VLM", "question": f"Jelaskan {m.group(1)} ini: warna, bentuk, dan apa yang ada di atas atau di dekatnya."}], "jelaskan terbesar"
    # Colour of what is held up (the middle of the photo); "orang di kanan ..." names a place, so the agent goes there.
    if re.search(r" warna ", q) and not re.search(r" (kiri|kanan|paling|atas|bawah|belakang) ", q):
        return [{"action": "COLOR", "question": query}], "warna"
    if m := re.search(r" (?:di mana|dimana|cari|carikan|letak|posisi) (.*)", q):
        name, _ = subject(m.group(1))
        if name and name not in ("apa", "saya", "aku"):
            return [{"action": "FIND", "object": name}], "cari benda"
    # "apakah ada anggur", "ada kucing nggak": is it there and where (went to the 19 s agentic loop before).
    if m := (re.search(r" (?:apakah|apa) (?:ada|terdapat|terlihat|kelihatan) (.*)", q)
             or re.search(r" ada (\w+(?: \w+)?) (?:ga|gak|nggak|enggak|tidak|ngga) ", q)):
        name, _ = subject(m.group(1))
        if name and name not in ("apa", "saya", "aku", "yang"):
            return [{"action": "FIND", "object": name}], "cari benda"
    if re.search(r" (ini apa|apa ini|barang apa|benda apa|makanan apa|minuman apa|merek apa|produk apa|ini barang) ", q):
        return [{"action": "IDENTIFY", "question": query}], "kenali benda"
    if re.search(r" ada apa | apa saja | apa aja | apa sajakah | di sekitar | sekeliling ", q):
        # Gemma on the raw photo with the plain question, as in Edge Gallery and in Gemma4-Visual-Agent:
        # boxes, numbers and format rules made E2B's descriptions worse, not better.
        return [{"action": "LOOK", "question": query}, {"action": "VERIFY"}, {"action": "SAY_LOOK"}], "suasana"
    return None, None


class Agent:
    def __init__(self, image, query, emit, gemma, world, finder, english):
        self.image, self.query, self.emit = image, query, emit
        self.gemma, self.world, self.finder, self.english = gemma, world, finder, english
        self.width, self.height = image.size
        self.found = {}       # Indonesian name -> list of {box, conf, polygon}
        self.crop = None      # (name, box) of the active crop
        self.notes = []       # what each step found, fed back to the planner
        self.step = 0
        self._masks = None
        self.alias = {}       # asked name -> Gemma's own name for it ("ape" -> "apel")

    # ----- tools -----
    def masks(self):
        """FastSAM once per photo; every YOLO box then takes the mask whose box overlaps it most."""
        if self._masks is None:
            started = time.monotonic()
            result = self.finder(self.image, conf=.4, iou=.7, verbose=False)[0]
            boxes = [[float(v) for v in b] for b in result.boxes.xyxy] if result.boxes is not None else []
            polygons = [p.tolist() for p in result.masks.xy] if result.masks is not None else []
            self._masks = list(zip(boxes, polygons))
            self.log("FastSAM-s", "segmentasi semua benda", f"{len(self._masks)} mask", started)
        return self._masks

    def translate(self, names):
        missing = [n for n in names if n not in self.english]
        if missing:
            started = time.monotonic()
            reply = self.gemma("Terjemahkan nama benda ke bahasa Inggris untuk detektor objek. Balas HANYA JSON list string.",
                               "Benda: " + ", ".join(missing), max_tokens=60)
            words = first_json(reply["text"], "[") or []
            for name, word in zip(missing, words):
                if isinstance(word, str) and word.strip():
                    self.english[name] = word.strip().lower()
            self.log("Gemma 4", "terjemahkan untuk YOLO-World", ", ".join(f"{n} → {self.english.get(n, '?')}" for n in missing), started)
        return [self.english.get(n, n) for n in names]

    def detect(self, names, prompts=None):
        prompts = prompts or self.translate(names)
        region = self.crop[1] if self.crop else None
        picture = self.image.crop(tuple(int(v) for v in region)) if region else self.image
        started = time.monotonic()
        self.world.set_classes(prompts)
        result = self.world.predict(picture, conf=.1, verbose=False)[0]
        hits = {}
        for c, s, b in zip(result.boxes.cls, result.boxes.conf, result.boxes.xyxy):
            box = [float(v) for v in b]
            if region:
                box = [box[0] + region[0], box[1] + region[1], box[2] + region[0], box[3] + region[1]]
            hits.setdefault(names[int(c)], []).append({"box": [round(v, 1) for v in box], "conf": round(float(s), 2)})
        # One person found twice (a 0.48 box and two 0.13 boxes on the same man at the edge) made
        # 8 people where there were 6: a box mostly inside a stronger box of the same kind, or the
        # other way round, is the same object.
        for name, items in hits.items():
            kept = []
            for item in sorted(items, key=lambda i: -i["conf"]):
                # 0.7: two different people sitting close overlapped up to 0.56 in this photo; the
                # duplicates overlapped 0.99-1.0.
                if all(max(contained(item["box"], k["box"]), contained(k["box"], item["box"])) < .7 for k in kept):
                    kept.append(item)
            hits[name] = kept
        where = f" di dalam {self.crop[0]}" if self.crop else ""
        self.log("YOLOv8s-WorldV2", f"cari {', '.join(prompts)}{where}",
                 ", ".join(f"{n}: {len(v)}" for n, v in hits.items()) or "0 kotak", started)
        masks = self.masks()
        for name in names:
            items = hits.get(name, [])
            for item in items:
                best = max(masks, key=lambda m: iou(item["box"], m[0]), default=None)
                if best and iou(item["box"], best[0]) > .5:
                    item["polygon"] = best[1]
            self.found[name] = items
        self.show()
        summary = []
        for name in names:
            items = self.found[name]
            if items:
                sides = ", ".join(sorted({side(i["box"], self.width) for i in items}))
                summary.append(f"{name}: {len(items)} ({sides})")
            else:
                # YOLO-World misses things that fill the frame (a building, the road, the sky).
                summary.append(f"{name}: tidak ditemukan detektor (benda besar seperti gedung sering terlewat; "
                               "gunakan VLM untuk melihat langsung)")
        return "; ".join(summary)

    def detect_each(self):
        started = time.monotonic()
        reply = self.gemma(LISTING, "Benda apa saja di foto ini?", self.jpeg(self.image), max_tokens=160)
        listed = [x for x in (first_json(reply["text"], "[") or []) if isinstance(x, dict) and x.get("id")][:6]
        names = [str(x["id"]).lower() for x in listed]
        for x in listed:
            if x.get("en"):
                self.english[str(x["id"]).lower()] = str(x["en"]).lower()
        self.log("Gemma 4", "sebutkan jenis benda (melihat foto)", ", ".join(names) or "tidak ada", started)
        return self.detect(names, [self.english.get(n, n) for n in names]) if names else "tidak ada benda yang disebut"

    def verify(self, described):
        """DETECT_EACH from Gemma's own description, as Gemma4-Visual-Agent does after its VLM step:
        the objects LOOK named are always segmented (text-only call to list them, no second look at
        the photo), so the answer is grounded in boxes and masks instead of stopping at Gemma."""
        started = time.monotonic()
        if getattr(self, "named", None):
            names = [n for n, _ in self.named][:6]
            for name, english in self.named:
                self.english[name] = english
        else:
            # LOOK left out its BENDA line: list them from the description (one more text-only call).
            reply = self.gemma(MENTIONED, described, max_tokens=120)
            listed = [x for x in (first_json(reply["text"], "[") or []) if isinstance(x, dict) and x.get("id")][:6]
            names = list(dict.fromkeys(str(x["id"]).lower().strip() for x in listed))
            for x in listed:
                if x.get("en"):
                    self.english[str(x["id"]).lower().strip()] = str(x["en"]).lower()
            self.log("Gemma 4", "ambil benda yang disebut LOOK (teks saja)", ", ".join(names) or "tidak ada", started)
        if not names:
            return "tidak ada benda untuk diverifikasi"
        return self.detect(names, [self.english.get(n, n) for n in names])

    def gemma_counts(self, names):
        """Gemma counts the same objects on the raw photo. YOLO-World missed a table half hidden by
        people and books (0 meja) that Gemma sees at once; the detector in turn gives exact boxes."""
        started = time.monotonic()
        reply = self.gemma("Hitung benda di foto dengan teliti. Balas HANYA JSON berisi angka untuk setiap benda, "
                           'misalnya {"kursi": 3, "meja": 1}. Tulis 0 jika benda tidak terlihat.',
                           "Ada berapa " + " dan berapa ".join(names) + " di foto ini?", self.jpeg(self.image), max_tokens=60)
        data = {str(k).lower().strip(): v for k, v in (first_json(reply["text"]) or {}).items()}
        counts = {}
        for name in names:
            value = data.get(name, data.get(self.english.get(name, name)))
            if value is None:
                # Gemma names it its own way: "buah apel" for apel, "apel" for a misheard "ape". Take a key that
                # contains the name or is contained in it, or the only key when one object was asked.
                close = [k for k in data if name in k or k in name] or (list(data) if len(names) == 1 and len(data) == 1 else [])
                if close:
                    value = data[close[0]]
                    if close[0] != name:
                        self.alias[name] = close[0]
            counts[name] = int(value) if isinstance(value, (int, float)) or str(value).isdigit() else None
        self.log("Gemma 4", "hitung di foto mentah", ", ".join(f"{n}: {c if c is not None else '?'}" for n, c in counts.items()), started)
        return counts

    def agreed(self, name, counts):
        """(count, sure): detector and Gemma agree -> sure; detector found some -> its count, unsure if Gemma
        differs; detector found none but Gemma sees some -> Gemma's count (hidden or unknown to YOLO-World)."""
        detected, seen = len(self.found.get(name, [])), counts.get(name)
        if seen is None:
            return detected, True
        if detected and seen == detected:
            return detected, True
        if detected:
            # They disagree. Neither is always right: the detector missed a man half hidden at the
            # back (6 of 7), Gemma counting freely said 4 where there were 3. So the disagreement
            # triggers a second detector pass over what is not yet boxed (see audit).
            return self.audit(name, detected, seen), True
        return seen, True

    def audit(self, name, detected, seen):
        """Second detection pass for what the first one missed: everything already boxed is greyed out and
        YOLO-World looks again, so a person half hidden behind others is no longer suppressed by the
        boxes around them. Gemma only triggers this (its count differs); it does not set the number:
        asked how many people were left in a greyed photo with none left, it said 1, then 3. On the four
        test photos this pass found the one missed man (7 of 7) and nothing extra in the other three."""
        started = time.monotonic()
        items = self.found.get(name, [])
        grey = self.image.copy()
        draw = ImageDraw.Draw(grey)
        for item in items:
            draw.rectangle(item["box"], fill=(128, 128, 128))
        self.world.set_classes([self.english.get(name, name)])
        again = self.world.predict(grey, conf=.2, verbose=False)[0]
        extra = []
        for score, box in zip(again.boxes.conf.tolist(), again.boxes.xyxy.tolist()):
            if all(contained(box, item["box"]) < .5 for item in items + extra):
                extra.append({"box": [round(v, 1) for v in box], "conf": round(score, 2)})
        if seen > detected:
            # Never past what Gemma saw: on a fruit bowl the second pass added 2 apples where Gemma saw one more
            # (4 + 2 = 6 for 5). Keep the strongest extra boxes up to the gap.
            extra = sorted(extra, key=lambda e: -e["conf"])[:seen - detected]
        if extra:
            self.found[name] = items + extra
            self.show()
        final = detected + len(extra)
        self.log("YOLOv8s-WorldV2", f"deteksi ulang {name} (yang sudah dihitung diabu-abukan; Gemma melihat {seen})",
                 f"terlewat {len(extra)} → {detected} + {len(extra)} = {final}", started)
        return final

    def count_kinds(self, group, kinds):
        """A group word ("ada berapa buah", "berapa jenis kendaraan"): Gemma lists every kind it sees with its count.
        One Gemma call on the raw photo; YOLO-World has no word for a group ("fruit" is not in its vocabulary)."""
        started = time.monotonic()
        reply = self.gemma("Anda IRIS. Lihat foto. Sebut setiap jenis " + group + " yang terlihat dan hitung dengan teliti. "
                           'Balas HANYA JSON {"nama jenis dalam Bahasa Indonesia": jumlah}, misalnya {"apel": 2, "pisang": 1}. '
                           "Jika tidak ada, balas {}.", f"Ada {group} apa saja dan berapa jumlahnya?", self.jpeg(self.image),
                           max_tokens=80)
        data = first_json(reply["text"]) or {}
        found = [(str(k).lower().strip(), int(v)) for k, v in data.items()
                 if (isinstance(v, (int, float)) or str(v).isdigit()) and int(v) > 0]
        self.log("Gemma 4", f"sebut jenis {group} dan jumlahnya", ", ".join(f"{k}: {v}" for k, v in found) or "tidak ada", started)
        if not found:
            return f"Tidak terlihat {group}."
        say = lambda n: NUMBERS[n] if n < len(NUMBERS) else str(n)
        parts = [f"{say(v)} {k}" for k, v in found]
        listed = parts[0] if len(parts) == 1 else ", ".join(parts[:-1]) + " dan " + parts[-1]
        if kinds:
            return f"Ada {say(len(found))} jenis {group}: {listed}."
        return f"Ada {say(sum(v for _, v in found))} {group}: {listed}."

    def crop_to(self, name, which):
        items = self.found.get(name) or []
        if not items:
            return f"{name} belum terdeteksi, tidak bisa dipotong"
        key = {"left": lambda i: -i["box"][0], "right": lambda i: i["box"][2],
               "center": lambda i: -abs((i["box"][0] + i["box"][2]) / 2 - self.width / 2)}.get(
            which, lambda i: (i["box"][2] - i["box"][0]) * (i["box"][3] - i["box"][1]))
        item = max(items, key=key)
        x1, y1, x2, y2 = item["box"]
        pad = 10
        self.crop = (name, [max(0, x1 - pad), max(0, y1 - pad), min(self.width, x2 + pad), min(self.height, y2 + pad)])
        self.emit({"type": "crop", "box": self.crop[1]})
        result = f"potongan aktif: {name} ({which}, {side(item['box'], self.width)})"
        self.log("Crop", f"potong {name} ({which}) + 10 px", result, time.monotonic())
        return result

    def vlm(self, question, annotated=False):
        started = time.monotonic()
        if annotated:
            picture = self.annotate()
        elif self.crop:
            picture = self.jpeg(self.image.crop(tuple(int(v) for v in self.crop[1])))
        else:
            picture = self.jpeg(self.image)
        facts = self.facts()
        reply = self.gemma(VLM, f"Pertanyaan: {question}\nHasil deteksi: {facts or '(belum ada)'}", picture, max_tokens=160)
        text = reply["text"].strip()
        what = "foto beranotasi" if annotated else (f"potongan {self.crop[0]}" if self.crop else "foto")
        self.log("Gemma 4", f"VLM melihat {what}", text, started)
        return text

    def look(self, question):
        """Gemma 4 sees the raw photo and the user's own question, with no format rules: this is how
        Edge Gallery answered "4 orang, bus listrik biru-putih ..." where the boxed pipeline did not."""
        started = time.monotonic()
        reply = self.gemma(LOOK_NAMED, question, self.jpeg(self.image), max_tokens=170)
        text = re.sub(r"[*#`]", "", reply["text"]).strip()
        # The last line names the objects (Indonesian=English), so VERIFY needs no second Gemma call:
        # extracting them from the description took 7-9 s of text generation on the tablet.
        self.named = []
        if m := re.search(r"(?i)\bBENDA\s*:\s*([^\n]*)", text):
            for pair in m.group(1).split(","):
                if "=" in pair:
                    name, english = (x.strip().lower().strip(".") for x in pair.split("=", 1))
                    if name and english and name not in [n for n, _ in self.named]:
                        self.named.append((name, english))
            text = (text[:m.start()] + text[m.end():]).strip()
        self.log("Gemma 4", "melihat foto mentah (pertanyaan apa adanya)",
                 text + (f" [benda: {', '.join(n for n, _ in self.named)}]" if self.named else ""), started)
        return text

    def read_money(self):
        """Reads banknotes with OCR (RapidOCR here; ML Kit on the phone), at 0, 90 and 270 degrees
        because notes lie at any angle. A note needs three things in its printed text:
        BANK INDONESIA, a real denomination, and print only a real note carries: a serial number
        (3 letters + 6 digits, e.g. KDR285755) or the issuing sentence ("Dengan rahmat Tuhan ...
        Negara Kesatuan Republik Indonesia mengeluarkan rupiah ..."). A sheet with "BANK INDONESIA
        50.000" written on it has the first two only and is refused. Gemma 4 E2B was tried first:
        it misread rotated text ("50") and called the back of a real 50.000 (Tari Legong, no hero
        portrait) "only text". This checks what is printed, not whether a note is genuine."""
        global _OCR
        started = time.monotonic()
        if _OCR is None:
            from rapidocr_onnxruntime import RapidOCR
            _OCR = RapidOCR()
        import numpy as np
        lines = []
        for angle in (0, 90, 270):
            result, _ = _OCR(np.asarray(self.image.rotate(angle, expand=True)))
            lines += [r[1] for r in (result or [])]
        lines = list(dict.fromkeys(lines))
        text = " ".join(lines).upper()
        compact = re.sub(r"[^A-Z0-9]", "", text)
        bank = "BANKINDONESIA" in compact
        values = set()
        for token in re.findall(r"\b\d{1,3}(?:[.,]\d{3})+\b|\b\d{4,6}\b", text):
            value = int(re.sub(r"\D", "", token))
            if value in DENOMINATIONS:
                values.add(value)
        for value, words in DENOMINATIONS.items():
            if re.sub(r"\s", "", words).upper() + "RUPIAH" in compact:
                values.add(value)
        serials = set(re.findall(r"\b([A-Z]{3})\s?(\d{6})\b", text))
        issued = any(phrase in compact for phrase in ("RAHMATTUHAN", "NEGARAKESATUAN", "NEGARAKE", "MENGELUARKANRUP"))
        verdict = ("tidak ada tulisan BANK INDONESIA" if not bank else "tidak ada pecahan rupiah" if not values
                   else "tanpa nomor seri / kalimat penerbitan: hanya tulisan" if not (serials or issued)
                   else f"uang: {sorted(values)}, nomor seri {len(serials)}")
        self.log("RapidOCR (di HP: ML Kit)", "baca tulisan uang di 0/90/270 derajat",
                 " / ".join(lines)[:300] + f" → {verdict}", started)
        if bank and values and not (serials or issued):
            return ("Ini tampaknya bukan uang kertas sungguhan: hanya tulisan angka tanpa nomor seri dan cetakan uang. "
                    "Periksa dengan cara diraba dan diterawang.")
        if not (bank and values):
            return self.gemma_money(lines, compact)
        caution = " Keaslian tidak diperiksa; raba dan terawang untuk memastikan."
        if len(values) == 1:
            value = next(iter(values))
            # Each note prints its serial twice (the same number), so distinct serials count notes.
            count = len(serials)
            if count > 1:
                total = f"{value * count:,}".replace(",", ".")
                return f"Ada {NUMBERS[count]} lembar uang {DENOMINATIONS[value]} rupiah, totalnya {total} rupiah." + caution
            return f"Uang {DENOMINATIONS[value]} rupiah." + caution
        names = [DENOMINATIONS[v] for v in sorted(values, reverse=True)]
        return ("Terlihat uang " + ", ".join(names[:-1]) + f" dan {names[-1]} rupiah. "
                "Hitung per lembar dengan memisahkan uangnya." + caution)

    def gemma_money(self, lines, compact):
        """OCR found too little (angle, fold, distance, blur): Gemma judges the OBJECT in the photo.
        Asked "is this rupiah?" with the OCR text, Gemma said yes to a plain grey card printed "RP 100.000":
        it read the number, not the paper. Now it gets the photo alone and reports what the object is and
        whether it shows a note's printing (a hero's face, fine multicoloured patterns); code accepts money
        only with that printing. A value is stated as "Terlihat" only when OCR also read it."""
        started = time.monotonic()
        reply = self.gemma(MONEY_LOOK, "Benda apa ini? Nilai bendanya, bukan tulisannya.", self.jpeg(self.image), max_tokens=100)
        self.log("Gemma 4", "lihat ciri fisik uang (foto saja) karena OCR kurang", reply["text"].strip(), started)
        data = first_json(reply["text"]) or {}
        thing = str(data.get("benda", "")).lower().strip()
        printed = data.get("wajah_pahlawan") is True or data.get("motif_cetak_rumit") is True
        # A note Gemma calls money but whose face and patterns it cannot make out (a picture of a note on a
        # screen, far away, blurred) is only "sepertinya"; the grey card was called "layar"/"label harga".
        unclear = "uang" in thing and not printed
        if "uang" not in thing:
            shown = thing or "kertas atau benda"
            if any(str(v) in compact for v in DENOMINATIONS) or re.search(r"\bRP\s?\d", " ".join(lines).upper()):
                return (f"Tidak terlihat uang kertas rupiah: yang terlihat hanya {shown} bertuliskan angka, tanpa gambar dan "
                        "cetakan uang. Periksa dengan cara diraba.")
            return "Tidak terlihat uang rupiah di foto. Arahkan uang ke kamera dengan cahaya cukup."
        sheets = min(10, max(1, int(re.sub(r"\D", "", str(data.get("lembar", "1"))) or 1)))
        # The value comes from OCR when it read exactly one denomination as a whole number ("50000", "50.000"):
        # from the photo alone Gemma called a far, blurred 50.000 "5000". Gemma's own value is only "sepertinya".
        read = {int(re.sub(r"\D", "", t)) for t in re.findall(r"(?<!\d)(?:\d{1,3}(?:[.,]\d{3})+|\d{4,6})(?!\d)", " ".join(lines))}
        read = {v for v in read if v in DENOMINATIONS}
        backed = len(read) == 1
        value = next(iter(read)) if backed else int(re.sub(r"\D", "", str(data.get("nominal", ""))) or 0)
        if value not in DENOMINATIONS:
            return "Sepertinya ada uang rupiah, tetapi nominalnya belum terbaca. Ratakan satu lembar menghadap kamera."
        words = DENOMINATIONS[value]
        count = f"{NUMBERS[sheets]} lembar uang {words} rupiah" if sheets > 1 else f"uang {words} rupiah"
        if unclear:
            return (f"Sepertinya {count}, tetapi gambar dan cetakan uangnya tidak terlihat jelas, mungkin hanya gambar "
                    "uang. Pastikan dengan meraba ciri uang atau minta bantuan.")
        if backed:
            return f"Terlihat {count}. Keaslian tidak diperiksa; raba dan terawang untuk memastikan."
        return (f"Sepertinya {count}, tetapi tulisan nominalnya belum terbaca jelas. "
                "Pastikan dengan meraba ciri uang atau minta bantuan.")

    def read_medicine(self):
        """Reads the label of the largest medicine pack (or the whole photo) word for word; the expiry
        date is checked against today here, not by Gemma."""
        import datetime
        self.detect(["obat"], ["medicine box"])
        packs = self.found.get("obat", [])
        region = max(packs, key=lambda p: (p["box"][2] - p["box"][0]) * (p["box"][3] - p["box"][1]))["box"] if packs else None
        picture = self.image.crop(tuple(int(v) for v in region)) if region else self.image
        started = time.monotonic()
        reply = self.gemma(MEDICINE, "Baca label obat ini.", self.jpeg(picture), max_tokens=200)
        label = first_json(reply["text"]) or {}
        self.log("Gemma 4", "baca label obat" + (" (potongan)" if region else " (foto utuh)"), reply["text"].strip(), started)
        field = lambda key: str(label.get(key) or "").strip().rstrip(".")
        if not field("nama"):
            return "Label obat belum terbaca. Dekatkan kemasan ke kamera dan pastikan tulisannya terang."
        parts = []
        date = expiry(field("kedaluwarsa"))
        if date and date < datetime.date.today():
            parts.append(f"Perhatian, obat ini sudah kedaluwarsa sejak {field('kedaluwarsa')}. Jangan diminum")
        parts.append(field("nama"))
        for key, prefix in (("kegunaan", ""), ("dosis", "Dosis: "), ("aturan", ""), ("peringatan", "")):
            if field(key):
                # "Dosis dewasa: ..." already names itself; no second "Dosis:".
                parts.append(("" if field(key).lower().startswith(prefix.lower().strip(": ")) else prefix) + field(key))
        if date and date >= datetime.date.today():
            parts.append(f"Kedaluwarsa {field('kedaluwarsa')}")
        elif field("kedaluwarsa") and not date:
            parts.append(f"Tanggal kedaluwarsa tertulis {field('kedaluwarsa')}")
        parts.append("Pastikan dosis dengan apoteker atau dokter")
        return ". ".join(parts) + "."

    # ----- tools for the common questions of blind users -----
    def ocr(self, picture=None, rotations=(0,)):
        global _OCR
        if _OCR is None:
            from rapidocr_onnxruntime import RapidOCR
            _OCR = RapidOCR()
        import numpy as np
        picture = picture or self.image
        lines = []
        for angle in rotations:
            result, _ = _OCR(np.asarray(picture.rotate(angle, expand=True)))
            lines += [r[1] for r in (result or []) if r[2] > .5]
        return list(dict.fromkeys(line.strip() for line in lines if line.strip()))

    def centre(self, share=.6):
        """The middle of the photo: what the user is pointing the camera at."""
        w, h = self.width * share, self.height * share
        left, top = (self.width - w) / 2, (self.height - h) / 2
        return self.image.crop((int(left), int(top), int(left + w), int(top + h)))

    def clock(self):
        import datetime
        now = datetime.datetime.now()
        days = ["Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu"]
        months = list(MONTHS)
        answer = (f"Sekarang pukul {now.hour:02d}.{now.minute:02d}, hari {days[now.weekday()]}, "
                  f"{now.day} {months[now.month - 1].capitalize()} {now.year}.")
        self.log("Jam perangkat", "baca jam dan tanggal", answer, time.monotonic())
        return answer

    def offline(self):
        self.log("Router", "pertanyaan butuh internet", "IRIS bekerja offline", time.monotonic())
        return ("IRIS bekerja tanpa internet, jadi saya tidak bisa mengetahui cuaca, berita, atau kurs. "
                "Coba tanyakan ke asisten suara HP yang tersambung internet.")

    def light(self):
        """Brightness from the pixels, no model: mean luminance and the brightest blob (a lit lamp)."""
        import numpy as np
        started = time.monotonic()
        grey = np.asarray(self.image.convert("L"), dtype=np.float32)
        mean = float(grey.mean())
        bright = grey > 240
        share = float(bright.mean())
        where = ""
        if share > .003:
            ys, xs = np.nonzero(bright)
            where = side([float(xs.mean())] * 2 + [float(xs.mean())] * 2, self.width)
        level = "gelap" if mean < 50 else "redup" if mean < 100 else "cukup terang" if mean < 170 else "terang"
        self.log("Kecerahan piksel", "hitung terang rata-rata dan titik paling terang",
                 f"rata-rata {mean:.0f}/255, titik sangat terang {share * 100:.1f}% foto", started)
        answer = f"Pencahayaan {level}."
        if where:
            answer += f" Ada sumber cahaya sangat terang di {where}, kemungkinan lampu menyala."
        elif mean < 50:
            answer += " Tidak terlihat lampu yang menyala."
        return answer

    def read_text(self, question):
        """OCR reads the characters, Gemma explains them with the photo in view. Read aloud as is, OCR of a
        real photo was noise ("CICAL TRAILER. ente. hft. iR. Road"); from the text alone Gemma could not tell
        real words from fragments. Every number Gemma says must be in the OCR text, else the cleaned OCR lines
        are read instead (dose, price and date must never be made up)."""
        started = time.monotonic()
        lines = self.ocr(rotations=(0,))
        if len(lines) < 2:
            lines = self.ocr(rotations=(0, 90, 270))
        self.log("RapidOCR (di HP: ML Kit)", "baca semua tulisan", " / ".join(lines)[:300] or "tidak ada tulisan", started)
        if not lines:
            return "Tidak ada tulisan yang terbaca. Dekatkan kamera ke tulisan dan pastikan cahaya cukup."
        read_all = bool(re.search(r"\b(baca|bacakan|tulisannya apa|tulisan apa)\b", question.lower()))
        started = time.monotonic()
        task = ("bacakan tulisan yang jelas dalam kalimat alami: sebut dulu jenisnya (papan, label, kemasan, layar, struk) "
                "lalu isinya." if read_all else "jawab pertanyaan dari tulisan itu dalam 1 sampai 2 kalimat.")
        reply = self.gemma("Anda IRIS, membacakan tulisan untuk pengguna tunanetra. Di bawah ada teks hasil OCR dari foto ini; "
                           "OCR bisa salah baca dan memuat potongan tak bermakna dari latar belakang. Lihat foto, abaikan "
                           "potongan yang tidak bermakna, dan " + task + " Angka, harga, tanggal, dan nama tulis persis seperti "
                           "OCR. Jika tidak ada tulisan yang bermakna, katakan tulisannya tidak terbaca jelas. Tanpa markdown.",
                           f"Pertanyaan: {question}\nTeks OCR:\n" + "\n".join(lines), self.jpeg(self.image), max_tokens=220)
        said = re.sub(r"[*#`]", "", reply["text"]).strip()
        self.log("Gemma 4", "jelaskan tulisan (foto + teks OCR)", said, started)
        digits = re.sub(r"[\s.,:/-]", "", " ".join(lines))
        invented = [n for n in (re.sub(r"[.,:/-]", "", m) for m in re.findall(r"\d+(?:[.,:/-]\d+)*", said)) if n not in digits]
        if said and not invented:
            return said
        self.log("Pengaman angka", f"angka tidak ada di OCR: {', '.join(invented)}", "pakai teks OCR", time.monotonic())
        clean = [line for line in lines if sum(c.isalnum() for c in line) >= 3] or lines
        return "Tulisannya: " + ". ".join(clean) + "."

    def hazard(self, question):
        """Gemma looks for what could trip or hit the user; the detector confirms common obstacles."""
        started = time.monotonic()
        reply = self.gemma(HAZARD, question, self.jpeg(self.image), max_tokens=160)
        said = re.sub(r"[*#`]", "", reply["text"]).strip()
        self.log("Gemma 4", "cari bahaya di jalur jalan (foto mentah)", said, started)
        names = ["tangga", "lubang", "genangan", "tiang", "mobil", "bus", "motor", "orang", "kabel", "tas", "pakaian", "kardus", "sepatu"]
        prompts = ["stairs", "hole", "puddle", "pole", "car", "bus", "motorcycle", "person", "cable", "bag", "clothes", "box", "shoe"]
        self.detect(names, prompts)
        area = self.width * self.height
        size = lambda i: (i["box"][2] - i["box"][0]) * (i["box"][3] - i["box"][1]) / area
        seen = [f"{n} di {side(i['box'], self.width)}" for n in names for i in self.found.get(n, []) if size(i) > .03]
        # Gemma once called the way "aman" with a bus filling the middle of the photo. Something big
        # straight ahead overrides that: a safety answer must not depend on the model's wording.
        blocking = [n for n in names for i in self.found.get(n, []) if side(i["box"], self.width) == "depan" and size(i) > .1]
        # Smaller things lying ahead (bag, clothes, box, shoes, cable) trip a cane user too: Gemma saw
        # "pakaian dan karpet di lantai" on the tablet and still called the way safe.
        floor = [n for n in ("tas", "pakaian", "kardus", "sepatu", "kabel") for i in self.found.get(n, [])
                 if side(i["box"], self.width) == "depan" and size(i) > .02]
        if blocking or floor:
            sentences = [s for s in re.split(r"(?<=[.!?])\s+", said)
                         if not re.search(r"\baman\b|tidak ada (rintangan|halangan|hambatan|bahaya)", s.lower())]
            lead = (f"Hati-hati, ada {blocking[0]} tepat di depan. Jangan jalan lurus. " if blocking
                    else f"Hati-hati, ada {floor[0]} di lantai depan. Langkah pelan dan periksa dengan tongkat. ")
            said = (lead + " ".join(sentences)).strip()
        extra = (" Detektor juga menemukan: " + ", ".join(dict.fromkeys(seen)) + ".") if seen else ""
        return said + extra + " Tetap gunakan tongkat; kamera tidak melihat semua rintangan."

    def traffic(self):
        started = time.monotonic()
        reply = self.gemma(TRAFFIC, "Lampu lalu lintas atau lampu penyeberangan di foto ini sedang warna apa?",
                           self.jpeg(self.image), max_tokens=100)
        said = re.sub(r"[*#`]", "", reply["text"]).strip()
        self.log("Gemma 4", "lihat lampu lalu lintas (foto mentah)", said, started)
        return said + " Jangan menyeberang hanya berdasarkan IRIS: dengarkan kendaraan dan minta bantuan bila ragu."

    def color(self, question):
        started = time.monotonic()
        reply = self.gemma(LOOK + " Sebut warna dengan nama umum (merah, biru tua, krem, dan seterusnya) dan "
                           "polanya bila ada.", question, self.jpeg(self.centre()), max_tokens=100)
        said = re.sub(r"[*#`]", "", reply["text"]).strip()
        self.log("Gemma 4", "lihat warna di tengah foto", said, started)
        return said

    def find(self, name):
        """Where an object is: left/right, up/down, and near/far from how much of the frame it fills."""
        result = self.detect([name])
        items = self.found.get(name) or []
        if not items:
            started = time.monotonic()
            reply = self.gemma(LOOK, f"Apakah ada {name} di foto ini? Jika ada, di bagian mana (kiri, tengah, kanan, "
                               "atas, bawah)?", self.jpeg(self.image), max_tokens=100)
            said = re.sub(r"[*#`]", "", reply["text"]).strip()
            self.log("Gemma 4", f"cari {name} (detektor tidak menemukan)", said, started)
            return said
        best = max(items, key=lambda i: (i["box"][2] - i["box"][0]) * (i["box"][3] - i["box"][1]))
        x1, y1, x2, y2 = best["box"]
        middle = (y1 + y2) / 2 / self.height
        height = "atas" if middle < .33 else "bawah" if middle > .66 else "tengah"
        share = (x2 - x1) * (y2 - y1) / (self.width * self.height)
        near = "sangat dekat" if share > .25 else "dekat" if share > .08 else "agak jauh"
        more = f" Ada {NUMBERS[len(items)] if len(items) < len(NUMBERS) else len(items)} {name}; yang terdekat" if len(items) > 1 else f" {name.capitalize()}"
        return f"{more} ada di {side(best['box'], self.width)}, bagian {height} foto, {near}.".strip()

    def identify(self, question):
        """What the user holds up: OCR of the middle (brand, product name) plus Gemma on the same crop."""
        piece = self.centre(.7)
        started = time.monotonic()
        lines = self.ocr(piece, rotations=(0,))
        self.log("RapidOCR (di HP: ML Kit)", "baca tulisan di tengah foto", " / ".join(lines)[:200] or "tidak ada", started)
        started = time.monotonic()
        hint = ("\nTulisan yang terbaca OCR: " + "; ".join(lines[:12])) if lines else ""
        reply = self.gemma(LOOK + " Sebut benda yang diarahkan ke kamera (bagian tengah) beserta merek atau nama "
                           "produknya bila tertulis, dalam 1 sampai 2 kalimat.", question + hint, self.jpeg(piece), max_tokens=120)
        said = re.sub(r"[*#`]", "", reply["text"]).strip()
        self.log("Gemma 4", "kenali benda di tengah (+ teks OCR)", said, started)
        return said

    # ----- helpers -----
    def facts(self):
        return "; ".join(f"{n} {len(v)} ({', '.join(sorted({side(i['box'], self.width) for i in v}))})"
                         for n, v in self.found.items() if v)

    def items(self):
        out = []
        for name, items in self.found.items():
            for item in items:
                out.append({"label": name, **item})
        for index, item in enumerate(out):
            item["id"] = index + 1
            item["color"] = "#%02x%02x%02x" % PALETTE[index % len(PALETTE)]
        return out

    def show(self):
        self.emit({"type": "masks", "size": [self.width, self.height], "items": self.items()})

    def annotate(self):
        overlay = self.image.copy()
        draw = ImageDraw.Draw(overlay, "RGBA")
        font = ImageFont.load_default(size=max(18, self.width // 40))
        for item in self.items():
            color = PALETTE[(item["id"] - 1) % len(PALETTE)]
            if len(item.get("polygon", [])) >= 3:
                points = [tuple(p) for p in item["polygon"]]
                draw.line(points + [points[0]], fill=color + (255,), width=max(3, self.width // 250))
            else:
                draw.rectangle(item["box"], outline=color + (255,), width=3)
            draw.text((item["box"][0] + 4, item["box"][1] + 2), str(item["id"]), fill=(255, 255, 255, 255), font=font,
                      stroke_width=3, stroke_fill=color + (255,))
        return self.jpeg(overlay)

    @staticmethod
    def jpeg(picture):
        picture = picture.copy()
        picture.thumbnail((768, 768))
        buffer = io.BytesIO()
        picture.save(buffer, "JPEG", quality=85)
        return buffer.getvalue()

    def log(self, actor, action, result, started):
        self.emit({"type": "tool", "step": self.step, "actor": actor, "action": action, "result": result,
                   "ms": int((time.monotonic() - started) * 1000)})

    def run_action(self, action):
        kind = action.get("action")
        if kind == "DETECT":
            name = str(action.get("object", "")).lower().strip()
            if action.get("object_en"):
                self.english.setdefault(name, str(action["object_en"]).lower())
            return self.detect([name])
        if kind == "DETECT_EACH":
            return self.detect_each()
        if kind == "CROP":
            return self.crop_to(str(action.get("object", "")).lower(), action.get("which", "largest"))
        if kind == "VLM":
            return self.vlm(action.get("question") or self.query, action.get("annotated", False))
        simple = {"CLOCK": self.clock, "OFFLINE": self.offline, "LIGHT": self.light, "TRAFFIC": self.traffic}
        if kind in simple:
            return simple[kind]()
        if kind in ("READ_TEXT", "HAZARD", "COLOR", "IDENTIFY"):
            handler = {"READ_TEXT": self.read_text, "HAZARD": self.hazard, "COLOR": self.color, "IDENTIFY": self.identify}[kind]
            return handler(action.get("question") or self.query)
        if kind == "FIND":
            return self.find(str(action.get("object", "")).lower())
        if kind == "LOOK":
            self.looked = self.look(action.get("question") or self.query)
            return self.looked
        if kind == "VERIFY":
            return self.verify(getattr(self, "looked", ""))
        if kind == "SAY_LOOK":
            # The scene answer is Gemma's own description; VERIFY drew and counted what it named.
            return getattr(self, "looked", "")
        if kind == "READ_MONEY":
            return self.read_money()
        if kind == "READ_MEDICINE":
            return self.read_medicine()
        if kind == "COUNT_KINDS":
            return self.count_kinds(action["object"], bool(action.get("kinds")))
        if kind == "COUNT":
            name = action["object"]
            counts = self.gemma_counts([name])
            if name in self.alias and not self.found.get(name):
                # Misheard or unusual word: the detector found nothing for it, so look for Gemma's name instead.
                better = self.alias[name]
                self.detect([better])
                counts[better] = counts[name]
                name = better
            n, sure = self.agreed(name, counts)
            sides = sorted({side(i["box"], self.width) for i in self.found.get(name, [])}, key=["kiri", "depan", "kanan"].index)
            where = (sides[0] if len(sides) == 1 else ", ".join(sides[:-1]) + " dan " + sides[-1]) if sides else ""
            if not n:
                return f"Tidak terlihat {name}."
            amount = ("" if sure else "sekitar ") + (NUMBERS[n] if n < len(NUMBERS) else str(n))
            return f"Ada {amount} {name}" + (f", di {where}." if where else ".")
        if kind == "COMPARE":
            a, b = action["a"], action["b"]
            counts = self.gemma_counts([a, b])
            (na, _), (nb, _) = self.agreed(a, counts), self.agreed(b, counts)
            if na == nb:
                return f"Jumlah {a} dan {b} sama, masing-masing {na}."
            more, less = (a, b) if na > nb else (b, a)
            return f"Lebih banyak {more} ({max(na, nb)}) daripada {less} ({min(na, nb)})."
        return f"aksi tidak dikenal: {kind}"

    # ----- main -----
    def run(self):
        self.begun = time.monotonic()
        plan, name = route(self.query)
        if plan:
            self.emit({"type": "route", "kind": "static", "plan": name, "steps": [a["action"] for a in plan]})
            result = ""
            for action in plan:
                self.step += 1
                self.emit({"type": "decision", "step": self.step, "by": "Router", "action": action})
                result = self.run_action(action)
                self.notes.append(f"{action['action']} → {result}")
            return result

        self.emit({"type": "route", "kind": "agent", "plan": "agentic loop", "steps": []})
        # Step 1 is always Gemma on the raw photo (VLM first, as in Gemma4-Visual-Agent); the planner
        # then only adds tools when that answer is not enough.
        self.step = 1
        first = {"action": "LOOK", "question": self.query}
        self.emit({"type": "decision", "step": 1, "by": "Agen (selalu)", "action": first})
        looked = self.look(self.query)
        self.notes.append(f"LOOK foto mentah -> {looked}")
        # Step 2 is always VERIFY: what LOOK described gets detected and segmented, then Gemma plans.
        self.step = 2
        self.emit({"type": "decision", "step": 2, "by": "Agen (selalu)", "action": {"action": "VERIFY"}})
        self.notes.append(f"VERIFY (deteksi benda dari LOOK) -> {self.verify(looked)}")
        seen = {json.dumps(first, sort_keys=True)}
        begun = self.begun
        while self.step < MAX_STEPS:
            self.step += 1
            if self.step > 3 and time.monotonic() - begun > BUDGET_S:
                # Out of time (target: under 18 s on the tablet, about twice as slow as this laptop). The first
                # planner round always runs: it is what catches LOOK naming a bag the detector did not find. After
                # it, LOOK's own answer (Gemma on the photo) stands: a text-only summary of the notes lost what it
                # saw ("Pakaian yang terdeteksi adalah 3" for "what is the man on the right wearing").
                self.log("Agen", "batas waktu → jawaban LOOK", f"lebih dari {BUDGET_S:.0f} s", time.monotonic())
                return looked
            started = time.monotonic()
            context = (f"Pertanyaan: {self.query}\nPotongan aktif: {self.crop[0] if self.crop else 'tidak ada'}\n"
                       f"Langkah sejauh ini:\n" + ("\n".join(f"{i + 1}. {n}" for i, n in enumerate(self.notes)) or "(belum ada)")
                       + f"\nSisa langkah: {MAX_STEPS - self.step + 1}")
            reply = self.gemma(PLANNER, context, max_tokens=80)
            action = first_json(reply["text"]) or {"action": "DONE", "answer": None}
            key = json.dumps(action, sort_keys=True)
            self.emit({"type": "decision", "step": self.step, "by": "Gemma 4", "action": action,
                       "ms": int((time.monotonic() - started) * 1000)})
            if action.get("action") == "DONE" and not self.notes:
                # Answering before any tool ran is a guess: make it look first.
                self.notes.append("DONE ditolak: belum ada hasil alat; jalankan DETECT atau VLM dulu")
                continue
            if action.get("action") == "DONE":
                return action.get("answer") or looked
            if key in seen:
                # Repeating itself (it asked for the same DETECT three times on a building): look at the
                # photo instead, which answers what the detector cannot.
                self.log("Agen", "aksi berulang → VLM pada foto", "Gemma mengulang aksi yang sama", time.monotonic())
                action = {"action": "VLM", "question": self.query}
                key = json.dumps(action, sort_keys=True)
                if key in seen:
                    break
            seen.add(key)
            result = self.run_action(action)
            if action.get("action") == "VLM" and result:
                # Gemma looked at the photo (or the crop) with the question: that is the answer. Another
                # planner round only rephrased it (+3-4 s).
                return result
            self.notes.append(f"{action.get('action')} {action.get('object') or action.get('question') or ''} → {result}")
        # Out of steps (or Gemma gave no answer): answer from what was gathered, text only.
        started = time.monotonic()
        reply = self.gemma("Anda IRIS. Jawab pertanyaan dalam Bahasa Indonesia, 1 sampai 2 kalimat, HANYA dari hasil "
                           "deteksi di bawah. Benda yang tidak ada di hasil atau 'tidak ditemukan' berarti tidak terlihat; "
                           "jangan menebak.", f"Pertanyaan: {self.query}\nHasil deteksi: {self.facts() or 'tidak ada'}\n"
                           "Langkah:\n" + "\n".join(self.notes), max_tokens=100)
        self.log("Gemma 4", "jawaban akhir dari konteks", reply["text"].strip(), started)
        return reply["text"].strip()


def run_agent(query, image_bytes, emit, gemma, world, finder, english):
    image = Image.open(io.BytesIO(image_bytes)).convert("RGB")
    agent = Agent(image, query, emit, gemma, world, finder, dict(english))
    answer = agent.run()
    answer = re.sub(r"(?m)^\s*\d+[.)]\s*", "", re.sub(r"[*#`]", "", answer))  # "1. ..." lists read as sentences
    emit({"type": "answer", "text": " ".join(line.strip() for line in answer.splitlines() if line.strip())})
