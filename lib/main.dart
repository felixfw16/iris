import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'domain.dart';
import 'native_bridge.dart';
import 'rupiah.dart';

class CameraPreview extends StatelessWidget {
  const CameraPreview({super.key});
  static const viewType = 'com.mfa.iris/camera';
  @override
  Widget build(BuildContext context) {
    switch (defaultTargetPlatform) {
      case TargetPlatform.android:
        return const ExcludeSemantics(child: AndroidView(viewType: viewType));
      case TargetPlatform.iOS:
        return const ExcludeSemantics(child: UiKitView(viewType: viewType));
      default:
        return const ColoredBox(
            color: Color(0xff172930),
            child: Center(
                child: Text('Pratinjau kamera tidak tersedia pada platform ini.',
                    textAlign: TextAlign.center)));
    }
  }
}

void main() => runApp(const NetraApp());

class NetraApp extends StatelessWidget {
  const NetraApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
        title: 'IRIS',
        debugShowCheckedModeBanner: false,
        theme: ThemeData(
          useMaterial3: true,
          brightness: Brightness.dark,
          colorScheme: ColorScheme.fromSeed(
              seedColor: const Color(0xff80efce),
              brightness: Brightness.dark,
              primary: const Color(0xff80efce),
              surface: const Color(0xff111d23)),
          scaffoldBackgroundColor: const Color(0xff091318),
          filledButtonTheme: FilledButtonThemeData(
              style: FilledButton.styleFrom(
                  minimumSize: const Size(64, 58),
                  textStyle: const TextStyle(
                      fontSize: 17, fontWeight: FontWeight.w700))),
          outlinedButtonTheme: OutlinedButtonThemeData(
              style: OutlinedButton.styleFrom(minimumSize: const Size(64, 56))),
          textButtonTheme: TextButtonThemeData(
              style: TextButton.styleFrom(minimumSize: const Size(64, 48))),
          iconButtonTheme: IconButtonThemeData(
              style: IconButton.styleFrom(minimumSize: const Size(48, 48))),
          inputDecorationTheme:
              const InputDecorationTheme(border: OutlineInputBorder()),
        ),
        home: const HomePage(),
      );
}

class HomePage extends StatefulWidget {
  const HomePage({super.key});
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> with WidgetsBindingObserver {
  final _native = NativeBridge();
  final _gate = NarrationGate();
  StreamSubscription<Map<Object?, Object?>>? _subscription;
  Map<Object?, Object?> _status = {};
  Map<Object?, Object?> _scene = {};
  ScanMode _mode = ScanMode.objects;
  String _message = 'Selamat datang. Pilih mode, lalu arahkan kamera.';
  String _lastNarration = '';
  bool _scanning = false, _busy = false, _listening = false, _online = false;
  bool _qwenThinking = false;
  bool _cameraAllowed = false;
  bool _announceMessage = true;
  int _generation = 0;
  // IRIS agent (Gemma 4) and walking guidance; native reports them on Android only.
  final _landmarks = <String, int>{};
  final _gemma = ValueNotifier<GemmaDownload>(const GemmaDownload());
  bool _walking = false;
  String _depthSource = '';
  // Live ARCore frames while walking (ARCore owns the camera then), rotated upright.
  Uint8List? _frame;
  int _frameTurns = 1;
  /// The photo taken with "Ambil foto"; questions are about it until the next one (native keeps 2 min).
  Uint8List? _photo;
  List<String> _steps = const [];
  String _stepsTitle = '';
  int _hazardAt = -100000;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _subscription = _native.updates.listen(_onEvent,
        onError: (Object _) => _show('Layanan perangkat belum tersedia.'));
    unawaited(_refresh());
  }

  Future<void> _refresh() async {
    try {
      final status = await _native.status();
      if (mounted)
        setState(() {
          _status = status;
          _scene = Map<Object?, Object?>.from(status['scene'] as Map? ?? {});
          _cameraAllowed = status['cameraPermission'] == true;
          if (!_gemma.value.running || status['gemmaDownloading'] != true) {
            _gemma.value = GemmaDownload(
                received: (status['gemmaBytes'] as num?)?.toInt() ?? 0,
                total: (status['gemmaTotal'] as num?)?.toInt() ?? 0,
                ready: status['gemmaReady'] == true,
                running: status['gemmaDownloading'] == true);
          }
        });
    } on PlatformException catch (error) {
      _show(error.message ?? 'Tidak dapat membaca status perangkat.');
    } on MissingPluginException {
      _show('Jalankan aplikasi di Android untuk memakai kamera dan AI.');
    }
  }

  Widget _gated(Widget child) => MergeSemantics(
      child: Semantics(
          hint: !_busy && !_listening
              ? null
              : _listening
                  ? 'Belum dapat dipakai, mikrofon sedang merekam'
                  : 'Belum dapat dipakai, permintaan sebelumnya masih diproses',
          child: child));

  void _show(String text, {bool announce = true}) {
    if (mounted) {
      setState(() {
        _message = text;
        _announceMessage = announce;
      });
    }
  }

  Future<void> _say(String text) async {
    _show(text, announce: false);
    _lastNarration = text;
    try {
      await _native.speak(text);
    } on PlatformException catch (_) {
      if (_message == text) _show(text);
    }
  }

  void _onEvent(Map<Object?, Object?> event) {
    if (!mounted) return;
    if (event['type'] == 'ready') {
      unawaited(_refresh());
      return;
    }
    if (event['type'] == 'status') {
      if (event['generation'] != null && event['generation'] != _generation)
        return;
      _show(event['message'] as String? ?? '');
      return;
    }
    if (event['type'] == 'error') {
      setState(() => _walking = false);
      unawaited(_say(event['message'] as String? ?? 'Pemrosesan gagal.'));
      return;
    }
    final current =
        event['generation'] == null || event['generation'] == _generation;
    if (event['type'] == 'preview' && _walking && current) {
      final bytes = event['jpeg'];
      if (bytes is Uint8List) {
        setState(() {
          _frame = bytes;
          _frameTurns = ((event['rotation'] as num?)?.toInt() ?? 90) ~/ 90;
        });
      }
      return;
    }
    if (event['type'] == 'depthSource' && current) {
      setState(() => _depthSource = event['source'] as String? ?? '');
      return;
    }
    if (event['type'] == 'hazard' && _walking && current) {
      _hazardAt = DateTime.now().millisecondsSinceEpoch;
      unawaited(_say(event['text'] as String? ?? ''));
      return;
    }
    if (event['type'] == 'walk' && _walking && current) {
      _onWalk(event);
      return;
    }
    if (event['type'] == 'gemmaDownload') {
      final state = event['state'];
      _gemma.value = GemmaDownload(
          received: (event['received'] as num?)?.toInt() ?? 0,
          total: (event['total'] as num?)?.toInt() ?? 0,
          ready: state == 'done',
          running: state == 'running',
          message: event['message'] as String? ?? '');
      if (state == 'done') {
        unawaited(_refresh());
        unawaited(_say('Gemma 4 selesai diunduh. IRIS siap menjawab.'));
      } else if (state == 'error') {
        unawaited(_say(event['message'] as String? ?? 'Unduhan Gemma gagal.'));
      }
      return;
    }
    if (event['type'] == 'objects' &&
        _scanning &&
        !_busy &&
        !_listening &&
        event['generation'] == _generation) {
      final items = (event['items'] as List? ?? [])
          .map((item) =>
              Observation.fromMap(Map<Object?, Object?>.from(item as Map)))
          .toList();
      final text = narrateObjects(items);
      final now = DateTime.now().millisecondsSinceEpoch;
      if (_gate.accept(text, (event['capturedAt'] as num?)?.toInt() ?? 0, now))
        unawaited(_say(text));
    }
  }

