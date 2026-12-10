#!/usr/bin/env python3
"""
Builds 'head-turn-360.mvector' (v2, smooth) following MoeU33's
"Head Turn 360 Degree" Parts 1+2, but with a CONTINUOUS turn: instead of
stage-switch cuts, every feature's anchors are keyed (point tracks) every
5 frames through a parametric 0-360 degree morph -- face contour blends
front -> profile -> back -> profile -> front, features slide/squash
around the head, far-side features collapse at the profile seam, blink
and talk pulses are baked into the morph, and the bone rig (head nod,
jaw, hair sway, pupil smart bone, brow smart bone) rides on top.
150 frames @25fps loop.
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

def closed_smooth(pts, hs=1.0):
    n = len(pts); out = []
    for i in range(n):
        prev = pts[i-1]; cur = pts[i]; nxt = pts[(i+1) % n]
        hx, hy = (nxt[0]-prev[0])/6.0*hs, (nxt[1]-prev[1])/6.0*hs
        out.append(dict(pos=cur, inh=(-hx,-hy), outh=(hx,hy), curv=1))
    return out

def open_smooth(pts, hs=1.0):
    n = len(pts); out = []
    for i in range(n):
        cur = pts[i]
        if i == 0:
            hx, hy = (pts[1][0]-cur[0])/3.0*hs, (pts[1][1]-cur[1])/3.0*hs
            out.append(dict(pos=cur, inh=(0,0), outh=(hx,hy), curv=0))
        elif i == n-1:
            hx, hy = (cur[0]-pts[i-1][0])/3.0*hs, (cur[1]-pts[i-1][1])/3.0*hs
            out.append(dict(pos=cur, inh=(hx,hy), outh=(0,0), curv=0))
        else:
            hx, hy = (pts[i+1][0]-pts[i-1][0])/6.0*hs, (pts[i+1][1]-pts[i-1][1])/6.0*hs
            out.append(dict(pos=cur, inh=(-hx,-hy), outh=(hx,hy), curv=1))
    return out

def oval_pts(cx, cy, rx, ry, n=16):
    return [(cx + rx*math.cos(-math.pi/2 + 2*math.pi*i/n),
             cy + ry*math.sin(-math.pi/2 + 2*math.pi*i/n)) for i in range(n)]

def mirror(pts):
    return [(1.0-x, y) for x, y in pts]

def mirror_cw(pts):
    # Mirror a clockwise-from-top contour so it stays clockwise-from-top:
    # correspondence by index is preserved through the morph.
    m = mirror(pts)
    return [m[0]] + list(reversed(m[1:]))

def make_path(anchors, closed, fill, stroke, width_px, layer_id, style=-1, fill_color=None):
    w = width_px / W
    p = dict(closed=closed, fill=fill, stroke=stroke, width=w,
             layerId=layer_id, style=style, anchors=[], fill_color=fill_color)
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

# ---------- turn math ----------
def theta_of(frame):
    f = min(frame, 135)
    return f / 135.0 * 360.0

def smooth(t):
    t = max(0.0, min(1.0, t))
    return t * t * (3.0 - 2.0 * t)

def spec_at(table, theta):
    """table: [(deg, cx, cy, sx, sy)] -> interpolated (cx, cy, sx, sy)."""
    if theta <= table[0][0]: return table[0][1:]
    for i in range(len(table) - 1):
        d0, d1 = table[i][0], table[i+1][0]
        if d0 <= theta <= d1:
            t = smooth((theta - d0) / (d1 - d0)) if d1 > d0 else 0.0
            return tuple(table[i][j] + (table[i+1][j] - table[i][j]) * t for j in range(1, 5))
    return table[-1][1:]

def blink_factor(frame):
    def dip(c):
        d = (frame - c) / 1.6
        return math.exp(-d * d)
    return max(0.45, 1.0 - 0.55 * max(dip(20), dip(130)))

def talk_factor(frame):
    if frame < 135: return 1.0
    return 1.0 + 0.55 * max(0.0, math.sin(2 * math.pi * (frame - 135) / 6.0))

KEYFRAMES = list(range(0, 150, 5)) + [149]

# feature specs: (theta_deg, cx, cy, sx, sy); front centre = theta 0 entry
SPECS = {
    "torso":   [(0,0.5,0.84,1,1),(90,0.5,0.84,0.80,1),(180,0.5,0.84,1,1),(270,0.5,0.84,0.80,1),(360,0.5,0.84,1,1)],
    "collar":  [(0,0.5,0.695,1,1),(90,0.535,0.695,0.55,1),(180,0.5,0.688,0.95,0.72),(270,0.465,0.695,0.55,1),(360,0.5,0.695,1,1)],
    "button":  [(0,0.5,0.738,1,1),(90,0.575,0.738,0.35,0.9),(180,0.5,0.738,0.01,0.01),(270,0.425,0.738,0.35,0.9),(360,0.5,0.738,1,1)],
    "neck":    [(0,0.5,0.645,1,1),(90,0.5,0.645,0.85,1),(180,0.5,0.645,1.15,1),(270,0.5,0.645,0.85,1),(360,0.5,0.645,1,1)],
    "backhair":[(0,0.5,0.40,1,1),(90,0.492,0.40,1.04,1.01),(180,0.5,0.40,1.09,1.02),(270,0.508,0.40,1.04,1.01),(360,0.5,0.40,1,1)],
    "earL":    [(0,0.295,0.440,1,1),(90,0.475,0.440,0.10,1),(180,0.278,0.440,0.85,1),(270,0.530,0.440,1,1),(360,0.295,0.440,1,1)],
    "earR":    [(0,0.705,0.440,1,1),(90,0.470,0.440,1,1),(180,0.722,0.440,0.85,1),(270,0.525,0.440,0.10,1),(360,0.705,0.440,1,1)],
    "sideL":   [(0,0.324,0.445,1,1),(45,0.335,0.445,0.8,1),(90,0.420,0.445,0.10,1),(135,0.330,0.445,0.7,1),(180,0.285,0.445,0.85,1),(225,0.340,0.445,0.7,1),(270,0.515,0.445,1,1),(315,0.345,0.445,0.85,1),(360,0.324,0.445,1,1)],
    "sideR":   [(0,0.676,0.445,1,1),(45,0.665,0.445,0.8,1),(90,0.495,0.445,1,1),(135,0.660,0.445,0.9,1),(180,0.715,0.445,0.85,1),(225,0.660,0.445,0.7,1),(270,0.600,0.445,0.02,1),(315,0.665,0.445,0.8,1),(360,0.676,0.445,1,1)],
    "eyeL":    [(0,0.415,0.395,1,1),(90,0.610,0.395,0.02,0.06),(135,0.55,0.395,0.01,0.05),(225,0.45,0.395,0.01,0.05),(270,0.415,0.395,0.8,1),(360,0.415,0.395,1,1)],
    "eyeR":    [(0,0.585,0.395,1,1),(90,0.585,0.395,0.8,1),(135,0.60,0.395,0.05,0.06),(225,0.40,0.395,0.01,0.05),(270,0.390,0.395,0.02,0.06),(360,0.585,0.395,1,1)],
    "browL":   [(0,0.415,0.332,1,1),(90,0.605,0.332,0.08,0.5),(135,0.55,0.332,0.01,0.15),(225,0.45,0.332,0.01,0.15),(270,0.415,0.332,0.85,1),(360,0.415,0.332,1,1)],
    "browR":   [(0,0.585,0.332,1,1),(90,0.585,0.332,0.85,1),(135,0.60,0.332,0.05,0.15),(225,0.40,0.332,0.01,0.15),(270,0.395,0.332,0.08,0.5),(360,0.585,0.332,1,1)],
    "blushL":  [(0,0.372,0.472,1,1),(90,0.600,0.472,0.08,0.5),(135,0.55,0.472,0.01,0.4),(225,0.45,0.472,0.01,0.4),(270,0.400,0.472,0.75,0.9),(360,0.372,0.472,1,1)],
    "blushR":  [(0,0.628,0.472,1,1),(90,0.585,0.472,0.75,0.9),(135,0.60,0.472,0.05,0.4),(225,0.40,0.472,0.01,0.4),(270,0.400,0.472,0.08,0.5),(360,0.628,0.472,1,1)],
    "mouth":   [(0,0.5,0.555,1,1),(90,0.652,0.535,0.38,0.85),(135,0.56,0.545,0.06,0.1),(225,0.44,0.545,0.06,0.1),(270,0.348,0.535,0.38,0.85),(360,0.5,0.555,1,1)],
}
SPECS["pupilL"] = SPECS["eyeL"]
SPECS["pupilR"] = SPECS["eyeR"]

# face contour sets (20 anchors, clockwise from top)
def back_contour():
    # At the back the face has turned away: the skin contour shrinks to the
    # nape at the bottom centre (mostly tucked under the back hair), so the
    # profile->back morph reads as the face rotating behind the hair.
    return oval_pts(0.5, 0.695, 0.070, 0.040, 20)

F0 = oval_pts(0.5, 0.400, 0.205, 0.235, 20)
F90 = [(0.530,0.172),(0.575,0.200),(0.615,0.245),(0.642,0.305),(0.655,0.365),
       (0.672,0.420),(0.695,0.452),(0.662,0.478),(0.668,0.508),(0.655,0.538),
       (0.642,0.578),(0.605,0.622),(0.552,0.652),(0.492,0.660),(0.445,0.655),
       (0.418,0.600),(0.405,0.500),(0.405,0.380),(0.420,0.255),(0.465,0.195)]
F180 = back_contour()
F270 = mirror_cw(F90)
def face_at(theta):
    stops = [(0, F0), (90, F90), (180, F180), (270, F270), (360, F0)]
    if theta <= 0: return F0
    for i in range(4):
        d0, s0 = stops[i]; d1, s1 = stops[i+1]
        if d0 <= theta <= d1:
            t = smooth((theta - d0) / (d1 - d0))
            return [(a[0] + (b[0]-a[0])*t, a[1] + (b[1]-a[1])*t) for a, b in zip(s0, s1)]
    return F0

NOSE_STOPS = [
    (0,   [(0.492,0.435),(0.508,0.465),(0.500,0.480)]),
    (90,  [(0.655,0.400),(0.688,0.450),(0.658,0.475)]),
    (180, [(0.500,0.455),(0.500,0.455),(0.500,0.455)]),
    (270, [(0.345,0.400),(0.312,0.450),(0.342,0.475)]),
    (360, [(0.492,0.435),(0.508,0.465),(0.500,0.480)]),
]
def nose_at(theta):
    if theta <= 0: return NOSE_STOPS[0][1]
    for i in range(4):
        d0, s0 = NOSE_STOPS[i]; d1, s1 = NOSE_STOPS[i+1]
        if d0 <= theta <= d1:
            t = smooth((theta - d0) / (d1 - d0))
            return [(a[0] + (b[0]-a[0])*t, a[1] + (b[1]-a[1])*t) for a, b in zip(s0, s1)]
    return NOSE_STOPS[0][1]

# ---------- layers ----------
layers = []
def add_layer(name, parent=-1, color=0xFF66BB6A, is_switch=False, keys=None, bones=None):
    layers.append(dict(name=name, parent=parent, color=argb(color), is_switch=is_switch,
                       keys=keys or [], bones=bones or []))
    return len(layers) - 1

torso_l = add_layer("Torso", -1, 0xFFFFF7EA)
collar_l = add_layer("Collar", -1, 0xFF33475B)
button_l = add_layer("Button", -1, 0xFFF5A300)
neck_l = add_layer("Neck", -1, 0xFFFBD3B8)
head_layer = add_layer("Head", -1, 0xFF66BB6A)
back_hair = add_layer("BackHair", head_layer, 0xFFE85A24)
face_l = add_layer("Face", head_layer, 0xFFFBD3B8)
hair_top = add_layer("HairTop", head_layer, 0xFFE85A24)
ear_l = add_layer("EarL", head_layer, 0xFFFBD3B8)
ear_r = add_layer("EarR", head_layer, 0xFFFBD3B8)
side_l = add_layer("SideburnL", head_layer, 0xFFE85A24)
side_r = add_layer("SideburnR", head_layer, 0xFFE85A24)
eye_l = add_layer("EyeL", head_layer, 0xFFFFFFFF)
pupil_l = add_layer("PupilL", head_layer, 0xFF2E8B6B)
eye_r = add_layer("EyeR", head_layer, 0xFFFFFFFF)
pupil_r = add_layer("PupilR", head_layer, 0xFF2E8B6B)
brow_l = add_layer("BrowL", head_layer, 0xFF6B3A26)
brow_r = add_layer("BrowR", head_layer, 0xFF6B3A26)
blush_l = add_layer("BlushL", head_layer, 0xFFF6A08D)
blush_r = add_layer("BlushR", head_layer, 0xFFF6A08D)
nose_l = add_layer("Nose", head_layer, 0xFFFBD3B8)
mouth_l = add_layer("Mouth", head_layer, 0xFFEF5350)

# ---------- drawing (front rest positions; morph keys move them) ----------
paths = []
morphs = []  # (path, spec_name) transform-morphs; face/nose handled specially
def CP(pts, fillc, stroke, wpx, layer, style=-1, closed=True, hs=1.0, spec=None):
    p = make_path(closed_smooth(pts, hs), closed, True, stroke, wpx, layer, style, fill_color=fillc)
    paths.append(p)
    if spec: morphs.append((p, spec))
    return p
def OP(pts, stroke, wpx, layer, hs=1.0, spec=None):
    p = make_path(open_smooth(pts, hs), False, 0, stroke, wpx, layer, spec=spec) if False else \
        make_path(open_smooth(pts, hs), False, 0, stroke, wpx, layer)
    paths.append(p)
    if spec: morphs.append((p, spec))
    return p
def OV(cx, cy, rx, ry, fillc, stroke, wpx, layer, n=14, style=-1, hs=1.0, spec=None):
    p = make_path(closed_smooth(oval_pts(cx, cy, rx, ry, n), hs), True, True, stroke, wpx, layer, style, fill_color=fillc)
    paths.append(p)
    if spec: morphs.append((p, spec))
    return p

# torso / collar / button / neck
CP([(0.310,0.695),(0.400,0.672),(0.600,0.672),(0.690,0.695),(0.715,0.850),(0.700,1.000),
    (0.300,1.000),(0.285,0.850)], 0, STROKE, 3.0, torso_l, CREAM, hs=0.6, spec="torso")
CP([(0.435,0.665),(0.565,0.665),(0.575,0.705),(0.535,0.725),(0.500,0.728),
    (0.465,0.725),(0.425,0.705)], 0, STROKE, 3.0, collar_l, NAVY, hs=0.6, spec="collar")
OV(0.500, 0.738, 0.017, 0.017, 0, STROKE, 2.0, button_l, n=10, style=GOLD, hs=0.6, spec="button")
CP([(0.468,0.590),(0.532,0.590),(0.532,0.700),(0.468,0.700)], 0, STROKE, 3.0, neck_l, SKIN, hs=0.5, spec="neck")

# back hair bob (transform morph)
CP([(0.258,0.660),(0.270,0.200),(0.330,0.120),(0.410,0.100),(0.500,0.094),(0.590,0.100),
    (0.670,0.120),(0.730,0.200),(0.742,0.420),(0.738,0.600),(0.720,0.665),(0.685,0.690),
    (0.650,0.665),(0.615,0.692),(0.580,0.668),(0.545,0.692),(0.510,0.668),(0.475,0.692),
    (0.440,0.668),(0.405,0.692),(0.370,0.665),(0.335,0.690),(0.300,0.665)],
   0, STROKE, 3.0, back_hair, HAIR, hs=0.6, spec="backhair")

# face (contour morph, handled specially below)
face_path = make_path(closed_smooth(F0, 0.55), True, True, STROKE, 3.0, face_l, SKIN)
paths.append(face_path)

# hair top: one contour morphing front(bangs) -> profile -> back(dome) -> profile
H0 = [(0.500,0.092),(0.595,0.098),(0.680,0.120),(0.738,0.200),(0.732,0.340),
      (0.700,0.322),(0.660,0.315),(0.640,0.355),(0.600,0.310),(0.500,0.305),
      (0.400,0.310),(0.363,0.355),(0.340,0.315),(0.268,0.340),(0.262,0.200),
      (0.285,0.270),(0.320,0.120),(0.405,0.098),(0.455,0.093),(0.500,0.092)]
H90 = [(0.520,0.118),(0.580,0.140),(0.630,0.190),(0.655,0.260),(0.652,0.340),
       (0.640,0.300),(0.580,0.285),(0.520,0.300),(0.470,0.340),(0.455,0.420),
       (0.460,0.520),(0.465,0.600),(0.480,0.655),(0.420,0.660),(0.385,0.600),
       (0.370,0.480),(0.375,0.320),(0.390,0.220),(0.430,0.150),(0.475,0.122)]
H180 = [(0.500,0.092),(0.595,0.098),(0.680,0.120),(0.738,0.200),(0.732,0.340),
        (0.695,0.322),(0.650,0.305),(0.600,0.292),(0.550,0.280),(0.500,0.272),
        (0.450,0.280),(0.400,0.292),(0.350,0.305),(0.305,0.322),(0.268,0.340),
        (0.262,0.200),(0.285,0.270),(0.320,0.120),(0.405,0.098),(0.455,0.093)]
H270 = mirror_cw(H90)
assert len(H0) == 20 and len(H90) == 20 and len(H180) == 20 and len(H270) == 20
HAIR_STOPS = [(0, H0), (90, H90), (180, H180), (270, H270), (360, H0)]
def hair_at(theta):
    if theta <= 0: return H0
    for i in range(4):
        d0, s0 = HAIR_STOPS[i]; d1, s1 = HAIR_STOPS[i+1]
        if d0 <= theta <= d1:
            t = smooth((theta - d0) / (d1 - d0))
            return [(a[0] + (b[0]-a[0])*t, a[1] + (b[1]-a[1])*t) for a, b in zip(s0, s1)]
    return H0
hair_path = make_path(closed_smooth(H0, 0.55), True, True, STROKE, 3.0, hair_top, HAIR)
paths.append(hair_path)

# ears + sideburns (front positions)
for lay, cx, specname, inner_dx in [(ear_l, 0.295, "earL", 0.005), (ear_r, 0.705, "earR", -0.005)]:
    OV(cx, 0.440, 0.027, 0.044, 0, STROKE, 3.0, lay, n=10, style=SKIN, hs=0.4, spec=specname)
    OV(cx + inner_dx, 0.442, 0.013, 0.024, EARIN, 0, 0.0, lay, n=8, hs=0.4, spec=specname)
CP([(0.318,0.300),(0.335,0.300),(0.338,0.480),(0.330,0.580),(0.318,0.590),(0.310,0.480)],
   0, STROKE, 3.0, side_l, HAIR, hs=0.5, spec="sideL")
CP(mirror([(0.318,0.300),(0.335,0.300),(0.338,0.480),(0.330,0.580),(0.318,0.590),(0.310,0.480)]),
   0, STROKE, 3.0, side_r, HAIR, hs=0.5, spec="sideR")

# eyes / pupils / brows / blush (front positions)
OV(0.415, 0.395, 0.062, 0.045, WHITE, STROKE, 2.5, eye_l, n=10, hs=0.35, spec="eyeL")
OV(0.585, 0.395, 0.062, 0.045, WHITE, STROKE, 2.5, eye_r, n=10, hs=0.35, spec="eyeR")
for lay, cx, specname in [(pupil_l, 0.415, "pupilL"), (pupil_r, 0.585, "pupilR")]:
    OV(cx, 0.397, 0.027, 0.027, IRIS, 0, 0.0, lay, n=10, hs=0.4, spec=specname)
    OV(cx, 0.397, 0.015, 0.015, PUPIL, 0, 0.0, lay, n=8, hs=0.4, spec=specname)
    OV(cx - 0.008, 0.388, 0.006, 0.006, WHITE, 0, 0.0, lay, n=6, hs=0.4, spec=specname)
OP([(0.360,0.340),(0.415,0.325),(0.470,0.338)], BROWN, 7.0, brow_l, hs=0.5, spec="browL")
OP([(0.640,0.340),(0.585,0.325),(0.530,0.338)], BROWN, 7.0, brow_r, hs=0.5, spec="browR")
OV(0.372, 0.472, 0.040, 0.019, BLUSH, 0, 0.0, blush_l, n=10, hs=0.4, spec="blushL")
OV(0.628, 0.472, 0.040, 0.019, BLUSH, 0, 0.0, blush_r, n=10, hs=0.4, spec="blushR")

# nose (contour morph, 3 anchors)
nose_path = make_path(open_smooth(NOSE_STOPS[0][1], 0.5), False, 0, STROKE, 3.0, nose_l)
paths.append(nose_path)

# mouth (open smile at front; morph transform + talk pulse)
CP([(0.460,0.540),(0.540,0.540),(0.530,0.575),(0.500,0.588),(0.470,0.575)], MOUTHD, STROKE, 2.5, mouth_l, hs=0.5, spec="mouth")
CP([(0.468,0.542),(0.532,0.542),(0.528,0.558),(0.472,0.558)], WHITE, 0, 0.0, mouth_l, hs=0.4, spec="mouth")
CP([(0.478,0.568),(0.522,0.568),(0.515,0.582),(0.485,0.582)], TONGUE, 0, 0.0, mouth_l, hs=0.4, spec="mouth")

# ---------- point-track morph keys ----------
point_keys = {}  # (layer_id, uid) -> list of (ch, frame, val)
def add_pk(layer, uid, ch, frame, val):
    point_keys.setdefault((layer, uid), []).append((ch, frame, val))

for (p, specname) in morphs:
    table = SPECS[specname]
    fcx, fcy = table[0][1], table[0][2]
    is_eye = specname in ("eyeL", "eyeR", "pupilL", "pupilR")
    for a in p['anchors']:
        x0, y0 = a['pos']
        for fr in KEYFRAMES:
            th = theta_of(fr)
            cx, cy, sx, sy = spec_at(table, th)
            if is_eye: sy *= blink_factor(fr)
            if specname == "mouth": sy *= talk_factor(fr)
            add_pk(p['layerId'], a['uid'], 0, fr, cx + (x0 - fcx) * sx)
            add_pk(p['layerId'], a['uid'], 1, fr, cy + (y0 - fcy) * sy)

# face contour morph
for ai, a in enumerate(face_path['anchors']):
    for fr in KEYFRAMES:
        th = theta_of(fr)
        fx, fy = face_at(th)[ai]
        add_pk(face_l, a['uid'], 0, fr, fx)
        add_pk(face_l, a['uid'], 1, fr, fy)

# hair contour morph
for ai, a in enumerate(hair_path['anchors']):
    for fr in KEYFRAMES:
        th = theta_of(fr)
        hx, hy = hair_at(th)[ai]
        add_pk(hair_top, a['uid'], 0, fr, hx)
        add_pk(hair_top, a['uid'], 1, fr, hy)

# nose morph
for ai, a in enumerate(nose_path['anchors']):
    for fr in KEYFRAMES:
        th = theta_of(fr)
        nx, ny = nose_at(th)[ai]
        add_pk(nose_l, a['uid'], 0, fr, nx)
        add_pk(nose_l, a['uid'], 1, fr, ny)

# ---------- bones ----------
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

# head tilt follows the turn, plus nod-talk pulses at the end
for fr in range(0, 151, 15):
    th = math.radians(theta_of(min(fr, 149)))
    bkey(1, 0, min(fr, 149), -0.045 * math.sin(th))
for fr, v in [(138,0.100),(141,0.020),(144,0.110),(147,0.030),(149,0.0)]:
    bkey(1, 0, fr, v)
for fr in range(0, 150, 15):
    bkey(4, 0, fr, 0.035*math.sin(2*math.pi*(fr-6)/60.0))
    bkey(5, 0, fr, 0.035*math.sin(2*math.pi*(fr-6)/60.0 + 0.6))
    bkey(3, 0, fr, 0.015*math.sin(2*math.pi*fr/60.0))
for fr, v in [(135,0.0),(138,0.035),(141,0.005),(144,0.040),(147,0.008),(149,0.0)]:
    bkey(2, 0, fr, v)
for fr in range(0, 151, 5):
    bkey(6, 0, min(fr,149), 0.06*math.sin(2*math.pi*fr/50.0))

# ---------- serialization ----------
def sanitize(s):
    out = ''.join('_' if c in ';|/,' else c for c in s)
    return out or 'Untitled'
BASE = [0,0,1,0,0,1,1,0.5,0.5,0]

def layer_token(L):
    keys = L.get('keys', [])
    parts = [f"Z{sanitize(L['name'])}|1|1|{L.get('parent',-1)}|0|{L.get('color', argb(0xFF66BB6A))}"]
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
        fc = STYLES[p['style']][1] if p.get('style', -1) >= 0 else argb(0xFF000000)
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
              "0", "0", "-1", "1", "0", "1", "1" if b['show'] else "0",
              "-1", "1", "-1", "1"]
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
    # point-track morph keys for this layer, grouped by uid/channel
    by_uid = {}
    for (lay, uid), ks in point_keys.items():
        if lay == li:
            by_uid.setdefault(uid, []).extend(ks)
    for uid in sorted(by_uid):
        for (ch, fr, v) in sorted(by_uid[uid], key=lambda t: (t[0], t[1])):
            tok += f"|R{uid},{ch},{fr},{fmt(v)},0"
    for bi, b in enumerate(L['bones']):
        tok += bone_token(bi, b)
    out.append(tok + ";")

# smart actions: 0 = head nod -> brow raise; 1 = pupil controller -> pupil TX
out.append("A2;")
out.append("GHeadTalk,12;")
out.append(f"U{head_layer},1,0,0,0,1;")
out.append(f"U{head_layer},1,0,12,{fmt(0.12)},1;")
for lay in (brow_l, brow_r):
    out.append(f"T{lay},1,0,0,0;")
    out.append(f"T{lay},1,12,{fmt(-0.006)},0;")
out.append("GPupilCtrl,20;")
out.append(f"U{head_layer},6,0,0,{fmt(-0.06)},1;")
out.append(f"U{head_layer},6,0,10,0,1;")
out.append(f"U{head_layer},6,0,20,{fmt(0.06)},1;")
for lay in (pupil_l, pupil_r):
    for fr, val in [(0,0.0),(10,0.0035),(20,0.007)]:
        out.append(f"T{lay},0,{fr},{fmt(val)},0;")

out.append("C0,0,1,0,0,0;")
out.append("V0,Front;V37,ProfileR;V75,Back;V112,ProfileL;V135,TalkFront;")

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
print(f"wrote {out_path} ({len(text)} chars, {len(layers)} layers, {len(bones)} bones, {len(paths)} paths/frame, {sum(len(v) for v in point_keys.values())} point keys)")
