import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'domain.dart';
import 'native_bridge.dart';

// Any orientation: a tablet is usually held landscape. Locked to portrait, MIUI showed IRIS as
// a narrow column whose preview hid the sides of the frame that walking mode still measured
// ("it measured the desk on the left that was not on screen"). The camera now follows the screen.
void main() => runApp(const NetraApp());

const _ink = Color(0xff0b1114);
const _panel = Color(0xff142026);
const _mint = Color(0xff80efce);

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
              seedColor: _mint,
              brightness: Brightness.dark,
              primary: _mint,
              surface: _panel),
          scaffoldBackgroundColor: _ink,
          filledButtonTheme: FilledButtonThemeData(
              style: FilledButton.styleFrom(
                  minimumSize: const Size(64, 58),
                  textStyle: const TextStyle(
                      fontSize: 17, fontWeight: FontWeight.w700))),
          outlinedButtonTheme: OutlinedButtonThemeData(
              style: OutlinedButton.styleFrom(minimumSize: const Size(64, 56))),
          inputDecorationTheme:
              const InputDecorationTheme(border: OutlineInputBorder()),
        ),
        home: const HomePage(),
      );
}

/// What IRIS is doing right now; drives the status panel and the talk button.
enum Phase { idle, listening, working }

const _blue = Color(0xff2f6bff);
const _cyan = Color(0xff4dd8ff);
const _orange = Color(0xffff9f43);
const _green = Color(0xff4cd97b);