  void _onWalk(Map<Object?, Object?> event) {
    final now = DateTime.now().millisecondsSinceEpoch;
    final text = event['text'] as String? ?? '';
    final level = (event['level'] as num?)?.toInt() ?? 0;
    setState(() => _depthSource = event['source'] as String? ?? _depthSource);
    if (_busy || _listening) return;
    // The panel always shows the current cue; the app voice speaks it only at announcement
    // points, so the live region stays off and the screen reader does not repeat every cue.
    _show(text, announce: false);
    // Let a Gemma hazard warning finish unless the path cue says stop.
    if (now - _hazardAt < 4000 && level < 2) return;
    // Native decides when to speak: at the start, after ~2 m walked or a turn, or at once when
    // the way gets worse. Between announcements the beep carries the distance.
    if (event['announce'] != true) return;
    var say = text;
    if (level == 0) {
      // A quiet, clear moment: add one landmark not mentioned in the last 20 seconds.
      for (final mark in (event['landmarks'] as List? ?? []).cast<String>()) {
        final key = mark.split(',').first;
        if (now - (_landmarks[key] ?? -100000) > 20000) {
          _landmarks[key] = now;
          say = '$say $mark';
          break;
        }
      }
    }
    unawaited(_cue(say, event['urgent'] == true));
  }

  /// Speaks a walking announcement; a normal one never cuts off speech that is still playing.
  Future<void> _cue(String say, bool urgent) async {
    try {
      final spoken = await _native
          .call<bool>('speakCue', {'text': say, 'urgent': urgent});
      if (spoken == true) _lastNarration = say;
    } on PlatformException catch (_) {
      if (_message == say) _show(say);
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.inactive ||
        state == AppLifecycleState.paused) {
      unawaited(_stop());
    }
    if (state == AppLifecycleState.resumed) unawaited(_refresh());
  }

  Future<bool> _ensureCamera() async {
    final allowed = await _native.call<bool>('requestCamera') ?? false;
    if (mounted) setState(() => _cameraAllowed = allowed);
    if (!allowed)
      await _say(
          'Izin kamera diperlukan. Aktifkan melalui pengaturan aplikasi.');
    return allowed;
  }

  Future<void> _stop() async {
    _generation++;
    _landmarks.clear();
    if (mounted)
      setState(() {
        _scanning = false;
        _listening = false;
        _busy = false;
        _walking = false;
        _frame = null;
      });
    try {
      await _native.call<void>('stop', {'generation': _generation});
    } on PlatformException catch (_) {}
  }

  Future<void> _select(ScanMode mode) async {
    await _stop();
    if (!mounted) return;
    setState(() => _mode = mode);
    await _say(switch (mode) {
      ScanMode.objects =>
        'Mode objek. Tekan Mulai pindai untuk mengenali lingkungan.',
      ScanMode.text =>
        'Mode tulisan. Arahkan kamera ke tulisan lalu tekan Baca tulisan.',
      ScanMode.family =>
        'Mode keluarga. Arahkan kamera ke wajah lalu tekan Kenali wajah.',
    });
  }

  Future<void> _run(Future<String?> Function() task) async {
    if (_busy || _listening) return;
    await _stop();
    final generation = _generation;
    if (mounted) setState(() => _busy = true);
    try {
      if (!await _ensureCamera()) return;
      final text = await task();
      if (mounted && generation == _generation && text != null)
        await _say(text);
    } on PlatformException catch (error) {
      if (mounted && generation == _generation)
        await _say(error.message ?? 'Pemrosesan gagal. Silakan coba lagi.');
    } finally {
      if (mounted && generation == _generation) setState(() => _busy = false);
    }
  }

  Future<void> _primary() async {
    if (_scanning) {
      await _stop();
      return;
    }
    if (_mode == ScanMode.objects) {
      try {
        if (!await _ensureCamera()) return;
        _gate.reset();
        await _native.call<void>('startScan', {'generation': ++_generation});
        if (mounted)
          setState(() {
            _scanning = true;
            _message = 'Pemindaian aktif. Gerakkan kamera perlahan.';
          });
      } on PlatformException catch (error) {
        await _say(error.message ?? 'Kamera belum siap.');
      }
    } else {
      await _run(() => _native.call<String>(
          _mode == ScanMode.text ? 'readText' : 'recognizeFamily'));
    }
  }

  Future<void> _distance() => _run(() async {
        final response = await _native.call<Map>('measureDistance');
        final items = (response?['items'] as List? ?? [])
            .map((item) =>
                Observation.fromMap(Map<Object?, Object?>.from(item as Map)))
            .toList();
        return narrateObjects(items, withDistance: true);
      });

  bool get _sceneSupported => _scene['supported'] == true;
  bool get _meshSupported => _scene['mesh'] == true;

  Future<void> _checkPath() => _run(() async {
        _show('Memeriksa jalur di depan. Gerakkan ponsel perlahan…');
        final response = await _native.call<Map>('checkPath');
        return response?['text'] as String?;
      });

  Future<void> _surfaces() => _run(() async {
        _show('Mengenali permukaan di sekeliling. Gerakkan ponsel perlahan…');
        return _native.call<String>('describeSurfaces');
      });

  Future<void> _seat() => _run(() async {
        _show('Mencari tempat duduk. Gerakkan ponsel perlahan ke sekeliling…');
        final response = await _native.call<Map>('findSeat');
        return response?['text'] as String?;
      });

