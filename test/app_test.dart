import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iris/camera_preview.dart';
import 'package:iris/main.dart';
import 'package:iris/native_bridge.dart';

// A 1x1 PNG, so the photo thumbnail decodes in widget tests.
final onePixelPng = Uint8List.fromList(const [
  137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, 196,
  137, 0, 0, 0, 13, 73, 68, 65, 84, 120, 156, 99, 248, 15, 4, 0, 9, 251, 3, 253, 227, 85, 242, 156, 0, 0, 0, 0, 73,
  69, 78, 68, 174, 66, 96, 130]);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final calls = <MethodCall>[];
  Completer<String>? listening;
  Completer<String>? qwenAnswer;
  bool speechFails = false;
  // Android with the IRIS agent reports Gemma and ARCore state; iOS does not.
  bool agentPlatform = false;
  bool gemmaReady = true;
  String heard = '';
  Completer<Map<String, Object?>>? agentAnswer;
  setUp(() {
    calls.clear();
    listening = null;
    qwenAnswer = null;
    speechFails = false;
    agentPlatform = false;
    gemmaReady = true;
    heard = '';
    agentAnswer = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(NativeBridge.channel, (call) async {
      calls.add(call);
      if (call.method == 'requestMicrophone') return true;
      if (call.method == 'listen') return listening?.future ?? heard;
      if (call.method == 'agent')
        return agentAnswer?.future ??
            {
              'answer': 'Ada kursi di kiri, dekat.',
              'timings': 'rute cari benda · YOLO-World 0.4 s · total 0.4 s',
              'route': 'cari benda',
              'steps': ['YOLO-World — cari chair (0.4 s): kursi: 1'],
              'photo': false,
            };
      if (call.method == 'capturePhoto') return {'jpeg': onePixelPng};
      if (call.method == 'requestCamera') return true;
      if (call.method == 'findSeats')
        return 'Ada satu tempat duduk kosong: kursi, 1,8 meter, 20 derajat ke kiri.';
      if (call.method == 'askQwen')
        return qwenAnswer?.future ?? 'Jawaban Qwen lokal.';
      if (call.method == 'speak' && speechFails) {
        throw PlatformException(code: 'tts', message: 'Suara belum siap.');
      }
      if (call.method == 'status')
        return {
          'cameraPermission': false,
          'ttsReady': true,
          'models': <String, bool>{'depth': true, 'qwen': true},
          if (agentPlatform) ...{
            'gemmaReady': gemmaReady,
            'gemmaTotal': 2588147712,
            'arDepth': true,
          },
        };
      if (call.method == 'listFamily') return [];
      return null;
    });
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('com.mfa.iris/events'), (_) async => null);
  });
  testWidgets('stopping Qwen suppresses late speech and defaults thinking off',
      (tester) async {
    qwenAnswer = Completer<String>();
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Tanya dengan suara'), 300);
    await tester.tap(find.text('Tanya dengan suara'));
    await tester.pump();
    await tester.pump();
    expect(calls.lastWhere((c) => c.method == 'askQwen').arguments['thinking'],
        isFalse);
    await tester.scrollUntilVisible(find.text('Berhenti'), 300);
    await tester.tap(find.text('Berhenti'));
    await tester.pumpAndSettle();
    qwenAnswer!.complete('Jawaban terlambat.');
    await tester.pumpAndSettle();
    expect(
        calls
            .where((c) => c.method == 'speak')
            .any((c) => c.arguments['text'] == 'Jawaban terlambat.'),
        isFalse);
  });

  testWidgets('opens offline with accessible actions and no upload',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    expect(find.text('IRIS'), findsOneWidget);
    expect(find.text('DI PERANGKAT · TANPA UNGGAH FOTO'), findsOneWidget);
    expect(find.text('Mulai pindai'), findsOneWidget);
    expect(calls.any((call) => call.method == 'describePhoto'), isFalse);
    expect(tester.takeException(), isNull);
  });
  testWidgets('online action is blocked before native image upload on device',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    final button = find.text('Jelaskan foto');
    await tester.scrollUntilVisible(button, 400);
    await tester.tap(button);
    await tester.pumpAndSettle();
    expect(calls.any((call) => call.method == 'describePhoto'), isFalse);
    expect(calls.where((c) => c.method == 'speak').last.arguments['text'],
        contains('Mode di perangkat aktif'));
  });
  testWidgets('settings reports the unified depth model as available',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Pengaturan dan kesiapan model'));
    await tester.pumpAndSettle();
    final tile = find.ancestor(
        of: find.text('Perkiraan jarak'),
        matching: find.byType(ListTile));
    expect(tile, findsOneWidget);
    expect(find.descendant(of: tile, matching: find.text('Model tersedia')),
        findsOneWidget);
    expect(find.text('Jarak dalam ruangan'), findsNothing);
    expect(find.text('Jarak luar ruangan'), findsNothing);
  });
  testWidgets('mode change stops previous processing', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Tulisan'));
    await tester.pumpAndSettle();
    expect(find.text('Baca tulisan'), findsOneWidget);
    expect(calls.any((c) => c.method == 'stop'), isTrue);
  });
  testWidgets('voice question passes thinking switch and speaks its answer',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Mode berpikir lebih lama'), 300);
    await tester.tap(find.text('Mode berpikir lebih lama'));
    await tester.pump();
    await tester.tap(find.text('Tanya dengan suara'));
    await tester.pumpAndSettle();
    final qwen = calls.lastWhere((call) => call.method == 'askQwen');
    expect(qwen.arguments['thinking'], isTrue);
    expect(calls.lastWhere((call) => call.method == 'speak').arguments['text'],
        'Jawaban Qwen lokal.');
  });
  testWidgets('phone layout with larger text does not overflow',
      (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    tester.platformDispatcher.textScaleFactorTestValue = 1.6;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });

  testWidgets('guide stops processing and preserves the last narration',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Tulisan'));
    await tester.pumpAndSettle();
    final previous =
        calls.lastWhere((c) => c.method == 'speak').arguments['text'];
    await tester.tap(find.byTooltip('Panduan penggunaan'));
    await tester.pumpAndSettle();
    expect(calls.last.method, 'stop');
    await tester.tap(find.text('Bacakan panduan'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments['text'], contains('berhenti otomatis'));
    await tester.tap(find.text('Tutup panduan'));
    await tester.pumpAndSettle();
    expect(calls.last.method, 'stop');
    await tester.scrollUntilVisible(find.text('Ulangi'), 300);
    await tester.tap(find.text('Ulangi'));
    await tester.pumpAndSettle();
    expect(calls.last.arguments['text'], previous);
  });

  testWidgets('repeat is disabled during recording and recovers after stop',
      (tester) async {
    listening = Completer<String>();
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Perintah'), 300);
    await tester.tap(find.text('Perintah'));
    await tester.pump();
    await tester.pump();
    await tester.scrollUntilVisible(find.text('Ulangi'), 200);
    final repeat = find.widgetWithText(TextButton, 'Ulangi');
    expect(tester.widget<TextButton>(repeat).onPressed, isNull);
    await tester.tap(find.text('Berhenti'));
    await tester.pump();
    listening!.complete('pindai');
    await tester.pumpAndSettle();
    expect(tester.widget<TextButton>(repeat).onPressed, isNotNull);
    expect(calls.any((c) => c.method == 'startScan'), isFalse);
  });

  testWidgets('TalkBack announcement is enabled when device speech fails',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Tulisan'));
    await tester.pumpAndSettle();
    Finder result() => find
        .ancestor(
            of: find.textContaining('Mode tulisan.'),
            matching: find.byType(Semantics))
        .first;
    await tester.scrollUntilVisible(find.text('Ulangi'), 300);
    expect(tester.widget<Semantics>(result()).properties.liveRegion, isFalse);
    speechFails = true;
    await tester.tap(find.text('Ulangi'));
    await tester.pumpAndSettle();
    expect(tester.widget<Semantics>(result()).properties.liveRegion, isTrue);
    expect(tester.takeException(), isNull);
  });

  testWidgets('family view offers a labeled camera affordance before permission',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Kelola wajah keluarga'), 300);
    await tester.tap(find.text('Kelola wajah keluarga'));
    await tester.pumpAndSettle();
    expect(find.text('Wajah keluarga'), findsOneWidget);
    expect(find.widgetWithText(TextButton, 'Aktifkan kamera'), findsOneWidget);
    expect(find.byType(CameraPreview), findsNothing);
  });

  testWidgets('guide supports large text on a narrow phone', (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    tester.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Panduan penggunaan'));
    await tester.pumpAndSettle();
    expect(find.text('Tutup panduan'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  String lastSpoken() =>
      calls.lastWhere((call) => call.method == 'speak').arguments['text'];

  Future<void> askIris(WidgetTester tester, String words) async {
    heard = words;
    final button = find.text('Tanya IRIS');
    await tester.scrollUntilVisible(button, 300);
    await tester.tap(button);
    await tester.pumpAndSettle();
  }

  testWidgets('IRIS controls are hidden where the agent is not reported',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    expect(find.text('Tanya IRIS', skipOffstage: false), findsNothing);
    expect(find.text('Mulai pemandu jalan', skipOffstage: false), findsNothing);
  });

  testWidgets('a question goes to the agent with what was heard',
      (tester) async {
    agentPlatform = true;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await askIris(tester, 'di mana kursi');
    final agent = calls.lastWhere((call) => call.method == 'agent');
    expect(agent.arguments['question'], 'di mana kursi');
    expect(lastSpoken(), 'Ada kursi di kiri, dekat.');
    // The agent's route, steps and timings stay on screen for the evaluation.
    expect(find.textContaining('rute cari benda', skipOffstage: false),
        findsOneWidget);
  });

  testWidgets('take a photo, then ask about it', (tester) async {
    agentPlatform = true;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('Ambil foto'), 300);
    await tester.tap(find.text('Ambil foto'));
    await tester.pumpAndSettle();
    expect(calls.where((call) => call.method == 'capturePhoto'), hasLength(1));
    expect(lastSpoken(), contains('Foto diambil'));
    expect(find.text('Hapus foto', skipOffstage: false), findsOneWidget);
    await askIris(tester, 'ini uang berapa');
    expect(calls.lastWhere((call) => call.method == 'agent').arguments['question'],
        'ini uang berapa');
    await askIris(tester, 'ambil foto');
    expect(calls.where((call) => call.method == 'capturePhoto'), hasLength(2));
  });

  testWidgets('without Gemma the agent explains how to get ready',
      (tester) async {
    agentPlatform = true;
    gemmaReady = false;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await askIris(tester, 'di depan saya ada apa');
    expect(calls.where((call) => call.method == 'agent'), isEmpty);
    expect(lastSpoken(), contains('Gemma 4 belum diunduh'));
  });

  testWidgets('walking request starts guidance and the button stops it',
      (tester) async {
    agentPlatform = true;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await askIris(tester, 'pandu saya jalan');
    expect(calls.where((call) => call.method == 'startWalk'), hasLength(1));
    expect(lastSpoken(), contains('Pemandu jalan aktif'));
    final stop = find.text('Hentikan pemandu jalan');
    await tester.scrollUntilVisible(stop, 300);
    await tester.tap(stop);
    await tester.pumpAndSettle();
    expect(lastSpoken(), 'Pemandu jalan dimatikan.');
    expect(find.text('Mulai pemandu jalan'), findsOneWidget);
  });

  testWidgets('stopping the agent suppresses a late answer', (tester) async {
    agentPlatform = true;
    agentAnswer = Completer<Map<String, Object?>>();
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    heard = 'di mana pintunya';
    await tester.scrollUntilVisible(find.text('Tanya IRIS'), 300);
    await tester.tap(find.text('Tanya IRIS'));
    await tester.pump();
    await tester.pump();
    await tester.scrollUntilVisible(find.text('Berhenti'), -300);
    await tester.tap(find.text('Berhenti'));
    await tester.pumpAndSettle();
    agentAnswer!.complete({'answer': 'Jawaban terlambat.', 'steps': [], 'timings': ''});
    await tester.pumpAndSettle();
    expect(
        calls
            .where((c) => c.method == 'speak')
            .any((c) => c.arguments['text'] == 'Jawaban terlambat.'),
        isFalse);
  });

  testWidgets('empty seat question uses the detector path', (tester) async {
    agentPlatform = true;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await askIris(tester, 'ada kursi kosong?');
    expect(calls.where((call) => call.method == 'agent'), isEmpty);
    expect(lastSpoken(), startsWith('Ada satu tempat duduk kosong'));
  });

  testWidgets('settings lists ARCore Depth and Gemma on the agent platform',
      (tester) async {
    agentPlatform = true;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Pengaturan dan kesiapan model'));
    await tester.pumpAndSettle();
    expect(find.text('Jarak dan arahan jalan (ARCore Depth)'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('Gemma 4 lokal'), 300);
    expect(find.text('Gemma 4 lokal'), findsOneWidget);
  });

  testWidgets('agent layout with larger text does not overflow',
      (tester) async {
    agentPlatform = true;
    tester.view.physicalSize = const Size(360, 720);
    tester.view.devicePixelRatio = 1;
    tester.platformDispatcher.textScaleFactorTestValue = 1.6;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });
}
