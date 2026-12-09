#!/usr/bin/env python3
"""
Builds 'head-turn-360.mvector' following MoeU33's Moho tutorial series
"Head Turn 360 Degree" Part 1 (Drawing + Set bones + Set smart bones) and
Part 2 (Turn around): a bust of the orange-bob girl whose head turns a full
360 degrees.

Tutorial method -> Mantis mapping:
 * Split the character first (Part 1, 0:00): face split L/R, nose on its own
   layer, mouth with (front add / side subtract) mask sets, back hair in two
   parts with colour over stroke, top-hair line revealed by masking.
   Here: BackHair mass behind, Face/Eye/Nose/Mouth/Hair as SWITCH stacks with
   one child per turn stage (front, 3/4, profile, back, profile, 3/4), plus
   per-feature layer TX/visibility keys sliding them between stages.
 * Set bones (Part 1, 28:25): head/neck/jaw + hair control bones on one bone
   layer (the "Head" layer); features are its children and inherit skinning.
 * Set smart bones (Part 1, 48:24): head bone drives a mouth-talk action
   (nod -> open/closed mouth); a hidden pupil-controller bone drives pupil
   TX offsets (Part 2's "Puppil controller").
 * Turn around (Part 2): right turn, left turn (mirror), back view, collar
   front/back switch. 150 frames @25fps = one 6s loop:
   front -> R34 -> R-profile -> back -> L-profile -> L34 -> front (talk).

Output mirrors vector_engine.cpp serialize() exactly (MANTIS2).
"""
import math, os

W, H, FPS, NFRAMES = 900, 900, 25, 150
BG = 0xFFFFFFFF
_uid = [0]
def next_uid():
    _uid[0] += 1
    return _uid[0]

def argb(h):
    v = int(h)
    return v - 2**32 if v >= 2**31 else v

STROKE = argb(0xFF402A22)

def fmt(x):
    if isinstance(x, int): return str(x)
    s = f"{x:.6f}".rstrip('0').rstrip('.')
    return s if s not in ('-0', '') else '0'

def closed_smooth(pts):
    n = len(pts); out = []
    for i in range(n):
        prev = pts[i-1]; cur = pts[i]; nxt = pts[(i+1) % n]
        hx, hy = (nxt[0]-prev[0])/6.0, (nxt[1]-prev[1])/6.0
        out.append(dict(pos=cur, inh=(-hx,-hy), outh=(hx,hy), curv=1))
    return out

def open_smooth(pts):
    n = len(pts); out = []
    for i in range(n):
        cur = pts[i]
        if i == 0:
            hx, hy = (pts[1][0]-cur[0])/3.0, (pts[1][1]-cur[1])/3.0
            out.append(dict(pos=cur, inh=(0,0), outh=(hx,hy), curv=0))
        elif i == n-1:
            hx, hy = (cur[0]-pts[i-1][0])/3.0, (cur[1]-pts[i-1][1])/3.0
            out.append(dict(pos=cur, inh=(hx,hy), outh=(0,0), curv=0))
        else:
            hx, hy = (pts[i+1][0]-pts[i-1][0])/6.0, (pts[i+1][1]-pts[i-1][1])/6.0
            out.append(dict(pos=cur, inh=(-hx,-hy), outh=(hx,hy), curv=1))
    return out

def oval(cx, cy, rx, ry, n=14):
    pts = []
    for i in range(n):
        a = 2*math.pi*i/n
        pts.append((cx + rx*math.cos(a), cy + ry*math.sin(a)))
    return closed_smooth(pts)

def mirror(pts):
    return [(1.0-x, y) for x, y in pts]

def make_path(anchors, closed, fill, stroke, width_px, layer_id, style=-1, fill_color=None):
    w = width_px / W
    p = dict(closed=closed, fill=fill, stroke=stroke, width=w,
             layerId=layer_id, style=style, anchors=[],
             fill_color=fill_color)
    for a in anchors:
        p['anchors'].append(dict(pos=a['pos'], inh=a['inh'], outh=a['outh'],
                                 curv=a['curv'], width=w, uid=next_uid()))
    return p