  Future<void> _unsupportedScene() => _say(
      'Pemetaan ruang belum didukung pada perangkat ini. Gunakan Ukur jarak untuk perkiraan jarak objek.');

  Future<void> _rupiah() => _run(() async {
        _show('Arahkan satu lembar rupiah ke kamera. Membaca tulisan nominal…');
        return narrateRupiah(await _native.call<String>('readText') ?? '');
      });

  Future<void> _describe() async {
    if (!_online) {
      await _say(
          'Mode di perangkat aktif. Aktifkan mode online di pengaturan untuk mengirim foto ke layanan online.');
      return;
    }
    await _run(
        () => _native.call<String>('describePhoto', {'online': _online}));
  }

  Future<void> _listen() async {
    if (_busy || _listening) return;
    await _stop();
    try {
      if (await _native.call<bool>('requestMicrophone') != true) {
        await _say('Izin mikrofon diperlukan untuk perintah suara.');
        return;
      }
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Mikrofon belum tersedia.');
      return;
    }
    final generation = _generation;
    if (mounted)
      setState(() {
        _listening = true;
        _message = 'Menyiapkan mikrofon dan model suara…';
      });
    try {
      final text = await _native.call<String>('listen') ?? '';
      if (!mounted || generation != _generation) return;
      setState(() => _listening = false);
      switch (parseCommand(text)) {
        case VoiceCommand.objects:
          await _select(ScanMode.objects);
          await _primary();
        case VoiceCommand.text:
          await _select(ScanMode.text);
          await _primary();
        case VoiceCommand.family:
          await _select(ScanMode.family);
          await _primary();
        case VoiceCommand.describe:
          await _describe();
        case VoiceCommand.distance:
          await _distance();
        case VoiceCommand.rupiah:
          await _rupiah();
        case VoiceCommand.path:
          await (_sceneSupported ? _checkPath() : _unsupportedScene());
        case VoiceCommand.surfaces:
          await (_meshSupported ? _surfaces() : _unsupportedScene());
        case VoiceCommand.seat:
          await (_meshSupported ? _seat() : _unsupportedScene());
        case VoiceCommand.repeat:
          await _say(_lastNarration.isEmpty
              ? 'Belum ada hasil untuk diulangi.'
              : _lastNarration);
        case VoiceCommand.stop:
          await _stop();
        case VoiceCommand.indoor:
        case VoiceCommand.outdoor:
          await _say(
              'Pengukuran jarak memakai model yang sama untuk dalam dan luar ruangan.');
        case VoiceCommand.unknown:
          await _say(_sceneSupported
              ? 'Perintah belum dikenali. Coba: pindai, tulisan, keluarga, jarak, jalur, tempat duduk, atau jelaskan foto.'
              : 'Perintah belum dikenali. Coba: pindai, tulisan, keluarga, jarak, atau jelaskan foto.');
      }
    } on PlatformException catch (error) {
      if (generation == _generation)
        await _say(error.message ?? 'Perintah suara belum tersedia.');
    } finally {
      if (mounted && generation == _generation)
        setState(() => _listening = false);
    }
  }

  Future<void> _askQwen() async {
    if (_busy || _listening) return;
    await _stop();
    final generation = _generation;
    if (!mounted) return;
    setState(() => _listening = true);
    try {
      final allowed = await _native.call<bool>('requestMicrophone');
      if (!mounted || generation != _generation) return;
      if (allowed != true) {
        setState(() => _listening = false);
        await _say('Izin mikrofon diperlukan untuk mengajukan pertanyaan.');
        return;
      }
    } on PlatformException catch (error) {
      if (!mounted || generation != _generation) return;
      setState(() => _listening = false);
      await _say(error.message ?? 'Mikrofon belum tersedia.');
      return;
    }
    if (mounted) {
      setState(() {
        _listening = true;
        _message = 'Ucapkan pertanyaan setelah mikrofon siap.';
      });
    }
    try {
      final answer =
          await _native.call<String>('askQwen', {'thinking': _qwenThinking});
      if (mounted && generation == _generation && answer != null) {
        setState(() => _listening = false);
        await _say(answer);
      }
    } on PlatformException catch (error) {
      if (mounted && generation == _generation) {
        await _say(
            error.message ?? 'Model di perangkat belum dapat menjawab.');
      }
    } finally {
      if (mounted && generation == _generation) {
        setState(() => _listening = false);
      }
    }
  }

  /// Android reports Gemma state; platforms without the IRIS agent do not.
  bool get _agentSupported => _status.containsKey('gemmaReady');

  Future<void> _startWalk() async {
    await _stop();
    try {
      if (!await _ensureCamera()) return;
      await _native.call<void>('startWalk', {'generation': _generation});
      if (!mounted) return;
      setState(() => _walking = true);
      await _say(
          'Pemandu jalan aktif. Tahan HP di depan dada dan gerakkan perlahan.');
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Pemandu jalan belum dapat dimulai.');
    }
  }

  Future<void> _toggleWalk() async {
    if (_walking) {
      await _stop();
      await _say('Pemandu jalan dimatikan.');
    } else {
      await _startWalk();
    }
  }

  /// Listens for one spoken request, then routes it: features by keyword, the rest to IRIS.
  Future<void> _askIris() async {
    if (_busy || _listening) return;
    final resumeWalk = _walking;
    await _stop();
    final generation = _generation;
    try {
      if (await _native.call<bool>('requestMicrophone') != true) {
        await _say('Izin mikrofon diperlukan untuk mengajukan pertanyaan.');
        return;
      }
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Mikrofon belum tersedia.');
      return;
    }
    if (!mounted || generation != _generation) return;
    setState(() {
      _listening = true;
      _message = 'Ucapkan pertanyaan setelah mikrofon siap.';
      _announceMessage = true;
    });
    try {
      final heard = (await _native.call<String>('listen') ?? '').trim();
      if (!mounted || generation != _generation) return;
      setState(() {
        _listening = false;
        _busy = true;
      });
      if (heard.isEmpty) {
        await _say('Belum terdengar. Tekan Tanya IRIS lalu bicara lagi.');
        return;
      }
      await _route(heard, generation, resumeWalk);
    } on PlatformException catch (error) {
      if (mounted && generation == _generation)
        await _say(error.message ?? 'Belum dapat diproses. Silakan coba lagi.');
    } finally {
      if (mounted && generation == _generation)
        setState(() {
          _listening = false;
          _busy = false;
        });
    }
  }

