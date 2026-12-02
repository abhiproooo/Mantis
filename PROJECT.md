# Mantis project roadmap and tool map

This file is the single source of truth for what is already built and what is
next. It is maintained alongside the code. No credentials, tokens, or private
paths belong here.

## Ground rules

- Kotlin is only the Android host: lifecycle, input events, bitmap ownership.
- Geometry, vector model, rasterization, hit-testing, animation data and export
  live in C++ (`libmantis-vector.so`).
- Canvas points are 2D normalized coordinates. Layer/camera depth is not stored
  in drawing points.
- FPS stays capped at 30 in the UI.
- GitHub Actions compiles the APK. No local Android SDK/Gradle is required.
- Never commit, log or reuse a PAT.
- Liquid Shapes are explicitly out of scope.
- MP4/video export is out of scope until separately requested.

## DONE — baseline before vector drawing work

These items were already completed before the current vector-drawing phase.
They are recorded here so they are not rebuilt.

| Item | Status | Evidence |
| --- | --- | --- |
| Public repo `abhiproooo/Mantis` | DONE | Repository created and pushed; latest successful CI run `46483234935`. |
| GitHub Actions debug APK build | DONE | `.github/workflows/build.yml`: JDK 17, Gradle 8.7, NDK 26.3.11579264, CMake 3.22.1, uploads `app-debug.apk`. |
| NDK native library `libmantis-vector.so` for four ABIs | DONE | APK from CI contains the native library. |
| JNI symbol parity fix | DONE | `nativeSimplify` export name was matched to `NativeVector.nativeSimplify(float[], float)`; crash fixed. |
| Model/geometry/rasterizer moved to C++ | DONE | `vector_engine.cpp` owns project/frame/shape model, simplification, rasterizer, serialization, SVG/SMIL export and hit-test. Kotlin is thin. |
| Legacy stroke/line/rect/ellipse/text/fill tools | DONE | `NativeEngine.addStroke`, `addLine`, `addRect`, `addEllipse`, `addText`, `fill`. |
| Legacy RDP simplification | DONE | `vector_engine.cpp` `simplifyRdp`/`simplify`; `native_vector.cpp` `nativeSimplify`. |
| Legacy render into Android Bitmap | DONE | `NativeEngine.render` via `jnigraphics`. |
| Legacy frame timeline: add/duplicate/delete/select, duration | DONE | `NativeEngine.addFrame`, `duplicateFrame`, `deleteFrame`, `selectFrame`, `addFrameWithDuration`. |
| Legacy selection/move/delete/copy/paste | DONE | `NativeEngine.hitTest`, `moveSelected`, `deleteSelected`, `copySelected`, `pasteSelected`. |
| Per-frame SVG + animated SMIL SVG export | DONE | `NativeEngine.frameSvg`, `animatedSvg`. |
| Project JSON/SMIL agent envelope | DONE | `NativeEngine.serializeProject`, `loadProject`, `framesEnvelope`. |
| FPS cap 30 | DONE | `EditorActivity` clamps FPS to `1..30`. |
| Moho vector research notes | DONE | `/sdcard/lua scripts moho/MOHO_VECTOR_WORKSPACE_RESEARCH_2026-12-01.md`. |
| Moho Lua workspace/vector script additions | DONE | `/sdcard/lua scripts moho/from_mohoscripts/workspace_vector_additions_2026-12-01/` (14 bundles, 23 Lua files, download report). |

## Research sources

Official Moho tutorials used as behavior references:

- Drawing tools improvements — Moho 14.5 Tutorial: https://youtu.be/GfE_vk3D1QY
- New Points & Shapes Selection — Moho 14.5 Tutorial: https://youtu.be/Sixq7t6gzq0
- New Paint Bucket — Moho 14.5 Tutorial: https://youtu.be/r9VHRdwcdTw
- Part 16/38 Drawing shapes tools + Freehand tools: https://youtu.be/k5OJCS8g8ow
- Part 17/38 Add and edit points: https://youtu.be/GE2074GOyVo
- Part 18/38 Fill tools: https://youtu.be/iv9szThByhw
- Official course playlist: https://www.youtube.com/playlist?list=PLynyD-7entJ2giKWS9ReviR-exwJ3UJ3T

Local Lua references are under `/sdcard/lua scripts moho/from_mohoscripts/`.
They are reference material only; no Lua is copied into the app.

## Phase map

Legend: DONE = implemented and verified. IN PROGRESS = current work.
PENDING = not started. SKIPPED = explicitly out of scope for now.

| # | Phase | Status |
| ---: | --- | --- |
| 0 | Baseline listed above | DONE |
| 1 | Vector anchor/path model in C++ | IN PROGRESS |
| 2 | Draw Shape tools | PENDING |
| 3 | Freehand/Pencil tools | PENDING |
| 4 | Add Point/Curve tools | PENDING |
| 5 | Select Points/shapes | PENDING |
| 6 | Transform Points | PENDING |
| 7 | Curvature and Bézier handles | PENDING |
| 8 | Blob Brush | PENDING |
| 9 | Eraser/Delete Edge | PENDING |
| 10 | Create Shape/fill/Paint Bucket | PENDING |
| 11 | Line width, fill/stroke styles, point colors | PENDING |
| 12 | Split Segment, Round Corners, Merge Vectors | PENDING |
| 13 | SVG `M/L/C/Z` import/export subset | PENDING |
| 14 | Masking | PENDING (later) |
| 15 | Liquid Shapes | SKIPPED |
| 16 | Minimal 2D FK bones + pose keyframes | PENDING (after vector tools) |
| 17 | MCP pose-key protocol and PNG preview | PENDING (later) |
| 18 | Manual MP4 export | PENDING (later, explicit request only) |

## Tool interaction map

The tool map is derived from the Lua scripts, not from guesses. Each entry will
list the exact script behavior before its engine representation is finalized.
This section is updated as the Lua interaction pass completes.

### 1. Vector anchor/path model

Status: IN PROGRESS

Required state observed in Moho Lua:

- anchors are 2D positions with cubic control handles
- curvature is explicit (`MOHO.PEAKED`, `MOHO.SMOOTH`, numeric curvature)
- curves have closed/open state (`curve.fClosed`)
- shapes own fill and outline flags (`shape.fHasFill`, `shape.fHasOutline`)
- segments can be on/off (`curve:SetSegmentOn(segID, false)`)
- point width is style data (`point.fWidth:SetValue(frame, ...)`)

Planned C++ representation:

- `Anchor { pos, inHandle, outHandle, curvature, width, selected }`
- handles are stored relative to `pos`, in normalized canvas units
- `Segment { on }`
- `Path { anchors, segments, closed, hasFill, hasOutline, fillColor, strokeColor, strokeWidth, selected }`
- `Frame` keeps legacy shapes for existing projects and adds paths for the new model

### 2. Draw Shape tools

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 3. Freehand/Pencil

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 4. Add Point/Curve

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 5. Select Points/shapes

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 6. Transform Points

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 7. Curvature and Bézier handles

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 8. Blob Brush

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 9. Eraser/Delete Edge

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 10. Create Shape/fill/Paint Bucket

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 11. Line width, fill/stroke styles, point colors

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 12. Split Segment, Round Corners, Merge Vectors

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

### 13. SVG `M/L/C/Z` import/export subset

Status: PENDING

Lua references and interaction notes will be filled from the script pass.

## Verification

- No local Android build tools are installed.
- After each code phase, commit and let GitHub Actions compile.
- Check the build log for JNI symbol parity and native compilation errors.
- Do not mark a phase DONE until CI is green for that phase.
