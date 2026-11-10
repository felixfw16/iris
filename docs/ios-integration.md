# iOS integration

Status as of 9 November 2026. This document covers the initial iOS integration only. The
app has never been compiled or run on iOS.

> Xcode, the Flutter SDK, and CocoaPods were all absent from the machine where this was
> written. No file here has been compiled against the iOS SDK, and no behaviour described
> below has been observed on a device or simulator.

## What exists

The authored half of the integration: the Swift side of the platform channel, written to
match the Android contract in `android/app/src/main/kotlin/id/sahabatnetra/app/`. These are
the files `flutter create` never generates.

| File | Role | Android counterpart |
| --- | --- | --- |
| `ios/Runner/AppDelegate.swift` | Registers `SessionHost` on launch | `MainActivity.configureFlutterEngine` |
| `ios/Runner/SessionHost.swift` | Method and event channel host, all 20 methods | `MainActivity.kt` |
| `ios/Runner/CameraView.swift` | `UiKitView` platform view, `AVCaptureSession` frame pump | `CameraView.kt` |
| `ios/Runner/SpeechService.swift` | `AVSpeechSynthesizer` output, `SFSpeechRecognizer` input | `SpeechService.kt` |
| `ios/Runner/TextVision.swift` | OCR via Apple Vision | ML Kit call inside `MainActivity.kt` |
| `ios/Runner/GptService.swift` | Online Mode request | `GptService.kt` |
| `ios/Runner/SecureStore.swift` | Keychain, device-only, after-first-unlock | `SecureStore.kt` |
| `ios/Runner/ModelFiles.swift` | Bundled model lookup | `ModelFiles.kt` |
| `ios/Runner/Metrics.swift` | Latency CSV | `Metrics.kt` |
| `ios/Runner/VisionMath.swift` | Thresholds and distance stability | `VisionMath.kt` |
| `ios/Runner/ObjectVision.swift` | Detection types, runtime not connected | `ObjectVision.kt` |
| `ios/Runner/DepthVision.swift` | Not connected | `DepthVision.kt` |
| `ios/Runner/FaceVision.swift` | Face rectangles only, embedding not connected | `FaceVision.kt` |
| `ios/Runner/QwenService.swift` | Not connected | `QwenService.kt` |
| `ios/Runner/SessionError.swift` | Error codes shared across the Swift side | error mapping in `runTask` |
| `ios/Runner/Info.plist` | Camera, microphone, speech usage strings | `AndroidManifest.xml` |
| `ios/Podfile` | Deployment target 13.0 | `build.gradle.kts` |

`lib/main.dart` had `AndroidView` hardcoded at two call sites, which would have rendered
nothing on iOS. Both now go through one `CameraPreview` widget that selects `AndroidView`,
`UiKitView`, or a message for other platforms. The channel names, method names, argument
keys, and return shapes are identical across platforms, so the Dart layer needs no other
platform branching.

Both platform view branches are wrapped in `ExcludeSemantics`, added by the accessibility
pass in session iris-3. A camera preview carries nothing a screen reader can use, and as a
focus stop it costs a swipe for no payoff. `CameraPreviewView` in `CameraView.swift`
therefore sets `isAccessibilityElement = false`, matching `CameraView.kt`, which declares no
accessibility properties at all. Whether the Dart-side exclusion alone would suppress the
native view is untested: a `UiKitView` puts a real `UIView` into the UIKit hierarchy, and
which layer governs VoiceOver there needs a device to settle. Setting both sides to agree
avoids depending on the answer. `docs/UI_RULES.md` rule 9 carries this as a general rule for
any embedded platform view; this section records only the decision for this integration and
the question left open.

## Feature parity

Every channel method answers on iOS. Four features answer with a stated reason rather than a
result, because their runtimes are not wired for this platform.