  Future<void> _route(String heard, int generation, bool resumeWalk) async {
    Future<void> answer(String method, [Map<String, Object?>? args]) async {
      final text = await _native.call<String>(method, args);
      if (mounted && generation == _generation && text != null && text.isNotEmpty)
        await _say(text);
    }

    switch (parseRequest(heard)) {
      case Request.stop:
        await _stop();
        await _say('Berhenti.');
        return;
      case Request.repeat:
        await _say(_lastNarration.isEmpty
            ? 'Belum ada hasil untuk diulangi.'
            : _lastNarration);
      case Request.help:
        await _say(usageGuide);
      case Request.walk:
        await _startWalk();
        return;
      case Request.photo:
        await _capture();
        return;
      case Request.seat:
        await answer('findSeats');
      case Request.family:
        await answer('recognizeFamily');
      case Request.describe when _online:
        await answer('describePhoto', {'online': _online});
      case Request.describe:
      case Request.agent:
        if (_status['gemmaReady'] != true) {
          await _say('Gemma 4 belum diunduh. '
              'Buka Pengaturan lalu pilih Unduh Gemma 4.');
          return;
        }
        final reply = await _native
            .call<Map<Object?, Object?>>('agent', {'question': heard});
        if (!mounted || generation != _generation || reply == null) return;
        setState(() {
          _steps = [
            for (final step in (reply['steps'] as List<Object?>? ?? const []))
              '$step'
          ];
          _stepsTitle = reply['timings'] as String? ?? '';
          if (reply['photo'] != true) _photo = null;
        });
        // The answer is spoken; the agent's steps and timings stay on screen for the evaluation.
        await _say(reply['answer'] as String? ?? '');
    }
    // A question asked while walking should not end the walk.
    if (resumeWalk && mounted && generation == _generation && !_walking)
      await _startWalk();
  }

  Future<void> _capture() async {
    if (_walking) {
      await _say('Hentikan pemandu jalan terlebih dahulu untuk mengambil foto.');
      return;
    }
    try {
      final reply = await _native.call<Map<Object?, Object?>>('capturePhoto');
      final bytes = reply?['jpeg'];
      if (!mounted) return;
      setState(() {
        _photo = bytes is Uint8List ? bytes : null;
        _steps = const [];
        _stepsTitle = '';
      });
      await _say('Foto diambil. Tekan Tanya IRIS lalu tanyakan tentang foto ini.');
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Foto belum dapat diambil.');
    }
  }

  Future<void> _clearPhoto() async {
    try {
      await _native.call<void>('clearPhoto');
    } on PlatformException catch (_) {}
    if (mounted) setState(() => _photo = null);
    await _say('Foto dihapus. Pertanyaan berikutnya memakai kamera.');
  }

  Future<void> _settings() async {
    await _stop();
    await _refresh();
    if (!mounted) return;
    final enabled = await Navigator.of(context).push<bool>(MaterialPageRoute(
        builder: (_) => SettingsPage(
            native: _native, status: _status, online: _online, gemma: _gemma)));
    if (mounted && enabled != null) setState(() => _online = enabled);
    await _refresh();
  }

  Future<void> _family() async {
    await _stop();
    if (!mounted) return;
    await Navigator.of(context).push<void>(
        MaterialPageRoute(builder: (_) => FamilyPage(native: _native)));
  }

