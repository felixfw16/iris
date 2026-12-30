import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'camera_preview.dart';
import 'native_bridge.dart';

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
      'Daftarkan 5 foto dengan arah wajah berbeda. Sistem akan menyebutkan arahan lewat suara.';
  int _count = 0;
  bool _busy = false;
  bool _announceMessage = false;
  bool _cameraAllowed = false;
  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Widget _gated(Widget child) => MergeSemantics(
      child: Semantics(
          hint: _busy
              ? 'Belum dapat dipakai, pemeriksaan wajah sedang berjalan'
              : null,
          child: child));

  Future<void> _load() async {
    var allowed = _cameraAllowed;
    try {
      allowed = (await widget.native.status())['cameraPermission'] == true;
    } on PlatformException catch (_) {
    } on MissingPluginException {}
    final profiles = await widget.native.call<List>('listFamily') ?? [];
    if (mounted)
      setState(() {
        _cameraAllowed = allowed;
        _profiles =
            profiles.map((p) => Map<Object?, Object?>.from(p as Map)).toList();
      });
  }

  Future<void> _ensureCamera() async {
    var allowed = false;
    String? failure;
    try {
      allowed = await widget.native.call<bool>('requestCamera') ?? false;
      if (!allowed)
        failure =
            'Izin kamera diperlukan. Aktifkan melalui pengaturan aplikasi.';
    } on PlatformException catch (e) {
      failure = e.message ?? 'Kamera tidak tersedia.';
    }
    if (!mounted) return;
    setState(() {
      _cameraAllowed = allowed;
      if (failure != null) {
        _message = failure;
        _announceMessage = true;
      }
    });
  }

  Future<void> _capture() async {
    if (_name.text.trim().isEmpty) {
      setState(() {
        _message = 'Isi nama panggilan terlebih dahulu.';
        _announceMessage = true;
      });
      return;
    }
    setState(() => _busy = true);
    try {
      final allowed = await widget.native.call<bool>('requestCamera') ?? false;
      if (mounted) setState(() => _cameraAllowed = allowed);
      if (!allowed)
        throw PlatformException(
            code: 'permission', message: 'Izin kamera diperlukan.');
      final count = await widget.native
              .call<int>('enrollFace', {'name': _name.text.trim()}) ??
          0;
      if (mounted)
        setState(() {
          _count = count;
          _announceMessage = false;
          _message = count == 5
              ? 'Profil tersimpan. Anda dapat mengenali wajah ini di perangkat.'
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
        setState(() {
          _message = e.message ?? 'Wajah belum dapat didaftarkan.';
          _announceMessage = true;
        });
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
        SizedBox(
            height: 230,
            child: _cameraAllowed
                ? const CameraPreview()
                : ColoredBox(
                    color: const Color(0xff172930),
                    child: Center(
                        child: TextButton.icon(
                            onPressed: _ensureCamera,
                            icon: const Icon(Icons.camera_alt_outlined),
                            label: const Text('Aktifkan kamera'))))),
        const SizedBox(height: 16),
        TextField(
            controller: _name,
            enabled: !_busy && _count == 0,
            maxLength: 40,
            decoration: const InputDecoration(
                labelText: 'Nama panggilan, misalnya Istri')),
        _gated(FilledButton.icon(
            onPressed: _busy ? null : _capture,
            icon: const Icon(Icons.camera_alt_outlined),
            label: Text(_busy
                ? 'Memeriksa wajah…'
                : 'Ambil foto ${_count + 1} dari 5'))),
        const SizedBox(height: 12),
        Semantics(
            liveRegion: _announceMessage,
            child: Text(_message, style: const TextStyle(fontSize: 17))),
        _gated(TextButton(
            onPressed: _busy
                ? null
                : () async {
                    await widget.native.call<void>('cancelEnrollment');
                    if (mounted)
                      setState(() {
                        _count = 0;
                        _message = 'Pendaftaran dibatalkan.';
                        _announceMessage = true;
                      });
                  },
            child: const Text('Batalkan pendaftaran'))),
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

