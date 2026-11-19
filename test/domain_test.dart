import 'package:flutter_test/flutter_test.dart';
import 'package:sahabat_netra/domain.dart';

void main() {
  test('spoken requests route to features; everything else goes to the agent',
      () {
    expect(parseRequest('pandu saya jalan'), Request.walk);
    expect(parseRequest('Mulai jalan'), Request.walk);
    expect(parseRequest('berhenti'), Request.stop);
    expect(parseRequest('ulangi'), Request.repeat);
    expect(parseRequest('ada kursi kosong?'), Request.seat);
    expect(parseRequest('siapa ini'), Request.family);
    expect(parseRequest('jelaskan foto'), Request.describe);
    expect(parseRequest('cara pakai aplikasinya'), Request.help);
    expect(parseRequest('ambil foto'), Request.photo);
    expect(parseRequest('foto dulu ya'), Request.photo);
    for (final question in [
      'bacakan tulisan ini',
      'ini uang berapa',
      'di depan saya ada apa',
      'ada berapa orang',
      'ini obat apa',
      'di mana pintunya',
      'aman nggak jalan lurus',
    ]) {
      expect(parseRequest(question), Request.agent, reason: question);
    }
  });


}