  Future<void> _help() async {
    await _stop();
    if (!mounted) return;
    await showDialog<void>(
        context: context,
        builder: (context) => AlertDialog(
              title: const Text('Panduan penggunaan'),
              scrollable: true,
              content: const Text(usageGuide),
              actions: [
                TextButton(
                    onPressed: () async {
                      try {
                        await _native.speak(usageGuide);
                      } on PlatformException catch (_) {
                        // The complete guide remains readable with TalkBack.
                      }
                    },
                    child: const Text('Bacakan panduan')),
                FilledButton(
                    onPressed: () => Navigator.pop(context),
                    child: const Text('Tutup panduan')),
              ],
            ));
    await _stop();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    unawaited(_subscription?.cancel());
    _gemma.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final primary = _scanning
        ? 'Hentikan pindai'
        : switch (_mode) {
            ScanMode.objects => 'Mulai pindai',
            ScanMode.text => 'Baca tulisan',
            ScanMode.family => 'Kenali wajah'
          };
    return Scaffold(
      appBar: AppBar(
          title:
              const Text('IRIS', style: TextStyle(fontWeight: FontWeight.w800)),
          actions: [
            IconButton(
                tooltip: 'Panduan penggunaan',
                onPressed: _help,
                icon: const Icon(Icons.help_outline)),
            IconButton(
                tooltip: 'Pengaturan dan kesiapan model',
                onPressed: _settings,
                icon: const Icon(Icons.tune_rounded))
          ]),
      body: SafeArea(
          child: ListView(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 28),
              children: [
            Row(children: [
              Icon(_online ? Icons.cloud_outlined : Icons.shield_outlined,
                  size: 18, color: const Color(0xff80efce)),
              const SizedBox(width: 8),
              Expanded(
                  child: Semantics(
                      label: _online
                          ? 'Mode online. Foto dikirim hanya atas permintaan.'
                          : 'Mode di perangkat. Semua proses berjalan di telepon.',
                      child: ExcludeSemantics(
                          child: Text(
                              _online
                                  ? 'ONLINE · FOTO ATAS PERMINTAAN'
                                  : 'DI PERANGKAT · TANPA UNGGAH FOTO',
                              style: const TextStyle(
                                  fontSize: 13,
                                  letterSpacing: 1.4,
                                  fontWeight: FontWeight.bold)))))
            ]),
            const SizedBox(height: 20),
            const Text('Kenali sekitar.\nDengarkan hasilnya.',
                style: TextStyle(
                    fontSize: 30, height: 1.15, fontWeight: FontWeight.w800)),
            const SizedBox(height: 8),
            const Text('Arahkan kamera, pilih yang ingin Anda kenali.',
                style: TextStyle(color: Color(0xffb5c8d0), fontSize: 16)),
            const SizedBox(height: 22),
            Wrap(spacing: 8, runSpacing: 8, children: [
              for (final mode in ScanMode.values)
                ChoiceChip(
                    showCheckmark: false,
                    selected: _mode == mode,
                    padding: const EdgeInsets.all(12),
                    avatar: Icon(
                        switch (mode) {
                          ScanMode.objects => Icons.center_focus_strong,
                          ScanMode.text => Icons.text_fields,
                          ScanMode.family => Icons.people_outline
                        },
                        size: 20),
                    label: Text(switch (mode) {
                      ScanMode.objects => 'Objek',
                      ScanMode.text => 'Tulisan',
                      ScanMode.family => 'Keluarga'
                    }),
                    onSelected: (_) => _select(mode)),
            ]),
            const SizedBox(height: 16),
            ClipRRect(
                borderRadius: BorderRadius.circular(22),
                child: SizedBox(
                    height: 230,
                    child: Stack(fit: StackFit.expand, children: [
                      if (_walking && _frame != null)
                        // contain, not cover: what is on screen is exactly the frame being measured.
                        ExcludeSemantics(
                            child: FittedBox(
                                fit: BoxFit.contain,
                                clipBehavior: Clip.hardEdge,
                                child: SizedBox(
                                    width: _frameTurns.isOdd ? 480 : 640,
                                    height: _frameTurns.isOdd ? 640 : 480,
                                    child: RotatedBox(
                                        quarterTurns: _frameTurns,
                                        child: Image.memory(_frame!,
                                            gaplessPlayback: true,
                                            fit: BoxFit.fill)))))
                      else if (_cameraAllowed)
                        const CameraPreview()
                      else
                        Container(
                            color: const Color(0xff172930),
                            child: Center(
                                child: TextButton.icon(
                                    onPressed: () async {
                                      try {
                                        await _ensureCamera();
                                      } on PlatformException catch (e) {
                                        _show(e.message ??
                                            'Kamera tidak tersedia.');
                                      }
                                    },
                                    icon: const Icon(Icons.camera_alt_outlined),
                                    label: const Text('Aktifkan kamera')))),
                      const ExcludeSemantics(
                          child: IgnorePointer(
                              child: Center(
                                  child: Icon(Icons.crop_free_rounded,
                                      size: 100, color: Colors.white70)))),
                      Positioned(
                          left: 14,
                          bottom: 14,
                          child: Semantics(
                              label: _walking
                                  ? 'Pemandu jalan aktif${_depthSource.isEmpty ? '' : ', $_depthSource'}'
                                  : _scanning
                                      ? 'Pemindaian aktif'
                                      : 'Kamera belakang siap',
                              child: ExcludeSemantics(
                                  child: Container(
                                      padding: const EdgeInsets.symmetric(
                                          horizontal: 12, vertical: 8),
                                      decoration: BoxDecoration(
                                          color: Colors.black87,
                                          borderRadius:
                                              BorderRadius.circular(10)),
                                      child: Text(_walking
                                          ? '● Pemandu jalan aktif'
                                          : _scanning
                                              ? '● Pemindaian aktif'
                                              : 'Kamera belakang'))))),
                    ]))),
            const SizedBox(height: 16),
            _gated(FilledButton.icon(
                onPressed: _busy || _listening ? null : _primary,
                icon: Icon(
                    _scanning ? Icons.pause_rounded : Icons.play_arrow_rounded),
                label: Text(primary))),
            const SizedBox(height: 12),
            Wrap(spacing: 10, runSpacing: 10, children: [
              _gated(OutlinedButton.icon(
                  onPressed: _busy || _listening ? null : _distance,
                  icon: const Icon(Icons.straighten),
                  label: const Text('Ukur jarak'))),
              _gated(OutlinedButton.icon(
                  onPressed: _busy || _listening ? null : _listen,
                  icon: const Icon(Icons.mic_none),
                  label: const Text('Perintah'))),
              _gated(OutlinedButton.icon(
                  onPressed: _busy || _listening ? null : _rupiah,
                  icon: const Icon(Icons.payments_outlined),
                  label: const Text('Baca rupiah'))),
            ]),
            if (_sceneSupported) ...[
              const SizedBox(height: 12),
              Wrap(spacing: 10, runSpacing: 10, children: [
                _gated(OutlinedButton.icon(
                    onPressed: _busy || _listening ? null : _checkPath,
                    icon: const Icon(Icons.alt_route),
                    label: const Text('Periksa jalur'))),
                if (_meshSupported)
                  _gated(OutlinedButton.icon(
                      onPressed: _busy || _listening ? null : _surfaces,
                      icon: const Icon(Icons.texture),
                      label: const Text('Kenali permukaan'))),
                if (_meshSupported)
                  _gated(OutlinedButton.icon(
                      onPressed: _busy || _listening ? null : _seat,
                      icon: const Icon(Icons.chair_outlined),
                      label: const Text('Cari tempat duduk'))),
              ]),
            ],
            const SizedBox(height: 18),
            Container(
                padding: const EdgeInsets.all(20),
                decoration: BoxDecoration(
                    color: const Color(0xff172930),
                    borderRadius: BorderRadius.circular(20),
                    border: Border.all(color: const Color(0xff2b454e))),
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(children: [
                        const Icon(Icons.graphic_eq, color: Color(0xff80efce)),
                        const SizedBox(width: 10),
                        Expanded(
                            child: Semantics(
                                header: true,
                                label: 'Hasil pembacaan',
                                child: const ExcludeSemantics(
                                    child: Text('HASIL PEMBACAAN',
                                        style: TextStyle(
                                            fontSize: 13,
                                            letterSpacing: 1.3,
                                            fontWeight: FontWeight.bold))))),
                        if (_busy || _listening)
                          SizedBox(
                              width: 20,
                              height: 20,
                              child: CircularProgressIndicator(
                                  strokeWidth: 2,
                                  semanticsLabel: _listening
                                      ? 'Mikrofon sedang merekam'
                                      : 'Sedang memproses permintaan'))
                      ]),
                      const SizedBox(height: 14),
                      Semantics(
                          liveRegion: _announceMessage,
                          child: Text(_message,
                              style:
                                  const TextStyle(fontSize: 20, height: 1.45))),
                      const SizedBox(height: 12),
                      Wrap(spacing: 12, children: [
                        _gated(TextButton.icon(
                            onPressed: _busy || _listening
                                ? null
                                : () => _say(_lastNarration.isEmpty
                                    ? 'Belum ada hasil.'
                                    : _lastNarration),
                            icon: const Icon(Icons.replay),
                            label: const Text('Ulangi'))),
                        TextButton.icon(
                            onPressed: _stop,
                            icon: const Icon(Icons.stop_circle_outlined),
                            label: const Text('Berhenti'))
                      ]),
                    ])),
            const SizedBox(height: 12),
            _gated(OutlinedButton.icon(
                onPressed: _busy || _listening ? null : _describe,
                icon: const Icon(Icons.auto_awesome_outlined),
                label: const Text('Jelaskan foto'))),
            const SizedBox(height: 12),
            _gated(SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('Mode berpikir lebih lama'),
                subtitle: Text(_qwenThinking
                    ? 'Aktif: jawaban lebih dipikirkan dan lebih lama'
                    : 'Nonaktif: jawaban langsung dan singkat'),
                value: _qwenThinking,
                onChanged: _busy || _listening
                    ? null
                    : (value) => setState(() => _qwenThinking = value))),
            _gated(FilledButton.icon(
                onPressed: _busy || _listening ? null : _askQwen,
                icon: const Icon(Icons.psychology_alt_outlined),
                label: const Text('Tanya dengan suara'))),
            if (_agentSupported) ...[
              const SizedBox(height: 24),
              Semantics(
                  header: true,
                  child: const Text('IRIS dengan Gemma 4',
                      style: TextStyle(
                          fontSize: 22, fontWeight: FontWeight.w800))),
              const SizedBox(height: 4),
              Text(
                  _status['gemmaReady'] == true
                      ? 'Gemma 4 siap di perangkat. Tanyakan apa saja tentang kamera atau foto.'
                      : 'Gemma 4 belum diunduh. Unduh melalui Pengaturan.',
                  style: const TextStyle(color: Color(0xffb5c8d0), fontSize: 16)),
              const SizedBox(height: 12),
              _gated(FilledButton.icon(
                  onPressed: _busy || _listening ? null : _askIris,
                  icon: const Icon(Icons.record_voice_over_outlined),
                  label: const Text('Tanya IRIS'))),
              const SizedBox(height: 10),
              Wrap(spacing: 10, runSpacing: 10, children: [
                _gated(OutlinedButton.icon(
                    onPressed: _busy || _listening ? null : _capture,
                    icon: const Icon(Icons.photo_camera_outlined),
                    label: Text(_photo == null ? 'Ambil foto' : 'Ambil foto baru'))),
                if (_photo != null)
                  _gated(OutlinedButton.icon(
                      onPressed: _busy || _listening ? null : _clearPhoto,
                      icon: const Icon(Icons.hide_image_outlined),
                      label: const Text('Hapus foto'))),
                _gated(OutlinedButton.icon(
                    onPressed: _busy || _listening ? null : _toggleWalk,
                    icon: Icon(_walking
                        ? Icons.stop_circle_outlined
                        : Icons.directions_walk),
                    label: Text(_walking
                        ? 'Hentikan pemandu jalan'
                        : 'Mulai pemandu jalan'))),
              ]),
              // What the agent did for the last answer, for the evaluation. The answer itself was
              // spoken, so the screen reader skips this technical log.
              if (_stepsTitle.isNotEmpty)
                ExcludeSemantics(
                    child: Padding(
                        padding: const EdgeInsets.only(top: 12),
                        child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(_stepsTitle,
                                  style: const TextStyle(
                                      fontFamily: 'monospace',
                                      fontSize: 13,
                                      color: Color(0xff80efce))),
                              for (final step in _steps)
                                Text(step,
                                    style: const TextStyle(
                                        fontFamily: 'monospace',
                                        fontSize: 13,
                                        color: Color(0xffb5c8d0))),
                            ]))),
            ],
            const SizedBox(height: 8),
            TextButton.icon(
                onPressed: _family,
                icon: const Icon(Icons.person_add_alt),
                label: const Text('Kelola wajah keluarga')),
            const SizedBox(height: 8),
            const Text(
                'Jarak adalah estimasi kamera. Hasil penelitian belum menggantikan alat bantu mobilitas.',
                style: TextStyle(fontSize: 14, color: Color(0xffb5c8d0))),
          ])),
    );
  }
}