| Feature | Android | iOS now | Gap |
| --- | --- | --- | --- |
| Voice output | Android TTS, offline `id` voice | `AVSpeechSynthesizer`, `id` voice | none in design |
| Text Recognition | ML Kit Latin, on device | Apple Vision, on device | none in design |
| Voice Command input | whisper.cpp, on device | `SFSpeechRecognizer` `id-ID` | different engine, see below |
| Online Mode | `GptService` | `GptService` | none in design |
| API key storage | Keystore AES-GCM | Keychain, device-only | none in design |
| Camera preview and frames | CameraX, RGBA, upright | `AVCaptureSession`, BGRA, `.right` oriented | rotation handling unverified |
| Object Recognition | ONNX Runtime | throws, stated reason | no ONNX runtime or model in the iOS bundle |
| Distance Estimation | ONNX depth model | throws, stated reason | same |
| Face Registration / Recognition | TFLite MobileFaceNet | detection only, enrol and match throw | no TFLite runtime or model in the iOS bundle |
| Free-form questions, Fallback Mode | LiteRT SLM | throws, stated reason | no LiteRT runtime or model in the iOS bundle |

The four gaps share one cause: Android ships the model files in
`android/app/src/main/assets/models/` with a `manifest.json` and SHA-256 verification, and
loads them through ONNX Runtime, TFLite, and LiteRT. None of those runtimes are iOS
dependencies yet, and no model is in the iOS bundle. `ModelFiles.swift` already looks for a
`Models` bundle directory and reports each model as absent, so the failure is a stated
message rather than a crash.

> `SFSpeechRecognizer` is not equivalent to whisper.cpp on privacy. Android transcribes
> entirely on device. On iOS we set `requiresOnDeviceRecognition` from
> `supportsOnDeviceRecognition`, so when the device or locale lacks on-device `id-ID`
> support, that flag is false and audio goes to Apple for transcription. Confirm this on
> target hardware before any claim that Iris transcribes only on device.

Two Android classes hold pure decision logic and have no iOS counterpart. `VoiceEndpoint.java`
decides when an utterance starts and ends from frame RMS, with an adaptive noise threshold, an
80 ms onset requirement, and a 30 second bound on continuous noise. `AssistantToolRouter.java`
maps a question to `detect_objects`, `read_text`, or no tool by keyword, and is called from
`QwenService.kt:35`. On iOS, endpointing is delegated to `SFSpeechRecognizer`, which signals
completion through `result.isFinal`, with a 32 second deadline in the wait loop at
`SpeechService.swift:120`. The outcome is similar and the mechanism is not: the five behaviours
asserted in `test/native/VoiceEndpointCheck.java`, including single-impulse rejection and
onset pre-roll, are Apple's internals on iOS and are neither replicated nor observable. 

Both platforms return an empty string from `listen` in some cases, and the empty string is
handled badly on both. `lib/main.dart:298` coalesces a null transcript to `''`, `parseCommand('')`
falls through every keyword test to `VoiceCommand.unknown` at `lib/domain.dart:68`, and the
switch then speaks the unrecognised-command prompt at `lib/main.dart:329`. The user is told
their command was not recognised when in fact nothing was transcribed, which sends them to
rephrase a command that may have been correct. This is a shared defect in the Dart layer, not
an iOS one: Android reaches it through `!endpoint.hasSpeech()` at `SpeechService.kt:81`, which
fires after 8 seconds of silence, on a single impulse, or on under 160 ms of voiced audio.

Two qualifications bound it. Cancellation is not part of the defect: `_stop()` bumps
`_generation` at `lib/main.dart:187` and the guard at `:299` returns before the switch, so
Berhenti yields silence by design. The parser is also behaving as specified, with
`test/domain_test.dart:55` asserting `parseCommand('') == VoiceCommand.unknown`, so the
conflation lives in `_listen`, which treats nothing-heard and heard-but-unrecognised as one
case, and not in `parseCommand`. The "Memahami ucapan Anda." cue is skipped identically on
both platforms, at `SpeechService.kt:82` and `SpeechService.swift:151`, because both sit after
the empty-string returns, so neither platform gives the user a cue before the wrong prompt.

Two divergences remain after that correction. Android transcribes whatever it captured when
`VoiceEndpoint` hits its 30 second elapsed bound, because `hasSpeech()` is true by then, so a
user who talks past the bound still gets an answer; iOS returns an empty string if the 32
second deadline expires with no final result, so the same user reaches the misdiagnosis above.
And the ceiling on silence differs: `VoiceEndpoint` abandons an unstarted utterance at 8
seconds, while the iOS wait loop has no equivalent early exit and can hold the microphone for
the full 32 seconds. What `SFSpeechRecognizer` actually does on sustained silence is Apple's
internals and we have not observed it on hardware, so the 8 second against 32 second figure is
the source-level ceiling, not a measured wait.

