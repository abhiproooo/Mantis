#!/usr/bin/env python3
"""
Builds 'human-character.mvector' — a Mantis project following RSKT's
"Design, Rig, and Animate a character in Moho - Full Tutorial" workflow:
  Styles -> Drawing tools -> Drawing the character (separate parts/layers)
  -> Basic rigging (bones) -> Parenting -> Foot controls (target bones)
  -> Link bones (angle control) -> Angle constrains -> Smart actions
  -> Face/Head/Eye controls (switch layers) -> Fly & shadow rig
  -> Bone dynamics (lagged keys) + a baked-IK crouch moment.
Human variant additions: six mouth visemes on the smart-bone action, a hat
rigidly attached to the head bone (|C1,2, 100% weight), and a talkCtrl bone
driving the head bone's position/scale control parents.
Output is the engine's own MANTIS2 serialization (see vector_engine.cpp
serialize()), written by hand here so the file can be opened directly.
"""
import math, os, struct

W, H, FPS, NFRAMES = 600, 900, 25, 50
BG = 0xFFFFFFFF
STROKE = 0xFF262626
_uid = [0]
def next_uid():
    _uid[0] += 1
    return _uid[0]

def argb(hexval):
    v = int(hexval)
    return v - 2**32 if v >= 2**31 else v

def fmt(x):
    if isinstance(x, int): return str(x)
    s = f"{x:.6f}".rstrip('0').rstrip('.')
    return s if s not in ('-0', '') else '0'

# ---------- geometry helpers ----------
def closed_smooth(pts):
    """Catmull-Rom -> Bezier anchors for a closed loop."""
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

def oval(cx, cy, rx, ry, n=14, rot=0.0):
    pts = []
    for i in range(n):
        a = 2*math.pi*i/n
        x, y = rx*math.cos(a), ry*math.sin(a)
        pts.append((cx + x*math.cos(rot)-y*math.sin(rot),
                    cy + x*math.sin(rot)+y*math.cos(rot)))
    return closed_smooth(pts)

def make_path(anchors, closed, fill, stroke, width_px, layer_id, style=-1):
    # stroke width in paper units: px / canvas width
    w = width_px / W
    p = dict(closed=closed, fill=fill, stroke=stroke, width=w,
             layerId=layer_id, style=style, anchors=[])
    for a in anchors:
        p['anchors'].append(dict(pos=a['pos'], inh=a['inh'], outh=a['outh'],
                                 curv=a['curv'], width=w, uid=next_uid()))
    return p

# ---------- styles (tutorial: Styles chapter) ----------
# name, fill, stroke, widthPaper, hasFill, hasOutline, defFill, defStroke, defWidth
STYLES = [
    ("Shirt",  argb(0xFF2E7D8A), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Skin",   argb(0xFFF2C49B), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Pants",  argb(0xFF3B3F4A), STROKE, 3.0/W, True,  True, True,  True,  False),
    ("Hair",   argb(0xFF4A3226), STROKE, 3.0/W, True,  True, True,  True,  False),
]
def style_index(name):
    return next(i for i,s in enumerate(STYLES) if s[0]==name)

# ---------- character drawing (tutorial: Drawing the character) ----------
# Layers: 0 Shadow, 1 Body(bone layer), 2 EyesSwitch, 3 EyesOpen, 4 EyesClosed,
#         5 MouthSwitch, 6 MouthClosed, 7 MouthOpen, 8 MouthO
# ---------- character drawing (human v2: layered shapes, back-to-front) ----------
# Draw order in body_paths is paint order: legs/shoes and arms first (behind),
# then neck, torso over the hip tops, head, ears, hair, nose.
body_paths = []
def B(pts, style, layer=1):
    body_paths.append(make_path(closed_smooth(pts), True, True, 0, 3.0, layer, style_index(style)))

