# 3.2.1 Analisis Sistem yang Berjalan dan Perbandingan Aplikasi Sejenis

## Pendahuluan

Sebelum mengembangkan sistem IRIS, perlu dilakukan analisis terhadap sistem-sistem yang telah ada sebelumnya dan perbandingan dengan aplikasi-aplikasi sejenis yang telah ada di pasaran. Analisis ini bertujuan untuk mengidentifikasi keunggulan, keterbatasan, dan celah (gap) yang dapat diisi oleh IRIS. Dengan pemahaman mendalam tentang lanskap aplikasi aksesibilitas visual yang sudah ada, peneliti dapat memposisikan IRIS sebagai solusi inovatif yang memberikan nilai tambah bagi pengguna tunanetra di Indonesia.

## Analisis Sistem Pendahulu (Versi IRIS Sebelumnya)

Aplikasi IRIS telah mengalami evolusi melalui beberapa versi sebelum mencapai versi 0.5.0 saat ini. Versi-versi sebelumnya (0.2.0 hingga 0.4.0) telah membangun fondasi teknologi dan pengalaman pengguna yang menjadi dasar pengembangan versi terbaru. Pada fase awal pengembangan, fokus utama adalah pada implementasi fitur-fitur dasar seperti deteksi objek menggunakan model YOLO yang lebih besar dan depth estimation menggunakan kombinasi dua model Depth Anything V2. Namun, pendekatan ini menghasilkan beberapa keterbatasan signifikan dalam hal ukuran model dan kecepatan inferensi di perangkat dengan spesifikasi terbatas.

Iterasi pengembangan menunjukkan bahwa penggunaan model yang lebih besar (seperti YOLOv8m atau YOLOv8l) menghasilkan akurasi yang lebih tinggi tetapi dengan trade-off yang signifikan dalam hal ukuran model dan konsumsi sumber daya komputasi. Selain itu, penggunaan dua model depth secara bersamaan meningkatkan latensi inferensi secara drastis. Berdasarkan pembelajaran dari versi-versi sebelumnya, pengembangan versi 0.5.0 mengadopsi strategi optimasi yang lebih agresif: menggunakan model-model yang lebih ringan (YOLOv8n untuk deteksi objek, YOLO26n-depth untuk estimasi jarak tunggal) dengan tetap mempertahankan akurasi yang dapat diterima. Optimasi ini termasuk teknik quantization ke INT8 untuk model Qwen dan penggunaan runtime LiteRT-LM yang lebih efisien.

Pengalaman pengguna dari versi sebelumnya juga menginformasikan desain antarmuka versi 0.5.0. Feedback awal menunjukkan bahwa pengguna tunanetra membutuhkan sistem perintah suara yang lebih responsif dan narasi output yang lebih konsisten dan jelas. Oleh karena itu, versi 0.5.0 mengintegrasikan Whisper tiny untuk pengenalan suara dengan endpoint detection berbasis energi yang lebih akurat, serta merancang ulang mekanisme narasi output untuk mengurangi redundansi dan meningkatkan kejelasan informasi.

## Perbandingan dengan Aplikasi Aksesibilitas Visual Sejenis

Untuk mengkontekstualisasikan posisi IRIS dalam ekosistem aplikasi aksesibilitas, perlu dilakukan perbandingan dengan beberapa aplikasi sejenis yang tersedia di pasaran. Analisis ini mencakup aplikasi-aplikasi yang ditujukan untuk membantu pengguna tunanetra dalam melakukan aktivitas visual.

### 1. Google Lookout

Google Lookout adalah aplikasi aksesibilitas yang dikembangkan oleh Google untuk membantu pengguna tunanetra dan low vision dalam navigasi dan interaksi dengan lingkungan visual. Aplikasi ini tersedia di Google Play Store dan kompatibel dengan perangkat Android. Fitur-fitur utama Google Lookout mencakup kemampuan mengenali objek di sekitar pengguna, membaca teks dari dokumen (document mode), navigasi di tempat publik (navigation mode), dan shopping assistance untuk membantu pengguna berbelanja.

