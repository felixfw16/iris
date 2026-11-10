# 3.3 Perancangan

## 3.3.1 Software Design Document

### a. Deskripsi Software

IRIS adalah aplikasi asisten visual berbasis smartphone Android (paket `id.sahabatnetra.app`, versi `0.5.0`) yang dirancang untuk membantu pengguna tunanetra melakukan aktivitas sehari-hari secara mandiri, yaitu mengenali objek di sekitar, membaca tulisan dan nominal uang Rupiah, mengenali wajah anggota keluarga, memperkirakan jarak objek, serta menjawab pertanyaan kontekstual melalui asisten AI generatif lokal (Qwen3.5-0.8B). Seluruh pemrosesan kecerdasan buatan berjalan secara lokal (on-device) tanpa bergantung pada koneksi internet, dengan antarmuka yang sepenuhnya dapat diakses melalui perintah suara Bahasa Indonesia dan keluaran audio text-to-speech (TTS), sehingga pengguna tunanetra dapat berinteraksi dengan aplikasi tanpa memerlukan bantuan visual maupun pendamping.

Secara arsitektural, aplikasi dibangun dengan dua lapisan utama yang saling berkomunikasi melalui *platform channel*. Lapisan antarmuka (UI) dan orkestrasi perintah dibangun dengan Flutter/Dart, sedangkan seluruh proses inferensi model AI (deteksi objek, estimasi jarak, pengenalan wajah, OCR, pengenalan suara, dan LLM) dijalankan pada lapisan native Android (Kotlin/Java) agar dapat mengakses kamera, mikrofon, dan runtime inferensi (ONNX Runtime, TensorFlow Lite, whisper.cpp, LiteRT-LM) secara efisien.

### b. Fungsi-Fungsi Software

Aplikasi IRIS memiliki tujuh fungsi utama. Untuk fungsi yang memiliki algoritma khusus (proses pengambilan keputusan bertingkat, threshold numerik, atau validasi berlapis), disertakan flowchart guna memperjelas alur logika.

---

#### 1. Perintah Suara (Voice Command Routing)

Fungsi ini menangkap ucapan pengguna melalui mikrofon, mengubahnya menjadi teks menggunakan model Whisper tiny secara lokal, lalu memetakan teks tersebut ke salah satu fungsi aplikasi. Proses terdiri dari tiga tahap: (1) deteksi ujung ucapan (*endpoint detection*) berbasis energi sinyal audio untuk menentukan kapan pengguna mulai dan berhenti berbicara, (2) transkripsi audio menjadi teks oleh Whisper, dan (3) pencocokan kata kunci pada teks transkrip untuk menentukan perintah (`pindai`, `tulisan`, `keluarga`, `jarak`, `rupiah`, `jelaskan foto`, `ulangi`, `berhenti`).

Deteksi ujung ucapan memakai *noise floor* adaptif: ambang batas energi suara dihitung relatif terhadap tingkat kebisingan latar yang terus diperbarui, dan ucapan dianggap selesai setelah keheningan sekitar 1,1 detik terdeteksi, dengan batas maksimum rekaman 30 detik dan batas diam awal 8 detik (jika pengguna tidak mulai berbicara sama sekali).

**Flowchart: Alur Perintah Suara**

