# IRIS: Asisten Visual Berbasis Smartphone untuk Pengguna Tunanetra

## 1.1 Latar Belakang

Pengguna tunanetra menghadapi tantangan signifikan dalam menjalani kehidupan sehari-hari yang memerlukan informasi visual. Menurut data Organisasi Kesehatan Dunia (WHO), terdapat lebih dari 2,2 miliar orang di seluruh dunia yang mengalami gangguan penglihatan. Aktivitas-aktivitas fundamental seperti identifikasi objek di sekitar lingkungan untuk navigasi dan keselamatan, membaca teks untuk akses informasi dan komunikasi, membedakan nominal uang untuk melakukan transaksi mandiri, mengenali wajah anggota keluarga untuk interaksi sosial, serta memperkirakan jarak objek untuk perencanaan gerakan masih sangat bergantung pada alat bantu tradisional, terutama pendamping atau care giver. Sebagian besar solusi teknologi yang tersedia saat ini tidak terjangkau bagi mayoritas pengguna di negara berkembang karena memerlukan koneksi internet, biaya berlangganan yang mahal, dukungan bahasa lokal yang terbatas, dan tidak dioptimalkan untuk perangkat mobile dengan keterbatasan komputasi. Lebih lanjut, solusi yang ada kurang mempertimbangkan kebutuhan aksesibilitas khusus pengguna tunanetra.

Perkembangan pesat dalam teknologi pemrosesan gambar, computer vision, dan kecerdasan buatan dalam beberapa tahun terakhir membuka peluang baru untuk menciptakan solusi yang lebih accessible dan terjangkau. Dengan memanfaatkan model-model AI yang lebih ringan (lightweight) dan optimasi algoritma, dimungkinkan untuk mengembangkan aplikasi mobile yang dapat berjalan secara offline pada perangkat dengan spesifikasi menengah. IRIS adalah asisten visual berbasis smartphone Android yang dirancang khusus untuk membantu pengguna tunanetra melakukan aktivitas sehari-hari secara lebih mandiri.

Solusi IRIS menggabungkan beberapa strategi pendekatan untuk mengatasi tantangan aksesibilitas. Pertama, mengadopsi paradigma offline-first di mana semua model AI berjalan lokal di perangkat tanpa bergantung pada koneksi internet, sehingga memastikan aksesibilitas di mana saja dan privasi data pengguna yang terjaga. Kedua, mengintegrasikan beberapa model AI yang telah dioptimalkan untuk kecepatan dan ukuran, termasuk YOLOv8n untuk deteksi objek dengan 601 kelas, YOLO26n-depth untuk estimasi jarak, MobileFaceNet untuk pengenalan wajah, ML Kit OCR untuk pembacaan teks, Whisper tiny untuk pengenalan perintah suara dalam Bahasa Indonesia, dan Qwen3.5 0.8B untuk menjawab pertanyaan berbasis AI. Ketiga, merancang antarmuka yang berorientasi sepenuhnya pada aksesibilitas pengguna tunanetra, mencakup kontrol suara dalam Bahasa Indonesia, output audio melalui text-to-speech (TTS) offline dalam Bahasa Indonesia, integrasi dengan TalkBack Android untuk screen reader, serta panduan suara untuk semua fitur aplikasi. Keempat, menerapkan prinsip privacy-by-design di mana foto kamera tidak disimpan ke galeri, fitur backup dinonaktifkan, dan profil keluarga disimpan terenkripsi. Kelima, melakukan validasi teknis pada perangkat target yaitu Redmi Note 13 5G dengan RAM 8 GB untuk memastikan aksesibilitas dan kinerja pada perangkat mainstream yang terjangkau.

---

## 1.2 Rumusan Masalah

Penelitian ini mengatasi masalah-masalah berikut:

### Pertanyaan Penelitian Utama

1. **Bagaimana mengintegrasikan multiple vision models ke dalam sebuah aplikasi mobile yang dapat berjalan secara offline dengan responsivitas tinggi?**
   - Bagaimana cara mengoptimalkan ukuran model (quantization, pruning) agar dapat dimuat di perangkat?
   - Bagaimana cara mengelola trade-off antara akurasi dan kecepatan inferensi?
   - Bagaimana cara menangani I/O frame dari kamera secara real-time?

2. **Bagaimana merancang user interface yang benar-benar aksesibel untuk pengguna tunanetra?**
   - Bagaimana cara mengintegrasikan perintah suara Bahasa Indonesia yang akurat dan responsif?
   - Bagaimana cara menyajikan output hasil deteksi dalam bentuk narasi yang intuitif?
   - Bagaimana cara memastikan semua fitur dapat diakses tanpa bantuan visual?

3. **Bagaimana mengimplementasikan berbagai fungsi vision dengan cara yang koheren dan terintegrasi?**
   - Bagaimana cara mengatur routing perintah suara ke fungsi yang tepat?
   - Bagaimana cara menangani error dan validasi hasil yang tidak jelas?
   - Bagaimana cara memastikan output konsisten dan dapat dipercaya?