Keunggulan Google Lookout adalah aksesibilitas yang telah teruji dan terintegrasi baik dengan ekosistem Android dan layanan Google. Aplikasi ini menawarkan akurasi yang tinggi untuk deteksi objek dan pembacaan teks karena didukung oleh infrastruktur cloud Google. Selain itu, antarmuka sudah dirancang dengan prinsip aksesibilitas yang solid dan kompatibel dengan TalkBack serta screen reader lainnya.

Namun, Google Lookout memiliki beberapa keterbatasan yang signifikan. Pertama, aplikasi ini sangat bergantung pada koneksi internet karena sebagian besar pemrosesan dilakukan di cloud. Di Indonesia, di mana infrastruktur internet tidak merata, ketergantungan pada cloud menjadi hambatan serius. Kedua, aplikasi ini tidak dirancang khusus untuk kasus penggunaan Indonesia, sehingga beberapa fitur seperti pembacaan nominal uang tidak mendukung Rupiah. Ketiga, Google Lookout lebih fokus pada navigasi dan document scanning, sementara fitur-fitur seperti pengenalan wajah keluarga dan pertanyaan berbasis AI tidak tersedia dalam platform ini.

### 2. Microsoft Seeing AI

Microsoft Seeing AI adalah aplikasi aksesibilitas lain yang dikembangkan oleh Microsoft untuk membantu pengguna tunanetra dan low vision dalam berbagai aktivitas. Aplikasi ini tersedia untuk platform iOS dan Android, menawarkan fitur-fitur seperti photo capture untuk mengidentifikasi objek, scene dan text recognition, pembacaan dokumen, pengenalan wajah, dan bahkan kemampuan untuk membaca currency.

Keunggulan Microsoft Seeing AI terletak pada komplementaritas fitur-fiturnya dan kemampuan mengenali mata uang internasional. Aplikasi ini juga menggunakan teknologi AI yang canggih dari Microsoft Azure, memberikan akurasi yang tinggi untuk berbagai tugas. Selain itu, interface sudah dirancang dengan mempertimbangkan kebutuhan aksesibilitas pengguna tunanetra.

Namun, Microsoft Seeing AI juga memiliki keterbatasan signifikan. Pertama, sebagian besar fitur premium memerlukan subscription berbayar, menjadikan aplikasi ini tidak terjangkau bagi pengguna di negara berkembang. Kedua, seperti halnya Google Lookout, Seeing AI juga sangat bergantung pada koneksi internet karena pemrosesan dilakukan di cloud. Ketiga, fitur pengenalan mata uang fokus pada mata uang internasional dan tidak optimal untuk Rupiah Indonesia. Keempat, aplikasi ini tidak memiliki fitur pertanyaan berbasis AI generatif yang dapat memberikan penjelasan kontekstual tentang objek yang terdeteksi.

### 4. KNFB Reader

KNFB Reader (Kurzweil National Federation of the Blind) adalah aplikasi yang dikembangkan secara khusus untuk membantu pengguna tunanetra membaca dokumen. Aplikasi ini terkenal untuk kemampuan OCR (Optical Character Recognition) yang sangat akurat dan support terhadap berbagai bahasa, termasuk bahasa non-Latin seperti Arabic dan Hebrew. KNFB Reader tersedia di iOS dan Android dengan biaya lisensi yang cukup tinggi.

Keunggulan KNFB Reader adalah akurasi OCR yang superior dan dukungan bahasa yang luas. Aplikasi ini telah dioptimalkan selama bertahun-tahun dan menjadi standar industri dalam pembacaan dokumen untuk pengguna tunanetra. Integrasi dengan berbagai layanan cloud juga memberikan fleksibilitas dalam memproses dokumen.

Keterbatasan KNFB Reader adalah fokusnya yang sempit hanya pada pembacaan dokumen, tidak mencakup fitur-fitur lain seperti deteksi objek atau pengenalan wajah. Biaya lisensi yang tinggi membuat aplikasi ini tidak terjangkau bagi mayoritas pengguna di negara berkembang. Selain itu, aplikasi ini juga bergantung pada koneksi internet untuk sebagian besar fiturnya. Dukungan bahasa Indonesia juga belum optimal.

### 5. Be My Eyes dengan Fitur Be My AI