class SettingsPage extends StatefulWidget {
  const SettingsPage(
      {super.key,
      required this.native,
      required this.status,
      required this.online,
      required this.gemma});
  final NativeBridge native;
  final Map<Object?, Object?> status;
  final bool online;
  final ValueNotifier<GemmaDownload> gemma;
  @override
  State<SettingsPage> createState() => _SettingsPageState();
}

class _SettingsPageState extends State<SettingsPage> {
  final _key = TextEditingController();
  late final TextEditingController _model =
      TextEditingController(text: widget.status['gptModel'] as String? ?? '');
  late bool _online = widget.online;
  String _notice = '';
  String _diagnostics = '';
  Future<void> _save() async {
    try {
      await widget.native.call<void>('saveSettings',
          {'apiKey': _key.text.trim(), 'model': _model.text.trim()});
      if (mounted) Navigator.pop(context, _online);
    } on PlatformException catch (e) {
      if (mounted) setState(() => _notice = e.message ?? 'Gagal menyimpan.');
    }
  }

  Future<void> _loadDiagnostics() async {
    try {
      final data = await widget.native.call<Map>('diagnostics') ?? {};
      final entries = Map<Object?, Object?>.from(data).entries.toList()
        ..sort((a, b) => '${a.key}'.compareTo('${b.key}'));
      if (mounted)
        setState(() {
          _diagnostics =
              entries.map((entry) => '${entry.key}: ${entry.value}').join('\n');
          _notice = 'Diagnostik dimuat.';
        });
    } on PlatformException catch (e) {
      if (mounted)
        setState(() => _notice = e.message ?? 'Diagnostik tidak tersedia.');
    } on MissingPluginException {
      if (mounted)
        setState(() => _notice = 'Diagnostik belum tersedia pada platform ini.');
    }
  }

