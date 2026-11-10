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

  test('walking cues speak changes and repeat a standing cue later', () {
    final gate = CueGate();
    expect(gate.accept('Lurus, halangan 3,0 meter.', 0, 0), isTrue);
    // Only the distance changed: stay quiet.
    expect(gate.accept('Lurus, halangan 2,8 meter.', 0, 1500), isFalse);
    expect(gate.accept('Lurus, halangan 2,8 meter.', 0, 6500), isTrue);
    // A new instruction is spoken at once.
    expect(gate.accept('Pelan, kursi 1,6 meter. Geser kiri.', 1, 7000), isTrue);
    expect(gate.accept('Berhenti, kursi 1,0 meter. Lega di kiri.', 2, 7500), isTrue);
    // Stop repeats sooner than a clear cue.
    expect(gate.accept('Berhenti, kursi 0,9 meter. Lega di kiri.', 2, 9000), isFalse);
    expect(gate.accept('Berhenti, kursi 0,9 meter. Lega di kiri.', 2, 10600), isTrue);
  });

}