Be My Eyes adalah aplikasi aksesibilitas yang menawarkan dua model layanan berbeda: koneksi dengan volunteer manusia (Be My Eyes Original) dan bantuan berbasis AI generatif (Be My AI). Be My Eyes Original menghubungkan pengguna tunanetra dengan volunteer sukarelawan melalui video call untuk mendapatkan bantuan real-time dalam mengidentifikasi objek atau membaca teks. Sementara itu, Be My AI adalah fitur terbaru yang mengintegrasikan teknologi AI generatif untuk memberikan deskripsi lingkungan sekitar pengguna tunanetra tanpa perlu menunggu volunteer online.

Fitur Be My AI dalam Be My Eyes menggunakan model large language model (LLM) generatif untuk menganalisis foto yang diambil pengguna dan memberikan deskripsi detail tentang lingkungan sekitar. Keunggulan dari Be My AI adalah kemudahan penggunaan yang sangat intuitif (cukup ambil foto dan tunggu hasil), akurasi deskripsi yang tinggi berkat teknologi AI generatif terdepan dari OpenAI atau model sejenis, dan kombinasi fleksibel antara layanan AI otomatis (Be My AI) dan volunteer manusia (Be My Eyes Original). Aplikasi ini juga tersedia gratis untuk pengguna dengan fitur dasar, menawarkan subscription opsional untuk akses unlimited dan fitur premium.

Namun, Be My AI memiliki beberapa keterbatasan signifikan yang perlu dicatat. Pertama, tidak ada kemampuan deteksi real-time seperti yang dimiliki aplikasi-aplikasi lain. Pengguna harus mengambil foto secara manual dan menunggu AI untuk memproses serta memberikan hasil. Ini berbeda dengan aplikasi-aplikasi seperti Google Lookout atau IRIS yang dapat memberikan deteksi kontinyu dari live camera feed, memungkinkan pengguna mendapatkan informasi secara dinamis saat mereka bergerak atau mengeksplorasi lingkungan. Kedua, hasil deteksi disajikan dalam bentuk teks panjang yang merupakan narasi deskriptif dari AI generatif, bukan hasil terstruktur dari model deteksi objek yang spesifik. Output yang panjang dan naratif ini dapat membuat informasi menjadi kurang efisien untuk diakses dalam skenario real-time, terutama ketika pengguna membutuhkan informasi spesifik dengan cepat (misalnya, "Ada berapa orang di ruangan ini?" atau "Di mana pintu keluar?"). Ketiga, Be My AI memerlukan koneksi internet untuk berfungsi, karena pemrosesan AI dilakukan di cloud. Keempat, fitur Be My AI menggunakan model subscription, sehingga akses gratis terbatas dan pengguna di negara berkembang mungkin kesulitan membayar untuk akses penuh. Kelima, dukungan bahasa Indonesia masih terbatas; fokus utama adalah pada bahasa Inggris dan beberapa bahasa Eropa.

### 6. Accessibility Services dari Android Native

Android menyediakan beberapa accessibility services bawaan yang dapat membantu pengguna tunanetra, termasuk TalkBack untuk screen reading, Voice Control untuk kontrol suara, dan Live Transcribe untuk transkripsi real-time. Layanan-layanan ini terintegrasi secara native dengan sistem operasi Android dan tersedia gratis untuk semua pengguna.

Keunggulan dari accessibility services bawaan Android adalah ketersediaannya yang universal (gratis), integrasi yang mendalam dengan sistem operasi, dan update yang konsisten dari Google. Namun, layanan-layanan ini adalah alat-alat dasar yang belum memiliki kemampuan spesifik seperti deteksi objek atau pembacaan teks yang canggih. Mereka berfungsi lebih sebagai enabler untuk aksesibilitas umum daripada solusi khusus untuk vision assistance.

## Analisis Gap dan Posisi IRIS

Berdasarkan perbandingan dengan aplikasi-aplikasi sejenis yang ada, IRIS memiliki positioning yang unik di pasar. Analisis gap menunjukkan beberapa celah signifikan yang dapat diisi oleh IRIS:

