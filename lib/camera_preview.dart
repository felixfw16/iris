import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

class CameraPreview extends StatelessWidget {
  const CameraPreview({super.key});
  static const viewType = 'com.mfa.iris/camera';
  @override
  Widget build(BuildContext context) {
    switch (defaultTargetPlatform) {
      case TargetPlatform.android:
        return const ExcludeSemantics(child: AndroidView(viewType: viewType));
      case TargetPlatform.iOS:
        return const ExcludeSemantics(child: UiKitView(viewType: viewType));
      default:
        return const ColoredBox(
            color: Color(0xff172930),
            child: Center(
                child: Text('Pratinjau kamera tidak tersedia pada platform ini.',
                    textAlign: TextAlign.center)));
    }
  }
}