# legs (pants), behind torso
B([(0.428,0.500),(0.497,0.500),(0.488,0.705),(0.482,0.855),(0.440,0.855),(0.433,0.705)], "Pants")
B([(0.572,0.500),(0.503,0.500),(0.512,0.705),(0.518,0.855),(0.560,0.855),(0.567,0.705)], "Pants")
# shoes, toes pointing outward
B([(0.440,0.852),(0.485,0.852),(0.488,0.878),(0.470,0.895),(0.420,0.895),(0.415,0.875)], "Hair")
B([(0.560,0.852),(0.515,0.852),(0.512,0.878),(0.530,0.895),(0.580,0.895),(0.585,0.875)], "Hair")
# arms: shirt sleeve to the elbow, skin forearm below it, mitten hand
B([(0.390,0.335),(0.345,0.365),(0.330,0.430),(0.335,0.475),(0.375,0.475),(0.380,0.410),(0.395,0.360)], "Shirt")
B([(0.340,0.470),(0.375,0.470),(0.380,0.545),(0.360,0.575),(0.335,0.560),(0.330,0.510)], "Skin")
B([(0.345,0.560),(0.375,0.560),(0.380,0.600),(0.360,0.625),(0.335,0.620),(0.330,0.585)], "Skin")
B([(0.610,0.335),(0.655,0.365),(0.670,0.430),(0.665,0.475),(0.625,0.475),(0.620,0.410),(0.605,0.360)], "Shirt")
B([(0.660,0.470),(0.625,0.470),(0.620,0.545),(0.640,0.575),(0.665,0.560),(0.670,0.510)], "Skin")
B([(0.655,0.560),(0.625,0.560),(0.620,0.600),(0.640,0.625),(0.665,0.620),(0.670,0.585)], "Skin")
# neck, then torso over the hip tops, then a collar band outline
B([(0.482,0.285),(0.518,0.285),(0.518,0.345),(0.482,0.345)], "Skin")
B([(0.395,0.330),(0.605,0.330),(0.620,0.420),(0.600,0.520),(0.560,0.555),
   (0.440,0.555),(0.400,0.520),(0.380,0.420)], "Shirt")
# head, ears, hair cap (bottom edge clear of the eyes), nose stroke
body_paths.append(make_path(oval(0.500,0.225,0.088,0.098), True,True,0,3.0,1,style_index("Skin")))
body_paths.append(make_path(oval(0.414,0.240,0.016,0.024,n=8), True,True,0,3.0,1,style_index("Skin")))
body_paths.append(make_path(oval(0.586,0.240,0.016,0.024,n=8), True,True,0,3.0,1,style_index("Skin")))
B([(0.418,0.245),(0.420,0.180),(0.445,0.135),(0.480,0.112),(0.520,0.112),
   (0.555,0.135),(0.580,0.180),(0.582,0.245),(0.560,0.215),(0.535,0.195),
   (0.500,0.188),(0.465,0.195),(0.440,0.215)], "Hair")
body_paths.append(make_path(open_smooth([(0.496,0.248),(0.504,0.262),(0.498,0.268)]),
                            False, 0, STROKE, 2.0, 1))

shadow_path = make_path(oval(0.500,0.910,0.135,0.022), True,
                        argb(0x66000000), argb(0x66000000), 0.0, 0)
shadow_path['hasOutline'] = False

eyes_open = [
    make_path(oval(0.465,0.235,0.017,0.024,n=8), True, argb(0xFFFFFFFF), STROKE, 2.0, 3),
    make_path(oval(0.465,0.238,0.008,0.011,n=8), True, argb(0xFF262626), argb(0xFF262626), 0.0, 3),
    make_path(oval(0.535,0.235,0.017,0.024,n=8), True, argb(0xFFFFFFFF), STROKE, 2.0, 3),
    make_path(oval(0.535,0.238,0.008,0.011,n=8), True, argb(0xFF262626), argb(0xFF262626), 0.0, 3),
]
for p in eyes_open: p['hasOutline'] = (p['width'] > 0)
eyes_closed = [
    make_path(open_smooth([(0.448,0.235),(0.465,0.245),(0.482,0.235)]),
              False, 0, STROKE, 2.5, 4),
    make_path(open_smooth([(0.518,0.235),(0.535,0.245),(0.552,0.235)]),
              False, 0, STROKE, 2.5, 4),
]
mouth_closed = [make_path(open_smooth([(0.478,0.278),(0.500,0.287),(0.522,0.278)]),
                          False, 0, STROKE, 2.5, 6)]
