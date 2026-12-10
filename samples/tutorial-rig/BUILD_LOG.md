# Tutorial build: RSKT character rig workflow → Mantis

Source tutorial: **"Design, Rig, and Animate a character in Moho - Full Tutorial"**
by RSKT - The Capable Artist (YouTube `_ZD3a6h3cXg`, 31:31, 30 chapters).
Note: auto-captions were not fetchable from the build environment (timedtext
returned empty), so the build follows the video's chapter workflow — which
matches Moho's own Lua tools (`ae_transform_bone`, `ss_lm_add_bone`,
`ae_create_joint_helper`, `ae_utilities` GetBoneMatrix/GetGlobalBonePRS) and
the anatomy of the reference dog rig — rather than the spoken narration.
Send a transcript/timestamps if you want narration-level fidelity.

## Chapter → Mantis mapping

| Tutorial chapter | Built as | Status |
|---|---|---|
| Styles | 4 named styles (Shirt/Skin/Pants/Hair), paths linked by style index | Done |
| Drawing tools + Drawing the character | 22 vector paths: torso, neck, head, hair, arms, hands, legs, shoes on a bone layer; eyes/mouth as switch children | Done (`build_character.py` authors anchors with Catmull-Rom handles) |
| Line boil | Noise jitter on Body layer (0.004 paper, every 2f) | Done (added during build) |
| Basic rigging | 13 bones (pelvis→spine→head, arms, legs) with automatic flexi weights | Done |
| Parenting | Bone parenting + layer parenting (switches under Body bone layer inherit skinning) | Done |
| More rigging | Joint helper pattern via angle-control (forearms/shins linked 0.35/0.30) | Done |
| Foot controls | Foot target pin bones + baked IK crouch (frames 24–30); app now has live IK on target drag + `bone.solveIKRange` | Done (see fixes) |
| Link bones | Angle-control parents on forearms/shins | Done |
| Angle constrains | Per-bone limits + constraints flag (thighs/shins restricted) | Done |
| Smart actions | Head bone is a smart bone driving `HeadTalk` action → mouth switch visemes | Done |
| Body/Head controls | Spine/head bone keys, walk cycle 24f loop ×2 | Done |
| Face/Eye controls | Eyes switch (blink at f30–31), Mouth switch (3 visemes via smart bone) | Done |
| Fly & shadow rig | Shadow layer follows pelvis bone X (axis-locked follow-bone); scale keys for lift | Done |
| Timeline features | Camera push-in keys, timeline markers (Start/CrouchIK/Blink) | Done |
| Bone dynamics | Lagged forearm/shin keys in the walk cycle (bake tool exists in app) | Done |
| Storyboard/animating | 50 frames @25fps, walk + talk + blink + crouch | Done |

## Verification
- `verify_project.py` re-parses the generated file with rules mirroring
  `vector_engine.cpp load()` — PASS (9 layers, 13 bones, 50 frames, 1100 paths).
- Python pose simulation of the engine bone math: rest pose reconstructs the
  drawn joints; walk cycle swings arms/legs plausibly after amplitude tuning;
  head-talk ramp maps 0→0.45 rad onto action frames 0→20 (mouth visemes).
- On-device check still needed: open the project in Mantis and play it.

## How to open it
Copy `tutorial-character.mvector` into
`Android/data/<package>/files/projects/` on the phone (the app's projects
folder), then open it from the project list. Playhead at frame 25 shows the
crouch; frame 30–31 blinks; frames 1–40 the head turns and the mouth talks.

## Human character (build_human_character.py)
Same workflow, human proportions, 13 layers / 14 bones / 27 paths per frame:
six mouth visemes (Closed/Open/O/A/E/I) on the head smart-bone action, a Hat
layer rigidly attached to the head bone (`|C1,2`), a hidden `talkCtrl` bone
driving the head's position/scale control parents, shadow on an axis-locked
follow-bone (`|Q1,0,0,1`), Body line boil (`|A0.004,2`), baked-IK crouch.
Both this and the dog character ship inside the APK (assets/samples) and are
copied into the projects folder on first launch (Home → SAMPLES restores
them after a delete).

Human drawing was redrawn after a rendered review (v1 paths were blobby and
the torso was unfilled): legs/shoes and arms now paint behind the torso,
sleeves break to skin at the elbow, ears/nose added, bigger eyes/mouth,
hat aligned to the hairline. Rest-frame renders were checked with a local
rasterizer before shipping.

## Head Turn 360 (MoeU33 series, Parts 1+2)
Built from the videos themselves (transcript + frame review): Part 1
"Split the character / Start tracing / Set bones / Set smart bones",
Part 2 "Head turn right / left / up-and-down / Turn the collar / Pupil
controller". The girl: orange bob, blunt bangs with two spikes, sideburn
locks, green eyes, blush, cream top with navy collar and gold button.
Mantis mapping: BackHair mass behind; Face/Eyes/Nose/Mouth/Hair as switch
stacks with one child per turn stage (front, 3/4, profile, back, profile,
3/4) plus per-feature TX/visibility keys; Head bone layer (neck/head/jaw/
hair bones) carrying the features; head bone is a smart bone driving the
mouth talk switch; hidden turnDial bone is a smart bone driving pupil TX.
150 frames @25fps loop. Honest shortcuts vs Moho: the turn itself uses
stage switches + layer keys instead of Moho's masking + bone-constraint
turn (Part 2's mask tricks have no 1:1 equivalent here), and the drawing
is traced by eye from the video frames, not the artist's source file.

## Moho panels vs Mantis (checked this round)
- Layers panel (right dock, eye/lock rows): Mantis Layers dock matches,
  plus hold-drag grouping this session.
- Timeline (bottom, channel rows + graph): Mantis Timeline has Channels /
  Sequencer / Graph tabs over the same key data the sample uses.
- Styles: named styles (Skin/Hair/Cream/Navy/Gold) drive the sample paths.
- Bone display: Mantis bone overlay now draws Moho-style tapered bones
  (wide at head joint, point at tail, joint circles, dark outline) instead
  of plain lines; rest pose stays faint, labels show per bone_label.
- Bind Points: was an instant action that needed points pre-selected in
  another tool -- unusable from the Bone panel. It is now a real tool mode
  (points visible/selectable, bones underneath, tap bone to retarget,
  "Bind selected" in the options bar; +Weight/Unbind enter the mode first).

### Smooth turn (v2, build_head_turn_v2.py)
v1 switched between 6 stage drawings, so the head visibly teleported at
stage cuts. v2 morphs continuously: face contour blends front -> profile
-> back(nape) -> profile -> front, features slide/squash around the head
with far-side features collapsing at the profile seam, blink and talk
pulses baked into the morph, neck/head/jaw/hair bones + pupil/brow smart
bones riding on top. 26 layers, point-track keys every 5 frames.
Hair still switches shapes at the profile/back extremes (silhouettes
overlap there, so the cut is not readable in motion).
