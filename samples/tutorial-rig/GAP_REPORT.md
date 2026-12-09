# Gaps found while following the tutorial workflow

Ordered by impact. Items marked FIXED were implemented during this build.

1. **Line boil missing.** The tutorial's "Line boil" chapter (Moho noisy
   lines: per-frame jitter of artwork) has no equivalent — Moho layers carry
   `noise_amp/noise_scale/noise_interval`, all off in the dog rig. Needs a
   design decision (deterministic per-frame point jitter in the path mapper,
   seeded per path, refreshed every `noise_interval` frames) before building.
2. **Foot controls needed an IK range bake.** Moho animates a target bone and
   IK follows live; ours bakes per frame. Dragging a target now solves live,
   and MCP `bone.solveIKRange` bakes a whole range in one call. **FIXED.**
   Remaining step: a UI "Bake IK over range" dialog (MCP-only for now).
3. **Fly/shadow rig needs follow-bone.** Moho pins props/flies to bones and
   shadows to characters. Added a follow-bone constraint (full 2D pin,
   engine + dialog + MCP). **FIXED**, except: a ground shadow needs
   axis-locked following (follow X/Z, stay on the ground plane) — not yet
   supported; the sample project keys its shadow manually.
4. **Rigid layer-to-bone parenting is approximated.** In Moho a layer can be
   parented rigidly to one bone. Ours relies on descendant skinning from the
   bone layer (flexi), which is close for switches under a bone layer but is
   not a strict rigid attach. Watch for swimmy props.
5. **Pos/scale control parents still undefined.** Angle control is implemented
   (Lua-exact); position/scale control are TODO in Moho's own utility script
   and unused beyond 5 bones in the dog rig. Not guessed.
6. **Bone groups (`active_bone`)** — still no reference semantics; not built.
7. **Walk amplitude tuning** — first-pass FK keys swung feet across the body;
   amplitudes reduced after simulation. In Moho this is just posing; here it
   underlines that FK posing by numbers needs keyframe-by-eye iteration in app.
8. **Captions/transcript access** — YouTube timedtext returned empty from this
   environment; narration-level fidelity to any future tutorial needs a
   transcript link or timestamps from the user.

## Addon design (Blender-style), from this build

Existing surface: `AddonManager` agent addons (prompt templates, endpoints)
plus the MCP toolset. Proposed addons, in build order:

1. **Rig Helper** — from a joint list (name/parent/position per bone) creates
   bones with correct parent-space rest data, joint-helper bones with
   angle-control 0.5 (`ae_create_joint_helper` pattern), foot target pins,
   angle limits, show-label flags. Mostly MCP calls: `bone.add` needs
   parent-space conversion — today the app converts; an addon could batch it.
2. **Face Kit** — creates eye/mouth switch layers under a bone layer,
   viseme children, blink preset loop, lip-sync sequence stamper, and a
   smart-bone talk action (head angle → mouth). All primitives exist
   (`preset.blink`, `preset.lipsync`, `bone.smartAction`).
3. **Pose/Action Library** — name/apply/loop/overwrite actions from a folder
   of `.mvector` action clips; walk-cycle builder = capture stride +
   `action.cycle` + dynamics bake on lag bones.
4. **Character Builder** — the `character.spawn` spec (SVG parts + pivots +
   parenting) plus automatic rig/face steps above, driven by one AI prompt:
   "draw a front-facing character, rig it, make it walk and talk."