mouth_open = [make_path(oval(0.500,0.285,0.017,0.014,n=8), True, argb(0xFF7A3B2E), STROKE, 2.0, 7)]
mouth_o = [make_path(oval(0.500,0.285,0.010,0.012,n=8), True, argb(0xFF7A3B2E), STROKE, 2.0, 8)]
# Extra visemes as real children of MouthSwitch (indices 3,4,5): A wide-open,
# E tall, I side-shifted. Starter shapes -- redraw in app to taste.
mouth_A = [make_path(oval(0.500,0.285,0.019,0.016,n=8), True, argb(0xFF7A3B2E), STROKE, 2.0, 9)]
mouth_E = [make_path(oval(0.500,0.285,0.015,0.018,n=8), True, argb(0xFF7A3B2E), STROKE, 2.0, 10)]
mouth_I = [make_path(oval(0.492,0.288,0.013,0.018,n=8), True, argb(0xFF7A3B2E), STROKE, 2.0, 11)]
# Rigid prop: a cap. Its layer (12) carries |C1,2 -- 100% rigid to the head
# bone, so the brim tracks every head nod exactly, with no flexi swim.
hat_paths = [
    make_path(closed_smooth([
        (0.410,0.190),(0.425,0.130),(0.460,0.100),(0.500,0.092),(0.540,0.100),
        (0.575,0.130),(0.590,0.190)]), True,True,0,3.0,12,style_index("Hair")),
    make_path(oval(0.500,0.192,0.108,0.015,n=10), True,True,0,3.0,12,style_index("Hair")),
]

# ---------- bones (tutorial: Basic rigging / Parenting / Foot controls / Link bones) ----------
# world joints at rest
J = dict(
    pelvis=(0.500,0.500), spineTop=(0.500,0.360), neck=(0.500,0.300),
    shL=(0.385,0.350), elL=(0.355,0.465), haL=(0.355,0.565),
    shR=(0.615,0.350), elR=(0.645,0.465), haR=(0.645,0.565),
    hipL=(0.465,0.505), kneeL=(0.460,0.700), footL=(0.460,0.865),
    hipR=(0.535,0.505), kneeR=(0.540,0.700), footR=(0.540,0.865),
)
def ang(a,b): return math.atan2(b[1]-a[1], b[0]-a[0])
def dist(a,b): return math.hypot(b[0]-a[0], b[1]-a[1])

