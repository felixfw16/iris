package id.sahabatnetra.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * IRIS agent on the phone: the same router, tools and rules as demo/deteksi/agent.py (tested there with 32
 * cases), with YOLO-World (agent_world.onnx, class text embeddings as input), ML Kit OCR and Gemma 4.
 *
 * Known question shapes get a fixed plan (time, money, medicine, reading, light, hazard, traffic light,
 * colour, find, identify, count, compare, scene). Anything else runs the loop: LOOK (Gemma on the raw photo)
 * -> VERIFY (detect what it named) -> Gemma plans DETECT / CROP / VLM / DONE, at most [MAX_STEPS] steps.
 * Safety and numbers are decided in code, not by Gemma: banknote evidence, expiry dates, obstacles ahead,
 * counts (detector, plus a second pass over the greyed photo when Gemma's own count differs).
 */
class IrisAgent(
    private val models: ModelFiles,
    private val gemma: GemmaService,
    /** ML Kit text lines of [Bitmap] read at a rotation in degrees. */
    private val ocr: (Bitmap, Int) -> List<String>,
) : AutoCloseable {
    class Step(val who: String, val what: String, val result: String, val ms: Long)
    class Result(val answer: String, val route: String, val steps: List<Step>, val totalMs: Long) {
        fun timings() = "rute $route · " + steps.joinToString(" · ") { "${it.who} ${"%.1f".format(it.ms / 1000.0)} s" } +
            " · total ${"%.1f".format(totalMs / 1000.0)} s"
    }
    private class Hit(val box: RectF, val score: Float)

    companion object {
        const val MAX_STEPS = 5
        private const val SLOTS = 8
        private const val DIM = 512
        private val NUMBERS = listOf("tidak ada", "satu", "dua", "tiga", "empat", "lima", "enam", "tujuh", "delapan", "sembilan", "sepuluh")
        private const val MONEY_LOOK = "Anda IRIS, membantu pengguna tunanetra. Lihat foto dan nilai BENDA FISIKNYA, bukan tulisannya. " +
            "Uang kertas rupiah asli punya gambar wajah pahlawan, motif cetak halus berwarna-warni (garis dan ornamen rumit), lambang " +
            "Garuda, atau gambar pemandangan dan tarian di sisi belakang. Kartu, kertas, layar, atau label yang hanya bertuliskan angka " +
            "seperti 'Rp 100.000' BUKAN uang walaupun angkanya sama dengan nominal uang. Balas HANYA JSON {\"benda\": \"uang kertas\" " +
            "atau \"kartu\" atau \"kertas bertulisan\" atau \"layar\" atau \"label harga\" atau \"lain\", \"wajah_pahlawan\": true/false, " +
            "\"motif_cetak_rumit\": true/false, \"nominal\": angka satu lembar tanpa titik atau 0, \"lembar\": jumlah lembar uang}."
        private val DENOMINATIONS = linkedMapOf(1000 to "seribu", 2000 to "dua ribu", 5000 to "lima ribu", 10000 to "sepuluh ribu",
            20000 to "dua puluh ribu", 50000 to "lima puluh ribu", 75000 to "tujuh puluh lima ribu", 100000 to "seratus ribu")
        private val MONTHS = listOf("januari", "februari", "maret", "april", "mei", "juni", "juli", "agustus", "september",
            "oktober", "november", "desember")
        /** Indonesian -> English names known without asking Gemma (same list as the simulation). */
        private val ENGLISH = mapOf("pintu" to "door", "meja" to "table", "kursi" to "chair", "sepatu" to "shoe", "sandal" to "sandal",
            "tas" to "bag", "botol" to "bottle", "gelas" to "cup", "cangkir" to "cup", "laptop" to "laptop", "hp" to "phone",
            "ponsel" to "phone", "buku" to "book", "rak" to "shelf", "wastafel" to "sink", "kasur" to "bed", "bantal" to "pillow",
            "lemari" to "cabinet", "tempat sampah" to "trash can", "kipas" to "fan", "lampu" to "lamp", "monitor" to "monitor",
            "karpet" to "rug", "baju" to "clothes", "handuk" to "towel", "kotak" to "box", "kabel" to "cable", "ransel" to "backpack",
            "jendela" to "window", "tirai" to "curtain", "cermin" to "mirror", "tangga" to "stairs", "orang" to "person",
            "pria" to "man", "wanita" to "woman", "anak" to "child", "piring" to "plate", "mangkuk" to "bowl", "keran" to "faucet",
            "televisi" to "television", "tv" to "television", "sofa" to "sofa", "kulkas" to "refrigerator", "jam" to "wall clock",
            "remote" to "remote control", "mobil" to "car", "motor" to "motorcycle", "sepeda" to "bicycle", "bus" to "bus",
            "truk" to "truck", "tiang" to "pole", "pohon" to "tree", "tanaman" to "potted plant", "bangku" to "bench",
            "anjing" to "dog", "kucing" to "cat", "payung" to "umbrella", "pagar" to "fence", "lubang" to "hole",
            "genangan" to "puddle", "uang" to "banknote", "obat" to "medicine box", "dompet" to "wallet", "kunci" to "key",
            "kacamata" to "glasses", "sendok" to "spoon", "garpu" to "fork", "pisau" to "knife", "charger" to "charger",
            "jaket" to "jacket", "gedung" to "building", "dinding" to "wall", "lantai" to "floor", "jalan" to "road")
        private val PERSON = Regex("\\b(orang|pria|wanita|perempuan|laki|anak|bapak|ibu|gadis|pemuda|nenek|kakek|bayi)\\b")

        private const val LOOK = "Anda IRIS, pemandu untuk pengguna tunanetra. Jawab pertanyaan tentang foto dalam Bahasa Indonesia yang " +
            "jelas dan alami, sebagai kalimat lisan tanpa daftar bernomor atau format markdown."
        /** The loop's first look also names the objects on a last line, so VERIFY needs no extra Gemma call. */
        private const val LOOK_NAMED = "Anda IRIS, pemandu untuk pengguna tunanetra. Jawab pertanyaan tentang foto dalam Bahasa Indonesia " +
            "yang jelas dan alami, 1 sampai 3 kalimat lisan, tanpa daftar bernomor atau format markdown. Lalu tulis satu baris terakhir " +
            "'BENDA: ' berisi benda fisik yang Anda sebut, maksimal 6, format nama Indonesia=nama Inggris dipisah koma, misalnya " +
            "'BENDA: meja=table, kursi=chair, orang=person'. Pria, wanita, dan anak ditulis orang=person. Dinding, lantai, langit, " +
            "jalan, pakaian, dan bagian tubuh tidak ditulis."
        /** No second planner round after this: the answer comes from what was gathered (target: under 18 s). */
        private const val BUDGET_MS = 12_000L
        // Words between "berapa" and the object: classifiers ("berapa buah apel", "berapa ekor kucing") and fillers.
        // "ada berapa buah apel" was counted as "buah" (fruit) instead of apples.
        private val CLASSIFIERS = setOf("buah", "ekor", "biji", "butir", "helai", "lembar", "batang", "potong", "unit", "bungkus",
            "pasang", "set", "porsi", "keping", "pucuk", "bidang", "tangkai")
        private val FILLERS = setOf("banyak", "jumlah", "jumlahnya", "total", "totalnya", "sih", "ya", "kah", "dong", "nih", "deh", "kok",
            "ada", "saja", "aja", "semua", "semuanya", "sebenarnya", "kira", "kirakira", "sekiranya", "sebetulnya", "yg",
            // Spoken lead-ins: "kalau anggur ada berapa" was counted as "kalau anggur".
            "kalau", "kalo", "klo", "terus", "trus", "lalu", "kemudian", "juga", "nah", "oke", "ok", "coba", "tolong", "mohon",
            "kak", "kakak", "bang", "eh", "jadi", "sekarang")
        /** Where the object phrase ends: "berapa apel di meja", "berapa kursi yang kosong". */
        private val STOPS = setOf("di", "disini", "disitu", "disana", "sini", "situ", "sana", "yang", "yg", "dalam", "pada", "dekat",
            "ini", "itu", "dari", "ke", "untuk", "dan", "atau", "foto", "gambar", "kamera", "depan", "sekarang", "tersebut", "saya",
            "aku", "ku", "kamu", "mu", "apa")
        /** A group word asks for every kind in it: "ada berapa buah" (fruit), "berapa kendaraan". */
        private val CATEGORIES = setOf("buah", "buahan", "sayur", "sayuran", "kendaraan", "hewan", "binatang", "makanan", "minuman",
            "barang", "benda", "mainan", "alat", "perabot", "perabotan", "furnitur", "peralatan", "kue", "jajanan", "elektronik")
        private val BENDA = Regex("(?i)\\bBENDA\\s*:\\s*([^\\n]*)")

        /**
         * (object phrase, asks for kinds) from the words after "berapa"/"hitung"/"di mana". Fillers are skipped; a
         * classifier is skipped when a noun follows ("buah apel" -> apel) and is the object itself when none does
         * ("berapa buah" -> buah, the category). "jenis"/"macam" asks for the kinds. At most two words.
         */
        fun subject(rest: String): Pair<String, Boolean> {
            val words = rest.split(" ").filter { it.isNotBlank() }
            var kinds = false
            var i = 0
            while (i < words.size && words[i] in FILLERS) i++
            if (i < words.size && words[i] in setOf("jenis", "macam", "tipe")) {
                kinds = true; i++
                while (i < words.size && words[i] in FILLERS) i++
            }
            if (i < words.size && words[i] in CLASSIFIERS) {
                var j = i + 1
                while (j < words.size && words[j] in FILLERS) j++
                if (j < words.size && words[j] !in STOPS) i = j
            }
            val phrase = ArrayList<String>()
            while (i < words.size && phrase.size < 2 && words[i] !in STOPS && words[i] !in FILLERS) { phrase += words[i]; i++ }
            return phrase.joinToString(" ") to kinds
        }
        private const val VLM = "Anda IRIS, pemandu untuk pengguna tunanetra. Jawab dalam Bahasa Indonesia, 1 sampai 3 kalimat pendek, " +
            "hanya tentang yang terlihat di gambar. Jangan menyebut jarak dalam meter."
        private const val MENTIONED = "Dari kalimat berikut, sebutkan jenis benda fisik yang disebut, maksimal 6, satu kali per jenis. " +
            "Pria, wanita, anak, atau orang ditulis sebagai {\"id\":\"orang\",\"en\":\"person\"}. Pakaian, bagian tubuh, dinding, lantai, " +
            "langit, dan jalan tidak dihitung. Balas HANYA JSON list [{\"id\":\"nama Indonesia\",\"en\":\"english name\"}]."
        private const val MEDICINE = "Baca label obat di gambar persis seperti tertulis, jangan menambah informasi. Balas HANYA JSON: " +
            "{\"nama\": \"\", \"kegunaan\": \"\", \"dosis\": \"\", \"aturan\": \"\", \"kedaluwarsa\": \"\", \"peringatan\": \"\"}. " +
            "Kosongkan bagian yang tidak tertulis. Jika tidak ada label obat, balas {}."
        private const val HAZARD = "Anda IRIS, pemandu jalan untuk pengguna tunanetra. Lihat jalur di depan kamera. Sebut rintangan atau " +
            "bahaya (tangga, undakan, lubang, genangan, tiang, kendaraan, orang, benda di lantai, pintu kaca) beserta arahnya (kiri, " +
            "depan, kanan), lalu katakan apakah jalan lurus tampak aman. 1 sampai 3 kalimat lisan, tanpa jarak meter."
        private const val TRAFFIC = "Anda IRIS. Lihat lampu lalu lintas atau lampu penyeberangan di foto. Sebut warnanya (merah, kuning, " +
            "hijau) dan untuk siapa (pejalan kaki atau kendaraan). Jika tidak terlihat jelas, katakan tidak terlihat jelas. 1 sampai 2 kalimat."
        private val PLANNER = """Anda otak IRIS, asisten kamera untuk pengguna tunanetra. Anda TIDAK melihat foto; Anda memilih alat.
Balas HANYA satu objek JSON, tanpa teks lain. Aksi:
{"action":"DETECT","object":"gelas","object_en":"glass"}  cari satu jenis benda (di potongan aktif bila ada)
{"action":"CROP","object":"meja","which":"largest"}  potong benda terdeteksi (largest, left, right, center)
{"action":"VLM","question":"apa warna gelas itu?"}  lihat foto atau potongan aktif untuk detail
{"action":"DONE","answer":"jawaban singkat Bahasa Indonesia"}  selesai
Langkah 1 selalu LOOK (Gemma melihat foto mentah). Langkah 2 selalu VERIFY (benda yang disebut LOOK sudah dideteksi).
Aturan: jika LOOK sudah menjawab, DONE dengan jawaban itu. DETECT/CROP hanya untuk hitungan pasti, posisi pasti, atau detail kecil.
Jika jumlah atau arah dari VERIFY berbeda dengan LOOK, pakai VERIFY. Jika detektor tidak menemukan benda besar (gedung, jalan),
percayai LOOK. Jangan ulangi aksi yang sama; jangan sebut jarak meter.
Contoh. Pertanyaan: orang paling kanan pakai baju apa? Langkah: LOOK -> ada tiga orang -> {"action":"DETECT","object":"orang","object_en":"person"}
Langkah: ..., DETECT orang -> orang: 3 (kiri, kanan) -> {"action":"CROP","object":"orang","which":"right"}
Langkah: ..., CROP -> potongan aktif: orang -> {"action":"VLM","question":"orang ini memakai baju apa dan warnanya apa?"}
Langkah: ..., VLM -> kemeja biru -> {"action":"DONE","answer":"Orang paling kanan memakai kemeja biru."}"""

        fun firstJson(text: String, opener: Char = '{'): Any? {
            val closer = if (opener == '{') '}' else ']'
            val start = text.indexOf(opener); val end = text.lastIndexOf(closer)
            if (start < 0 || end <= start) return null
            return runCatching { if (opener == '{') JSONObject(text.substring(start, end + 1)) else JSONArray(text.substring(start, end + 1)) }.getOrNull()
        }

        fun contained(inner: RectF, outer: RectF): Float {
            val w = min(inner.right, outer.right) - max(inner.left, outer.left)
            val h = min(inner.bottom, outer.bottom) - max(inner.top, outer.top)
            val area = inner.width() * inner.height()
            return if (w > 0 && h > 0 && area > 0) w * h / area else 0f
        }

        fun side(box: RectF, width: Int): String {
            val c = box.centerX() / width
            return if (c < .33f) "kiri" else if (c > .66f) "kanan" else "depan"
        }

        fun number(n: Int) = NUMBERS.getOrElse(n) { "$n" }

        /** '12 Maret 2028', 'Maret 2028' or '05/2027' -> the date (end of month when no day), else null. */
        fun expiry(text: String): LocalDate? {
            val t = text.lowercase()
            Regex("(\\d{1,2})\\s+([a-z]+)\\s+(\\d{4})").find(t)?.let { m ->
                val month = MONTHS.indexOf(m.groupValues[2])
                if (month >= 0) return runCatching { LocalDate.of(m.groupValues[3].toInt(), month + 1, m.groupValues[1].toInt()) }.getOrNull()
            }
            Regex("([a-z]+)\\s+(\\d{4})").find(t)?.let { m ->
                val month = MONTHS.indexOf(m.groupValues[1])
                if (month >= 0) return YearMonth.of(m.groupValues[2].toInt(), month + 1).atEndOfMonth()
            }
            Regex("(\\d{1,2})[/-](\\d{4})").find(t)?.let { m ->
                val month = m.groupValues[1].toInt()
                if (month in 1..12) return YearMonth.of(m.groupValues[2].toInt(), month).atEndOfMonth()
            }
            return null
        }

        /** Router: (plan name, fixed plan) for known question shapes; null for the agentic loop. */
        fun route(query: String): Pair<String, List<JSONObject>>? {
            var q = " " + query.lowercase().replace(Regex("[^a-z0-9 ]"), " ") + " "
            q = q.replace(Regex("\\s+"), " ").replace(Regex("(\\w{3,})nya(?= )"), "$1")
            fun a(action: String, vararg pairs: Pair<String, String>) = JSONObject().put("action", action).also { o -> pairs.forEach { o.put(it.first, it.second) } }
            fun has(pattern: String) = Regex(pattern).containsMatchIn(q)
            if (has(" jam berapa | pukul berapa | tanggal berapa | hari apa | hari ini tanggal | sekarang tanggal ")) return "waktu" to listOf(a("CLOCK"))
            if (has(" (cuaca|hujan|berita|kurs|harga emas|skor|pertandingan) ") && !has(" (foto|kamera|lihat|depan) ")) return "tanpa internet" to listOf(a("OFFLINE"))
            if (has(" (uang|rupiah|duit|nominal)(ku|mu)? ")) return "uang" to listOf(a("READ_MONEY"))
            if (has(" (obat|dosis|aturan pakai|kedaluwarsa|kadaluarsa|kadaluwarsa|expired|kapsul|tablet|sirup)(ku|mu)? ")) return "obat" to listOf(a("READ_MEDICINE"))
            if (has(" lampu lalu lintas | lampu merah | lampu hijau | lampu penyeberangan | (nyebrang|menyeberang|menyebrang|zebra) ")) return "lampu lalu lintas" to listOf(a("TRAFFIC"))
            if (has(" lampu (nyala|menyala|hidup|mati|padam) | (terang|gelap|redup|cahaya) ")) return "cahaya" to listOf(a("LIGHT"))
            if (has(" (baca|bacakan|tulisan|teks|label|papan|menu|layar|struk|nota|harga) ")) return "baca tulisan" to listOf(a("READ_TEXT", "question" to query))
            if (has(" (aman|bahaya|berbahaya|halangan|hambatan|rintangan|tangga|lubang|licin|genangan|nabrak|menabrak|jalan lurus|bisa jalan) ")) return "bahaya" to listOf(a("HAZARD", "question" to query))
            Regex(" (?:lebih banyak|mana yang lebih banyak) (\\w+) (?:atau|dari|daripada|vs) (\\w+) ").find(q)?.let { m ->
                val (x, y) = m.destructured
                return "bandingkan" to listOf(a("DETECT", "object" to x), a("DETECT", "object" to y), a("COMPARE", "a" to x, "b" to y))
            }
            Regex(" (?:berapa|hitung|hitungkan) (.*)").find(q)?.let { m ->
                // The object may come first: "apelnya ada berapa", "jumlah kursi di sini berapa".
                val (x, kinds) = subject(m.groupValues[1]).takeIf { it.first.isNotEmpty() } ?: subject(q.substring(0, m.range.first))
                if (x.isNotEmpty()) {
                    if (kinds || x in CATEGORIES) return "hitung jenis" to listOf(a("COUNT_KINDS", "object" to x, "kinds" to kinds.toString()))
                    return "hitung" to listOf(a("DETECT", "object" to x), a("COUNT", "object" to x))
                }
            }
            if (has(" warna ") && !has(" (kiri|kanan|paling|atas|bawah|belakang) ")) return "warna" to listOf(a("COLOR", "question" to query))
            Regex(" (?:di mana|dimana|cari|carikan|letak|posisi) (.*)").find(q)?.let { m ->
                // Fillers and "saya" are not objects ("cari ... ya" was searched as "yes").
                val x = subject(m.groupValues[1]).first
                if (x.isNotEmpty()) return "cari benda" to listOf(a("FIND", "object" to x))
            }
            // "apakah ada anggur", "ada kucing nggak": is it there and where (went to the 19 s agentic loop before).
            (Regex(" (?:apakah|apa) (?:ada|terdapat|terlihat|kelihatan) (.*)").find(q)
                ?: Regex(" ada (\\w+(?: \\w+)?) (?:ga|gak|nggak|enggak|tidak|ngga) ").find(q))?.let { m ->
                val x = subject(m.groupValues[1]).first
                if (x.isNotEmpty() && x !in setOf("yang")) return "cari benda" to listOf(a("FIND", "object" to x))
            }
            if (has(" (ini apa|apa ini|barang apa|benda apa|makanan apa|minuman apa|merek apa|produk apa|ini barang) ")) return "kenali benda" to listOf(a("IDENTIFY", "question" to query))
            if (has(" ada apa | apa saja | apa aja | apa sajakah | di sekitar | sekeliling ")) return "suasana" to listOf(a("LOOK", "question" to query), a("VERIFY"), a("SAY_LOOK"))
            return null
        }
    }

    // ----- models -----
    private val runtime = OrtEnvironment.getEnvironment()
    private var world: OrtSession? = null
    private val input = VisionInput()
    private val vocabulary: List<String> by lazy {
        JSONArray(models.file("agentVocabNames").readText()).let { array -> List(array.length()) { array.getString(it) } }
    }
    private val embeddings: FloatArray by lazy {
        val bytes = models.file("agentVocab").readBytes()
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        FloatArray(shorts.remaining()) { half(shorts.get(it)) }
    }

    @Synchronized private fun session(): OrtSession = world ?: OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(4)
        runtime.createSession(models.file("agentWorld").absolutePath, options).also { world = it }
    }

    private fun half(bits: Short): Float {
        val h = bits.toInt() and 0xffff
        val sign = h shr 15; val exponent = (h shr 10) and 0x1f; val mantissa = h and 0x3ff
        val value = when (exponent) {
            0 -> mantissa / 1024f * Math.pow(2.0, -14.0).toFloat()
            31 -> if (mantissa == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> (1 + mantissa / 1024f) * Math.pow(2.0, (exponent - 15).toDouble()).toFloat()
        }
        return if (sign == 1) -value else value
    }

    fun prepare() { session(); vocabulary.size; embeddings.size }

    // ----- per-question state -----
    private lateinit var image: Bitmap
    private lateinit var query: String
    private lateinit var isCurrent: () -> Boolean
    private lateinit var onStep: (Step) -> Unit
    private val english = HashMap<String, String>()
    private val found = LinkedHashMap<String, MutableList<Hit>>()
    private var cropBox: RectF? = null
    private var cropName = ""
    private var looked = ""
    /** Objects LOOK named on its BENDA line (Indonesian to English); VERIFY detects these. */
    private val named = LinkedHashMap<String, String>()
    /** Asked name -> Gemma's own name for it ("ape" -> "apel"). */
    private val alias = HashMap<String, String>()
    private var begun = 0L
    private val notes = ArrayList<String>()
    private val steps = ArrayList<Step>()

    @Synchronized fun run(photo: Bitmap, question: String, step: (Step) -> Unit, current: () -> Boolean): Result {
        image = photo; query = question; isCurrent = current; onStep = step
        english.clear(); english.putAll(ENGLISH); found.clear(); cropBox = null; looked = ""; notes.clear(); steps.clear()
        named.clear(); alias.clear()
        val started = System.currentTimeMillis()
        begun = started
        val routed = route(question)
        val answer = if (routed != null) {
            var result = ""
            for (action in routed.second) { check(isCurrent()) { "Permintaan dibatalkan." }; result = act(action) }
            result
        } else loop()
        val clean = answer.replace(Regex("[*#`]"), "").replace(Regex("(?m)^\\s*\\d+[.)]\\s*"), "")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        val total = System.currentTimeMillis() - started
        android.util.Log.i("IRIS", "Agent ${routed?.first ?: "agentic loop"} ${total}ms: ${steps.joinToString(" | ") { "${it.who}:${it.what}=${it.ms}ms [${it.result.take(160)}]" }} -> $clean")
        return Result(clean, routed?.first ?: "agen", steps.toList(), total)
    }

    private fun log(who: String, what: String, result: String, started: Long) {
        val s = Step(who, what, result, System.currentTimeMillis() - started)
        steps += s; onStep(s)
    }

    private fun jpeg(bitmap: Bitmap, limit: Int = 768): ByteArray {
        val scale = min(1f, limit.toFloat() / max(bitmap.width, bitmap.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true) else bitmap
        return ByteArrayOutputStream().use { out -> small.compress(Bitmap.CompressFormat.JPEG, 85, out); if (small !== bitmap) small.recycle(); out.toByteArray() }
    }

    private fun see(instruction: String, picture: Bitmap, text: String, tokens: Int) =
        gemma.look(instruction, jpeg(picture), text, tokens, isCurrent).replace(Regex("[*#`]"), "").trim()

    private fun think(instruction: String, text: String, tokens: Int) =
        gemma.ask(instruction, text, tokens, isCurrent).replace(Regex("[*#`]"), "").trim()

    private fun crop(box: RectF): Bitmap {
        val l = box.left.toInt().coerceIn(0, image.width - 1); val t = box.top.toInt().coerceIn(0, image.height - 1)
        val r = box.right.toInt().coerceIn(l + 1, image.width); val b = box.bottom.toInt().coerceIn(t + 1, image.height)
        return Bitmap.createBitmap(image, l, t, r - l, b - t)
    }

    private fun centre(share: Float): Bitmap {
        val w = image.width * share; val h = image.height * share
        return crop(RectF((image.width - w) / 2, (image.height - h) / 2, (image.width + w) / 2, (image.height + h) / 2))
    }

    // ----- detector -----
    /** YOLO-World with the given English prompts (up to 8 per pass) on [picture]; boxes in [picture] pixels. */
    private fun world(picture: Bitmap, prompts: List<String>, conf: Float): List<List<Hit>> {
        val active = session()
        val index = prompts.map { vocabulary.indexOf(it) }
        val usable = index.filter { it >= 0 }
        if (usable.isEmpty()) return prompts.map { emptyList() }
        val slots = (0 until SLOTS).map { usable.getOrElse(it) { usable[0] } }
        val text = FloatBuffer.allocate(SLOTS * DIM)
        for (slot in slots) text.put(embeddings, slot * DIM, DIM)
        text.rewind()
        input.load(picture)
        val g = input.geometry
        val raw = input.tensor(runtime).use { pixels ->
            OnnxTensor.createTensor(runtime, text, longArrayOf(1, SLOTS.toLong(), DIM.toLong())).use { t ->
                active.run(mapOf("image" to pixels, "text" to t)).use { (it[0] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { a -> b.get(a) } } }
            }
        }
        val anchors = raw.size / (4 + SLOTS)
        return prompts.mapIndexed { p, _ ->
            val slot = usable.indexOf(index[p]).takeIf { index[p] >= 0 } ?: return@mapIndexed emptyList<Hit>()
            val candidates = ArrayList<Hit>()
            for (a in 0 until anchors) {
                val score = raw[(4 + slot) * anchors + a]
                if (score < conf) continue
                val cx = raw[a]; val cy = raw[anchors + a]; val w = raw[2 * anchors + a]; val h = raw[3 * anchors + a]
                candidates += Hit(RectF(((cx - w / 2) - g.left) / g.scaleX, ((cy - h / 2) - g.top) / g.scaleY,
                    ((cx + w / 2) - g.left) / g.scaleX, ((cy + h / 2) - g.top) / g.scaleY), score)
            }
            // NMS, then one object found twice (a box mostly inside a stronger one, or around it) counts once.
            val kept = ArrayList<Hit>()
            for (hit in candidates.sortedByDescending { it.score }) {
                if (kept.all { iou(it.box, hit.box) < .7f && max(contained(hit.box, it.box), contained(it.box, hit.box)) < .7f }) kept += hit
                if (kept.size == 40) break
            }
            kept
        }
    }

    private fun iou(a: RectF, b: RectF): Float {
        val w = min(a.right, b.right) - max(a.left, b.left); val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return 0f
        val inter = w * h
        return inter / (a.width() * a.height() + b.width() * b.height() - inter)
    }

    private fun translate(names: List<String>): List<String> {
        val missing = names.filter { it !in english }
        if (missing.isNotEmpty()) {
            val started = System.currentTimeMillis()
            val words = firstJson(think("Terjemahkan nama benda ke bahasa Inggris untuk detektor objek. Balas HANYA JSON list string.",
                "Benda: " + missing.joinToString(", "), 60), '[') as? JSONArray
            missing.forEachIndexed { i, name -> words?.optString(i)?.lowercase()?.trim()?.takeIf { it.isNotEmpty() }?.let { english[name] = it } }
            log("Gemma 4", "terjemahkan untuk YOLO-World", missing.joinToString { "$it → ${english[it] ?: "?"}" }, started)
        }
        return names.map { english[it] ?: it }
    }

    /** Prompt for the vocabulary: exact, without a plural s, or the last word ("red chair" -> "chair"). */
    private fun known(word: String): String? {
        val w = word.lowercase().trim()
        return listOf(w, w.removeSuffix("s"), w.substringAfterLast(' ')).firstOrNull { it in vocabulary }
    }

    private fun detect(names: List<String>, prompts: List<String>? = null): String {
        val wanted = (prompts ?: translate(names)).map { known(it) ?: it }
        val region = cropBox
        val picture = if (region != null) crop(region) else image
        val started = System.currentTimeMillis()
        val results = wanted.chunked(SLOTS).flatMap { world(picture, it, .1f) }
        if (picture !== image) picture.recycle()
        names.forEachIndexed { i, name ->
            found[name] = results[i].map { hit ->
                if (region == null) hit else Hit(RectF(hit.box.left + region.left, hit.box.top + region.top, hit.box.right + region.left, hit.box.bottom + region.top), hit.score)
            }.toMutableList()
        }
        val unknown = wanted.filter { it !in vocabulary }
        log("YOLO-World", "cari ${wanted.joinToString()}" + (if (region != null) " di dalam $cropName" else ""),
            names.joinToString { "$it: ${found[it]?.size ?: 0}" } + (if (unknown.isNotEmpty()) " (tidak ada di kosakata: ${unknown.joinToString()})" else ""), started)
        return names.joinToString("; ") { name ->
            val items = found[name].orEmpty()
            if (items.isEmpty()) "$name: tidak ditemukan detektor (benda besar seperti gedung sering terlewat; gunakan VLM)"
            else "$name: ${items.size} (${items.map { side(it.box, image.width) }.distinct().joinToString()})"
        }
    }

    // ----- tools -----
    private fun act(action: JSONObject): String = when (action.optString("action")) {
        "CLOCK" -> clock()
        "OFFLINE" -> "IRIS bekerja tanpa internet, jadi saya tidak bisa mengetahui cuaca, berita, atau kurs. Coba tanyakan ke asisten suara HP yang tersambung internet."
        "READ_MONEY" -> readMoney()
        "READ_MEDICINE" -> readMedicine()
        "TRAFFIC" -> traffic()
        "LIGHT" -> light()
        "READ_TEXT" -> readText(action.optString("question", query))
        "HAZARD" -> hazard(action.optString("question", query))
        "COLOR" -> timed("Gemma 4", "lihat warna di tengah foto") { see("$LOOK Sebut warna dengan nama umum dan polanya bila ada.", centre(.6f), action.optString("question", query), 100) }
        "FIND" -> find(action.optString("object"))
        "IDENTIFY" -> identify(action.optString("question", query))
        "LOOK" -> { looked = look(action.optString("question", query)); looked }
        "VERIFY" -> verify(looked)
        "SAY_LOOK" -> looked
        "DETECT" -> {
            val name = action.optString("object").lowercase().trim()
            action.optString("object_en").takeIf { it.isNotBlank() }?.let { english.putIfAbsent(name, it.lowercase()) }
            detect(listOf(name))
        }
        "CROP" -> cropTo(action.optString("object").lowercase(), action.optString("which", "largest"))
        "VLM" -> vlm(action.optString("question", query))
        "COUNT" -> count(action.optString("object"))
        "COUNT_KINDS" -> countKinds(action.optString("object"), action.optString("kinds") == "true")
        "COMPARE" -> compare(action.optString("a"), action.optString("b"))
        else -> "aksi tidak dikenal"
    }

    private fun timed(who: String, what: String, work: () -> String): String {
        val started = System.currentTimeMillis()
        return work().also { log(who, what, it, started) }
    }

    private fun clock(): String {
        val now = LocalDateTime.now()
        val days = listOf("Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu")
        return timed("Jam perangkat", "baca jam dan tanggal") {
            "Sekarang pukul %02d.%02d, hari %s, %d %s %d.".format(now.hour, now.minute, days[now.dayOfWeek.value - 1],
                now.dayOfMonth, MONTHS[now.monthValue - 1].replaceFirstChar { it.uppercase() }, now.year)
        }
    }

    /**
     * Gemma on the raw photo with the user's own question. Its last line names the objects (Indonesian=English),
     * so VERIFY needs no second Gemma call: extracting them from the description took 7-9 s on the tablet.
     */
    private fun look(question: String): String {
        val started = System.currentTimeMillis()
        var text = see(LOOK_NAMED, image, question, 170)
        named.clear()
        BENDA.find(text)?.let { m ->
            m.groupValues[1].split(",").forEach { pair ->
                val parts = pair.split("=", limit = 2).map { it.trim().lowercase().trimEnd('.') }
                if (parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) named.putIfAbsent(parts[0], parts[1])
            }
            text = text.removeRange(m.range).trim()
        }
        log("Gemma 4", "melihat foto mentah (pertanyaan apa adanya)", text + if (named.isEmpty()) "" else " [benda: ${named.keys.joinToString()}]", started)
        return text
    }

    private fun verify(described: String): String {
        if (named.isNotEmpty()) {
            val names = named.keys.take(6)
            names.forEach { english[it] = named.getValue(it) }
            return detect(names, names.map { english[it] ?: it })
        }
        // LOOK left out its BENDA line: list them from the description (one more text-only call).
        val started = System.currentTimeMillis()
        val listed = firstJson(think(MENTIONED, described, 120), '[') as? JSONArray ?: JSONArray()
        val names = ArrayList<String>()
        for (i in 0 until min(6, listed.length())) {
            val item = listed.optJSONObject(i) ?: continue
            val id = item.optString("id").lowercase().trim().takeIf { it.isNotEmpty() } ?: continue
            if (id !in names) names += id
            item.optString("en").takeIf { it.isNotBlank() }?.let { english[id] = it.lowercase() }
        }
        log("Gemma 4", "ambil benda yang disebut LOOK (teks saja)", names.joinToString().ifEmpty { "tidak ada" }, started)
        return if (names.isEmpty()) "tidak ada benda untuk diverifikasi" else detect(names, names.map { english[it] ?: it })
    }

    private fun cropTo(name: String, which: String): String {
        val items = found[name].orEmpty()
        if (items.isEmpty()) return "$name belum terdeteksi, tidak bisa dipotong"
        val item = when (which) {
            "left" -> items.minByOrNull { it.box.left }
            "right" -> items.maxByOrNull { it.box.right }
            "center" -> items.minByOrNull { kotlin.math.abs(it.box.centerX() - image.width / 2f) }
            else -> items.maxByOrNull { it.box.width() * it.box.height() }
        }!!
        cropBox = RectF(max(0f, item.box.left - 10), max(0f, item.box.top - 10), min(image.width.toFloat(), item.box.right + 10), min(image.height.toFloat(), item.box.bottom + 10))
        cropName = name
        return timed("Crop", "potong $name ($which)") { "potongan aktif: $name ($which, ${side(item.box, image.width)})" }
    }

    private fun vlm(question: String): String {
        val region = cropBox
        val picture = if (region != null) crop(region) else image
        val facts = found.filter { it.value.isNotEmpty() }.entries.joinToString("; ") { (n, v) -> "$n ${v.size}" }
        return timed("Gemma 4", "VLM melihat " + (if (region != null) "potongan $cropName" else "foto")) {
            see(VLM, picture, "Pertanyaan: $question\nHasil deteksi: ${facts.ifEmpty { "(belum ada)" }}", 160)
        }.also { if (picture !== image) picture.recycle() }
    }

    /** Gemma counts the same objects on the raw photo; only used to notice the detector may have missed some. */
    private fun gemmaCounts(names: List<String>): Map<String, Int?> {
        val started = System.currentTimeMillis()
        val data = firstJson(see("Hitung benda di foto dengan teliti. Balas HANYA JSON berisi angka untuk setiap benda, misalnya " +
            "{\"kursi\": 3, \"meja\": 1}. Tulis 0 jika benda tidak terlihat.", image, "Ada berapa " + names.joinToString(" dan berapa ") + " di foto ini?", 60)) as? JSONObject
        val keys = data?.keys()?.asSequence()?.toList().orEmpty()
        val counts = names.associateWith { name ->
            data?.opt(name)?.toString()?.toIntOrNull() ?: data?.opt(english[name] ?: name)?.toString()?.toIntOrNull() ?: run {
                // Gemma names it its own way: "buah apel" for apel, "apel" for a misheard "ape". Take a key that contains
                // the name or is contained in it, or the only key when one object was asked.
                val close = keys.firstOrNull { name in it.lowercase() || it.lowercase() in name } ?: keys.singleOrNull()?.takeIf { names.size == 1 }
                close?.let { key -> if (key.lowercase() != name) alias[name] = key.lowercase(); data?.opt(key)?.toString()?.toIntOrNull() }
            }
        }
        log("Gemma 4", "hitung di foto mentah", counts.entries.joinToString { "${it.key}: ${it.value ?: "?"}" }, started)
        return counts
    }

    /** Detector and Gemma agree: that count. Detector found none, Gemma some: Gemma's (hidden or unknown to the
     *  detector). They differ: a second detector pass over the greyed photo finds what the first one missed. */
    private fun agreed(name: String, counts: Map<String, Int?>): Int {
        val detected = found[name]?.size ?: 0
        val seen = counts[name] ?: return detected
        if (detected == 0) return seen
        if (seen == detected) return detected
        val started = System.currentTimeMillis()
        val grey = image.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(grey)
        val paint = Paint().apply { color = Color.rgb(128, 128, 128) }
        val items = found[name].orEmpty()
        items.forEach { canvas.drawRect(it.box, paint) }
        val prompt = known(english[name] ?: name) ?: (english[name] ?: name)
        var extra = ArrayList<Hit>()
        for (hit in world(grey, listOf(prompt), .2f).first()) if ((items + extra).all { contained(hit.box, it.box) < .5f }) extra += hit
        grey.recycle()
        // Never past what Gemma saw: on a fruit bowl the second pass added 2 apples where Gemma saw one more (4 + 2 = 6
        // for 5). Keep the strongest extra boxes up to the gap.
        if (seen > detected) extra = ArrayList(extra.sortedByDescending { it.score }.take(seen - detected))
        found[name] = (items + extra).toMutableList()
        log("YOLO-World", "deteksi ulang $name (yang sudah dihitung diabu-abukan; Gemma melihat $seen)",
            "terlewat ${extra.size} → $detected + ${extra.size} = ${detected + extra.size}", started)
        return detected + extra.size
    }

    private fun count(asked: String): String {
        var name = asked
        var counts = gemmaCounts(listOf(name))
        val better = alias[name]
        if (better != null && found[name].isNullOrEmpty()) {
            // Misheard or unusual word: the detector found nothing for it, so look for Gemma's name instead.
            detect(listOf(better))
            counts = mapOf(better to counts[name])
            name = better
        }
        val n = agreed(name, counts)
        if (n == 0) return "Tidak terlihat $name."
        val sides = found[name].orEmpty().map { side(it.box, image.width) }.distinct().sortedBy { listOf("kiri", "depan", "kanan").indexOf(it) }
        val where = when (sides.size) { 0 -> ""; 1 -> sides[0]; else -> sides.dropLast(1).joinToString(", ") + " dan " + sides.last() }
        return "Ada ${number(n)} $name" + (if (where.isNotEmpty()) ", di $where." else ".")
    }

    /**
     * A group word ("ada berapa buah", "berapa jenis kendaraan"): Gemma lists every kind it sees with its count.
     * One Gemma call on the raw photo; YOLO-World has no word for a group ("fruit" is not in its vocabulary).
     */
    private fun countKinds(group: String, kinds: Boolean): String {
        val started = System.currentTimeMillis()
        val data = firstJson(see("Anda IRIS. Lihat foto. Sebut setiap jenis $group yang terlihat dan hitung dengan teliti. Balas HANYA JSON " +
            "{\"nama jenis dalam Bahasa Indonesia\": jumlah}, misalnya {\"apel\": 2, \"pisang\": 1}. Jika tidak ada, balas {}.",
            image, "Ada $group apa saja dan berapa jumlahnya?", 80)) as? JSONObject
        val seen = data?.keys()?.asSequence()?.mapNotNull { key -> data.opt(key)?.toString()?.toIntOrNull()?.takeIf { it > 0 }?.let { key.lowercase().trim() to it } }?.toList().orEmpty()
        log("Gemma 4", "sebut jenis $group dan jumlahnya", seen.joinToString { "${it.first}: ${it.second}" }.ifEmpty { "tidak ada" }, started)
        if (seen.isEmpty()) return "Tidak terlihat $group."
        val parts = seen.map { "${number(it.second)} ${it.first}" }
        val listed = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " dan " + parts.last()
        return if (kinds) "Ada ${number(seen.size)} jenis $group: $listed." else "Ada ${number(seen.sumOf { it.second })} $group: $listed."
    }

    private fun compare(x: String, y: String): String {
        val counts = gemmaCounts(listOf(x, y))
        val nx = agreed(x, counts); val ny = agreed(y, counts)
        if (nx == ny) return "Jumlah $x dan $y sama, masing-masing $nx."
        return if (nx > ny) "Lebih banyak $x ($nx) daripada $y ($ny)." else "Lebih banyak $y ($ny) daripada $x ($nx)."
    }

    /** Banknotes by ML Kit text at 0/90/270 degrees: BANK INDONESIA, a real denomination, and print only a note
     *  carries (serial number 3 letters + 6 digits, or the issuing sentence). Reads print, not genuineness. */
    private fun readMoney(): String {
        val started = System.currentTimeMillis()
        val lines = listOf(0, 90, 270).flatMap { ocr(image, it) }.distinct()
        val text = lines.joinToString(" ").uppercase()
        val compact = text.replace(Regex("[^A-Z0-9]"), "")
        val bank = "BANKINDONESIA" in compact
        val values = HashSet<Int>()
        Regex("\\b\\d{1,3}(?:[.,]\\d{3})+\\b|\\b\\d{4,6}\\b").findAll(text).forEach { m ->
            m.value.replace(Regex("\\D"), "").toIntOrNull()?.takeIf { it in DENOMINATIONS }?.let { values += it }
        }
        DENOMINATIONS.forEach { (value, words) -> if (words.replace(" ", "").uppercase() + "RUPIAH" in compact) values += value }
        val serials = Regex("\\b([A-Z]{3})\\s?(\\d{6})\\b").findAll(text).map { it.value.replace(" ", "") }.toSet()
        val issued = listOf("RAHMATTUHAN", "NEGARAKESATUAN", "NEGARAKE", "MENGELUARKANRUP").any { it in compact }
        val verdict = if (!bank) "tidak ada tulisan BANK INDONESIA" else if (values.isEmpty()) "tidak ada pecahan rupiah"
            else if (serials.isEmpty() && !issued) "tanpa nomor seri / kalimat penerbitan" else "uang: ${values.sorted()}, nomor seri ${serials.size}"
        log("ML Kit OCR", "baca tulisan uang di 0/90/270 derajat", lines.joinToString(" / ").take(200) + " → $verdict", started)
        if (bank && values.isNotEmpty() && serials.isEmpty() && !issued)
            return "Ini tampaknya bukan uang kertas sungguhan: hanya tulisan angka tanpa nomor seri dan cetakan uang. Periksa dengan cara diraba dan diterawang."
        if (!bank || values.isEmpty()) return gemmaMoney(lines, compact)
        val caution = " Keaslian tidak diperiksa; raba dan terawang untuk memastikan."
        if (values.size == 1) {
            val value = values.first()
            if (serials.size > 1) return "Ada ${number(serials.size)} lembar uang ${DENOMINATIONS[value]} rupiah, totalnya ${"%,d".format(value * serials.size).replace(',', '.')} rupiah.$caution"
            return "Uang ${DENOMINATIONS[value]} rupiah.$caution"
        }
        val names = values.sortedDescending().map { DENOMINATIONS.getValue(it) }
        return "Terlihat uang ${names.dropLast(1).joinToString(", ")} dan ${names.last()} rupiah. Hitung per lembar dengan memisahkan uangnya.$caution"
    }

    /**
     * OCR found too little (a note held at an angle, folded, far away or blurred): Gemma judges the OBJECT.
     * Asked "is this rupiah?" with the OCR text, Gemma said yes to a plain grey card printed "RP 100.000": it
     * read the number, not the paper. Now it gets the photo alone and reports what the object is and whether
     * it shows a note's printing (a hero's face, fine multicoloured patterns); code accepts money only with
     * that printing. The value comes from OCR when OCR read exactly one denomination as a whole number (from
     * the photo alone Gemma called a far, blurred 50.000 "5000"); Gemma's own value is only "sepertinya".
     */
    private fun gemmaMoney(lines: List<String>, compact: String): String {
        val reply = timed("Gemma 4", "lihat ciri fisik uang (foto saja) karena OCR kurang") {
            see(MONEY_LOOK, image, "Benda apa ini? Nilai bendanya, bukan tulisannya.", 100)
        }
        val data = firstJson(reply) as? JSONObject ?: JSONObject()
        val thing = data.optString("benda").lowercase().trim()
        val printed = data.optBoolean("wajah_pahlawan", false) || data.optBoolean("motif_cetak_rumit", false)
        val joined = lines.joinToString(" ")
        // A note Gemma calls money but whose face and patterns it cannot make out (a picture of a note on a screen, far
        // away, blurred) is only "sepertinya"; the grey card was called "layar"/"label harga".
        val unclear = "uang" in thing && !printed
        if ("uang" !in thing) {
            val shown = thing.ifEmpty { "kertas atau benda" }
            return if (DENOMINATIONS.keys.any { it.toString() in compact } || Regex("RP\\s?\\d").containsMatchIn(joined.uppercase()))
                "Tidak terlihat uang kertas rupiah: yang terlihat hanya $shown bertuliskan angka, tanpa gambar dan cetakan uang. Periksa dengan cara diraba."
            else "Tidak terlihat uang rupiah di foto. Arahkan uang ke kamera dengan cahaya cukup."
        }
        val sheets = data.optString("lembar").replace(Regex("\\D"), "").toIntOrNull()?.coerceIn(1, 10) ?: 1
        val read = Regex("(?<!\\d)(?:\\d{1,3}(?:[.,]\\d{3})+|\\d{4,6})(?!\\d)").findAll(joined)
            .mapNotNull { it.value.replace(Regex("\\D"), "").toIntOrNull() }.filter { it in DENOMINATIONS }.toSet()
        val backed = read.size == 1
        val value = if (backed) read.first() else data.optString("nominal").replace(Regex("\\D"), "").toIntOrNull() ?: 0
        if (value !in DENOMINATIONS) return "Sepertinya ada uang rupiah, tetapi nominalnya belum terbaca. Ratakan satu lembar menghadap kamera."
        val words = DENOMINATIONS.getValue(value)
        val count = if (sheets > 1) "${number(sheets)} lembar uang $words rupiah" else "uang $words rupiah"
        return if (unclear) "Sepertinya $count, tetapi gambar dan cetakan uangnya tidak terlihat jelas, mungkin hanya gambar uang. " +
            "Pastikan dengan meraba ciri uang atau minta bantuan."
        else if (backed) "Terlihat $count. Keaslian tidak diperiksa; raba dan terawang untuk memastikan."
        else "Sepertinya $count, tetapi tulisan nominalnya belum terbaca jelas. Pastikan dengan meraba ciri uang atau minta bantuan."
    }

    private fun readMedicine(): String {
        val label = timed("Gemma 4", "baca label obat") { see(MEDICINE, image, "Baca label obat ini.", 200) }.let { firstJson(it) as? JSONObject } ?: JSONObject()
        fun field(key: String) = label.optString(key).trim().trimEnd('.')
        if (field("nama").isEmpty()) return "Label obat belum terbaca. Dekatkan kemasan ke kamera dan pastikan tulisannya terang."
        val parts = ArrayList<String>()
        val date = expiry(field("kedaluwarsa"))
        val today = LocalDate.now()
        if (date != null && date < today) parts += "Perhatian, obat ini sudah kedaluwarsa sejak ${field("kedaluwarsa")}. Jangan diminum"
        parts += field("nama")
        for ((key, prefix) in listOf("kegunaan" to "", "dosis" to "Dosis: ", "aturan" to "", "peringatan" to "")) {
            val value = field(key)
            if (value.isNotEmpty()) parts += (if (prefix.isNotEmpty() && value.lowercase().startsWith("dosis")) "" else prefix) + value
        }
        if (date != null && date >= today) parts += "Kedaluwarsa ${field("kedaluwarsa")}"
        else if (date == null && field("kedaluwarsa").isNotEmpty()) parts += "Tanggal kedaluwarsa tertulis ${field("kedaluwarsa")}"
        parts += "Pastikan dosis dengan apoteker atau dokter"
        return parts.joinToString(". ") + "."
    }

    private fun traffic() = timed("Gemma 4", "lihat lampu lalu lintas") {
        see(TRAFFIC, image, "Lampu lalu lintas atau lampu penyeberangan di foto ini sedang warna apa?", 100)
    } + " Jangan menyeberang hanya berdasarkan IRIS: dengarkan kendaraan dan minta bantuan bila ragu."

    /** Brightness from the pixels, no model: mean luminance and the brightest spot (a lit lamp). */
    private fun light(): String = timed("Kecerahan piksel", "hitung terang rata-rata dan titik paling terang") {
        val small = Bitmap.createScaledBitmap(image, 320, max(1, 320 * image.height / image.width), true)
        val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        var sum = 0.0; var bright = 0; var brightX = 0.0
        pixels.forEachIndexed { i, p ->
            val y = .299 * ((p shr 16) and 255) + .587 * ((p shr 8) and 255) + .114 * (p and 255)
            sum += y
            if (y > 240) { bright++; brightX += i % small.width }
        }
        val mean = sum / pixels.size; val share = bright.toDouble() / pixels.size
        val level = if (mean < 50) "gelap" else if (mean < 100) "redup" else if (mean < 170) "cukup terang" else "terang"
        var answer = "Pencahayaan $level."
        if (share > .003) {
            val x = brightX / bright / small.width
            answer += " Ada sumber cahaya sangat terang di ${if (x < .33) "kiri" else if (x > .66) "kanan" else "depan"}, kemungkinan lampu menyala."
        } else if (mean < 50) answer += " Tidak terlihat lampu yang menyala."
        small.recycle()
        answer
    }

    /**
     * OCR reads the characters, Gemma explains them. Read aloud as is, OCR of a real photo was noise
     * ("CICAL TRAILER. ente. hft. iR. Road. IsURNAl"), and from the text alone Gemma could not tell
     * which words were real. So Gemma gets the photo AND the OCR lines: it looks, drops the fragments,
     * and says what the writing is in plain sentences. Numbers are guarded: every number it says must be
     * in the OCR text (dose, price, date), otherwise the cleaned OCR lines are read instead.
     */
    private fun readText(question: String): String {
        val started = System.currentTimeMillis()
        var lines = ocr(image, 0)
        if (lines.size < 2) lines = listOf(0, 90, 270).flatMap { ocr(image, it) }.distinct()
        log("ML Kit OCR", "baca semua tulisan", lines.joinToString(" / ").take(200).ifEmpty { "tidak ada tulisan" }, started)
        if (lines.isEmpty()) return "Tidak ada tulisan yang terbaca. Dekatkan kamera ke tulisan dan pastikan cahaya cukup."
        val readAll = Regex("\\b(baca|bacakan|tulisannya apa|tulisan apa)\\b").containsMatchIn(question.lowercase())
        val said = timed("Gemma 4", "jelaskan tulisan (foto + teks OCR)") {
            see("Anda IRIS, membacakan tulisan untuk pengguna tunanetra. Di bawah ada teks hasil OCR dari foto ini; OCR bisa " +
                "salah baca dan memuat potongan tak bermakna dari latar belakang. Lihat foto, abaikan potongan yang tidak " +
                "bermakna, dan " + (if (readAll) "bacakan tulisan yang jelas dalam kalimat alami: sebut dulu jenisnya (papan, " +
                "label, kemasan, layar, struk) lalu isinya." else "jawab pertanyaan dari tulisan itu dalam 1 sampai 2 kalimat.") +
                " Angka, harga, tanggal, dan nama tulis persis seperti OCR. Jika tidak ada tulisan yang bermakna, katakan " +
                "tulisannya tidak terbaca jelas. Tanpa markdown.", image,
                "Pertanyaan: $question\nTeks OCR:\n" + lines.joinToString("\n"), 220)
        }
        // A number Gemma says must be one the OCR read (spaces and separators ignored).
        val digits = lines.joinToString(" ").replace(Regex("[\\s.,:/-]"), "")
        val invented = Regex("\\d+(?:[.,:/-]\\d+)*").findAll(said).map { it.value.replace(Regex("[.,:/-]"), "") }
            .filter { it !in digits }.toList()
        if (invented.isEmpty() && said.isNotBlank()) return said
        log("Pengaman angka", "angka tidak ada di OCR: ${invented.joinToString()}", "pakai teks OCR", System.currentTimeMillis())
        val clean = lines.filter { line -> line.count { it.isLetterOrDigit() } >= 3 }
        return "Tulisannya: " + clean.ifEmpty { lines }.joinToString(". ") + "."
    }

    /** Gemma looks for obstacles; something big straight ahead found by the detector overrides any "aman". */
    private fun hazard(question: String): String {
        var said = timed("Gemma 4", "cari bahaya di jalur jalan (foto mentah)") { see(HAZARD, image, question, 160) }
        // Things lying on the floor too: Gemma saw "pakaian dan karpet di lantai" and still called the way safe.
        val names = listOf("tangga", "lubang", "genangan", "tiang", "mobil", "bus", "motor", "orang", "kabel", "tas", "pakaian", "kardus", "sepatu")
        detect(names, listOf("stairs", "hole", "puddle", "pole", "car", "bus", "motorcycle", "person", "cable", "bag", "clothes", "box", "shoe"))
        val area = image.width.toFloat() * image.height
        fun size(h: Hit) = h.box.width() * h.box.height() / area
        val seen = names.flatMap { n -> found[n].orEmpty().filter { size(it) > .03f }.map { "$n di ${side(it.box, image.width)}" } }.distinct()
        val blocking = names.firstOrNull { n -> found[n].orEmpty().any { side(it.box, image.width) == "depan" && size(it) > .1f } }
        // Smaller things lying ahead (a bag, clothes, a box, shoes, a cable) trip a cane user too.
        val floor = listOf("tas", "pakaian", "kardus", "sepatu", "kabel").firstOrNull { n -> found[n].orEmpty().any { side(it.box, image.width) == "depan" && size(it) > .02f } }
        val unsafe = Regex("\\baman\\b|tidak ada (rintangan|halangan|hambatan|bahaya)")
        if (blocking != null || floor != null) {
            val kept = said.split(Regex("(?<=[.!?])\\s+")).filterNot { unsafe.containsMatchIn(it.lowercase()) }
            said = (if (blocking != null) "Hati-hati, ada $blocking tepat di depan. Jangan jalan lurus. "
                else "Hati-hati, ada $floor di lantai depan. Langkah pelan dan periksa dengan tongkat. ") + kept.joinToString(" ")
        }
        return said.trim() + (if (seen.isNotEmpty()) " Detektor juga menemukan: ${seen.joinToString()}." else "") +
            " Tetap gunakan tongkat; kamera tidak melihat semua rintangan."
    }

    private fun find(name: String): String {
        detect(listOf(name))
        val items = found[name].orEmpty()
        if (items.isEmpty()) return timed("Gemma 4", "cari $name (detektor tidak menemukan)") {
            see(LOOK, image, "Apakah ada $name di foto ini? Jika ada, di bagian mana (kiri, tengah, kanan, atas, bawah)?", 100)
        }
        val best = items.maxByOrNull { it.box.width() * it.box.height() }!!
        val middle = best.box.centerY() / image.height
        val height = if (middle < .33f) "atas" else if (middle > .66f) "bawah" else "tengah"
        val share = best.box.width() * best.box.height() / (image.width.toFloat() * image.height)
        val near = if (share > .25f) "sangat dekat" else if (share > .08f) "dekat" else "agak jauh"
        val lead = if (items.size > 1) "Ada ${number(items.size)} $name; yang terdekat" else name.replaceFirstChar { it.uppercase() }
        return "$lead ada di ${side(best.box, image.width)}, bagian $height foto, $near."
    }

    private fun identify(question: String): String {
        val piece = centre(.7f)
        val started = System.currentTimeMillis()
        val lines = ocr(piece, 0)
        log("ML Kit OCR", "baca tulisan di tengah foto", lines.joinToString(" / ").take(200).ifEmpty { "tidak ada" }, started)
        val hint = if (lines.isNotEmpty()) "\nTulisan yang terbaca OCR: " + lines.take(12).joinToString("; ") else ""
        return timed("Gemma 4", "kenali benda di tengah (+ teks OCR)") {
            see("$LOOK Sebut benda yang diarahkan ke kamera (bagian tengah) beserta merek atau nama produknya bila tertulis, dalam 1 sampai 2 kalimat.", piece, question + hint, 120)
        }.also { piece.recycle() }
    }

    // ----- agentic loop -----
    private fun loop(): String {
        looked = look(query)
        notes += "LOOK foto mentah -> $looked"
        notes += "VERIFY (deteksi benda dari LOOK) -> ${verify(looked)}"
        val seen = HashSet<String>()
        var step = 2
        while (step < MAX_STEPS) {
            step++
            check(isCurrent()) { "Permintaan dibatalkan." }
            if (step > 3 && System.currentTimeMillis() - begun > BUDGET_MS) {
                // Out of time (target: under 18 s). The first planner round always runs: it is what catches LOOK
                // naming a bag the detector did not find. After it, LOOK's own answer (Gemma on the photo) stands: a
                // text-only summary of the notes lost what it saw ("Pakaian yang terdeteksi adalah 3").
                log("Agen", "batas waktu → jawaban LOOK", "lebih dari ${BUDGET_MS / 1000} s", System.currentTimeMillis())
                return looked
            }
            val started = System.currentTimeMillis()
            val context = "Pertanyaan: $query\nPotongan aktif: ${if (cropBox != null) cropName else "tidak ada"}\nLangkah sejauh ini:\n" +
                notes.mapIndexed { i, n -> "${i + 1}. $n" }.joinToString("\n") + "\nSisa langkah: ${MAX_STEPS - step + 1}"
            var action = firstJson(think(PLANNER, context, 80)) as? JSONObject ?: JSONObject().put("action", "DONE")
            log("Gemma 4", "rencana langkah $step", action.toString(), started)
            if (action.optString("action") == "DONE") return action.optString("answer").ifBlank { looked }
            val key = action.toString()
            if (key in seen) action = JSONObject().put("action", "VLM").put("question", query)
            if (!seen.add(action.toString())) break
            val result = act(action)
            // Gemma looked at the photo (or the crop) with the question: that is the answer. Another planner round
            // only rephrased it (+3-4 s).
            if (action.optString("action") == "VLM" && result.isNotBlank()) return result
            notes += "${action.optString("action")} ${action.optString("object", action.optString("question"))} -> $result"
        }
        val facts = found.filter { it.value.isNotEmpty() }.entries.joinToString("; ") { (n, v) -> "$n ${v.size}" }
        return timed("Gemma 4", "jawaban akhir dari konteks") {
            think("Anda IRIS. Jawab pertanyaan dalam Bahasa Indonesia, 1 sampai 2 kalimat, HANYA dari hasil di bawah. Benda yang tidak ada " +
                "di hasil berarti tidak terlihat; jangan menebak.", "Pertanyaan: $query\nHasil deteksi: ${facts.ifEmpty { "tidak ada" }}\nLangkah:\n" + notes.joinToString("\n"), 100)
        }
    }

    @Synchronized override fun close() { world?.close(); world = null; input.close() }
}
