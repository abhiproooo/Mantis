#!/usr/bin/env python3
"""Structural verifier mirroring vector_engine.cpp load()/parsePathToken()."""
import sys
data = open(sys.argv[1] if len(sys.argv) > 1 else '/tmp/opencode/tutorial-rig/tutorial-character.mvector').read()
t = data.split(';')
assert t[0] == 'MANTIS2', t[0]
name, w, h, fps = t[1], int(t[2]), int(t[3]), int(t[4])
assert t[5][0] == 'B'
frame_count = int(t[6][1:])
idx = 7
assert t[idx][0] == 'L', t[idx]
layer_count = int(t[idx][1:]); idx += 1
layers = []
errors = []
def err(m): errors.append(m)

for li in range(layer_count):
    tok = t[idx]; idx += 1
    if not tok.startswith('Z'): err(f'layer {li}: no Z token'); continue
    parts = tok[1:].split('|')
    # name|visible|opacity|parent|locked|color|base*10|keyCount = 17 fields
    if len(parts) < 17: err(f'layer {li}: only {len(parts)} header fields')
    L = dict(name=parts[0], parent=int(parts[3]), bones=0, is_switch=False)
    layers.append(L)
    for p in parts[17:]:
        if not p: continue
        c = p[0]
        if c == 'K':
            f = p[1:].split(','); assert len(f) >= 3, p
        elif c == 'W':
            L['is_switch'] = True
        elif c == 'N':
            f = p[1:].split(',')
            if len(f) not in (27, 31): err(f'layer {li} bone: {len(f)} fields not in (27,31): {p[:80]}')
            bi = len([1]) # placeholder
            L['bones'] += 1
            parent, smart, target = int(f[1]), int(f[10]), int(f[12])
            if parent >= 100 or target >= 100: err('bone index out of range')
        elif c == 'J':
            f = p[1:].split(','); assert len(f) >= 4, p
        elif c in 'MVXYEFDU…TSOGPRBIQAC':
            pass
        else:
            err(f'layer {li}: unknown token {p[:20]}')

# actions
actions = 0
if idx < len(t) and t[idx].startswith('A') and not t[idx][1:2].isalpha():
    try: actions = int(t[idx][1:])
    except: actions = 0
    idx += 1
    for ai in range(actions):
        assert t[idx][0] == 'G'; idx += 1
        while idx < len(t) and t[idx] and t[idx][0] in 'TUP':
            f = t[idx][1:].split(','); assert len(f) >= 4, t[idx]
            idx += 1

# camera
assert t[idx][0] == 'C', t[idx]
bases = t[idx][1:].split(','); assert len(bases) == 6, bases
idx += 1
cam_keys = 0
while idx < len(t) and t[idx].startswith('Q'):
    cam_keys += 1; idx += 1

# markers X/I/V loop
markers = 0
while idx < len(t) and t[idx] and t[idx][0] in 'XIV':
    if t[idx][0] == 'V': markers += 1
    idx += 1

# styles
styles = 0
if idx < len(t) and t[idx].startswith('O'):
    styles = int(t[idx][1:]); idx += 1
    for _ in range(styles):
        assert t[idx][0] == 'o', t[idx][:40]
        assert len(t[idx][1:].split(',')) == 9, t[idx]
        idx += 1

def parse_path(tok):
    assert tok[0] == 'V'
    pieces = tok[1:].split('/')
    head = pieces[0].split('|')
    assert len(head) >= 12, head
    acount, scount = int(head[6]), int(head[7])
    anchors = 0; segs = 0
    for piece in pieces[1:]:
        if piece.startswith('A'):
            f = piece[1:].split(',')
            assert len(f) >= 12, piece[:60]
            anchors += 1
        elif piece.startswith('S'):
            flags = piece[1:].split(',') if len(piece) > 1 else []
            segs = len(flags)
    assert anchors >= acount, (anchors, acount)
    assert segs == scount, (segs, scount, tok[:60])

frames = 0; total_paths = 0
for fi in range(frame_count):
    assert t[idx].startswith('D'), (fi, t[idx][:40]); idx += 1
    assert t[idx].startswith('S'); shapes = int(t[idx][1:]); idx += 1
    idx += shapes
    assert t[idx].startswith('P'); pc = int(t[idx][1:]); idx += 1
    for _ in range(pc):
        parse_path(t[idx]); idx += 1; total_paths += 1
    frames += 1

print(f"name={name} canvas={w}x{h} fps={fps} frames_declared={frame_count} parsed={frames}")
print(f"layers={layer_count} bones_total={sum(l['bones'] for l in layers)} actions={actions} cam_keys={cam_keys} markers={markers} styles={styles} paths_total={total_paths}")
for i,l in enumerate(layers):
    print(f"  [{i}] {l['name']} parent={l['parent']} bones={l['bones']} switch={l['is_switch']}")
print("ERRORS:", errors if errors else "none")
print("VERIFY:", "PASS" if not errors else "FAIL")
sys.exit(1 if errors else 0)