4. **Bagaimana menjaga privasi pengguna dalam sistem yang mengumpulkan data visual?**
   - Bagaimana cara menyimpan profil keluarga dengan aman?
   - Bagaimana cara mencegah penyimpanan data yang tidak perlu?
   - Bagaimana cara memastikan transparansi pengumpulan data?

### Pertanyaan Penelitian Sekunder (Pekerjaan Lanjutan)

5. **Seberapa baik akurasi setiap model AI pada data real-world pengguna tunanetra di Indonesia?**
   - Berapa accuracy rate deteksi objek untuk objek umum?
   - Berapa accuracy rate pembacaan OCR untuk dokumen/uang Indonesia?
   - Berapa accuracy rate pengenalan wajah untuk anggota keluarga?
   - Berapa accuracy rate estimasi jarak?

6. **Seberapa responsif dan efisien sistem dalam penggunaan sehari-hari?**
   - Berapa latensi end-to-end dari perintah suara hingga narasi output?
   - Berapa konsumsi RAM dan daya baterai?
   - Seberapa baik kualitas speech recognition dan TTS Bahasa Indonesia?

7. **Seberapa baik integrasi AI generatif (Qwen) dalam menjawab pertanyaan kontekstual?**
   - Seberapa akurat jawaban model terhadap pertanyaan tentang objek yang terdeteksi?
   - Seberapa konsisten output model?
   - Apakah fitur Thinking (reasoning) meningkatkan kualitas jawaban?

---

## 1.3 Ruang Lingkup

### Fungsi yang Diimplementasikan dalam IRIS 0.5.0

#### 1. **Deteksi dan Deskripsi Objek**
- Model: YOLOv8n dilatih pada Open Images V7 (601 kelas)
- Fitur: Mendeteksi hingga 10 objek dalam frame, memberikan narasi dengan posisi (kiri/depan/kanan)
- Input: Live camera feed
- Output: Narasi suara Bahasa Indonesia
- Status: Sepenuhnya terimplementasi

#### 2. **Pembacaan Teks (OCR)**
- Model: ML Kit Text Recognition (Latin)
- Fitur: Membaca teks cetak dari dokumen atau papan nama
- Input: Live camera feed
- Output: Narasi suara teks yang dibaca
- Batasan: Hanya teks Latin, teks cetak (bukan tulisan tangan)
- Status: Sepenuhnya terimplementasi

#### 3. **Pembacaan Nominal Uang Rupiah**
- Komponen: OCR ML Kit + Aturan pencocokan
- Fitur: Membaca nominal rupiah dari lembar uang yang ditunjukkan
- Validasi: Harus ada teks "BANK INDONESIA", "RUPIAH", nominal angka, dan nominal huruf
- Batasan: Tidak memverifikasi keaslian uang; uang logam tidak dibaca
- Output: Narasi suara nominal yang dibaca
- Status: Sepenuhnya terimplementasi

#### 4. **Pengenalan Wajah Keluarga**
- Model: MobileFaceNet untuk embedding wajah
- Fitur: Mengenali anggota keluarga dari foto profil yang didaftar sebelumnya
- Kapasitas: Hingga 20 profil, 5 sampel foto per profil
- Penyimpanan: Terenkripsi menggunakan Android Keystore
- Batasan: Bukan sistem autentikasi; tidak ada liveness detection
- Threshold: Similarity ≥0.72 dengan margin 0.08 (belum dikalibrasi)
- Status: Sepenuhnya terimplementasi

#### 5. **Estimasi Jarak**
- Model: YOLO26n-depth (depth estimation YOLO)
- Fitur: Memperkirakan jarak objektif dalam meter (0.5–5 meter)
- Validasi: Tiga pembacaan berturut-turut untuk konsistensi
- Algoritma: ROI 40% tengah bounding box; penerimaan jika selisih ≤ max(0.25m, 20% median)
- Runtime: CPU (2 thread); belum GPU/NPU
- Batasan: Fixed resolution 640 (berbeda dari training 768); tidak terkalibrasi per perangkat
- Status: Sepenuhnya terimplementasi

#### 6. **Pengenalan Perintah Suara**
- Model: Whisper tiny multilingual (v1.8.3)
- Bahasa: Indonesia (`id`)
- Fitur: Menerjemahkan perintah suara ke fungsi aplikasi
- Endpoint: Berbasis energi dengan jeda akhir ~1 detik
- Batas: Maksimal 30 detik rekaman
- Perintah yang didukung: `pindai`, `tulisan`, `keluarga`, `jarak`, `rupiah`, `jelaskan foto`, `ulangi`, `berhenti`
- Status: Sepenuhnya terimplementasi

