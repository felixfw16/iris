# iOS feature exploration: deterministic safety path and grounded answers

Status 15 November 2026. We explored two proposed iOS subsystems and checked each capability
claim against vendor documentation. We compiled nothing and ran nothing. This document records
what the APIs support, where the proposal as written does not match them, and which decisions
remain with the author.

> Xcode, the iOS SDK, the Flutter SDK, and CocoaPods are all absent from this machine.
> `xcode-select -p` returns `/Library/Developer/CommandLineTools`, and
> `xcrun --sdk iphoneos --show-sdk-path` fails with `SDK "iphoneos" cannot be located`. The
> repository also still has no `Runner.xcodeproj`, so `pod install` cannot resolve. Nothing
> below has been typechecked against the iOS SDK.

## The proposal under test

Two subsystems, as given:

1. A deterministic safety path. Obstacle detection, depth mapping, and seat classification
   bypass the language model entirely, served by YOLO26n, LiDAR, and ARKit scene geometry.
2. Grounded on-device question answering. Open questions go to Gemma 4 E2B through LiteRT-LM,
   fed structured detector hints and image frames so answers stay bound to the physical scene.

We treat each capability claim as falsifiable and check it against the vendor documentation.

## What the APIs support

Every row cites Apple or Google documentation accessed 15 November 2026 through Context7.

| Claim | Status | Source |
| --- | --- | --- |
| ARKit returns a polygonal mesh of the environment | Supported | `ARWorldTrackingConfiguration.sceneReconstruction` |
| Mesh faces carry a surface classification | Supported | `ARMeshGeometry.classification`, an `ARGeometrySource?` |
| Classifications include floor, wall, ceiling, door, window, seat, table | Supported | `ARMeshClassification` cases, plus `none` for unclassifiable faces |
| LiDAR gives per-frame metric distance to real objects | Supported | `ARConfiguration.FrameSemantics.sceneDepth`, with `smoothedSceneDepth` as the cross-frame variant |
| Scene reconstruction runs on any iPhone | Not supported | `supportsSceneReconstruction(_:)` states it requires a LiDAR scanner |
| LiteRT-LM runs on iOS with GPU acceleration | Supported | `runtime/executor/BUILD`: iOS defaults to Metal |
| A Swift API exists for engine, conversation, and streaming | Supported | `samples/ios_and_mac/ContentView.swift`: `EngineConfig(modelPath:backend:cacheDir:)`, `Engine.initialize()`, `createConversation()`, `sendMessageStream()` |
| Gemma 4 E2B ships as a `.litertlm` file | Supported | `litert-community/gemma-4-E2B-it-litert-lm`, listed at 2.3 GB |
| The runtime accepts image input alongside text | Supported in the C++ API | `docs/api/cpp/conversation.md`: a vision backend plus `{"type": "image"}` content parts |
| The Swift API accepts image input | Not verified | The iOS sample we read sends text only |

## Four places the proposal does not match the APIs

### Seat classification does not report occupancy

`ARMeshClassification.seat` marks a mesh face as part of a real-world seat. Nothing in
`ARMeshGeometry` reports whether a person occupies that seat. An open-seat feature therefore
needs a second source, a person detector or a check for mesh geometry above the seat plane, and
that source carries its own error rate. The mesh alone answers "there is a seat here", not "that
seat is free".

### Deterministic is not the same as reliable

Bypassing the model removes hallucination as a failure mode. It substitutes sensor error, which
the phrase "guaranteed reliable" does not cover. LiDAR returns no useful return from glass and
mirrors, and the reference screenshot shows the mesh laid over frosted glass panels and a glass
door, which is the exact surface class where the depth reading degrades. A safety path needs a
stated behaviour for low-confidence geometry, not an assumption of correctness.

### YOLO26n in this repository is a depth model, not a detector

`models.lock.json` records the `depth` entry as `depth_yolo26n.onnx`, exported from
`yolo26n-depth.pt`, with output `[1,1,640,640]` of positive metric depth in metres. Object
detection is a separate model, YOLOv8n Open Images V7 at `objects_oiv7.onnx`. So YOLO26n supplies
distance, not obstacle identity.