`_askQwen` passes an untrimmed-empty question through on both platforms. `MainActivity.kt:145`
and `SessionHost.swift:177` both trim and neither checks for an empty result before invoking
the model. On iOS this is masked today because `QwenService.swift` throws first.

The tool router is dead code on iOS rather than a missing feature, because
`QwenService.swift` throws before any routing happens, which the free-form questions row above
already records. It becomes a real gap at the point an SLM runtime is wired for iOS, and the
router has to be ported with it to keep the mapping deterministic.

Both files under `test/native/` compile against `id.sahabatnetra.app` and exercise Android
classes only, so running the full suite on the Windows host leaves these two components
unverified on iOS. We have not run either check, here or anywhere.

## What you run once Xcode is installed

The generated half is missing: `Runner.xcodeproj`, `Runner.xcworkspace`,
`ios/Flutter/*.xcconfig`, `Base.lproj/Main.storyboard`, `Base.lproj/LaunchScreen.storyboard`,
`Assets.xcassets`, `Runner-Bridging-Header.h`, and `GeneratedPluginRegistrant`. `Info.plist`
references the two storyboards, and `AppDelegate.swift` references
`GeneratedPluginRegistrant`, so neither compiles until these exist.

`flutter create` overwrites `AppDelegate.swift` and `Info.plist` with its own templates.
Commit the authored files first so the overwrite is recoverable:

```bash
cd /Users/arjunaandio/skripsi/iris
git add ios docs/ios-integration.md lib/main.dart pubspec.yaml
git commit -m "Add initial iOS platform channel integration"

flutter create --platforms=ios .
git checkout -- ios/Runner/AppDelegate.swift ios/Runner/Info.plist

cd ios && pod install && cd ..
flutter build ios --debug --no-codesign
```

Then open `ios/Runner.xcworkspace` and add every `ios/Runner/*.swift` file to the Runner
target. `flutter create` registers only the files its own template knows about, so the
authored Swift files compile only once they are in the target's Compile Sources.

Set the bundle identifier to `id.sahabatnetra.app` to match `applicationId` on Android.

## Expected first failures

These are predictions, not observations.

- Camera frame orientation. `CameraView.swift` applies `.right` to match the upright bitmap
  Android produces through its rotation matrix. Device orientation handling on iOS differs
  from CameraX, so the preview may be correct while the analysed frame is rotated, which
  would move Object Recognition positions between kiri, depan, and kanan.
- `CIContext.createCGImage` per frame at 180 ms intervals is heavier than Android's direct
  buffer copy. Expect to revisit this once frames feed a real detector.
- `SpeechService.listen` blocks its worker thread on a semaphore to keep the Android
  synchronous contract. It is correct on a background queue and would deadlock if ever
  called on the main thread.
- No iOS unit tests exist. `android/app/src/test/` has `ObjectDecoderTest` and
  `VisionMathTest`; `VisionMath.swift` is a direct port and is the first thing worth a
  `RunnerTests` target.

## Verification actually performed

`swiftc -typecheck` against the macOS SDK, using the Swift 6.3.2 toolchain from Command Line
Tools, passes with no errors or warnings on the files that depend only on Foundation,
Security, CoreGraphics, and Vision: `SessionError`, `VisionMath`, `SecureStore`, `Metrics`,
`ModelFiles`, `TextVision`, `FaceVision`, `ObjectVision`, `DepthVision`, `GptService`,
`QwenService`.

`plutil -lint ios/Runner/Info.plist` reports OK.

`SpeechService.swift`, `CameraView.swift`, `SessionHost.swift`, and `AppDelegate.swift` are
unchecked. The first needs `AVAudioSession`, which is unavailable in the macOS SDK; the other
three need `Flutter.framework` and the iOS SDK. Syntax and API errors in these four are
possible and should be expected on the first build.

The Dart change is also unchecked, since `flutter analyze` could not run.
