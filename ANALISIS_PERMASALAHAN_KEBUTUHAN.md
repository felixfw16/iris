# 3.2.2 Analisis Permasalahan dan Kebutuhan

## Pendahuluan

Analisis permasalahan dan kebutuhan merupakan fase kritis dalam pengembangan sistem yang berpusat pada pengguna. Fase ini melibatkan identifikasi mendalam tentang masalah-masalah yang dihadapi pengguna tunanetra dalam kehidupan sehari-hari, hambatan-hambatan yang mereka alami saat menggunakan teknologi yang ada, serta kebutuhan-kebutuhan spesifik yang belum terpenuhi. Melalui analisis ini, peneliti dapat memahami konteks penggunaan aplikasi, prioritas fitur yang sebenarnya penting, dan constraint teknis maupun sosial yang mempengaruhi implementasi solusi. Analisis permasalahan dan kebutuhan ini menjadi fondasi untuk perancangan dan implementasi IRIS yang lebih sesuai dengan realitas pengguna.

## Permasalahan Utama Pengguna Tunanetra

### Ketergantungan pada Pendamping

Permasalahan pertama dan paling fundamental yang dihadapi pengguna tunanetra adalah ketergantungan tinggi pada pendamping atau caregiver untuk melakukan aktivitas-aktivitas yang memerlukan informasi visual. Dalam kehidupan sehari-hari, pengguna tunanetra memerlukan bantuan untuk mengidentifikasi objek di sekitar mereka, membaca dokumen, membedakan nominal uang, mengenali wajah orang-orang di sekitar mereka, serta memperkirakan jarak untuk navigasi. Ketergantungan ini membatasi kemandirian, privasi, dan kebebasan pengguna tunanetra. Contohnya, ketika ingin berbelanja sendiri, pengguna tunanetra perlu membawa pendamping untuk membaca label produk, membedakan nominal uang, dan memastikan mereka mengambil produk yang tepat. Ketika menerima tamu, pengguna tunanetra perlu bantuan untuk mengidentifikasi siapa yang datang, padahal mereka mungkin sudah pernah bertemu orang tersebut sebelumnya. Ketergantungan ini tidak hanya membatasi kemandirian tetapi juga menciptakan beban emosional dan sosial bagi pengguna tunanetra, di mana mereka merasa menjadi beban bagi orang-orang di sekitar mereka.

### Keterbatasan Akses Teknologi Aksesibilitas

Permasalahan kedua adalah keterbatasan akses terhadap teknologi aksesibilitas yang berkualitas. Aplikasi-aplikasi aksesibilitas visual yang sudah ada di pasaran, seperti Google Lookout, Microsoft Seeing AI, dan Be My Eyes, memiliki beberapa hambatan akses yang signifikan. Pertama, aplikasi-aplikasi ini seringkali memerlukan koneksi internet yang stabil dan cepat untuk berfungsi. Di Indonesia, khususnya di area-area perkotaan menengah dan pinggiran, kualitas dan ketersediaan koneksi internet masih tidak stabil. Pengguna tunanetra yang hidup di daerah dengan koneksi internet terbatas tidak dapat memanfaatkan aplikasi-aplikasi ini secara optimal. Kedua, aplikasi-aplikasi tersebut sering kali memerlukan biaya subscription yang tidak terjangkau bagi mayoritas pengguna di negara berkembang. Meskipun beberapa menawarkan versi gratis terbatas, fitur-fitur penting sering kali hanya tersedia dalam paket premium berbayar. Ketiga, aplikasi-aplikasi tersebut tidak didesain khusus untuk konteks Indonesia, sehingga fitur-fitur penting seperti pembacaan nominal Rupiah, dukungan Bahasa Indonesia yang penuh, dan pemahaman konteks lokal masih sangat terbatas.

### Keterbatasan Model Kognitif dan Efisiensi Informasi