**Gap Pertama: Offline-First Architecture**. Sebagian besar aplikasi aksesibilitas visual yang ada (Google Lookout, Microsoft Seeing AI, KNFB Reader) bergantung pada koneksi internet untuk pemrosesan cloud. Di Indonesia, di mana ketersediaan internet masih tidak merata, terutama di area perkotaan menengah dan pinggiran, ketergantungan pada cloud menjadi hambatan serius untuk aksesibilitas. IRIS mengatasi gap ini dengan mengimplementasikan semua pemrosesan AI secara lokal di perangkat, memastikan bahwa aplikasi dapat berfungsi secara offline dan memberikan aksesibilitas yang tidak tergantung pada kualitas atau ketersediaan koneksi internet.

**Gap Kedua: Lokalisasi untuk Indonesia**. Sebagian besar aplikasi aksesibilitas visual dikembangkan oleh perusahaan besar dengan fokus pasar global (Amerika, Eropa, Asia Timur). Lokalisasi untuk konteks Indonesia, khususnya dalam aspek seperti pembacaan Rupiah, recognition perintah suara Bahasa Indonesia, dan TTS Bahasa Indonesia, masih sangat terbatas pada aplikasi-aplikasi yang ada. IRIS dirancang dengan fokus khusus pada kebutuhan pengguna Indonesia, termasuk implementasi pembacaan nominal Rupiah, support penuh untuk Bahasa Indonesia dalam speech recognition dan text-to-speech, serta pertanyaan berbasis AI dalam Bahasa Indonesia.

**Gap Ketiga: Affordability dan Open Development**. Aplikasi aksesibilitas visual yang sudah ada, terutama yang dari perusahaan besar, seringkali memerlukan subscription atau lisensi berbayar yang tidak terjangkau bagi pengguna di negara berkembang. IRIS dikembangkan sebagai prototipe penelitian yang dapat diakses gratis, dan source code-nya dapat dipelajari dan dikembangkan lebih lanjut oleh komunitas peneliti dan developer. Pendekatan ini membuat teknologi aksesibilitas lebih accessible secara ekonomis dan mendorong inovasi berkelanjutan.

**Gap Keempat: Integrated AI-Assisted Question Answering**. Sementara aplikasi-aplikasi sejenis fokus pada pendeteksian dan deskripsi objek yang terpisah, IRIS mengintegrasikan model AI generatif (Qwen) yang dapat menjawab pertanyaan kontekstual tentang lingkungan visual pengguna. Fitur ini memungkinkan interaksi yang lebih natural dan memberikan informasi yang lebih kaya konteks, melampaui sekadar deskripsi objek.

**Gap Kelima: Privacy-by-Design dan Local Data Retention**. Sebagian besar aplikasi aksesibilitas cloud-based mengumpulkan data pengguna (foto, metadata) untuk keperluan processing dan improvement algorithm. IRIS menerapkan prinsip privacy-by-design di mana foto kamera tidak disimpan, backup dinonaktifkan, dan profil keluarga disimpan terenkripsi secara lokal menggunakan Android Keystore, memberikan kontrol penuh kepada pengguna atas data mereka.

## Kesimpulan Analisis

Analisis sistem yang berjalan dan perbandingan dengan aplikasi sejenis menunjukkan bahwa IRIS memiliki positioning yang unik dan melayani celah signifikan dalam ekosistem aplikasi aksesibilitas visual. Sementara aplikasi-aplikasi besar seperti Google Lookout dan Microsoft Seeing AI menawarkan akurasi yang tinggi dan fitur-fitur yang lengkap, mereka tidak optimal untuk konteks Indonesia karena bergantung pada internet, tidak terlokalisasi, dan tidak terjangkau bagi mayoritas pengguna. IRIS mengatasi keterbatasan-keterbatasan ini melalui arsitektur offline-first, lokalisasi Indonesia, fokus pada privacy, dan integrasi AI generatif, sekaligus mempertahankan akurasi yang dapat diterima melalui pemilihan model yang tepat dan optimasi yang strategis.

Meskipun demikian, IRIS masih merupakan prototipe penelitian dan tidak diposisikan sebagai pengganti komersial dari aplikasi-aplikasi besar yang ada. Nilai utama IRIS adalah sebagai platform investigasi untuk memahami kebutuhan pengguna tunanetra di Indonesia, mendemonstrasikan feasibility dari pendekatan offline-first, dan menyediakan blueprint untuk pengembangan solusi aksesibilitas visual yang lebih terjangkau, terlokalisasi, dan privacy-respecting di masa depan.