class HomePage extends StatefulWidget {
  const HomePage({super.key});
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> with WidgetsBindingObserver {
  final _native = NativeBridge();
  final _landmarks = <String, int>{};
  final _gemma = ValueNotifier<GemmaDownload>(const GemmaDownload());
  StreamSubscription<Map<Object?, Object?>>? _subscription;
  Map<Object?, Object?> _status = {};
  Phase _phase = Phase.idle;
  bool _walking = false;
  String _message = 'Tahan tombol biru lalu bicara.';
  String _heard = '';
  String _lastNarration = '';
  String _depthSource = '';
  // Live ARCore video while walking (ARCore owns the camera then), rotated upright on screen.
  Uint8List? _frame;
  /// The photo taken with "Ambil foto"; questions are about it until the next one (native keeps 2 min).
  Uint8List? _photo;
  List<String> _steps = const [];
  String _stepsTitle = '';
  int _frameTurns = 1;
  List<double> _sectors = const [];
  bool _online = false, _cameraAllowed = false, _greeted = false;
  bool _greetRetried = false, _holding = false;
  int _generation = 0;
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
      if (!mounted) return;
      setState(() {
        _status = status;
        _cameraAllowed = status['cameraPermission'] == true;
        if (!_gemma.value.running || status['gemmaDownloading'] != true) {
          _gemma.value = GemmaDownload(
              received: (status['gemmaBytes'] as num?)?.toInt() ?? 0,
              total: (status['gemmaTotal'] as num?)?.toInt() ?? 0,
              ready: status['gemmaReady'] == true,
              running: status['gemmaDownloading'] == true);
        }
      });
      if (!_greeted && status['ttsReady'] == true) {
        _greeted = true;
        await _say('IRIS siap. Tahan tombol biru di bawah, lalu bicara.');
      } else if (!_greeted && !_greetRetried) {
        // The TTS voice list may still be loading at start-up.
        _greetRetried = true;
        Timer(const Duration(seconds: 2), () => unawaited(_refresh()));
      }
    } on PlatformException catch (error) {
      _show(error.message ?? 'Tidak dapat membaca status perangkat.');
    } on MissingPluginException {
      _show('Jalankan aplikasi di Android untuk memakai kamera dan AI.');
    }
  }

  void _show(String text) {
    if (mounted) setState(() => _message = text);
  }

  Future<void> _say(String text) async {
    _show(text);
    _lastNarration = text;
    try {
      await _native.speak(text);
    } on PlatformException catch (_) {
      // The text stays on screen and in the live region for TalkBack.
    }
  }

  void _onEvent(Map<Object?, Object?> event) {
    if (!mounted) return;
    final type = event['type'];
    final current = event['generation'] == null || event['generation'] == _generation;
    if (type == 'ready') {
      unawaited(_refresh());
    } else if (type == 'status') {
      if (current && _phase != Phase.idle) _show(event['message'] as String? ?? '');
    } else if (type == 'error') {
      setState(() => _walking = false);
      unawaited(_say(event['message'] as String? ?? 'Pemrosesan gagal.'));
    } else if (type == 'preview' && _walking && current) {
      final bytes = event['jpeg'];
      if (bytes is Uint8List) {
        setState(() {
          _frame = bytes;
          _frameTurns = ((event['rotation'] as num?)?.toInt() ?? 90) ~/ 90;
        });
      }
    } else if (type == 'depthSource' && current) {
      setState(() => _depthSource = event['source'] as String? ?? '');
    } else if (type == 'hazard' && _walking && current) {
      _hazardAt = DateTime.now().millisecondsSinceEpoch;
      unawaited(_say(event['text'] as String? ?? ''));
    } else if (type == 'walk' && _walking && current) {
      _onWalk(event);
    } else if (type == 'gemmaDownload') {
      final state = event['state'];
      _gemma.value = GemmaDownload(
          received: (event['received'] as num?)?.toInt() ?? 0,
          total: (event['total'] as num?)?.toInt() ?? 0,
          ready: state == 'done',
          running: state == 'running',
          message: event['message'] as String? ?? '');
      if (state == 'done') {
        unawaited(_refresh());
        unawaited(_say('Gemma 4 selesai diunduh. IRIS siap memandu.'));
      } else if (state == 'error') {
        unawaited(_say(event['message'] as String? ?? 'Unduhan Gemma gagal.'));
      }
    }
  }

  void _onWalk(Map<Object?, Object?> event) {
    final now = DateTime.now().millisecondsSinceEpoch;
    final text = event['text'] as String? ?? '';
    final level = (event['level'] as num?)?.toInt() ?? 0;
    setState(() {
      _sectors = (event['sectors'] as List? ?? [])
          .map((value) => (value as num).toDouble())
          .toList();
      _depthSource = event['source'] as String? ?? _depthSource;
    });
    if (_phase != Phase.idle) return;
    // The panel always shows the current cue; the voice speaks only at announcement points.
    _show(text);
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
      // The cue stays on screen.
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

  Future<void> _stop() async {
    _generation++;
    _landmarks.clear();
    if (mounted) {
      setState(() {
        _phase = Phase.idle;
        _walking = false;
        _frame = null;
      });
    }
    try {
      await _native.call<void>('stop', {'generation': _generation});
    } on PlatformException catch (_) {}
  }

  Future<bool> _permissions() async {
    final camera = await _native.call<bool>('requestCamera') ?? false;
    if (mounted) setState(() => _cameraAllowed = camera);
    if (!camera) {
      await _say('Izin kamera diperlukan. Minta pendamping mengaktifkannya.');
      return false;
    }
    if (await _native.call<bool>('requestMicrophone') != true) {
      await _say('Izin mikrofon diperlukan. Minta pendamping mengaktifkannya.');
      return false;
    }
    return true;
  }

  Future<void> _startWalk() async {
    await _stop();
    if (!await _permissions()) return;
    try {
      await _native.call<void>('startWalk', {'generation': _generation});
      if (!mounted) return;
      setState(() => _walking = true);
      await _say('Pemandu jalan aktif. Tahan HP di depan dada dan gerakkan perlahan.');
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Pemandu jalan belum dapat dimulai.');
    }
  }

  /// Listen (until silence, or until the hold-to-talk button is released), then route.
  Future<void> _talk() async {
    final resumeWalk = _walking;
    await _stop();
    final generation = _generation;
    try {
      if (!await _permissions() || generation != _generation) return;
      setState(() {
        _phase = Phase.listening;
        _heard = '';
        _message = 'Mendengarkan…';
      });
      final heard = (await _native.call<String>('listen') ?? '').trim();
      if (!mounted || generation != _generation) return;
      setState(() {
        _heard = heard;
        _phase = Phase.working;
      });
      if (heard.isEmpty) {
        setState(() => _phase = Phase.idle);
        await _say('Belum terdengar. Tahan tombol lalu bicara lagi.');
        return;
      }
      await _route(heard, generation, resumeWalk);
    } on PlatformException catch (error) {
      if (mounted && generation == _generation) {
        setState(() => _phase = Phase.idle);
        await _say(error.message ?? 'Belum dapat diproses. Silakan coba lagi.');
      }
    }
  }

  Future<void> _route(String heard, int generation, bool resumeWalk) async {
    Future<void> answer(Future<String?> Function() task) async {
      final text = await task();
      if (!mounted || generation != _generation) return;
      setState(() => _phase = Phase.idle);
      if (text != null && text.isNotEmpty) await _say(text);
      unawaited(_refresh());
    }

    switch (parseRequest(heard)) {
      case Request.stop:
        await _stop();
        await _say('Berhenti.');
      case Request.repeat:
        setState(() => _phase = Phase.idle);
        await _say(_lastNarration.isEmpty
            ? 'Belum ada jawaban untuk diulangi.'
            : _lastNarration);
      case Request.help:
        setState(() => _phase = Phase.idle);
        await _say(usageGuide);
      case Request.walk:
        setState(() => _phase = Phase.idle);
        await _startWalk();
        return;
      case Request.seat:
        await answer(() => _native.call<String>('findSeats'));
      case Request.family:
        await answer(() => _native.call<String>('recognizeFamily'));
      case Request.describe when _online:
        await answer(() =>
            _native.call<String>('describePhoto', {'online': _online}));
      case Request.photo:
        setState(() => _phase = Phase.idle);
        await _capture();
        return;
      case Request.describe:
      case Request.agent:
        if (_status['gemmaReady'] != true) {
          setState(() => _phase = Phase.idle);
          await _say('Gemma 4 belum diunduh. '
              'Minta pendamping membuka Pengaturan lalu memilih Unduh Gemma 4.');
          return;
        }
        final reply = await _native.call<Map<Object?, Object?>>(
            'agent', {'question': heard});
        if (!mounted || generation != _generation || reply == null) return;
        final spoken = reply['answer'] as String? ?? '';
        setState(() {
          _phase = Phase.idle;
          _steps = [
            for (final step in (reply['steps'] as List<Object?>? ?? const []))
              '$step'
          ];
          _stepsTitle = reply['timings'] as String? ?? '';
          if (reply['photo'] != true) _photo = null;
        });
        _lastNarration = spoken;
        // The answer is spoken; the agent's steps and timings stay on screen for the evaluation.
        _show(spoken);
        try {
          await _native.speak(spoken);
        } on PlatformException catch (_) {}
        unawaited(_refresh());
    }
    // A question asked while walking should not end the walk.
    if (resumeWalk && mounted && generation == _generation && !_walking)
      await _startWalk();
  }

  Future<void> _capture() async {
    try {
      final reply = await _native.call<Map<Object?, Object?>>('capturePhoto');
      final bytes = reply?['jpeg'];
      if (!mounted) return;
      setState(() {
        _photo = bytes is Uint8List ? bytes : null;
        _steps = const [];
        _stepsTitle = '';
      });
      await _say('Foto diambil. Silakan bertanya tentang foto ini.');
    } on PlatformException catch (error) {
      await _say(error.message ?? 'Foto belum dapat diambil.');
    }
  }

  Future<void> _settings() async {
    await _stop();
    await _refresh();
    if (!mounted) return;
    final enabled = await Navigator.of(context).push<bool>(MaterialPageRoute(
        builder: (_) => SettingsPage(
            native: _native,
            status: _status,
            online: _online,
            gemma: _gemma)));
    if (mounted && enabled != null) setState(() => _online = enabled);
    await _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    unawaited(_subscription?.cancel());
    _gemma.dispose();
    super.dispose();
  }

  String _sectorLine() {
    if (_sectors.length != 5) return 'jalur: belum diukur';
    String m(double v) => '${v.toStringAsFixed(1).replaceAll('.', ',')}m';
    final left = _sectors[0] > _sectors[1] ? _sectors[0] : _sectors[1];
    final right = _sectors[3] > _sectors[4] ? _sectors[3] : _sectors[4];
    final state = _sectors[2] < .9
        ? 'berhenti'
        : _sectors[2] < 1.6
            ? 'pelan'
            : 'lega';
    return '$state || jalur: kiri ${m(left)} · tengah ${m(_sectors[2])} · kanan ${m(right)}';
  }

  @override
  Widget build(BuildContext context) {
    const mono = TextStyle(
        fontFamily: 'monospace', fontSize: 13, height: 1.45, color: _mint);
    final backend = _status['gemmaBackend'] as String?;
    final gemmaReady = _status['gemmaReady'] == true;
    final talking = _phase != Phase.idle;
    return Scaffold(
      backgroundColor: Colors.black,
      body: Stack(fit: StackFit.expand, children: [
        // Camera: CameraX preview, or ARCore frames while walking (ARCore owns the camera then).
        ExcludeSemantics(
          child: GestureDetector(
            key: const Key('talk-surface'),
            behavior: HitTestBehavior.opaque,
            // While walking, a thumb resting on the screen must not end guidance: only the blue
            // button, the Jalan pill and the spoken "berhenti" control it then.
            onTap: _walking ? null : _talk,
            onLongPress: _walking
                ? null
                : () async {
                    await _stop();
                    await _say('Berhenti.');
                  },
            // contain, not cover: what is on screen is exactly the frame being measured.
            child: _walking && _frame != null
                ? FittedBox(
                    fit: BoxFit.contain,
                    clipBehavior: Clip.hardEdge,
                    child: SizedBox(
                      width: _frameTurns.isOdd ? 480 : 640,
                      height: _frameTurns.isOdd ? 640 : 480,
                      child: RotatedBox(
                          quarterTurns: _frameTurns,
                          child: Image.memory(_frame!,
                              gaplessPlayback: true, fit: BoxFit.fill)),
                    ),
                  )
                : _cameraAllowed
                    ? const AndroidView(viewType: 'id.sahabatnetra/camera')
                    : const ColoredBox(color: _ink),
          ),
        ),
        // Status panel, as in Vision Assist: legend, path sectors, last cue, engine states.
        Positioned(
          left: 0,
          right: 0,
          top: 0,
          child: Container(
            color: Colors.black.withValues(alpha: .62),
            padding: EdgeInsets.fromLTRB(
                16, MediaQuery.paddingOf(context).top + 8, 16, 14),
            child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(children: [
                    const Expanded(
                      child: ExcludeSemantics(
                        child: Text('IRIS — pemandu suara',
                            style: TextStyle(
                                fontFamily: 'monospace',
                                fontSize: 13,
                                color: Colors.white70)),
                      ),
                    ),
                    IconButton(
                        tooltip: 'Pengaturan untuk pendamping',
                        onPressed: _settings,
                        icon: const Icon(Icons.tune_rounded, color: Colors.white70)),
                    Semantics(
                      button: true,
                      toggled: _walking,
                      label: _walking ? 'Pemandu jalan aktif. Ketuk untuk mematikan.' : 'Pemandu jalan mati. Ketuk untuk menyalakan.',
                      child: ExcludeSemantics(
                        child: GestureDetector(
                          key: const Key('walk-toggle'),
                          onTap: () async {
                            if (_walking) {
                              await _stop();
                              await _say('Pemandu jalan dimatikan.');
                            } else {
                              await _startWalk();
                            }
                          },
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
                            decoration: BoxDecoration(
                                color: _walking ? _green : Colors.white24,
                                borderRadius: BorderRadius.circular(20)),
                            child: Text(_walking ? 'Jalan ON' : 'Jalan OFF',
                                style: TextStyle(
                                    color: _walking ? Colors.black : Colors.white,
                                    fontWeight: FontWeight.w700,
                                    fontSize: 15)),
                          ),
                        ),
                      ),
                    ),
                  ]),
                  ExcludeSemantics(
                    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text(_sectorLine(), style: mono),
                      Text(
                          _walking
                              ? 'jalan ON — ${_depthSource.isEmpty ? 'menyiapkan kedalaman' : _depthSource} memindai jalur'
                              : 'jalan OFF — sebut "pandu saya jalan"',
                          style: mono.copyWith(color: Colors.white70)),
                    ]),
                  ),
                  const SizedBox(height: 6),
                  Semantics(
                    liveRegion: true,
                    child: Text(_message,
                        maxLines: 4,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(
                            color: Color(0xffffd23f),
                            fontSize: 22,
                            height: 1.3,
                            fontWeight: FontWeight.w700)),
                  ),
                  if (_heard.isNotEmpty)
                    Text('“$_heard”',
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(color: Colors.white70, fontSize: 15)),
                  // What the agent did for the last answer: who worked, on what, how long.
                  if (_stepsTitle.isNotEmpty)
                    ExcludeSemantics(
                      child: Padding(
                        padding: const EdgeInsets.only(top: 6),
                        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                          Text(_stepsTitle,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: mono.copyWith(color: _cyan)),
                          for (final step in _steps.take(8))
                            Text('· $step',
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                                style: mono.copyWith(fontSize: 11.5, color: Colors.white70)),
                        ]),
                      ),
                    ),
                  const SizedBox(height: 4),
                  ExcludeSemantics(
                    child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      Text('LLM backend: ${backend ?? (gemmaReady ? 'dimuat saat ditanya' : '-')}',
                          style: mono.copyWith(color: _green)),
                      Text('gemma: ${gemmaReady ? 'siap' : 'belum diunduh'} — ${_phase == Phase.working ? 'berpikir' : 'menunggu'}',
                          style: mono.copyWith(color: _cyan)),
                      Text('mic: ${_phase == Phase.listening ? 'mendengarkan' : 'siap'}',
                          style: mono.copyWith(color: _orange)),
                    ]),
                  ),
                ]),
          ),
        ),
        // Take the photo first, then ask about it.
        Positioned(
          left: 24,
          right: 24,
          bottom: MediaQuery.paddingOf(context).bottom + 108,
          child: Semantics(
            button: true,
            label: _photo == null
                ? 'Ambil foto, lalu tanyakan sesuatu tentang foto itu'
                : 'Foto sudah diambil. Ketuk untuk mengambil foto baru. Tekan lama untuk menghapus.',
            child: GestureDetector(
              key: const Key('take-photo'),
              onTap: _walking || talking ? null : _capture,
              onLongPress: _photo == null
                  ? null
                  : () async {
                      await _native.call<void>('clearPhoto');
                      setState(() => _photo = null);
                      await _say('Foto dihapus. Pertanyaan berikutnya memakai kamera.');
                    },
              child: Container(
                height: 64,
                padding: const EdgeInsets.symmetric(horizontal: 12),
                decoration: BoxDecoration(
                    color: Colors.white12,
                    border: Border.all(color: Colors.white38, width: 1.5),
                    borderRadius: BorderRadius.circular(32)),
                child: ExcludeSemantics(
                  child: Row(mainAxisAlignment: MainAxisAlignment.center, children: [
                    if (_photo != null)
                      Padding(
                        padding: const EdgeInsets.only(right: 12),
                        child: ClipRRect(
                            borderRadius: BorderRadius.circular(8),
                            child: Image.memory(_photo!, height: 46, width: 62, fit: BoxFit.cover)),
                      )
                    else
                      const Padding(
                        padding: EdgeInsets.only(right: 10),
                        child: Icon(Icons.photo_camera_rounded, color: Colors.white, size: 28),
                      ),
                    Flexible(
                      child: Text(_photo == null ? 'Ambil foto' : 'Foto siap — tanyakan',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(color: Colors.white, fontSize: 20, fontWeight: FontWeight.w700)),
                    ),
                  ]),
                ),
              ),
            ),
          ),
        ),
        // Hold to talk.
        Positioned(
          left: 24,
          right: 24,
          bottom: MediaQuery.paddingOf(context).bottom + 20,
          child: Semantics(
            button: true,
            label: 'Tahan untuk bicara',
            onTapHint: 'bicara',
            child: GestureDetector(
              key: const Key('hold-to-talk'),
              onTap: _talk,
              onLongPressStart: (_) {
                _holding = true;
                unawaited(_talk());
              },
              onLongPressEnd: (_) {
                if (!_holding) return;
                _holding = false;
                unawaited(_native.call<void>('finishListening'));
              },
              child: AnimatedContainer(
                duration: const Duration(milliseconds: 150),
                height: 76,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                    color: talking ? const Color(0xff1f4fd1) : _blue,
                    borderRadius: BorderRadius.circular(38)),
                child: ExcludeSemantics(
                  child: Text(
                      switch (_phase) {
                        Phase.listening => 'Mendengarkan… lepas untuk kirim',
                        Phase.working => 'Memproses…',
                        Phase.idle => 'Tahan untuk bicara',
                      },
                      style: const TextStyle(
                          color: Colors.white, fontSize: 22, fontWeight: FontWeight.w700)),
                ),
              ),
            ),
          ),
        ),
      ]),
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
  Future<void> _save() async {
    try {
      await widget.native.call<void>('saveSettings',
          {'apiKey': _key.text.trim(), 'model': _model.text.trim()});
      if (mounted) Navigator.pop(context, _online);
    } on PlatformException catch (e) {
      if (mounted) setState(() => _notice = e.message ?? 'Gagal menyimpan.');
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
          const Text('Kesiapan offline',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          ListTile(
              contentPadding: EdgeInsets.zero,
              leading: Icon(widget.status['arDepth'] == true
                  ? Icons.check_circle_outline
                  : Icons.info_outline),
              title: const Text('Jarak dan arahan jalan (ARCore Depth)'),
              subtitle: Text(widget.status['arDepth'] == true
                  ? 'Perangkat mendukung pengukuran jarak'
                  : 'Perangkat tidak mendukung ARCore Depth: hanya arah, tanpa jarak meter')),
          for (final name in {
            'objects': 'Deteksi benda saat berjalan (YOLOv8n)',
            'agentWorld': 'Deteksi benda untuk pertanyaan (YOLO-World)',
            'face': 'Pengenalan keluarga',
            'speech': 'Pengenal suara cadangan (Whisper)'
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
                  ? 'Suara offline siap'
                  : 'Pasang suara offline Bahasa Indonesia pada pengaturan Android')),
          OutlinedButton(
              onPressed: () => widget.native.call<void>('ttsSettings'),
              child: const Text('Pengaturan suara Android')),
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
          const SizedBox(height: 24),
          const Text('Wajah keluarga',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          const SizedBox(height: 8),
          const Text(
              'Daftarkan wajah agar IRIS dapat menjawab ketika pengguna bertanya siapa ini.'),
          const SizedBox(height: 12),
          OutlinedButton.icon(
              onPressed: () => Navigator.of(context).push<void>(
                  MaterialPageRoute(
                      builder: (_) => FamilyPage(native: widget.native))),
              icon: const Icon(Icons.person_add_alt),
              label: const Text('Kelola wajah keluarga')),
          const SizedBox(height: 24),
          const Text('Penjelasan GPT',
              style: TextStyle(fontSize: 24, fontWeight: FontWeight.bold)),
          SwitchListTile(
              contentPadding: EdgeInsets.zero,
              title: const Text('Izinkan mode online'),
              subtitle: const Text(
                  'Hanya tombol Jelaskan foto yang mengirim gambar ke OpenAI. Mode ini kembali offline ketika aplikasi dibuka ulang.'),
              value: _online,
              onChanged: (value) => setState(() => _online = value)),
          const SizedBox(height: 12),
          TextField(
              controller: _model,
              decoration: const InputDecoration(
                  labelText: 'Model GPT dengan dukungan gambar',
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
                      : 'API key OpenAI')),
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
      'Pendamping dapat mendaftarkan 5 foto dengan arah wajah berbeda.';
  int _count = 0;
  bool _busy = false;
  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    final profiles = await widget.native.call<List>('listFamily') ?? [];
    if (mounted)
      setState(() => _profiles =
          profiles.map((p) => Map<Object?, Object?>.from(p as Map)).toList());
  }

  Future<void> _capture() async {
    if (_name.text.trim().isEmpty) {
      setState(() => _message = 'Isi nama panggilan terlebih dahulu.');
      return;
    }
    setState(() => _busy = true);
    try {
      final allowed = await widget.native.call<bool>('requestCamera') ?? false;
      if (!allowed)
        throw PlatformException(
            code: 'permission', message: 'Izin kamera diperlukan.');
      final count = await widget.native
              .call<int>('enrollFace', {'name': _name.text.trim()}) ??
          0;
      if (mounted)
        setState(() {
          _count = count;
          _message = count == 5
              ? 'Profil tersimpan. Anda dapat mengenali wajah ini secara offline.'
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
        setState(
            () => _message = e.message ?? 'Wajah belum dapat didaftarkan.');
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
        const SizedBox(
            height: 230,
            child: AndroidView(viewType: 'id.sahabatnetra/camera')),
        const SizedBox(height: 16),
        TextField(
            controller: _name,
            enabled: !_busy && _count == 0,
            maxLength: 40,
            decoration: const InputDecoration(
                labelText: 'Nama panggilan, misalnya Istri')),
        FilledButton.icon(
            onPressed: _busy ? null : _capture,
            icon: const Icon(Icons.camera_alt_outlined),
            label: Text(_busy
                ? 'Memeriksa wajah…'
                : 'Ambil foto ${_count + 1} dari 5')),
        const SizedBox(height: 12),
        Text(_message, style: const TextStyle(fontSize: 17)),
        TextButton(
            onPressed: _busy
                ? null
                : () async {
                    await widget.native.call<void>('cancelEnrollment');
                    if (mounted)
                      setState(() {
                        _count = 0;
                        _message = 'Pendaftaran dibatalkan.';
                      });
                  },
            child: const Text('Batalkan pendaftaran')),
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