This matters for how the two depth sources relate. On a LiDAR device, `sceneDepth` already gives
metric distance from hardware, so running a monocular depth network over the same frame
duplicates it at a cost in latency and battery. The monocular model earns its place on devices
without LiDAR, not beside LiDAR. They are alternatives selected by device capability, not a
stack.

### Neither iOS runtime exists in the project yet

`docs/ios-integration.md` records that ONNX Runtime, TFLite, and LiteRT are Android
dependencies only, and that no model sits in the iOS bundle. `ObjectVision.swift`,
`DepthVision.swift`, and `QwenService.swift` each threw a stated reason when we wrote this
section. As of 15 November 2026 all three have implementations, and `ios/Podfile` declares
`onnxruntime-objc`.
Neither runtime has been linked or built, because no `Runner.xcodeproj` exists for `pod install`
to resolve against.

## Device capability gate

Scene reconstruction requires LiDAR, which splits the iOS install base into two behaviours. The
thesis test target on Android is a Redmi Note 13 5G, and no iOS test device is recorded anywhere
in the repository, so which branch matters is unknown to us.

| Capability | LiDAR device | Device without LiDAR |
| --- | --- | --- |
| Metric depth | `sceneDepth` from hardware | Monocular depth model, estimate only |
| Surface classification | `ARMeshClassification` per face | Unavailable |
| Clear-path distance | Mesh and depth geometry | Monocular depth, wider error |
| Seat surface | Mesh classification | Object detector class only |

Writing the feature without the capability check produces an app that reports no obstacles on a
non-Pro iPhone, which reads to the user as a clear path. `supportsSceneReconstruction(_:)` and
`supportsFrameSemantics(_:)` are the gates, and Apple's documentation states both must be called
before the corresponding property is set.

## Cost of the model bundle

Gemma 4 E2B is listed at 2.3 GB. The last recorded Android release, 0.5.0 on 16 September 2026,
measured 1,482,839,112 bytes (1,414.1 MiB) with the 1.16 GB Qwen bundle already inside it
(`VALIDATION.md:6`). Shipping a 2.3 GB model inside an iOS bundle runs into App Store size limits,
so the realistic options are an on-first-run download into the caches directory or a smaller
model. The LiteRT-LM iOS sample already loads from
`Bundle.main.path` and writes its cache to `.cachesDirectory`, so either shape fits the API.

## Deployment target

`ios/Podfile:1` and the `post_install` block both set `IPHONEOS_DEPLOYMENT_TARGET` to `13.0`.
The LiteRT-LM iOS integration notes state iOS 15.0 or later and Xcode 15.0 or later. The floor
has to rise to at least 15.0 before the Swift package resolves. Raising it drops support for
devices below iOS 15, which is a product decision and not a mechanical edit, so we left the
Podfile unchanged.

## Grounding, as a mechanism rather than an intention

"Strictly grounded in physical reality" is a property of the prompt contract, not of the model.
Three pieces have to exist for it to hold:

1. The hints are structured and come from the detectors, not from prose the model may complete.
2. The prompt states that the model answers from the supplied hints alone and declines otherwise.
3. Something checks the refusal actually happens, because an instruction to decline is not a
   guarantee of declining.

The third piece has no counterpart in the current project. `AssistantToolRouter.java` maps a
question to `detect_objects`, `read_text`, or no tool by keyword, which keeps tool selection
deterministic, and `docs/ios-integration.md` already records that it has to be ported alongside
any iOS SLM runtime. Nothing asserts that the model stays inside its hints.

## Decisions that belong to the author

- Whether an iOS device with LiDAR is available for testing, which decides whether the
  deterministic path is the primary design or a capability-gated extra.
- Raising the deployment target from 13.0 to 15.0 or later.
- Bundled model against first-run download, and which model size.
- Whether iOS ships the monocular depth model at all, given that LiDAR supersedes it where
  present.
- Spoken Bahasa Indonesia wording for each new surface class and alert, since the reference
  screenshot is English and every user-facing string in this project is Indonesian.