Permasalahan ketiga adalah keterbatasan dalam cara informasi disajikan kepada pengguna. Aplikasi-aplikasi seperti Be My AI yang menggunakan AI generatif untuk memberikan deskripsi lingkungan menghasilkan output berupa narasi panjang yang menggabungkan banyak informasi dalam satu deskripsi. Meskipun narasi ini kaya konteks, pendekatan ini memiliki keterbatasan kognitif signifikan. Ketika pengguna hanya membutuhkan informasi spesifik seperti "Ada berapa orang di ruangan ini?" atau "Di mana pintu keluar?", mereka harus mendengarkan seluruh narasi panjang untuk menemukan informasi tersebut. Hal ini tidak efisien dan membuat pengalaman pengguna menjadi frustrating. Selain itu, narasi yang terlalu panjang dapat mengakibatkan cognitive overload, di mana pengguna kesulitan memproses dan mengingat semua informasi yang diberikan. Output yang tidak terstruktur juga membuat sulit bagi pengguna untuk fokus pada informasi yang paling relevan untuk konteks mereka saat itu.

### Kurangnya Deteksi Real-Time untuk Navigasi

Permasalahan keempat adalah kurangnya kemampuan deteksi real-time yang kontinyu dari lingkungan pengguna. Aplikasi-aplikasi berbasis photo-based analysis seperti Be My AI dan beberapa fitur di aplikasi lain memerlukan pengguna untuk secara manual mengambil foto, menunggu hasil analisis, lalu mengambil foto lagi untuk mendapatkan informasi tentang lingkungan yang berubah. Untuk pengguna tunanetra yang sedang bernavigasi dalam lingkungan yang dinamis (seperti berjalan di jalan umum, berbelanja di toko, atau berada di area yang ramai), pendekatan manual ini tidak praktis dan membuat navigasi menjadi lambat dan tidak efisien. Pengguna membutuhkan sistem yang dapat memberikan informasi secara kontinyu dan responsif saat mereka bergerak, sehingga mereka dapat membuat keputusan navigasi dengan cepat dan aman.

### Isu Privasi dan Keamanan Data

Permasalahan kelima adalah isu privasi dan keamanan data yang dihasilkan dari penggunaan aplikasi-aplikasi cloud-based. Mayoritas aplikasi aksesibilitas visual cloud-based mengumpulkan data pengguna berupa foto dan metadata untuk keperluan pemrosesan dan peningkatan algoritma. Be My Eyes Original bahkan menyimpan data untuk keperluan volunteer coordination. Pengguna tunanetra mungkin merasa khawatir tentang keamanan dan privasi foto mereka, terutama jika foto tersebut mengandung informasi sensitif tentang lokasi mereka atau orang-orang di sekitar mereka. Di samping itu, data yang disimpan di cloud juga rentan terhadap pelanggaran keamanan atau akses tidak sah. Untuk pengguna di Indonesia yang memiliki pemahaman terbatas tentang bagaimana data mereka digunakan, isu privasi ini menjadi hambatan signifikan dalam adopsi teknologi aksesibilitas.

### Kurangnya Dukungan Bahasa Indonesia

Permasalahan keenam adalah kurangnya dukungan bahasa Indonesia yang komprehensif dalam aplikasi-aplikasi aksesibilitas visual yang ada. Meskipun Android menyediakan TTS Indonesia dan TalkBack mendukung Bahasa Indonesia, aplikasi-aplikasi pihak ketiga seperti Google Lookout, Microsoft Seeing AI, dan Be My AI memiliki dukungan Bahasa Indonesia yang terbatas. Label-label dalam aplikasi, pesan-pesan sistem, dan hasil deteksi sering kali masih dalam Bahasa Inggris atau bahasa lain. Untuk pengguna tunanetra yang hanya fasih berbahasa Indonesia dan tidak lancar berbahasa Inggris, hal ini menciptakan hambatan komunikasi yang signifikan dan membuat aplikasi menjadi lebih sulit untuk digunakan. Selain itu, model speech recognition dan AI generatif dalam aplikasi-aplikasi tersebut sering kali tidak dioptimalkan untuk Bahasa Indonesia, menghasilkan akurasi pengenalan suara dan pemahaman konteks yang lebih rendah untuk pengguna Indonesia.

### Keterbatasan Fitur untuk Kebutuhan Spesifik Pengguna Tunanetra Indonesia

