const usageGuide = 'Selamat datang di IRIS, pemandu suara Anda. '
    'Semua diproses di perangkat.\n\n'
    'Tahan tombol biru di bawah layar, bicara, lalu lepaskan. '
    'Anda juga bisa mengetuk di mana saja. Tekan lama layar untuk berhenti. '
    'Tombol Jalan di kanan atas menyalakan atau mematikan pemandu jalan.\n\n'
    'Ucapkan pandu saya jalan untuk mendengar arahan jalan terus-menerus: '
    'lurus, geser ke kiri atau kanan, atau berhenti saat ada halangan dekat. '
    'IRIS juga memperingatkan benda berbahaya seperti kaca, tangga, atau lantai basah.\n\n'
    'Ketuk tombol Ambil foto atau ucapkan ambil foto, lalu tanyakan apa saja tentang foto itu: '
    'di depan saya ada apa, ada berapa orang, ini uang berapa, ini obat apa, bacakan tulisan, '
    'baju ini warna apa, di mana kursi, atau aman nggak jalan lurus. Tanpa foto, IRIS memakai kamera saat itu.\n\n'
    'Tanyakan ada kursi kosong untuk mencari tempat duduk, '
    'atau siapa ini untuk mengenali keluarga yang sudah didaftarkan. '
    'Ucapkan ulangi untuk mendengar jawaban terakhir.\n\n'
    'Jarak adalah perkiraan kamera dan tidak menggantikan tongkat atau pendamping.';

/// What a spoken request asks for. Anything not listed goes to the IRIS agent (Gemma 4 + tools).
enum Request { walk, stop, repeat, seat, family, describe, photo, help, agent }

Request parseRequest(String speech) {
  final s = speech.toLowerCase().replaceAll(RegExp(r'[^a-z\s]'), ' ').trim();
  final words = s.split(RegExp(r'\s+')).toSet();
  bool any(List<String> items) => items.any(words.contains);
  if (any(['berhenti', 'stop', 'diam', 'cukup'])) return Request.stop;
  if (any(['ulangi', 'ulang'])) return Request.repeat;
  if (any(['bantuan', 'panduan']) || s.contains('cara pakai')) return Request.help;
  if (s.contains('pandu saya jalan') ||
      s.contains('mode jalan') ||
      s.contains('mulai jalan') ||
      s.contains('lanjut jalan') ||
      s.contains('pandu jalan') ||
      any(['navigasi'])) return Request.walk;
  // Take the picture first, then ask about it.
  if (s.contains('ambil foto') || s.contains('foto dulu') || s.contains('foto baru') || any(['potret', 'jepret']))
    return Request.photo;
  if (s.contains('kursi kosong') || s.contains('tempat duduk')) return Request.seat;
  if (any(['keluarga', 'wajah', 'siapa'])) return Request.family;
  if (s.contains('jelaskan foto') || any(['gpt'])) return Request.describe;
  // Money, medicine, reading, light, hazards, counting, colours, finding things, the scene and any
  // other question: the agent routes it (demo/deteksi/agent.py, IrisAgent.kt).
  return Request.agent;
}
