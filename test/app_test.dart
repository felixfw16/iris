import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sahabat_netra/main.dart';
import 'package:sahabat_netra/native_bridge.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final calls = <MethodCall>[];
  String heard = '';
  Completer<String>? guideAnswer;
  bool gemmaReady = true;
  setUp(() {
    calls.clear();
    heard = '';
    guideAnswer = null;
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
        case 'guide':
          return guideAnswer?.future ??
              'Ada kursi, 1,8 meter, 25 derajat ke kiri.';
        case 'readText':
          return 'OBAT BATUK';
        case 'findSeats':
          return 'Ada satu tempat duduk kosong: kursi, 1,8 meter, 20 derajat ke kiri.';
        case 'status':
          return {
            'cameraPermission': false,
            'ttsReady': true,
            'gemmaReady': gemmaReady,
            'gemmaTotal': 2588147712,
            'models': <String, bool>{'tips': true, 'face': true, 'speech': true}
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

  testWidgets('a question goes to the guide with what was heard',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'di depan saya ada apa');
    final guide = calls.lastWhere((call) => call.method == 'guide');
    expect(guide.arguments['question'], 'di depan saya ada apa');
    expect(lastSpoken(), 'Ada kursi, 1,8 meter, 25 derajat ke kiri.');
  });

  testWidgets('without Gemma the guide explains how to get ready',
      (tester) async {
    gemmaReady = false;
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'di depan saya ada apa');
    expect(calls.where((call) => call.method == 'guide'), isEmpty);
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

  testWidgets('reading and money requests use the camera text',
      (tester) async {
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    await talk(tester, 'bacakan tulisan ini');
    expect(lastSpoken(), 'OBAT BATUK');
    await talk(tester, 'ini uang berapa');
    expect(lastSpoken(), contains('belum terbaca'));
  });

  testWidgets('long press stops and a late answer stays silent',
      (tester) async {
    guideAnswer = Completer<String>();
    await tester.pumpWidget(const NetraApp());
    await tester.pumpAndSettle();
    heard = 'di depan saya ada apa';
    await tester.tap(find.byKey(const Key('talk-surface')));
    await tester.pump();
    await tester.pump();
    await tester.longPress(find.byKey(const Key('talk-surface')));
    await tester.pumpAndSettle();
    expect(lastSpoken(), 'Berhenti.');
    guideAnswer!.complete('Jawaban terlambat.');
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
    expect(calls.where((call) => call.method == 'guide'), isEmpty);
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
    heard = 'di depan saya ada apa';
    final gesture = await tester.startGesture(
        tester.getCenter(find.byKey(const Key('hold-to-talk'))));
    await tester.pump(const Duration(milliseconds: 700));
    await gesture.up();
    await tester.pumpAndSettle();
    expect(calls.any((call) => call.method == 'finishListening'), isTrue);
    expect(calls.any((call) => call.method == 'guide'), isTrue);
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
    expect(find.text('Jarak dan arahan jalan (TIPSv2)'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('Kelola wajah keluarga'), 300);
    expect(find.text('Kelola wajah keluarga'), findsOneWidget);
  });
}