![Flowchart Perintah Suara](kiro-artifact://ebb40779-fac7-4d0c-8dc6-111133231f47)

---

#### 2. Deteksi dan Deskripsi Objek

Fungsi ini menangkap frame dari live camera feed, menjalankan inferensi model YOLOv8n (601 kelas Open Images V7) melalui ONNX Runtime, lalu mendekode hasil mentah model menjadi daftar objek beserta posisi relatifnya (kiri/depan/kanan) untuk dinarasikan melalui TTS. Algoritma khusus terletak pada proses decoding output model (8400 kandidat anchor) dan Non-Maximum Suppression (NMS) class-agnostic untuk menghilangkan deteksi duplikat/tumpang tindih, dibatasi maksimal 10 objek per frame dengan ambang keyakinan (confidence threshold) 0,4 dan ambang IoU 0,5.

**Flowchart: Alur Deteksi Objek**

![Flowchart Deteksi Objek](kiro-artifact://0be4b570-4931-42aa-8497-0871c58da813)

---

#### 3. Estimasi Jarak

Fungsi ini memperkirakan jarak objek dalam meter menggunakan model YOLO26n-depth. Untuk menjaga keandalan hasil pada perangkat mobile, sistem tidak hanya mengandalkan satu kali pembacaan, melainkan menerapkan validasi berlapis: (1) pada level satu frame, hanya area 40% tengah bounding box (ROI) yang disampel untuk menghindari tepi objek/background, dan pembacaan ROI ditolak jika variasi nilai kedalamannya terlalu besar; (2) pada level lintas waktu, sistem mengambil tiga pembacaan berturut-turut dan mencocokkan objek antar-frame berdasarkan kelas dan IoU, kemudian hanya menerima hasil jika ketiga pembacaan tersebut konsisten (selisih terhadap median dalam batas toleransi adaptif).

**Flowchart: Alur Estimasi Jarak**

![Flowchart Estimasi Jarak](kiro-artifact://dab7549d-9781-40cd-b498-3a195a551163)

---

#### 4. Pembacaan Nominal Uang Rupiah

Fungsi ini memakai hasil OCR umum (ML Kit Text Recognition) yang sama dengan mode "Tulisan", namun diproses lebih lanjut dengan aturan pencocokan khusus Rupiah. Algoritma memvalidasi bahwa hasil OCR memuat frasa "BANK INDONESIA" dan kata "RUPIAH", mengekstrak nominal dalam bentuk angka (misalnya "50.000") dan dalam bentuk tulisan huruf (misalnya "lima puluh ribu rupiah") secara terpisah, lalu **mensyaratkan keduanya cocok pada nominal yang sama** sebagai mekanisme validasi silang untuk mengurangi risiko salah baca OCR. Sistem menolak hasil jika ditemukan lebih dari satu kandidat nominal (indikasi beberapa lembar uang tercampur dalam bidikan kamera) dan secara eksplisit menyatakan bahwa fitur ini hanya membaca tulisan nominal, bukan memverifikasi keaslian uang.

**Flowchart: Alur Pembacaan Rupiah**

![Flowchart Pembacaan Rupiah](kiro-artifact://5196b0cb-aea8-4b2b-8387-532373690b92)

---

#### 5. Pengenalan Wajah Keluarga

Fungsi ini mendeteksi hingga tiga wajah dalam frame menggunakan ML Kit Face Detection, kemudian untuk setiap wajah dilakukan face alignment berdasarkan posisi mata, ekstraksi embedding 192 dimensi menggunakan model MobileFaceNet, dan pencocokan dengan profil keluarga tersimpan melalui cosine similarity. Algoritma khusus meliputi validasi kualitas wajah sebelum inferensi (ukuran minimum, sudut kepala, kecerahan pencahayaan) serta keputusan identitas berbasis dua ambang batas: skor kemiripan tertinggi harus melewati threshold (0,72) **dan** memiliki margin yang cukup (0,08) terhadap kandidat kedua, untuk mencegah kesalahan identifikasi ketika dua profil memiliki kemiripan yang berdekatan.

**Flowchart: Alur Pengenalan Wajah**

![Flowchart Pengenalan Wajah](kiro-artifact://4efb4df0-8778-4f97-a342-f97fae3237ff)

---

#### 6. Pertanyaan dengan Qwen AI Lokal (Tool Routing)

Fungsi ini menerima pertanyaan lisan pengguna (melalui pipeline suara yang sama seperti fungsi 1) dan menjawabnya menggunakan model Qwen3.5-0.8B yang berjalan lokal via runtime LiteRT-LM. Untuk pertanyaan yang jelas membutuhkan observasi kamera langsung (misalnya "di depan saya ada apa?" atau "bacakan tulisan ini"), sistem menggunakan *fast-path* berbasis pencocokan pola teks (regex) yang langsung memicu alat `detect_objects` atau `read_text` **tanpa memanggil LLM**, sehingga jawaban lebih cepat dan tidak berisiko "berhalusinasi". Untuk pertanyaan umum lainnya, teks diteruskan ke Qwen; jika model memutuskan perlu observasi kamera, model mengeluarkan permintaan alat dalam format JSON yang divalidasi sebelum dieksekusi, dan hasil observasi kamera dinarasikan langsung tanpa diproses ulang oleh LLM.

**Flowchart: Alur Tool Routing Qwen**

![Flowchart Tool Routing Qwen](kiro-artifact://e013e49b-ec04-4888-84a8-ae65693e266f)

---

#### 7. Aksesibilitas dan Antarmuka Audio

Fungsi ini bukan proses algoritmik pengenalan pola, melainkan lapisan pendukung aksesibilitas yang memastikan seluruh fungsi di atas dapat diakses tanpa bantuan visual: keluaran suara (TTS) Bahasa Indonesia offline untuk setiap hasil, integrasi label semantik dengan TalkBack, tombol "Ulangi" untuk mengulang narasi hasil terakhir, tombol "Berhenti" untuk membatalkan proses yang sedang berjalan (perekaman, inferensi, atau pembacaan), serta panduan penggunaan yang dapat dibacakan. Mekanisme `NarrationGate` mencegah narasi yang basi (lebih dari 5 detik sejak frame diambil) atau duplikat diucapkan berulang dalam jendela waktu singkat, dengan durasi cooldown yang menyesuaikan panjang teks agar TTS sempat menyelesaikan ucapan sebelumnya.

### c. Kebutuhan Teknologi

| Kategori | Teknologi | Keterangan |
| --- | --- | --- |
| Bahasa pemrograman (UI) | Dart (Flutter 3.47.4) | Antarmuka, orkestrasi perintah, narasi teks |
| Bahasa pemrograman (native) | Kotlin, Java | Kamera, inferensi model, penyimpanan, JNI |
| Bahasa pemrograman (native lanjutan) | C/C++ | Binding JNI untuk whisper.cpp |
| Runtime inferensi objek & jarak | ONNX Runtime Mobile | Menjalankan YOLOv8n dan YOLO26n-depth |
| Runtime inferensi wajah | TensorFlow Lite | Menjalankan MobileFaceNet |
| Runtime inferensi suara | whisper.cpp v1.8.3 (JNI) | Transkripsi Whisper tiny multilingual |
| Runtime inferensi LLM | LiteRT-LM 0.17.0 (CPU) | Menjalankan Qwen3.5-0.8B INT8 |
| OCR & deteksi wajah | Google ML Kit (Text Recognition, Face Detection) | Berjalan on-device, tanpa jaringan |
| Kamera | CameraX (Android Jetpack) | Live camera feed, frame bersama antar-fitur |
| Text-to-Speech | Android TTS Engine | Suara Bahasa Indonesia offline |
| Penyimpanan terenkripsi | Android Keystore | Menyimpan profil wajah keluarga |
| Manajemen paket & build | Gradle 9.3.1, Android SDK 36, NDK 28.2.13676358 | Build APK release ARM64 |
| Kontrol versi model | `models.lock.json` (checksum SHA-256) | Verifikasi integritas model saat build & runtime |
| Basis data | Tidak menggunakan RDBMS/SQL | Data profil keluarga disimpan sebagai JSON terenkripsi di local storage, bukan pada database relasional |
