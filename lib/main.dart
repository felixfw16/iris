import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'home_page.dart';

void main() => runApp(const NetraApp());

class NetraApp extends StatelessWidget {
  const NetraApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
        title: 'IRIS',
        // Indonesian app locale, so TalkBack and VoiceOver read labels with an Indonesian voice.
        locale: const Locale('id', 'ID'),
        supportedLocales: const [Locale('id', 'ID')],
        localizationsDelegates: GlobalMaterialLocalizations.delegates,
        debugShowCheckedModeBanner: false,
        theme: ThemeData(
          useMaterial3: true,
          brightness: Brightness.dark,
          colorScheme: ColorScheme.fromSeed(
              seedColor: const Color(0xff80efce),
              brightness: Brightness.dark,
              primary: const Color(0xff80efce),
              surface: const Color(0xff111d23)),
          scaffoldBackgroundColor: const Color(0xff091318),
          filledButtonTheme: FilledButtonThemeData(
              style: FilledButton.styleFrom(
                  minimumSize: const Size(64, 58),
                  textStyle: const TextStyle(
                      fontSize: 17, fontWeight: FontWeight.w700))),
          outlinedButtonTheme: OutlinedButtonThemeData(
              style: OutlinedButton.styleFrom(minimumSize: const Size(64, 56))),
          textButtonTheme: TextButtonThemeData(
              style: TextButton.styleFrom(minimumSize: const Size(64, 48))),
          iconButtonTheme: IconButtonThemeData(
              style: IconButton.styleFrom(minimumSize: const Size(48, 48))),
          inputDecorationTheme:
              const InputDecorationTheme(border: OutlineInputBorder()),
        ),
        home: const HomePage(),
      );
}