  @override
  void dispose() {
    _key.dispose();
    _model.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final models =
        Map<Object?, Object?>.from(widget.status['models'] as Map? ?? {});
    return Scaffold(
        appBar: AppBar(title: const Text('Pengaturan')),
        body: ListView(padding: const EdgeInsets.all(20), children: [
          const Text('Kesiapan model di perangkat',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          for (final name in {
            'objects': 'Deteksi objek',
            'face': 'Pengenalan keluarga',
            'depth': 'Perkiraan jarak',
            'speech': 'Perintah suara',
            'qwen': 'Model bahasa di perangkat',
            if (models.containsKey('agentWorld'))
              'agentWorld': 'Deteksi benda untuk IRIS (YOLO-World)'
          }.entries)
            ListTile(
                contentPadding: EdgeInsets.zero,
                leading: Icon(models[name.key] == true
                    ? Icons.check_circle_outline
                    : Icons.download_for_offline_outlined),
                title: Text(name.value),
                subtitle: Text(models[name.key] == true
                    ? 'Model tersedia'
                    : 'Model belum dipasang dalam paket aplikasi')),
          ListTile(
              contentPadding: EdgeInsets.zero,
              leading: const Icon(Icons.record_voice_over_outlined),
              title: const Text('Suara Bahasa Indonesia'),
              subtitle: Text(widget.status['ttsReady'] == true
                  ? 'Suara di perangkat siap'
                  : 'Pasang suara Bahasa Indonesia pada pengaturan telepon')),
          OutlinedButton(
              onPressed: () => widget.native.call<void>('ttsSettings'),
              child: const Text('Buka pengaturan suara telepon')),
          if (widget.status.containsKey('arDepth'))
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: Icon(widget.status['arDepth'] == true
                  ? Icons.check_circle_outline
                  : Icons.info_outline),
              title: const Text('Jarak dan arahan jalan (ARCore Depth)'),
              subtitle: Text(widget.status['arDepth'] == true
                  ? 'Perangkat mendukung pengukuran jarak'
                  : 'Perangkat tidak mendukung ARCore Depth: hanya arah, tanpa jarak meter')),
          if (widget.status.containsKey('gemmaReady')) ...[
            const SizedBox(height: 24),
            const Text('Gemma 4 lokal',
                style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
            const SizedBox(height: 8),
            const Text(
                'Gemma 4 E2B melihat foto kamera dan menjelaskan objek beserta arah dan jaraknya. '
                'Model diunduh sekali (2,6 GB, sebaiknya lewat Wi-Fi), lalu berjalan tanpa internet. '
                'Perlu HP dengan RAM minimal 6 GB.'),
            ValueListenableBuilder<GemmaDownload>(
                valueListenable: widget.gemma,
                builder: (context, gemma, _) => Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          const SizedBox(height: 12),
                          Semantics(
                              liveRegion: true,
                              child: Text(gemma.describe())),
                          if (gemma.running || (!gemma.ready && gemma.received > 0))
                            Padding(
                                padding: const EdgeInsets.only(top: 8),
                                child: LinearProgressIndicator(
                                    value: gemma.fraction,
                                    semanticsLabel: 'Progres unduhan Gemma')),
                          const SizedBox(height: 12),
                          if (gemma.running)
                            OutlinedButton(
                                onPressed: () => widget.native
                                    .call<void>('cancelGemmaDownload'),
                                child: const Text('Jeda unduhan'))
                          else if (!gemma.ready)
                            FilledButton(
                                onPressed: () async {
                                  try {
                                    await widget.native.call<void>('downloadGemma');
                                    widget.gemma.value = GemmaDownload(
                                        received: gemma.received,
                                        total: gemma.total,
                                        running: true);
                                  } on PlatformException catch (e) {
                                    if (mounted)
                                      setState(() => _notice =
                                          e.message ?? 'Unduhan gagal dimulai.');
                                  }
                                },
                                child: Text(gemma.received > 0
                                    ? 'Lanjutkan unduh Gemma 4'
                                    : 'Unduh Gemma 4 (2,6 GB)'))
                          else
                            TextButton(
                                onPressed: () async {
                                  try {
                                    await widget.native.call<void>('deleteGemma');
                                    widget.gemma.value =
                                        GemmaDownload(total: gemma.total);
                                  } on PlatformException catch (e) {
                                    if (mounted)
                                      setState(() => _notice =
                                          e.message ?? 'Gagal menghapus.');
                                  }
                                },
                                child: const Text('Hapus model Gemma dari HP')),
                        ])),
          ],
          const SizedBox(height: 24),
          const Text('Penjelasan oleh layanan online',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Izinkan mode online'),
              subtitle: const Text(
                  'Hanya tombol Jelaskan foto yang mengirim gambar ke layanan online. Mode ini kembali diproses di perangkat ketika aplikasi dibuka ulang.'),
              value: _online,
              onChanged: (value) => setState(() => _online = value)),
          const SizedBox(height: 12),
          TextField(
              controller: _model,
              decoration: const InputDecoration(
                  labelText: 'Model online dengan dukungan gambar',
                  hintText: 'Isi model ID yang tersedia pada akun Anda'),
              autocorrect: false),
          const SizedBox(height: 16),
          TextField(
              controller: _key,
              obscureText: true,
              autocorrect: false,
              enableSuggestions: false,
              decoration: InputDecoration(
                  labelText: widget.status['hasApiKey'] == true
                      ? 'API key baru (kosong = pertahankan)'
                      : 'API key layanan online')),
          const SizedBox(height: 12),
          const Text(
              'Kunci disimpan terenkripsi di HP untuk demo pribadi. Jangan membagikan kunci atau memasukkannya ke kode sumber.'),
          TextButton(
              onPressed: () async {
                await widget.native.call<void>('deleteApiKey');
                if (mounted) setState(() => _notice = 'API key dihapus.');
              },
              child: const Text('Hapus API key tersimpan')),
          if (_notice.isNotEmpty) Text(_notice),
          const SizedBox(height: 16),
          FilledButton(
              onPressed: _save, child: const Text('Simpan pengaturan')),
          const SizedBox(height: 20),
          OutlinedButton(
              onPressed: () async {
                final path = await widget.native.call<String>('exportMetrics');
                if (mounted)
                  setState(() => _notice = path ?? 'Ekspor dibatalkan.');
              },
              child: const Text('Ekspor metrik penelitian (CSV)')),
          const SizedBox(height: 24),
          const Text('Diagnostik pengembang',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          const Text(
              'Keluaran teknis untuk pencatatan penelitian. Pembaca layar melewati isinya.',
              style: TextStyle(fontSize: 14, color: Color(0xffb5c8d0))),
          OutlinedButton(
              onPressed: _loadDiagnostics,
              child: const Text('Muat diagnostik perangkat')),
          // Rule 9: a key-value dump reads as unparseable noise through a screen
          // reader, so the panel is excluded and the button above announces it.
          if (_diagnostics.isNotEmpty)
            ExcludeSemantics(
                child: Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(12),
                    margin: const EdgeInsets.only(top: 12),
                    decoration: BoxDecoration(
                        color: const Color(0xff172930),
                        borderRadius: BorderRadius.circular(12)),
                    child: Text(_diagnostics,
                        style: const TextStyle(
                            fontFamily: 'monospace', fontSize: 13)))),
        ]));
  }
}

class FamilyPage extends StatefulWidget {
  const FamilyPage({super.key, required this.native});
  final NativeBridge native;
  @override
  State<FamilyPage> createState() => _FamilyPageState();
}

class _FamilyPageState extends State<FamilyPage> {
  final _name = TextEditingController();
  List<Map<Object?, Object?>> _profiles = [];
  String _message =
      'Daftarkan 5 foto dengan arah wajah berbeda. Sistem akan menyebutkan arahan lewat suara.';
  int _count = 0;
  bool _busy = false;
  bool _announceMessage = false;
  bool _cameraAllowed = false;
  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Widget _gated(Widget child) => MergeSemantics(
      child: Semantics(
          hint: _busy
              ? 'Belum dapat dipakai, pemeriksaan wajah sedang berjalan'
              : null,
          child: child));