Permasalahan ketujuh adalah ketiadaan atau keterbatasan fitur-fitur yang spesifik dirancang untuk memenuhi kebutuhan unik pengguna tunanetra Indonesia. Sebagai contoh, tidak ada aplikasi yang dirancang khusus untuk membaca nominal Rupiah Indonesia dengan baik. Aplikasi-aplikasi yang ada fokus pada mata uang internasional dan tidak optimal untuk mata uang lokal. Fitur pengenalan wajah juga umumnya dirancang untuk security purposes (autentikasi) bukan untuk identifikasi personal dalam konteks keluarga atau lingkungan sosial pengguna. Fitur estimasi jarak yang dapat membantu pengguna tunanetra dalam navigasi juga tidak tersedia di mayoritas aplikasi yang ada. Ketiadaan fitur-fitur spesifik ini berarti pengguna tunanetra di Indonesia tidak dapat memanfaatkan teknologi untuk mengatasi masalah-masalah mereka yang paling urgent.

## Kebutuhan Fungsional Pengguna

### Kebutuhan akan Deteksi Objek Real-Time

Pengguna tunanetra memerlukan sistem yang dapat mendeteksi objek di sekitar mereka secara real-time dan kontinyu dari live camera feed. Sistem ini harus mampu mengidentifikasi berbagai jenis objek (furniture, peralatan, orang, dll), memberikan informasi tentang posisi relatif objek (kiri, depan, kanan), dan memberikan informasi tambahan yang relevan seperti jarak atau ukuran objek. Output dari deteksi ini harus dalam bentuk yang dapat diakses secara audio dan ringkas, sehingga pengguna dapat dengan cepat memahami informasi tanpa perlu mendengarkan narasi panjang. Kebutuhan ini penting untuk membantu pengguna dalam navigasi lingkungan yang aman dan untuk mengidentifikasi objek yang relevan dengan aktivitas mereka saat itu.

### Kebutuhan akan Pembacaan Teks Akurat

Pengguna tunanetra memerlukan sistem OCR yang akurat dan responsif untuk membaca teks dari berbagai sumber seperti dokumen tercetak, label produk, papan nama, dan materi tertulis lainnya. Sistem ini harus dapat menangani teks dengan berbagai ukuran, format, dan pencahayaan. Output harus disajikan dalam bentuk audio yang jelas sehingga pengguna dapat mendengarkan teks yang dibaca. Kebutuhan akan pembacaan teks yang akurat ini adalah kebutuhan fundamental untuk akses informasi dan kemandiran pengguna tunanetra.

### Kebutuhan akan Sistem Pembacaan Uang Rupiah

Pengguna tunanetra Indonesia memerlukan sistem khusus untuk membaca nominal uang Rupiah dengan akurat sehingga mereka dapat melakukan transaksi keuangan secara mandiri. Sistem ini harus dapat mengidentifikasi jenis uang (pecahan berapa), membaca nominal dalam bentuk angka dan huruf, dan memberikan konfirmasi kepada pengguna. Kebutuhan akan sistem pembacaan uang ini sangat penting untuk meningkatkan kemandirian pengguna tunanetra dalam aktivitas ekonomi sehari-hari seperti berbelanja, membayar, dan mengelola uang mereka.

### Kebutuhan akan Pengenalan Wajah untuk Koneksi Sosial

Pengguna tunanetra memerlukan sistem pengenalan wajah yang dapat membantu mereka mengidentifikasi anggota keluarga dan orang-orang terdekat mereka. Sistem ini dirancang bukan untuk security purposes tetapi untuk social connection purposes. Pengguna dapat mendaftarkan foto anggota keluarga mereka, dan ketika sistem mendeteksi wajah yang cocok, sistem akan memberitahu pengguna siapa orang tersebut. Kebutuhan akan fitur ini adalah untuk meningkatkan koneksi sosial pengguna tunanetra dan mengurangi ketergantungan pada pendamping untuk mengidentifikasi orang-orang terdekat mereka.

### Kebutuhan akan Estimasi Jarak Akurat

Pengguna tunanetra memerlukan sistem yang dapat memperkirakan jarak objek dalam meter dengan akurasi yang dapat diterima. Informasi jarak ini penting untuk navigasi, perencanaan gerakan, dan keselamatan. Sistem harus dapat memberikan informasi jarak dalam rentang 0.5 hingga 5 meter dengan konsistensi yang baik. Output jarak harus disajikan dalam bentuk audio yang jelas dan dapat dipercaya oleh pengguna.

### Kebutuhan akan Perintah Suara Bahasa Indonesia