STYLES = [
    ("Skin",   argb(0xFFFBD3B8), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Hair",   argb(0xFFE85A24), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Cream",  argb(0xFFFFF7EA), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Navy",   argb(0xFF33475B), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Gold",   argb(0xFFF5A300), STROKE, 2.0/W, True,  True, True,  True,  False),
]
def si(name): return next(i for i, s in enumerate(STYLES) if s[0] == name)

SKIN, HAIR, CREAM, NAVY, GOLD = si("Skin"), si("Hair"), si("Cream"), si("Navy"), si("Gold")
IRIS = argb(0xFF2E8B6B); PUPIL = argb(0xFF26201E); WHITE = argb(0xFFFFFFFF)
MOUTHD = argb(0xFF8A4034); TONGUE = argb(0xFFEF8FA3); BLUSH = argb(0xFFF6A08D)
BROWN = argb(0xFF6B3A26); EARIN = argb(0xFFD98E73)

# ---------- layers (indices assigned in creation order) ----------
layers = []
def add_layer(name, parent=-1, color=0xFF66BB6A, is_switch=False, keys=None, bones=None):
    layers.append(dict(name=name, parent=parent, color=argb(color), is_switch=is_switch,
                       keys=keys or [], bones=bones or []))
    return len(layers) - 1

def skey(seg_starts, values, layer):
    """Hold-interp switch keys at segment starts."""
    for f, v in zip(seg_starts, values):
        layers[layer]['keys'].append((10, f, v, 2))

def txkeys(layer, pairs):
    for f, v in pairs:
        layers[layer]['keys'].append((0, f, v, 2))

def viskeys(layer, pairs):
    for f, v in pairs:
        layers[layer]['keys'].append((6, f, v, 2))

SEG = [0, 30, 60, 85, 105, 120, 135]          # FRONT R34 RPROF BACK LPROF L34 FRONT2
STAGE = [0, 1, 2, 3, 4, 5, 0]                  # 6-stage stacks (front, r34, rprof, back, lprof, l34)

# torso front/back (switch: children 0=front, 1=back)
torso_sw = add_layer("TorsoSwitch", -1, 0xFFAB47BC, True)
torso_front = add_layer("TorsoFront", torso_sw, 0xFFFFF7EA)
torso_back = add_layer("TorsoBack", torso_sw, 0xFFFFF7EA)
skey([0, 85, 105], [0, 1, 0], torso_sw)
# neck front/back
neck_sw = add_layer("NeckSwitch", -1, 0xFFAB47BC, True)
neck_front = add_layer("NeckFront", neck_sw, 0xFFFBD3B8)
neck_back = add_layer("NeckBack", neck_sw, 0xFFFBD3B8)
skey([0, 85, 105], [0, 1, 0], neck_sw)
# head bone layer (bones filled in below)
head_layer = add_layer("Head", -1, 0xFF66BB6A)
back_hair = add_layer("BackHair", head_layer, 0xFFE85A24)
face_sw = add_layer("FaceSwitch", head_layer, 0xFFAB47BC, True)
skey(SEG, STAGE, face_sw)
face_front = add_layer("FaceFront", face_sw, 0xFFFBD3B8)
face_r34 = add_layer("Face34R", face_sw, 0xFFFBD3B8)
face_profr = add_layer("FaceProfileR", face_sw, 0xFFFBD3B8)
face_back = add_layer("FaceBack", face_sw, 0xFFFBD3B8)
face_profl = add_layer("FaceProfileL", face_sw, 0xFFFBD3B8)
face_l34 = add_layer("Face34L", face_sw, 0xFFFBD3B8)
hair_sw = add_layer("HairSwitch", head_layer, 0xFFAB47BC, True)
skey([0, 60, 85, 105, 120], [0, 1, 2, 3, 0], hair_sw)
hair_front = add_layer("HairFront", hair_sw, 0xFFE85A24)
hair_profr = add_layer("HairProfileR", hair_sw, 0xFFE85A24)
hair_back = add_layer("HairBack", hair_sw, 0xFFE85A24)
hair_profl = add_layer("HairProfileL", hair_sw, 0xFFE85A24)
ear_l = add_layer("EarL", head_layer, 0xFFFBD3B8)
ear_r = add_layer("EarR", head_layer, 0xFFFBD3B8)
side_l = add_layer("SideburnL", head_layer, 0xFFE85A24)
side_r = add_layer("SideburnR", head_layer, 0xFFE85A24)

