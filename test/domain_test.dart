import 'package:flutter_test/flutter_test.dart';
import 'package:sahabat_netra/domain.dart';

void main() {
  test('spoken requests route to features; everything else goes to the guide',
      () {
    expect(parseRequest('pandu saya jalan'), Request.walk);
    expect(parseRequest('Mulai jalan'), Request.walk);
    expect(parseRequest('berhenti'), Request.stop);
    expect(parseRequest('ulangi'), Request.repeat);
    expect(parseRequest('ada kursi kosong?'), Request.seat);
    expect(parseRequest('saya mau duduk'), Request.seat);
    expect(parseRequest('bacakan tulisan ini'), Request.text);
    expect(parseRequest('ini uang berapa'), Request.rupiah);
    expect(parseRequest('siapa ini'), Request.family);
    expect(parseRequest('jelaskan foto'), Request.describe);
    expect(parseRequest('cara pakai aplikasinya'), Request.help);
    expect(parseRequest('di depan saya ada apa'), Request.guide);
    expect(parseRequest('seberapa jauh pintunya?'), Request.guide);
  });

  test('walking cues speak only changes, escalate at once, repeat rarely', () {
    final gate = CueGate();
    // First "lurus" needs two frames before it is spoken.
    expect(gate.decide('lurus', 0, 0), isNull);
    expect(gate.decide('lurus', 0, 400), isFalse);
    gate.spoken('lurus', 0, 400);
    // The same state stays quiet (distance changes are the beep's job).
    expect(gate.decide('lurus', 0, 800), isNull);
    expect(gate.decide('lurus', 0, 10000), isNull);
    expect(gate.decide('lurus', 0, 15500), isFalse);
    gate.spoken('lurus', 0, 15500);
    // Escalation to stop is spoken at once and may interrupt.
    expect(gate.decide('berhenti kiri', 2, 16000), isTrue);
    gate.spoken('berhenti kiri', 2, 16000);
    expect(gate.decide('berhenti kiri', 2, 17000), isNull);
    expect(gate.decide('berhenti kiri', 2, 20100), isTrue);
    gate.spoken('berhenti kiri', 2, 20100);
    // Calming down waits for two frames; one flicker back to "lurus" is ignored.
    expect(gate.decide('lurus', 0, 20500), isNull);
    expect(gate.decide('berhenti kiri', 2, 20900), isNull);
    expect(gate.decide('lurus', 0, 21300), isNull);
    expect(gate.decide('lurus', 0, 21700), isFalse);
    // A cue that could not be spoken (speech busy) is retried on the next frame.
    expect(gate.decide('lurus', 0, 22100), isFalse);
    // Hazards always go first.
    expect(gate.decide('awas tangga', 1, 22500), isTrue);
  });

}
