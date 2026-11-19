import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sahabat_netra/main.dart';
import 'package:sahabat_netra/native_bridge.dart';

// A 1x1 PNG, so the photo thumbnail decodes in widget tests.
final onePixelPng = Uint8List.fromList(const [
  137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, 196,
  137, 0, 0, 0, 13, 73, 68, 65, 84, 120, 156, 99, 248, 15, 4, 0, 9, 251, 3, 253, 227, 85, 242, 156, 0, 0, 0, 0, 73,
  69, 78, 68, 174, 66, 96, 130]);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final calls = <MethodCall>[];
  String heard = '';
  Completer<Map<String, Object?>>? agentAnswer;
  bool gemmaReady = true;
  setUp(() {
    calls.clear();
    heard = '';
    agentAnswer = null;
    gemmaReady = true;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(NativeBridge.channel, (call) async {
      calls.add(call);
      switch (call.method) {
        case 'requestMicrophone':
        case 'requestCamera':
          return true;
        case 'listen':
          return heard;
        case 'agent':
          return agentAnswer?.future ??
              {
                'answer': 'Ada kursi di kiri, dekat.',
                'timings': 'rute cari benda · YOLO-World 0.4 s · total 0.4 s',
                'route': 'cari benda',
                'steps': ['YOLO-World — cari chair (0.4 s): kursi: 1'],
                'photo': false,
              };
        case 'capturePhoto':
          return {'jpeg': onePixelPng};
        case 'findSeats':
          return 'Ada satu tempat duduk kosong: kursi, 1,8 meter, 20 derajat ke kiri.';
        case 'status':
          return {
            'cameraPermission': false,
            'ttsReady': true,
            'gemmaReady': gemmaReady,
            'gemmaTotal': 2588147712,
            'arDepth': true,
            'models': <String, bool>{'objects': true, 'agentWorld': true, 'face': true, 'speech': true}
          };
        case 'listFamily':
          return [];
      }
      return null;
    });
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('id.sahabatnetra/events'), (_) async => null);
  });

  String lastSpoken() =>
      calls.lastWhere((call) => call.method == 'speak').arguments['text'];

  Future<void> talk(WidgetTester tester, String words) async {
    heard = words;
    await tester.tap(find.byKey(const Key('talk-surface')));
    await tester.pumpAndSettle();
  }

  testWidgets('greets once and offers a single tap target', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    expect(lastSpoken(), contains('IRIS siap'));
    expect(find.byKey(const Key('talk-surface')), findsOneWidget);
    expect(find.text('Tahan untuk bicara'), findsOneWidget);
    expect(find.text('Jalan OFF'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('a question goes to the agent with what was heard',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'di mana kursi');
    final agent = calls.lastWhere((call) => call.method == 'agent');
    expect(agent.arguments['question'], 'di mana kursi');
    expect(lastSpoken(), 'Ada kursi di kiri, dekat.');
    // The agent's route, steps and timings stay on screen for the evaluation.
    expect(find.textContaining('rute cari benda'), findsOneWidget);
  });

  testWidgets('take a photo, then ask about it', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('take-photo')));
    await tester.pumpAndSettle();
    expect(calls.where((call) => call.method == 'capturePhoto'), hasLength(1));
    expect(lastSpoken(), contains('Foto diambil'));
    expect(find.text('Foto siap — tanyakan'), findsOneWidget);
    await talk(tester, 'ini uang berapa');
    expect(calls.lastWhere((call) => call.method == 'agent').arguments['question'], 'ini uang berapa');
    await talk(tester, 'ambil foto');
    expect(calls.where((call) => call.method == 'capturePhoto'), hasLength(2));
  });

  testWidgets('without Gemma the agent explains how to get ready',
      (tester) async {
    gemmaReady = false;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'di depan saya ada apa');
    expect(calls.where((call) => call.method == 'agent'), isEmpty);
    expect(lastSpoken(), contains('Gemma 4 belum diunduh'));
  });

  testWidgets('walking request starts guidance mode', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'pandu saya jalan');
    expect(calls.where((call) => call.method == 'startWalk'), hasLength(1));
    expect(lastSpoken(), contains('Pemandu jalan aktif'));
    expect(find.text('Jalan ON'), findsOneWidget);
  });

  testWidgets('long press stops and a late answer stays silent',
      (tester) async {
    agentAnswer = Completer<Map<String, Object?>>();
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    heard = 'di mana pintunya';
    await tester.tap(find.byKey(const Key('talk-surface')));
    await tester.pump();
    await tester.pump();
    await tester.longPress(find.byKey(const Key('talk-surface')));
    await tester.pumpAndSettle();
    expect(lastSpoken(), 'Berhenti.');
    agentAnswer!.complete({'answer': 'Jawaban terlambat.', 'steps': [], 'timings': ''});
    await tester.pumpAndSettle();
    expect(
        calls
            .where((c) => c.method == 'speak')
            .any((c) => c.arguments['text'] == 'Jawaban terlambat.'),
        isFalse);
  });

  testWidgets('empty seat question uses the detector path', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'ada kursi kosong?');
    expect(calls.where((call) => call.method == 'agent'), isEmpty);
    expect(lastSpoken(), startsWith('Ada satu tempat duduk kosong'));
  });

  testWidgets('walk toggle starts and stops guidance', (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('walk-toggle')));
    await tester.pumpAndSettle();
    expect(calls.where((call) => call.method == 'startWalk'), hasLength(1));
    expect(find.text('Jalan ON'), findsOneWidget);
    await tester.tap(find.byKey(const Key('walk-toggle')));
    await tester.pumpAndSettle();
    expect(find.text('Jalan OFF'), findsOneWidget);
    expect(lastSpoken(), 'Pemandu jalan dimatikan.');
  });

  testWidgets('touching the camera area does not stop walking guidance',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('walk-toggle')));
    await tester.pumpAndSettle();
    final stops = calls.where((call) => call.method == 'stop').length;
    await tester.tap(find.byKey(const Key('talk-surface')));
    await tester.longPress(find.byKey(const Key('talk-surface')));
    await tester.pumpAndSettle();
    expect(calls.where((call) => call.method == 'stop').length, stops);
    expect(find.text('Jalan ON'), findsOneWidget);
  });

  testWidgets('holding the talk button finishes listening on release',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    heard = 'di mana pintunya';
    final gesture = await tester.startGesture(
        tester.getCenter(find.byKey(const Key('hold-to-talk'))));
    await tester.pump(const Duration(milliseconds: 700));
    await gesture.up();
    await tester.pumpAndSettle();
    expect(calls.any((call) => call.method == 'finishListening'), isTrue);
    expect(calls.any((call) => call.method == 'agent'), isTrue);
  });

  testWidgets('narrow phone with large text does not overflow',
      (tester) async {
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

  testWidgets('settings lists the depth model and the family page',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Pengaturan untuk pendamping'));
    await tester.pumpAndSettle();
    expect(find.text('Jarak dan arahan jalan (ARCore Depth)'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('Kelola wajah keluarga'), 300);
    expect(find.text('Kelola wajah keluarga'), findsOneWidget);
  });
}