def eye_switch(name):
    sw = add_layer(name + "Switch", head_layer, 0xFFAB47BC, True)
    skey(SEG, STAGE, sw)
    kids = [add_layer(f"{name}{s}", sw, 0xFFFFFFFF) for s in
            ["Front", "34Far", "ProfNear", "Back", "ProfNearL", "34Near"]]
    return sw, kids
# kids order must match STAGE semantics per eye; built below with explicit mapping
eye_l_sw, eye_l_kids = eye_switch("EyeL")
eye_r_sw, eye_r_kids = eye_switch("EyeR")
pupil_l = add_layer("PupilL", head_layer, 0xFF2E8B6B)
pupil_r = add_layer("PupilR", head_layer, 0xFF2E8B6B)
brow_l = add_layer("BrowL", head_layer, 0xFF6B3A26)
brow_r = add_layer("BrowR", head_layer, 0xFF6B3A26)
blush_l = add_layer("BlushL", head_layer, 0xFFF6A08D)
blush_r = add_layer("BlushR", head_layer, 0xFFF6A08D)
nose_sw = add_layer("NoseSwitch", head_layer, 0xFFAB47BC, True)
skey(SEG, STAGE, nose_sw)
nose_kids = [add_layer(f"Nose{s}", nose_sw, 0xFFFBD3B8) for s in
             ["Front", "34R", "ProfileR", "Back", "ProfileL", "34L"]]
mouth_sw = add_layer("MouthSwitch", head_layer, 0xFFEF5350, True)
skey(SEG, [0, 2, 3, 4, 5, 6, 0], mouth_sw)
mouth_kids = [add_layer(f"Mouth{s}", mouth_sw, 0xFFEF5350) for s in
              ["Smile", "TalkOpen", "34R", "ProfileR", "Back", "ProfileL", "34L"]]

# per-feature stage TX / visibility (paths are drawn at FRONT positions)
# EarL: front x .295
txkeys(ear_l, [(0, 0.0), (30, 0.015), (60, 0.0), (85, -0.010), (105, 0.215), (120, 0.045), (135, 0.0)])
viskeys(ear_l, [(0, 1), (60, 0), (85, 1)])
txkeys(ear_r, [(0, 0.0), (30, 0.010), (60, -0.215), (85, 0.010), (105, 0.0), (120, -0.015), (135, 0.0)])
viskeys(ear_r, [(0, 1), (105, 0), (120, 1)])
txkeys(side_l, [(0, 0.0), (30, 0.020), (60, 0.0), (85, -0.005), (105, 0.165), (120, 0.050), (135, 0.0)])
viskeys(side_l, [(0, 1), (60, 0), (105, 1)])
txkeys(side_r, [(0, 0.0), (30, 0.015), (60, -0.165), (85, 0.005), (105, 0.0), (120, -0.020), (135, 0.0)])
viskeys(side_r, [(0, 1), (105, 0), (120, 1)])
txkeys(pupil_l, [(0, 0.0), (30, 0.060), (60, 0.0), (85, 0.0), (105, 0.0), (120, -0.020), (135, 0.0)])
viskeys(pupil_l, [(0, 1), (60, 0), (105, 1)])
txkeys(pupil_r, [(0, 0.0), (30, 0.020), (60, 0.0), (85, 0.0), (105, 0.0), (120, -0.060), (135, 0.0)])
viskeys(pupil_r, [(0, 1), (85, 0), (105, 0), (120, 1)])
txkeys(brow_l, [(0, 0.0), (30, 0.045), (60, 0.0), (85, 0.0), (105, 0.010), (120, -0.015), (135, 0.0)])
viskeys(brow_l, [(0, 1), (60, 0), (105, 1)])
txkeys(brow_r, [(0, 0.0), (30, 0.020), (60, -0.010), (85, 0.0), (105, 0.0), (120, -0.045), (135, 0.0)])
viskeys(brow_r, [(0, 1), (85, 0), (105, 0), (120, 1)])
txkeys(blush_l, [(0, 0.0), (30, 0.070), (60, 0.0), (85, 0.0), (105, 0.020), (120, -0.010), (135, 0.0)])
viskeys(blush_l, [(0, 1), (60, 0), (105, 1)])
txkeys(blush_r, [(0, 0.0), (30, 0.025), (60, -0.050), (85, 0.0), (105, 0.0), (120, -0.070), (135, 0.0)])
viskeys(blush_r, [(0, 1), (85, 0), (105, 0), (120, 1)])
txkeys(hair_sw, [(0, 0.0), (30, 0.008), (120, -0.008), (135, 0.0)])

