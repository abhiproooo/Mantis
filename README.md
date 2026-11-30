# Mantis Animation

A clean-room Android app for **frame-by-frame vector animation**, with an
**addon/plugin layer** that lets you hand a prompt to any mobile agent, turn the
response into frames, and publish them to GitHub for cloud compilation.

This project is inspired by the general idea of a frame animation studio. It is
**not** a copy, fork, or repackaging of FlipaClip and is not affiliated with its
developer. No proprietary code or assets were imported.

## What is in the box

| Area | Description |
| --- | --- |
| Editor | Pen, line, rectangle and ellipse tools; per-frame undo/clear; timeline with add/duplicate/delete; playback at adjustable FPS. |
| Vector model | Shapes are stored as normalized coordinates, resolution independent. Export to per-frame SVG, animated SVG (SMIL), or the app's JSON project format. |
| Addon manager | Reads declarative plugin manifests from `assets/addons/` and from `Download/Mantis/addons/`. |
| Agent bridge | Two transports: a configurable HTTP endpoint, and a file handoff inbox/outbox for on-device agents. Responses may contain `frames[].svg` or native `frames[].shapes`. |
| GitHub publisher | Commits `frames.json` to a repo through the Contents API and fires `repository_dispatch` of type `agent-build`; GitHub Actions compiles the APK. |

## Phase status

| Phase | Status |
| --- | --- |
| 1. Home / projects + create-project wizard | Done (FPS capped at 30, matching FlipaClip) |
| 2. Studio layout: docked dark overlays, compact tool palette, right-side contextual drawer, centered aspect-correct canvas, frame timeline, playback, undo/copy/paste | Done |
| 3. Full tool set (brush library previews, text rendering, fill modes, smudge/blur) | Partially done — adapters are present, visual fidelity is basic |
| 4. Layers, grid, onion skin, per-frame duration UI | Pending |
| 5. Media import (gallery done; camera, video, audio pending) and audio track | Pending |
| 6. Agent addons exposed from Studio | Kept from v1; accessible via Addons button / deep link |
| 7. C++ vector engine (dominant) | Done — model, geometry, rasterizer, serialization, SVG/SMIL export, hit-testing and fill all run in `libmantis-vector.so`; Kotlin is only a thin Android host/bridge |

## Native core (C++)

`app/src/main/cpp/vector_engine.cpp` and `native_vector.cpp` are compiled by
CMake/NDK into `libmantis-vector.so`. The C++ side owns:

- project/frame/shape model, serialization and loading
- Ramer–Douglas–Peucker stroke simplification, bounds and interpolation
- hit-testing, selection, move/delete/copy/paste and flood fill
- rasterization directly into an Android `Bitmap` via `jnigraphics`
- per-frame SVG and animated SMIL SVG export

Kotlin is limited to Android lifecycle, input events and hosting the `Bitmap`.
`NativeVector` still has a pure-Kotlin fallback for its three legacy helpers;
the main engine requires the native library. GitHub Actions installs the NDK
and CMake 3.22.1 before building; no local build tools are required.

The reference XAPK's native libraries were confirmed in
`config.arm64_v8a.apk` (`libfc.so`, `libSDL2.so`, `libffmpeg.so`, and others).

Camera, video import, audio, and layers currently show "arrives in a later
phase" toasts rather than crashing. The vector engine underneath is unchanged.

## Building

No local Android SDK, Gradle or JDK is required. Push to GitHub and let the
workflow do it:

1. Push a commit to `main`, or open a PR, or trigger `workflow_dispatch`.
2. `.github/workflows/build.yml` installs JDK 17 + Gradle 8.7, runs
   `gradle assembleDebug`, and uploads `app-debug.apk` as a workflow artifact.
3. Tag a commit (`git tag v1.0.0 && git push --tags`) to attach the APK to a
   GitHub release.

## Agent protocol

### Task packet written by the app

```json
{
  "id": "req_1700000000000",
  "requestId": "req_1700000000000",
  "prompt": "...",
  "fps": 12,
  "frameCount": 8,
  "canvas": { "width": 1080, "height": 1080 },
  "addonId": "phone-agent"
}
```

The phone-agent addon writes this to:

```
/sdcard/Download/Mantis/agent/inbox/req_<timestamp>.json
```

An agent writes its reply to:

```
/sdcard/Download/Mantis/agent/outbox/resp_<same-id>.json
```

### Expected response

```json
{
  "requestId": "req_1700000000000",
  "frames": [
    { "svg": "<svg viewBox='0 0 1080 1080'><path d='M 10 10 L 100 100' stroke='#000000' stroke-width='4' fill='none'/></svg>", "durationMs": 83 }
  ]
}
```

Supported SVG primitives: `path` with `M/L/H/V/Z` commands, `line`, `rect`,
`circle`, `ellipse`, and `polyline`. Other commands are ignored rather than
guessed.

### Deep link

Any agent on the phone can hand a prompt to the app with:

```
mantis://agent/prompt?text=Your%20prompt%20here&frames=8&fps=12
```

## Adding an addon

Drop a manifest JSON into `/sdcard/Download/Mantis/addons/`:

```json
{
  "id": "my-agent",
  "name": "My Agent",
  "version": "1.0",
  "type": "agent",
  "description": "What it does",
  "promptTemplate": "Draw {frameCount} frames: {prompt}",
  "endpoint": "https://example.com/vector",
  "enabledByDefault": true
}
```

Restart the app and it appears in the Addons screen. `type` may be `agent`,
`file-agent`, or `publisher`.

## GitHub settings (in the app)

Open **Addons → GitHub Compile Publisher** and provide:

- repository owner
- repository name
- branch (default `main`)
- a fine-grained PAT with **Contents: write** and **Actions: write** on that repo

The token is kept in app-private `SharedPreferences` only. It is never written
to the repository, never placed in an `.env` file, and never sent anywhere
except `api.github.com`. For CI that needs repo secrets, add them in GitHub
Settings → Secrets and variables → Actions; do not commit them.

To avoid triggering two builds, `agent-build.yml` and `build.yml` both react to
the same dispatch; you can disable the `repository_dispatch` trigger in
`build.yml` if you only want the agent workflow.

## REA findings

See [REA_FINDINGS.md](REA_FINDINGS.md) for what static analysis of the reference
APK actually observed, and what it did not.

## License

MIT. Use at your own risk. Do not use this to infringe anyone's intellectual
property.
