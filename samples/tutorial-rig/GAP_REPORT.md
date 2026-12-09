# Gaps found while following the tutorial workflow

Ordered by impact. Items marked FIXED were implemented during this build.

1. **Line boil — FIXED during this build.** Deterministic per-anchor jitter
   seeded by (anchor uid, frame/noiseInterval), applied in the path mapper
   before skinning; layer dashboard "Line boil…" (amplitude px + interval),
   MCP `noiseAmp/noiseInterval`. The sample's Body layer boils at 0.004/2f.
   Moho's spatial `noise_scale` smoothing is not reproduced (per-anchor jitter
   is the v1 look).
2. **Foot controls needed an IK range bake.** Moho animates a target bone and
   IK follows live; ours bakes per frame. Dragging a target now solves live,
   and MCP `bone.solveIKRange` bakes a whole range in one call. **FIXED.**
   Remaining step: a UI "Bake IK over range" dialog (MCP-only for now).
3. **Fly/shadow rig — FIXED including axis locks.** Follow-bone constraint
   (engine + dialog + MCP) plus followLockX/followLockY: the sample's shadow
   now follows the pelvis bone's X only and stays on the ground. Rigid
   multi-axis pins remain available by leaving both locks off.
4. **Rigid layer-to-bone parenting — FIXED.** A layer can now be rigidly
   attached to one bone on another layer (token `|C<layer>,<bone>`; editor
   Follow dialog "Rigidly attach to that bone", MCP `rigidBoneLayer`/
   `rigidBone`): every anchor takes that bone's pose/rest delta at 100%
   weight, no flexi blend. The human sample's Hat layer rides the head bone
   this way. Rigid and follow constraints are mutually exclusive.
5. **Pos/scale control parents — IMPLEMENTED (defined by analogy).** Angle
   control existed; position control (gain a control bone's X/Y channel
   change since frame 0, scaled) and scale control (basis multiplied by
   1 + the control bone's scale change, scaled) now work the same way, share
   the control delay, and are exposed in the bone dialog and MCP
   (`posControlParent/Scale`, `scaleControlParent/Scale`). The human
   sample's hidden `talkCtrl` bone drives the head bone through both.
   Moho's own script left these TODO, so this is our documented definition,
   not a Lua transcription.
6. **Bone groups (`active_bone`) — already existed as Vitruvian sets.** Bones
   carry a set id and the layer activates one set (`CH_BONE_SET`); only that
   set deforms. This gap entry was outdated.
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