# ---------- drawing ----------
paths = []
def CP(pts, fillc, stroke, wpx, layer, style=-1, closed=True):
    paths.append(make_path(closed_smooth(pts), closed, True, stroke, wpx, layer, style, fill_color=fillc))
def OP(pts, stroke, wpx, layer):
    paths.append(make_path(open_smooth(pts), False, 0, stroke, wpx, layer))
def OV(cx, cy, rx, ry, fillc, stroke, wpx, layer, n=14, style=-1):
    paths.append(make_path(oval(cx, cy, rx, ry, n), True, True, stroke, wpx, layer, style, fill_color=fillc))

# torso front: cream body, navy collar, gold button
CP([(0.310,0.695),(0.400,0.672),(0.600,0.672),(0.690,0.695),(0.715,0.850),(0.700,1.000),
    (0.300,1.000),(0.285,0.850)], 0, STROKE, 3.0, torso_front, CREAM)
CP([(0.435,0.665),(0.565,0.665),(0.575,0.705),(0.535,0.725),(0.500,0.728),
    (0.465,0.725),(0.425,0.705)], 0, STROKE, 3.0, torso_front, NAVY)
OV(0.500, 0.738, 0.017, 0.017, 0, STROKE, 2.0, torso_front, n=10, style=GOLD)
# torso back: cream body, navy collar band, no button
CP([(0.310,0.695),(0.400,0.672),(0.600,0.672),(0.690,0.695),(0.715,0.850),(0.700,1.000),
    (0.300,1.000),(0.285,0.850)], 0, STROKE, 3.0, torso_back, CREAM)
CP([(0.440,0.668),(0.560,0.668),(0.555,0.712),(0.500,0.720),(0.445,0.712)], 0, STROKE, 3.0, torso_back, NAVY)
# necks
CP([(0.468,0.590),(0.532,0.590),(0.532,0.700),(0.468,0.700)], 0, STROKE, 3.0, neck_front, SKIN)
CP([(0.455,0.630),(0.545,0.630),(0.535,0.705),(0.465,0.705)], 0, STROKE, 3.0, neck_back, SKIN)

# back hair: full bob mass, scalloped bottom edge
CP([(0.258,0.660),(0.270,0.200),(0.330,0.120),(0.410,0.100),(0.500,0.094),(0.590,0.100),(0.670,0.120),(0.730,0.200),
    (0.742,0.420),(0.738,0.600),(0.720,0.665),(0.685,0.690),(0.650,0.665),(0.615,0.692),
    (0.580,0.668),(0.545,0.692),(0.510,0.668),(0.475,0.692),(0.440,0.668),(0.405,0.692),
    (0.370,0.665),(0.335,0.690),(0.300,0.665)], 0, STROKE, 3.0, back_hair, HAIR)

# faces per stage
OV(0.500, 0.400, 0.205, 0.235, 0, STROKE, 3.0, face_front, n=16, style=SKIN)
OV(0.535, 0.400, 0.180, 0.235, 0, STROKE, 3.0, face_r34, n=16, style=SKIN)
OV(0.465, 0.400, 0.180, 0.235, 0, STROKE, 3.0, face_l34, n=16, style=SKIN)
PROF_R = [(0.440,0.185),(0.520,0.180),(0.600,0.230),(0.645,0.320),(0.660,0.400),(0.690,0.450),
          (0.660,0.475),(0.672,0.510),(0.655,0.545),(0.640,0.585),(0.580,0.640),(0.500,0.660),
          (0.440,0.655),(0.415,0.560),(0.410,0.400),(0.420,0.260)]