# name, parent, headWorld, dirTargetWorld, strength, opts
BONE_SPECS = [
    ("pelvis",    -1, J['pelvis'],   J['spineTop'], 0.16, dict(show=True)),
    ("spine",      0, J['spineTop'], J['neck'],     0.16, dict()),
    ("head",       1, J['neck'],     (0.500,0.215), 0.13,
     dict(show=True, smart=0, posctrl=(13,1.0), scalectrl=(13,1.0))),
    ("upperArmL",  1, J['shL'],      J['elL'],      0.11, dict()),
    ("foreArmL",   3, J['elL'],      J['haL'],      0.09, dict(link=(3,0.35), show=True)),
    ("upperArmR",  1, J['shR'],      J['elR'],      0.11, dict()),
    ("foreArmR",   5, J['elR'],      J['haR'],      0.09, dict(link=(5,0.35), show=True)),
    ("thighL",     0, J['hipL'],     J['kneeL'],    0.15, dict(limits=(-1.2,1.2))),
    ("shinL",      7, J['kneeL'],    J['footL'],    0.12, dict(link=(7,0.30), target=11, limits=(-2.4,0.6))),
    ("thighR",     0, J['hipR'],     J['kneeR'],    0.15, dict(limits=(-1.2,1.2))),
    ("shinR",      9, J['kneeR'],    J['footR'],    0.12, dict(link=(9,0.30), target=12, limits=(-2.4,0.6))),
    ("footTargetL",0, J['footL'],    (0.500,0.900), 0.0,  dict(show=True)),
    ("footTargetR",0, J['footR'],    (0.560,0.900), 0.0,  dict(show=True)),
    # Hidden control bone: its Y offset drives the head's position control and
    # its scale drives the head's scale control (the pos/scale control pair).
    ("talkCtrl",  -1, (0.500,0.500), (0.500,0.450), 0.0,  dict()),
]
# compute parent-space head/restAngle by walking rest frames
rest_world_angle = {}
rest_world_origin = {}
bones = []
for idx,(name,parent,headW,dirW,strength,opts) in enumerate(BONE_SPECS):
    wa = ang(headW, dirW)
    if parent < 0:
        local_head = headW; rest_angle = wa
        rest_world_origin[idx] = headW; rest_world_angle[idx] = wa
    else:
        po = rest_world_origin[parent]; pa = rest_world_angle[parent]
        dx, dy = headW[0]-po[0], headW[1]-po[1]
        c, s = math.cos(pa), math.sin(pa)
        local_head = (dx*c + dy*s, -dx*s + dy*c)
        rest_angle = wa - pa
        rest_world_origin[idx] = headW; rest_world_angle[idx] = wa
    bones.append(dict(name=name, parent=parent, head=local_head,
                      restAngle=rest_angle, length=dist(headW,dirW),
                      strength=strength,
                      smart=opts.get('smart',-1), target=opts.get('target',-1),
                      link=opts.get('link',(-1,1.0)), posctrl=opts.get('posctrl',(-1,1.0)),
                      scalectrl=opts.get('scalectrl',(-1,1.0)),
                      limits=opts.get('limits',(-3.14159265,3.14159265)),
                      show=opts.get('show',False), keys={}))

def bkey(bi, ch, frame, value, interp=0):
    bones[bi]['keys'].setdefault(ch, []).append((frame, value, interp))

# Walk cycle (period 24f) + head-talk ramp + crouch at 24-25 (baked IK moment)
for f in range(0, 50, 2):
    p = (f % 24) / 24.0 * 2*math.pi
    bkey(0, 2, f, -0.006*abs(math.sin(p)))                    # pelvis bob
    bkey(1, 0, f, 0.06*math.sin(p))                           # spine sway
    bkey(7, 0, f, 0.38*math.sin(p))                           # thighL
    bkey(9, 0, f, 0.38*math.sin(p+math.pi))                   # thighR
    bkey(8, 0, f, -0.40*(0.5+0.5*math.sin(p-0.9)))            # shinL (lag)
    bkey(10,0, f, -0.40*(0.5+0.5*math.sin(p+math.pi-0.9)))    # shinR
    bkey(3, 0, f, 0.30*math.sin(p+math.pi))                   # upperArmL counter
    bkey(5, 0, f, 0.30*math.sin(p))                           # upperArmR
    bkey(4, 0, f, 0.16*math.sin(p+math.pi-0.5))               # foreArmL own lag
    bkey(6, 0, f, 0.16*math.sin(p-0.5))
    # head: gentle bob + talk ramp frames 1..40 (drives smart bone)
    talk = 0.45 * max(0.0, min(1.0, (f-1)/39.0)) if f >= 1 else 0.0
    if f > 40: talk = 0.45 * max(0.0, (49-f)/9.0)
    bkey(2, 0, f, -0.05*math.sin(p) + talk)