## What we implemented

Status 15 November 2026, written on top of commit `dadf43b` and left uncommitted. We wrote the
iOS side of both subsystems: the detector and depth path through ONNX Runtime, an ARKit scene
layer, grounded question answering, and the Flutter controls for all of it. We compiled none of
it.

We worked from the unchecked `iOS exploration` list in `README.md` and from the sections above.
We did not work from the original reference screenshot, which was no longer available to us when
we started, so wherever that list misreads the screenshot, the code reproduces the misreading.

| File | Lines | Contents |
| --- | --- | --- |
| `ios/Runner/OnnxSession.swift` | 84 | ONNX Runtime wrapper over the Objective-C API, two intra-op threads, guarded by `canImport` so the tree parses before `pod install` |
| `ios/Runner/ObjectDecoder.swift` | 165 | Port of `ObjectDecoder.kt`: letterbox geometry, `[1,605,8400]` decode, class-agnostic suppression at IoU 0.5, 601 classes, 10 results, score floor 0.4 |
| `ios/Runner/SceneGeometry.swift` | 454 | ARKit mesh and `sceneDepth`, capability gates, clear-path reading, surface classification, seat candidates, camera handoff from `AVCaptureSession` |
| `ios/Runner/AssistantToolRouter.swift` | 22 | Port of `AssistantToolRouter.java`, the same two keyword patterns |
| `ios/Runner/ObjectVision.swift` | 70 | Detector, replacing the stub that threw |
| `ios/Runner/DepthVision.swift` | 50 | Per-box depth over the 30 percent inset, stride 2 in both axes |
| `ios/Runner/QwenService.swift` | 230 | Grounded answering over LiteRT-LM, the refusal instruction, tool answers narrated from detector facts |
| `ios/Runner/SessionHost.swift` | 667 | Four new channel methods, scene lifecycle, seat occupancy cross-check, diagnostics payload |
| `ios/Runner/CameraView.swift` | 143 | `release()`, so the preview yields the camera to ARKit |
| `ios/Podfile` | 50 | `onnxruntime-objc` declared; `post_install` now only raises a pod deployment target, never lowers it |
| `lib/domain.dart` | 166 | Three voice commands with their triggers, and the usage guide text naming them |
| `lib/main.dart` | 1086 | Capability-gated controls, the three scene actions, diagnostics panel excluded from the screen reader |

The clear-path reading is arithmetic over the depth buffer or the mesh, and consults no model, so
it cannot report a path it did not measure. `describePath` returns the measurement or says the
reading is missing; it has no third branch that reports a clear path from absent data. Seat
occupancy takes two sources, mesh classification for the location and the object detector on the
same frame for whether a person occupies it, and reports `occupancyChecked` so one source alone
never calls a seat free.

## Checks we ran on the implementation

| Check | Method | Result |
| --- | --- | --- |
| Delimiter balance | Brace, paren and bracket scan with strings and comments stripped, over 19 Swift files in `ios/Runner` plus `lib/domain.dart` and `lib/main.dart` | 21 files, 0 unclosed, 0 mismatched |
| Decoder parity | The Kotlin and the Swift decoder transliterated to Python separately, then run on identical synthetic `[1,605,8400]` tensors at 6 frame sizes (720x1280, 1280x720, 640x640, 1080x1920, 13x640, 4032x3024) | Letterbox geometry identical at all 6 sizes. Decoded box sets identical at all 6 |
| Suppression tie order | The same differential run with deliberately tied scores | Differed at 4 of 6 sizes before the fix, 0 of 6 after |
| Channel method agreement | Method names extracted from `lib/`, `SessionHost.swift` and `MainActivity.kt`, compared as sets | 0 Dart-called methods absent from iOS, 4 iOS-only, 0 Android-only, 0 declared and never called |
| Command routing | The `parseCommand` rules transliterated to Python in source order, run over every expectation in `test/domain_test.dart` | 16 expectations, 0 failing |
| Switch exhaustiveness | `VoiceCommand` values compared against the `case` arms in `lib/main.dart` | 14 values, 14 arms, 0 uncovered, 0 duplicated |

