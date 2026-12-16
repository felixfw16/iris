"""Simulation of the IRIS question pipeline: text query + camera image -> detector -> MobileSAM -> Gemma 4.

.tools/sim-venv/Scripts/python.exe demo/deteksi/pipeline_server.py   then open http://localhost:8791

- Detector: YOLOv8s-WorldV2 with a fixed indoor vocabulary, prepared once at start-up, so generic
  questions need no class list. Objects the question names that are not in that vocabulary are added
  for that question only: Gemma translates the name to English and a second YOLO-World instance
  (CLIP text prompt, ~0.3 s) looks for it. YOLOv8n Open Images found only "rumah" in a room photo.
- Class-free mode ("bebas", the default): FastSAM-s, a YOLOv8-seg trained on SA-1B without classes,
  finds every object; boxes that are scenery (floor, wall, ceiling), crumbs, or parts of a kept object
  are dropped, MobileSAM cuts each one out, and Gemma names the numbers itself. YOLO-World with a
  generic prompt ("object") found 0 boxes on every sample photo, so it cannot play this role.
- Segmentor: MobileSAM (NanoSAM is MobileSAM distilled for TensorRT on Jetson; not on a laptop/phone).
- Answer: Gemma 4 E2B through gemma_server.py, given the numbered masks drawn on the photo.
Every stage is timed so the page shows where the time goes.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import base64
import io
import json
import re
import threading
import time
import urllib.request

from PIL import Image, ImageDraw, ImageFont
from ultralytics import SAM, FastSAM, YOLOWorld

from agent import run_agent

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MODELS = ROOT / ".models"
GEMMA = "http://127.0.0.1:8792/generate"
LOCK = threading.Lock()

# Indoor vocabulary: Indonesian name -> English prompt for CLIP. Synonyms map to the same prompt.
INDOOR = {"pintu": "door", "meja": "table", "kursi": "chair", "sepatu": "shoe", "sandal": "sandal", "tas": "bag",
          "botol": "bottle", "gelas": "cup", "cangkir": "cup", "laptop": "laptop", "hp": "phone", "ponsel": "phone",
          "buku": "book", "rak": "shelf", "wastafel": "sink", "kasur": "bed", "tempat tidur": "bed", "bantal": "pillow",
          "lemari": "cabinet", "tempat sampah": "trash can", "kipas angin": "fan", "lampu": "lamp", "monitor": "monitor",
          "karpet": "rug", "pakaian": "clothes", "baju": "clothes", "handuk": "towel", "kotak": "box",
          "kantong plastik": "plastic bag", "kabel": "cable", "ransel": "backpack", "jendela": "window", "tirai": "curtain",
          "cermin": "mirror", "tangga": "stairs", "orang": "person", "rice cooker": "rice cooker", "piring": "plate",
          "mangkuk": "bowl", "keran": "faucet", "rak sepatu": "shoe rack", "televisi": "television", "tv": "television",
          "sofa": "sofa", "kulkas": "refrigerator", "jam dinding": "wall clock", "remote": "remote control",
          # Outdoors and on the street: a car park photo found 0 boxes with the indoor list alone.
          "mobil": "car", "motor": "motorcycle", "sepeda motor": "motorcycle", "sepeda": "bicycle", "bus": "bus",
          "truk": "truck", "lampu lalu lintas": "traffic light", "rambu": "traffic sign", "tiang": "pole",
          "pohon": "tree", "tanaman": "potted plant", "trotoar": "sidewalk", "zebra cross": "crosswalk",
          "bangku": "bench", "anjing": "dog", "kucing": "cat", "payung": "umbrella", "pagar": "fence",
          "gerobak": "cart", "kerucut lalu lintas": "traffic cone", "lubang": "pothole", "genangan": "puddle"}
ENGLISH = list(dict.fromkeys(INDOOR.values()))
# Display name per English prompt (first Indonesian name wins).
DISPLAY = {}
for name, prompt in INDOOR.items():
    DISPLAY.setdefault(prompt, name)
# Longest names first so "rak sepatu" wins over "rak".
KNOWN = sorted(INDOOR, key=len, reverse=True)
STOP = set("""ada apa di ke dari yang ini itu saya aku gue gw depan belakang samping kiri kanan atas bawah
dalam luar sekitar hari gimana bagaimana dong ya sih tolong coba lihat liat cari dimana mana berapa jauh dekat
punya milik sini sana kamar ruang ruangan rumah apakah kah nya lagi sekarang tadi mau ingin bisa kasih tahu
bantu jelaskan sebutkan semua barang benda sesuatu""".split())
NON_VISUAL = ("cuaca", "hujan", "jam berapa", "tanggal", "hari apa", "berita", "suhu", "harga", "kurs")
PALETTE = [(255, 99, 71), (65, 105, 225), (60, 179, 113), (255, 215, 0), (186, 85, 211), (0, 206, 209),
           (255, 140, 0), (220, 20, 60), (124, 252, 0), (255, 105, 180), (70, 130, 180), (210, 105, 30)]

def warm_up():
    """Load and run every model once, so the first question does not pay ~40 s of start-up."""
    from PIL import Image as Blank
    blank = Blank.new("RGB", (640, 480), (128, 128, 128))
    detector.set_classes(ENGLISH)
    detector.predict(blank, verbose=False)
    extra.set_classes(["object"])
    segmentor(blank, bboxes=[[100, 100, 300, 300]], verbose=False)
    finder(blank, verbose=False)


detector = YOLOWorld(str(MODELS / "yolov8s-worldv2.pt"))
extra = YOLOWorld(str(MODELS / "yolov8s-worldv2.pt"))
segmentor = SAM(str(MODELS / "mobile_sam.pt"))
finder = FastSAM(str(MODELS / "FastSAM-s.pt"))


def find_objects(image, limit=10):
    """Class-free detection: FastSAM segments minus scenery (box touching 3+ frame edges, or over 70 % of
    the frame: floor, road, sky, wall), crumbs (under 0.5 %) and parts of an object already kept.
    A part is judged by its MASK, 85 % of its pixels inside a bigger kept mask: judged by boxes, a person
    sitting in front of a shelf or sofa lies inside that box and was dropped. Kept segments are ranked
    by confidence x sqrt(size), not size alone, which filled every slot with lamps, shelves and carpet.
    A 45 % cap dropped the bus itself and kept only its windows and doors.
    Returns (detections, raw segment count)."""
    width, height = image.size
    result = finder(image, conf=.4, iou=.7, verbose=False)[0]
    if result.masks is None:
        return [], 0
    masks = result.masks.data.bool()
    candidates = []
    for index, (score, box) in enumerate(zip(result.boxes.conf, result.boxes.xyxy)):
        box = [round(float(v), 1) for v in box]
        share = (box[2] - box[0]) * (box[3] - box[1]) / (width * height)
        edges = (box[0] < 5) + (box[1] < 5) + (box[2] > width - 5) + (box[3] > height - 5)
        pixels = int(masks[index].sum())
        if .005 <= share <= .7 and edges < 3 and pixels:
            candidates.append((pixels, float(score), share, box, index))
    kept = []
    for pixels, score, share, box, index in sorted(candidates, key=lambda c: -c[0]):
        if all(int((masks[index] & masks[other[4]]).sum()) / pixels < .85 for other in kept):
            kept.append((pixels, score, share, box, index))
    kept.sort(key=lambda c: -c[1] * c[2] ** .5)
    return [{"label": "objek", "source": "FastSAM tanpa kelas", "conf": round(score, 2), "box": box}
            for _, score, _, box, _ in kept[:limit]], len(result.boxes)


NUMBERS = ["nol", "satu", "dua", "tiga", "empat", "lima", "enam", "tujuh", "delapan", "sembilan", "sepuluh"]


def box_area(box):
    return (box[2] - box[0]) * (box[3] - box[1])


def side_of(box, width):
    centre = (box[0] + box[2]) / 2 / width
    return "kiri" if centre < .33 else "kanan" if centre > .66 else "depan"


PERSON = re.compile(r"\b(pria|wanita|orang|perempuan|laki|anak|bapak|ibu|gadis|pemuda|nenek|kakek|bayi|pemain|pelatih)\b")


def contact_sheet(image, detections, tile=256, columns=4):
    """One JPEG of numbered crops (each box padded 15 %), so a small model sees every object on its own.
    Pixels outside the object's MobileSAM mask are greyed out: a plain crop of a sofa showed the woman
    sitting on it, Gemma named it "wanita biru sofa merah", and one person was counted twice."""
    rows = (len(detections) + columns - 1) // columns
    sheet = Image.new("RGB", (tile * min(columns, len(detections)), tile * rows), (40, 40, 40))
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.load_default(size=32)
    width, height = image.size
    for index, detection in enumerate(detections):
        x1, y1, x2, y2 = detection["box"]
        pad_x, pad_y = (x2 - x1) * .15, (y2 - y1) * .15
        area = (max(0, x1 - pad_x), max(0, y1 - pad_y), min(width, x2 + pad_x), min(height, y2 + pad_y))
        crop = image.crop(area)
        polygon = detection.get("polygon", [])
        if len(polygon) >= 3:
            mask = Image.new("L", crop.size, 0)
            ImageDraw.Draw(mask).polygon([(x - area[0], y - area[1]) for x, y in polygon], fill=255)
            crop = Image.composite(crop, Image.new("RGB", crop.size, (128, 128, 128)), mask)
        crop.thumbnail((tile - 8, tile - 8))
        left, top = index % columns * tile, index // columns * tile
        sheet.paste(crop, (left + (tile - crop.width) // 2, top + (tile - crop.height) // 2))
        draw.text((left + 6, top + 4), str(detection["id"]), fill=(255, 255, 255), font=font, stroke_width=4, stroke_fill=(0, 0, 0))
    buffer = io.BytesIO()
    sheet.save(buffer, "JPEG", quality=85)
    return buffer.getvalue()


def parse_names(text, count):
    """Gemma's naming reply, one line per number: '1: mobil putih', and also 'nomor: 1, mobil putih'
    as E2B sometimes copies the template word. Returns {number: name}."""
    names = {}
    for number, name in re.findall(r"(?m)^\D{0,12}?(\d+)[*_]{0,2}\s*[:.),=-]\s*(.+)$", text):
        name = name.strip(" .*").lower()
        if 1 <= int(number) <= count and name and int(number) not in names:
            names[int(number)] = name
    return names


def gemma(system, text, image=None, max_tokens=256):
    payload = {"system": system, "text": text, "max_tokens": max_tokens,
               "image_b64": base64.b64encode(image).decode() if image else None}
    request = urllib.request.Request(GEMMA, json.dumps(payload).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=300) as response:
        return json.loads(response.read())


def route(query):
    """Which path a question takes, and which objects it names (known / new / anchor)."""
    q = " " + re.sub(r"[^a-z0-9 ]", " ", query.lower()) + " "
    # "cuaca hari ini": "ini" alone is not a camera question; an object or "lihat/depan" is.
    if any(word in q for word in NON_VISUAL) and not re.search(r" (depan|lihat|kamera|foto|gambar) ", q) \
            and not any(re.search(rf" {re.escape(label)} ", q) for label in KNOWN):
        return {"path": "teks", "known": [], "new": [], "anchor": None}
    known, rest = [], q
    for label in KNOWN:
        if re.search(rf" {re.escape(label)} ", rest):
            known.append(label)
            rest = re.sub(rf" {re.escape(label)} ", " ", rest)
    new = [w for w in rest.split() if w not in STOP and len(w) > 2 and not w.isdigit()]
    # "di meja", "di atas kasur": that object is where to look, not what to find.
    anchor = next((label for label in known if re.search(rf" (di|di atas|atas|pada) {re.escape(label)} ", q)), None)
    path = "spesifik" if (known and not anchor) or new else ("jangkar" if anchor else "umum")
    return {"path": path, "known": known, "new": new, "anchor": anchor}


def overlap(inner, outer):
    """Share of [inner] box area that lies inside [outer]."""
    x1, y1 = max(inner[0], outer[0]), max(inner[1], outer[1])
    x2, y2 = min(inner[2], outer[2]), min(inner[3], outer[3])
    area = max(0, inner[2] - inner[0]) * max(0, inner[3] - inner[1])
    return max(0, x2 - x1) * max(0, y2 - y1) / area if area else 0


def analyze(query, image_bytes, emit, mode="bebas"):
    """Runs the pipeline and reports every stage through [emit] as it happens, so the page can
    show which model is working right now: {"type": "stage", "id", "state": active|done|skipped}."""
    def begin(stage):
        emit({"type": "stage", "id": stage, "state": "active"})
        return time.monotonic()

    def finish(stage, started, detail):
        # "0 kotak" / "0 objek" / "0 mask": the stage ran but found nothing, shown in amber.
        empty = bool(re.search(r"(^|; | )0 (kotak|objek|mask)", detail))
        emit({"type": "stage", "id": stage, "state": "done", "ms": int((time.monotonic() - started) * 1000),
              "detail": detail, "empty": empty})

    def skip(stage, detail):
        emit({"type": "stage", "id": stage, "state": "skipped", "detail": detail})

    started = begin("router")
    plan = route(query)
    emit({"type": "route", **plan})
    finish("router", started, f"jalur {plan['path']}; dikenal {', '.join(plan['known']) or '-'}; baru {', '.join(plan['new']) or '-'}; jangkar {plan['anchor'] or '-'}")

    if plan["path"] == "teks":
        for stage in ("translate", "detect", "detect_new", "filter", "segment", "annotate", "name"):
            skip(stage, "pertanyaan tanpa kamera")
        started = begin("answer")
        reply = gemma("Anda IRIS, asisten tunanetra yang berjalan offline di HP. Jawab singkat dalam Bahasa Indonesia. "
                      "Anda tidak punya internet, jadi jangan mengarang cuaca, jam, atau berita; katakan terus terang "
                      "dan sarankan cara lain bila perlu.", query)
        finish("answer", started, f"teks saja, backend {reply['backend']}")
        emit({"type": "answer", "text": reply["text"].strip()})
        return

    image = Image.open(io.BytesIO(image_bytes)).convert("RGB")
    width, height = image.size

    english = []
    free = mode == "bebas"
    if free:
        skip("translate", "mode tanpa kelas: Gemma yang menamai benda")
    elif plan["new"]:
        started = begin("translate")
        reply = gemma("Terjemahkan nama benda ke bahasa Inggris untuk detektor objek. Balas HANYA JSON list string "
                      "huruf kecil, satu sampai dua kata per benda.", "Benda: " + ", ".join(plan["new"]), max_tokens=60)
        found = re.search(r"\[.*?\]", reply["text"], re.S)
        english = [w for w in (json.loads(found.group(0)) if found else []) if isinstance(w, str)][:len(plan["new"])]
        finish("translate", started, f"{', '.join(plan['new'])} → {', '.join(english) or '?'}")
    else:
        skip("translate", "semua benda sudah ada di kosakata")

    started = begin("detect")
    if free:
        detections, raw = find_objects(image)
        emit({"type": "boxes", "size": [width, height], "items": detections})
        finish("detect", started, f"tanpa kelas; {raw} segmen → {len(detections)} kotak benda")
        skip("detect_new", "mode tanpa kelas")
    else:
        detections = detect_vocabulary(image, english, plan, emit, begin, finish, skip, started)

    started = begin("filter")
    if free:
        pass  # no labels yet: find_objects already dropped scenery, crumbs and parts
    elif plan["anchor"]:
        anchors = [d for d in detections if d["label"] == plan["anchor"]]
        if anchors:
            base = max(anchors, key=lambda d: d["conf"])["box"]
            detections = [d for d in detections if d["box"] == base or overlap(d["box"], base) > .3]
    elif plan["path"] == "spesifik":
        wanted = set(plan["known"]) | set(plan["new"])
        hits = [d for d in detections if d["label"] in wanted]
        detections = hits or detections  # nothing named was found: still describe the scene
    detections = sorted(detections, key=lambda d: -d["conf"])[:10]
    for index, detection in enumerate(detections):
        detection.update(id=index + 1, color="#%02x%02x%02x" % PALETTE[index % len(PALETTE)])
    emit({"type": "boxes", "size": [width, height], "items": detections, "final": True})
    finish("filter", started, f"{len(detections)} objek dipakai")

    masks = []
    if detections:
        started = begin("segment")
        segmented = segmentor(image, bboxes=[d["box"] for d in detections], verbose=False)[0]
        masks = [] if segmented.masks is None else [polygon.tolist() for polygon in segmented.masks.xy]
        for detection, polygon in zip(detections, masks):
            detection["polygon"] = polygon
        emit({"type": "masks", "size": [width, height], "items": detections})
        finish("segment", started, f"{len(masks)} mask")
    else:
        skip("segment", "tidak ada kotak")

    started = begin("annotate")
    overlay = image.copy()
    draw = ImageDraw.Draw(overlay, "RGBA")
    font = ImageFont.load_default(size=max(18, width // 40))
    facts = []
    for index, detection in enumerate(detections):
        color = PALETTE[index % len(PALETTE)]
        polygon = detection.get("polygon", [])
        # Outline only: a filled mask tinted the objects and Gemma read the tint as their colour
        # (a white car became "biru"). The mask edge still shows Gemma which pixels belong to which number.
        if len(polygon) >= 3:
            points = [tuple(p) for p in polygon]
            draw.line(points + [points[0]], fill=color + (255,), width=max(3, width // 250))
        x1, y1, x2, y2 = detection["box"]
        draw.text((x1 + 4, y1 + 2), str(index + 1), fill=(255, 255, 255, 255), font=font, stroke_width=3, stroke_fill=color + (255,))
        centre = (x1 + x2) / 2 / width
        side = "kiri" if centre < .33 else "kanan" if centre > .66 else "depan"
        share = 100 * (x2 - x1) * (y2 - y1) / (width * height)
        name = "belum bernama" if free else detection["label"]
        facts.append(f"{index + 1}. {name} — {side}, {share:.0f}% layar ({detection['source']}, {detection['conf']})")
    buffer = io.BytesIO()
    overlay.thumbnail((768, 768))
    overlay.save(buffer, "JPEG", quality=85)
    annotated = buffer.getvalue()
    finish("annotate", started, f"{len(facts)} objek bernomor untuk Gemma")

    if free and detections:
        # The detector has no classes, so Gemma names every number first (a short separate call:
        # asking for names and the answer in one reply mixed the two up on E2B).
        # Gemma sees each object as its own numbered crop on one contact sheet: reading small numbers on
        # the full photo, it named a balcony "pria berkacamata" and a wall "jalanan batu".
        started = begin("name")
        reply = gemma("Anda memberi nama benda untuk pengguna tunanetra. Gambar berisi potongan foto bernomor, satu benda "
                      "per kotak, benda yang dimaksud ada di tengah potongan. Untuk setiap nomor tulis satu baris berisi "
                      "nomor, titik dua, lalu nama benda dalam Bahasa Indonesia, 1 sampai 4 kata dengan ciri singkat "
                      "(warna asli, pakaian). Contoh:\n1: pria berjaket krem\n2: pintu kaca\n"
                      "Jangan menulis apa pun selain baris itu.",
                      "Nomor: " + ", ".join(str(d["id"]) for d in detections), contact_sheet(image, detections),
                      max_tokens=24 * len(detections))
        names = parse_names(reply["text"], len(detections))
        for index, detection in enumerate(detections):
            detection["label"] = names.get(detection["id"], "objek")
            facts[index] = facts[index].replace("belum bernama", detection["label"], 1)
        emit({"type": "masks", "size": [width, height], "items": detections})
        finish("name", started, f"{len(names)}/{len(detections)} nomor diberi nama, backend {reply['backend']}")
    else:
        skip("name", "kelas sudah dari detektor" if not free else "tidak ada objek")

    started = begin("answer")
    # A general question lists every person from the detections, left to right, without Gemma: told the
    # exact count and asked to name all of them, E2B still named two of four men. Gemma adds the rest.
    people = []
    for detection in sorted((d for d in detections if PERSON.search(d["label"])), key=lambda d: -box_area(d["box"])):
        # The same person found twice (whole body and torso): count once.
        if all(overlap(detection["box"], other["box"]) < .6 for other in people):
            people.append(detection)
    people.sort(key=lambda d: d["box"][0])
    roll_call = ""
    if people and plan["path"] == "umum":
        count = NUMBERS[len(people)] if len(people) < len(NUMBERS) else str(len(people))
        roll_call = (f"Ada {count} orang" + (", dari kiri: " if len(people) > 1 else ": ")
                     + "; ".join(f"{d['label']} di {side_of(d['box'], width)}" for d in people) + ".")
    rules = ("Daftar orang sudah dibacakan terpisah, jadi JANGAN menyebut orang; jelaskan benda dan suasana lain "
             "dalam 1 sampai 3 kalimat." if roll_call else
             "Jawab dalam 2 sampai 4 kalimat; sebut setiap orang dengan cirinya dan hitung yang sejenis.")
    reply = gemma("Anda IRIS, pemandu untuk pengguna tunanetra. Foto sudah diberi garis tepi bernomor dari detektor. "
                  "Garis berwarna dan nomor hanya penanda dari detektor, BUKAN warna benda; sebut warna asli benda dari fotonya. "
                  "Jawab pertanyaan dalam Bahasa Indonesia berdasarkan foto dan daftar objek. " + rules + " "
                  "Abaikan bangunan, dinding, dan langit kecuali ditanya. "
                  "Sebut arah (kiri, depan, kanan). Jangan menyebut jarak dalam meter karena tidak diukur. "
                  "Jika benda yang ditanya tidak ada di daftar maupun foto, katakan tidak terlihat.",
                  f"Pertanyaan: {query}\nObjek terdeteksi:\n" + ("\n".join(facts) or "(tidak ada)"), annotated,
                  max_tokens=320)
    finish("answer", started, f"foto + {len(facts)} objek" + (f", {len(people)} orang dari daftar" if roll_call else "")
           + f", backend {reply['backend']}")
    emit({"type": "answer", "text": (roll_call + " " + reply["text"].strip()).strip()})


def detect_vocabulary(image, english, plan, emit, begin, finish, skip, started):
    """YOLO-World with the fixed vocabulary, plus the question's new classes when there are any."""
    width, height = image.size
    result = detector.predict(image, conf=.15, verbose=False)[0]
    detections = [{"label": DISPLAY.get(result.names[int(c)], result.names[int(c)]), "source": "YOLO-World ruangan",
                   "conf": round(float(s), 2), "box": [round(float(v), 1) for v in b]}
                  for c, s, b in zip(result.boxes.cls, result.boxes.conf, result.boxes.xyxy)]
    emit({"type": "boxes", "size": [width, height], "items": detections})
    finish("detect", started, f"{len(ENGLISH)} kelas; {len(detections)} kotak"
           + ("" if detections else " — tidak ada kelas yang cocok dengan foto"))

    if english:
        started = begin("detect_new")
        extra.set_classes(english)
        found = extra.predict(image, conf=.1, verbose=False)[0]
        added = [{"label": plan["new"][int(c)] if int(c) < len(plan["new"]) else english[int(c)], "source": "YOLO-World kelas baru",
                  "conf": round(float(s), 2), "box": [round(float(v), 1) for v in b]}
                 for c, s, b in zip(found.boxes.cls, found.boxes.conf, found.boxes.xyxy)]
        detections += added
        emit({"type": "boxes", "size": [width, height], "items": detections})
        finish("detect_new", started, f"prompt {', '.join(english)}: {len(added)} kotak")
    else:
        skip("detect_new", "tidak ada kelas baru")

    return detections


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802 - http.server API
        path = HERE / ("index.html" if self.path in ("/", "/index.html") else self.path.lstrip("/"))
        if self.path == "/terakhir.jpg":
            path = ROOT / "build/deteksi-last.jpg"  # the last uploaded photo, for agent.html
        elif HERE not in path.resolve().parents:
            path = HERE / "-"  # outside demo/deteksi: never served
        if not path.is_file():
            self.send_error(404)
            return
        body = path.read_bytes()
        kind = {".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".jpg": "image/jpeg"}.get(path.suffix, "application/octet-stream")
        self.send_response(200)
        self.send_header("Content-Type", kind + "; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):  # noqa: N802
        """Streams one JSON event per line while the pipeline runs (newline-delimited JSON)."""
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

        def emit(event):
            self.wfile.write((json.dumps(event) + "\n").encode())
            self.wfile.flush()

        started = time.monotonic()
        if body.get("image_b64"):
            # Keep the last photo so a result seen on the page can be reproduced from the command line.
            (ROOT / "build").mkdir(exist_ok=True)
            (ROOT / "build/deteksi-last.jpg").write_bytes(base64.b64decode(body["image_b64"]))
        try:
            with LOCK:
                if self.path == "/agent":
                    # Agentic loop (agent.py): YOLO-World + FastSAM tools, Gemma decides each step.
                    run_agent(body.get("query", ""), base64.b64decode(body.get("image_b64", "") or b""), emit,
                              gemma, extra, finder, INDOOR)
                    emit({"type": "done", "total_ms": int((time.monotonic() - started) * 1000)})
                    return
                emit({"type": "stage", "id": "input", "state": "done", "ms": 0,
                      "detail": "foto dan pertanyaan diterima server" if body.get("image_b64") else "pertanyaan diterima (tanpa foto)"})
                analyze(body.get("query", ""), base64.b64decode(body.get("image_b64", "") or b""), emit,
                        body.get("mode", "bebas"))
            emit({"type": "done", "total_ms": int((time.monotonic() - started) * 1000)})
        except Exception as error:  # noqa: BLE001 - shown on the page
            emit({"type": "error", "message": f"{type(error).__name__}: {error}"})

    def log_message(self, *_):
        pass


if __name__ == "__main__":
    warmed = time.monotonic()
    warm_up()
    print(f"Model siap ({time.monotonic() - warmed:.1f} s). Simulasi deteksi siap di http://localhost:8791", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 8791), Handler).serve_forever()