# crouch (baked two-bone IK solved offline): frames 24-30
for f, (th, sh) in {24:(0.75,-1.15), 25:(0.8,-1.2), 26:(0.75,-1.15), 30:(0.0,0.0)}.items():
    bkey(7, 0, f, th); bkey(9, 0, f, th*0.92)
    bkey(8, 0, f, min(sh, -0.2)); bkey(10,0, f, min(sh*0.92, -0.2))
    bkey(0, 2, f, 0.035 if f < 30 else 0.0)

# talkCtrl: Y bob + scale swell across the talk ramp (pos/scale control demo)
for fr, v in [(0,0.0),(10,-0.012),(20,-0.020),(30,-0.012),(40,0.0)]:
    bkey(13, 2, fr, v)
for fr, v in [(0,1.0),(20,1.06),(40,1.0)]:
    bkey(13, 3, fr, v)

# ---------- serialization (mirrors vector_engine.cpp serialize()) ----------
def sanitize(s):
    out = ''.join('_' if c in ';|/,' else c for c in s)
    return out or 'Untitled'

BASE = [0,0,1,0,0,1,1,0.5,0.5,0]
def layer_token(L):
    keys = L.get('keys', [])  # (ch,frame,value,interp)
    parts = [f"Z{sanitize(L['name'])}|{1 if L.get('visible',True) else 0}|{fmt(L.get('opacity',1.0))}|{L.get('parent',-1)}|0|{L.get('color',0xFF66BB6A if 0xFF66BB6A<2**31 else 0xFF66BB6A-2**32)}"]
    for b in L.get('base', BASE): parts.append(fmt(b))
    parts.append(str(len(keys)))
    for (ch,fr,v,interp) in keys:
        parts.append(f"K{ch},{fr},{fmt(v)},{interp}")
    parts.append("|M0,0,0,-1")
    tok = "|".join(parts) if False else parts[0]
    # rebuild correctly: first chunk then |joined rest
    tok = parts[0] + "".join("|" + x for x in parts[1:])
    return tok

# NOTE: argb colors above 2^31 need signed conversion; layer color default below.
def sargb(v): return v - 2**32 if v >= 2**31 else v

layers = []
def add_layer(name, parent=-1, color=0xFF66BB6A, is_switch=False, base=None, keys=None, bones=None, extra=""):
    layers.append(dict(name=name, parent=parent, color=sargb(color), is_switch=is_switch,
                       base=base or list(BASE), keys=keys or [], bones=bones or [], extra=extra))
    return len(layers)-1

# shadow layer origin at its own centre so scale keys grow from the feet
shadow_base = list(BASE); shadow_base[7]=0.5; shadow_base[8]=0.910
shadow_keys = []
for f in range(0,50,6):
    p=(f%24)/24.0*2*math.pi
    shadow_keys.append((2,f,1.0-0.18*abs(math.sin(p)),0))
# Shadow follows the pelvis bone's X only (ground shadow, Fly & shadow rig);
# Body gets line boil (tutorial Line boil chapter): amp 0.004, refresh 2f.
add_layer("Shadow", -1, 0xFF9E9E9E, base=shadow_base, keys=shadow_keys, extra="|Q1,0,0,1")  # 0
body_bones = bones
add_layer("Body", -1, 0xFF66BB6A, bones=body_bones, extra="|A0.004,2")             # 1
add_layer("EyesSwitch", 1, 0xFFAB47BC, is_switch=True,
          keys=[(10,0,0,2),(10,30,1,2),(10,32,0,2)])                               # 2
add_layer("EyesOpen", 2, 0xFFAB47BC)                                               # 3
add_layer("EyesClosed", 2, 0xFFAB47BC)                                             # 4
add_layer("MouthSwitch", 1, 0xFFEF5350, is_switch=True)                            # 5
add_layer("MouthClosed", 5, 0xFFEF5350)                                            # 6
add_layer("MouthOpen", 5, 0xFFEF5350)                                              # 7
add_layer("MouthO", 5, 0xFFEF5350)                                                  # 8
add_layer("MouthA", 5, 0xFFEF5350)                                                  # 9
add_layer("MouthE", 5, 0xFFEF5350)                                                  # 10
add_layer("MouthI", 5, 0xFFEF5350)                                                  # 11
add_layer("Hat", -1, 0xFF8D6E63, extra="|C1,2")                                     # 12 rigid to head bone