CP(PROF_R, 0, STROKE, 3.0, face_profr, SKIN)
CP(mirror(PROF_R), 0, STROKE, 3.0, face_profl, SKIN)
CP([(0.462,0.678),(0.538,0.678),(0.535,0.705),(0.465,0.705)], 0, STROKE, 3.0, face_back, SKIN)

# ears (front rest position; TX/vis keys move them per stage)
for lay, cx in [(ear_l, 0.295), (ear_r, 0.705)]:
    OV(cx, 0.440, 0.027, 0.044, 0, STROKE, 3.0, lay, n=10, style=SKIN)
    OV(cx + (0.005 if cx < 0.5 else -0.005), 0.442, 0.013, 0.024, EARIN, 0, 0.0, lay, n=8)
# sideburn locks hanging in front of the ears
CP([(0.318,0.300),(0.335,0.300),(0.338,0.480),(0.330,0.580),(0.318,0.590),(0.310,0.480)],
   0, STROKE, 3.0, side_l, HAIR)
CP(mirror([(0.318,0.300),(0.335,0.300),(0.338,0.480),(0.330,0.580),(0.318,0.590),(0.310,0.480)]),
   0, STROKE, 3.0, side_r, HAIR)

# hair front: dome with straight bangs and two downward spikes
CP([(0.268,0.340),(0.262,0.200),(0.320,0.120),(0.405,0.098),(0.500,0.092),(0.595,0.098),(0.680,0.120),(0.738,0.200),
    (0.732,0.340),(0.660,0.315),(0.638,0.355),(0.600,0.310),(0.500,0.305),(0.400,0.310),
    (0.363,0.355),(0.340,0.315)], 0, STROKE, 3.0, hair_front, HAIR)
# hair profile R: cap over the top/back, face clear at the front
CP([(0.655,0.250),(0.620,0.170),(0.520,0.120),(0.420,0.140),(0.375,0.220),(0.370,0.480),
    (0.390,0.640),(0.480,0.655),(0.460,0.420),(0.500,0.300),(0.600,0.285)],
   0, STROKE, 3.0, hair_profr, HAIR)
CP(mirror([(0.655,0.250),(0.620,0.170),(0.520,0.120),(0.420,0.140),(0.375,0.220),(0.370,0.480),
    (0.390,0.640),(0.480,0.655),(0.460,0.420),(0.500,0.300),(0.600,0.285)]),
   0, STROKE, 3.0, hair_profl, HAIR)
# hair back: dome band whose lower curve is the revealed top line
CP([(0.268,0.340),(0.262,0.200),(0.320,0.120),(0.405,0.098),(0.500,0.092),(0.595,0.098),(0.680,0.120),(0.738,0.200),
    (0.732,0.340),(0.640,0.300),(0.500,0.270),(0.360,0.300)], 0, STROKE, 3.0, hair_back, HAIR)

# eyes: kids order = [Front, 34Far, ProfNear, Back, ProfNearL, 34Near]
# Left eye: front .415, r34 far .475 narrow, rprof EMPTY, back empty, lprof near .415, l34 .395
OV(0.415, 0.395, 0.062, 0.045, WHITE, STROKE, 2.5, eye_l_kids[0], n=10)
OV(0.475, 0.395, 0.034, 0.042, WHITE, STROKE, 2.5, eye_l_kids[1], n=10)
OV(0.415, 0.395, 0.048, 0.044, WHITE, STROKE, 2.5, eye_l_kids[4], n=10)
OV(0.395, 0.395, 0.058, 0.045, WHITE, STROKE, 2.5, eye_l_kids[5], n=10)
# Right eye: front .585, r34 near .605, rprof near .585, back empty, lprof EMPTY, l34 far .525
OV(0.585, 0.395, 0.062, 0.045, WHITE, STROKE, 2.5, eye_r_kids[0], n=10)
OV(0.605, 0.395, 0.058, 0.045, WHITE, STROKE, 2.5, eye_r_kids[1], n=10)
OV(0.585, 0.395, 0.048, 0.044, WHITE, STROKE, 2.5, eye_r_kids[2], n=10)
OV(0.525, 0.395, 0.034, 0.042, WHITE, STROKE, 2.5, eye_r_kids[5], n=10)