  Future<void> _load() async {
    var allowed = _cameraAllowed;
    try {
      allowed = (await widget.native.status())['cameraPermission'] == true;
    } on PlatformException catch (_) {
    } on MissingPluginException {}
    final profiles = await widget.native.call<List>('listFamily') ?? [];
    if (mounted)
      setState(() {
        _cameraAllowed = allowed;
        _profiles =
            profiles.map((p) => Map<Object?, Object?>.from(p as Map)).toList();
      });
  }

  Future<void> _ensureCamera() async {
    var allowed = false;
    String? failure;
    try {
      allowed = await widget.native.call<bool>('requestCamera') ?? false;
      if (!allowed)
        failure =
            'Izin kamera diperlukan. Aktifkan melalui pengaturan aplikasi.';
    } on PlatformException catch (e) {
      failure = e.message ?? 'Kamera tidak tersedia.';
    }
    if (!mounted) return;
    setState(() {
      _cameraAllowed = allowed;
      if (failure != null) {
        _message = failure;
        _announceMessage = true;
      }
    });
  }

  Future<void> _capture() async {
    if (_name.text.trim().isEmpty) {
      setState(() {
        _message = 'Isi nama panggilan terlebih dahulu.';
        _announceMessage = true;
      });
      return;
    }
    setState(() => _busy = true);
    try {
      final allowed = await widget.native.call<bool>('requestCamera') ?? false;
      if (mounted) setState(() => _cameraAllowed = allowed);
      if (!allowed)
        throw PlatformException(
            code: 'permission', message: 'Izin kamera diperlukan.');
      final count = await widget.native
              .call<int>('enrollFace', {'name': _name.text.trim()}) ??
          0;
      if (mounted)
        setState(() {
          _count = count;
          _announceMessage = false;
          _message = count == 5
              ? 'Profil tersimpan. Anda dapat mengenali wajah ini di perangkat.'
              : 'Foto $count dari 5 diterima. Ubah sedikit arah wajah untuk foto berikutnya.';
        });
      await widget.native.speak(_message);
      if (count == 5) {
        _name.clear();
        _count = 0;
        await _load();
      }
    } on PlatformException catch (e) {
      if (mounted)
        setState(() {
          _message = e.message ?? 'Wajah belum dapat didaftarkan.';
          _announceMessage = true;
        });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  void dispose() {
    _name.dispose();
    unawaited(widget.native.call<void>('cancelEnrollment'));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
      appBar: AppBar(title: const Text('Wajah keluarga')),
      body: ListView(padding: const EdgeInsets.all(20), children: [
        const Text('Kenali orang terdekat',
            style: TextStyle(fontSize: 25, fontWeight: FontWeight.bold)),
        const SizedBox(height: 12),
        const Text(
            'Daftarkan dengan sepengetahuan orang tersebut. Data wajah disimpan di HP dan bisa dihapus kapan saja.'),
        const SizedBox(height: 16),
        SizedBox(
            height: 230,
            child: _cameraAllowed
                ? const CameraPreview()
                : ColoredBox(
                    color: const Color(0xff172930),
                    child: Center(
                        child: TextButton.icon(
                            onPressed: _ensureCamera,
                            icon: const Icon(Icons.camera_alt_outlined),
                            label: const Text('Aktifkan kamera'))))),
        const SizedBox(height: 16),
        TextField(
            controller: _name,
            enabled: !_busy && _count == 0,
            maxLength: 40,
            decoration: const InputDecoration(
                labelText: 'Nama panggilan, misalnya Istri')),
        _gated(FilledButton.icon(
            onPressed: _busy ? null : _capture,
            icon: const Icon(Icons.camera_alt_outlined),
            label: Text(_busy
                ? 'Memeriksa wajah…'
                : 'Ambil foto ${_count + 1} dari 5'))),
        const SizedBox(height: 12),
        Semantics(
            liveRegion: _announceMessage,
            child: Text(_message, style: const TextStyle(fontSize: 17))),
        _gated(TextButton(
            onPressed: _busy
                ? null
                : () async {
                    await widget.native.call<void>('cancelEnrollment');
                    if (mounted)
                      setState(() {
                        _count = 0;
                        _message = 'Pendaftaran dibatalkan.';
                        _announceMessage = true;
                      });
                  },
            child: const Text('Batalkan pendaftaran'))),
        const Divider(height: 32),
        if (_profiles.isEmpty) const Text('Belum ada keluarga terdaftar.'),
        for (final profile in _profiles)
          ListTile(
              contentPadding: EdgeInsets.zero,
              leading: const Icon(Icons.person_outline),
              title: Text(profile['name'] as String),
              trailing: IconButton(
                  tooltip: 'Hapus ${profile['name']}',
                  icon: const Icon(Icons.delete_outline),
                  onPressed: () async {
                    final confirmed = await showDialog<bool>(
                        context: context,
                        builder: (context) => AlertDialog(
                                title: const Text('Hapus profil wajah?'),
                                content: Text(
                                    'Data ${profile['name']} akan dihapus dari HP.'),
                                actions: [
                                  TextButton(
                                      onPressed: () =>
                                          Navigator.pop(context, false),
                                      child: const Text('Batal')),
                                  FilledButton(
                                      onPressed: () =>
                                          Navigator.pop(context, true),
                                      child: const Text('Hapus'))
                                ]));
                    if (confirmed == true) {
                      await widget.native
                          .call<void>('deleteFamily', {'id': profile['id']});
                      await _load();
                    }
                  })),
      ]));
}

/// Download state of the on-demand Gemma 4 model.
class GemmaDownload {
  const GemmaDownload(
      {this.received = 0,
      this.total = 0,
      this.ready = false,
      this.running = false,
      this.message = ''});
  final int received, total;
  final bool ready, running;
  final String message;
  double? get fraction => total > 0 ? received / total : null;
  String describe() {
    if (ready) return 'Gemma 4 siap dipakai tanpa internet.';
    final percent = total > 0 ? (received * 100 ~/ total) : 0;
    final mb = received ~/ 1000000, totalMb = total ~/ 1000000;
    if (running) return 'Mengunduh Gemma 4: $percent% ($mb dari $totalMb MB).';
    if (message.isNotEmpty) return message;
    if (received > 0) return 'Unduhan dijeda di $percent%.';
    return 'Gemma 4 belum diunduh.';
  }
}
