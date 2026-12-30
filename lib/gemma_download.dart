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