# pupils (front rest centres; TX keys + smart action move them)
for lay, cx in [(pupil_l, 0.415), (pupil_r, 0.585)]:
    OV(cx, 0.397, 0.027, 0.027, IRIS, 0, 0.0, lay, n=10)
    OV(cx, 0.397, 0.015, 0.015, PUPIL, 0, 0.0, lay, n=8)
    OV(cx - 0.008, 0.388, 0.006, 0.006, WHITE, 0, 0.0, lay, n=6)

# brows
OP([(0.360,0.340),(0.415,0.325),(0.470,0.338)], BROWN, 7.0, brow_l)
OP([(0.640,0.340),(0.585,0.325),(0.530,0.338)], BROWN, 7.0, brow_r)
# blush
OV(0.372, 0.472, 0.040, 0.019, BLUSH, 0, 0.0, blush_l, n=10)
OV(0.628, 0.472, 0.040, 0.019, BLUSH, 0, 0.0, blush_r, n=10)

# noses per stage
OP([(0.492,0.435),(0.508,0.465),(0.500,0.480)], STROKE, 3.0, nose_kids[0])
OP([(0.550,0.440),(0.562,0.462),(0.555,0.472)], STROKE, 3.0, nose_kids[1])
OP([(0.655,0.400),(0.688,0.450),(0.658,0.475)], STROKE, 3.0, nose_kids[2])
OP([(0.345,0.400),(0.312,0.450),(0.342,0.475)], STROKE, 3.0, nose_kids[4])
OP([(0.450,0.440),(0.438,0.462),(0.445,0.472)], STROKE, 3.0, nose_kids[5])

# mouths per stage (kids: Smile, TalkOpen, 34R, ProfileR, Back, ProfileL, 34L)
OP([(0.462,0.545),(0.500,0.562),(0.538,0.545)], STROKE, 3.5, mouth_kids[0])
CP([(0.460,0.540),(0.540,0.540),(0.530,0.575),(0.500,0.588),(0.470,0.575)], MOUTHD, STROKE, 2.5, mouth_kids[1])
CP([(0.468,0.542),(0.532,0.542),(0.528,0.558),(0.472,0.558)], WHITE, 0, 0.0, mouth_kids[1], closed=True)
CP([(0.478,0.568),(0.522,0.568),(0.515,0.582),(0.485,0.582)], TONGUE, 0, 0.0, mouth_kids[1], closed=True)
CP([(0.515,0.540),(0.575,0.540),(0.568,0.570),(0.530,0.578),(0.518,0.560)], MOUTHD, STROKE, 2.5, mouth_kids[2])
CP([(0.522,0.542),(0.568,0.542),(0.564,0.556),(0.526,0.556)], WHITE, 0, 0.0, mouth_kids[2], closed=True)
CP([(0.638,0.518),(0.668,0.522),(0.664,0.545),(0.642,0.542)], MOUTHD, STROKE, 2.5, mouth_kids[3])
CP(mirror([(0.638,0.518),(0.668,0.522),(0.664,0.545),(0.642,0.542)]), MOUTHD, STROKE, 2.5, mouth_kids[5])
CP(mirror([(0.515,0.540),(0.575,0.540),(0.568,0.570),(0.530,0.578),(0.518,0.560)]), MOUTHD, STROKE, 2.5, mouth_kids[6])
CP(mirror([(0.522,0.542),(0.568,0.542),(0.564,0.556),(0.526,0.556)]), WHITE, 0, 0.0, mouth_kids[6], closed=True)

# ---------- bones on the Head layer ----------
J = dict(neckBase=(0.500,0.620), head=(0.500,0.545), jaw=(0.500,0.600),
         hairTop=(0.500,0.200), hairBL=(0.340,0.320), hairBR=(0.660,0.320),
         turnDial=(0.500,0.450))
