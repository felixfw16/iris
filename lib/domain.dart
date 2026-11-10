const usageGuide = 'Selamat datang di IRIS, pemandu suara Anda. '
    'Semua diproses di perangkat.\n\n'
    'Tahan tombol biru di bawah layar, bicara, lalu lepaskan. '
    'Anda juga bisa mengetuk di mana saja. Tekan lama layar untuk berhenti. '
    'Tombol Jalan di kanan atas menyalakan atau mematikan pemandu jalan.\n\n'
    'Ucapkan pandu saya jalan untuk mendengar arahan jalan terus-menerus: '
    'lurus, geser ke kiri atau kanan, atau berhenti saat ada halangan dekat. '
    'IRIS juga memperingatkan benda berbahaya seperti kaca, tangga, atau lantai basah.\n\n'
    'Tanyakan apa saja tentang sekitar, misalnya di depan saya ada apa, '
    'atau seberapa jauh pintunya. IRIS menyebut benda, arah, dan jaraknya.\n\n'
    'Tanyakan ada kursi kosong untuk mencari tempat duduk. '
    'Ucapkan bacakan tulisan untuk membaca teks, ini uang berapa untuk membaca rupiah, '
    'atau siapa ini untuk mengenali keluarga yang sudah didaftarkan. '
    'Ucapkan ulangi untuk mendengar jawaban terakhir.\n\n'
    'Jarak adalah perkiraan kamera dan tidak menggantikan tongkat atau pendamping.';

/// What a spoken request asks for. Anything not listed goes to the Gemma guide.
enum Request { walk, stop, repeat, seat, text, rupiah, family, describe, help, guide }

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
  if (s.contains('kursi kosong') || s.contains('tempat duduk') || any(['duduk']))
    return Request.seat;
  if (any(['rupiah', 'uang'])) return Request.rupiah;
  if (any(['tulisan', 'teks', 'bacakan', 'baca'])) return Request.text;
  if (any(['keluarga', 'wajah', 'siapa'])) return Request.family;
  if (s.contains('jelaskan foto') || any(['deskripsi', 'gpt']))
    return Request.describe;
  return Request.guide;
}

/// Decides when a walking cue is spoken aloud.
class CueGate {
  String _spoken = '';
  int _spokenLevel = 0;
  int _spokenAt = -100000;
  String _pending = '';
  int _pendingCount = 0;

  /// Walking cues arrive every ~0.4 s. Speaking each one made them cut each other off, so the
  /// user heard only stale sentence starts. Now: speech only when the cue's [key] (state and
  /// steering side, no names or numbers) changes and holds for two frames; a more urgent level
  /// is spoken at once. Returns null to stay quiet, otherwise whether it may interrupt speech.
  /// Distance in between is conveyed by the native beep, not the voice.
  bool? decide(String key, int level, int now) {
    if (key == _spoken) {
      _pending = '';
      _pendingCount = 0;
      // A standing cue is repeated rarely, stop more often than clear.
      final repeatAfter = level >= 2 ? 4000 : (level == 1 ? 8000 : 15000);
      return now - _spokenAt >= repeatAfter ? level >= 2 : null;
    }
    if (key == _pending) {
      _pendingCount++;
    } else {
      _pending = key;
      _pendingCount = 1;
    }
    final escalation = level > _spokenLevel || key.startsWith('awas');
    if (escalation) return true;
    return _pendingCount >= 2 ? level >= 2 : null;
  }

  /// Records a cue that was actually spoken (a dropped one is retried on the next frame).
  void spoken(String key, int level, int now) {
    _spoken = key;
    _spokenLevel = level;
    _spokenAt = now;
    _pending = '';
    _pendingCount = 0;
  }

  void reset() {
    _spoken = '';
    _spokenLevel = 0;
    _spokenAt = -100000;
    _pending = '';
    _pendingCount = 0;
  }
}