> The decoder and routing results come from Python transliterations of the Kotlin, Swift and Dart,
> not from running those languages. They establish that the algorithms agree as we read them, and
> say nothing about what the compilers produce. We did not keep the scripts, so no command
> reproduces the table above.
{.is-warning}

Two defects came out of these checks. Swift's `sorted(by:)` is not a stable sort and Kotlin's
`sortedByDescending` is, so tied detection scores survived suppression differently on the two
platforms; the Swift now breaks ties on anchor index. The three new voice triggers sat ahead of
the read and recognise checks, so `bacakan tulisan di dinding` routed to surface description
instead of text; the scene rules now sit after those checks, and `test/domain_test.dart` asserts
that sentence.

The channel comparison removed surface rather than fixing a defect. `startScene` and `stopScene`
were channel cases that no Dart code called, because `checkPath`, `describeSurfaces` and
`findSeat` each start the session themselves, and the `stop` case and backgrounding each end it.
We deleted both cases. The four iOS-only methods are `checkPath`, `describeSurfaces`, `findSeat`
and `diagnostics`. Android reaches `else -> result.notImplemented()` at `MainActivity.kt:187` for
each of them, which arrives in Dart as `MissingPluginException`; `_loadDiagnostics` catches it,
and the three scene actions are gated on the capability flags so Android never calls them.

The `README.md` boxes stay unchecked. Every box in that file is unchecked, including Android
features that have shipped, so a checked box there means verified on a device rather than
written.

## What we did not verify

- Any of it on hardware or in a simulator. No iOS build has ever run.
- Whether the LiteRT-LM Swift API accepts image input. The C++ Conversation API documents a
  vision backend and image content parts; the Swift sample we read sends text only.
- Latency of mesh queries, of depth sampling, or of SLM inference on any device.
- Memory headroom for a 2.3 GB model beside an ARKit session and a camera pipeline.
- Whether ARKit and the existing `AVCaptureSession` in `CameraView.swift` can coexist, or
  whether the camera has to move to `ARSession` entirely.
- Mesh classification accuracy on the surfaces this project cares about.
- The minimum iOS version for scene reconstruction, separately from the LiteRT-LM floor.
- Compilation. No Swift or Dart we wrote has been typechecked.
- `flutter analyze` and `flutter test`. No Flutter SDK is installed on this machine, so the
  routing results above come from a transliteration rather than from the Dart suite.
- Every ARKit symbol against a real SDK. We read them from Apple's documentation and matched
  them by hand against the API table above.
- The LiteRT-LM Swift parameter names on `EngineConfig` and the conversation config. We took
  them from the iOS sample, and a mismatch surfaces only at compile time.
- The deployment target floor that `onnxruntime-objc` itself requires. The pod documentation we
  read does not state it.
- Whether the scene controls render. Every test mock returns a status map with no `scene` key,
  so the capability flags read false under test and the controls stay out of the tree.
- Whether the ARKit and `AVCaptureSession` handoff releases and rebinds the camera correctly.
  The code calls `release()` and `rebind()` around the scene session, which no run has exercised.

## References

Accessed 15 November 2026.

- Apple, ARKit: `ARWorldTrackingConfiguration.sceneReconstruction`,
  `supportsSceneReconstruction(_:)`, `ARConfiguration.FrameSemantics.sceneDepth`,
  `ARMeshGeometry.classification`, `ARMeshClassification`.
- Google, LiteRT-LM: `samples/ios_and_mac/README.md`, `samples/ios_and_mac/ContentView.swift`,
  `runtime/executor/BUILD`, `docs/api/cpp/conversation.md`,
  `js/apps/chat/src/stores/settings_store.ts`.
- This repository: `models.lock.json`, `docs/ios-integration.md`, `ios/Podfile`,
  `ios/Runner/ObjectVision.swift`, `ios/Runner/DepthVision.swift`,
  `ios/Runner/QwenService.swift`, `VALIDATION.md`.
