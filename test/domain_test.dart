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


}