Pengguna tunanetra memerlukan sistem yang dapat mengenali dan merespons perintah suara dalam Bahasa Indonesia. Sistem ini harus mampu mengenali berbagai variasi pronunsiasi dan aksen lokal. Perintah-perintah utama seperti "pindai", "tulisan", "jarak", "rupiah", dll harus dapat dikenali dengan akurat. Kebutuhan akan perintah suara dalam Bahasa Indonesia ini penting untuk membuat aplikasi accessible bagi pengguna Indonesia yang tidak fasih berbahasa Inggris.

### Kebutuhan akan Pertanyaan Berbasis AI Kontekstual

Pengguna tunanetra memerlukan sistem yang dapat menjawab pertanyaan spesifik mereka tentang lingkungan visual. Misalnya, pengguna dapat bertanya "Ada berapa orang di ruangan ini?", "Di mana pintu keluar?", "Apa jenis furniture ini?", dll. Sistem harus dapat memahami pertanyaan dalam Bahasa Indonesia dan memberikan jawaban yang akurat berdasarkan informasi visual yang terdeteksi. Kebutuhan akan AI kontekstual ini penting untuk memberikan interaksi yang lebih natural dan membantu pengguna mendapatkan informasi spesifik yang mereka butuhkan.

## Kebutuhan Non-Fungsional Pengguna

### Kebutuhan Aksesibilitas Sepenuhnya

Aplikasi harus dapat diakses sepenuhnya oleh pengguna tunanetra tanpa bantuan visual. Ini berarti semua fitur harus dapat diakses melalui suara, baik melalui perintah suara maupun melalui output audio. Integrasi dengan TalkBack atau screen reader lainnya harus seamless. Tidak boleh ada fitur yang hanya dapat diakses melalui interaksi visual. Kebutuhan aksesibilitas sepenuhnya ini adalah kebutuhan fundamental yang menentukan apakah aplikasi dapat digunakan oleh pengguna tunanetra atau tidak.

### Kebutuhan akan Offline-First Operation

Aplikasi harus dapat beroperasi sepenuhnya tanpa koneksi internet. Ini penting karena banyak pengguna tunanetra di Indonesia yang tidak memiliki akses internet yang stabil atau terjangkau. Dengan offline-first operation, aplikasi dapat berfungsi di mana saja dan kapan saja tanpa bergantung pada ketersediaan koneksi internet. Kebutuhan ini secara signifikan meningkatkan accessibility dan affordability aplikasi untuk pengguna di area dengan infrastruktur internet terbatas.

### Kebutuhan akan Responsivitas dan Latensi Rendah

Aplikasi harus responsif dengan latensi yang rendah dari input pengguna hingga output audio. Untuk deteksi real-time, latensi yang tinggi akan membuat pengalaman pengguna menjadi frustrating dan berbahaya untuk navigasi. Pengguna harus mendapatkan feedback dengan cepat saat mereka memberikan perintah atau menggerakkan kamera. Latensi yang rendah adalah kebutuhan kritis untuk keselamatan dan usability aplikasi.

### Kebutuhan Efisiensi Sumber Daya

Aplikasi harus dapat berjalan secara efisien pada perangkat dengan spesifikasi sedang (RAM 4-8 GB, processor entry-level). Pengguna tunanetra di Indonesia umumnya menggunakan perangkat mainstream yang terjangkau, bukan flagship device. Aplikasi harus dioptimalkan untuk menggunakan sumber daya secara efisien tanpa mengorbankan akurasi terlalu signifikan. Kebutuhan efisiensi ini penting untuk memastikan aplikasi dapat dijalankan pada perangkat yang dimiliki mayoritas pengguna potensial.

### Kebutuhan akan Privasi dan Keamanan Data

Aplikasi harus menerapkan prinsip privacy-by-design, di mana data pengguna tidak disimpan lebih dari yang diperlukan. Foto kamera tidak boleh disimpan ke galeri atau cloud tanpa persetujuan eksplisit pengguna. Profil keluarga yang disimpan harus dienkripsi menggunakan standard keamanan yang kuat. Pengguna harus memiliki kontrol penuh atas data mereka. Kebutuhan privasi ini penting untuk membangun kepercayaan pengguna terhadap aplikasi dan mematuhi regulasi perlindungan data.

### Kebutuhan Konsistensi dan Keandalan Output