BONE_SPECS = [
    ("neckBase", -1, J['neckBase'], (0.500,0.500), 0.18, dict(show=True)),
    ("head",      0, J['head'],     (0.500,0.300), 0.17, dict(show=True, smart=0)),
    ("jaw",       1, J['jaw'],      (0.500,0.655), 0.08, dict()),
    ("hairTop",   1, J['hairTop'],  (0.500,0.100), 0.12, dict(show=True)),
    ("hairBackL", 1, J['hairBL'],   (0.310,0.550), 0.10, dict()),
    ("hairBackR", 1, J['hairBR'],   (0.690,0.550), 0.10, dict()),
    ("turnDial", -1, J['turnDial'], (0.500,0.400), 0.0,  dict(smart=1, hidden=True)),
]
def _ang(a,b): return math.atan2(b[1]-a[1], b[0]-a[0])
def _dist(a,b): return math.hypot(b[0]-a[0], b[1]-a[1])
rest_oa, rest_oo, bones = {}, {}, []
for idx,(nm,parent,headW,dirW,strength,opts) in enumerate(BONE_SPECS):
    wa = _ang(headW, dirW)
    if parent < 0:
        lh = headW; ra = wa
    else:
        po, pa = rest_oo[parent], rest_oa[parent]
        dx, dy = headW[0]-po[0], headW[1]-po[1]
        c, sn = math.cos(pa), math.sin(pa)
        lh = (dx*c + dy*sn, -dx*sn + dy*c); ra = wa - pa
    rest_oo[idx] = headW; rest_oa[idx] = wa
    bones.append(dict(name=nm, parent=parent, head=lh, restAngle=ra,
                      length=_dist(headW,dirW), strength=strength,
                      smart=opts.get('smart',-1), show=opts.get('show',False),
                      hidden=opts.get('hidden',False), keys={}))
layers[head_layer]['bones'] = bones

def bkey(bi, ch, fr, v, interp=0):
    bones[bi]['keys'].setdefault(ch, []).append((fr, v, interp))

# head tilt through the turn + nod-talk at the end (front segment)
for fr, v in [(0,0.0),(30,-0.020),(60,-0.030),(85,0.0),(105,0.030),(120,0.020),
              (135,0.0),(138,0.100),(141,0.020),(144,0.110),(147,0.030),(149,0.0)]:
    bkey(1, 0, fr, v)
# hair sway lags the head
for fr in range(0, 150, 15):
    bkey(4, 0, fr, 0.035*math.sin(2*math.pi*(fr-6)/60.0))
    bkey(5, 0, fr, 0.035*math.sin(2*math.pi*(fr-6)/60.0 + 0.6))
    bkey(3, 0, fr, 0.015*math.sin(2*math.pi*fr/60.0))
# jaw pulses with the talk nod
for fr, v in [(135,0.0),(138,0.035),(141,0.005),(144,0.040),(147,0.008),(149,0.0)]:
    bkey(2, 0, fr, v)
# pupil controller: slow look-around sine
for fr in range(0, 151, 5):
    bkey(6, 0, min(fr,149), 0.06*math.sin(2*math.pi*fr/50.0))

# ---------- serialization (mirrors vector_engine.cpp serialize()) ----------
def sanitize(s):
    out = ''.join('_' if c in ';|/,' else c for c in s)
    return out or 'Untitled'
BASE = [0,0,1,0,0,1,1,0.5,0.5,0]
def layer_token(L):
    keys = L.get('keys', [])
    parts = [f"Z{sanitize(L['name'])}|1|1|{L.get('parent',-1)}|0|{L.get('color',argb(0xFF66BB6A))}"]
    for b in BASE: parts.append(fmt(b))
    parts.append(str(len(keys)))
    for (ch,fr,v,interp) in keys:
        parts.append(f"K{ch},{fr},{fmt(v)},{interp}")
    parts.append("|M0,0,0,-1")
    tok = parts[0] + "".join("|" + x for x in parts[1:])
    return tok