#### 7. **Pertanyaan dengan Qwen AI Lokal**
- Model: Qwen3.5-0.8B dengan quantization INT8 dinamis
- Runtime: LiteRT-LM 0.17.0 (CPU)
- Konteks: 2048 token
- Input: Transkrip teks dari perintah suara (bukan piksel kamera langsung)
- Fitur Thinking: Optional reasoning mode dengan anggaran token lebih besar
- Tools: Akses ke `detect_objects` dan `read_text` berdasarkan pertanyaan
- Output: Narasi suara melalui TTS Indonesia
- Batasan: Jawaban umum belum dikalibrasi kualitasnya; belum ada benchmark di perangkat
- Status: Sepenuhnya terimplementasi

#### 8. **Penjelasan Foto Online (Opsional)**
- API: OpenAI Responses API
- Fitur: Penjelasan foto menggunakan model AI generatif berbayar (opsi)
- Konfigurasi: User perlu mengisi API key dan nama model
- Output: Narasi suara melalui TTS Indonesia
- Batasan: Memerlukan koneksi internet dan subscription API; bukan mode utama
- Status: Sepenuhnya terimplementasi sebagai fitur opsional

#### 9. **Aksesibilitas & Antarmuka Audio**
- TTS: Indonesia offline (harus diinstal di perangkat Android)
- Voice Commands: Sepenuhnya dalam Bahasa Indonesia
- TalkBack Integration: Label dan narasi kompatibel dengan screen reader TalkBack
- Kontrol: Tombol untuk setiap fitur; panduan suara untuk penggunaan
- Output: Ulangi hasil terakhir; tombol Berhenti untuk membatalkan proses
- Status: Sepenuhnya terimplementasi

### Platform & Spesifikasi Target

- **Platform**: Android 8.0+ (API 26)
- **Arsitektur**: ARM64 (64-bit)
- **Perangkat Target**: Redmi Note 13 5G (8 GB RAM) sebagai benchmark
- **Storage**: Model dimuat ke internal storage (memerlukan beberapa GB ruang kosong)
- **Offline-First**: Semua fitur inti bekerja tanpa koneksi internet

### Fungsi yang TIDAK Diimplementasikan (Out of Scope untuk Fase Ini)

1. **Wake Word Detection**: Tidak ada deteksi kata kunci otomatis; memerlukan tombol untuk mulai rekaman
2. **Sesi Hands-Free Kontinu**: Setiap fitur memerlukan aktivasi manual (tombol atau perintah suara)
3. **Navigasi Otomatis Berdasarkan Konteks**: Tidak ada mode hands-free yang memilih semua fitur secara otomatis
4. **Pengiriman Gambar Langsung ke Qwen**: Qwen menerima transkrip teks saja, bukan piksel kamera
5. **Autentikasi Biometrik**: Sistem pengenalan wajah bukan untuk keamanan, hanya identifikasi
6. **Validasi Keaslian Uang**: OCR rupiah hanya membaca nominal, bukan verifikasi keaslian
7. **Pengujian Akurasi Real-World**: Akurasi model pada data Indonesia real-world belum diukur; fase lanjutan

### Tujuan Pengembangan Fase 0.5.0

1. ✅ Mengintegrasikan multiple vision models dalam satu aplikasi cohesive
2. ✅ Memastikan operasi offline-first untuk aksesibilitas maksimal
3. ✅ Membuat antarmuka sepenuhnya diakses melalui suara dalam Bahasa Indonesia
4. ✅ Memvalidasi build APK dan integrity model di perangkat
5. ✅ Dokumentasi lengkap: model card, validation, dan protocol penelitian
6. ⏳ Pengujian akurasi dan performa di Redmi (pekerjaan lanjutan)
7. ⏳ Evaluasi kualitas jawaban Qwen dan Thinking (pekerjaan lanjutan)
8. ⏳ Sesi hands-free dan pemilihan otomatis fitur (backlog)

### Deliverables

- ✅ APK siap deploy: `build/app/outputs/flutter-apk/app-release.apk`
- ✅ Model Card dengan metadata semua model
- ✅ Dokumentasi build dan setup lengkap
- ✅ 21 unit tests Flutter + tes scenario penting
- ✅ Protocol penelitian untuk pengujian akurasi
- ✅ CSV penelitian untuk tracking metrik (evaluation/)
- 📋 Laporan akurasi dan performa (fase lanjutan)

---

## Kesimpulan Ruang Lingkup

IRIS 0.5.0 adalah **prototipe terintegrasi** yang mendemonstrasikan kemungkinan teknologi AI/vision untuk mendukung kemandirian pengguna tunanetra. Fokus fase ini adalah **integrasi, aksesibilitas, dan validasi teknis** di atas perangkat target. 

Pengujian akurasi real-world, evaluasi kualitas AI generatif, dan fitur hands-free otomatis adalah **pekerjaan penelitian lanjutan** yang memerlukan:
- Pengujian pengguna di lapangan dengan pengguna tunanetra aktual
- Pengumpulan dataset Indonesia untuk benchmarking
- Iterasi desain berdasarkan feedback pengguna
- Publikasi hasil akurasi dan rekomendasi improvement

Aplikasi ini adalah **bukan produksi komersial** tetapi **demo/prototype untuk riset**, dengan lisensi model dan source code yang harus diverikasi sebelum deployment publik.
