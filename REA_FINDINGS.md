# REA findings on the reference APK

Target: `/sdcard/flipa/com.vblast.flipaclip.apk`
SHA-256: `d84b8370469bfb79ec2826a9c2eed3c8155138320c75ca0b21d0fd202148f6e5`
REA operation: `inspect_android_package`, JADX headless MCP 0.7.1
Evidence ID (summary view): `ev_7bf300934378bfe6303aba64acf3b9402a88a46a5f27465eece28e999fdbe9e9`
Parent Evidence ID: `ev_b4aaaf54c35fb04f456a3d2cd8ca9add740f41cc3b1773a88f99fd0e38c67e9f`

## Observed (static declarations)

- Package `com.vblast.flipaclip`, version name `5.2.0`, version code `989`.
- `minSdk 29`, `targetSdk 36`.
- 65,493 classes and 4,128 resources — a large, modular Kotlin/Android app.
- Manifest declares feature modules such as `feature_startup`, `feature_home`,
  `feature_studio`, `feature_projects`, `feature_stage`, `feature_share`,
  `feature_settings`, `feature_ai_audio`, and `feature_player`.
- A large set of third-party SDK components (ads, analytics, billing, push)
  is declared. INTERNET and storage permissions are present.

## Inferences used for this project

- The reference app is native Android/Kotlin and modular by feature; a clean-room
  replacement is therefore feasible as a normal Android source project rather
  than by patching the shipped APK.
- It is a raster-oriented animation studio; a vector-first data model in Mantis
  is a deliberate design difference, not a reconstruction claim.

## Not established / unknowns

- APK signatures were not verified; authenticity is unknown.
- Decompiled declarations are static observations, not runtime behaviour.
- Reflection, dynamic loading and JNI behaviour were not traced.
- No source code from the reference APK was copied into this repository.
- A keyword class search for plugin/addon/vector/SVG/Lottie was attempted but its
  result was inconclusive, so this report makes no claim about whether such
  classes exist in the reference app.

This document intentionally records evidence and limits rather than implying a
complete reverse engineering of a 65k-class application.