def path_token(p):
    seg_count = len(p['anchors']) if p['closed'] else max(0, len(p['anchors'])-1)
    fc = p['fill']
    fill_color = fc if (isinstance(fc, int) and not isinstance(fc, bool) and (fc > 1 or fc < 0)) else (
        STYLES[p['style']][1] if p.get('style', -1) >= 0 else argb(0xFF000000))
    head = "|".join([str(1 if p['closed'] else 0),
                     str(1 if p.get('fill',0) else 0),
                     str(1 if p.get('hasOutline',True) else 0),
                     str(fill_color), str(p['stroke']), fmt(p['width']),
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
              str(b['smart']), "1", str(b['target']),
              fmt(b['limits'][0]), fmt(b['limits'][1]), "0", "0",
              "0", "0", "0",
              "0", "0", str(b['link'][0]), fmt(b['link'][1]), "0",
              "1", "1" if b['show'] else "0",
              str(b['posctrl'][0]), fmt(b['posctrl'][1]),
              str(b['scalectrl'][0]), fmt(b['scalectrl'][1])]
    tok = "|N" + ",".join(fields)
    for ch in range(4):
        for (fr,v,interp) in sorted(b['keys'].get(ch, [])):
            tok += f"|J{bi},{ch},{fr},{fmt(v)},{interp}"
    return tok

out = []
out.append(f"MANTIS2;TutorialHumanCharacter;{W};{H};{FPS};B{argb(BG)};F{NFRAMES};")
out.append(f"L{len(layers)};")
for li, L in enumerate(layers):
    tok = layer_token(L)
    if L['is_switch']:
        tok += "|W1,0"
    tok += L.get('extra', '')
    for bi, b in enumerate(L['bones']):
        tok += bone_token(bi, b)
    out.append(tok + ";")

# smart-bone action drives the mouth switch from the head bone's angle
out.append("A1;")
out.append("GHeadTalk,20;")
out.append(f"U1,2,0,0,0,1;")          # head bone angle track start
out.append(f"U1,2,0,20,{fmt(0.45)},1;")
for fr, val in [(0,0),(3,1),(6,2),(9,3),(12,4),(15,5),(18,2),(20,0)]:
    out.append(f"T5,10,{fr},{val},2;")

out.append("C0,0,1,0,0,0;")
out.append("Q2,0,1,0;Q2,49,1.15,0;")  # slow push-in (Timeline features)

# markers
out.append("V0,Start;V9,VisemeA;V24,CrouchIK;V30,Blink;")

# styles
out.append(f"O{len(STYLES)};")
for (nm,fi,st,w,hf,ho,df,ds,dw) in STYLES:
    out.append(f"o{sanitize(nm)},{fi},{st},{fmt(w)},{1 if hf else 0},{1 if ho else 0},{1 if df else 0},{1 if ds else 0},{1 if dw else 0};")

# frames: identical artwork every frame (animation lives in bones/switches)
frame_paths = [shadow_path] + body_paths + eyes_open + eyes_closed + mouth_closed + mouth_open + mouth_o + mouth_A + mouth_E + mouth_I + hat_paths
for f in range(NFRAMES):
    out.append("D40;S0;")
    out.append(f"P{len(frame_paths)};")
    for p in frame_paths:
        out.append(path_token(p) + ";")

text = "".join(out)
out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'human-character.mvector')
open(out_path,'w').write(text)
print(f"wrote {out_path} ({len(text)} chars, {len(layers)} layers, {len(bones)} bones, {len(frame_paths)} paths/frame)")