def path_token(p):
    seg_count = len(p['anchors']) if p['closed'] else max(0, len(p['anchors'])-1)
    fc = p.get('fill_color')
    if fc == 0 and p.get('style', -1) >= 0:
        fc = None
    if fc is None:
        fc = STYLES[p['style']][1] if p.get('style',-1) >= 0 else argb(0xFF000000)
    head = "|".join([str(1 if p['closed'] else 0),
                     str(1 if p.get('fill',0) else 0),
                     str(1 if p.get('hasOutline',True) else 0),
                     str(fc), str(p['stroke']), fmt(p['width']),
                     str(len(p['anchors'])), str(seg_count), str(p['layerId']),
                     "0", "1", str(p.get('style',-1))])
    tok = "V" + head
    for a in p['anchors']:
        tok += f"/A{fmt(a['pos'][0])},{fmt(a['pos'][1])},{fmt(a['inh'][0])},{fmt(a['inh'][1])},{fmt(a['outh'][0])},{fmt(a['outh'][1])},{a['curv']},{fmt(a['width'])},0,0,0,{a['uid']}"
    tok += "/S" + ",".join("1" for _ in range(seg_count))
    return tok

def bone_token(bi, b):
    fields = [sanitize(b['name']), str(b['parent']),
              fmt(b['head'][0]), fmt(b['head'][1]), fmt(b['restAngle']),
              fmt(b['length']), fmt(b['strength']), "0", "0", "0",
              str(b['smart']), "1", "-1", "-3.141593", "3.141593", "0", "0",
              "1" if b['hidden'] else "0", "0", "0",
              "0", "0", "-1", "1", "0", "1", "1" if b['show'] else "0"]
    tok = "|N" + ",".join(fields)
    for ch in range(4):
        for (fr,v,interp) in sorted(b['keys'].get(ch, [])):
            tok += f"|J{bi},{ch},{fr},{fmt(v)},{interp}"
    return tok

out = []
out.append(f"MANTIS2;HeadTurn360;{W};{H};{FPS};B{argb(BG)};F{NFRAMES};")
out.append(f"L{len(layers)};")
for li, L in enumerate(layers):
    tok = layer_token(L)
    if L['is_switch']:
        tok += "|W1,0"
    for bi, b in enumerate(L['bones']):
        tok += bone_token(bi, b)
    out.append(tok + ";")

# smart-bone actions: 0 = head nod -> mouth talk; 1 = pupil controller -> pupil TX
out.append("A2;")
out.append("GHeadTalk,12;")
out.append(f"U{head_layer},1,0,0,0,1;")
out.append(f"U{head_layer},1,0,12,{fmt(0.12)},1;")
for fr, val in [(0,0),(4,1),(8,0),(12,1)]:
    out.append(f"T{mouth_sw},10,{fr},{val},2;")
out.append("GPupilCtrl,20;")
out.append(f"U{head_layer},6,0,0,{fmt(-0.06)},1;")
out.append(f"U{head_layer},6,0,10,0,1;")
out.append(f"U{head_layer},6,0,20,{fmt(0.06)},1;")
for lay in (pupil_l, pupil_r):
    for fr, val in [(0,0.0),(10,0.0035),(20,0.007)]:
        out.append(f"T{lay},0,{fr},{fmt(val)},0;")

out.append("C0,0,1,0,0,0;")
out.append("V0,Front;V30,TurnRight34;V60,ProfileR;V85,Back;V105,ProfileL;V120,TurnLeft34;V135,TalkFront;")

out.append(f"O{len(STYLES)};")
for (nm,fi,st,w,hf,ho,df,ds,dw) in STYLES:
    out.append(f"o{sanitize(nm)},{fi},{st},{fmt(w)},{1 if hf else 0},{1 if ho else 0},{1 if df else 0},{1 if ds else 0},{1 if dw else 0};")

for f in range(NFRAMES):
    out.append("D40;S0;")
    out.append(f"P{len(paths)};")
    for p in paths:
        out.append(path_token(p) + ";")

text = "".join(out)
out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'head-turn-360.mvector')
open(out_path,'w').write(text)
print(f"wrote {out_path} ({len(text)} chars, {len(layers)} layers, {len(bones)} bones, {len(paths)} paths/frame)")