Aplikasi harus memberikan output yang konsisten dan dapat diandalkan. Pengguna harus dapat mempercayai hasil deteksi objek, pembacaan teks, dan estimasi jarak. Jika aplikasi memberikan hasil yang berbeda-beda untuk input yang sama, pengguna tidak akan dapat mempercayai sistem dan tidak akan menggunakannya. Kebutuhan konsistensi ini penting untuk membangun kepercayaan pengguna dan memastikan aplikasi memberikan nilai praktis.

## Analisis Kebutuhan Teknis

### Kebutuhan Model Deteksi Objek

Untuk memenuhi kebutuhan deteksi objek real-time, aplikasi memerlukan model deteksi objek yang: (1) Ringan dan cepat sehingga dapat berjalan real-time pada perangkat dengan keterbatasan sumber daya, (2) Akurat dalam mendeteksi berbagai jenis objek dalam berbagai kondisi pencahayaan dan angle, (3) Dapat mendeteksi hingga 10 objek utama dalam setiap frame, (4) Dapat memberikan informasi posisi relatif dengan akurat. Model YOLOv8n dipilih sebagai trade-off terbaik antara kecepatan dan akurasi untuk kebutuhan ini.

### Kebutuhan Model OCR

Untuk pembacaan teks yang akurat, aplikasi memerlukan model OCR yang: (1) Mendukung teks Latin dan dapat membaca teks cetak dengan berbagai ukuran, (2) Dapat berjalan offline di perangkat, (3) Memiliki akurasi tinggi untuk dokumen, label, dan teks di lingkungan yang kurang ideal. ML Kit Text Recognition dipilih karena ketersediaan offline dan akurasi yang baik untuk teks Latin.

### Kebutuhan untuk Estimasi Jarak

Untuk memberikan estimasi jarak yang akurat, aplikasi memerlukan: (1) Model depth estimation yang ringan dan cepat, (2) Akurasi dalam rentang 0.5-5 meter dengan toleransi yang dapat diterima pengguna, (3) Konsistensi hasil untuk objek yang sama. Model YOLO26n-depth dipilih sebagai solusi terbaik yang dapat berjalan offline dengan kecepatan real-time.

### Kebutuhan untuk Pengenalan Suara Bahasa Indonesia

Untuk mengenali perintah suara dalam Bahasa Indonesia, aplikasi memerlukan: (1) Model speech recognition yang dapat mengenali Bahasa Indonesia dengan akurat, (2) Endpoint detection yang responsif, (3) Dapat berjalan offline. Model Whisper tiny multilingual dipilih karena support untuk multiple bahasa termasuk Indonesia dan kemampuan untuk berjalan offline.

### Kebutuhan untuk AI Generatif Lokal

Untuk menjawab pertanyaan kontekstual dalam Bahasa Indonesia, aplikasi memerlukan: (1) Model LLM yang dapat berjalan lokal dan offline, (2) Mampu memahami Bahasa Indonesia dengan baik, (3) Dapat memberikan jawaban yang relevan dan akurat, (4) Ringan dan dapat berjalan pada perangkat dengan keterbatasan sumber daya. Model Qwen3.5-0.8B dengan quantization INT8 dipilih sebagai solusi yang menyeimbangkan kemampuan reasoning, efisiensi, dan lokalitas.

## Kesimpulan Analisis Permasalahan dan Kebutuhan

Analisis permasalahan dan kebutuhan menunjukkan bahwa pengguna tunanetra di Indonesia menghadapi tantangan signifikan dalam kemandirian, akses teknologi, efisiensi informasi, dan pengalaman pengguna. Kebutuhan-kebutuhan yang teridentifikasi mencakup aspek fungsional (deteksi objek, OCR, pembacaan Rupiah, pengenalan wajah, estimasi jarak, perintah suara, AI kontekstual) dan aspek non-fungsional (aksesibilitas penuh, offline-first, responsivitas, efisiensi resource, privasi, konsistensi). Untuk memenuhi kebutuhan-kebutuhan ini, aplikasi IRIS dirancang dengan kombinasi model-model AI yang dipilih secara strategis untuk menyeimbangkan akurasi, kecepatan, ukuran, dan aksesibilitas. Permasalahan dan kebutuhan yang telah diidentifikasi dalam analisis ini menjadi fondasi untuk keputusan-keputusan desain dan implementasi yang akan dijelaskan pada bab-bab berikutnya.
