import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'native_bridge.dart';
import 'gemma_download.dart';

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
