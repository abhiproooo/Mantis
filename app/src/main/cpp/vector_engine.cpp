#include "svg_import.h"

#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <functional>
#include <cstdio>
#include <charconv>
#include <cstdlib>
#include <map>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace {

struct Pt { float x; float y; };
struct V2 { float x = 0.0f; float y = 0.0f; };

struct Anchor {
    V2 pos;
    V2 inHandle;    // relative to pos; points backward along the curve
    V2 outHandle;   // relative to pos; points forward along the curve
    int curvature = 0; // 0 = peak/sharp, 1 = smooth
    float width = 0.0f; // 0 = inherit the path's stroke width
    bool selected = false;
    bool hidden = false; // LK_SelectPoints fHidden / Shy group
    int color = 0;       // point.fColor override; 0 = inherit path stroke
    // Stable identity across duplicated frames, so point animation tracks can
    // follow the same point through the whole document.
    int uid = 0;
    // Lattice-mask weight (Blender vertex group on the GP object): 1 = fully
    // warped by the layer lattice, 0 = untouched (facial features on a head
    // lattice that only moves the outline).
    float mask = 1.0f;
};

struct Segment {
    bool on = true; // setSegmentOn(segID, false) hides an edge
};

struct Path {
    std::vector<Anchor> anchors;
    std::vector<Segment> segments;
    bool closed = false;
    bool hasFill = false;
    bool hasOutline = true;
    int fillColor = 0xFF000000;
    int strokeColor = 0xFF000000;
    float strokeWidth = 0.002f;
    bool selected = false;
    int layerId = 0;
    // Stroke exposure along the path, 0..1 from its start to its end.
    float exposureStart = 0.0f;
    float exposureEnd = 1.0f;
    // Named style this shape follows, or -1 for its own colours. A styled
    // shape takes fill, stroke, width and visibility from the style, so one
    // edit restyles every shape using it (Moho's Styles panel).
    int style = -1;
};

struct Shape {
    int type = 0;              // 0 stroke, 1 line, 2 rect, 3 ellipse, 4 text, 5 fill
    int color = 0xFF000000;
    float width = 0.005f;
    bool fill = false;
    std::vector<Pt> pts;
    std::string text;
    float size = 0.07f;
    int layerId = 0;
};

// Animatable layer channels. A channel with no keys is static and reports its
// base value; keys interpolate the same three ways Moho does (smooth default,
// step for visibility).
enum Channel {
    CH_TX = 0, CH_TY, CH_SCALE, CH_ROT, CH_SHEAR,
    CH_OPACITY, CH_VISIBLE, CH_ORIGIN_X, CH_ORIGIN_Y, CH_Z, CH_COUNT
};

// The switch index and the active bone set ride the same key machinery as the
// transform channels but live in their own lists, so the layer format keeps
// exactly CH_COUNT transform bases.
const int CH_SWITCH = CH_COUNT;
const int CH_BONE_SET = CH_COUNT + 1;
// Non-uniform scale channels (squash): the turn-around toolkit. Keying
// scaleX 1 -> 0.15 while sliding a layer/bone turns a front view into a
// profile smoothly (Moho's "scale the bones" eye trick from the
// Head Turn 360 tutorial), instead of teleporting between drawings.
const int CH_SCALE_X = CH_BONE_SET + 1;
const int CH_SCALE_Y = CH_BONE_SET + 2;

// How a key eases into the next one. Moho's default is smooth; hold keeps the
// value until the next key (used by visibility), linear is a straight ramp.
enum KeyInterp { INTERP_SMOOTH = 0, INTERP_LINEAR, INTERP_HOLD };

struct Key {
    int frame = 0;
    float value = 0.0f;
    int interp = INTERP_SMOOTH;
};

// One anchor's animatable position (x and y), shared by every frame copy of
// that anchor because they all carry the same uid.
struct PointTrack {
    int anchorUid = 0;
    // Manual weights: bone index -> weight. Empty keeps the automatic
    // distance weights. Shared by every frame copy because it lives with the
    // uid, not with the anchor.
    std::vector<std::pair<int, float>> bindings;
    // 0 x, 1 y, 2 stroke width (Moho animates point width as well).
    std::vector<Key> keys[3];
};

// Blender-style Action constraint on a bone: a driver channel value is
// mapped through [rangeMin, rangeMax] onto an action frame range, and the
// action's bone channels are blended into the pose. Several can stack on
// one bone (e.g. X location drives the horizontal head turn while Y location
// drives the vertical one), which is exactly the head-turn rig method.
struct BoneActionConstraint {
    int action = -1;
    int channel = 0; // driver channel on this bone: 0 angle, 1 x, 2 y, 3 scale, 4 scaleX, 5 scaleY
    float rangeMin = 0.0f, rangeMax = 1.0f;
    int frameStart = 0, frameEnd = 40; // action frame range (stored action frames)
    float influence = 1.0f;
};

// One bone of a layer's skeleton. Bones nest: a child's head and rest angle
// are expressed in its parent bone's space, so moving a parent carries the
// whole chain. The animated angle is the main driver (smart bones read it).
struct Bone {
    std::string name = "Bone";
    int parent = -1;
    V2 head;              // rest head, in parent bone space (layer space for roots)
    float restAngle = 0;  // rest direction, in parent bone space
    float length = 0.2f;  // paper units
    float strength = 0.2f; // influence radius for automatic binding
    float baseAngle = 0;
    float baseX = 0;
    float baseY = 0;
    float baseScale = 1.0f;
    // 0 angle, 1 x offset, 2 y offset, 3 scale (squash/stretch)
    std::vector<Key> keys[6];  // 0 angle, 1 x, 2 y, 3 scale, 4 scaleX, 5 scaleY
    // Action driven by this bone's angle (Moho smart bone); -1 is off.
    int smartAction = -1;
    // Constraints: the animated angle is clamped to these limits, a target
    // bone aims this one at its head, and a locked bone refuses edits.
    float minAngle = -3.14159265f;
    float maxAngle = 3.14159265f;
    // Moho stores constraint enablement separately from the limits; with it
    // off the bone rotates freely. Default on preserves existing behaviour.
    bool constraints = true;
    // Show this bone's name in the overlay (Moho bone_label_showing); the
    // selected bone is always labelled.
    bool showLabel = false;
    int targetBone = -1;
    bool locked = false;
    // Vitruvian set: only the bones of the active set deform the artwork,
    // which is how one bone layer holds alternative rigs (front/side head).
    int set = 0;
    // Display only, as in Moho: a hidden bone still deforms but is not drawn;
    // a shy bone is also skipped by picking. Colour 0 keeps the default.
    bool hidden = false;
    bool shy = false;
    int color = 0;
    // Rig-depth behaviour, as in Moho's bone data: a bone may be skipped by
    // IK, keep its world angle when parents rotate, or follow another bone's
    // angle (the joint-helper pattern ae_create_joint_helper.lua builds).
    bool ignoredByIk = false;
    bool fixedAngle = false;
    int angleControlParent = -1;
    float angleControlScale = 1.0f;
    int angleControlDelay = 0;
    // Position/scale control parents (the ae_utilities.lua TODO pair, defined
    // here by analogy with angle control): this bone's local X/Y offset gains
    // the control bone's X/Y channel change since frame 0, scaled, and its
    // basis scale is multiplied by 1 + the control bone's scale change since
    // frame 0, scaled. angleControlDelay samples all three controls.
    int posControlParent = -1;
    float posControlScale = 1.0f;
    int scaleControlParent = -1;
    float scaleControlScale = 1.0f;
    float baseScaleX = 1.0f;  // bone-local X squash (turn-around tool)
    float baseScaleY = 1.0f;  // bone-local Y squash
    // Bendy bone: 1 = rigid segment (default). With more segments the bone
    // deforms along a curve from its head toward its child's head (or a
    // straight eased line when it has no child), like Blender's bbone.
    int segments = 1;
    float easeIn = 1.0f, easeOut = 1.0f;
    float scaleInX = 1.0f, scaleInY = 1.0f;
    float scaleOutX = 1.0f, scaleOutY = 1.0f;
    // Blender-style Action constraints (driver channel -> action frame).
    std::vector<BoneActionConstraint> actionCons;
};

// One lattice deformer (Blender's Lattice object + Lattice modifier):
// a cols x rows grid covering part of the layer. Each grid point follows
// weighted bones (its vertex-group bindings); a point of the artwork is
// warped by bilinear/B-spline sampling of the deformed grid.
struct Lattice {
    int cols = 0, rows = 0;
    float x0 = 0.0f, y0 = 0.0f, x1 = 1.0f, y1 = 1.0f;
    int interp = 0;  // 0 linear (tutorial), 1 cubic B-spline (Blender default)
    int outside = 0; // 0 clamp to the edge, 1 leave outside points alone
    // Optional per-point rest positions (manual grid shape); empty = uniform.
    std::vector<V2> rest;
    // Per grid point weighted bone bindings (vertex groups with strength).
    std::vector<std::vector<std::pair<int, float>>> bindings;
    bool active() const { return cols >= 2 && rows >= 2; }
    int count() const { return cols * rows; }
};

// A drawing layer. parent is reserved for Moho-style groups (eye under head).
struct Layer {
    std::string name = "Layer";
    bool visible = true;
    bool locked = false;
    float opacity = 1.0f;
    int parent = -1;
    int color = 0xFF66BB6A;
    // Base (rest) value per channel; keys override it once a channel is keyed.
    float base[CH_COUNT] = {0.0f, 0.0f, 1.0f, 0.0f, 0.0f,
                            1.0f, 1.0f, 0.5f, 0.5f, 0.0f};
    std::vector<Key> keys[CH_COUNT];
    // Group masking, following Moho's model: layers inside a group can act as
    // masks (add or subtract alpha) and the group chooses its base alpha.
    int maskMode = 0;        // 0 not a mask, 1 add, 2 subtract
    bool maskInvisible = false; // use as mask only, never draw it
    bool maskExpand = false;    // grow the mask by one pixel
    int maskBase = -1;          // -1 no masking, 0 reveal all, 1 hide all
    // Switch layer (Moho LT_SWITCH): its children are alternative shapes and
    // the switch channel picks which one is visible. Used for mouths, hands.
    bool isSwitch = false;
    int switchBase = 0;
    std::vector<Key> switchKeys;
    // Skeleton. A layer with bones deforms its own artwork and every
    // descendant's, like a Moho bone layer.
    std::vector<Bone> bones;
    // Animated point channels, keyed by the anchor's stable uid.
    std::vector<PointTrack> pointTracks;
    // Lattice deformer applied after bone skinning (empty = none).
    Lattice lattice;
    // Active Vitruvian bone set (a pseudo channel, like the switch index).
    int boneSetBase = 0;
    std::vector<Key> boneSetKeys;
    std::vector<Key> scaleXKeys;
    std::vector<Key> scaleYKeys;
    float scaleXBase = 1.0f;
    float scaleYBase = 1.0f;
    // Mirrors around the layer origin, like Moho's Flip Layer.
    bool flipH = false;
    bool flipV = false;
    // Soft-focus radius in paper units (0 = off).
    float blur = 0.0f;
    // Trailing motion smear: how many previous frames to ghost (0 = off).
    int smearFrames = 0;
    // Depth-of-field immunity: this layer stays sharp when document DOF is on.
    bool dofImmune = false;
    // Frame-by-frame drawing (Moho's switch-layer flag): a newly added frame
    // starts blank on this layer instead of holding the previous drawing.
    bool frameByFrame = false;
    // Particle emitter (Moho's particle layer). Particles are a pure
    // function of frame time — spawn k at k/rate seconds, ballistic flight,
    // deterministic per-particle jitter from the seed — so playback,
    // onion skin and export all agree without any simulation state.
    bool isParticle = false;
    float pRate = 20.0f;       // particles per second
    float pLifetime = 2.0f;    // seconds alive
    float pSpeed = 0.2f;       // paper units per second
    float pAngle = -1.5707963f; // emission direction, radians (up)
    float pSpread = 0.6f;      // radians of cone spread
    float pGravity = 0.2f;     // paper units / s^2, +y (down)
    float pSize = 0.01f;       // radius in paper units
    int pColor = 0xFF424242;
    int pSeed = 1234567;
    // Layer blend mode, as in Moho: 0 normal, 1 multiply, 2 screen, 3 add,
    // 4 overlay, 5 darken, 6 lighten, 7 difference, 8 exclusion, 9 color dodge,
    // 10 color burn, 11 hard light, 12 soft light.
    int blend = 0;
    // Depth/distance sorting of this layer's children (Moho group settings):
    // siblings are drawn far-to-near by their total Z instead of by stack
    // order, permuted only within the slots the siblings already occupy.
    bool depthSort = false;
    bool distanceSort = false;
    // Layer outline effect (Moho layer_outline): a solid silhouette of the
    // layer expanded by this many paper units, drawn beneath the art.
    float outlineWidth = 0.0f;
    int outlineColor = 0xFF000000;
    // Bitmap/image layer: holds an imported picture. Vector drawing tools
    // refuse to draw into it (Moho keeps the picture on its own layer).
    bool isImage = false;
    // Follow-curve constraint: this layer's pivot rides a point at
    // parameter u along the first path of another layer, optionally
    // aligning its X axis with the curve tangent.
    int followLayer = -1;
    float followU = 0.5f;
    bool followRotate = false;
    // Follow-bone constraint: pin this layer's pivot to a bone's posed head
    // on another layer (Moho's fly/shadow rigs). Mutually exclusive with
    // followLayer; setting one clears the other.
    int followBoneLayer = -1;
    int followBone = -1;
    // Axis locks for follow constraints: a ground shadow follows its
    // character's X/Y motion but keeps its own other axis.
    bool followLockX = false;
    bool followLockY = false;
    // Line boil (Moho noisy lines): deterministic per-anchor jitter of
    // noiseAmp paper units, refreshed every noiseInterval frames.
    float noiseAmp = 0.0f;
    int noiseInterval = 1;
    // Rigid bone attachment (Moho's rigid layer-to-bone parenting): every
    // anchor of this layer is deformed 100% by one bone on another layer --
    // the bone's pose/rest delta, no distance falloff and no blending, so
    // props and hats track their bone exactly. Mutually exclusive with the
    // follow constraints; setting one clears the other.
    int rigidBoneLayer = -1;
    int rigidBone = -1;
    // Layer shading (Moho layer_shading): an inner shadow along [angle],
    // inset by [offset], softened by [blur]. Offset 0 disables it.
    float shadingAngle = 5.497787f;
    float shadingOffset = 0.0f;
    float shadingBlur = 0.066667f;
    int shadingColor = 0xFF000000;
    // Drop shadow in paper units; opacity 0 turns it off.
    float shadowX = 0.0f;
    float shadowY = 0.0f;
    float shadowOpacity = 0.0f;
};

struct Frame {
    std::vector<Shape> shapes; // legacy raster/frame shapes, kept for old projects
    std::vector<Path> paths;   // vector paths
    long durationMs = 83;
};

// One key inside a reusable action, stored relative to the action's start.
struct ActionKey {
    int layer = 0;
    int bone = -1; // -1: a layer channel; >= 0: a bone channel
    int pointUid = 0; // > 0: an anchor coordinate instead
    int channel = 0;
    int frame = 0;
    float value = 0.0f;
    int interp = 0;
};

// A named animation clip captured from a frame range and re-applied later
// (walk cycle, blink, lip sync). Smart bones will drive actions by angle.
struct Action {
    std::string name = "Action";
    int length = 0;
    std::vector<ActionKey> keys;
};

// The document camera. Values are paper-space: x/y shift the framing centre,
// zoom magnifies, rot rolls, and pan/tilt (Moho's camera_pan_tilt) rotate the
// camera so layers at different depths shift by different amounts. Like
// layers, each channel has a rest value and sparse keys, so camera moves are
// ordinary keyframe animation.
struct Camera {
    float base[6] = {0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f};
    // x, y, zoom, rotation, pan, tilt
    std::vector<Key> keys[6];
};

// A named fill/stroke preset shared by shapes.
struct Style {
    std::string name = "Style";
    int fillColor = 0xFF000000;
    int strokeColor = 0xFF000000;
    float width = 0.002f;
    bool hasFill = false;
    bool hasOutline = true;
    // Moho styles may define only some attributes; anything not defined is
    // left as the shape has it. The rig's brush styles define none of them.
    bool defineFill = true;
    bool defineStroke = true;
    bool defineWidth = true;
};

struct Project {
    std::string name = "Untitled";
    int width = 1280;
    int height = 720;
    int fps = 25;
    std::vector<Frame> frames;
    int current = 0;
    int selected = -1;
    std::vector<Shape> clipboard;
    std::vector<Path> pathClipboard;
    bool ruler = false;
    int background = 0xFFFFFFFF;
    int activePath = -1;       // path currently being drawn
    int selectedPath = -1;
    int selectedAnchor = -1;
    int selectedSegment = -1;
    bool showHandles = false;
    std::vector<Layer> layers;
    int activeLayer = 0;
    int selectedBone = -1;
    std::vector<Action> actions;
    Camera camera;
    // Imported soundtrack: file name in the project folder, its duration and
    // a coarse 0-9 amplitude envelope for the timeline. The audio itself is
    // never loaded into the engine.
    std::string audioName;
    int audioDurationMs = 0;
    std::string audioEnvelope;
    // Background picture file name, drawn behind every layer.
    std::string bgImage;
    // Named timeline markers (Moho's timeline markers): document level, so a
    // note like "contact" or "lip sync start" is shared by every layer.
    struct Marker { int frame = 0; std::string name = "Marker"; };
    std::vector<Marker> markers;
    std::vector<Style> styles;
    // Depth of field (Moho project settings): layers whose total Z sits
    // outside focusDepth +/- focusRange blur up to focusBlur paper units.
    bool dofEnabled = false;
    float focusDepth = 0.0f;
    float focusRange = 1.0f;
    float focusBlur = 0.03f;
    // Camera shake amplitude in paper units (0 = off). The offset is a
    // deterministic hash of the frame, so scrubbing and export agree.
    float cameraShake = 0.0f;
    // Layer comps: named snapshots of every layer's visibility and opacity,
    // matched back by layer name so reordering layers cannot corrupt them.
    struct LayerComp {
        std::string name = "Comp";
        std::vector<std::string> names;
        std::vector<int> visible;
        std::vector<float> opacity;
    };
    std::vector<LayerComp> layerComps;
    bool onionSkin = false; // editor aid only; never exported
    bool editRestPose = false; // ignore bone deformation while editing points
};

Project g;

// Decoded images by file name. Runtime only: the project stores the name, so
// undo/redo never copies pixel data and the file on disk is the source of truth.
struct ImageAsset {
    int w = 0;
    int h = 0;
    std::vector<uint32_t> pixels; // ARGB, row-major
};
std::map<std::string, ImageAsset> g_images;

// Anchor ids only have to be unique inside a document, so a process-wide
// counter is enough; loading a project bumps it past the largest stored id.
int nextAnchorUid = 1;

Frame& currentFrame();

float distanceToSegment(const Pt& p, const Pt& a, const Pt& b) {
    float dx = b.x - a.x;
    float dy = b.y - a.y;
    if (dx == 0.0f && dy == 0.0f) return std::hypot(p.x - a.x, p.y - a.y);
    float t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy);
    t = std::max(0.0f, std::min(1.0f, t));
    return std::hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy));
}

void simplifyRdp(const std::vector<Pt>& pts, int first, int last, float eps,
                 std::vector<int>& keep) {
    if (last <= first + 1) return;
    float maxD = 0.0f;
    int index = -1;
    for (int i = first + 1; i < last; ++i) {
        float d = distanceToSegment(pts[i], pts[first], pts[last]);
        if (d > maxD) { maxD = d; index = i; }
    }
    if (maxD > eps && index > 0) {
        keep.push_back(index);
        simplifyRdp(pts, first, index, eps, keep);
        simplifyRdp(pts, index, last, eps, keep);
    }
}

std::vector<Pt> simplifyWithEpsilon(const std::vector<Pt>& pts, float eps) {
    if (pts.size() < 3) return pts;
    std::vector<int> keep;
    keep.push_back(0);
    simplifyRdp(pts, 0, static_cast<int>(pts.size()) - 1, eps, keep);
    keep.push_back(static_cast<int>(pts.size()) - 1);
    std::sort(keep.begin(), keep.end());
    keep.erase(std::unique(keep.begin(), keep.end()), keep.end());
    std::vector<Pt> out;
    for (int i : keep) out.push_back(pts[i]);
    return out;
}

std::vector<Pt> simplify(const std::vector<Pt>& pts) {
    return simplifyWithEpsilon(pts, 0.003f);
}

V2 v2(float x, float y) { return V2{x, y}; }
V2 operator+(const V2& a, const V2& b) { return v2(a.x + b.x, a.y + b.y); }
V2 operator-(const V2& a, const V2& b) { return v2(a.x - b.x, a.y - b.y); }
V2 operator*(const V2& a, float s) { return v2(a.x * s, a.y * s); }
float length(const V2& a) { return std::hypot(a.x, a.y); }

V2 normalized(const V2& a) {
    float n = length(a);
    return n > 1e-8f ? a * (1.0f / n) : v2(1.0f, 0.0f);
}

V2 lerpV2(const V2& a, const V2& b, float t) {
    return v2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t);
}

float distanceV2(const V2& a, const V2& b) { return length(a - b); }

float distanceToSegmentV2(const V2& p, const V2& a, const V2& b, float& tOut) {
    V2 ab = b - a;
    float denom = ab.x * ab.x + ab.y * ab.y;
    float t = denom > 1e-10f ? ((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / denom : 0.0f;
    t = std::max(0.0f, std::min(1.0f, t));
    tOut = t;
    return distanceV2(p, a + ab * t);
}

V2 cubicPoint(const V2& p0, const V2& p1, const V2& p2, const V2& p3, float t) {
    float u = 1.0f - t;
    float a = u * u * u, b = 3.0f * u * u * t, c = 3.0f * u * t * t, d = t * t * t;
    return v2(p0.x * a + p1.x * b + p2.x * c + p3.x * d,
              p0.y * a + p1.y * b + p2.y * c + p3.y * d);
}

V2 segmentStartHandle(const Anchor& a) { return a.pos + a.outHandle; }
V2 segmentEndHandle(const Anchor& a) { return a.pos + a.inHandle; }

int segmentCount(const Path& p) {
    if (p.anchors.size() < 2) return 0;
    return p.closed ? static_cast<int>(p.anchors.size()) : static_cast<int>(p.anchors.size()) - 1;
}

void rebuildSegments(Path& p) {
    int count = segmentCount(p);
    if (static_cast<int>(p.segments.size()) < count) p.segments.resize(count);
    if (p.segments.size() > static_cast<size_t>(count)) p.segments.resize(count);
}

void clearVectorSelection(Frame& f) {
    for (Path& p : f.paths) {
        p.selected = false;
        for (Anchor& a : p.anchors) a.selected = false;
    }
    g.selectedPath = -1;
    g.selectedAnchor = -1;
    g.selectedSegment = -1;
}

void correctAnchorHandles(Anchor& a, bool smooth) {
    if (!smooth) {
        // Peaked means a corner: drop the handles so the change is visible.
        a.inHandle = V2{};
        a.outHandle = V2{};
        return;
    }
    float li = length(a.inHandle), lo = length(a.outHandle);
    float half = (li + lo) * 0.5f;
    V2 dir;
    if (li + lo > 1e-8f) dir = normalized(a.outHandle - a.inHandle);
    else dir = v2(1.0f, 0.0f);
    a.inHandle = dir * -half;
    a.outHandle = dir * half;
}

// After an edge is hidden, anchors that no longer touch any visible edge are
// hidden too, so they stop floating on the canvas.
void pruneOrphanAnchors(Path& p, int segId) {
    int n = static_cast<int>(p.anchors.size());
    if (n == 0 || segId < 0) return;
    for (int k = 0; k < 2; ++k) {
        int ai = (segId + k) % n;
        bool any = false;
        for (int s = 0; s < static_cast<int>(p.segments.size()); ++s) {
            if (!p.segments[s].on) continue;
            if (s == ai || (s + 1) % n == ai) { any = true; break; }
        }
        if (!any) p.anchors[ai].hidden = true;
    }
}

Path* activePathPtr() {
    Frame& f = currentFrame();
    if (g.activePath < 0 || g.activePath >= static_cast<int>(f.paths.size())) return nullptr;
    return &f.paths[g.activePath];
}

std::vector<V2> samplePath(const Path& p, int stepsPerSegment = 16) {
    std::vector<V2> out;
    int count = segmentCount(p);
    if (count <= 0) return out;
    out.reserve(static_cast<size_t>(count) * stepsPerSegment + 1);
    for (int i = 0; i < count; ++i) {
        int j = (i + 1) % static_cast<int>(p.anchors.size());
        const Anchor& a = p.anchors[i];
        const Anchor& b = p.anchors[j];
        // Open paths already stop at segmentCount() == n - 1, so the last
        // segment is sampled like every other; breaking here used to drop
        // it from bounds, the editor overlay and sampled hit data.
        if (i < static_cast<int>(p.segments.size()) && !p.segments[i].on) continue;
        if (a.hidden || b.hidden) continue;
        V2 p0 = a.pos, p1 = segmentStartHandle(a), p2 = segmentEndHandle(b), p3 = b.pos;
        for (int s = 0; s <= stepsPerSegment; ++s) {
            if (i > 0 && s == 0) continue;
            float t = static_cast<float>(s) / stepsPerSegment;
            out.push_back(cubicPoint(p0, p1, p2, p3, t));
        }
    }
    return out;
}

V2 selectionCenter(const Frame& f) {
    int count = 0;
    V2 sum;
    for (const Path& p : f.paths) {
        if (p.selected) {
            for (const Anchor& a : p.anchors) if (!a.hidden) { sum = sum + a.pos; ++count; }
        } else {
            for (const Anchor& a : p.anchors) if (a.selected && !a.hidden) { sum = sum + a.pos; ++count; }
        }
    }
    return count > 0 ? sum * (1.0f / static_cast<float>(count)) : v2(0.5f, 0.5f);
}

std::vector<std::string> split(const std::string& s, char delim) {
    std::vector<std::string> out;
    std::string current;
    for (char c : s) {
        if (c == delim) { out.push_back(current); current.clear(); }
        else current.push_back(c);
    }
    out.push_back(current);
    return out;
}

// Minimal XML escaping for text content in exported SVG.
std::string escapeXml(const std::string& s) {
    std::string out;
    for (char c : s) {
        if (c == '&') out += "&amp;";
        else if (c == '<') out += "&lt;";
        else if (c == '>') out += "&gt;";
        else if (c == '"') out += "&quot;";
        else out.push_back(c);
    }
    return out;
}

std::string sanitize(const std::string& s) {
    std::string out;
    for (char c : s) out.push_back((c == ';' || c == '|' || c == ',' || c == '/') ? '_' : c);
    if (out.empty()) out = "Untitled";
    return out;
}

Frame& currentFrame() {
    if (g.frames.empty()) g.frames.push_back(Frame());
    g.current = std::max(0, std::min(g.current, static_cast<int>(g.frames.size()) - 1));
    return g.frames[g.current];
}

void ensureLayers() {
    if (g.layers.empty()) {
        Layer l;
        l.name = "Layer 1";
        g.layers.push_back(l);
        g.activeLayer = 0;
    }
    if (g.activeLayer < 0 || g.activeLayer >= static_cast<int>(g.layers.size())) {
        g.activeLayer = 0;
    }
}

// ---------------------------------------------------------------------------
// Layer channel keys. Keys are kept sorted by frame so evaluation is a scan
// and the timeline can read them directly.
// ---------------------------------------------------------------------------

float smoothStep(float t) {
    t = std::max(0.0f, std::min(1.0f, t));
    return t * t * (3.0f - 2.0f * t);
}

std::vector<Key>& channelKeys(Layer& l, int ch) {
    if (ch == CH_SWITCH) return l.switchKeys;
    if (ch == CH_BONE_SET) return l.boneSetKeys;
    if (ch == CH_SCALE_X) return l.scaleXKeys;
    if (ch == CH_SCALE_Y) return l.scaleYKeys;
    return l.keys[ch];
}
const std::vector<Key>& channelKeys(const Layer& l, int ch) {
    if (ch == CH_SWITCH) return l.switchKeys;
    if (ch == CH_BONE_SET) return l.boneSetKeys;
    if (ch == CH_SCALE_X) return l.scaleXKeys;
    if (ch == CH_SCALE_Y) return l.scaleYKeys;
    return l.keys[ch];
}
float channelBase(const Layer& l, int ch) {
    if (ch == CH_SWITCH) return static_cast<float>(l.switchBase);
    if (ch == CH_BONE_SET) return static_cast<float>(l.boneSetBase);
    if (ch == CH_SCALE_X) return l.scaleXBase;
    if (ch == CH_SCALE_Y) return l.scaleYBase;
    return l.base[ch];
}

// Shared key evaluation: sparse keys with smooth, linear or hold easing.
// discrete forces hold for channels that only make sense as steps.
float evalKeyTrack(const std::vector<Key>& keys, float base, int frame,
                   bool discrete = false) {
    if (keys.empty()) return base;
    if (frame <= keys.front().frame) return keys.front().value;
    if (frame >= keys.back().frame) return keys.back().value;
    for (size_t i = 1; i < keys.size(); ++i) {
        if (frame > keys[i].frame) continue;
        const Key& a = keys[i - 1];
        const Key& b = keys[i];
        if (b.frame == a.frame) return b.value;
        float t = static_cast<float>(frame - a.frame) /
                  static_cast<float>(b.frame - a.frame);
        // Visibility and switch default to a hold: those channels step
        // instead of ramping, unless the user picks another interpolation.
        int mode = a.interp;
        if (discrete && mode == INTERP_SMOOTH) mode = INTERP_HOLD;
        if (mode == INTERP_HOLD) return a.value;
        if (mode == INTERP_LINEAR) return a.value + (b.value - a.value) * t;
        return a.value + (b.value - a.value) * smoothStep(t);
    }
    return keys.back().value;
}

// Sorts a key list and keeps one key per frame (the later one wins).
void normalizeKeys(std::vector<Key>& keys) {
    std::stable_sort(keys.begin(), keys.end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
    std::vector<Key> merged;
    for (const Key& k : keys) {
        if (!merged.empty() && merged.back().frame == k.frame) merged.back() = k;
        else merged.push_back(k);
    }
    keys.swap(merged);
}

float layerChannel(const Layer& l, int ch, int frame) {
    if (ch < 0 || ch > CH_SCALE_Y) return 0.0f;
    return evalKeyTrack(channelKeys(l, ch), channelBase(l, ch), frame,
        ch == CH_VISIBLE || ch == CH_SWITCH);
}

PointTrack* findPointTrack(Layer& l, int uid, bool create) {
    for (PointTrack& t : l.pointTracks) if (t.anchorUid == uid) return &t;
    if (!create || uid <= 0) return nullptr;
    PointTrack t;
    t.anchorUid = uid;
    l.pointTracks.push_back(t);
    return &l.pointTracks.back();
}

const PointTrack* findPointTrack(const Layer& l, int uid) {
    for (const PointTrack& t : l.pointTracks) if (t.anchorUid == uid) return &t;
    return nullptr;
}

// Animated value of one anchor coordinate, falling back to the stored point.
float pointChannel(const Layer& l, int uid, int ch, int frame, float fallback) {
    const PointTrack* t = findPointTrack(l, uid);
    if (!t) return fallback;
    return evalKeyTrack(t->keys[ch], fallback, frame);
}

void setPointKey(Layer& l, int uid, int ch, int frame, float value) {
    if (ch < 0 || ch > 2) return;
    PointTrack* t = findPointTrack(l, uid, true);
    if (!t) return;
    for (Key& k : t->keys[ch]) {
        if (k.frame == frame) { k.value = value; return; }
    }
    Key k;
    k.frame = frame;
    k.value = value;
    t->keys[ch].push_back(k);
    std::sort(t->keys[ch].begin(), t->keys[ch].end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
}

void removePointKey(Layer& l, int uid, int ch, int frame) {
    if (ch < 0 || ch > 2) return;
    PointTrack* t = findPointTrack(l, uid, false);
    if (!t) return;
    t->keys[ch].erase(std::remove_if(t->keys[ch].begin(), t->keys[ch].end(),
        [frame](const Key& k) { return k.frame == frame; }), t->keys[ch].end());
}

// Writes animated point values into the current frame's stored anchors, so
// hit tests, the point overlay and bounds all see what is on screen.
void syncPointTracks(int frame) {
    if (g.frames.empty()) return;
    int index = std::max(0, std::min(frame, static_cast<int>(g.frames.size()) - 1));
    Frame& f = g.frames[index];
    for (Path& p : f.paths) {
        if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) continue;
        const Layer& l = g.layers[p.layerId];
        if (l.pointTracks.empty()) continue;
        for (Anchor& a : p.anchors) {
            a.pos.x = pointChannel(l, a.uid, 0, index, a.pos.x);
            a.pos.y = pointChannel(l, a.uid, 1, index, a.pos.y);
            a.width = pointChannel(l, a.uid, 2, index, a.width);
        }
    }
}

void setLayerKey(Layer& l, int ch, int frame, float value) {
    if (ch < 0 || ch > CH_SCALE_Y) return;
    std::vector<Key>& keys = channelKeys(l, ch);
    for (Key& k : keys) {
        if (k.frame == frame) { k.value = value; return; }
    }
    Key k;
    k.frame = frame;
    k.value = value;
    if (ch == CH_VISIBLE || ch == CH_SWITCH || ch == CH_BONE_SET) k.interp = INTERP_HOLD;
    keys.push_back(k);
    std::sort(keys.begin(), keys.end(),
              [](const Key& a, const Key& b) { return a.frame < b.frame; });
}

bool layerKeyAt(const Layer& l, int ch, int frame) {
    if (ch < 0 || ch > CH_SCALE_Y) return false;
    for (const Key& k : channelKeys(l, ch)) if (k.frame == frame) return true;
    return false;
}

void removeLayerKey(Layer& l, int ch, int frame) {
    if (ch < 0 || ch > CH_SCALE_Y) return;
    std::vector<Key>& keys = channelKeys(l, ch);
    keys.erase(std::remove_if(keys.begin(), keys.end(),
        [frame](const Key& k) { return k.frame == frame; }), keys.end());
}

int fadeColor(int color, float opacity) {
    int a = (color >> 24) & 0xFF;
    a = static_cast<int>(a * opacity + 0.5f);
    return (a << 24) | (color & 0x00FFFFFF);
}

// Adds a path to the frame and tags it with the active layer.

// Forward declarations: the project parser is defined further down.
std::string serialize();
void load(const std::string& data);

// ---------------------------------------------------------------------------
// Undo history. Each entry is a serialized document, which is far smaller than
// keeping whole object graphs alive and restores artwork, layers and keys in
// one step. One entry is pushed per gesture or discrete action.
// ---------------------------------------------------------------------------

std::vector<std::string> undoStack;
std::vector<std::string> redoStack;
const size_t kUndoLimit = 30;
// Snapshots are whole projects, so cap the history by size as well as count:
// a phone should never hold half a gigabyte of undo.
const size_t kUndoBytes = 16 * 1024 * 1024;

size_t historyBytes(const std::vector<std::string>& stack) {
    size_t total = 0;
    for (const std::string& entry : stack) total += entry.size();
    return total;
}

void trimHistory(std::vector<std::string>& stack) {
    while (stack.size() > kUndoLimit ||
           (stack.size() > 1 && historyBytes(stack) > kUndoBytes))
        stack.erase(stack.begin());
}

void pushUndo() {
    undoStack.push_back(serialize());
    trimHistory(undoStack);
    redoStack.clear();
}

void undoStep() {
    if (undoStack.empty()) return;
    int cur = g.current;
    redoStack.push_back(serialize());
    trimHistory(redoStack);
    std::string data = undoStack.back();
    undoStack.pop_back();
    load(data);
    g.current = std::max(0, std::min(cur, static_cast<int>(g.frames.size()) - 1));
    g.selected = -1;
}

int captureActionInto(const std::string& name, int start, int end, int targetIndex) {
    if (end < start) std::swap(start, end);
    Action act;
    act.name = name.empty() ? "Action" : name;
    if (targetIndex >= 0 && targetIndex < static_cast<int>(g.actions.size()) &&
        name.empty())
        act.name = g.actions[targetIndex].name;
    act.length = end - start;
    for (int li = 0; li < static_cast<int>(g.layers.size()); ++li) {
        const Layer& l = g.layers[li];
        for (int ch = 0; ch <= CH_SCALE_Y; ++ch) {
            for (const Key& k : channelKeys(l, ch)) {
                if (k.frame < start || k.frame > end) continue;
                ActionKey ak;
                ak.layer = li; ak.bone = -1; ak.channel = ch;
                ak.frame = k.frame - start; ak.value = k.value; ak.interp = k.interp;
                act.keys.push_back(ak);
            }
        }
        for (int bi = 0; bi < static_cast<int>(l.bones.size()); ++bi) {
            for (int ch = 0; ch < 6; ++ch) {
                for (const Key& k : l.bones[bi].keys[ch]) {
                    if (k.frame < start || k.frame > end) continue;
                    ActionKey ak;
                    ak.layer = li; ak.bone = bi; ak.channel = ch;
                    ak.frame = k.frame - start; ak.value = k.value; ak.interp = k.interp;
                    act.keys.push_back(ak);
                }
            }
        }
        for (const PointTrack& tr : l.pointTracks) {
            for (int ch = 0; ch < 3; ++ch) {
                for (const Key& k : tr.keys[ch]) {
                    if (k.frame < start || k.frame > end) continue;
                    ActionKey ak;
                    ak.layer = li; ak.bone = -1; ak.pointUid = tr.anchorUid; ak.channel = ch;
                    ak.frame = k.frame - start; ak.value = k.value; ak.interp = k.interp;
                    act.keys.push_back(ak);
                }
            }
        }
    }
    if (targetIndex >= 0 && targetIndex < static_cast<int>(g.actions.size())) {
        g.actions[targetIndex] = act;
        return targetIndex;
    }
    g.actions.push_back(act);
    return static_cast<int>(g.actions.size()) - 1;
}

int captureAction(const std::string& name, int start, int end) {
    return captureActionInto(name, start, end, -1);
}

void applyAction(int index, int frame) {
    if (index < 0 || index >= static_cast<int>(g.actions.size())) return;
    const Action& act = g.actions[index];
    for (const ActionKey& k : act.keys) {
        if (k.layer < 0 || k.layer >= static_cast<int>(g.layers.size())) continue;
        int target = frame + k.frame;
        if (k.pointUid > 0) {
            setPointKey(g.layers[k.layer], k.pointUid, k.channel, target, k.value);
            PointTrack* tr = findPointTrack(g.layers[k.layer], k.pointUid, false);
            if (tr && k.channel >= 0 && k.channel < 3)
                for (Key& key : tr->keys[k.channel])
                    if (key.frame == target) key.interp = k.interp;
            continue;
        }
        if (k.bone < 0) {
            if (k.channel < 0 || k.channel > CH_SCALE_Y) continue;
            setLayerKey(g.layers[k.layer], k.channel, target, k.value);
            // setLayerKey keeps an existing key's easing; the action brings its own.
            for (Key& key : channelKeys(g.layers[k.layer], k.channel))
                if (key.frame == target) key.interp = k.interp;
        } else {
            Layer& l = g.layers[k.layer];
            if (k.bone >= static_cast<int>(l.bones.size()) || k.channel < 0 || k.channel > 5)
                continue;
            std::vector<Key>& keys = l.bones[k.bone].keys[k.channel];
            bool found = false;
            for (Key& key : keys) {
                if (key.frame == target) {
                    key.value = k.value;
                    key.interp = k.interp;
                    found = true;
                    break;
                }
            }
            if (!found) keys.push_back(Key{target, k.value, k.interp});
            std::sort(keys.begin(), keys.end(),
                [](const Key& a, const Key& b) { return a.frame < b.frame; });
        }
    }
}

void redoStep() {
    if (redoStack.empty()) return;
    int cur = g.current;
    undoStack.push_back(serialize());
    trimHistory(undoStack);
    std::string data = redoStack.back();
    redoStack.pop_back();
    load(data);
    g.current = std::max(0, std::min(cur, static_cast<int>(g.frames.size()) - 1));
    g.selected = -1;
}

void assignUids(Path& p) {
    for (Anchor& a : p.anchors) if (a.uid <= 0) a.uid = nextAnchorUid++;
}

int addPath(Frame& f, Path p) {
    ensureLayers();
    p.layerId = g.activeLayer;
    assignUids(p);
    f.paths.push_back(p);
    return static_cast<int>(f.paths.size()) - 1;
}

void addShape(Frame& f, Shape s) {
    ensureLayers();
    s.layerId = g.activeLayer;
    f.shapes.push_back(s);
}

std::vector<Pt> pointsFromArray(JNIEnv* env, jfloatArray array) {
    std::vector<Pt> pts;
    jsize n = env->GetArrayLength(array);
    jfloat* raw = env->GetFloatArrayElements(array, nullptr);
    for (jsize i = 0; i + 1 < n; i += 2) pts.push_back({raw[i], raw[i + 1]});
    env->ReleaseFloatArrayElements(array, raw, JNI_ABORT);
    return pts;
}

jfloatArray arrayFromPoints(JNIEnv* env, const std::vector<Pt>& pts) {
    std::vector<jfloat> raw;
    for (const Pt& p : pts) { raw.push_back(p.x); raw.push_back(p.y); }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(raw.size()));
    if (result && !raw.empty()) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(raw.size()), raw.data());
    return result;
}

void blend(uint32_t* px, uint32_t color) {
    uint8_t a = static_cast<uint8_t>(color >> 24);
    if (a == 0) return;
    if (a == 255) { *px = color; return; }
    uint32_t dst = *px;
    uint8_t dr = (dst >> 16) & 0xFF, dg = (dst >> 8) & 0xFF, db = dst & 0xFF;
    uint8_t sr = (color >> 16) & 0xFF, sg = (color >> 8) & 0xFF, sb = color & 0xFF;
    float f = a / 255.0f;
    *px = 0xFF000000 |
          (static_cast<uint8_t>(sr * f + dr * (1 - f)) << 16) |
          (static_cast<uint8_t>(sg * f + dg * (1 - f)) << 8) |
          static_cast<uint8_t>(sb * f + db * (1 - f));
}

// Per-channel blend formula for a layer mode. Inputs and output are 0..1.
float blendChannel(int mode, float s, float d) {
    switch (mode) {
        case 1: return s * d;                                   // multiply
        case 2: return s + d - s * d;                           // screen
        case 3: return std::min(1.0f, s + d);                   // add
        case 4: return d < 0.5f ? 2.0f * s * d                 // overlay
                    : 1.0f - 2.0f * (1.0f - s) * (1.0f - d);
        case 5: return std::min(s, d);                          // darken
        case 6: return std::max(s, d);                          // lighten
        case 7: return std::fabs(s - d);                        // difference
        case 8: return s + d - 2.0f * s * d;                    // exclusion
        case 9:                                                 // color dodge
            if (d <= 0.0f) return 0.0f;
            if (s >= 1.0f) return 1.0f;
            return std::min(1.0f, d / (1.0f - s));
        case 10:                                                // color burn
            if (d >= 1.0f) return 1.0f;
            if (s <= 0.0f) return 0.0f;
            return 1.0f - std::min(1.0f, (1.0f - d) / s);
        case 11: return s < 0.5f ? 2.0f * s * d                 // hard light
                    : 1.0f - 2.0f * (1.0f - s) * (1.0f - d);
        case 12: {                                              // soft light
            float v = d <= 0.5f
                ? d - (1.0f - 2.0f * s) * d * (1.0f - d)
                : d + (2.0f * s - 1.0f) * (std::sqrt(d) - d);
            return v;
        }
        default: return s;
    }
}

// Composites one straight-alpha source pixel onto an opaque destination using
// a layer blend mode; the alpha edge stays an ordinary source-over mix.
void blendWithMode(uint32_t* px, uint32_t color, int mode) {
    uint8_t a = static_cast<uint8_t>(color >> 24);
    if (a == 0) return;
    if (mode <= 0) { blend(px, color); return; }
    uint32_t dst = *px;
    float sa = a / 255.0f;
    float sr = ((color >> 16) & 0xFF) / 255.0f;
    float sg = ((color >> 8) & 0xFF) / 255.0f;
    float sb = (color & 0xFF) / 255.0f;
    float dr = ((dst >> 16) & 0xFF) / 255.0f;
    float dg = ((dst >> 8) & 0xFF) / 255.0f;
    float db = (dst & 0xFF) / 255.0f;
    float rr = dr + (blendChannel(mode, sr, dr) - dr) * sa;
    float rg = dg + (blendChannel(mode, sg, dg) - dg) * sa;
    float rb = db + (blendChannel(mode, sb, db) - db) * sa;
    *px = 0xFF000000 |
        (static_cast<uint32_t>(rr * 255.0f + 0.5f) << 16) |
        (static_cast<uint32_t>(rg * 255.0f + 0.5f) << 8) |
        static_cast<uint32_t>(rb * 255.0f + 0.5f);
}

// The engine packs pixels as ARGB integers (0xAARRGGBB), but locked Android
// RGBA_8888 memory is byte order R,G,B,A: on little-endian that is the
// integer 0xAABBGGRR. Swapping R/B at the bitmap boundary stops artwork
// rendering with red/blue exchanged (orange hair came out blue).
uint32_t toAndroidRGBA(uint32_t c) {
    return (c & 0xFF00FF00u) | ((c & 0x00FF0000u) >> 16) | ((c & 0x000000FFu) << 16);
}

void putPixel(uint32_t* px, int w, int h, int x, int y, uint32_t color) {
    if (x < 0 || y < 0 || x >= w || y >= h) return;
    blend(&px[y * w + x], color);
}

void drawDisc(uint32_t* px, int w, int h, float cx, float cy, float r, uint32_t color) {
    int ri = std::max(1, static_cast<int>(std::ceil(r)));
    for (int dy = -ri; dy <= ri; ++dy) {
        for (int dx = -ri; dx <= ri; ++dx) {
            if (dx * dx + dy * dy <= r * r) putPixel(px, w, h, static_cast<int>(cx) + dx, static_cast<int>(cy) + dy, color);
        }
    }
}

void drawLine(uint32_t* px, int w, int h, float x0, float y0, float x1, float y1,
              uint32_t color, float thickness) {
    int steps = std::max(1, static_cast<int>(std::hypot(x1 - x0, y1 - y0)));
    float r = std::max(1.0f, thickness / 2.0f);
    for (int i = 0; i <= steps; ++i) {
        float t = static_cast<float>(i) / steps;
        drawDisc(px, w, h, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, r, color);
    }
}

void drawRect(uint32_t* px, int w, int h, float ax, float ay, float bx, float by,
              uint32_t color, float thickness, bool filled) {
    float x0 = std::min(ax, bx), x1 = std::max(ax, bx);
    float y0 = std::min(ay, by), y1 = std::max(ay, by);
    if (filled) {
        for (int y = static_cast<int>(y0); y <= static_cast<int>(y1); ++y)
            for (int x = static_cast<int>(x0); x <= static_cast<int>(x1); ++x)
                putPixel(px, w, h, x, y, color);
    } else {
        drawLine(px, w, h, x0, y0, x1, y0, color, thickness);
        drawLine(px, w, h, x1, y0, x1, y1, color, thickness);
        drawLine(px, w, h, x1, y1, x0, y1, color, thickness);
        drawLine(px, w, h, x0, y1, x0, y0, color, thickness);
    }
}

void drawEllipse(uint32_t* px, int w, int h, float ax, float ay, float bx, float by,
                 uint32_t color, float thickness, bool filled) {
    float cx = (ax + bx) / 2, cy = (ay + by) / 2;
    float rx = std::abs(bx - ax) / 2, ry = std::abs(by - ay) / 2;
    if (rx < 1 || ry < 1) return;
    for (int y = static_cast<int>(cy - ry); y <= static_cast<int>(cy + ry); ++y) {
        for (int x = static_cast<int>(cx - rx); x <= static_cast<int>(cx + rx); ++x) {
            float d = ((x - cx) * (x - cx)) / (rx * rx) + ((y - cy) * (y - cy)) / (ry * ry);
            if (filled ? d <= 1.0f : std::abs(d - 1.0f) < 0.12f) putPixel(px, w, h, x, y, color);
        }
    }
}

// Draws an image shape: its four mapped corners define a parallelogram in
// bitmap space, and each destination pixel is inverse-mapped into the image
// (bilinear). This keeps the picture correct under layer rotation, scale and
// shear instead of drawing an axis-aligned box.
void drawImage(uint32_t* px, int w, int h, const Shape& s) {
    auto it = g_images.find(s.text);
    if (it == g_images.end()) return;
    const ImageAsset& img = it->second;
    if (img.w <= 0 || img.h <= 0 || s.pts.size() < 4) return;
    V2 p0{ s.pts[0].x * w, s.pts[0].y * h };
    V2 p1{ s.pts[1].x * w, s.pts[1].y * h };
    V2 p3{ s.pts[3].x * w, s.pts[3].y * h };
    V2 ax{p1.x - p0.x, p1.y - p0.y};
    V2 ay{p3.x - p0.x, p3.y - p0.y};
    float det = ax.x * ay.y - ax.y * ay.x;
    if (std::abs(det) < 1e-6f) return;

    float minX = std::min(std::min(s.pts[0].x, s.pts[1].x), std::min(s.pts[2].x, s.pts[3].x)) * w;
    float maxX = std::max(std::max(s.pts[0].x, s.pts[1].x), std::max(s.pts[2].x, s.pts[3].x)) * w;
    float minY = std::min(std::min(s.pts[0].y, s.pts[1].y), std::min(s.pts[2].y, s.pts[3].y)) * h;
    float maxY = std::max(std::max(s.pts[0].y, s.pts[1].y), std::max(s.pts[2].y, s.pts[3].y)) * h;
    int x0 = std::max(0, static_cast<int>(std::floor(minX)));
    int x1 = std::min(w - 1, static_cast<int>(std::ceil(maxX)));
    int y0 = std::max(0, static_cast<int>(std::floor(minY)));
    int y1 = std::min(h - 1, static_cast<int>(std::ceil(maxY)));

    for (int y = y0; y <= y1; ++y) {
        for (int x = x0; x <= x1; ++x) {
            float dx = static_cast<float>(x) + 0.5f - p0.x;
            float dy = static_cast<float>(y) + 0.5f - p0.y;
            float u = (dx * ay.y - dy * ay.x) / det;
            float v = (ax.x * dy - ax.y * dx) / det;
            if (u < 0.0f || u >= 1.0f || v < 0.0f || v >= 1.0f) continue;
            float sx = u * img.w - 0.5f;
            float sy = v * img.h - 0.5f;
            int ix = static_cast<int>(std::floor(sx));
            int iy = static_cast<int>(std::floor(sy));
            float fx = sx - ix;
            float fy = sy - iy;
            auto texel = [&](int tx, int ty) -> uint32_t {
                tx = std::max(0, std::min(img.w - 1, tx));
                ty = std::max(0, std::min(img.h - 1, ty));
                return img.pixels[static_cast<size_t>(ty) * img.w + tx];
            };
            uint32_t c00 = texel(ix, iy), c10 = texel(ix + 1, iy);
            uint32_t c01 = texel(ix, iy + 1), c11 = texel(ix + 1, iy + 1);
            auto mix = [](int a, int b, float t) {
                return static_cast<int>(a + (b - a) * t + 0.5f);
            };
            auto channel = [&](int shift) {
                return mix(mix((c00 >> shift) & 0xFF, (c10 >> shift) & 0xFF, fx),
                           mix((c01 >> shift) & 0xFF, (c11 >> shift) & 0xFF, fx), fy);
            };
            uint32_t color = (static_cast<uint32_t>(channel(24)) << 24) |
                             (static_cast<uint32_t>(channel(16)) << 16) |
                             (static_cast<uint32_t>(channel(8)) << 8) |
                             static_cast<uint32_t>(channel(0));
            blend(&px[y * w + x], color);
        }
    }
}

void drawShape(uint32_t* px, int w, int h, const Shape& s) {
    float sw = s.width * w;
    switch (s.type) {
        case 0:
            for (size_t i = 1; i < s.pts.size(); ++i)
                drawLine(px, w, h, s.pts[i - 1].x * w, s.pts[i - 1].y * h,
                         s.pts[i].x * w, s.pts[i].y * h, s.color, sw);
            break;
        case 1:
            if (s.pts.size() >= 2)
                drawLine(px, w, h, s.pts[0].x * w, s.pts[0].y * h,
                         s.pts[1].x * w, s.pts[1].y * h, s.color, sw);
            break;
        case 2:
            if (s.pts.size() >= 2)
                drawRect(px, w, h, s.pts[0].x * w, s.pts[0].y * h,
                         s.pts[1].x * w, s.pts[1].y * h, s.color, sw, s.fill);
            break;
        case 3:
            if (s.pts.size() >= 2)
                drawEllipse(px, w, h, s.pts[0].x * w, s.pts[0].y * h,
                            s.pts[1].x * w, s.pts[1].y * h, s.color, sw, s.fill);
            break;
        case 5:
            for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) blend(&px[y * w + x], s.color);
            break;
        case 6:
            drawImage(px, w, h, s);
            break;
        default:
            break; // text is stored but not rasterized yet
    }
}

void fillPolygon(uint32_t* px, int w, int h, const std::vector<V2>& pts, uint32_t color) {
    if (pts.size() < 3) return;
    float minY = pts[0].y, maxY = pts[0].y;
    for (const V2& p : pts) { minY = std::min(minY, p.y); maxY = std::max(maxY, p.y); }
    int y0 = std::max(0, static_cast<int>(std::floor(minY * h)));
    int y1 = std::min(h - 1, static_cast<int>(std::ceil(maxY * h)));
    for (int y = y0; y <= y1; ++y) {
        float sy = (static_cast<float>(y) + 0.5f) / h;
        std::vector<float> xs;
        for (size_t i = 0; i < pts.size(); ++i) {
            const V2& a = pts[i];
            const V2& b = pts[(i + 1) % pts.size()];
            bool crosses = (a.y <= sy && b.y > sy) || (b.y <= sy && a.y > sy);
            if (!crosses) continue;
            float t = (sy - a.y) / (b.y - a.y);
            xs.push_back(a.x + (b.x - a.x) * t);
        }
        std::sort(xs.begin(), xs.end());
        for (size_t i = 0; i + 1 < xs.size(); i += 2) {
            int xa = std::max(0, static_cast<int>(std::floor(xs[i] * w)));
            int xb = std::min(w - 1, static_cast<int>(std::ceil(xs[i + 1] * w)));
            for (int x = xa; x <= xb; ++x) blend(&px[static_cast<size_t>(y * w + x)], color);
        }
    }
}

void drawSampledOutline(uint32_t* px, int w, int h, const std::vector<V2>& pts,
                        uint32_t color, float thickness, bool closed) {
    for (size_t i = 1; i < pts.size(); ++i)
        drawLine(px, w, h, pts[i - 1].x * w, pts[i - 1].y * h, pts[i].x * w, pts[i].y * h,
                 color, thickness);
    if (closed && pts.size() > 2)
        drawLine(px, w, h, pts.back().x * w, pts.back().y * h, pts[0].x * w, pts[0].y * h,
                 color, thickness);
}

void drawVectorPath(uint32_t* px, int w, int h, const Path& p) {
    if (p.anchors.empty()) return;
    if (p.hasFill && p.closed) {
        std::vector<V2> pts = samplePath(p);
        if (!pts.empty()) fillPolygon(px, w, h, pts, static_cast<uint32_t>(p.fillColor));
    }
    if (!p.hasOutline) return;
    int count = segmentCount(p);
    // Stroke Exposure (per-curve fStartPercent/fEndPercent in Moho): measure
    // the path once, then draw only the samples inside the exposed range.
    float start = std::max(0.0f, std::min(1.0f, p.exposureStart));
    float end = std::max(0.0f, std::min(1.0f, p.exposureEnd));
    bool limited = start > 0.001f || end < 0.999f;
    auto inside = [&](float f) {
        if (!limited) return true;
        return start <= end ? (f >= start && f <= end) : (f >= start || f <= end);
    };
    std::vector<float> segLen;
    float totalLen = 0.0f;
    if (limited) {
        segLen.assign(count, 0.0f);
        for (int i = 0; i < count; ++i) {
            int j = (i + 1) % static_cast<int>(p.anchors.size());
            const Anchor& a = p.anchors[i];
            const Anchor& b = p.anchors[j];
            V2 p0 = a.pos, p1 = segmentStartHandle(a), p2 = segmentEndHandle(b), p3 = b.pos;
            V2 prev = p0;
            float len = 0.0f;
            for (int s = 1; s <= 8; ++s) {
                V2 cur = cubicPoint(p0, p1, p2, p3, static_cast<float>(s) / 8.0f);
                len += std::hypot(cur.x - prev.x, cur.y - prev.y);
                prev = cur;
            }
            segLen[i] = len;
            totalLen += len;
        }
        if (totalLen < 1e-6f) limited = false;
    }
    float walked = 0.0f;
    for (int i = 0; i < count; ++i) {
        if (i < static_cast<int>(p.segments.size()) && !p.segments[i].on) {
            if (limited) walked += segLen[i];
            continue;
        }
        int j = (i + 1) % static_cast<int>(p.anchors.size());
        const Anchor& a = p.anchors[i];
        const Anchor& b = p.anchors[j];
        if (a.hidden || b.hidden) {
            if (limited) walked += segLen[i];
            continue;
        }
        float f0 = limited ? walked / totalLen : 0.0f;
        if (limited) walked += segLen[i];
        float f1 = limited ? walked / totalLen : 1.0f;
        if (limited && !inside(f0) && !inside(f1) && !(start <= end && f0 < start && f1 > end)) continue;
        V2 p0 = a.pos, p1 = segmentStartHandle(a), p2 = segmentEndHandle(b), p3 = b.pos;
        std::vector<V2> pts;
        pts.reserve(17);
        for (int s = 0; s <= 16; ++s) {
            if (limited) {
                float f = f0 + (f1 - f0) * static_cast<float>(s) / 16.0f;
                if (!inside(f)) continue;
            }
            pts.push_back(cubicPoint(p0, p1, p2, p3, static_cast<float>(s) / 16.0f));
        }
        if (pts.size() < 2) continue;
        uint32_t color = a.color ? static_cast<uint32_t>(a.color) : static_cast<uint32_t>(p.strokeColor);
        float thickness = std::max(1.0f, (a.width > 0.0f ? a.width : p.strokeWidth) * w);
        drawSampledOutline(px, w, h, pts, color, thickness, false);
    }
}

void drawVectorOverlay(uint32_t* px, int w, int h, const Frame& f) {
    if (!g.showHandles) return;
    for (const Path& p : f.paths) {
        for (size_t i = 0; i < p.anchors.size(); ++i) {
            const Anchor& a = p.anchors[i];
            if (a.hidden) continue;
            uint32_t anchorColor = a.selected ? 0xFFFF4081u : 0xFF00E5FFu;
            drawDisc(px, w, h, a.pos.x * w, a.pos.y * h, a.selected ? 4.0f : 3.0f, anchorColor);
            if (!a.selected && !p.selected) continue;
            V2 in = a.pos + a.inHandle;
            V2 out = a.pos + a.outHandle;
            drawLine(px, w, h, in.x * w, in.y * h, a.pos.x * w, a.pos.y * h, 0xFF8BC34Au, 1.0f);
            drawLine(px, w, h, a.pos.x * w, a.pos.y * h, out.x * w, out.y * h, 0xFF8BC34Au, 1.0f);
            drawDisc(px, w, h, in.x * w, in.y * h, 2.0f, 0xFFFFEB3Bu);
            drawDisc(px, w, h, out.x * w, out.y * h, 2.0f, 0xFFFFEB3Bu);
        }
    }
}

// Maps normalised paper coordinates into viewport pixels for the unbounded
// workspace. (a,b,c,d,e,f) is the combined paper->screen affine transform and
// stroke converts a paper-normalised width into a viewport-normalised width.
struct ViewMap {
    float a, b, c, d, e, f;
    float stroke;
    int bw, bh;
};

Anchor mapAnchor(const Anchor& in, const ViewMap& m) {
    Anchor out = in;
    out.pos = V2{
        (m.a * in.pos.x + m.c * in.pos.y + m.e) / static_cast<float>(m.bw),
        (m.b * in.pos.x + m.d * in.pos.y + m.f) / static_cast<float>(m.bh)
    };
    out.inHandle = V2{
        (m.a * in.inHandle.x + m.c * in.inHandle.y) / static_cast<float>(m.bw),
        (m.b * in.inHandle.x + m.d * in.inHandle.y) / static_cast<float>(m.bh)
    };
    out.outHandle = V2{
        (m.a * in.outHandle.x + m.c * in.outHandle.y) / static_cast<float>(m.bw),
        (m.b * in.outHandle.x + m.d * in.outHandle.y) / static_cast<float>(m.bh)
    };
    out.width = in.width * m.stroke;
    return out;
}

// Affine 2D map: x' = a*x + c*y + e, y' = b*x + d*y + f. Layer transforms
// compose up the parent chain, so moving a group moves everything in it.
struct Aff {
    float a = 1.0f, b = 0.0f, c = 0.0f, d = 1.0f, e = 0.0f, f = 0.0f;
    V2 apply(V2 p) const { return V2{a * p.x + c * p.y + e, b * p.x + d * p.y + f}; }
    V2 applyVector(V2 v) const { return V2{a * v.x + c * v.y, b * v.x + d * v.y}; }
};

Aff affCompose(const Aff& p, const Aff& q);

// Values added on top of a layer's channels by smart-bone actions.
struct ChannelOffsets {
    // Sized for CH_BONE_SET: smartOffsetsFor loops ch <= CH_SCALE_Y and
    // indexed one past the old CH_COUNT-sized array (UB, caught by the
    // host benchmark segfaulting where the phone build survived).
    float add[CH_SCALE_Y + 1] = {0.0f};
};

ChannelOffsets smartOffsetsFor(int layerId, int frame);

Aff layerLocalAff(const Layer& l, int frame, const ChannelOffsets& off) {
    float k = layerChannel(l, CH_SCALE, frame) + off.add[CH_SCALE];
    float kx = k * (layerChannel(l, CH_SCALE_X, frame) + off.add[CH_SCALE_X]);
    float ky = k * (layerChannel(l, CH_SCALE_Y, frame) + off.add[CH_SCALE_Y]);
    float rot = layerChannel(l, CH_ROT, frame) + off.add[CH_ROT];
    float shear = layerChannel(l, CH_SHEAR, frame) + off.add[CH_SHEAR];
    float ox = layerChannel(l, CH_ORIGIN_X, frame) + off.add[CH_ORIGIN_X];
    float oy = layerChannel(l, CH_ORIGIN_Y, frame) + off.add[CH_ORIGIN_Y];
    float tx = layerChannel(l, CH_TX, frame) + off.add[CH_TX];
    float ty = layerChannel(l, CH_TY, frame) + off.add[CH_TY];
    float c = std::cos(rot), s = std::sin(rot);
    Aff sh;                       // shear along x by y
    sh.c = shear;
    Aff rs;                       // rotate then scale (non-uniform allowed)
    rs.a = c * kx; rs.b = s * kx;
    rs.c = -s * ky; rs.d = c * ky;
    Aff fl;                       // mirror around the origin
    fl.a = l.flipH ? -1.0f : 1.0f;
    fl.d = l.flipV ? -1.0f : 1.0f;
    Aff linear = affCompose(fl, affCompose(rs, sh));
    Aff m = linear;
    m.e = ox + tx - (m.a * ox + m.c * oy);
    m.f = oy + ty - (m.b * ox + m.d * oy);
    return m;
}

// p after q: q is applied first, then p.
Aff affCompose(const Aff& p, const Aff& q) {
    Aff r;
    r.a = p.a * q.a + p.c * q.b;
    r.b = p.b * q.a + p.d * q.b;
    r.c = p.a * q.c + p.c * q.d;
    r.d = p.b * q.c + p.d * q.d;
    r.e = p.a * q.e + p.c * q.f + p.e;
    r.f = p.b * q.e + p.d * q.f + p.f;
    return r;
}

// Total Z of a layer and its ancestors. Z is normalised paper depth: positive
// moves away from the viewer (smaller), negative toward it (larger), which
// keeps X right, Y down, Z into the screen a right-handed system.
float layerDepthZ(int id, int frame) {
    float z = 0.0f;
    int cur = id;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        ChannelOffsets off = smartOffsetsFor(cur, frame);
        z += layerChannel(g.layers[cur], CH_Z, frame) + off.add[CH_Z];
        cur = g.layers[cur].parent;
    }
    return z;
}

float cameraValue(const Camera& cam, int ch, int frame);
void rotateAffBasis(Aff& m, float angle);
Aff layerWorldAff(int id, int frame);
Aff affInverse(const Aff& m);
Aff bonePoseWorld(const std::vector<Bone>& bones, int index, int frame, int guard);
float particleRand(int seed, int k, int salt);

// Perspective projection about the paper centre, the way a camera at Z = 0
// would see a layer sitting at depth z. With no pan/tilt this is the plain
// scale 1 / (1 + z). Pan and tilt rotate the camera: the layer's centre is
// rotated by (pan, tilt) and projected, and its axes are foreshortened by
// cos(pan) / cos(tilt), so deeper layers travel further when the camera
// turns — the parallax Moho's 2.5D camera produces. The projection is
// linearised about the paper centre, which keeps every layer an affine.
Aff perspectiveAff(float z, float pan, float tilt) {
    pan = std::max(-1.4f, std::min(1.4f, pan));
    tilt = std::max(-1.4f, std::min(1.4f, tilt));
    float cp = std::cos(pan), sp = std::sin(pan);
    float ct = std::cos(tilt), st = std::sin(tilt);
    float denom = std::max(0.05f, std::min(20.0f, 1.0f + z * cp * ct));
    float p = 1.0f / denom;
    Aff a;
    a.a = cp * p;
    a.b = sp * st * p;
    a.c = 0.0f;
    a.d = ct * p;
    float cx = 0.5f + z * sp * p;
    float cy = 0.5f - z * cp * st * p;
    a.e = cx - (a.a * 0.5f + a.c * 0.5f);
    a.f = cy - (a.b * 0.5f + a.d * 0.5f);
    return a;
}

// World transform of a layer: its own transform composed with every parent's,
// then the perspective projection for its depth.
int g_followDepth = 0;

// World point + tangent angle at parameter u along the first path of the
// target layer at this frame. Returns false when the target has no path.
bool followCurvePoint(int targetId, int frame, float u, V2& outPoint, float& outAngle) {
    if (targetId < 0 || targetId >= static_cast<int>(g.layers.size())) return false;
    if (frame < 0 || frame >= static_cast<int>(g.frames.size())) return false;
    const Frame& fr = g.frames[frame];
    const Path* path = nullptr;
    for (const Path& p : fr.paths) {
        if (p.layerId != targetId || p.anchors.size() < 2) continue;
        path = &p;
        break;
    }
    if (!path) return false;
    std::vector<V2> pts = samplePath(*path);
    if (pts.size() < 2) return false;
    float total = 0.0f;
    for (size_t i = 1; i < pts.size(); ++i) total += std::hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y);
    if (total < 1e-9f) return false;
    float want = std::max(0.0f, std::min(1.0f, u)) * total;
    V2 local = pts.front();
    V2 tangent{1.0f, 0.0f};
    float walked = 0.0f;
    for (size_t i = 1; i < pts.size(); ++i) {
        float seg = std::hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y);
        if (walked + seg >= want && seg > 1e-9f) {
            float t = (want - walked) / seg;
            local = V2{pts[i - 1].x + (pts[i].x - pts[i - 1].x) * t,
                       pts[i - 1].y + (pts[i].y - pts[i - 1].y) * t};
            tangent = V2{pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y};
            break;
        }
        walked += seg;
        local = pts[i];
        tangent = V2{pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y};
    }
    if (g_followDepth > 6) return false;
    ++g_followDepth;
    Aff tw = layerWorldAff(targetId, frame);
    --g_followDepth;
    outPoint = tw.apply(local);
    V2 ahead = tw.apply(V2{local.x + tangent.x, local.y + tangent.y});
    outAngle = std::atan2(ahead.y - outPoint.y, ahead.x - outPoint.x);
    return true;
}

Aff layerWorldAff(int id, int frame) {
    Aff m;
    int cur = id;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    bool first = true;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        Aff own = layerLocalAff(g.layers[cur], frame, smartOffsetsFor(cur, frame));
        // Follow-curve: pin this layer's pivot to its curve point (in parent
        // space), aligning to the tangent when requested.
        if (cur == id && ((g.layers[cur].followLayer >= 0 &&
                g.layers[cur].followLayer != id) ||
               (g.layers[cur].followBone >= 0 &&
                g.layers[cur].followBoneLayer != id))) {
            const Layer& self = g.layers[cur];
            V2 worldPt; float worldAng = 0.0f;
            bool haveFollow = false;
            if (self.followBone >= 0) {
                int ol = self.followBoneLayer;
                if (ol >= 0 && ol < static_cast<int>(g.layers.size()) &&
                    self.followBone <
                        static_cast<int>(g.layers[ol].bones.size()) &&
                    g_followDepth <= 6) {
                    ++g_followDepth;
                    Aff bp = bonePoseWorld(g.layers[ol].bones, self.followBone, frame, 0);
                    Aff ow = layerWorldAff(ol, frame);
                    --g_followDepth;
                    V2 lp = bp.apply(V2{0.0f, 0.0f});
                    worldPt = ow.apply(lp);
                    V2 ahead = ow.apply(bp.apply(V2{1.0f, 0.0f}));
                    worldAng = std::atan2(ahead.y - worldPt.y, ahead.x - worldPt.x);
                    haveFollow = true;
                }
            } else if (followCurvePoint(self.followLayer, frame, self.followU,
                                 worldPt, worldAng)) {
                haveFollow = true;
            }
            if (haveFollow) {
                Aff chain;
                int c2 = self.parent;
                int guard2 = 0;
                bool first2 = true;
                while (c2 >= 0 && c2 < static_cast<int>(g.layers.size()) &&
                       guard2++ < limit) {
                    Aff own2 = layerLocalAff(g.layers[c2], frame,
                        smartOffsetsFor(c2, frame));
                    chain = first2 ? own2 : affCompose(own2, chain);
                    first2 = false;
                    c2 = g.layers[c2].parent;
                }
                ChannelOffsets off = smartOffsetsFor(cur, frame);
                V2 pivot{layerChannel(self, CH_ORIGIN_X, frame) + off.add[CH_ORIGIN_X],
                         layerChannel(self, CH_ORIGIN_Y, frame) + off.add[CH_ORIGIN_Y]};
                if (self.followRotate && !first2) {
                    float have = std::atan2(own.b, own.a);
                    float want = worldAng - std::atan2(chain.b, chain.a);
                    float delta = want - have;
                    const float pi = 3.14159265f;
                    while (delta > pi) delta -= 2.0f * pi;
                    while (delta < -pi) delta += 2.0f * pi;
                    rotateAffBasis(own, delta);
                }
                V2 pivotNow = own.apply(pivot);
                V2 inParent = first2 ? worldPt : affInverse(chain).apply(worldPt);
                if (!self.followLockX) own.e += inParent.x - pivotNow.x;
                if (!self.followLockY) own.f += inParent.y - pivotNow.y;
            }
        }
        m = first ? own : affCompose(own, m);
        first = false;
        cur = g.layers[cur].parent;
    }
    return affCompose(perspectiveAff(layerDepthZ(id, frame),
        cameraValue(g.camera, 4, frame), cameraValue(g.camera, 5, frame)), m);
}

// Camera channels: x, y, zoom, rotation, pan, tilt. A missing key falls
// back to the rest value, and zoom is clamped so the matrix never degenerates.
float cameraValue(const Camera& cam, int ch, int frame) {
    if (ch < 0 || ch > 5) return 0.0f;
    return evalKeyTrack(cam.keys[ch], cam.base[ch], frame);
}

// paper -> camera view. Default (0,0,1,0) is the identity, so projects
// without camera keys render exactly as before.
Aff cameraAff(const Camera& cam, int frame) {
    float x = cameraValue(cam, 0, frame);
    float y = cameraValue(cam, 1, frame);
    if (g.cameraShake > 0.0f) {
        x += g.cameraShake * (particleRand(987654321, frame, 11) - 0.5f) * 2.0f;
        y += g.cameraShake * (particleRand(987654321, frame, 22) - 0.5f) * 2.0f;
    }
    float zoom = std::max(0.05f, std::min(20.0f, cameraValue(cam, 2, frame)));
    float rot = cameraValue(cam, 3, frame);
    Aff m;
    float c = std::cos(-rot) * zoom;
    float sn = std::sin(-rot) * zoom;
    m.a = c;
    m.b = sn;
    m.c = -sn;
    m.d = c;
    float cx = 0.5f + x;
    float cy = 0.5f + y;
    m.e = 0.5f - (m.a * cx + m.c * cy);
    m.f = 0.5f - (m.b * cx + m.d * cy);
    return m;
}

// Folds the camera into a paper -> pixel mapping. The editor already includes
// it in its view matrix; the flat renders (thumbnail, MP4 export) need it here
// so the video matches what the canvas shows.
ViewMap applyCameraToView(const ViewMap& base, const Camera& cam, int frame) {
    Aff c = cameraAff(cam, frame);
    ViewMap m = base;
    m.a = base.a * c.a + base.c * c.b;
    m.b = base.b * c.a + base.d * c.b;
    m.c = base.a * c.c + base.c * c.d;
    m.d = base.b * c.c + base.d * c.d;
    m.e = base.a * c.e + base.c * c.f + base.e;
    m.f = base.b * c.e + base.d * c.f + base.f;
    float zoom = std::sqrt(std::abs(c.a * c.d - c.b * c.c));
    if (zoom > 1e-4f) m.stroke = base.stroke * zoom;
    return m;
}

// The child a switch layer shows at a frame: -1 when it has none. Children
// are taken in layer order, like Moho's switch list.
int switchActiveChild(int switchId, int frame) {
    if (switchId < 0 || switchId >= static_cast<int>(g.layers.size())) return -1;
    const Layer& sw = g.layers[switchId];
    int count = 0;
    for (const Layer& l : g.layers) if (l.parent == switchId) ++count;
    if (count == 0) return -1;
    ChannelOffsets off = smartOffsetsFor(switchId, frame);
    int value = static_cast<int>(std::lround(
        layerChannel(sw, CH_SWITCH, frame) + off.add[CH_SWITCH]));
    value = std::max(0, std::min(count - 1, value));
    int seen = 0;
    for (int i = 0; i < static_cast<int>(g.layers.size()); ++i) {
        if (g.layers[i].parent != switchId) continue;
        if (seen++ == value) return i;
    }
    return -1;
}

// Child names of a switch in the order the switch indexes them.
std::vector<std::string> switchChildOrder(int parentId) {
    std::vector<std::string> names;
    if (parentId < 0 || parentId >= static_cast<int>(g.layers.size())) return names;
    for (const Layer& l : g.layers)
        if (l.parent == parentId) names.push_back(l.name);
    return names;
}

// A switch key stores an index into the child list, but the artist thinks in
// names (Moho stores the child's name on the channel). When the children are
// reordered, deleted or reparented, each stored index is rewritten so every
// key still selects the same child instead of whichever shape landed there.
void remapSwitchChildKeys(int parentId, const std::vector<std::string>& before) {
    if (parentId < 0 || parentId >= static_cast<int>(g.layers.size())) return;
    Layer& sw = g.layers[parentId];
    if (!sw.isSwitch || before.empty()) return;
    std::vector<std::string> after = switchChildOrder(parentId);
    if (after.empty()) return;
    auto follow = [&](float value) -> float {
        int idx = static_cast<int>(std::lround(value));
        if (idx < 0 || idx >= static_cast<int>(before.size())) return value;
        const std::string& name = before[idx];
        for (size_t i = 0; i < after.size(); ++i)
            if (after[i] == name) return static_cast<float>(i);
        // The child is gone (it was deleted): keep the value inside the list.
        float last = static_cast<float>(after.size() - 1);
        return std::min(last, std::max(0.0f, value));
    };
    for (Key& k : sw.switchKeys) k.value = follow(k.value);
    sw.switchBase = static_cast<int>(std::lround(follow(static_cast<float>(sw.switchBase))));
    // NOTE: no base[CH_SWITCH] write -- base[] has CH_COUNT slots and
    // channelBase() returns switchBase directly for CH_SWITCH (the old
    // write overflowed into the adjacent keys array: native crashes
    // when switch layers were reordered or deleted).
}

bool layerVisibleAt(int id, int frame) {
    int cur = id;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        const Layer& l = g.layers[cur];
        bool vis = l.visible;
        if (!l.keys[CH_VISIBLE].empty()) {
            ChannelOffsets off = smartOffsetsFor(cur, frame);
            vis = layerChannel(l, CH_VISIBLE, frame) + off.add[CH_VISIBLE] >= 0.5f;
        }
        if (!vis) return false;
        // Inside a switch only the active alternative is visible.
        int parent = l.parent;
        if (parent >= 0 && g.layers[parent].isSwitch &&
            switchActiveChild(parent, frame) != cur) return false;
        cur = parent;
    }
    return true;
}

// Opacity multiplies down the hierarchy, as in a group.
float layerOpacityAt(int id, int frame) {
    float op = 1.0f;
    int cur = id;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        ChannelOffsets off = smartOffsetsFor(cur, frame);
        op *= std::max(0.0f, std::min(1.0f,
            layerChannel(g.layers[cur], CH_OPACITY, frame) + off.add[CH_OPACITY]));
        cur = g.layers[cur].parent;
    }
    return std::max(0.0f, std::min(1.0f, op));
}


// ---------------------------------------------------------------------------
// Bones. A skeleton belongs to a layer and deforms that layer's artwork and
// everything under it. Binding is automatic: a point is pulled by every bone
// whose influence radius reaches it, weighted by distance, which is the same
// idea as Moho's flexible bind.
// ---------------------------------------------------------------------------

Aff affInverse(const Aff& m) {
    float det = m.a * m.d - m.b * m.c;
    Aff out;
    if (std::abs(det) < 1e-9f) return out;
    float inv = 1.0f / det;
    out.a = m.d * inv;
    out.b = -m.b * inv;
    out.c = -m.c * inv;
    out.d = m.a * inv;
    out.e = -(out.a * m.e + out.c * m.f);
    out.f = -(out.b * m.e + out.d * m.f);
    return out;
}

float boneValue(const Bone& b, int ch, int frame) {
    if (ch == 0) return evalKeyTrack(b.keys[0], b.baseAngle, frame);
    if (ch == 1) return evalKeyTrack(b.keys[1], b.baseX, frame);
    if (ch == 2) return evalKeyTrack(b.keys[2], b.baseY, frame);
    if (ch == 4) return evalKeyTrack(b.keys[4], b.baseScaleX, frame);
    if (ch == 5) return evalKeyTrack(b.keys[5], b.baseScaleY, frame);
    return evalKeyTrack(b.keys[3], b.baseScale, frame);
}

// Piecewise value of a sorted key track at an arbitrary (sub)frame.
template <typename K>
float trackValueAt(const std::vector<K>& keys, float frame) {
    if (keys.empty()) return 0.0f;
    if (frame <= keys.front().frame) return keys.front().value;
    if (frame >= keys.back().frame) return keys.back().value;
    for (size_t i = 1; i < keys.size(); ++i) {
        if (frame > keys[i].frame) continue;
        const K& a = keys[i - 1];
        const K& b = keys[i];
        if (b.frame == a.frame) return b.value;
        float t = (frame - a.frame) / (b.frame - a.frame);
        if (a.interp == INTERP_HOLD) return a.value;
        if (a.interp == INTERP_LINEAR) return a.value + (b.value - a.value) * t;
        return a.value + (b.value - a.value) * smoothStep(t);
    }
    return keys.back().value;
}

// The action frame a smart bone's current angle points at. Moho's scripts
// search the bone's angle track inside the action for the angle (with a
// sub-frame), which is exactly what this does.
float smartActionFrame(const Action& act, int ownerLayer, int boneIndex, float angle) {
    std::vector<Key> track;
    for (const ActionKey& k : act.keys) {
        if (k.layer != ownerLayer || k.bone != boneIndex || k.channel != 0) continue;
        Key key;
        key.frame = k.frame;
        key.value = k.value;
        key.interp = k.interp;
        track.push_back(key);
    }
    if (track.empty()) return -1.0f;
    std::sort(track.begin(), track.end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
    float defAngle = trackValueAt(track, 0.0f);
    if (std::abs(angle - defAngle) < 1e-6f) return 0.0f;
    for (size_t i = 1; i < track.size(); ++i) {
        float a = track[i - 1].value;
        float b = track[i].value;
        if ((b - angle) * (a - angle) <= 0.0f && std::abs(b - a) > 1e-9f) {
            float t = (angle - a) / (b - a);
            return track[i - 1].frame + t * (track[i].frame - track[i - 1].frame);
        }
    }
    // Past the ends the nearest key wins, as in the reference implementation.
    return angle < track.front().value ? static_cast<float>(track.front().frame)
                                       : static_cast<float>(track.back().frame);
}

// How much one channel of one layer changes at action frame [af], relative to
// the action's frame 0. That relative value is what the smart bone adds.
float actionChannelOffset(const Action& act, int layerId, int ch, float af) {
    std::vector<Key> track;
    for (const ActionKey& k : act.keys) {
        if (k.bone >= 0 || k.layer != layerId || k.channel != ch) continue;
        Key key;
        key.frame = k.frame;
        key.value = k.value;
        key.interp = k.interp;
        track.push_back(key);
    }
    if (track.empty()) return 0.0f;
    std::sort(track.begin(), track.end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
    return trackValueAt(track, af) - trackValueAt(track, 0.0f);
}

// Offsets contributed to a layer by every smart bone on it or above it.
ChannelOffsets smartOffsetsFor(int layerId, int frame) {
    ChannelOffsets out;
    int cur = layerId;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        const std::vector<Bone>& bones = g.layers[cur].bones;
        for (int bi = 0; bi < static_cast<int>(bones.size()); ++bi) {
            const Bone& b = bones[bi];
            if (b.smartAction < 0 || b.smartAction >= static_cast<int>(g.actions.size()))
                continue;
            const Action& act = g.actions[b.smartAction];
            float af = smartActionFrame(act, cur, bi, boneValue(b, 0, frame));
            if (af < 0.0f) continue;
            for (int ch = 0; ch <= CH_SCALE_Y; ++ch)
                out.add[ch] += actionChannelOffset(act, layerId, ch, af);
        }
        cur = g.layers[cur].parent;
    }
    return out;
}

Aff boneRestLocal(const Bone& b) {
    Aff m;
    float c = std::cos(b.restAngle), s = std::sin(b.restAngle);
    m.a = c; m.b = s; m.c = -s; m.d = c;
    m.e = b.head.x; m.f = b.head.y;
    return m;
}

// Evaluates the local bone matrix, optionally replacing channels with values
// produced by Action constraints (ovr/ovrSet, one entry per channel).
Aff bonePoseLocalVals(const Bone& b, int frame, const float* ovr, const char* ovrSet) {
    float v[6];
    for (int ch = 0; ch < 6; ++ch) {
        v[ch] = boneValue(b, ch, frame);
        if (ovr && ovrSet && ovrSet[ch]) v[ch] = ovr[ch];
    }
    float delta = v[0];
    if (b.constraints)
        delta = std::max(b.minAngle, std::min(b.maxAngle, delta));
    float angle = b.restAngle + delta;
    float scale = std::max(0.01f, v[3]);
    // Non-uniform squash: scaleX scales along the bone, scaleY across it.
    float sx = scale * v[4];
    float sy = scale * v[5];
    Aff m;
    float ca = std::cos(angle), sa = std::sin(angle);
    m.a = ca * sx; m.b = sa * sx; m.c = -sa * sy; m.d = ca * sy;
    m.e = b.head.x + v[1];
    m.f = b.head.y + v[2];
    return m;
}

Aff bonePoseLocal(const Bone& b, int frame) {
    return bonePoseLocalVals(b, frame, nullptr, nullptr);
}

Aff boneRestWorld(const std::vector<Bone>& bones, int index, int guard = 0) {
    if (index < 0 || index >= static_cast<int>(bones.size())) return Aff();
    if (guard > static_cast<int>(bones.size())) return Aff();
    const Bone& b = bones[index];
    Aff local = boneRestLocal(b);
    if (b.parent >= 0 && b.parent < static_cast<int>(bones.size()) && b.parent != index)
        return affCompose(boneRestWorld(bones, b.parent, guard + 1), local);
    return local;
}

// Rotates the basis of an affine (keeping its translation), used to add the
// angle-control offset and to cancel a parent's swing for a fixed-angle bone.
void rotateAffBasis(Aff& m, float angle) {
    float ca = std::cos(angle);
    float sa = std::sin(angle);
    float a = m.a, b = m.b, c = m.c, d = m.d;
    m.a = ca * a - sa * b;
    m.b = sa * a + ca * b;
    m.c = ca * c - sa * d;
    m.d = sa * c + ca * d;
}

// Control parents (ae_utilities.lua GetBoneMatrix): angle, position and
// scale each gain the control bone's channel change since frame 0, scaled
// and optionally delayed. Only the control bone's own channels are read,
// exactly as the script reads fAnimAngle/fAnimPos/fAnimScale.
void applyControlParents(const Bone& b, const std::vector<Bone>& bones,
                         Aff& local, int index, int frame) {
    int n = static_cast<int>(bones.size());
    int sample = std::max(0, frame - b.angleControlDelay);
    if (b.angleControlParent >= 0 && b.angleControlParent < n &&
        b.angleControlParent != index) {
        float adj = (boneValue(bones[b.angleControlParent], 0, sample) -
                     boneValue(bones[b.angleControlParent], 0, 0)) * b.angleControlScale;
        if (std::abs(adj) > 1e-9f) rotateAffBasis(local, adj);
    }
    if (b.posControlParent >= 0 && b.posControlParent < n &&
        b.posControlParent != index) {
        local.e += (boneValue(bones[b.posControlParent], 1, sample) -
                    boneValue(bones[b.posControlParent], 1, 0)) * b.posControlScale;
        local.f += (boneValue(bones[b.posControlParent], 2, sample) -
                    boneValue(bones[b.posControlParent], 2, 0)) * b.posControlScale;
    }
    if (b.scaleControlParent >= 0 && b.scaleControlParent < n &&
        b.scaleControlParent != index) {
        float mult = 1.0f + (boneValue(bones[b.scaleControlParent], 3, sample) -
                             boneValue(bones[b.scaleControlParent], 3, 0)) *
                            b.scaleControlScale;
        mult = std::max(0.01f, mult);
        local.a *= mult; local.b *= mult; local.c *= mult; local.d *= mult;
    }
}

Aff bonePoseWorld(const std::vector<Bone>& bones, int index, int frame, int guard = 0) {
    if (index < 0 || index >= static_cast<int>(bones.size())) return Aff();
    if (guard > static_cast<int>(bones.size())) return Aff();
    const Bone& b = bones[index];
    Aff local = bonePoseLocal(b, frame);
    applyControlParents(b, bones, local, index, frame);
    Aff parent;
    if (b.parent >= 0 && b.parent < static_cast<int>(bones.size()) && b.parent != index)
        parent = bonePoseWorld(bones, b.parent, frame, guard + 1);

    // Fixed angle (ae_utilities.lua GetGlobalBonePRS): subtract how far the
    // parent chain has rotated away from rest, so this bone keeps its rest
    // world direction while still honouring its own keyed angle.
    if (b.fixedAngle && b.parent >= 0 && b.parent < static_cast<int>(bones.size()) &&
        b.parent != index) {
        Aff restParent = boneRestWorld(bones, b.parent, guard + 1);
        float adj = std::atan2(parent.b, parent.a) - std::atan2(restParent.b, restParent.a);
        const float pi = 3.14159265f;
        while (adj > pi) adj -= 2.0f * pi;
        while (adj < -pi) adj += 2.0f * pi;
        if (std::abs(adj) > 1e-9f) rotateAffBasis(local, -adj);
    }

    // Target bone: point at the target's posed head, overriding the keyed
    // angle. Animation then lives on the target, as in Moho's aim constraint.
    if (b.targetBone >= 0 && b.targetBone < static_cast<int>(bones.size()) &&
        b.targetBone != index && guard < static_cast<int>(bones.size())) {
        Aff target = bonePoseWorld(bones, b.targetBone, frame, guard + 1);
        V2 head = parent.apply(V2{local.e, local.f});
        V2 targetHead{target.e, target.f};
        float dx = targetHead.x - head.x, dy = targetHead.y - head.y;
        if (std::hypot(dx, dy) > 1e-6f) {
            float worldAngle = std::atan2(dy, dx);
            float parentAngle = std::atan2(parent.b, parent.a);
            float scale = std::sqrt(std::abs(local.a * local.d - local.b * local.c));
            if (!(scale > 1e-6f)) scale = 1.0f;
            float c = std::cos(worldAngle - parentAngle) * scale;
            float sn = std::sin(worldAngle - parentAngle) * scale;
            local.a = c; local.b = sn; local.c = -sn; local.d = c;
        }
    }
    return affCompose(parent, local);
}

float distanceToSegmentV2(V2 p, V2 a, V2 b) {
    float dx = b.x - a.x, dy = b.y - a.y;
    float len2 = dx * dx + dy * dy;
    float t = 0.0f;
    if (len2 > 1e-12f)
        t = std::max(0.0f, std::min(1.0f,
            ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2));
    float px = a.x + t * dx - p.x, py = a.y + t * dy - p.y;
    return std::sqrt(px * px + py * py);
}

// Per-bone skinning matrices for one skeleton at one frame.
struct BoneRig {
    const std::vector<Bone>* bones = nullptr;
    int activeSet = 0;
    std::vector<Aff> skin;
    std::vector<V2> headRest, tailRest;
    // Sin/cos of each skin matrix angle, computed once per build so the
    // per-anchor scale compensation needs no atan2/sin/cos calls.
    std::vector<float> skinSin, skinCos;
    std::vector<float> skinScaleX, skinScaleY;
    // Bendy bones: per-bone samples along the deformed centreline (empty for
    // rigid bones). Parallel sin/cos/scale arrays keep the per-point path
    // free of atan2/sin/cos.
    std::vector<std::vector<Aff>> bend;
    std::vector<std::vector<float>> bendSin, bendCos, bendScaleX, bendScaleY;
    bool hasBend = false;

    void build(const std::vector<Bone>& list, int frame, int set, int ownerLayer = -1) {
        bones = &list;
        activeSet = set;
        int n = static_cast<int>(list.size());
        skin.assign(n, Aff());
        headRest.assign(n, V2());
        tailRest.assign(n, V2());
        skinSin.assign(n, 0.0f);
        skinScaleX.assign(n, 1.0f);
        skinScaleY.assign(n, 1.0f);
        skinCos.assign(n, 1.0f);
        bend.assign(n, {});
        bendSin.assign(n, {});
        bendCos.assign(n, {});
        bendScaleX.assign(n, {});
        bendScaleY.assign(n, {});
        hasBend = false;
        if (n == 0) return;
        // Action constraints: each driver channel value maps onto an action
        // frame range; the action's bone channels for this layer are blended
        // into per-bone channel overrides before the pose is evaluated.
        std::vector<std::vector<float>> ovr(
            static_cast<size_t>(n), std::vector<float>(6, 0.0f));
        std::vector<std::vector<char>> ovrSet(
            static_cast<size_t>(n), std::vector<char>(6, 0));
        if (ownerLayer >= 0) {
            for (int i = 0; i < n; ++i) {
                for (const BoneActionConstraint& ac : list[i].actionCons) {
                    if (ac.action < 0 || ac.action >= static_cast<int>(g.actions.size()))
                        continue;
                    const Action& act = g.actions[ac.action];
                    float dv = boneValue(list[i], ac.channel, frame);
                    float span = ac.rangeMax - ac.rangeMin;
                    float t = span > 1e-9f ? (dv - ac.rangeMin) / span : 0.0f;
                    t = std::max(0.0f, std::min(1.0f, t));
                    float af = static_cast<float>(ac.frameStart) +
                        t * static_cast<float>(ac.frameEnd - ac.frameStart);
                    std::map<std::pair<int, int>, std::vector<Key>> groups;
                    for (const ActionKey& k : act.keys) {
                        if (k.bone < 0 || k.layer != ownerLayer) continue;
                        if (k.channel < 0 || k.channel >= 6) continue;
                        groups[{k.bone, k.channel}].push_back(
                            Key{k.frame, k.value, k.interp});
                    }
                    float inf = std::max(0.0f, std::min(1.0f, ac.influence));
                    for (auto& gr : groups) {
                        std::vector<Key>& track = gr.second;
                        std::sort(track.begin(), track.end(),
                            [](const Key& a, const Key& b) { return a.frame < b.frame; });
                        float val = trackValueAt(track, af);
                        int b2 = gr.first.first, ch2 = gr.first.second;
                        if (b2 < 0 || b2 >= n) continue;
                        float cur = ovrSet[b2][ch2] ? ovr[b2][ch2]
                                                   : boneValue(list[b2], ch2, frame);
                        ovr[b2][ch2] = cur + (val - cur) * inf;
                        ovrSet[b2][ch2] = 1;
                    }
                }
            }
        }
        // Memoised rest/pose worlds: the recursive helpers recompute every
        // ancestor for every bone (O(n^2)-O(n^3) on deep chains, per layer,
        // per frame). Each world is now composed exactly once per build.
        std::vector<Aff> restMemo(static_cast<size_t>(n));
        std::vector<Aff> poseMemo(static_cast<size_t>(n));
        std::vector<char> restState(static_cast<size_t>(n), 0);
        std::vector<char> poseState(static_cast<size_t>(n), 0);
        std::function<Aff(int)> restFor = [&](int i) -> Aff {
            if (i < 0 || i >= n) return Aff();
            if (restState[i] == 2) return restMemo[i];
            if (restState[i] == 1) return Aff();
            restState[i] = 1;
            const Bone& b = list[i];
            Aff res = boneRestLocal(b);
            if (b.parent >= 0 && b.parent < n && b.parent != i)
                res = affCompose(restFor(b.parent), res);
            restMemo[i] = res;
            restState[i] = 2;
            return res;
        };
        std::function<Aff(int)> poseFor = [&](int i) -> Aff {
            if (i < 0 || i >= n) return Aff();
            if (poseState[i] == 2) return poseMemo[i];
            if (poseState[i] == 1) return restFor(i);
            poseState[i] = 1;
            const Bone& b = list[i];
            Aff local = bonePoseLocalVals(b, frame, ovr[i].data(), ovrSet[i].data());
            applyControlParents(b, list, local, i, frame);
            bool hasParent = b.parent >= 0 && b.parent < n && b.parent != i;
            Aff parent;
            if (hasParent) parent = poseFor(b.parent);
            if (b.fixedAngle && hasParent) {
                Aff restParent = restFor(b.parent);
                float adj = std::atan2(parent.b, parent.a) -
                            std::atan2(restParent.b, restParent.a);
                const float pi = 3.14159265f;
                while (adj > pi) adj -= 2.0f * pi;
                while (adj < -pi) adj += 2.0f * pi;
                if (std::abs(adj) > 1e-9f) rotateAffBasis(local, -adj);
            }
            if (b.targetBone >= 0 && b.targetBone < n && b.targetBone != i &&
                poseState[b.targetBone] != 1) {
                Aff target = poseFor(b.targetBone);
                V2 head = parent.apply(V2{local.e, local.f});
                float dx = target.e - head.x, dy = target.f - head.y;
                if (std::hypot(dx, dy) > 1e-6f) {
                    float worldAngle = std::atan2(dy, dx);
                    float parentAngle = std::atan2(parent.b, parent.a);
                    float scale = std::sqrt(std::abs(
                        local.a * local.d - local.b * local.c));
                    if (!(scale > 1e-6f)) scale = 1.0f;
                    float c = std::cos(worldAngle - parentAngle) * scale;
                    float sn = std::sin(worldAngle - parentAngle) * scale;
                    local.a = c; local.b = sn; local.c = -sn; local.d = c;
                }
            }
            Aff res = affCompose(parent, local);
            poseMemo[i] = res;
            poseState[i] = 2;
            return res;
        };
        std::vector<Aff> poseWorlds(static_cast<size_t>(n));
        for (int i = 0; i < n; ++i) {
            Aff rest = restFor(i);
            Aff pose = poseFor(i);
            poseWorlds[i] = pose;
            skin[i] = affCompose(pose, affInverse(rest));
            headRest[i] = V2{rest.e, rest.f};
            tailRest[i] = rest.apply(V2{list[i].length, 0.0f});
            float len = std::hypot(skin[i].a, skin[i].b);
            if (len > 1e-9f) {
                skinSin[i] = skin[i].b / len;
                skinCos[i] = skin[i].a / len;
            }
            if (static_cast<int>(skinScaleX.size()) == n) {
                skinScaleX[i] = len;
                skinScaleY[i] = std::hypot(skin[i].c, skin[i].d);
            }
        }
        // Bendy bones: sample a curved centreline per bone (Blender bbone).
        // The curve runs head -> tail, bent toward the first child's posed
        // head when one exists (that is what a bbone in a chain follows),
        // shaped by easeIn/easeOut. Samples are stored as rest->pose affines.
        for (int i = 0; i < n; ++i) {
            const Bone& b = list[i];
            if (b.segments <= 1) continue;
            int segs = std::max(2, std::min(32, b.segments));
            V2 H{poseWorlds[i].e, poseWorlds[i].f};
            V2 Tt = poseWorlds[i].apply(V2{b.length, 0.0f});
            V2 C = (H + Tt) * 0.5f;
            for (int j = 0; j < n; ++j) {
                if (j != i && list[j].parent == i) {
                    C = V2{poseWorlds[j].e, poseWorlds[j].f};
                    break;
                }
            }
            V2 P1 = H + (C - H) * std::max(0.05f, b.easeIn);
            V2 P2 = Tt + (C - Tt) * std::max(0.05f, b.easeOut);
            V2 restH = headRest[i], restT = tailRest[i];
            V2 restDir{restT.x - restH.x, restT.y - restH.y};
            float restLen = std::hypot(restDir.x, restDir.y);
            float restAng = std::atan2(restDir.y, restDir.x);
            float poseSx = std::hypot(skin[i].a, skin[i].b);
            float poseSy = std::hypot(skin[i].c, skin[i].d);
            bend[i].resize(static_cast<size_t>(segs + 1));
            bendSin[i].resize(static_cast<size_t>(segs + 1));
            bendCos[i].resize(static_cast<size_t>(segs + 1));
            bendScaleX[i].resize(static_cast<size_t>(segs + 1));
            bendScaleY[i].resize(static_cast<size_t>(segs + 1));
            for (int k = 0; k <= segs; ++k) {
                float t = static_cast<float>(k) / static_cast<float>(segs);
                float mt = 1.0f - t;
                V2 pos{
                    H.x * mt * mt * mt + P1.x * 3.0f * mt * mt * t +
                        P2.x * 3.0f * mt * t * t + Tt.x * t * t * t,
                    H.y * mt * mt * mt + P1.y * 3.0f * mt * mt * t +
                        P2.y * 3.0f * mt * t * t + Tt.y * t * t * t};
                V2 tan{
                    (P1.x - H.x) * 3.0f * mt * mt + (P2.x - P1.x) * 6.0f * mt * t +
                        (Tt.x - P2.x) * 3.0f * t * t,
                    (P1.y - H.y) * 3.0f * mt * mt + (P2.y - P1.y) * 6.0f * mt * t +
                        (Tt.y - P2.y) * 3.0f * t * t};
                float ang = std::hypot(tan.x, tan.y) > 1e-9f
                    ? std::atan2(tan.y, tan.x) : restAng;
                float profX = b.scaleInX + (b.scaleOutX - b.scaleInX) * t;
                float profY = b.scaleInY + (b.scaleOutY - b.scaleInY) * t;
                float sx = poseSx * profX;
                float sy = poseSy * profY;
                Aff m;
                m.a = std::cos(ang) * sx; m.b = std::sin(ang) * sx;
                m.c = -std::sin(ang) * sy; m.d = std::cos(ang) * sy;
                V2 restPos{restH.x + restDir.x * t, restH.y + restDir.y * t};
                m.e = pos.x - (m.a * restPos.x + m.c * restPos.y);
                m.f = pos.y - (m.b * restPos.x + m.d * restPos.y);
                bend[i][k] = m;
                bendSin[i][k] = std::sin(ang);
                bendCos[i][k] = std::cos(ang);
                bendScaleX[i][k] = sx;
                bendScaleY[i][k] = sy;
            }
            hasBend = true;
            (void)restLen;
        }
    }

    // Parameter of a rest point along bone i, clamped to the bone.
    float bendT(int i, V2 p) const {
        V2 a = headRest[i], b = tailRest[i];
        float dx = b.x - a.x, dy = b.y - a.y;
        float len2 = dx * dx + dy * dy;
        if (len2 < 1e-12f) return 0.0f;
        float t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2;
        return std::max(0.0f, std::min(1.0f, t));
    }

    bool isBendy(int i) const {
        return i >= 0 && i < static_cast<int>(bend.size()) && !bend[i].empty();
    }

    // Interpolated bend sample (affine + angle sin/cos + scales) at t.
    void bendAt(int i, float t, Aff& outAff, float& outSin, float& outCos,
                float& outSx, float& outSy) const {
        const std::vector<Aff>& samples = bend[i];
        int segs = static_cast<int>(samples.size()) - 1;
        float ft = t * static_cast<float>(segs);
        int k = static_cast<int>(ft);
        if (k < 0) k = 0;
        if (k >= segs) k = segs - 1;
        float fr = ft - static_cast<float>(k);
        auto lerp = [fr](float a, float b) { return a + (b - a) * fr; };
        const Aff& A = samples[k];
        const Aff& B = samples[k + 1];
        outAff.a = lerp(A.a, B.a); outAff.b = lerp(A.b, B.b);
        outAff.c = lerp(A.c, B.c); outAff.d = lerp(A.d, B.d);
        outAff.e = lerp(A.e, B.e); outAff.f = lerp(A.f, B.f);
        outSin = lerp(bendSin[i][k], bendSin[i][k + 1]);
        outCos = lerp(bendCos[i][k], bendCos[i][k + 1]);
        outSx = lerp(bendScaleX[i][k], bendScaleX[i][k + 1]);
        outSy = lerp(bendScaleY[i][k], bendScaleY[i][k + 1]);
    }

    int count() const { return bones ? static_cast<int>(bones->size()) : 0; }

    // Only the active Vitruvian set deforms; a negative set means all of them.
    bool isActive(int i) const {
        if (!bones || i < 0 || i >= count()) return false;
        return activeSet < 0 || (*bones)[i].set == activeSet;
    }

    float weights(V2 p, float* out) const {
        float total = 0.0f;
        for (int i = 0; i < count(); ++i) {
            if (!isActive(i)) { out[i] = 0.0f; continue; }
            float strength = (*bones)[i].strength;
            if (!(strength > 1e-4f)) { out[i] = 0.0f; continue; }
            // Squared segment distance first: most bones are outside most
            // points' influence, and those never need the square root.
            V2 a = headRest[i], b = tailRest[i];
            float dx = b.x - a.x, dy = b.y - a.y;
            float len2 = dx * dx + dy * dy;
            float t = len2 > 1e-12f
                ? std::max(0.0f, std::min(1.0f,
                    ((p.x - a.x) * dx + (p.y - a.y) * dy) / len2)) : 0.0f;
            float ex = a.x + t * dx - p.x, ey = a.y + t * dy - p.y;
            float d2 = ex * ex + ey * ey;
            if (d2 >= strength * strength) { out[i] = 0.0f; continue; }
            float w = 1.0f - std::sqrt(d2) / strength;
            w *= w;
            out[i] = w;
            total += w;
        }
        return total;
    }

};

// Deformed lattice grid ready for sampling (see Lattice above). Points are in
// the layer's own space, so the warp runs after skinning and before the layer
// transform, exactly like Blender's modifier order for GP + Lattice.
struct LatticeWarp {
    bool active = false;
    int cols = 0, rows = 0;
    float x0 = 0.0f, y0 = 0.0f, x1 = 1.0f, y1 = 1.0f;
    int interp = 0, outside = 0;
    std::vector<V2> posed;

    V2 at(int ix, int iy) const { return posed[static_cast<size_t>(iy * cols + ix)]; }

    V2 warp(V2 p) const {
        if (!active || posed.empty() || cols < 2 || rows < 2) return p;
        float u = (x1 > x0) ? (p.x - x0) / (x1 - x0) : 0.0f;
        float v = (y1 > y0) ? (p.y - y0) / (y1 - y0) : 0.0f;
        if (outside == 1 && (u < 0.0f || u > 1.0f || v < 0.0f || v > 1.0f)) return p;
        u = std::max(0.0f, std::min(1.0f, u));
        v = std::max(0.0f, std::min(1.0f, v));
        float gx = u * (cols - 1), gy = v * (rows - 1);
        int ix = std::min(static_cast<int>(gx), cols - 2);
        int iy = std::min(static_cast<int>(gy), rows - 2);
        if (ix < 0) ix = 0;
        if (iy < 0) iy = 0;
        float fx = gx - ix, fy = gy - iy;
        if (interp == 1 && cols >= 3 && rows >= 3) {
            auto w0 = [](float t, float a, float b, float c, float d) {
                float t2 = t * t, t3 = t2 * t;
                return 0.5f * (2.0f * b + (-a + c) * t +
                               (2.0f * a - 5.0f * b + 4.0f * c - d) * t2 +
                               (-a + 3.0f * b - 3.0f * c + d) * t3);
            };
            V2 colPts[4];
            for (int r = 0; r < 4; ++r) {
                int yy = std::max(0, std::min(rows - 1, iy - 1 + r));
                V2 a = at(std::max(0, std::min(cols - 1, ix - 1)), yy);
                V2 b = at(ix, yy);
                V2 c = at(ix + 1, yy);
                V2 d = at(std::min(cols - 1, ix + 2), yy);
                colPts[r] = V2{w0(fx, a.x, b.x, c.x, d.x), w0(fx, a.y, b.y, c.y, d.y)};
            }
            return V2{w0(fy, colPts[0].x, colPts[1].x, colPts[2].x, colPts[3].x),
                       w0(fy, colPts[0].y, colPts[1].y, colPts[2].y, colPts[3].y)};
        }
        V2 p00 = at(ix, iy), p10 = at(ix + 1, iy);
        V2 p01 = at(ix, iy + 1), p11 = at(ix + 1, iy + 1);
        V2 top{p00.x + (p10.x - p00.x) * fx, p00.y + (p10.y - p00.y) * fx};
        V2 bot{p01.x + (p11.x - p01.x) * fx, p01.y + (p11.y - p01.y) * fx};
        return V2{top.x + (bot.x - top.x) * fy, top.y + (bot.y - top.y) * fy};
    }
};

// Maps a layer's own coordinates into its skeleton owner's space, deforms,
// and maps back. Weights are computed once per anchor and reused for its
// handles, so a point and its Bezier handles always move together.
struct Skin {
    bool active = false;
    Aff toOwner;
    Aff fromOwner;
    BoneRig rig;
    // Point-channel offsets contributed by smart bones on this layer's chain,
    // keyed by (anchor uid, channel), built once per layer draw.
    std::map<std::pair<int, int>, float> pointAdd;

    float pointOffset(int uid, int ch) const {
        auto it = pointAdd.find({uid, ch});
        return it == pointAdd.end() ? 0.0f : it->second;
    }

    // Reused across anchors: allocating a fresh weight vector per point
    // (thousands per frame) was a major source of GC-free but malloc-heavy
    // churn in the native renderer. Callers use it immediately.
    mutable std::vector<float> weightScratch;

    // Rigid bone attachment: -1 off, else every point takes this bone at 100%.
    int rigidBone = -1;
    // Deformed lattice grid for this layer at this frame (inactive without one).
    LatticeWarp lattice;

    const std::vector<float>& weights(V2 p,
            const std::vector<std::pair<int, float>>* bindings = nullptr) const {
        weightScratch.assign(static_cast<size_t>(rig.count()), 0.0f);
        std::vector<float>& w = weightScratch;
        if (!active || w.empty()) return w;
        if (rigidBone >= 0 && rigidBone < static_cast<int>(w.size())) {
            w[static_cast<size_t>(rigidBone)] = 1.0f;
            return w;
        }
        if (bindings && !bindings->empty()) {
            // Manual weights override the automatic bind.
            float total = 0.0f;
            for (const auto& bind : *bindings) {
                int bone = bind.first;
                float weight = bind.second;
                if (bone < 0 || bone >= static_cast<int>(w.size())) continue;
                if (!rig.isActive(bone) || weight <= 0.0f) continue;
                w[bone] += weight;
                total += weight;
            }
            if (total > 0.0f) {
                for (float& v : w) v /= total;
                return w;
            }
        }
        rig.weights(toOwner.apply(p), w.data());
        return w;
    }

    V2 pointWith(V2 p, const std::vector<float>& w) const {
        if (!active || w.empty()) return p;
        float total = 0.0f;
        for (float x : w) total += x;
        if (total <= 1e-6f) return p;
        V2 o = toOwner.apply(p);
        Aff blended;
        blended.a = 0; blended.b = 0; blended.c = 0; blended.d = 0;
        blended.e = 0; blended.f = 0;
        // Scale compensation (Moho's layer option): blending two rotations
        // shortens the vector, so the weighted angle is averaged on the unit
        // circle and rebuilt as a pure rotation. The shape keeps its size at
        // the joint instead of shrinking (the classic LBS candy-wrapper).
        // Bendy bones contribute their curved sample at this point instead of
        // the rigid matrix, so the three sums are gathered in one pass.
        float sinSum = 0.0f, cosSum = 0.0f, firstAngle = 0.0f;
        bool haveFirst = false;
        float sxSum = 0.0f, sySum = 0.0f;
        for (size_t i = 0; i < w.size(); ++i) {
            if (w[i] <= 0.0f) continue;
            int bi = static_cast<int>(i);
            Aff sk = rig.skin[i];
            float sn = rig.skinSin[i], cs = rig.skinCos[i];
            float skx = rig.skinScaleX.empty() ? 1.0f : rig.skinScaleX[i];
            float sky = rig.skinScaleY.empty() ? 1.0f : rig.skinScaleY[i];
            if (rig.isBendy(bi)) {
                rig.bendAt(bi, rig.bendT(bi, o), sk, sn, cs, skx, sky);
            }
            blended.a += sk.a * w[i];
            blended.b += sk.b * w[i];
            blended.c += sk.c * w[i];
            blended.d += sk.d * w[i];
            blended.e += sk.e * w[i];
            blended.f += sk.f * w[i];
            if (!haveFirst) {
                firstAngle = std::atan2(sn, cs);
                haveFirst = true;
            }
            sinSum += sn * w[i];
            cosSum += cs * w[i];
            sxSum += skx * w[i];
            sySum += sky * w[i];
        }
        blended.a /= total; blended.b /= total;
        blended.c /= total; blended.d /= total;
        blended.e /= total; blended.f /= total;
        float angle = (std::hypot(sinSum, cosSum) > 1e-6f)
            ? std::atan2(sinSum, cosSum) : firstAngle;
        float avgSx = sxSum / total, avgSy = sySum / total;
        blended.a = std::cos(angle) * avgSx; blended.b = std::sin(angle) * avgSx;
        blended.c = -std::sin(angle) * avgSy; blended.d = std::cos(angle) * avgSy;
        return fromOwner.apply(blended.apply(o));
    }

    // at = the anchor position (rest, layer space) so bendy handles take the
    // same curve parameter as their point.
    V2 vectorWith(V2 v, const std::vector<float>& w, V2 at) const {
        if (!active || w.empty()) return v;
        float total = 0.0f;
        for (float x : w) total += x;
        if (total <= 1e-6f) return v;
        V2 o = toOwner.applyVector(v);
        V2 oAt = toOwner.apply(at);
        float ma = 0.0f, mb = 0.0f, mc = 0.0f, md = 0.0f;
        float sinSum = 0.0f, cosSum = 0.0f;
        float sxSum = 0.0f, sySum = 0.0f;
        for (size_t i = 0; i < w.size(); ++i) {
            if (w[i] <= 0.0f) continue;
            int bi = static_cast<int>(i);
            Aff sk = rig.skin[i];
            float sn = rig.skinSin[i], cs = rig.skinCos[i];
            float skx = rig.skinScaleX.empty() ? 1.0f : rig.skinScaleX[i];
            float sky = rig.skinScaleY.empty() ? 1.0f : rig.skinScaleY[i];
            if (rig.isBendy(bi)) {
                rig.bendAt(bi, rig.bendT(bi, oAt), sk, sn, cs, skx, sky);
            }
            ma += sk.a * w[i]; mb += sk.b * w[i];
            mc += sk.c * w[i]; md += sk.d * w[i];
            sinSum += sn * w[i];
            cosSum += cs * w[i];
            sxSum += skx * w[i];
            sySum += sky * w[i];
        }
        ma /= total; mb /= total; mc /= total; md /= total;
        float angle = std::atan2(sinSum, cosSum);
        if (std::hypot(sinSum, cosSum) > 1e-6f) {
            float avgSx = sxSum / total, avgSy = sySum / total;
            ma = std::cos(angle) * avgSx; mb = std::sin(angle) * avgSx;
            mc = -std::sin(angle) * avgSy; md = std::cos(angle) * avgSy;
        }
        V2 out{ma * o.x + mc * o.y, mb * o.x + md * o.y};
        return fromOwner.applyVector(out);
    }
};

// Nearest skeleton up the parent chain, including the layer itself.
int boneOwner(int id) {
    int cur = id;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        if (!g.layers[cur].bones.empty()) return cur;
        cur = g.layers[cur].parent;
    }
    return -1;
}

Skin makeSkin(int layerId, int frame) {
    Skin skin;
    // Editing the rest mesh: the overlay and the art both show the stored
    // points, so hit tests and handle drags stay consistent.
    if (g.editRestPose) return skin;
    int owner = boneOwner(layerId);
    // A rigid attachment names its bone layer directly, even when this layer
    // is not a descendant of that layer (props usually are not).
    if (layerId < 0 || layerId >= static_cast<int>(g.layers.size())) return skin;
    const Layer& selfLayer = g.layers[layerId];
    int rigidBone = -1;
    if (selfLayer.rigidBone >= 0 && selfLayer.rigidBoneLayer >= 0 &&
        selfLayer.rigidBoneLayer < static_cast<int>(g.layers.size()) &&
        selfLayer.rigidBone <
            static_cast<int>(g.layers[selfLayer.rigidBoneLayer].bones.size())) {
        owner = selfLayer.rigidBoneLayer;
        rigidBone = selfLayer.rigidBone;
    }
    if (owner < 0) return skin;
    Aff sxf = layerWorldAff(owner, frame);
    Aff lxf = layerWorldAff(layerId, frame);
    if (std::abs(sxf.a * sxf.d - sxf.b * sxf.c) < 1e-8f) return skin;
    if (std::abs(lxf.a * lxf.d - lxf.b * lxf.c) < 1e-8f) return skin;
    skin.active = true;
    // p (layer space) -> owner space -> deform -> back to layer space; mapPath
    // applies the layer's own transform afterwards.
    skin.toOwner = affCompose(affInverse(sxf), lxf);
    skin.fromOwner = affCompose(affInverse(lxf), sxf);
    int set = static_cast<int>(std::lround(
        layerChannel(g.layers[owner], CH_BONE_SET, frame)));
    skin.rig.build(g.layers[owner].bones, frame, set, owner);
    skin.rigidBone = rigidBone;

    // Lattice modifier: deform the grid with the same skeleton (each grid
    // point follows its weighted vertex-group bindings), once per layer.
    if (selfLayer.lattice.active()) {
        const Lattice& lat = selfLayer.lattice;
        LatticeWarp& lw = skin.lattice;
        lw.active = true;
        lw.cols = lat.cols; lw.rows = lat.rows;
        lw.x0 = lat.x0; lw.y0 = lat.y0; lw.x1 = lat.x1; lw.y1 = lat.y1;
        lw.interp = lat.interp; lw.outside = lat.outside;
        int count = lat.count();
        bool hasRest = static_cast<int>(lat.rest.size()) == count;
        lw.posed.assign(static_cast<size_t>(count), V2());
        for (int pt = 0; pt < count; ++pt) {
            int ix = pt % lat.cols, iy = pt / lat.cols;
            float fx = lat.cols > 1 ? static_cast<float>(ix) / (lat.cols - 1) : 0.0f;
            float fy = lat.rows > 1 ? static_cast<float>(iy) / (lat.rows - 1) : 0.0f;
            V2 rest = hasRest ? lat.rest[pt]
                              : V2{lat.x0 + (lat.x1 - lat.x0) * fx,
                                   lat.y0 + (lat.y1 - lat.y0) * fy};
            const std::vector<std::pair<int, float>>* binds = nullptr;
            if (pt < static_cast<int>(lat.bindings.size()) && !lat.bindings[pt].empty())
                binds = &lat.bindings[pt];
            const std::vector<float>& w = skin.weights(rest, binds);
            lw.posed[pt] = skin.pointWith(rest, w);
        }
    }

    // Smart bones can also drive point animation. For each one, find the
    // action frame its angle points at and add the action's point values
    // there relative to the action's frame 0.
    int cur = layerId;
    int guard = 0;
    int limit = static_cast<int>(g.layers.size()) + 1;
    while (cur >= 0 && cur < static_cast<int>(g.layers.size()) && guard++ < limit) {
        const std::vector<Bone>& bones = g.layers[cur].bones;
        for (int bi = 0; bi < static_cast<int>(bones.size()); ++bi) {
            const Bone& b = bones[bi];
            if (b.smartAction < 0 || b.smartAction >= static_cast<int>(g.actions.size()))
                continue;
            const Action& act = g.actions[b.smartAction];
            float af = smartActionFrame(act, cur, bi, boneValue(b, 0, frame));
            if (af < 0.0f) continue;
            std::map<std::pair<int, int>, std::vector<Key>> groups;
            for (const ActionKey& k : act.keys) {
                if (k.pointUid <= 0) continue;
                Key key;
                key.frame = k.frame;
                key.value = k.value;
                key.interp = k.interp;
                groups[{k.pointUid, k.channel}].push_back(key);
            }
            for (auto& group : groups) {
                std::vector<Key>& keys = group.second;
                std::sort(keys.begin(), keys.end(),
                    [](const Key& a, const Key& b) { return a.frame < b.frame; });
                float offset = trackValueAt(keys, af) - trackValueAt(keys, 0.0f);
                skin.pointAdd[group.first] += offset;
            }
        }
        cur = g.layers[cur].parent;
    }
    return skin;
}

Path mapPath(const Path& in, const ViewMap& m, const Aff& xf,
             const Skin* skin = nullptr, int frame = 0) {
    Path out = in;
    float scale = std::sqrt(std::abs(xf.a * xf.d - xf.b * xf.c));
    if (!(scale > 1e-4f)) scale = 1.0f;
    for (Anchor& a : out.anchors) {
        // A per-point width is in document units too, so it zooms with the art.
        if (a.width > 0.0f) a.width *= m.stroke * scale;
        V2 p{a.pos.x, a.pos.y};
        const std::vector<std::pair<int, float>>* bindings = nullptr;
        // Point animation: a tracked anchor takes its value at this frame.
        if (in.layerId >= 0 && in.layerId < static_cast<int>(g.layers.size())) {
            const Layer& owner = g.layers[in.layerId];
            const PointTrack* track = findPointTrack(owner, a.uid);
            if (track) {
                bindings = &track->bindings;
                p.x = evalKeyTrack(track->keys[0], p.x, frame);
                p.y = evalKeyTrack(track->keys[1], p.y, frame);
            }
            if (skin) {
                p.x += skin->pointOffset(a.uid, 0);
                p.y += skin->pointOffset(a.uid, 1);
            }
            // Line boil: seeded jitter per anchor, refreshed on the
            // layer's noise interval. Deterministic in (uid, tick), so
            // scrubbing and export boil identically.
            if (owner.noiseAmp > 0.0f && a.uid > 0) {
                int tick = frame / std::max(1, owner.noiseInterval);
                p.x += (particleRand(a.uid * 7919, tick, 1) - 0.5f) *
                       2.0f * owner.noiseAmp;
                p.y += (particleRand(a.uid * 7919, tick, 2) - 0.5f) *
                       2.0f * owner.noiseAmp;
            }
        }
        V2 ih{a.inHandle.x, a.inHandle.y};
        V2 oh{a.outHandle.x, a.outHandle.y};
        if (skin && skin->active) {
            const std::vector<float>& w = skin->weights(p, bindings);
            V2 pForT = p;
            p = skin->pointWith(p, w);
            ih = skin->vectorWith(ih, w, pForT);
            oh = skin->vectorWith(oh, w, pForT);
        }
        // Lattice warp, weighted by the anchor's mask (vertex-group weight):
        // mask 1 = fully warped, 0 = untouched (facial features on a head
        // lattice that only moves the outline).
        if (skin && skin->lattice.active) {
            float mk = std::max(0.0f, std::min(1.0f, a.mask));
            if (mk > 0.0f) {
                V2 wp = skin->lattice.warp(p);
                V2 wih = skin->lattice.warp(V2{p.x + ih.x, p.y + ih.y});
                V2 woh = skin->lattice.warp(V2{p.x + oh.x, p.y + oh.y});
                p.x += (wp.x - p.x) * mk; p.y += (wp.y - p.y) * mk;
                ih.x += (wih.x - wp.x - ih.x) * mk; ih.y += (wih.y - wp.y - ih.y) * mk;
                oh.x += (woh.x - wp.x - oh.x) * mk; oh.y += (woh.y - wp.y - oh.y) * mk;
            }
        }
        a.pos = V2{xf.a * p.x + xf.c * p.y + xf.e,
                   xf.b * p.x + xf.d * p.y + xf.f};
        a.inHandle = V2{xf.a * ih.x + xf.c * ih.y, xf.b * ih.x + xf.d * ih.y};
        a.outHandle = V2{xf.a * oh.x + xf.c * oh.y, xf.b * oh.x + xf.d * oh.y};
        a = mapAnchor(a, m);
    }
    if (out.style >= 0 && out.style < static_cast<int>(g.styles.size())) {
        const Style& st = g.styles[out.style];
        if (st.defineFill) out.fillColor = st.fillColor;
        if (st.defineStroke) out.strokeColor = st.strokeColor;
        if (st.defineWidth) out.strokeWidth = st.width;
        // Whether a shape is filled or outlined stays a shape property, as in
        // Moho; a style only replaces the attributes it defines.
    }
    out.strokeWidth = in.strokeWidth * m.stroke * scale;
    return out;
}

Shape mapShape(const Shape& in, const ViewMap& m, const Aff& xf, const Skin* skin = nullptr) {
    Shape out = in;
    for (Pt& p : out.pts) {
        float px = p.x, py = p.y;
        if (skin && skin->active) {
            V2 local{px, py};
            V2 q = skin->pointWith(local, skin->weights(local));
            px = q.x; py = q.y;
        }
        float qx = xf.a * px + xf.c * py + xf.e;
        float qy = xf.b * px + xf.d * py + xf.f;
        p.x = (m.a * qx + m.c * qy + m.e) / static_cast<float>(m.bw);
        p.y = (m.b * qx + m.d * qy + m.f) / static_cast<float>(m.bh);
    }
    float scale = std::sqrt(std::abs(xf.a * xf.d - xf.b * xf.c));
    if (!(scale > 1e-4f)) scale = 1.0f;
    out.width = in.width * m.stroke * scale;
    return out;
}

// Draws a frame group by group, in layer order, honouring the hierarchy,
// visibility and opacity. Layer order is the stacking order.
// ---------------------------------------------------------------------------
// Group masking.
//
// A layer's mask belongs to the nearest ancestor that defines a group mask.
// Masks are built from the artwork of sibling layers marked as masks, in layer
// order, so a later subtract wins over an earlier add. "Reveal all" starts the
// coverage empty and masks add to it; "Hide all" starts it full and masks cut
// holes, which is how Moho's group base alpha behaves.
// ---------------------------------------------------------------------------

int maskGroupOf(int id) {
    int count = static_cast<int>(g.layers.size());
    int cur = (id >= 0 && id < count) ? g.layers[id].parent : -1;
    int guard = 0;
    while (cur >= 0 && cur < count && guard++ <= count) {
        if (g.layers[cur].maskBase >= 0) return cur;
        cur = g.layers[cur].parent;
    }
    return -1;
}

// Coverage per pixel: non-zero means visible.
void buildGroupMask(std::vector<uint8_t>& mask, int w, int h, const Frame& frame,
                    const ViewMap& m, int frameIndex, int groupId) {
    size_t n = static_cast<size_t>(w) * h;
    mask.assign(n, static_cast<uint8_t>(g.layers[groupId].maskBase == 1 ? 255 : 0));
    std::vector<uint32_t> scratch(n, 0u);
    bool expand = false;
    for (int li = 0; li < static_cast<int>(g.layers.size()); ++li) {
        const Layer& ml = g.layers[li];
        if (ml.maskMode == 0) continue;
        if (maskGroupOf(li) != groupId) continue;
        if (!layerVisibleAt(li, frameIndex)) continue;
        expand = expand || ml.maskExpand;
        Aff xf = layerWorldAff(li, frameIndex);
        Skin skin = makeSkin(li, frameIndex);
        std::fill(scratch.begin(), scratch.end(), 0u);
        for (const Shape& sh : frame.shapes) {
            if (sh.layerId != li) continue;
            drawShape(scratch.data(), w, h, mapShape(sh, m, xf, &skin));
        }
        for (const Path& pt : frame.paths) {
            if (pt.layerId != li) continue;
            drawVectorPath(scratch.data(), w, h, mapPath(pt, m, xf, &skin, frameIndex));
        }
        for (size_t i = 0; i < n; ++i) {
            if (scratch[i] == 0) continue;
            mask[i] = static_cast<uint8_t>(ml.maskMode == 2 ? 0 : 255);
        }
    }
    if (!expand) return;
    // One-pixel dilation, as in Moho's "expand by a pixel" option.
    std::vector<uint8_t> grown = mask;
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            size_t i = static_cast<size_t>(y) * w + x;
            if (mask[i]) continue;
            bool near = false;
            for (int dy = -1; dy <= 1 && !near; ++dy) {
                for (int dx = -1; dx <= 1 && !near; ++dx) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                    if (mask[static_cast<size_t>(ny) * w + nx]) near = true;
                }
            }
            if (near) grown[i] = 255;
        }
    }
    mask.swap(grown);
}

// Separable box blur on premultiplied ARGB. Two passes approximate a
// Gaussian; the scratch row buffer is reused so playback does not allocate.
void boxBlurArgb(std::vector<uint32_t>& buf, int w, int h, int radius) {
    if (radius < 1 || w < 2 || h < 2) return;
    static std::vector<uint32_t> tmp;
    tmp.resize(buf.size());
    int window = radius * 2 + 1;

    auto addPixel = [&](int& rp, int& gp, int& bp, int& ap, uint32_t c) {
        int a = static_cast<int>(c >> 24);
        rp += static_cast<int>(((c >> 16) & 0xFF) * a / 255);
        gp += static_cast<int>(((c >> 8) & 0xFF) * a / 255);
        bp += static_cast<int>((c & 0xFF) * a / 255);
        ap += a;
    };
    auto put = [&](uint32_t* dst, int rp, int gp, int bp, int ap) {
        int a = ap / window;
        int r = ap > 0 ? rp * 255 / ap : 0;
        int gg = ap > 0 ? gp * 255 / ap : 0;
        int b = ap > 0 ? bp * 255 / ap : 0;
        r = std::max(0, std::min(255, r));
        gg = std::max(0, std::min(255, gg));
        b = std::max(0, std::min(255, b));
        *dst = (static_cast<uint32_t>(a) << 24) | (static_cast<uint32_t>(r) << 16) |
               (static_cast<uint32_t>(gg) << 8) | static_cast<uint32_t>(b);
    };

    for (int pass = 0; pass < 2; ++pass) {
        // horizontal
        for (int y = 0; y < h; ++y) {
            int rp = 0, gp = 0, bp = 0, ap = 0;
            for (int x = -radius; x <= radius; ++x)
                addPixel(rp, gp, bp, ap, buf[y * w + std::max(0, std::min(w - 1, x))]);
            for (int x = 0; x < w; ++x) {
                put(&tmp[y * w + x], rp, gp, bp, ap);
                addPixel(rp, gp, bp, ap,
                    buf[y * w + std::min(w - 1, x + radius + 1)]);
                int ox = std::max(0, x - radius);
                uint32_t c = buf[y * w + ox];
                int a = static_cast<int>(c >> 24);
                rp -= static_cast<int>(((c >> 16) & 0xFF) * a / 255);
                gp -= static_cast<int>(((c >> 8) & 0xFF) * a / 255);
                bp -= static_cast<int>((c & 0xFF) * a / 255);
                ap -= a;
            }
        }
        // vertical
        for (int x = 0; x < w; ++x) {
            int rp = 0, gp = 0, bp = 0, ap = 0;
            for (int y = -radius; y <= radius; ++y)
                addPixel(rp, gp, bp, ap, tmp[std::max(0, std::min(h - 1, y)) * w + x]);
            for (int y = 0; y < h; ++y) {
                put(&buf[y * w + x], rp, gp, bp, ap);
                addPixel(rp, gp, bp, ap,
                    tmp[std::min(h - 1, y + radius + 1) * w + x]);
                int oy = std::max(0, y - radius);
                uint32_t c = tmp[oy * w + x];
                int a = static_cast<int>(c >> 24);
                rp -= static_cast<int>(((c >> 16) & 0xFF) * a / 255);
                gp -= static_cast<int>(((c >> 8) & 0xFF) * a / 255);
                bp -= static_cast<int>((c & 0xFF) * a / 255);
                ap -= a;
            }
        }
    }
}

float particleRand(int seed, int k, int salt) {
    uint32_t h = static_cast<uint32_t>(seed) * 2654435761u +
                 static_cast<uint32_t>(k + 1) * 40503u +
                 static_cast<uint32_t>(salt + 1) * 0x85ebca6bu;
    h ^= h >> 13;
    h *= 0x5bd1e995u;
    h ^= h >> 15;
    return static_cast<float>(h & 0xFFFFFFu) / 16777216.0f;
}

// Draws a particle layer's alive particles for one frame. Emission is
// continuous from the layer origin; each particle's jitter comes from a
// hash of (seed, spawn index), so scrubbing, onion skin and export all
// produce identical frames with no stored simulation state.
void drawParticles(uint32_t* px, int w, int h, const Layer& layer, const ViewMap& m,
                   const Aff& xf, int frameIndex, float opacity) {
    if (!layer.isParticle || layer.pRate <= 0.0f) return;
    float t = static_cast<float>(frameIndex) /
              static_cast<float>(std::max(1, g.fps));
    float rate = std::max(0.1f, layer.pRate);
    float life = std::max(0.05f, layer.pLifetime);
    float ox = layerChannel(layer, CH_ORIGIN_X, frameIndex);
    float oy = layerChannel(layer, CH_ORIGIN_Y, frameIndex);
    float scale = std::sqrt(std::abs(xf.a * xf.d - xf.b * xf.c));
    if (!(scale > 1e-4f)) scale = 1.0f;
    int k0 = std::max(0, static_cast<int>(std::ceil((t - life) * rate)));
    int k1 = static_cast<int>(std::floor(t * rate));
    if (k1 - k0 > 2048) k0 = k1 - 2048;
    for (int k = k0; k <= k1; ++k) {
        float age = t - static_cast<float>(k) / rate;
        if (age < 0.0f || age > life) continue;
        float r1 = particleRand(layer.pSeed, k, 1);
        float r2 = particleRand(layer.pSeed, k, 2);
        float angle = layer.pAngle + (r1 - 0.5f) * layer.pSpread;
        float speed = layer.pSpeed * (0.4f + 0.9f * r2);
        V2 local{ox + std::cos(angle) * speed * age,
                 oy + std::sin(angle) * speed * age +
                     0.5f * layer.pGravity * age * age};
        V2 world = xf.apply(local);
        float nx = (m.a * world.x + m.c * world.y + m.e) / static_cast<float>(m.bw);
        float ny = (m.b * world.x + m.d * world.y + m.f) / static_cast<float>(m.bh);
        float fade = (1.0f - age / life) * opacity;
        if (fade <= 0.01f) continue;
        int alpha = static_cast<int>(((layer.pColor >> 24) & 0xFF) * fade + 0.5f);
        uint32_t color = (static_cast<uint32_t>(alpha) << 24) |
                         static_cast<uint32_t>(layer.pColor & 0x00FFFFFF);
        float radius = std::max(0.5f, layer.pSize * m.stroke * scale *
                                          static_cast<float>(w));
        drawDisc(px, w, h, nx * static_cast<float>(w), ny * static_cast<float>(h),
                 radius, color);
    }
}

// Solid silhouette of a layer buffer dilated by r pixels (square window),
// filled with [color]. An integral image of the alpha mask makes the
// dilation O(n) regardless of radius.
void paintOutlineSilhouette(const std::vector<uint32_t>& src,
                            std::vector<uint32_t>& dst, int w, int h, int r,
                            uint32_t color) {
    size_t n = static_cast<size_t>(w) * h;
    dst.assign(n, 0u);
    std::vector<int> integral(static_cast<size_t>(w + 1) * (h + 1), 0);
    int stride = w + 1;
    for (int y = 0; y < h; ++y) {
        int rowSum = 0;
        const uint32_t* row = &src[static_cast<size_t>(y) * w];
        int* cur = &integral[static_cast<size_t>(y + 1) * stride];
        int* prev = &integral[static_cast<size_t>(y) * stride];
        for (int x = 0; x < w; ++x) {
            if ((row[x] >> 24) != 0) ++rowSum;
            cur[x + 1] = prev[x + 1] + rowSum;
        }
    }
    for (int y = 0; y < h; ++y) {
        int y0 = std::max(0, y - r), y1 = std::min(h - 1, y + r);
        for (int x = 0; x < w; ++x) {
            int x0 = std::max(0, x - r), x1 = std::min(w - 1, x + r);
            int sum = integral[static_cast<size_t>(y1 + 1) * stride + x1 + 1] -
                      integral[static_cast<size_t>(y0) * stride + x1 + 1] -
                      integral[static_cast<size_t>(y1 + 1) * stride + x0] +
                      integral[static_cast<size_t>(y0) * stride + x0];
            if (sum > 0) dst[static_cast<size_t>(y) * w + x] = color;
        }
    }
}

// Inner shading band: pixels of the shape whose neighbour toward the light
// direction (sampled [offset] px along [angle]) lies outside the shape.
// The band is filled with [color] into [dst] (fresh buffer), ready to blur.
void paintShadingBand(const std::vector<uint32_t>& src,
                      std::vector<uint32_t>& dst, int w, int h,
                      float angle, int offsetPx, uint32_t color) {
    size_t n = static_cast<size_t>(w) * h;
    dst.assign(n, 0u);
    int dx = static_cast<int>(std::lround(std::cos(angle) * offsetPx));
    int dy = static_cast<int>(std::lround(std::sin(angle) * offsetPx));
    for (int y = 0; y < h; ++y) {
        int sy = std::min(h - 1, std::max(0, y + dy));
        for (int x = 0; x < w; ++x) {
            size_t i = static_cast<size_t>(y) * w + x;
            if ((src[i] >> 24) == 0) continue;
            int sx = std::min(w - 1, std::max(0, x + dx));
            uint32_t there = src[static_cast<size_t>(sy) * w + sx];
            if ((there >> 24) == 0) dst[i] = color;
        }
    }
}

// Draws one layer's own artwork into a buffer.
void drawLayerInto(uint32_t* px, int w, int h, const Frame& frame, const ViewMap& m,
                   const Aff& xf, float op, int li, int frameIndex,
                   const Skin* skin = nullptr, uint32_t tint = 0, float tintAlpha = 1.0f) {
    // Onion skin recolours the artwork instead of allocating a second buffer.
    auto tinted = [&](int color) -> int {
        if (tint == 0) return color;
        int a = static_cast<int>(((color >> 24) & 0xFF) * tintAlpha + 0.5f);
        return (a << 24) | static_cast<int>(tint & 0x00FFFFFFu);
    };
    for (const Shape& s : frame.shapes) {
        if (s.layerId != li) continue;
        Shape q = mapShape(s, m, xf, skin);
        if (op < 0.999f) q.color = fadeColor(q.color, op);
        q.color = tinted(q.color);
        drawShape(px, w, h, q);
    }
    for (const Path& p : frame.paths) {
        if (p.layerId != li) continue;
        Path q = mapPath(p, m, xf, skin, frameIndex);
        if (op < 0.999f) {
            q.fillColor = fadeColor(q.fillColor, op);
            q.strokeColor = fadeColor(q.strokeColor, op);
            for (Anchor& a : q.anchors) {
                if (a.color != 0) a.color = fadeColor(a.color, op);
            }
        }
        q.fillColor = tinted(q.fillColor);
        q.strokeColor = tinted(q.strokeColor);
        for (Anchor& a : q.anchors) if (a.color != 0) a.color = tinted(a.color);
        drawVectorPath(px, w, h, q);
    }
}

// Draws a frame group by group, in layer order, honouring the hierarchy,
// visibility, opacity and group masks. Layer order is the stacking order.
void drawFrameLayered(uint32_t* px, int w, int h, const Frame& frame,
                      const ViewMap& m, int frameIndex,
                      uint32_t tint = 0, float tintAlpha = 1.0f) {
    ensureLayers();
    // Background picture first, mapped through the same view as the art.
    if (tint == 0 && !g.bgImage.empty() && g_images.count(g.bgImage)) {
        Shape bg;
        bg.type = 6;
        bg.text = g.bgImage;
        auto mapPt = [&](float x, float y) {
            return Pt{(m.a * x + m.c * y + m.e) / static_cast<float>(m.bw),
                      (m.b * x + m.d * y + m.f) / static_cast<float>(m.bh)};
        };
        bg.pts = {mapPt(0, 0), mapPt(1, 0), mapPt(1, 1), mapPt(0, 1)};
        drawImage(px, w, h, bg);
    }
    std::map<int, std::vector<uint8_t>> masks;
    std::vector<uint32_t> layerBuf;
    std::vector<uint32_t> outlineBuf;
    std::vector<uint32_t> shadeBuf;
    // Draw order. Depth/distance sorting permutes each sorting parent's
    // direct children among the slots they already occupy (far first), so
    // unrelated layers keep their stacking exactly.
    std::vector<int> drawOrder(g.layers.size());
    for (size_t i = 0; i < drawOrder.size(); ++i) drawOrder[i] = static_cast<int>(i);
    for (size_t pi = 0; pi < g.layers.size(); ++pi) {
        if (!g.layers[pi].depthSort && !g.layers[pi].distanceSort) continue;
        std::vector<size_t> slots;
        std::vector<int> children;
        for (size_t oi = 0; oi < drawOrder.size(); ++oi) {
            if (g.layers[drawOrder[oi]].parent == static_cast<int>(pi)) {
                slots.push_back(oi);
                children.push_back(drawOrder[oi]);
            }
        }
        if (children.size() < 2) continue;
        std::stable_sort(children.begin(), children.end(), [&](int a, int b) {
            return layerDepthZ(a, frameIndex) > layerDepthZ(b, frameIndex);
        });
        for (size_t i = 0; i < slots.size(); ++i) drawOrder[slots[i]] = children[i];
    }
    for (int oi = 0; oi < static_cast<int>(drawOrder.size()); ++oi) {
        int li = drawOrder[oi];
        const Layer& layer = g.layers[li];
        if (!layerVisibleAt(li, frameIndex)) continue;
        // An invisible mask still shapes the group but is not drawn itself.
        if (layer.maskMode != 0 && layer.maskInvisible) continue;
        float op = layerOpacityAt(li, frameIndex);
        Aff xf = layerWorldAff(li, frameIndex);
        if (std::abs(xf.a * xf.d - xf.b * xf.c) < 1e-8f) continue;
        Skin skin = makeSkin(li, frameIndex);
        int grp = maskGroupOf(li);
        const std::vector<uint8_t>* mask = nullptr;
        if (grp >= 0) {
            auto it = masks.find(grp);
            if (it == masks.end()) {
                std::vector<uint8_t> built;
                buildGroupMask(built, w, h, frame, m, frameIndex, grp);
                it = masks.emplace(grp, std::move(built)).first;
            }
            mask = &it->second;
        }

        // Draws one pose of this layer and composites it (mask and blur
        // included), so smears go through exactly the same path as the layer.
        auto compose = [&](const Frame& fr, int fi, const Aff& lxf,
                           const Skin& sk, float opacity, uint32_t colour) {
            uint32_t tintOf = colour != 0 ? colour : tint;
            int blendMode = (colour == 0 && tint == 0) ? layer.blend : 0;
            // Depth of field: blur grows smoothly from the edge of the focus
            // range to the full focus blur two ranges out. Onion ghosts
            // (tint) stay crisp so editing guides remain readable.
            float effBlur = layer.blur;
            if (g.dofEnabled && !layer.dofImmune && tint == 0) {
                float range = std::max(0.001f, g.focusRange);
                float excess = std::max(0.0f,
                    std::abs(layerDepthZ(li, fi) - g.focusDepth) - range);
                float t = std::max(0.0f, std::min(1.0f, excess / range));
                float smooth = t * t * (3.0f - 2.0f * t);
                effBlur = std::max(effBlur, g.focusBlur * smooth);
            }
            auto drawArt = [&](uint32_t* target) {
                drawLayerInto(target, w, h, fr, m, lxf, opacity, li, fi, &sk,
                    tintOf, tintAlpha);
                if (layer.isParticle)
                    drawParticles(target, w, h, layer, m, lxf, fi, opacity);
            };
            if (!mask && effBlur <= 1e-4f && blendMode == 0 &&
                layer.outlineWidth <= 1e-4f && layer.shadingOffset <= 1e-4f) {
                drawArt(px);
                return;
            }
            layerBuf.assign(static_cast<size_t>(w) * h, 0u);
            drawArt(layerBuf.data());
            if (effBlur > 1e-4f) {
                int radius = static_cast<int>(std::lround(
                    effBlur * static_cast<float>(w)));
                boxBlurArgb(layerBuf, w, h, std::max(1, std::min(80, radius)));
            }
            // Inner shading darkens the band along the light angle, over
            // the art but clipped to it (main pose only).
            if (layer.shadingOffset > 1e-4f && colour == 0 && tint == 0 &&
                fi == frameIndex) {
                int offsetPx = static_cast<int>(std::lround(
                    layer.shadingOffset * static_cast<float>(w)));
                offsetPx = std::max(1, std::min(128, offsetPx));
                paintShadingBand(layerBuf, shadeBuf, w, h, layer.shadingAngle,
                    offsetPx, static_cast<uint32_t>(layer.shadingColor));
                if (layer.shadingBlur > 1e-4f) {
                    int sr = static_cast<int>(std::lround(
                        layer.shadingBlur * static_cast<float>(w)));
                    boxBlurArgb(shadeBuf, w, h, std::max(1, std::min(80, sr)));
                }
                for (size_t k = 0; k < shadeBuf.size(); ++k) {
                    if (shadeBuf[k] == 0 || layerBuf[k] == 0) continue;
                    if (mask && !(*mask)[k]) continue;
                    blend(&layerBuf[k], shadeBuf[k]);
                }
            }
            // Outline silhouette goes beneath the art (main pose only, so
            // smear ghosts and shadows do not multiply the cost).
            if (layer.outlineWidth > 1e-4f && colour == 0 && tint == 0 &&
                fi == frameIndex) {
                int radius = static_cast<int>(std::lround(
                    layer.outlineWidth * static_cast<float>(w)));
                radius = std::max(1, std::min(64, radius));
                paintOutlineSilhouette(layerBuf, outlineBuf, w, h, radius,
                    static_cast<uint32_t>(layer.outlineColor));
                for (size_t k = 0; k < outlineBuf.size(); ++k) {
                    if (outlineBuf[k] == 0) continue;
                    if (mask && !(*mask)[k]) continue;
                    blend(&px[k], outlineBuf[k]);
                }
            }
            for (size_t k = 0; k < layerBuf.size(); ++k) {
                if (layerBuf[k] == 0) continue;
                if (mask && !(*mask)[k]) continue;
                if (blendMode != 0) blendWithMode(&px[k], layerBuf[k], blendMode);
                else blend(&px[k], layerBuf[k]);
            }
        };

        // Trailing ghosts, oldest first, fading towards the oldest frame.
        // The current frame's mask is reused: over a few frames the shape of
        // a mask barely changes and rebuilding it per ghost would multiply
        // the cost of every smeared layer.
        int smear = std::max(0, std::min(12, layer.smearFrames));
        for (int k = smear; k >= 1; --k) {
            int gi = frameIndex - k;
            if (gi < 0) continue;
            if (!layerVisibleAt(li, gi)) continue;
            float gop = layerOpacityAt(li, gi) * 0.55f *
                (1.0f - static_cast<float>(k) / static_cast<float>(smear + 1));
            if (gop <= 0.01f) continue;
            Aff gxf = layerWorldAff(li, gi);
            if (std::abs(gxf.a * gxf.d - gxf.b * gxf.c) < 1e-8f) continue;
            Skin gskin = makeSkin(li, gi);
            compose(g.frames[gi], gi, gxf, gskin, gop, 0u);
        }
        if (layer.shadowOpacity > 0.01f) {
            Aff sxf = xf;
            sxf.e += layer.shadowX;
            sxf.f += layer.shadowY;
            compose(frame, frameIndex, sxf, skin, op * layer.shadowOpacity, 0xFF000000u);
        }
        compose(frame, frameIndex, xf, skin, op, 0u);
    }
}

std::string hexColor(int color) {
    char buf[16];
    std::snprintf(buf, sizeof(buf), "#%06X", color & 0x00FFFFFF);
    return buf;
}

std::string shapeSvg(const Shape& s, int w, int h) {
    std::ostringstream o;
    float sw = s.width * w;
    if (s.type == 0 || s.type == 1) {
        o << (s.type == 0 ? "<path d=\"" : "<line ");
        if (s.type == 0) {
            for (size_t i = 0; i < s.pts.size(); ++i)
                o << (i == 0 ? "M " : "L ") << s.pts[i].x * w << " " << s.pts[i].y * h << " ";
            o << "\" fill=\"none\" stroke=\"" << hexColor(s.color) << "\" stroke-width=\"" << sw << "\"/>";
        } else {
            o << "x1=\"" << s.pts[0].x * w << "\" y1=\"" << s.pts[0].y * h
              << "\" x2=\"" << s.pts[1].x * w << "\" y2=\"" << s.pts[1].y * h
              << "\" stroke=\"" << hexColor(s.color) << "\" stroke-width=\"" << sw << "\"/>";
        }
    } else if (s.type == 2 && s.pts.size() >= 2) {
        float x = std::min(s.pts[0].x, s.pts[1].x) * w;
        float y = std::min(s.pts[0].y, s.pts[1].y) * h;
        float rw = std::abs(s.pts[1].x - s.pts[0].x) * w;
        float rh = std::abs(s.pts[1].y - s.pts[0].y) * h;
        o << "<rect x=\"" << x << "\" y=\"" << y << "\" width=\"" << rw << "\" height=\"" << rh
          << "\" fill=\"" << (s.fill ? hexColor(s.color) : "none") << "\" stroke=\""
          << (s.fill ? "none" : hexColor(s.color)) << "\" stroke-width=\"" << sw << "\"/>";
    } else if (s.type == 4 && !s.pts.empty()) {
        o << "<text x=\"" << s.pts[0].x * w << "\" y=\"" << s.pts[0].y * h
          << "\" font-family=\"sans-serif\" font-size=\"" << s.size * h
          << "\" fill=\"" << hexColor(s.color) << "\">" << escapeXml(s.text) << "</text>";
    } else if (s.type == 3 && s.pts.size() >= 2) {
        float cx = (s.pts[0].x + s.pts[1].x) * 0.5f * w;
        float cy = (s.pts[0].y + s.pts[1].y) * 0.5f * h;
        float rx = std::abs(s.pts[1].x - s.pts[0].x) * 0.5f * w;
        float ry = std::abs(s.pts[1].y - s.pts[0].y) * 0.5f * h;
        o << "<ellipse cx=\"" << cx << "\" cy=\"" << cy << "\" rx=\"" << rx << "\" ry=\"" << ry
          << "\" fill=\"" << (s.fill ? hexColor(s.color) : "none") << "\" stroke=\""
          << (s.fill ? "none" : hexColor(s.color)) << "\" stroke-width=\"" << sw << "\"/>";
    }
    return o.str();
}

std::string pathSvg(const Path& in, int w, int h) {
    Path p = in;
    if (p.style >= 0 && p.style < static_cast<int>(g.styles.size())) {
        const Style& st = g.styles[p.style];
        if (st.defineFill) p.fillColor = st.fillColor;
        if (st.defineStroke) p.strokeColor = st.strokeColor;
        if (st.defineWidth) p.strokeWidth = st.width;
    }
    std::ostringstream d;
    bool move = true;
    int count = segmentCount(p);
    for (int i = 0; i < count; ++i) {
        int j = (i + 1) % static_cast<int>(p.anchors.size());
        if (i < static_cast<int>(p.segments.size()) && !p.segments[i].on) { move = true; continue; }
        const Anchor& a = p.anchors[i];
        const Anchor& b = p.anchors[j];
        if (move) {
            d << "M " << a.pos.x * w << " " << a.pos.y * h << " ";
            move = false;
        }
        V2 c1 = segmentStartHandle(a);
        V2 c2 = segmentEndHandle(b);
        if (length(a.outHandle) < 1e-6f && length(b.inHandle) < 1e-6f) {
            d << "L " << b.pos.x * w << " " << b.pos.y * h << " ";
        } else {
            d << "C " << c1.x * w << " " << c1.y * h << " " << c2.x * w << " " << c2.y * h
              << " " << b.pos.x * w << " " << b.pos.y * h << " ";
        }
    }
    if (p.closed && !move) d << "Z";
    std::ostringstream o;
    o << "<path d=\"" << d.str() << "\" fill=\""
      << (p.hasFill ? hexColor(p.fillColor) : "none") << "\" stroke=\""
      << (p.hasOutline ? hexColor(p.strokeColor) : "none") << "\" stroke-width=\""
      << std::max(1.0f, p.strokeWidth * w) << "\"/>";
    return o.str();
}

std::string frameSvg(const Frame& frame) {
    std::ostringstream o;
    o << "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " << g.width << " " << g.height
      << "\"><rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>";
    for (const Shape& s : frame.shapes) o << shapeSvg(s, g.width, g.height);
    for (const Path& p : frame.paths) o << pathSvg(p, g.width, g.height);
    o << "</svg>";
    return o.str();
}

// Fast serialization helpers: whole-document snapshots for undo used to
// cost ~150ms on a 150-frame project through ostringstream; plain string
// appends with %.6g formatting (same precision the stream default used)
// cut that several-fold. The parser accepts both forms identically.
namespace serfmt {
inline void num(std::string& o, double v) {
    char buf[64];
    auto r = std::to_chars(buf, buf + sizeof(buf), v);
    if (r.ec == std::errc()) o.append(buf, r.ptr);
}
inline void numf(std::string& o, float v) {
    char buf[64];
    auto r = std::to_chars(buf, buf + sizeof(buf), v);
    if (r.ec == std::errc()) o.append(buf, r.ptr);
}
inline void inum(std::string& o, long long v) {
    char buf[32];
    auto r = std::to_chars(buf, buf + sizeof(buf), v);
    if (r.ec == std::errc()) o.append(buf, r.ptr);
}
}  // namespace serfmt

std::string serializePath(const Path& p) {
    std::string o;
    o.reserve(128 + p.anchors.size() * 80);
    o += "V";
    o += (p.closed ? "1|" : "0|");
    o += (p.hasFill ? "1|" : "0|");
    o += (p.hasOutline ? "1|" : "0|");
    serfmt::inum(o, p.fillColor); o += "|";
    serfmt::inum(o, p.strokeColor); o += "|";
    serfmt::numf(o, p.strokeWidth); o += "|";
    serfmt::inum(o, static_cast<long long>(p.anchors.size())); o += "|";
    serfmt::inum(o, static_cast<long long>(p.segments.size())); o += "|";
    serfmt::inum(o, p.layerId); o += "|";
    serfmt::numf(o, p.exposureStart); o += "|";
    serfmt::numf(o, p.exposureEnd); o += "|";
    serfmt::inum(o, p.style);
    for (const Anchor& a : p.anchors) {
        o += "/A";
        serfmt::numf(o, a.pos.x); o += ",";
        serfmt::numf(o, a.pos.y); o += ",";
        serfmt::numf(o, a.inHandle.x); o += ",";
        serfmt::numf(o, a.inHandle.y); o += ",";
        serfmt::numf(o, a.outHandle.x); o += ",";
        serfmt::numf(o, a.outHandle.y); o += ",";
        serfmt::inum(o, a.curvature); o += ",";
        serfmt::numf(o, a.width); o += ",";
        o += (a.selected ? "1," : "0,");
        o += (a.hidden ? "1," : "0,");
        serfmt::inum(o, a.color); o += ",";
        serfmt::inum(o, a.uid);
        if (a.mask != 1.0f) { o += ","; serfmt::numf(o, a.mask); }
    }
    o += "/S";
    for (size_t i = 0; i < p.segments.size(); ++i) {
        if (i) o += ",";
        o += (p.segments[i].on ? "1" : "0");
    }
    return o;
}

bool parsePathToken(const std::string& token, Path& p) {
    if (token.empty() || token[0] != 'V') return false;
    std::vector<std::string> pieces = split(token.substr(1), '/');
    if (pieces.empty()) return false;
    std::vector<std::string> head = split(pieces[0], '|');
    if (head.size() < 8) return false;
    p.closed = std::atoi(head[0].c_str()) != 0;
    p.hasFill = std::atoi(head[1].c_str()) != 0;
    p.hasOutline = std::atoi(head[2].c_str()) != 0;
    p.fillColor = std::atoi(head[3].c_str());
    p.strokeColor = std::atoi(head[4].c_str());
    p.strokeWidth = static_cast<float>(std::atof(head[5].c_str()));
    int anchorCount = std::atoi(head[6].c_str());
    int segmentCountValue = std::atoi(head[7].c_str());
    if (head.size() > 8) p.layerId = std::atoi(head[8].c_str());
    if (head.size() > 9) p.exposureStart = static_cast<float>(std::atof(head[9].c_str()));
    if (head.size() > 10) p.exposureEnd = static_cast<float>(std::atof(head[10].c_str()));
    if (head.size() > 11) p.style = std::atoi(head[11].c_str());
    for (size_t i = 1; i < pieces.size(); ++i) {
        if (pieces[i].size() < 2 || pieces[i][0] == 'S') {
            if (pieces[i].size() >= 2 && pieces[i][0] == 'S') {
                std::vector<std::string> flags = split(pieces[i].substr(1), ',');
                for (int k = 0; k < segmentCountValue && k < static_cast<int>(flags.size()); ++k) {
                    Segment seg;
                    seg.on = std::atoi(flags[k].c_str()) != 0;
                    p.segments.push_back(seg);
                }
            }
            continue;
        }
        if (pieces[i][0] != 'A') continue;
        std::vector<std::string> a = split(pieces[i].substr(1), ',');
        if (a.size() < 9) continue;
        Anchor anchor;
        anchor.pos = v2(static_cast<float>(std::atof(a[0].c_str())), static_cast<float>(std::atof(a[1].c_str())));
        anchor.inHandle = v2(static_cast<float>(std::atof(a[2].c_str())), static_cast<float>(std::atof(a[3].c_str())));
        anchor.outHandle = v2(static_cast<float>(std::atof(a[4].c_str())), static_cast<float>(std::atof(a[5].c_str())));
        anchor.curvature = std::atoi(a[6].c_str());
        anchor.width = static_cast<float>(std::atof(a[7].c_str()));
        anchor.selected = std::atoi(a[8].c_str()) != 0;
        anchor.hidden = a.size() > 9 && std::atoi(a[9].c_str()) != 0;
        anchor.color = a.size() > 10 ? std::atoi(a[10].c_str()) : 0;
        anchor.uid = a.size() > 11 ? std::atoi(a[11].c_str()) : 0;
        anchor.mask = a.size() > 12 ? static_cast<float>(std::atof(a[12].c_str())) : 1.0f;
        p.anchors.push_back(anchor);
    }
    if (static_cast<int>(p.anchors.size()) < anchorCount) return false;
    rebuildSegments(p);
    return true;
}

std::string serialize() {
    ensureLayers();
    std::string o;
    {
        size_t est = 65536;
        for (const Frame& f : g.frames) {
            est += 4096 + f.paths.size() * 1600;
            for (const Path& p : f.paths) est += p.anchors.size() * 96;
        }
        o.reserve(est);
    }
    auto IN = [&](long long v) { serfmt::inum(o, v); };
    auto NU = [&](double v) { serfmt::num(o, v); };
    auto FL = [&](float v) { serfmt::numf(o, v); };
    auto BL = [&](bool b) { o += (b ? "1" : "0"); };
    // B<argb> is the paper background; older files simply start with F.
    o += "MANTIS2;"; o += sanitize(g.name); o += ";";
    IN(g.width); o += ";"; IN(g.height); o += ";"; IN(g.fps);
    o += ";B"; IN(g.background); o += ";F"; IN(static_cast<long long>(g.frames.size())); o += ";";
    // Layer block: L<count>; then name|visible|opacity|parent per layer.
    o += "L"; IN(static_cast<long long>(g.layers.size())); o += ";";
    for (const Layer& l : g.layers) {
        o += "Z"; o += sanitize(l.name); o += "|";
        BL(l.visible); o += "|"; FL(l.opacity); o += "|";
        IN(l.parent); o += "|"; BL(l.locked); o += "|"; IN(l.color);
        for (int ch = 0; ch < CH_COUNT; ++ch) { o += "|"; FL(l.base[ch]); }
        size_t keyCount = 0;
        for (int ch = 0; ch < CH_COUNT; ++ch) keyCount += l.keys[ch].size();
        keyCount += l.switchKeys.size();
        keyCount += l.boneSetKeys.size();
        keyCount += l.scaleXKeys.size();
        keyCount += l.scaleYKeys.size();
        o += "|"; IN(static_cast<long long>(keyCount));
        for (int ch = 0; ch < CH_COUNT; ++ch) {
            for (const Key& k : l.keys[ch]) {
                o += "|K"; IN(ch); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
            }
        }
        for (const Key& k : l.switchKeys) {
            o += "|K"; IN(CH_SWITCH); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
        }
        for (const Key& k : l.boneSetKeys) {
            o += "|K"; IN(CH_BONE_SET); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
        }
        for (const Key& k : l.scaleXKeys) {
            o += "|K"; IN(CH_SCALE_X); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
        }
        for (const Key& k : l.scaleYKeys) {
            o += "|K"; IN(CH_SCALE_Y); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
        }
        // Masking travels with the layer: role, invisible-mask flag, expand and
        // the group's base alpha.
        o += "|M"; IN(l.maskMode); o += ","; BL(l.maskInvisible); o += ",";
        BL(l.maskExpand); o += ","; FL(l.maskBase);
        if (l.isSwitch || l.switchBase != 0) {
            o += "|W"; BL(l.isSwitch); o += ","; IN(l.switchBase);
        }
        if (l.boneSetBase != 0) { o += "|V"; IN(l.boneSetBase); }
        if (l.flipH || l.flipV) {
            o += "|X"; BL(l.flipH); o += ","; BL(l.flipV);
        }
        if (l.blur > 0.0f) { o += "|E"; FL(l.blur); }
        if (l.smearFrames > 0) { o += "|H"; IN(l.smearFrames); }
        if (l.blend != 0) { o += "|F"; IN(l.blend); }
        if (l.dofImmune) o += "|D1";
        if (l.frameByFrame) o += "|Y1";
        if (l.depthSort || l.distanceSort) {
            o += "|S"; BL(l.depthSort); o += ","; BL(l.distanceSort);
        }
        if (l.isImage) o += "|I1";
        if (l.followLayer >= 0) {
            o += "|U"; IN(l.followLayer); o += ","; FL(l.followU);
            o += ","; BL(l.followRotate);
            o += ","; BL(l.followLockX); o += ","; BL(l.followLockY);
        }
        if (l.followBone >= 0) {
            o += "|Q"; IN(l.followBoneLayer); o += ","; IN(l.followBone);
            o += ","; BL(l.followLockX); o += ","; BL(l.followLockY);
        }
        if (l.rigidBone >= 0) {
            o += "|C"; IN(l.rigidBoneLayer); o += ","; IN(l.rigidBone);
        }
        if (l.scaleXBase != 1.0f || l.scaleYBase != 1.0f) {
            o += "|z"; FL(l.scaleXBase); o += ","; FL(l.scaleYBase);
        }
        if (l.noiseAmp > 0.0f) {
            o += "|A"; FL(l.noiseAmp); o += ","; IN(l.noiseInterval);
        }
        if (l.shadingOffset > 0.0f) {
            o += "|T"; FL(l.shadingAngle); o += ","; FL(l.shadingOffset); o += ",";
            FL(l.shadingBlur); o += ","; IN(l.shadingColor);
        }
        if (l.outlineWidth > 0.0f) {
            o += "|O"; FL(l.outlineWidth); o += ","; IN(l.outlineColor);
        }
        if (l.isParticle) {
            o += "|P"; FL(l.pRate); o += ","; FL(l.pLifetime); o += ","; FL(l.pSpeed);
            o += ","; FL(l.pAngle); o += ","; FL(l.pSpread); o += ","; FL(l.pGravity);
            o += ","; FL(l.pSize); o += ","; IN(l.pColor); o += ","; IN(l.pSeed);
        }
        if (l.shadowOpacity > 0.0f || l.shadowX != 0.0f || l.shadowY != 0.0f) {
            o += "|G"; FL(l.shadowX); o += ","; FL(l.shadowY); o += ","; FL(l.shadowOpacity);
        }
        if (l.lattice.active()) {
            o += "|L"; IN(l.lattice.cols); o += ","; IN(l.lattice.rows); o += ",";
            FL(l.lattice.x0); o += ","; FL(l.lattice.y0); o += ",";
            FL(l.lattice.x1); o += ","; FL(l.lattice.y1); o += ",";
            IN(l.lattice.interp); o += ","; IN(l.lattice.outside);
            for (int pi = 0; pi < l.lattice.count(); ++pi) {
                if (pi < static_cast<int>(l.lattice.bindings.size())) {
                    for (const auto& bind : l.lattice.bindings[pi]) {
                        o += "|l"; IN(pi); o += ","; IN(bind.first);
                        o += ","; FL(bind.second);
                    }
                }
                if (pi < static_cast<int>(l.lattice.rest.size())) {
                    o += "|p"; IN(pi); o += ","; FL(l.lattice.rest[pi].x);
                    o += ","; FL(l.lattice.rest[pi].y);
                }
            }
        }
        for (const PointTrack& tr : l.pointTracks) {
            if (!tr.bindings.empty()) {
                o += "|B"; IN(tr.anchorUid);
                for (const auto& bind : tr.bindings) {
                    o += ","; IN(bind.first); o += ","; FL(bind.second);
                }
            }
            for (int ch = 0; ch < 3; ++ch) {
                for (const Key& k : tr.keys[ch]) {
                    o += "|R"; IN(tr.anchorUid); o += ","; IN(ch); o += ","; IN(k.frame);
                    o += ","; FL(k.value); o += ","; IN(k.interp);
                }
            }
        }
        for (size_t bi = 0; bi < l.bones.size(); ++bi) {
            const Bone& b = l.bones[bi];
            o += "|N"; o += sanitize(b.name); o += ",";
            IN(b.parent); o += ",";
            FL(b.head.x); o += ","; FL(b.head.y); o += ","; FL(b.restAngle); o += ",";
            FL(b.length); o += ","; FL(b.strength); o += ",";
            FL(b.baseAngle); o += ","; FL(b.baseX); o += ","; FL(b.baseY); o += ",";
            IN(b.smartAction); o += ","; FL(b.baseScale); o += ",";
            IN(b.targetBone); o += ","; FL(b.minAngle); o += ","; FL(b.maxAngle); o += ",";
            BL(b.locked); o += ","; IN(b.set); o += ",";
            BL(b.hidden); o += ","; BL(b.shy); o += ","; IN(b.color); o += ",";
            BL(b.ignoredByIk); o += ","; BL(b.fixedAngle); o += ",";
            IN(b.angleControlParent); o += ","; FL(b.angleControlScale); o += ",";
            IN(b.angleControlDelay); o += ","; BL(b.constraints); o += ",";
            BL(b.showLabel); o += ",";
            IN(b.posControlParent); o += ","; FL(b.posControlScale); o += ",";
            IN(b.scaleControlParent); o += ","; FL(b.scaleControlScale); o += ",";
            FL(b.baseScaleX); o += ","; FL(b.baseScaleY); o += ",";
            IN(b.segments); o += ","; FL(b.easeIn); o += ","; FL(b.easeOut); o += ",";
            FL(b.scaleInX); o += ","; FL(b.scaleInY); o += ",";
            FL(b.scaleOutX); o += ","; FL(b.scaleOutY); o += ",";
            IN(static_cast<long long>(b.actionCons.size()));
            for (const BoneActionConstraint& ac : b.actionCons) {
                o += ","; IN(ac.action); o += ","; IN(ac.channel);
                o += ","; FL(ac.rangeMin); o += ","; FL(ac.rangeMax);
                o += ","; IN(ac.frameStart); o += ","; IN(ac.frameEnd);
                o += ","; FL(ac.influence);
            }
            for (int ch = 0; ch < 6; ++ch) {
                for (const Key& k : b.keys[ch]) {
                    o += "|J"; IN(static_cast<long long>(bi)); o += ","; IN(ch); o += ",";
                    IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp);
                }
            }
        }
        o += ";";
    }
    if (!g.actions.empty()) {
        o += "A"; IN(static_cast<long long>(g.actions.size())); o += ";";
        for (const Action& act : g.actions) {
            o += "G"; o += sanitize(act.name); o += ","; IN(act.length); o += ";";
            for (const ActionKey& k : act.keys) {
                if (k.pointUid > 0) {
                    o += "P"; IN(k.layer); o += ","; IN(k.pointUid); o += ","; IN(k.channel);
                    o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp); o += ";";
                } else if (k.bone < 0) {
                    o += "T"; IN(k.layer); o += ","; IN(k.channel); o += ",";
                    IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp); o += ";";
                } else {
                    o += "U"; IN(k.layer); o += ","; IN(k.bone); o += ","; IN(k.channel);
                    o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp); o += ";";
                }
            }
        }
    }
    // Camera: C<bases>; then Q<channel>,<frame>,<value>,<easing> keys.
    o += "C";
    for (int ch = 0; ch < 6; ++ch) { if (ch) o += ","; FL(g.camera.base[ch]); }
    o += ";";
    for (int ch = 0; ch < 6; ++ch) {
        for (const Key& k : g.camera.keys[ch]) {
            o += "Q"; IN(ch); o += ","; IN(k.frame); o += ","; FL(k.value); o += ","; IN(k.interp); o += ";";
        }
    }
    if (!g.audioName.empty())
        o += "X" + sanitize(g.audioName) + "|" + std::to_string(g.audioDurationMs) + "|" + g.audioEnvelope + ";";
    if (!g.bgImage.empty()) o += "I" + sanitize(g.bgImage) + ";";
    for (const Project::Marker& m : g.markers)
        o += "V" + std::to_string(m.frame) + "," + sanitize(m.name) + ";";
    if (!g.styles.empty()) {
        o += "O"; IN(static_cast<long long>(g.styles.size())); o += ";";
        for (const Style& st : g.styles) {
            o += "o"; o += sanitize(st.name); o += ","; IN(st.fillColor); o += ",";
            IN(st.strokeColor); o += ","; FL(st.width); o += ",";
            BL(st.hasFill); o += ","; BL(st.hasOutline); o += ",";
            BL(st.defineFill); o += ","; BL(st.defineStroke); o += ","; BL(st.defineWidth);
            o += ";";
        }
    }
    if (g.dofEnabled || g.cameraShake > 0.0f) {
        o += "W"; FL(g.focusDepth); o += ","; FL(g.focusRange); o += ",";
        FL(g.focusBlur); o += ","; FL(g.cameraShake); o += ",";
        BL(g.dofEnabled); o += ";";
    }
    if (!g.layerComps.empty()) {
        o += "K"; IN(static_cast<long long>(g.layerComps.size())); o += ";";
        for (const Project::LayerComp& comp : g.layerComps) {
            o += "k"; o += sanitize(comp.name); o += ",";
            IN(static_cast<long long>(comp.names.size())); o += ";";
            for (size_t i = 0; i < comp.names.size(); ++i) {
                o += "v"; o += sanitize(comp.names[i]); o += ",";
                IN(comp.visible[i]); o += ","; FL(comp.opacity[i]); o += ";";
            }
        }
    }
    for (const Frame& f : g.frames) {
        o += "D"; IN(f.durationMs); o += ";S"; IN(static_cast<long long>(f.shapes.size())); o += ";";
        for (const Shape& s : f.shapes) {
            o += "Y"; IN(s.type); o += ","; IN(s.color); o += ","; FL(s.width); o += ",";
            BL(s.fill); o += ","; IN(static_cast<long long>(s.pts.size()));
            for (const Pt& p : s.pts) { o += ","; FL(p.x); o += ","; FL(p.y); }
            if (s.type == 4 || s.type == 6) { o += ","; o += sanitize(s.text); o += ","; FL(s.size); }
            o += ";";
        }
        o += "P"; IN(static_cast<long long>(f.paths.size())); o += ";";
        for (const Path& p : f.paths) { o += serializePath(p); o += ";"; }
    }
    return o;
}

void load(const std::string& data) {
    std::vector<std::string> t = split(data, ';');
    if (t.size() < 6 || (t[0] != "MANTIS1" && t[0] != "MANTIS2")) return;
    bool hasPaths = t[0] == "MANTIS2";
    Project next;
    next.name = t[1];
    next.width = std::atoi(t[2].c_str());
    next.height = std::atoi(t[3].c_str());
    next.fps = std::atoi(t[4].c_str());
    int frameCount = 0;
    size_t index = 6;
    if (t.size() > 6 && !t[5].empty() && t[5][0] == 'B') {
        next.background = std::atoi(t[5].substr(1).c_str());
        frameCount = std::atoi(t[6].substr(1).c_str());
        index = 7;
    } else {
        frameCount = std::atoi(t[5].substr(1).c_str());
    }
    // Optional layer block (newer files): L<count>; then Z tokens.
    if (index < t.size() && !t[index].empty() && t[index][0] == 'L') {
        int layerCount = std::atoi(t[index].substr(1).c_str());
        ++index;
        for (int li = 0; li < layerCount && index < t.size(); ++li, ++index) {
            if (t[index].empty() || t[index][0] != 'Z') continue;
            std::vector<std::string> parts = split(t[index].substr(1), '|');
            Layer l;
            if (!parts.empty()) l.name = parts[0];
            if (parts.size() > 1) l.visible = std::atoi(parts[1].c_str()) != 0;
            if (parts.size() > 2) l.opacity = static_cast<float>(std::atof(parts[2].c_str()));
            if (parts.size() > 3) l.parent = std::atoi(parts[3].c_str());
            if (parts.size() > 4) l.locked = std::atoi(parts[4].c_str()) != 0;
            if (parts.size() > 5) l.color = std::atoi(parts[5].c_str());
            // Channel bases, then optional K<channel>,<frame>,<value> keys.
            for (int ch = 0; ch < CH_COUNT && static_cast<int>(parts.size()) > 6 + ch; ++ch) {
                l.base[ch] = static_cast<float>(std::atof(parts[6 + ch].c_str()));
            }
            for (size_t pi = 6 + CH_COUNT; pi < parts.size(); ++pi) {
                const std::string& kv = parts[pi];
                if (kv.size() > 1 && kv[0] == 'B') {
                    std::vector<std::string> bp = split(kv.substr(1), ',');
                    if (bp.size() >= 2) {
                        int uid = std::atoi(bp[0].c_str());
                        if (uid > 0) {
                            PointTrack* tr = findPointTrack(l, uid, true);
                            if (tr) {
                                tr->bindings.clear();
                                for (size_t bi = 1; bi + 1 < bp.size(); bi += 2) {
                                    tr->bindings.emplace_back(
                                        std::atoi(bp[bi].c_str()),
                                        static_cast<float>(std::atof(bp[bi + 1].c_str())));
                                }
                            }
                        }
                    }
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'R') {
                    std::vector<std::string> rp = split(kv.substr(1), ',');
                    if (rp.size() >= 4) {
                        int uid = std::atoi(rp[0].c_str());
                        int ch = std::atoi(rp[1].c_str());
                        if (uid > 0 && ch >= 0 && ch < 3) {
                            PointTrack* tr = findPointTrack(l, uid, true);
                            if (tr) {
                                Key k;
                                k.frame = std::atoi(rp[2].c_str());
                                k.value = static_cast<float>(std::atof(rp[3].c_str()));
                                if (rp.size() > 4) k.interp = std::atoi(rp[4].c_str());
                                tr->keys[ch].push_back(k);
                            }
                        }
                    }
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'G') {
                    std::vector<std::string> gp = split(kv.substr(1), ',');
                    if (gp.size() > 0) l.shadowX = static_cast<float>(std::atof(gp[0].c_str()));
                    if (gp.size() > 1) l.shadowY = static_cast<float>(std::atof(gp[1].c_str()));
                    if (gp.size() > 2) l.shadowOpacity = static_cast<float>(std::atof(gp[2].c_str()));
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'H') {
                    l.smearFrames = std::atoi(kv.substr(1).c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'F') {
                    l.blend = std::atoi(kv.substr(1).c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'D') {
                    l.dofImmune = std::atoi(kv.substr(1).c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'Y') {
                    l.frameByFrame = std::atoi(kv.substr(1).c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'S') {
                    std::vector<std::string> sp = split(kv.substr(1), ',');
                    if (sp.size() > 0) l.depthSort = std::atoi(sp[0].c_str()) != 0;
                    if (sp.size() > 1) l.distanceSort = std::atoi(sp[1].c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'I') {
                    l.isImage = std::atoi(kv.substr(1).c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'Q') {
                    std::vector<std::string> qp = split(kv.substr(1), ',');
                    if (qp.size() > 0) l.followBoneLayer = std::atoi(qp[0].c_str());
                    if (qp.size() > 1) l.followBone = std::atoi(qp[1].c_str());
                    if (qp.size() > 2) l.followLockX = std::atoi(qp[2].c_str()) != 0;
                    if (qp.size() > 3) l.followLockY = std::atoi(qp[3].c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'C') {
                    std::vector<std::string> cp = split(kv.substr(1), ',');
                    if (cp.size() > 0) l.rigidBoneLayer = std::atoi(cp[0].c_str());
                    if (cp.size() > 1) l.rigidBone = std::atoi(cp[1].c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'z') {
                    std::vector<std::string> zp = split(kv.substr(1), ',');
                    if (zp.size() > 0) l.scaleXBase = static_cast<float>(std::atof(zp[0].c_str()));
                    if (zp.size() > 1) l.scaleYBase = static_cast<float>(std::atof(zp[1].c_str()));
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'A') {
                    std::vector<std::string> ap = split(kv.substr(1), ',');
                    if (ap.size() > 0) l.noiseAmp = static_cast<float>(std::atof(ap[0].c_str()));
                    if (ap.size() > 1) l.noiseInterval = std::max(1, std::atoi(ap[1].c_str()));
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'U') {
                    std::vector<std::string> up = split(kv.substr(1), ',');
                    if (up.size() > 0) l.followLayer = std::atoi(up[0].c_str());
                    if (up.size() > 1) l.followU = static_cast<float>(std::atof(up[1].c_str()));
                    if (up.size() > 2) l.followRotate = std::atoi(up[2].c_str()) != 0;
                    if (up.size() > 3) l.followLockX = std::atoi(up[3].c_str()) != 0;
                    if (up.size() > 4) l.followLockY = std::atoi(up[4].c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'T') {
                    std::vector<std::string> tp = split(kv.substr(1), ',');
                    if (tp.size() > 0) l.shadingAngle = static_cast<float>(std::atof(tp[0].c_str()));
                    if (tp.size() > 1) l.shadingOffset = static_cast<float>(std::atof(tp[1].c_str()));
                    if (tp.size() > 2) l.shadingBlur = static_cast<float>(std::atof(tp[2].c_str()));
                    if (tp.size() > 3) l.shadingColor = std::atoi(tp[3].c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'O') {
                    std::vector<std::string> op = split(kv.substr(1), ',');
                    if (op.size() > 0) l.outlineWidth = static_cast<float>(std::atof(op[0].c_str()));
                    if (op.size() > 1) l.outlineColor = std::atoi(op[1].c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'P') {
                    std::vector<std::string> pp = split(kv.substr(1), ',');
                    l.isParticle = true;
                    if (pp.size() > 0) l.pRate = static_cast<float>(std::atof(pp[0].c_str()));
                    if (pp.size() > 1) l.pLifetime = static_cast<float>(std::atof(pp[1].c_str()));
                    if (pp.size() > 2) l.pSpeed = static_cast<float>(std::atof(pp[2].c_str()));
                    if (pp.size() > 3) l.pAngle = static_cast<float>(std::atof(pp[3].c_str()));
                    if (pp.size() > 4) l.pSpread = static_cast<float>(std::atof(pp[4].c_str()));
                    if (pp.size() > 5) l.pGravity = static_cast<float>(std::atof(pp[5].c_str()));
                    if (pp.size() > 6) l.pSize = static_cast<float>(std::atof(pp[6].c_str()));
                    if (pp.size() > 7) l.pColor = std::atoi(pp[7].c_str());
                    if (pp.size() > 8) l.pSeed = std::atoi(pp[8].c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'E') {
                    l.blur = static_cast<float>(std::atof(kv.substr(1).c_str()));
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'X') {
                    std::vector<std::string> xp = split(kv.substr(1), ',');
                    if (xp.size() > 0) l.flipH = std::atoi(xp[0].c_str()) != 0;
                    if (xp.size() > 1) l.flipV = std::atoi(xp[1].c_str()) != 0;
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'L') {
                    std::vector<std::string> lp = split(kv.substr(1), ',');
                    if (lp.size() > 0) l.lattice.cols = std::max(0, std::atoi(lp[0].c_str()));
                    if (lp.size() > 1) l.lattice.rows = std::max(0, std::atoi(lp[1].c_str()));
                    if (lp.size() > 2) l.lattice.x0 = static_cast<float>(std::atof(lp[2].c_str()));
                    if (lp.size() > 3) l.lattice.y0 = static_cast<float>(std::atof(lp[3].c_str()));
                    if (lp.size() > 4) l.lattice.x1 = static_cast<float>(std::atof(lp[4].c_str()));
                    if (lp.size() > 5) l.lattice.y1 = static_cast<float>(std::atof(lp[5].c_str()));
                    if (lp.size() > 6) l.lattice.interp = std::atoi(lp[6].c_str());
                    if (lp.size() > 7) l.lattice.outside = std::atoi(lp[7].c_str());
                    int count = l.lattice.count();
                    l.lattice.bindings.assign(static_cast<size_t>(std::max(0, count)), {});
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'l') {
                    std::vector<std::string> lp = split(kv.substr(1), ',');
                    if (lp.size() >= 3) {
                        int pt = std::atoi(lp[0].c_str());
                        int bone = std::atoi(lp[1].c_str());
                        float weight = static_cast<float>(std::atof(lp[2].c_str()));
                        if (pt >= 0 && pt < l.lattice.count()) {
                            if (static_cast<int>(l.lattice.bindings.size()) <= pt)
                                l.lattice.bindings.resize(static_cast<size_t>(pt + 1));
                            l.lattice.bindings[pt].emplace_back(bone, weight);
                        }
                    }
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'p') {
                    std::vector<std::string> pp = split(kv.substr(1), ',');
                    if (pp.size() >= 3) {
                        int pt = std::atoi(pp[0].c_str());
                        if (pt >= 0 && pt < l.lattice.count()) {
                            if (static_cast<int>(l.lattice.rest.size()) != l.lattice.count())
                                l.lattice.rest.assign(
                                    static_cast<size_t>(l.lattice.count()), V2());
                            l.lattice.rest[pt] = V2{
                                static_cast<float>(std::atof(pp[1].c_str())),
                                static_cast<float>(std::atof(pp[2].c_str()))};
                        }
                    }
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'N') {
                    std::vector<std::string> np = split(kv.substr(1), ',');
                    Bone b;
                    if (np.size() > 0) b.name = np[0];
                    if (np.size() > 1) b.parent = std::atoi(np[1].c_str());
                    if (np.size() > 2) b.head.x = static_cast<float>(std::atof(np[2].c_str()));
                    if (np.size() > 3) b.head.y = static_cast<float>(std::atof(np[3].c_str()));
                    if (np.size() > 4) b.restAngle = static_cast<float>(std::atof(np[4].c_str()));
                    if (np.size() > 5) b.length = static_cast<float>(std::atof(np[5].c_str()));
                    if (np.size() > 6) b.strength = static_cast<float>(std::atof(np[6].c_str()));
                    if (np.size() > 7) b.baseAngle = static_cast<float>(std::atof(np[7].c_str()));
                    if (np.size() > 8) b.baseX = static_cast<float>(std::atof(np[8].c_str()));
                    if (np.size() > 9) b.baseY = static_cast<float>(std::atof(np[9].c_str()));
                    if (np.size() > 10) b.smartAction = std::atoi(np[10].c_str());
                    if (np.size() > 11) b.baseScale = static_cast<float>(std::atof(np[11].c_str()));
                    if (np.size() > 12) b.targetBone = std::atoi(np[12].c_str());
                    if (np.size() > 13) b.minAngle = static_cast<float>(std::atof(np[13].c_str()));
                    if (np.size() > 14) b.maxAngle = static_cast<float>(std::atof(np[14].c_str()));
                    if (np.size() > 15) b.locked = std::atoi(np[15].c_str()) != 0;
                    if (np.size() > 16) b.set = std::atoi(np[16].c_str());
                    if (np.size() > 17) b.hidden = std::atoi(np[17].c_str()) != 0;
                    if (np.size() > 18) b.shy = std::atoi(np[18].c_str()) != 0;
                    if (np.size() > 19) b.color = std::atoi(np[19].c_str());
                    if (np.size() > 20) b.ignoredByIk = std::atoi(np[20].c_str()) != 0;
                    if (np.size() > 21) b.fixedAngle = std::atoi(np[21].c_str()) != 0;
                    if (np.size() > 22) b.angleControlParent = std::atoi(np[22].c_str());
                    if (np.size() > 23) b.angleControlScale = static_cast<float>(std::atof(np[23].c_str()));
                    if (np.size() > 24) b.angleControlDelay = std::atoi(np[24].c_str());
                    if (np.size() > 25) b.constraints = std::atoi(np[25].c_str()) != 0;
                    if (np.size() > 26) b.showLabel = std::atoi(np[26].c_str()) != 0;
                    if (np.size() > 27) b.posControlParent = std::atoi(np[27].c_str());
                    if (np.size() > 28) b.posControlScale = static_cast<float>(std::atof(np[28].c_str()));
                    if (np.size() > 29) b.scaleControlParent = std::atoi(np[29].c_str());
                    if (np.size() > 30) b.scaleControlScale = static_cast<float>(std::atof(np[30].c_str()));
                    if (np.size() > 31) b.baseScaleX = static_cast<float>(std::atof(np[31].c_str()));
                    if (np.size() > 32) b.baseScaleY = static_cast<float>(std::atof(np[32].c_str()));
                    if (np.size() > 33) b.segments = std::atoi(np[33].c_str());
                    if (np.size() > 34) b.easeIn = static_cast<float>(std::atof(np[34].c_str()));
                    if (np.size() > 35) b.easeOut = static_cast<float>(std::atof(np[35].c_str()));
                    if (np.size() > 36) b.scaleInX = static_cast<float>(std::atof(np[36].c_str()));
                    if (np.size() > 37) b.scaleInY = static_cast<float>(std::atof(np[37].c_str()));
                    if (np.size() > 38) b.scaleOutX = static_cast<float>(std::atof(np[38].c_str()));
                    if (np.size() > 39) b.scaleOutY = static_cast<float>(std::atof(np[39].c_str()));
                    if (np.size() > 40) {
                        int acCount = std::max(0, std::atoi(np[40].c_str()));
                        size_t pi = 41;
                        for (int ci = 0; ci < acCount && pi + 6 < np.size(); ++ci, pi += 7) {
                            BoneActionConstraint ac;
                            ac.action = std::atoi(np[pi].c_str());
                            ac.channel = std::atoi(np[pi + 1].c_str());
                            ac.rangeMin = static_cast<float>(std::atof(np[pi + 2].c_str()));
                            ac.rangeMax = static_cast<float>(std::atof(np[pi + 3].c_str()));
                            ac.frameStart = std::atoi(np[pi + 4].c_str());
                            ac.frameEnd = std::atoi(np[pi + 5].c_str());
                            ac.influence = static_cast<float>(std::atof(np[pi + 6].c_str()));
                            b.actionCons.push_back(ac);
                        }
                    }
                    l.bones.push_back(b);
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'J') {
                    std::vector<std::string> jp = split(kv.substr(1), ',');
                    if (jp.size() >= 4) {
                        int bi = std::atoi(jp[0].c_str());
                        int ch = std::atoi(jp[1].c_str());
                        Key k;
                        k.frame = std::atoi(jp[2].c_str());
                        k.value = static_cast<float>(std::atof(jp[3].c_str()));
                        if (jp.size() > 4) k.interp = std::atoi(jp[4].c_str());
                        if (bi >= 0 && bi < static_cast<int>(l.bones.size()) &&
                            ch >= 0 && ch < 6)
                            l.bones[bi].keys[ch].push_back(k);
                    }
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'V') {
                    l.boneSetBase = std::atoi(kv.substr(1).c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'W') {
                    std::vector<std::string> wp = split(kv.substr(1), ',');
                    if (wp.size() > 0) l.isSwitch = std::atoi(wp[0].c_str()) != 0;
                    if (wp.size() > 1) l.switchBase = std::atoi(wp[1].c_str());
                    continue;
                }
                if (kv.size() > 1 && kv[0] == 'M') {
                    std::vector<std::string> mp = split(kv.substr(1), ',');
                    if (mp.size() > 0) l.maskMode = std::atoi(mp[0].c_str());
                    if (mp.size() > 1) l.maskInvisible = std::atoi(mp[1].c_str()) != 0;
                    if (mp.size() > 2) l.maskExpand = std::atoi(mp[2].c_str()) != 0;
                    if (mp.size() > 3) l.maskBase = std::atoi(mp[3].c_str());
                    continue;
                }
                if (kv.size() < 2 || kv[0] != 'K') continue;
                std::vector<std::string> kp = split(kv.substr(1), ',');
                if (kp.size() < 3) continue;
                int ch = std::atoi(kp[0].c_str());
                int kf = std::atoi(kp[1].c_str());
                float value = static_cast<float>(std::atof(kp[2].c_str()));
                if (ch < 0 || ch > CH_SCALE_Y) continue;
                Key k;
                k.frame = kf;
                k.value = value;
                if (kp.size() > 3) k.interp = std::atoi(kp[3].c_str());
                else if (ch == CH_VISIBLE || ch == CH_SWITCH || ch == CH_BONE_SET)
                    k.interp = INTERP_HOLD;
                if (ch == CH_SWITCH) l.switchKeys.push_back(k);
                else if (ch == CH_BONE_SET) l.boneSetKeys.push_back(k);
                else if (ch == CH_SCALE_X) l.scaleXKeys.push_back(k);
                else if (ch == CH_SCALE_Y) l.scaleYKeys.push_back(k);
                else l.keys[ch].push_back(k);
            }
            for (int ch = 0; ch < CH_COUNT; ++ch) {
                std::sort(l.keys[ch].begin(), l.keys[ch].end(),
                    [](const Key& a, const Key& b) { return a.frame < b.frame; });
            }
            // Visibility and opacity live in the header fields too; keep the
            // channel bases in sync with them for older files.
            l.base[CH_VISIBLE] = l.visible ? 1.0f : 0.0f;
            l.base[CH_OPACITY] = l.opacity;
            for (Bone& b : l.bones) {
                for (int ch = 0; ch < 6; ++ch) {
                    std::sort(b.keys[ch].begin(), b.keys[ch].end(),
                        [](const Key& a, const Key& k) { return a.frame < k.frame; });
                }
            }
            for (PointTrack& tr : l.pointTracks) {
                for (int ch = 0; ch < 3; ++ch) {
                    std::sort(tr.keys[ch].begin(), tr.keys[ch].end(),
                        [](const Key& a, const Key& k) { return a.frame < k.frame; });
                }
            }
            std::sort(l.scaleXKeys.begin(), l.scaleXKeys.end(),
                [](const Key& a, const Key& b) { return a.frame < b.frame; });
            std::sort(l.scaleYKeys.begin(), l.scaleYKeys.end(),
                [](const Key& a, const Key& b) { return a.frame < b.frame; });
            next.layers.push_back(l);
        }
    }
    // Optional action block: A<count>; then G<name>,<length>; and T/U keys.
    if (index < t.size() && !t[index].empty() && t[index][0] == 'A') {
        int actionCount = std::atoi(t[index].substr(1).c_str());
        ++index;
        for (int ai = 0; ai < actionCount && index < t.size(); ++ai) {
            if (t[index].empty() || t[index][0] != 'G') break;
            std::vector<std::string> gp = split(t[index].substr(1), ',');
            Action act;
            if (!gp.empty()) act.name = gp[0];
            if (gp.size() > 1) act.length = std::atoi(gp[1].c_str());
            ++index;
            while (index < t.size() && !t[index].empty() &&
                   (t[index][0] == 'T' || t[index][0] == 'U' || t[index][0] == 'P')) {
                std::vector<std::string> kp = split(t[index].substr(1), ',');
                ActionKey k;
                if (t[index][0] == 'P' && kp.size() >= 6) {
                    k.layer = std::atoi(kp[0].c_str());
                    k.pointUid = std::atoi(kp[1].c_str());
                    k.channel = std::atoi(kp[2].c_str());
                    k.frame = std::atoi(kp[3].c_str());
                    k.value = static_cast<float>(std::atof(kp[4].c_str()));
                    k.interp = std::atoi(kp[5].c_str());
                } else if (t[index][0] == 'T' && kp.size() >= 5) {
                    k.layer = std::atoi(kp[0].c_str());
                    k.channel = std::atoi(kp[1].c_str());
                    k.frame = std::atoi(kp[2].c_str());
                    k.value = static_cast<float>(std::atof(kp[3].c_str()));
                    k.interp = std::atoi(kp[4].c_str());
                } else if (t[index][0] == 'U' && kp.size() >= 6) {
                    k.layer = std::atoi(kp[0].c_str());
                    k.bone = std::atoi(kp[1].c_str());
                    k.channel = std::atoi(kp[2].c_str());
                    k.frame = std::atoi(kp[3].c_str());
                    k.value = static_cast<float>(std::atof(kp[4].c_str()));
                    k.interp = std::atoi(kp[5].c_str());
                } else {
                    ++index;
                    continue;
                }
                act.keys.push_back(k);
                ++index;
            }
            next.actions.push_back(act);
        }
    }
    if (index < t.size() && !t[index].empty() && t[index][0] == 'C') {
        std::vector<std::string> cp = split(t[index].substr(1), ',');
        for (int ch = 0; ch < 6 && ch < static_cast<int>(cp.size()); ++ch)
            next.camera.base[ch] = static_cast<float>(std::atof(cp[ch].c_str()));
        ++index;
        while (index < t.size() && !t[index].empty() && t[index][0] == 'Q') {
            std::vector<std::string> kp = split(t[index].substr(1), ',');
            if (kp.size() >= 4) {
                int ch = std::atoi(kp[0].c_str());
                if (ch >= 0 && ch < 6) {
                    Key k;
                    k.frame = std::atoi(kp[1].c_str());
                    k.value = static_cast<float>(std::atof(kp[2].c_str()));
                    k.interp = std::atoi(kp[3].c_str());
                    next.camera.keys[ch].push_back(k);
                }
            }
            ++index;
        }
        for (int ch = 0; ch < 6; ++ch) {
            std::sort(next.camera.keys[ch].begin(), next.camera.keys[ch].end(),
                [](const Key& a, const Key& b) { return a.frame < b.frame; });
        }
    }
    // Audio and background references, in whichever order they were written.
    while (index < t.size() && !t[index].empty() &&
           (t[index][0] == 'X' || t[index][0] == 'I' || t[index][0] == 'V')) {
        if (t[index][0] == 'V') {
            std::vector<std::string> mp = split(t[index].substr(1), ',');
            Project::Marker m;
            if (mp.size() > 0) m.frame = std::atoi(mp[0].c_str());
            if (mp.size() > 1) m.name = mp[1];
            next.markers.push_back(m);
        } else if (t[index][0] == 'X') {
            std::vector<std::string> xp = split(t[index].substr(1), '|');
            if (xp.size() > 0) next.audioName = xp[0];
            if (xp.size() > 1) next.audioDurationMs = std::atoi(xp[1].c_str());
            if (xp.size() > 2) next.audioEnvelope = xp[2];
        } else {
            next.bgImage = t[index].substr(1);
        }
        ++index;
    }
    if (index < t.size() && !t[index].empty() && t[index][0] == 'O') {
        int styleCount = std::atoi(t[index].substr(1).c_str());
        ++index;
        for (int si = 0; si < styleCount && index < t.size(); ++si, ++index) {
            if (t[index].empty() || t[index][0] != 'o') continue;
            std::vector<std::string> sp = split(t[index].substr(1), ',');
            Style st;
            if (sp.size() > 0) st.name = sp[0];
            if (sp.size() > 1) st.fillColor = std::atoi(sp[1].c_str());
            if (sp.size() > 2) st.strokeColor = std::atoi(sp[2].c_str());
            if (sp.size() > 3) st.width = static_cast<float>(std::atof(sp[3].c_str()));
            if (sp.size() > 4) st.hasFill = std::atoi(sp[4].c_str()) != 0;
            if (sp.size() > 5) st.hasOutline = std::atoi(sp[5].c_str()) != 0;
            if (sp.size() > 6) st.defineFill = std::atoi(sp[6].c_str()) != 0;
            if (sp.size() > 7) st.defineStroke = std::atoi(sp[7].c_str()) != 0;
            if (sp.size() > 8) st.defineWidth = std::atoi(sp[8].c_str()) != 0;
            next.styles.push_back(st);
        }
    }
    if (index < t.size() && !t[index].empty() && t[index][0] == 'W') {
        std::vector<std::string> wp = split(t[index].substr(1), ',');
        // Legacy W tokens were only written when DOF was on; newer ones
        // carry the flag explicitly as the fifth field.
        next.dofEnabled = wp.size() > 4 ? std::atoi(wp[4].c_str()) != 0 : true;
        if (wp.size() > 0) next.focusDepth = static_cast<float>(std::atof(wp[0].c_str()));
        if (wp.size() > 1) next.focusRange = static_cast<float>(std::atof(wp[1].c_str()));
        if (wp.size() > 2) next.focusBlur = static_cast<float>(std::atof(wp[2].c_str()));
        if (wp.size() > 3) next.cameraShake = static_cast<float>(std::atof(wp[3].c_str()));
        ++index;
    }
    if (index < t.size() && !t[index].empty() && t[index][0] == 'K') {
        int compCount = std::atoi(t[index].substr(1).c_str());
        ++index;
        for (int ci = 0; ci < compCount && index < t.size(); ++ci) {
            if (t[index].empty() || t[index][0] != 'k') break;
            std::vector<std::string> kp = split(t[index].substr(1), ',');
            Project::LayerComp comp;
            if (kp.size() > 0) comp.name = kp[0];
            int entries = kp.size() > 1 ? std::atoi(kp[1].c_str()) : 0;
            ++index;
            for (int ei = 0; ei < entries && index < t.size(); ++ei, ++index) {
                if (t[index].empty() || t[index][0] != 'v') continue;
                std::vector<std::string> vp = split(t[index].substr(1), ',');
                if (vp.size() < 3) continue;
                comp.names.push_back(vp[0]);
                comp.visible.push_back(std::atoi(vp[1].c_str()));
                comp.opacity.push_back(static_cast<float>(std::atof(vp[2].c_str())));
            }
            next.layerComps.push_back(comp);
        }
    }
    for (int fi = 0; fi < frameCount && index < t.size(); ++fi) {
        Frame f;
        if (t[index].size() > 1 && t[index][0] == 'D') f.durationMs = std::atol(t[index].substr(1).c_str());
        ++index;
        if (index >= t.size()) break;
        int shapeCount = 0;
        if (t[index].size() > 1 && t[index][0] == 'S') shapeCount = std::atoi(t[index].substr(1).c_str());
        ++index;
        for (int si = 0; si < shapeCount && index < t.size(); ++si, ++index) {
            const std::string& token = t[index];
            if (token.empty() || token[0] != 'Y') continue;
            std::vector<std::string> p = split(token.substr(1), ',');
            if (p.size() < 5) continue;
            Shape s;
            s.type = std::atoi(p[0].c_str());
            s.color = std::atoi(p[1].c_str());
            s.width = static_cast<float>(std::atof(p[2].c_str()));
            s.fill = std::atoi(p[3].c_str()) != 0;
            int n = std::atoi(p[4].c_str());
            for (int k = 0; k < n && 5 + k * 2 + 1 < static_cast<int>(p.size()); ++k) {
                s.pts.push_back({static_cast<float>(std::atof(p[5 + k * 2].c_str())),
                                 static_cast<float>(std::atof(p[5 + k * 2 + 1].c_str()))});
            }
            if ((s.type == 4 || s.type == 6) && p.size() > 5 + static_cast<size_t>(n) * 2) {
                s.text = p[5 + n * 2];
                if (p.size() > 6 + static_cast<size_t>(n) * 2)
                    s.size = static_cast<float>(std::atof(p[6 + n * 2].c_str()));
            }
            f.shapes.push_back(s);
        }
        if (hasPaths && index < t.size() && t[index].size() > 1 && t[index][0] == 'P') {
            int pathCount = std::atoi(t[index].substr(1).c_str());
            ++index;
            for (int pi = 0; pi < pathCount && index < t.size(); ++pi, ++index) {
                Path path;
                if (parsePathToken(t[index], path)) f.paths.push_back(path);
            }
        }
        next.frames.push_back(f);
    }
    if (next.frames.empty()) next.frames.push_back(Frame());
    if (next.layers.empty()) next.layers.push_back(Layer());
    next.activeLayer = 0;
    g = next;
    g.activePath = -1;
    g.selectedPath = -1;
    g.selectedAnchor = -1;
    g.selectedSegment = -1;
    // Older files have no anchor ids. Give every anchor one and keep the
    // counter ahead of every stored id, so point tracks stay unique.
    int maxUid = 0;
    for (const Frame& f : g.frames)
        for (const Path& p : f.paths)
            for (const Anchor& a : p.anchors) maxUid = std::max(maxUid, a.uid);
    nextAnchorUid = std::max(nextAnchorUid, maxUid + 1);
    for (Frame& f : g.frames)
        for (Path& p : f.paths) assignUids(p);
}

Path makePrimitivePath(int kind, float x1, float y1, float x2, float y2,
                       float width, bool fill, bool outline, int fillColor, int strokeColor) {
    Path p;
    p.strokeWidth = width;
    p.hasFill = fill;
    p.hasOutline = outline;
    p.fillColor = fillColor;
    p.strokeColor = strokeColor;
    auto add = [&](float x, float y, int curvature = 0) {
        Anchor a;
        a.pos = v2(x, y);
        a.curvature = curvature;
        a.width = width;
        p.anchors.push_back(a);
    };
    float left = std::min(x1, x2), right = std::max(x1, x2);
    float top = std::min(y1, y2), bottom = std::max(y1, y2);
    if (kind == 0) { // line
        p.closed = false;
        p.hasFill = false;
        add(x1, y1); add(x2, y2);
    } else if (kind == 1) { // rectangle
        p.closed = true;
        add(left, top); add(right, top); add(right, bottom); add(left, bottom);
    } else if (kind == 2) { // ellipse, four cubic anchors
        constexpr float k = 0.55228475f;
        float cx = (left + right) * 0.5f, cy = (top + bottom) * 0.5f;
        float rx = (right - left) * 0.5f, ry = (bottom - top) * 0.5f;
        add(cx + rx, cy, 1); add(cx, cy + ry, 1);
        add(cx - rx, cy, 1); add(cx, cy - ry, 1);
        p.anchors[0].inHandle = v2(0.0f, -k * ry);
        p.anchors[0].outHandle = v2(0.0f, k * ry);
        p.anchors[1].inHandle = v2(k * rx, 0.0f);
        p.anchors[1].outHandle = v2(-k * rx, 0.0f);
        p.anchors[2].inHandle = v2(0.0f, k * ry);
        p.anchors[2].outHandle = v2(0.0f, -k * ry);
        p.anchors[3].inHandle = v2(-k * rx, 0.0f);
        p.anchors[3].outHandle = v2(k * rx, 0.0f);
        p.closed = true;
    } else if (kind == 3) { // triangle
        p.closed = true;
        add((x1 + x2) * 0.5f, y1); add(x2, y2); add(x1, y2);
    } else if (kind == 4) { // diamond
        p.closed = true;
        add((x1 + x2) * 0.5f, y1); add(x2, (y1 + y2) * 0.5f);
        add((x1 + x2) * 0.5f, y2); add(x1, (y1 + y2) * 0.5f);
    }
    rebuildSegments(p);
    return p;
}

Path pathFromPolyline(const std::vector<V2>& raw, int simplifyValue, bool sharpCorners,
                      bool fill, bool outline, int fillColor, int strokeColor, float width) {
    // Freehand "Angle tolerance": points that deviate less than this are
    // removed. The previous mapping was far too fine and kept almost every
    // touch sample, which is why freehand strokes had too many points.
    float tolerance = static_cast<float>(std::max(0, std::min(100, simplifyValue)));
    // Tolerance 0 keeps every captured point, as the reference Freehand option
    // promises.
    float epsilon = tolerance <= 0.0f ? 0.00001f : (0.0005f + tolerance * 0.00022f);
    std::vector<Pt> legacy;
    for (const V2& p : raw) legacy.push_back(Pt{p.x, p.y});
    if (!sharpCorners && legacy.size() > 2) {
        // Light [1 2 1]/4 smoothing kills touch jitter hooks at the stroke
        // ends without moving corners the user deliberately drew sharp.
        std::vector<Pt> smoothed = legacy;
        for (size_t i = 1; i + 1 < legacy.size(); ++i) {
            smoothed[i].x = (legacy[i - 1].x + 2.0f * legacy[i].x + legacy[i + 1].x) * 0.25f;
            smoothed[i].y = (legacy[i - 1].y + 2.0f * legacy[i].y + legacy[i + 1].y) * 0.25f;
        }
        legacy = smoothed;
    }
    std::vector<Pt> reduced = simplifyWithEpsilon(legacy, epsilon);
    Path p;
    p.hasFill = fill;
    p.hasOutline = outline;
    p.fillColor = fillColor;
    p.strokeColor = strokeColor;
    p.strokeWidth = width;
    p.closed = false;
    for (const Pt& pt : reduced) {
        Anchor a;
        a.pos = v2(pt.x, pt.y);
        a.width = width;
        p.anchors.push_back(a);
    }
    for (size_t i = 1; i + 1 < p.anchors.size(); ++i) {
        V2 prev = p.anchors[i - 1].pos;
        V2 cur = p.anchors[i].pos;
        V2 next = p.anchors[i + 1].pos;
        V2 incoming = cur - prev;
        V2 outgoing = next - cur;
        float turn = std::abs(incoming.x * outgoing.y - incoming.y * outgoing.x);
        float denom = length(incoming) * length(outgoing);
        bool corner = sharpCorners && denom > 1e-8f && turn / denom > 0.34f;
        if (corner) {
            p.anchors[i].curvature = 0;
            p.anchors[i].inHandle = incoming * 0.18f;
            p.anchors[i].outHandle = outgoing * 0.18f;
        } else {
            p.anchors[i].curvature = 1;
            V2 tangent = (next - prev) * (1.0f / 6.0f);
            p.anchors[i].inHandle = tangent * -1.0f;
            p.anchors[i].outHandle = tangent;
        }
    }
    if (!p.anchors.empty()) {
        p.anchors.front().curvature = 0;
        p.anchors.back().curvature = 0;
        p.anchors.front().outHandle = (p.anchors.size() > 1 ? p.anchors[1].pos - p.anchors[0].pos : V2{}) * (1.0f / 3.0f);
        p.anchors.back().inHandle = (p.anchors.size() > 1 ? p.anchors.back().pos - p.anchors[p.anchors.size() - 2].pos : V2{}) * (1.0f / 3.0f);
    }
    rebuildSegments(p);
    return p;
}

bool nearestPathSegment(const Path& p, const V2& hit, int& segOut, float& tOut, float& distOut) {
    int count = segmentCount(p);
    bool found = false;
    distOut = 1e9f;
    for (int i = 0; i < count; ++i) {
        if (i < static_cast<int>(p.segments.size()) && !p.segments[i].on) continue;
        int j = (i + 1) % static_cast<int>(p.anchors.size());
        const Anchor& a = p.anchors[i];
        const Anchor& b = p.anchors[j];
        if (a.hidden || b.hidden) continue;
        V2 p0 = a.pos, p1 = segmentStartHandle(a), p2 = segmentEndHandle(b), p3 = b.pos;
        V2 prev = p0;
        for (int s = 1; s <= 16; ++s) {
            float t = static_cast<float>(s) / 16.0f;
            V2 cur = cubicPoint(p0, p1, p2, p3, t);
            float segT = 0.0f;
            float d = distanceToSegmentV2(hit, prev, cur, segT);
            if (d < distOut) {
                distOut = d;
                segOut = i;
                tOut = (static_cast<float>(s - 1) + segT) / 16.0f;
                found = true;
            }
            prev = cur;
        }
    }
    return found;
}

int splitPathSegment(Path& p, int segId, float t) {
    int count = segmentCount(p);
    if (segId < 0 || segId >= count) return -1;
    t = std::max(0.02f, std::min(0.98f, t));
    int j = (segId + 1) % static_cast<int>(p.anchors.size());
    Anchor& a = p.anchors[segId];
    Anchor& b = p.anchors[j];
    V2 p0 = a.pos, p1 = segmentStartHandle(a), p2 = segmentEndHandle(b), p3 = b.pos;
    V2 p01 = lerpV2(p0, p1, t), p12 = lerpV2(p1, p2, t), p23 = lerpV2(p2, p3, t);
    V2 p012 = lerpV2(p01, p12, t), p123 = lerpV2(p12, p23, t), mid = lerpV2(p012, p123, t);
    Anchor inserted;
    inserted.pos = mid;
    inserted.inHandle = p012 - mid;
    inserted.outHandle = p123 - mid;
    inserted.curvature = 1;
    inserted.width = (a.width + b.width) * 0.5f;
    a.outHandle = p01 - p0;
    b.inHandle = p23 - p3;
    p.anchors.insert(p.anchors.begin() + segId + 1, inserted);
    p.segments.insert(p.segments.begin() + segId + 1, Segment{true});
    rebuildSegments(p);
    return segId + 1;
}

bool pointInPolygon(const V2& p, const std::vector<V2>& poly) {
    bool inside = false;
    for (size_t i = 0, j = poly.size() - 1; i < poly.size(); j = i++) {
        const V2& a = poly[i];
        const V2& b = poly[j];
        if (((a.y > p.y) != (b.y > p.y)) &&
            (p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x)) inside = !inside;
    }
    return inside;
}

// Imports an SVG document as paths. The module parses the file (groups,
// transforms, styles, every path command); here it is fitted into the paper
// preserving its aspect ratio, like SVG's default xMidYMid meet, and converted
// to the engine's anchor model.
std::vector<Path> importSvgSubset(const std::string& svg) {
    std::vector<Path> out;
    svgimp::Document doc = svgimp::parse(svg);
    if (!(doc.viewW > 0.0f) || !(doc.viewH > 0.0f)) return out;
    float scale = std::min(1.0f / doc.viewW, 1.0f / doc.viewH);
    float cx = doc.viewX + doc.viewW * 0.5f;
    float cy = doc.viewY + doc.viewH * 0.5f;
    auto map = [&](svgimp::V2 v) {
        return v2(0.5f + (v.x - cx) * scale, 0.5f + (v.y - cy) * scale);
    };
    for (const svgimp::Path& sp : doc.paths) {
        if (sp.anchors.size() < 2) continue;
        Path p;
        p.closed = sp.closed;
        p.hasFill = sp.hasFill;
        p.hasOutline = sp.hasStroke;
        p.fillColor = static_cast<int>(sp.fill);
        p.strokeColor = static_cast<int>(sp.stroke);
        p.strokeWidth = sp.strokeWidth * scale;
        for (const svgimp::Anchor& sa : sp.anchors) {
            Anchor a;
            a.pos = map(sa.pos);
            a.inHandle = v2(sa.in.x * scale, sa.in.y * scale);
            a.outHandle = v2(sa.out.x * scale, sa.out.y * scale);
            a.curvature = sa.smooth ? 1 : 0;
            a.width = p.strokeWidth;
            p.anchors.push_back(a);
        }
        rebuildSegments(p);
        out.push_back(p);
    }
    return out;
}

// Runs [fn] over every key list in the document: layer channels (including
// switch and bone set), bones, point tracks and the camera.
// Runs [fn] over every key list in the document: layer channels (including
// switch and bone set), bones, point tracks and the camera.
template <typename Fn>
void forEachKeyList(Fn fn) {
    for (Layer& l : g.layers) {
        for (int ch = 0; ch <= CH_SCALE_Y; ++ch) fn(channelKeys(l, ch));
        for (Bone& b : l.bones)
            for (int ch = 0; ch < 6; ++ch) fn(b.keys[ch]);
        for (PointTrack& tr : l.pointTracks)
            for (int ch = 0; ch < 3; ++ch) fn(tr.keys[ch]);
    }
    for (int ch = 0; ch < 6; ++ch) fn(g.camera.keys[ch]);
}

// Inserting or removing time has to move the keys after it, or the animation
// stops lining up with the frames.
void shiftAllKeysAfter(int frame, int delta) {
    if (delta == 0) return;
    forEachKeyList([&](std::vector<Key>& keys) {
        bool touched = false;
        for (Key& k : keys) {
            if (k.frame <= frame) continue;
            k.frame = std::max(0, k.frame + delta);
            touched = true;
        }
        if (touched) normalizeKeys(keys);
    });
}

void removeAllKeysAt(int frame) {
    forEachKeyList([&](std::vector<Key>& keys) {
        keys.erase(std::remove_if(keys.begin(), keys.end(),
            [frame](const Key& k) { return k.frame == frame; }), keys.end());
    });
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_createProject(
        JNIEnv* env, jclass, jstring name, jint width, jint height, jint fps) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    g = Project();
    g.name = chars ? chars : "Untitled";
    g.width = width;
    g.height = height;
    g.fps = fps;
    // Moho starts with a timeline length, not a single frame: two seconds is
    // enough to scrub immediately and can be changed in project settings.
    g.frames.assign(static_cast<size_t>(std::max(1, fps * 2)), Frame());
    ensureLayers();
    if (chars) env->ReleaseStringUTFChars(name, chars);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_loadProject(
        JNIEnv* env, jclass, jstring data) {
    const char* chars = env->GetStringUTFChars(data, nullptr);
    load(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(data, chars);
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_serializeProject(JNIEnv* env, jclass) {
    return env->NewStringUTF(serialize().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setProjectName(
        JNIEnv* env, jclass, jstring name) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    g.name = chars ? chars : "Untitled";
    if (chars) env->ReleaseStringUTFChars(name, chars);
}

// Timeline markers: "frame|name" per entry, in frame order.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_markerCount(JNIEnv*, jclass) {
    return static_cast<jint>(g.markers.size());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_markerInfo(
        JNIEnv* env, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.markers.size()))
        return env->NewStringUTF("");
    std::ostringstream o;
    o << g.markers[index].frame << "|" << g.markers[index].name;
    return env->NewStringUTF(o.str().c_str());
}

// Adding at a frame that already has a marker renames it instead of stacking.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addMarker(
        JNIEnv* env, jclass, jint frame, jstring name) {
    std::string text = "Marker";
    if (name != nullptr) {
        const char* chars = env->GetStringUTFChars(name, nullptr);
        if (chars) {
            text = chars;
            env->ReleaseStringUTFChars(name, chars);
        }
    }
    int fr = std::max(0, static_cast<int>(frame));
    for (size_t i = 0; i < g.markers.size(); ++i) {
        if (g.markers[i].frame != fr) continue;
        g.markers[i].name = text;
        return static_cast<jint>(i);
    }
    Project::Marker m;
    m.frame = fr;
    m.name = text;
    g.markers.push_back(m);
    std::sort(g.markers.begin(), g.markers.end(),
        [](const Project::Marker& a, const Project::Marker& b) {
            return a.frame < b.frame;
        });
    for (size_t i = 0; i < g.markers.size(); ++i)
        if (g.markers[i].frame == fr) return static_cast<jint>(i);
    return static_cast<jint>(g.markers.size()) - 1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setMarkerName(
        JNIEnv* env, jclass, jint index, jstring name) {
    if (index < 0 || index >= static_cast<int>(g.markers.size()) || name == nullptr) return;
    const char* chars = env->GetStringUTFChars(name, nullptr);
    if (chars) {
        g.markers[index].name = chars;
        env->ReleaseStringUTFChars(name, chars);
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeMarker(JNIEnv*, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.markers.size())) return;
    g.markers.erase(g.markers.begin() + index);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_frameCount(JNIEnv*, jclass) {
    return static_cast<jint>(g.frames.size());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_currentFrame(JNIEnv*, jclass) {
    return g.current;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_selectFrame(JNIEnv*, jclass, jint index) {
    g.current = std::max(0, std::min(static_cast<int>(index), static_cast<int>(g.frames.size()) - 1));
    g.selected = -1;
    syncPointTracks(g.current);
}

// Removes frame-by-frame layers' drawings (shapes and paths) from a frame copy.
static void blankFrameByFrameLayers(Frame& f) {
    std::vector<char> fbf(g.layers.size(), 0);
    bool any = false;
    for (size_t i = 0; i < g.layers.size(); ++i) {
        fbf[i] = g.layers[i].frameByFrame ? 1 : 0;
        any = any || fbf[i] != 0;
    }
    if (!any) return;
    auto owned = [&](int layerId) {
        return layerId >= 0 && layerId < static_cast<int>(fbf.size()) && fbf[layerId];
    };
    f.shapes.erase(std::remove_if(f.shapes.begin(), f.shapes.end(),
        [&](const Shape& sh) { return owned(sh.layerId); }), f.shapes.end());
    f.paths.erase(std::remove_if(f.paths.begin(), f.paths.end(),
        [&](const Path& pt) { return owned(pt.layerId); }), f.paths.end());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addFrame(JNIEnv*, jclass) {
    // Keyframe workflow: a new frame holds the current pose, so layer channels
    // can animate it. Frame-by-frame layers are the exception: they start
    // blank, ready for the next hand drawing (Clear Frame still empties any).
    shiftAllKeysAfter(g.current, 1);
    g.frames.insert(g.frames.begin() + g.current + 1, g.frames[g.current]);
    ++g.current;
    blankFrameByFrameLayers(g.frames[g.current]);
}

// Sets the timeline length directly: extends by repeating the last pose (the
// same rule as adding a frame) or trims from the end. Always keeps one frame.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setFrameCount(JNIEnv*, jclass, jint count) {
    if (g.frames.empty()) g.frames.push_back(Frame());
    int target = std::max(1, static_cast<int>(count));
    while (static_cast<int>(g.frames.size()) < target) {
        g.frames.push_back(g.frames.back());
        blankFrameByFrameLayers(g.frames.back());
    }
    if (static_cast<int>(g.frames.size()) > target) g.frames.resize(target);
    if (g.current >= static_cast<int>(g.frames.size()))
        g.current = static_cast<int>(g.frames.size()) - 1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_duplicateFrame(JNIEnv*, jclass) {
    shiftAllKeysAfter(g.current, 1);
    g.frames.insert(g.frames.begin() + g.current + 1, g.frames[g.current]);
    ++g.current;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteFrame(JNIEnv*, jclass) {
    if (g.frames.size() <= 1) return;
    // Drop that frame's keys, then close the gap in the timeline.
    removeAllKeysAt(g.current);
    shiftAllKeysAfter(g.current, -1);
    g.frames.erase(g.frames.begin() + g.current);
    g.current = std::max(0, g.current - 1);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addStroke(
        JNIEnv* env, jclass, jfloatArray points, jint color, jfloat width) {
    Shape s;
    s.type = 0; s.color = color; s.width = width;
    s.pts = simplify(pointsFromArray(env, points));
    addShape(currentFrame(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addLine(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width) {
    Shape s;
    s.type = 1; s.color = color; s.width = width;
    s.pts = {{x1, y1}, {x2, y2}};
    addShape(currentFrame(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addRect(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width, jboolean fill) {
    Shape s;
    s.type = 2; s.color = color; s.width = width; s.fill = fill == JNI_TRUE;
    s.pts = {{x1, y1}, {x2, y2}};
    addShape(currentFrame(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addEllipse(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width, jboolean fill) {
    Shape s;
    s.type = 3; s.color = color; s.width = width; s.fill = fill == JNI_TRUE;
    s.pts = {{x1, y1}, {x2, y2}};
    addShape(currentFrame(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addText(
        JNIEnv* env, jclass, jstring text, jfloat x, jfloat y, jfloat size, jint color) {
    const char* chars = env->GetStringUTFChars(text, nullptr);
    Shape s;
    s.type = 4; s.color = color; s.size = size; s.text = chars ? chars : "";
    s.pts = {{x, y}};
    addShape(currentFrame(), s);
    if (chars) env->ReleaseStringUTFChars(text, chars);
}

// Uploads a decoded ARGB bitmap into the runtime image cache under a file
// name. Called on project open and import; the project itself only stores the
// name, so undo snapshots stay small.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_uploadImage(
        JNIEnv* env, jclass, jstring name, jobject bitmap) {
    if (!name || !bitmap) return;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) return;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) return;
    const char* chars = env->GetStringUTFChars(name, nullptr);
    std::string key = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(name, chars);
    if (!key.empty()) {
        ImageAsset& img = g_images[key];
        img.w = static_cast<int>(info.width);
        img.h = static_cast<int>(info.height);
        img.pixels.assign(static_cast<size_t>(img.w) * img.h, 0u);
        const uint32_t* src = static_cast<const uint32_t*>(pixels);
        int stride = static_cast<int>(info.stride) / 4;
        for (int y = 0; y < img.h; ++y)
            for (int x = 0; x < img.w; ++x)
                img.pixels[static_cast<size_t>(y) * img.w + x] =
                    toAndroidRGBA(src[y * stride + x]);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBackgroundImage(
        JNIEnv* env, jclass, jstring name) {
    const char* chars = name ? env->GetStringUTFChars(name, nullptr) : nullptr;
    g.bgImage = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(name, chars);
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_backgroundImage(JNIEnv* env, jclass) {
    return env->NewStringUTF(g.bgImage.c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clearImages(JNIEnv*, jclass) {
    g_images.clear();
}

// Adds an image shape (the picture is drawn from the cache by name).
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addImage(
        JNIEnv* env, jclass, jstring name, jfloat x, jfloat y, jfloat w, jfloat h) {
    const char* chars = name ? env->GetStringUTFChars(name, nullptr) : nullptr;
    ensureLayers();
    Shape s;
    s.type = 6;
    s.text = chars ? chars : "";
    s.color = 0xFFFFFFFF;
    // The picture belongs to the active layer (the importer activates the
    // new image layer first); defaulting to layer 0 put every import on
    // the first layer.
    s.layerId = g.layers.empty() ? 0
        : std::max(0, std::min(g.activeLayer,
            static_cast<int>(g.layers.size()) - 1));
    // Four corners so rotation, shear and perspective map the picture.
    s.pts = {Pt{x, y}, Pt{x + w, y}, Pt{x + w, y + h}, Pt{x, y + h}};
    addShape(currentFrame(), s);
    if (chars) env->ReleaseStringUTFChars(name, chars);
    return static_cast<jint>(currentFrame().shapes.size()) - 1;
}

// Names referenced by the document, so a project reopen can re-upload them.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_imageNames(JNIEnv* env, jclass) {
    std::vector<std::string> names;
    if (!g.bgImage.empty()) names.push_back(g.bgImage);
    for (const Frame& f : g.frames) {
        for (const Shape& s : f.shapes) {
            if (s.type != 6 || s.text.empty()) continue;
            if (std::find(names.begin(), names.end(), s.text) == names.end())
                names.push_back(s.text);
        }
    }
    std::ostringstream o;
    for (size_t i = 0; i < names.size(); ++i) o << (i ? ";" : "") << names[i];
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_fill(JNIEnv*, jclass, jint color) {
    Shape s;
    s.type = 5; s.color = color; s.fill = true;
    Frame& f = currentFrame();
    f.shapes.insert(f.shapes.begin(), s);
}

// Called by the UI before a gesture or action that changes the document.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pushUndo(JNIEnv*, jclass) {
    pushUndo();
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_undo(JNIEnv*, jclass) {
    undoStep();
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_redo(JNIEnv*, jclass) {
    redoStep();
}

// ---------------------------------------------------------------------------
// Reusable actions: capture the keys of a frame range, stamp them later.
// ---------------------------------------------------------------------------

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_actionCount(JNIEnv*, jclass) {
    return static_cast<jint>(g.actions.size());
}

// name|length|key count
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_actionInfo(JNIEnv* env, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.actions.size()))
        return env->NewStringUTF("");
    const Action& act = g.actions[index];
    std::ostringstream o;
    o << act.name << "|" << act.length << "|" << act.keys.size();
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_captureAction(
        JNIEnv* env, jclass, jstring name, jint start, jint end) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    std::string n = chars ? chars : "Action";
    if (chars) env->ReleaseStringUTFChars(name, chars);
    return captureAction(n, start, end);
}

// In-place edit: recaptures [start, end] over an existing action, keeping
// its name and every smart-bone link that points at it.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_replaceAction(
        JNIEnv*, jclass, jint index, jint start, jint end) {
    if (index < 0 || index >= static_cast<int>(g.actions.size())) return -1;
    return captureActionInto("", start, end, index);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_renameAction(
        JNIEnv* env, jclass, jint index, jstring name) {
    if (index < 0 || index >= static_cast<int>(g.actions.size()) || name == nullptr) return;
    const char* chars = env->GetStringUTFChars(name, nullptr);
    if (chars) {
        if (chars[0] != '\0') g.actions[index].name = chars;
        env->ReleaseStringUTFChars(name, chars);
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_applyAction(
        JNIEnv*, jclass, jint index, jint frame) {
    applyAction(index, frame);
}

// ---------------------------------------------------------------------------
// Camera channels: x, y, zoom, rotation, keyed like layers.
// ---------------------------------------------------------------------------

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraMatrix(
        JNIEnv* env, jclass, jint frame) {
    Aff m = cameraAff(g.camera, frame);
    jfloat vals[6] = {m.a, m.b, m.c, m.d, m.e, m.f};
    jfloatArray arr = env->NewFloatArray(6);
    if (arr) env->SetFloatArrayRegion(arr, 0, 6, vals);
    return arr;
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraValue(
        JNIEnv*, jclass, jint ch, jint frame) {
    return cameraValue(g.camera, ch, frame);
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraChannelHasKeys(
        JNIEnv*, jclass, jint ch) {
    if (ch < 0 || ch > 5) return JNI_FALSE;
    return g.camera.keys[ch].empty() ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setCameraKey(
        JNIEnv*, jclass, jint ch, jint frame, jfloat value) {
    if (ch < 0 || ch > 5) return;
    std::vector<Key>& keys = g.camera.keys[ch];
    for (Key& k : keys) {
        if (k.frame == frame) { k.value = value; return; }
    }
    Key k;
    k.frame = frame;
    k.value = value;
    keys.push_back(k);
    std::sort(keys.begin(), keys.end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setCameraBaseValue(
        JNIEnv*, jclass, jint ch, jfloat value) {
    if (ch >= 0 && ch < 6) g.camera.base[ch] = value;
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraBaseValue(
        JNIEnv*, jclass, jint ch) {
    return (ch >= 0 && ch < 6) ? g.camera.base[ch] : 0.0f;
}

// "channel,frame,easing" for every camera key.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraKeyString(JNIEnv* env, jclass) {
    std::ostringstream o;
    bool first = true;
    for (int ch = 0; ch < 6; ++ch) {
        for (const Key& k : g.camera.keys[ch]) {
            if (!first) o << ";";
            first = false;
            o << ch << "," << k.frame << "," << k.interp;
        }
    }
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeCameraChannelKey(
        JNIEnv*, jclass, jint ch, jint frame) {
    if (ch < 0 || ch > 5) return;
    std::vector<Key>& keys = g.camera.keys[ch];
    keys.erase(std::remove_if(keys.begin(), keys.end(),
        [frame](const Key& k) { return k.frame == frame; }), keys.end());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeCameraKeysAt(
        JNIEnv*, jclass, jint frame) {
    for (int ch = 0; ch < 6; ++ch) {
        std::vector<Key>& keys = g.camera.keys[ch];
        keys.erase(std::remove_if(keys.begin(), keys.end(),
            [frame](const Key& k) { return k.frame == frame; }), keys.end());
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clearCameraKeys(JNIEnv*, jclass) {
    for (int ch = 0; ch < 6; ++ch) g.camera.keys[ch].clear();
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setCameraKeyInterp(
        JNIEnv*, jclass, jint ch, jint frame, jint interp) {
    if (ch < 0 || ch > 5) return;
    for (Key& k : g.camera.keys[ch]) {
        if (k.frame == frame) {
            k.interp = std::max(0, std::min(2, static_cast<int>(interp)));
            return;
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteAction(JNIEnv*, jclass, jint index) {
    if (index >= 0 && index < static_cast<int>(g.actions.size()))
        g.actions.erase(g.actions.begin() + index);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clear(JNIEnv*, jclass) {
    currentFrame().shapes.clear();
}

// Audio is stored as a reference plus a small envelope; the file stays in
// app storage and is played by Android, not by the engine.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setAudio(
        JNIEnv* env, jclass, jstring name, jint durationMs, jstring envelope) {
    const char* n = name ? env->GetStringUTFChars(name, nullptr) : nullptr;
    const char* e = envelope ? env->GetStringUTFChars(envelope, nullptr) : nullptr;
    g.audioName = n ? n : "";
    g.audioDurationMs = std::max(0, static_cast<int>(durationMs));
    g.audioEnvelope = e ? e : "";
    if (n) env->ReleaseStringUTFChars(name, n);
    if (e) env->ReleaseStringUTFChars(envelope, e);
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_audioName(JNIEnv* env, jclass) {
    return env->NewStringUTF(g.audioName.c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_audioDurationMs(JNIEnv*, jclass) {
    return g.audioDurationMs;
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_audioEnvelope(JNIEnv* env, jclass) {
    return env->NewStringUTF(g.audioEnvelope.c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setEditRestPose(
        JNIEnv*, jclass, jboolean enabled) {
    g.editRestPose = enabled != JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setOnionSkin(
        JNIEnv*, jclass, jboolean enabled) {
    g.onionSkin = enabled != JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setRuler(JNIEnv*, jclass, jboolean enabled) {
    g.ruler = enabled == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_render(
        JNIEnv* env, jclass, jobject bitmap, jint frameIndex) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) return;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) return;
    uint32_t* px = static_cast<uint32_t*>(pixels);
    int w = static_cast<int>(info.width);
    int h = static_cast<int>(info.height);
    int stride = static_cast<int>(info.stride) / 4;
    if (stride < w) stride = w;

    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) px[y * stride + x] = static_cast<uint32_t>(g.background);

    int index = std::max(0, std::min(static_cast<int>(frameIndex), static_cast<int>(g.frames.size()) - 1));
    static thread_local std::vector<uint32_t> tmp;
    tmp.assign(static_cast<size_t>(w * h), static_cast<uint32_t>(g.background));
    if (g.ruler) {
        for (int i = 1; i < 10; ++i) {
            int x = w * i / 10, y = h * i / 10;
            for (int k = 0; k < h; ++k) blend(&tmp[static_cast<size_t>(k * w + x)], 0x22000000);
            for (int k = 0; k < w; ++k) blend(&tmp[static_cast<size_t>(y * w + k)], 0x22000000);
        }
    }
    ViewMap identity{static_cast<float>(w), 0.0f, 0.0f, static_cast<float>(h),
                     0.0f, 0.0f, 1.0f, w, h};
    drawFrameLayered(tmp.data(), w, h, g.frames[index],
        applyCameraToView(identity, g.camera, index), index);
    drawVectorOverlay(tmp.data(), w, h, g.frames[index]);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            px[y * stride + x] = toAndroidRGBA(tmp[static_cast<size_t>(y * w + x)]);
    AndroidBitmap_unlockPixels(env, bitmap);
}

// One frame for export: background and artwork only. Guides, the grid and the
// point/handle overlay are editor aids, so a rendered video must never show
// them. The caller asks for the frame it wants, so export never disturbs the
// playhead the user is working at.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_renderClean(
        JNIEnv* env, jclass, jobject bitmap, jint frameIndex) {
    if (g.frames.empty()) return;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) return;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) return;
    uint32_t* px = static_cast<uint32_t*>(pixels);
    int w = static_cast<int>(info.width);
    int h = static_cast<int>(info.height);
    int stride = static_cast<int>(info.stride) / 4;
    if (stride < w) stride = w;

    int index = std::max(0, std::min(static_cast<int>(frameIndex),
        static_cast<int>(g.frames.size()) - 1));
    // Supersample 2x when the budget allows: the rasteriser point-samples,
    // so exported edges alias badly at final size. The stroke scale stays
    // 1.0 (the doubled width carries the resolution), and the 2x2 box
    // downsample produces the anti-aliased frame. Capped so the extra
    // buffers stay bounded on large canvases.
    int ss = (static_cast<long long>(w) * h * 4 <= 4194304LL) ? 2 : 1;
    int sw = w * ss, sh = h * ss;
    static thread_local std::vector<uint32_t> tmp;
    tmp.assign(static_cast<size_t>(sw * sh), static_cast<uint32_t>(g.background));
    ViewMap identity{static_cast<float>(sw), 0.0f, 0.0f, static_cast<float>(sh),
                     0.0f, 0.0f, 1.0f, sw, sh};
    // Export asks for frames other than the playhead, so animated points have
    // to be evaluated for this frame before it is drawn.
    syncPointTracks(index);
    drawFrameLayered(tmp.data(), sw, sh, g.frames[index],
        applyCameraToView(identity, g.camera, index), index);
    if (ss == 1) {
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x)
                px[y * stride + x] = toAndroidRGBA(tmp[static_cast<size_t>(y * w + x)]);
    } else {
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                uint32_t c00 = tmp[static_cast<size_t>(2 * y) * sw + 2 * x];
                uint32_t c10 = tmp[static_cast<size_t>(2 * y) * sw + 2 * x + 1];
                uint32_t c01 = tmp[static_cast<size_t>(2 * y + 1) * sw + 2 * x];
                uint32_t c11 = tmp[static_cast<size_t>(2 * y + 1) * sw + 2 * x + 1];
                uint32_t out = 0;
                for (int shift = 24; shift >= 0; shift -= 8) {
                    uint32_t sum = ((c00 >> shift) & 0xFFu) + ((c10 >> shift) & 0xFFu) +
                                   ((c01 >> shift) & 0xFFu) + ((c11 >> shift) & 0xFFu);
                    out |= ((sum + 2u) / 4u) << shift;
                }
                px[y * stride + x] = toAndroidRGBA(out);
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
}

// Text shapes of one frame, one per line:
// layerId \t x \t y \t size \t color \t text
// The engine stores text; Android draws it with a real font so it stays crisp
// at any zoom. Opacity is baked into the colour and hidden layers are skipped.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_frameTexts(
        JNIEnv* env, jclass, jint frameIndex) {
    if (g.frames.empty()) return env->NewStringUTF("");
    int index = std::max(0, std::min(static_cast<int>(frameIndex),
        static_cast<int>(g.frames.size()) - 1));
    std::ostringstream o;
    for (const Shape& s : g.frames[index].shapes) {
        if (s.type != 4 || s.pts.empty() || s.text.empty()) continue;
        if (!layerVisibleAt(s.layerId, index)) continue;
        float op = layerOpacityAt(s.layerId, index);
        int col = op < 0.999f ? fadeColor(s.color, op) : s.color;
        std::string text = s.text;
        for (char& c : text) if (c == '\t' || c == '\n' || c == '\r') c = ' ';
        o << s.layerId << "\t" << s.pts[0].x << "\t" << s.pts[0].y << "\t"
          << s.size << "\t" << col << "\t" << text << "\n";
    }
    return env->NewStringUTF(o.str().c_str());
}

// Project canvas size, so an export can keep the project's aspect ratio.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBackground(
        JNIEnv*, jclass, jint color) {
    g.background = color;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_background(JNIEnv*, jclass) {
    return g.background;
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_projectName(JNIEnv* env, jclass) {
    return env->NewStringUTF(g.name.c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_projectFps(JNIEnv*, jclass) {
    return g.fps;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_projectWidth(JNIEnv*, jclass) {
    return g.width > 0 ? g.width : 1280;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_projectHeight(JNIEnv*, jclass) {
    return g.height > 0 ? g.height : 720;
}

// Render the workspace through the editor view transform. Geometry stays in
// normalised paper coordinates; the transform maps it into the viewport, so
// art outside 0..1 is visible and zooming never magnifies a raster.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_renderWorkspace(
        JNIEnv* env, jclass, jobject bitmap, jint frameIndex,
        jfloat a, jfloat b, jfloat c, jfloat d, jfloat e, jfloat f,
        jfloat strokeScale) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) return;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
    if (g.frames.empty()) return;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) return;
    uint32_t* px = static_cast<uint32_t*>(pixels);
    int w = static_cast<int>(info.width);
    int h = static_cast<int>(info.height);
    int stride = static_cast<int>(info.stride) / 4;
    if (stride < w) stride = w;

    int index = std::max(0, std::min(static_cast<int>(frameIndex),
        static_cast<int>(g.frames.size()) - 1));
    // The workspace is canvas everywhere: outside the paper is drawable, so
    // it uses the same background instead of looking like a black void.
    static thread_local std::vector<uint32_t> tmp;
    tmp.assign(static_cast<size_t>(w * h), static_cast<uint32_t>(g.background));
    ViewMap m{a, b, c, d, e, f, strokeScale, w, h};
    if (g.onionSkin) {
        if (index > 0) {
            syncPointTracks(index - 1);
            drawFrameLayered(tmp.data(), w, h, g.frames[index - 1], m, index - 1,
                0xFFE53935u, 0.35f);
        }
        if (index + 1 < static_cast<int>(g.frames.size())) {
            syncPointTracks(index + 1);
            drawFrameLayered(tmp.data(), w, h, g.frames[index + 1], m, index + 1,
                0xFF43A047u, 0.35f);
        }
    }
    drawFrameLayered(tmp.data(), w, h, g.frames[index], m, index);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            px[y * stride + x] = toAndroidRGBA(tmp[static_cast<size_t>(y * w + x)]);
    AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_hitTest(JNIEnv*, jclass, jfloat x, jfloat y) {
    Frame& f = currentFrame();
    g.selected = -1;
    for (int i = static_cast<int>(f.shapes.size()) - 1; i >= 0; --i) {
        const Shape& s = f.shapes[i];
        for (size_t k = 1; k < s.pts.size(); ++k) {
            float a = s.pts[k - 1].x, b = s.pts[k].x;
            float c = s.pts[k - 1].y, d = s.pts[k].y;
            float loX = std::min(a, b) - 0.03f, hiX = std::max(a, b) + 0.03f;
            float loY = std::min(c, d) - 0.03f, hiY = std::max(c, d) + 0.03f;
            if (x >= loX && x <= hiX && y >= loY && y <= hiY) { g.selected = i; return i; }
        }
    }
    return -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_moveSelected(JNIEnv*, jclass, jfloat dx, jfloat dy) {
    Frame& f = currentFrame();
    if (g.selected < 0 || g.selected >= static_cast<int>(f.shapes.size())) return;
    for (Pt& p : f.shapes[g.selected].pts) { p.x += dx; p.y += dy; }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteSelected(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    if (g.selected >= 0 && g.selected < static_cast<int>(f.shapes.size())) {
        f.shapes.erase(f.shapes.begin() + g.selected);
        g.selected = -1;
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_copySelected(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    g.clipboard.clear();
    if (g.selected >= 0 && g.selected < static_cast<int>(f.shapes.size()))
        g.clipboard.push_back(f.shapes[g.selected]);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pasteSelected(JNIEnv*, jclass) {
    if (g.clipboard.empty()) return;
    Shape s = g.clipboard.front();
    for (Pt& p : s.pts) { p.x += 0.02f; p.y += 0.02f; }
    addShape(currentFrame(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clearFrames(JNIEnv*, jclass) {
    g.frames.clear();
    g.frames.push_back(Frame());
    g.current = 0;
    g.selected = -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addFrameWithDuration(
        JNIEnv*, jclass, jlong durationMs) {
    Frame f;
    f.durationMs = durationMs;
    g.frames.push_back(f);
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_framesEnvelope(JNIEnv* env, jclass) {
    std::ostringstream o;
    o << "{\"generator\":\"mantis\",\"name\":\"" << sanitize(g.name) << "\",\"fps\":" << g.fps
      << ",\"canvas\":{\"width\":" << g.width << ",\"height\":" << g.height << "},\"frames\":[";
    for (size_t i = 0; i < g.frames.size(); ++i) {
        if (i) o << ",";
        o << "{\"durationMs\":" << g.frames[i].durationMs << ",\"shapes\":[";
        for (size_t j = 0; j < g.frames[i].shapes.size(); ++j) {
            if (j) o << ",";
            const Shape& s = g.frames[i].shapes[j];
            o << "{\"type\":" << s.type << ",\"color\":" << s.color << ",\"width\":" << s.width
              << ",\"fill\":" << (s.fill ? "true" : "false") << ",\"points\":[";
            for (size_t k = 0; k < s.pts.size(); ++k) {
                if (k) o << ",";
                o << "[" << s.pts[k].x << "," << s.pts[k].y << "]";
            }
            o << "]";
            if (s.type == 4) o << ",\"text\":\"" << sanitize(s.text) << "\"";
            o << "}";
        }
        o << "],\"paths\":[";
        for (size_t j = 0; j < g.frames[i].paths.size(); ++j) {
            if (j) o << ",";
            const Path& p = g.frames[i].paths[j];
            o << "{\"closed\":" << (p.closed ? "true" : "false")
              << ",\"hasFill\":" << (p.hasFill ? "true" : "false")
              << ",\"hasOutline\":" << (p.hasOutline ? "true" : "false")
              << ",\"fillColor\":" << p.fillColor << ",\"strokeColor\":" << p.strokeColor
              << ",\"width\":" << p.strokeWidth << ",\"anchors\":[";
            for (size_t k = 0; k < p.anchors.size(); ++k) {
                if (k) o << ",";
                const Anchor& a = p.anchors[k];
                o << "{\"x\":" << a.pos.x << ",\"y\":" << a.pos.y
                  << ",\"in\":[" << a.inHandle.x << "," << a.inHandle.y << "]"
                  << ",\"out\":[" << a.outHandle.x << "," << a.outHandle.y << "]"
                  << ",\"curvature\":" << a.curvature << ",\"width\":" << a.width << "}";
            }
            o << "]}";
        }
        o << "]}";
    }
    o << "]}";
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_frameSvg(JNIEnv* env, jclass, jint index) {
    int i = std::max(0, std::min(static_cast<int>(index), static_cast<int>(g.frames.size()) - 1));
    return env->NewStringUTF(frameSvg(g.frames[i]).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_animatedSvg(JNIEnv* env, jclass) {
    std::ostringstream o;
    double total = 0;
    for (const Frame& f : g.frames) total += f.durationMs;
    if (total < 1) total = 1;
    o << "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " << g.width << " " << g.height
      << "\"><rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>";
    double cursor = 0;
    for (size_t i = 0; i < g.frames.size(); ++i) {
        double start = cursor / total;
        cursor += g.frames[i].durationMs;
        double end = cursor / total;
        char times[128], values[64];
        if (start < 0.0001) {
            std::snprintf(times, sizeof(times), "0;%.5f;1", end);
            std::snprintf(values, sizeof(values), "1;0;0");
        } else {
            std::snprintf(times, sizeof(times), "0;%.5f;%.5f;1", start, end);
            std::snprintf(values, sizeof(values), "0;1;0;0");
        }
        o << "<g opacity=\"" << (i == 0 ? 1 : 0) << "\">" << frameSvg(g.frames[i])
          << "<animate attributeName=\"opacity\" values=\"" << values << "\" keyTimes=\"" << times
          << "\" calcMode=\"discrete\" dur=\"" << static_cast<long>(total) << "ms\" repeatCount=\"indefinite\"/></g>";
    }
    o << "</svg>";
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorBeginPath(
        JNIEnv*, jclass, jfloat x, jfloat y, jint curvature, jfloat width,
        jboolean hasFill, jboolean hasOutline, jint fillColor, jint strokeColor) {
    Frame& f = currentFrame();
    Path p;
    p.hasFill = hasFill == JNI_TRUE;
    p.hasOutline = hasOutline == JNI_TRUE;
    p.fillColor = fillColor;
    p.strokeColor = strokeColor;
    p.strokeWidth = width;
    Anchor a;
    a.pos = v2(x, y);
    a.curvature = curvature;
    a.width = width;
    p.anchors.push_back(a);
    rebuildSegments(p);
    g.activePath = addPath(f, p);
    g.selectedPath = g.activePath;
    g.selectedAnchor = 0;
    g.selectedSegment = -1;
    return g.activePath;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAppendPoint(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat inX, jfloat inY,
        jfloat outX, jfloat outY, jint curvature, jfloat width) {
    Path* p = activePathPtr();
    if (!p) return -1;
    Anchor a;
    a.pos = v2(x, y);
    a.inHandle = v2(inX, inY);
    a.outHandle = v2(outX, outY);
    a.curvature = curvature;
    a.width = width;
    p->anchors.push_back(a);
    rebuildSegments(*p);
    g.selectedAnchor = static_cast<int>(p->anchors.size()) - 1;
    return g.selectedAnchor;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorFinishPath(
        JNIEnv*, jclass, jboolean closed) {
    Path* p = activePathPtr();
    if (!p) return -1;
    p->closed = closed == JNI_TRUE;
    rebuildSegments(*p);
    int id = g.activePath;
    g.activePath = -1;
    return id;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorCancelPath(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    if (g.activePath >= 0 && g.activePath < static_cast<int>(f.paths.size())) {
        f.paths.erase(f.paths.begin() + g.activePath);
    }
    g.activePath = -1;
    g.selectedPath = -1;
    g.selectedAnchor = -1;
    g.selectedSegment = -1;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAddPrimitive(
        JNIEnv*, jclass, jint kind, jfloat x1, jfloat y1, jfloat x2, jfloat y2,
        jfloat width, jboolean fill, jboolean outline, jint fillColor, jint strokeColor) {
    Frame& f = currentFrame();
    Path p = makePrimitivePath(kind, x1, y1, x2, y2, width, fill == JNI_TRUE,
                               outline == JNI_TRUE, fillColor, strokeColor);
    if (p.anchors.empty()) return -1;
    int id = addPath(f, p);
    clearVectorSelection(f);
    g.selectedPath = id;
    // Select the new shape, not every point. Handles are only shown for
    // individually selected points, so this keeps a fresh stroke clean.
    f.paths[id].selected = true;
    return id;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAddFreehand(
        JNIEnv* env, jclass, jfloatArray points, jint simplifyValue, jboolean sharpCorners,
        jboolean fill, jboolean outline, jint fillColor, jint strokeColor, jfloat width) {
    std::vector<Pt> flat = pointsFromArray(env, points);
    std::vector<V2> raw;
    for (const Pt& p : flat) raw.push_back(v2(p.x, p.y));
    if (raw.size() < 2) return -1;
    Path p = pathFromPolyline(raw, simplifyValue, sharpCorners == JNI_TRUE,
                              fill == JNI_TRUE, outline == JNI_TRUE, fillColor, strokeColor, width);
    Frame& f = currentFrame();
    int id = addPath(f, p);
    clearVectorSelection(f);
    g.selectedPath = id;
    // Select the new shape, not every point. Handles are only shown for
    // individually selected points, so this keeps a fresh stroke clean.
    f.paths[id].selected = true;
    return id;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectAt(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat tolerance,
        jboolean add, jboolean shapeMode) {
    Frame& f = currentFrame();
    bool adding = add == JNI_TRUE;
    bool shape = shapeMode == JNI_TRUE;
    if (!adding) clearVectorSelection(f);
    V2 hit = v2(x, y);
    float bestDist = tolerance;
    int bestPath = -1, bestAnchor = -1, bestSegment = -1;

    // LK_SelectPoints single-click order: point, edge/curve, shape. Ctrl sets
    // the point hit to -1, which forces the edge/shape branch.
    if (!shape) {
        for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
            Path& p = f.paths[pi];
            for (size_t ai = 0; ai < p.anchors.size(); ++ai) {
                if (p.anchors[ai].hidden) continue;
                float d = distanceV2(hit, p.anchors[ai].pos);
                if (d <= bestDist) {
                    bestDist = d; bestPath = pi;
                    bestAnchor = static_cast<int>(ai); bestSegment = -1;
                }
            }
        }
    }
    if (bestAnchor < 0) {
        bestDist = tolerance;
        for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
            int seg = -1; float t = 0.0f, d = 0.0f;
            if (nearestPathSegment(f.paths[pi], hit, seg, t, d) && d <= bestDist) {
                bestDist = d; bestPath = pi; bestSegment = seg; bestAnchor = -1;
            }
        }
    }
    if (bestPath < 0) {
        for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
            const Path& p = f.paths[pi];
            if (!p.closed) continue;
            if (pointInPolygon(hit, samplePath(p))) { bestPath = pi; break; }
        }
    }
    if (bestPath < 0) return 0;

    g.selectedPath = bestPath;
    Path& selected = f.paths[bestPath];
    if (bestAnchor >= 0) {
        // Point selection is point-level only. Keeping path.selected false is
        // what makes Transform Points move just the selected point instead of
        // the whole shape.
        selected.selected = false;
        Anchor& a = selected.anchors[bestAnchor];
        a.selected = adding ? !a.selected : true;
        g.selectedAnchor = bestAnchor;
        g.selectedSegment = -1;
        return 1;
    }
    // Whole-shape selection: keep the points unselected so the overlay does
    // not draw a handle on every anchor.
    selected.selected = true;
    g.selectedAnchor = -1;
    g.selectedSegment = bestSegment;
    return 2;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorClearSelection(JNIEnv*, jclass) {
    clearVectorSelection(currentFrame());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorMoveSelected(
        JNIEnv*, jclass, jfloat dx, jfloat dy) {
    Frame& f = currentFrame();
    V2 delta = v2(dx, dy);
    bool moved = false;
    for (Path& p : f.paths) {
        if (p.selected) {
            for (Anchor& a : p.anchors) if (!a.hidden) { a.pos = a.pos + delta; }
            moved = true;
        } else {
            for (Anchor& a : p.anchors) if (a.selected && !a.hidden) {
                a.pos = a.pos + delta;
                moved = true;
            }
        }
    }
    (void)moved;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorScaleSelected(
        JNIEnv*, jclass, jfloat factor) {
    Frame& f = currentFrame();
    V2 center = selectionCenter(f);
    for (Path& p : f.paths) {
        for (Anchor& a : p.anchors) {
            if (!a.hidden && (p.selected || a.selected)) {
                a.pos = center + (a.pos - center) * factor;
                a.inHandle = a.inHandle * factor;
                a.outHandle = a.outHandle * factor;
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorRotateSelected(
        JNIEnv*, jclass, jfloat degrees) {
    Frame& f = currentFrame();
    float r = degrees * 3.14159265f / 180.0f;
    float c = std::cos(r), s = std::sin(r);
    V2 center = selectionCenter(f);
    auto rotate = [&](V2 v) { return v2(v.x * c - v.y * s, v.x * s + v.y * c); };
    for (Path& p : f.paths) {
        for (Anchor& a : p.anchors) {
            if (a.hidden || (!p.selected && !a.selected)) continue;
            a.pos = center + rotate(a.pos - center);
            a.inHandle = rotate(a.inHandle);
            a.outHandle = rotate(a.outHandle);
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorInsertAnchor(
        JNIEnv*, jclass, jfloat x, jfloat y, jint curvature,
        jboolean fixedHandles, jfloat tolerance) {
    Frame& f = currentFrame();
    V2 hit = v2(x, y);
    int bestPath = -1, bestSeg = -1;
    float bestT = 0.0f, bestDist = tolerance;
    for (int pi = 0; pi < static_cast<int>(f.paths.size()); ++pi) {
        int seg = -1; float t = 0.0f, d = 0.0f;
        if (nearestPathSegment(f.paths[pi], hit, seg, t, d) && d <= bestDist) {
            bestDist = d; bestPath = pi; bestSeg = seg; bestT = t;
        }
    }
    clearVectorSelection(f);
    if (bestPath >= 0 && bestSeg >= 0) {
        Path& p = f.paths[bestPath];
        int inserted = splitPathSegment(p, bestSeg, bestT);
        if (inserted >= 0) {
            Anchor& a = p.anchors[inserted];
            a.curvature = curvature;
            // A peak point never keeps Bezier handles, even when the split
            // preserved the curve's handles for a smooth insert.
            if (curvature == 0) { a.inHandle = V2{}; a.outHandle = V2{}; }
            else if (fixedHandles != JNI_TRUE) correctAnchorHandles(a, true);
            a.selected = true;
            p.selected = true;
            g.selectedPath = bestPath;
            g.selectedAnchor = inserted;
            g.selectedSegment = -1;
        }
        return inserted;
    }

    // SS_LM_AddPoint fallback: mesh:AddPoint(vec, -1, frame) with no edge hit.
    int pathId = -1;
    if (g.activePath >= 0 && g.activePath < static_cast<int>(f.paths.size())) pathId = g.activePath;
    else if (g.selectedPath >= 0 && g.selectedPath < static_cast<int>(f.paths.size())) pathId = g.selectedPath;
    if (pathId < 0) {
        pathId = addPath(f, Path());
        g.activePath = pathId;
    }
    Path& p = f.paths[pathId];
    Anchor a;
    a.pos = hit;
    a.curvature = curvature;
    a.width = p.strokeWidth;
    p.anchors.push_back(a);
    rebuildSegments(p);
    int inserted = static_cast<int>(p.anchors.size()) - 1;
    p.anchors[inserted].selected = true;
    p.selected = true;
    g.selectedPath = pathId;
    g.selectedAnchor = inserted;
    g.selectedSegment = -1;
    return inserted;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetCurvature(
        JNIEnv*, jclass, jint pathId, jint anchorId, jint curvature) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    p.anchors[anchorId].curvature = curvature;
    correctAnchorHandles(p.anchors[anchorId], curvature == 1);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetHandle(
        JNIEnv*, jclass, jint pathId, jint anchorId, jint which, jfloat dx, jfloat dy,
        jboolean sync) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    Anchor& a = p.anchors[anchorId];
    if (which == 0) a.inHandle = v2(dx, dy);
    else a.outHandle = v2(dx, dy);
    // Each handle drives only its own side of the point unless the caller
    // explicitly asks for the opposite handle to be mirrored (Moho's
    // SetControlHandle syncHandles argument).
    if (sync == JNI_TRUE && a.curvature == 1) correctAnchorHandles(a, true);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorCorrectHandles(
        JNIEnv*, jclass, jint pathId, jint anchorId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    Anchor& a = p.anchors[anchorId];
    a.curvature = 1;
    correctAnchorHandles(a, true);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorEraseAt(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat radius) {
    Frame& f = currentFrame();
    float best = radius;
    int bestPath = -1, bestSeg = -1;
    for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
        int seg = -1; float t = 0.0f, d = 0.0f;
        if (nearestPathSegment(f.paths[pi], v2(x, y), seg, t, d) && d <= best) {
            best = d; bestPath = pi; bestSeg = seg;
        }
    }
    if (bestPath < 0 || bestSeg < 0) return -1;
    if (bestSeg < static_cast<int>(f.paths[bestPath].segments.size()))
        f.paths[bestPath].segments[bestSeg].on = false;
    return bestPath;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorCreateShape(
        JNIEnv*, jclass, jboolean fill, jboolean outline, jint fillColor,
        jint strokeColor, jfloat width) {
    Frame& f = currentFrame();
    int id = g.selectedPath;
    if (id < 0 || id >= static_cast<int>(f.paths.size())) id = g.activePath;
    if (id < 0 || id >= static_cast<int>(f.paths.size())) return -1;
    Path& p = f.paths[id];
    p.hasFill = fill == JNI_TRUE;
    p.hasOutline = outline == JNI_TRUE;
    p.fillColor = fillColor;
    p.strokeColor = strokeColor;
    p.strokeWidth = width;
    p.selected = true;
    return id;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetStyle(
        JNIEnv*, jclass, jint pathId, jint fillColor, jint strokeColor, jfloat width,
        jboolean hasFill, jboolean hasOutline) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    p.fillColor = fillColor;
    p.strokeColor = strokeColor;
    p.strokeWidth = width;
    p.hasFill = hasFill == JNI_TRUE;
    p.hasOutline = hasOutline == JNI_TRUE;
    // A hand edit detaches the shape from its named style, as in Moho.
    p.style = -1;
    for (Anchor& a : p.anchors) a.width = width;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_styleCount(JNIEnv*, jclass) {
    return static_cast<jint>(g.styles.size());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_styleInfo(
        JNIEnv* env, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.styles.size()))
        return env->NewStringUTF("");
    const Style& st = g.styles[index];
    std::ostringstream o;
    o << st.name << "|" << st.fillColor << "|" << st.strokeColor << "|" << st.width
      << "|" << (st.hasFill ? 1 : 0) << "|" << (st.hasOutline ? 1 : 0)
      << "|" << (st.defineFill ? 1 : 0) << "|" << (st.defineStroke ? 1 : 0)
      << "|" << (st.defineWidth ? 1 : 0);
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addStyle(
        JNIEnv* env, jclass, jstring name) {
    Style st;
    if (name != nullptr) {
        const char* chars = env->GetStringUTFChars(name, nullptr);
        if (chars) {
            st.name = chars;
            env->ReleaseStringUTFChars(name, chars);
        }
    }
    if (st.name.empty()) st.name = "Style " + std::to_string(g.styles.size() + 1);
    g.styles.push_back(st);
    return static_cast<jint>(g.styles.size()) - 1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setStyle(
        JNIEnv*, jclass, jint index, jint fillColor, jint strokeColor, jfloat width,
        jboolean hasFill, jboolean hasOutline) {
    if (index < 0 || index >= static_cast<int>(g.styles.size())) return;
    Style& st = g.styles[index];
    st.fillColor = fillColor;
    st.strokeColor = strokeColor;
    st.width = width;
    st.hasFill = hasFill == JNI_TRUE;
    st.hasOutline = hasOutline == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setStyleDefines(
        JNIEnv*, jclass, jint index, jboolean defineFill, jboolean defineStroke,
        jboolean defineWidth) {
    if (index < 0 || index >= static_cast<int>(g.styles.size())) return;
    Style& st = g.styles[index];
    st.defineFill = defineFill == JNI_TRUE;
    st.defineStroke = defineStroke == JNI_TRUE;
    st.defineWidth = defineWidth == JNI_TRUE;
}

// Removing a style detaches every shape that used it and shifts the links of
// shapes using later styles down by one.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeStyle(JNIEnv*, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.styles.size())) return;
    g.styles.erase(g.styles.begin() + index);
    for (Frame& f : g.frames) {
        for (Path& p : f.paths) {
            if (p.style == index) p.style = -1;
            else if (p.style > index) --p.style;
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setPathStyle(
        JNIEnv*, jclass, jint pathId, jint styleIndex) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    if (styleIndex >= static_cast<int>(g.styles.size())) styleIndex = -1;
    f.paths[pathId].style = styleIndex;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pathStyle(JNIEnv*, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return -1;
    return f.paths[pathId].style;
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorExposure(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size()))
        return env->NewFloatArray(0);
    jfloat vals[2] = {f.paths[pathId].exposureStart, f.paths[pathId].exposureEnd};
    jfloatArray arr = env->NewFloatArray(2);
    if (arr) env->SetFloatArrayRegion(arr, 0, 2, vals);
    return arr;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setVectorExposure(
        JNIEnv*, jclass, jint pathId, jfloat start, jfloat end) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    f.paths[pathId].exposureStart = std::max(0.0f, std::min(1.0f, start));
    f.paths[pathId].exposureEnd = std::max(0.0f, std::min(1.0f, end));
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPointWidth(
        JNIEnv*, jclass, jint pathId, jint anchorId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return 0.0f;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return 0.0f;
    return p.anchors[anchorId].width;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetPointWidth(
        JNIEnv*, jclass, jint pathId, jint anchorId, jfloat width) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    p.anchors[anchorId].width = width;
}

// Keys the stroke width of one anchor. Width is a point channel like x and y,
// so it interpolates and can be captured into actions.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetPointWidthKeyed(
        JNIEnv*, jclass, jint pathId, jint anchorId, jint frame, jfloat width) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    Anchor& a = p.anchors[anchorId];
    if (a.uid <= 0) a.uid = nextAnchorUid++;
    a.width = width;
    if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) return;
    setPointKey(g.layers[p.layerId], a.uid, 2, frame, width);
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pointChannelHasKeys(
        JNIEnv*, jclass, jint id, jint uid, jint ch) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return JNI_FALSE;
    if (ch < 0 || ch > 2) return JNI_FALSE;
    const PointTrack* t = findPointTrack(g.layers[id], uid);
    return t && !t->keys[ch].empty() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSplitSegment(
        JNIEnv*, jclass, jint pathId, jint segId, jfloat t) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return -1;
    return splitPathSegment(f.paths[pathId], segId, t);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorRoundCorners(
        JNIEnv*, jclass, jint pathId, jfloat radius) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return -1;
    Path& src = f.paths[pathId];
    if (src.anchors.size() < 3) return -1;
    Path out;
    out.closed = src.closed;
    out.hasFill = src.hasFill;
    out.hasOutline = src.hasOutline;
    out.fillColor = src.fillColor;
    out.strokeColor = src.strokeColor;
    out.strokeWidth = src.strokeWidth;
    size_t n = src.anchors.size();
    for (size_t i = 0; i < n; ++i) {
        const Anchor& a = src.anchors[i];
        bool corner = a.curvature == 0 && length(a.inHandle) < 1e-6f && length(a.outHandle) < 1e-6f;
        if (!corner || !src.closed) { out.anchors.push_back(a); continue; }
        const Anchor& prev = src.anchors[(i + n - 1) % n];
        const Anchor& next = src.anchors[(i + 1) % n];
        V2 d0 = normalized(a.pos - prev.pos);
        V2 d1 = normalized(next.pos - a.pos);
        float r = std::min(radius, std::min(distanceV2(prev.pos, a.pos) * 0.4f,
                                            distanceV2(a.pos, next.pos) * 0.4f));
        if (r < 1e-5f) { out.anchors.push_back(a); continue; }
        Anchor first;
        first.pos = a.pos - d0 * r;
        first.curvature = 1;
        first.width = a.width;
        first.outHandle = d0 * (r * 0.45f);
        Anchor second;
        second.pos = a.pos + d1 * r;
        second.curvature = 1;
        second.width = a.width;
        second.inHandle = d1 * -r * 0.45f;
        out.anchors.push_back(first);
        out.anchors.push_back(second);
    }
    if (out.anchors.size() < 2) return -1;
    rebuildSegments(out);
    f.paths[pathId] = out;
    return static_cast<jint>(out.anchors.size());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorMergeSelected(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    std::vector<int> ids;
    for (int i = 0; i < static_cast<int>(f.paths.size()); ++i) if (f.paths[i].selected) ids.push_back(i);
    if (ids.size() < 2) return -1;
    int first = ids[0];
    for (size_t k = 1; k < ids.size(); ++k) {
        Path& dst = f.paths[first];
        Path& src = f.paths[ids[k]];
        for (const Anchor& a : src.anchors) dst.anchors.push_back(a);
        for (const Segment& seg : src.segments) dst.segments.push_back(seg);
        src.anchors.clear();
        src.segments.clear();
    }
    rebuildSegments(f.paths[first]);
    return first;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorImportSvg(
        JNIEnv* env, jclass, jstring svg) {
    const char* chars = env->GetStringUTFChars(svg, nullptr);
    if (!chars) return 0;
    std::vector<Path> imported = importSvgSubset(chars);
    Frame& f = currentFrame();
    for (Path& p : imported) addPath(f, p);
    env->ReleaseStringUTFChars(svg, chars);
    return static_cast<jint>(imported.size());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorOverlay(
        JNIEnv*, jclass, jboolean enabled) {
    g.showHandles = enabled == JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerVisibleAt(
        JNIEnv*, jclass, jint id, jint frame) {
    ensureLayers();
    return layerVisibleAt(id, frame) == JNI_TRUE ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPathCount(JNIEnv*, jclass) {
    return static_cast<jint>(currentFrame().paths.size());
}

// Which layer owns a path. The editor overlay uses it to apply the layer
// transform before drawing points, so handles stay on the artwork.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPathLayer(
        JNIEnv*, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return -1;
    return static_cast<jint>(f.paths[pathId].layerId);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectedPath(JNIEnv*, jclass) {
    return static_cast<jint>(g.selectedPath);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectedAnchor(JNIEnv*, jclass) {
    return static_cast<jint>(g.selectedAnchor);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectedSegment(JNIEnv*, jclass) {
    return static_cast<jint>(g.selectedSegment);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectConnected(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    if (g.selectedPath < 0 || g.selectedPath >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[g.selectedPath];
    p.selected = true;
    for (Anchor& a : p.anchors) if (!a.hidden) a.selected = true;
    g.selectedAnchor = -1;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorFloodSelect(
        JNIEnv*, jclass, jfloat x, jfloat y, jboolean add) {
    Frame& f = currentFrame();
    if (add != JNI_TRUE) clearVectorSelection(f);
    for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
        Path& p = f.paths[pi];
        if (!p.closed) continue;
        if (!pointInPolygon(v2(x, y), samplePath(p))) continue;
        p.selected = true;
        for (Anchor& a : p.anchors) if (!a.hidden) a.selected = true;
        g.selectedPath = pi;
        g.selectedAnchor = -1;
        return pi;
    }
    return -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorHideSelected(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.selected) {
            for (Anchor& a : p.anchors) a.hidden = true;
        } else {
            for (Anchor& a : p.anchors) if (a.selected) a.hidden = true;
        }
    }
    clearVectorSelection(f);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorShowAll(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        for (Anchor& a : p.anchors) a.hidden = false;
        for (Segment& s : p.segments) s.on = true;
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetSegmentOn(
        JNIEnv*, jclass, jint pathId, jint segId, jboolean on) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (segId < 0 || segId >= static_cast<int>(p.segments.size())) return;
    p.segments[segId].on = on == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetPointColor(
        JNIEnv*, jclass, jint pathId, jint anchorId, jint color) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    p.anchors[anchorId].color = color;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorDeleteSelectedAnchors(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.selected) {
            p.anchors.clear();
            p.segments.clear();
            continue;
        }
        std::vector<Anchor> kept;
        for (const Anchor& a : p.anchors) if (!a.selected) kept.push_back(a);
        p.anchors.swap(kept);
        rebuildSegments(p);
    }
    clearVectorSelection(f);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorEraseAtMode(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat radius, jboolean hideEdge) {
    Frame& f = currentFrame();
    float best = radius;
    int bestPath = -1, bestSeg = -1, bestAnchor = -1;
    float bestT = 0.0f;
    for (int pi = static_cast<int>(f.paths.size()) - 1; pi >= 0; --pi) {
        int seg = -1; float t = 0.0f, d = 0.0f;
        if (nearestPathSegment(f.paths[pi], v2(x, y), seg, t, d) && d <= best) {
            best = d; bestPath = pi; bestSeg = seg; bestT = t;
        }
    }
    if (bestPath < 0 || bestSeg < 0) return -1;
    Path& p = f.paths[bestPath];
    if (hideEdge == JNI_TRUE) {
        if (bestSeg < static_cast<int>(p.segments.size())) {
            p.segments[bestSeg].on = false;
            pruneOrphanAnchors(p, bestSeg);
        }
        return bestPath;
    }
    int j = (bestSeg + 1) % static_cast<int>(p.anchors.size());
    bestAnchor = bestT < 0.5f ? bestSeg : j;
    if (bestAnchor >= 0 && bestAnchor < static_cast<int>(p.anchors.size())) {
        // Remove the outgoing segment's flag with the anchor, otherwise
        // rebuildSegments keeps the first N flags and every hidden edge
        // after the deletion point shifts onto the wrong segment.
        if (!p.segments.empty()) {
            int segIdx = std::min(bestAnchor, static_cast<int>(p.segments.size()) - 1);
            p.segments.erase(p.segments.begin() + segIdx);
        }
        p.anchors.erase(p.anchors.begin() + bestAnchor);
        rebuildSegments(p);
    }
    clearVectorSelection(f);
    return bestPath;
}

// ---------------------------------------------------------------------------
// Read-only geometry for the editor overlay.
// ---------------------------------------------------------------------------

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAnchorData(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) {
        return env->NewFloatArray(0);
    }
    const Path& p = f.paths[pathId];
    std::vector<float> data;
    data.reserve(p.anchors.size() * 8);
    for (const Anchor& a : p.anchors) {
        data.push_back(a.pos.x);
        data.push_back(a.pos.y);
        data.push_back(a.inHandle.x);
        data.push_back(a.inHandle.y);
        data.push_back(a.outHandle.x);
        data.push_back(a.outHandle.y);
        data.push_back(a.selected ? 1.0f : 0.0f);
        data.push_back(a.hidden ? 1.0f : 0.0f);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(data.size()));
    if (result && !data.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(data.size()), data.data());
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSamplePath(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) {
        return env->NewFloatArray(0);
    }
    std::vector<V2> pts = samplePath(f.paths[pathId]);
    std::vector<float> data;
    data.reserve(pts.size() * 2);
    for (const V2& p : pts) {
        data.push_back(p.x);
        data.push_back(p.y);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(data.size()));
    if (result && !data.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(data.size()), data.data());
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPathBounds(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) {
        return env->NewFloatArray(0);
    }
    const Path& p = f.paths[pathId];
    std::vector<V2> pts = samplePath(p);
    if (pts.empty()) {
        for (const Anchor& a : p.anchors) if (!a.hidden) pts.push_back(a.pos);
    }
    if (pts.empty()) return env->NewFloatArray(0);
    float minX = pts[0].x, maxX = pts[0].x;
    float minY = pts[0].y, maxY = pts[0].y;
    for (const V2& v : pts) {
        minX = std::min(minX, v.x);
        maxX = std::max(maxX, v.x);
        minY = std::min(minY, v.y);
        maxY = std::max(maxY, v.y);
    }
    float data[4] = { minX, minY, maxX, maxY };
    jfloatArray result = env->NewFloatArray(4);
    if (result) env->SetFloatArrayRegion(result, 0, 4, data);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPathSelected(
        JNIEnv*, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return JNI_FALSE;
    return f.paths[pathId].selected ? JNI_TRUE : JNI_FALSE;
}

// LK_Curvature behaviour: drag side-to-side to change the curvature through a
// selected point. Alt keeps the point peaked; Shift constrains the handle
// direction to the existing one. No points are ever created here.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAdjustCurvature(
        JNIEnv*, jclass, jint pathId, jint anchorId, jfloat amount,
        jboolean peaked, jboolean constrain) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    Path& p = f.paths[pathId];
    if (anchorId < 0 || anchorId >= static_cast<int>(p.anchors.size())) return;
    Anchor& a = p.anchors[anchorId];

    if (peaked == JNI_TRUE) {
        a.curvature = 0;
        a.inHandle = v2(0.0f, 0.0f);
        a.outHandle = v2(0.0f, 0.0f);
        return;
    }

    int n = static_cast<int>(p.anchors.size());
    V2 tangent = v2(1.0f, 0.0f);
    float baseLen = 0.06f;
    if (n > 1) {
        int prev = (anchorId - 1 + n) % n;
        int next = (anchorId + 1) % n;
        bool havePrev = p.closed || anchorId > 0;
        bool haveNext = p.closed || anchorId < n - 1;
        V2 dir = v2(0.0f, 0.0f);
        if (havePrev && haveNext) dir = p.anchors[next].pos - p.anchors[prev].pos;
        else if (haveNext) dir = p.anchors[next].pos - a.pos;
        else if (havePrev) dir = a.pos - p.anchors[prev].pos;
        if (length(dir) > 1e-8f) tangent = normalized(dir);

        // Scale the handles to the surrounding segment length, so the same
        // drag feels consistent on small and large shapes.
        float dPrev = havePrev ? distanceV2(a.pos, p.anchors[prev].pos) : 0.0f;
        float dNext = haveNext ? distanceV2(a.pos, p.anchors[next].pos) : 0.0f;
        float avg = (dPrev + dNext) * 0.5f;
        if (avg > 1e-5f) baseLen = avg * 0.33f;
    }
    if (constrain == JNI_TRUE) {
        V2 current = a.outHandle;
        if (length(current) < 1e-8f) current = tangent;
        tangent = normalized(current);
    }

    // Curvature is directional, as in the reference tool: drag right to make
    // the curve rounder, drag left to flatten it. A strong drag to the left
    // collapses the handles and produces a peaked corner.
    float factor = 1.0f + amount * 2.0f;
    factor = std::max(0.0f, std::min(2.5f, factor));
    if (factor < 0.06f) {
        a.curvature = 0;
        a.inHandle = v2(0.0f, 0.0f);
        a.outHandle = v2(0.0f, 0.0f);
        return;
    }
    a.curvature = 1;
    float len = std::max(0.0005f, std::min(0.5f, baseLen * factor));
    a.inHandle = tangent * -len;
    a.outHandle = tangent * len;
}

// Point-deformation tools (Perspective / Shear / Bend / Noise). They operate
// on the current selection and never change the point count.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorTransformSelected(
        JNIEnv*, jclass, jint mode, jfloat amount) {
    Frame& f = currentFrame();
    V2 c = selectionCenter(f);
    for (Path& p : f.paths) {
        bool pathSelected = p.selected;
        for (Anchor& a : p.anchors) {
            if (a.hidden) continue;
            if (!pathSelected && !a.selected) continue;
            float dy = a.pos.y - c.y;
            if (mode == 0) {                 // shear
                a.pos.x += amount * dy;
            } else if (mode == 1) {          // perspective
                a.pos.x = c.x + (a.pos.x - c.x) * (1.0f + amount * dy * 2.0f);
            } else if (mode == 2) {          // bend
                a.pos.x += amount * std::sin(dy * 3.14159265f);
            } else if (mode == 3) {          // noise
                a.pos.x += amount * (static_cast<float>(std::rand() % 200 - 100) / 100.0f);
                a.pos.y += amount * (static_cast<float>(std::rand() % 200 - 100) / 100.0f);
            }
        }
    }
}

// Remove nearly-collinear points from the selection (Point Reduction).
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorReduceSelected(
        JNIEnv*, jclass, jfloat epsilon) {
    Frame& f = currentFrame();
    // Gentle by default: the raw tolerance is meant for hit-testing, and
    // using it directly flattens curves too aggressively.
    float eps = epsilon * 0.4f;
    if (eps < 0.001f) eps = 0.001f;
    if (eps > 0.012f) eps = 0.012f;
    int removed = 0;
    for (Path& p : f.paths) {
        bool selected = p.selected;
        if (!selected) {
            for (const Anchor& a : p.anchors) {
                if (a.selected) { selected = true; break; }
            }
        }
        if (!selected) continue;
        int before = removed;
        int minCount = p.closed ? 3 : 2;
        bool changed = true;
        // Repeatedly drop the first point that sits within eps of the chord
        // between its neighbours, until nothing else can go.
        while (changed && static_cast<int>(p.anchors.size()) > minCount) {
            changed = false;
            int n = static_cast<int>(p.anchors.size());
            int first = p.closed ? 0 : 1;
            int last = p.closed ? n : n - 1;
            for (int i = first; i < last; ++i) {
                int prev = (i - 1 + n) % n;
                int next = (i + 1) % n;
                V2 a = p.anchors[prev].pos;
                V2 b = p.anchors[next].pos;
                V2 ab = b - a;
                float len2 = ab.x * ab.x + ab.y * ab.y;
                float t = 0.0f;
                if (len2 > 1e-9f) {
                    t = ((p.anchors[i].pos.x - a.x) * ab.x +
                         (p.anchors[i].pos.y - a.y) * ab.y) / len2;
                    t = std::max(0.0f, std::min(1.0f, t));
                }
                V2 proj = a + ab * t;
                if (length(p.anchors[i].pos - proj) < eps) {
                    p.anchors.erase(p.anchors.begin() + i);
                    ++removed;
                    changed = true;
                    break;
                }
            }
        }
        if (removed != before) rebuildSegments(p);
    }
    return removed;
}

// Style readback for the editor's Style panel. Colours are returned as RGBA
// components so a 32-bit ARGB value never loses precision in a float.
JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorPathInfo(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) {
        return env->NewFloatArray(0);
    }
    const Path& p = f.paths[pathId];
    auto comp = [](int c, int shift) {
        return static_cast<float>((c >> shift) & 0xFF);
    };
    float data[12] = {
        comp(p.fillColor, 16), comp(p.fillColor, 8), comp(p.fillColor, 0), comp(p.fillColor, 24),
        comp(p.strokeColor, 16), comp(p.strokeColor, 8), comp(p.strokeColor, 0), comp(p.strokeColor, 24),
        p.strokeWidth,
        p.hasFill ? 1.0f : 0.0f,
        p.hasOutline ? 1.0f : 0.0f,
        p.closed ? 1.0f : 0.0f
    };
    jfloatArray out = env->NewFloatArray(12);
    env->SetFloatArrayRegion(out, 0, 12, data);
    return out;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSetClosed(
        JNIEnv*, jclass, jint pathId, jboolean closed) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size())) return;
    f.paths[pathId].closed = closed == JNI_TRUE;
    rebuildSegments(f.paths[pathId]);
}

// Magnet: select every visible anchor inside the radius so a subsequent drag
// moves the local cluster instead of only the nearest point.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectInRadius(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat radius, jboolean add) {
    Frame& f = currentFrame();
    if (add != JNI_TRUE) clearVectorSelection(f);
    V2 hit = v2(x, y);
    int count = 0;
    int firstPath = -1;
    for (int pi = 0; pi < static_cast<int>(f.paths.size()); ++pi) {
        Path& p = f.paths[pi];
        bool any = false;
        for (Anchor& a : p.anchors) {
            if (a.hidden) continue;
            if (distanceV2(hit, a.pos) <= radius) {
                a.selected = true;
                any = true;
                ++count;
                if (firstPath < 0) firstPath = pi;
            }
        }
        if (any) p.selected = false;
    }
    if (firstPath >= 0) {
        g.selectedPath = firstPath;
        g.selectedAnchor = -1;
        g.selectedSegment = -1;
    }
    return count;
}

// Select Points marquee: select every visible anchor inside the rectangle,
// matching LK_SelectPoints' "drag a rectangle around them" behaviour.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorSelectInRect(
        JNIEnv*, jclass, jfloat x0, jfloat y0, jfloat x1, jfloat y1, jboolean add) {
    Frame& f = currentFrame();
    if (add != JNI_TRUE) clearVectorSelection(f);
    const float l = x0 < x1 ? x0 : x1;
    const float r = x0 < x1 ? x1 : x0;
    const float t = y0 < y1 ? y0 : y1;
    const float b = y0 < y1 ? y1 : y0;
    int count = 0;
    int firstPath = -1;
    for (int pi = 0; pi < static_cast<int>(f.paths.size()); ++pi) {
        Path& p = f.paths[pi];
        bool any = false;
        for (Anchor& a : p.anchors) {
            if (a.hidden) continue;
            if (a.pos.x >= l && a.pos.x <= r && a.pos.y >= t && a.pos.y <= b) {
                a.selected = true;
                any = true;
                ++count;
                if (firstPath < 0) firstPath = pi;
            }
        }
        if (any) p.selected = false;
    }
    if (firstPath >= 0) {
        g.selectedPath = firstPath;
        g.selectedAnchor = -1;
        g.selectedSegment = -1;
    }
    return count;
}

// Magnet: deform points near the cursor with a falloff, like Moho's magnet
// brush instead of a one-shot click selection.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorMagnet(
        JNIEnv*, jclass, jfloat x, jfloat y, jfloat radius,
        jfloat dx, jfloat dy) {
    Frame& f = currentFrame();
    if (radius <= 0.0f) return 0;
    V2 hit = v2(x, y);
    V2 delta = v2(dx, dy);
    int count = 0;
    for (Path& p : f.paths) {
        for (Anchor& a : p.anchors) {
            if (a.hidden) continue;
            float d = distanceV2(hit, a.pos);
            if (d > radius) continue;
            float t = 1.0f - d / radius;
            float falloff = t * t;
            a.pos = a.pos + delta * falloff;
            ++count;
        }
    }
    return count;
}

// Hide the edge selected by the last tap (Select Points / Delete Edge).
JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorHideSelectedSegment(
        JNIEnv*, jclass) {
    Frame& f = currentFrame();
    int pi = g.selectedPath;
    if (pi < 0 || pi >= static_cast<int>(f.paths.size())) return JNI_FALSE;
    Path& p = f.paths[pi];
    int si = g.selectedSegment;
    if (si < 0 || si >= static_cast<int>(p.segments.size())) return JNI_FALSE;
    p.segments[si].on = false;
    pruneOrphanAnchors(p, si);
    return JNI_TRUE;
}

// Weld: merge selected anchors into one. Welding the two endpoints of an
// open path closes it, which is the usual freehand "weld ends" case.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorWeldSelected(
        JNIEnv*, jclass) {
    Frame& f = currentFrame();
    for (int pi = 0; pi < static_cast<int>(f.paths.size()); ++pi) {
        Path& p = f.paths[pi];
        std::vector<int> sel;
        for (int i = 0; i < static_cast<int>(p.anchors.size()); ++i) {
            if (p.anchors[i].selected) sel.push_back(i);
        }
        if (sel.size() < 2) continue;
        int n = static_cast<int>(p.anchors.size());

        // Welding both ends of an open path closes it. The first point stays
        // where it is and inherits the last point's incoming handle, so the
        // closing segment continues the drawn curve instead of snapping both
        // endpoints to their average and leaving a kink.
        if (!p.closed && sel.front() == 0 && sel.back() == n - 1 && n >= 3) {
            // Joining the ends keeps both points and adds the closing
            // segment. The segment is straight (handles cleared), which is
            // what a connecting line between the first and last point means.
            p.anchors.front().inHandle = V2{};
            p.anchors.back().outHandle = V2{};
            p.closed = true;
            rebuildSegments(p);
            clearVectorSelection(f);
            p.selected = true;
            g.selectedPath = pi;
            g.selectedAnchor = -1;
            g.selectedSegment = -1;
            return 1;
        }

        // Otherwise the selected points become one: position averaged, the
        // incoming handle from the last and the outgoing from the first.
        V2 avg{0.0f, 0.0f};
        for (int i : sel) avg = avg + p.anchors[i].pos;
        avg = avg * (1.0f / static_cast<float>(sel.size()));
        p.anchors[sel.front()].pos = avg;
        p.anchors[sel.front()].inHandle = p.anchors[sel.back()].inHandle;
        for (int k = static_cast<int>(sel.size()) - 1; k >= 1; --k)
            p.anchors.erase(p.anchors.begin() + sel[k]);
        rebuildSegments(p);
        int merged = static_cast<int>(sel.size()) - 1;
        clearVectorSelection(f);
        p.selected = true;
        p.anchors[sel.front()].selected = true;
        g.selectedPath = pi;
        g.selectedAnchor = sel.front();
        g.selectedSegment = -1;
        return merged;
    }
    // No point selection: close the ends of the selected open path.
    int pi = g.selectedPath;
    if (pi >= 0 && pi < static_cast<int>(f.paths.size())) {
        Path& p = f.paths[pi];
        if (!p.closed && p.anchors.size() >= 3) {
            p.anchors.front().inHandle = p.anchors.back().inHandle;
            p.anchors.pop_back();
            p.closed = true;
            rebuildSegments(p);
            return 1;
        }
    }
    return 0;
}

// ---------------------------------------------------------------------------
// Shape repair. Follows the auto-repair list from the workflow: weld tiny
// gaps, close shapes, drop duplicate/zero-length points, clamp bad handles.
// Every change is counted and reported, never applied silently.
// ---------------------------------------------------------------------------

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_repairProject(JNIEnv* env, jclass) {
    int removedPoints = 0;
    int closedPaths = 0;
    int clampedHandles = 0;
    int removedPaths = 0;

    for (Frame& f : g.frames) {
        std::vector<Path> keepPaths;
        for (Path& p : f.paths) {
            // Duplicate and zero-length consecutive points.
            std::vector<Anchor> kept;
            for (const Anchor& a : p.anchors) {
                if (!kept.empty()) {
                    float dx = a.pos.x - kept.back().pos.x;
                    float dy = a.pos.y - kept.back().pos.y;
                    if (std::sqrt(dx * dx + dy * dy) < 1e-4f) { ++removedPoints; continue; }
                }
                kept.push_back(a);
            }
            p.anchors.swap(kept);

            // A nearly closed shape is welded shut: the ends are merged and
            // the incoming handle is preserved.
            if (!p.closed && p.anchors.size() >= 3) {
                Anchor& first = p.anchors.front();
                Anchor& last = p.anchors.back();
                float dx = last.pos.x - first.pos.x;
                float dy = last.pos.y - first.pos.y;
                if (std::sqrt(dx * dx + dy * dy) < 0.004f) {
                    first.inHandle = last.inHandle;
                    p.anchors.pop_back();
                    p.closed = true;
                    ++closedPaths;
                }
            }

            // Invalid or huge handles: NaN, infinity or far longer than the
            // shape itself would drag the stroke across the canvas.
            float minX = 1e9f, minY = 1e9f, maxX = -1e9f, maxY = -1e9f;
            for (const Anchor& a : p.anchors) {
                minX = std::min(minX, a.pos.x); minY = std::min(minY, a.pos.y);
                maxX = std::max(maxX, a.pos.x); maxY = std::max(maxY, a.pos.y);
            }
            float diagonal = std::hypot(maxX - minX, maxY - minY);
            float maxLen = std::max(0.02f, diagonal * 2.0f);
            for (Anchor& a : p.anchors) {
                auto fix = [&](V2& v) {
                    float len = std::sqrt(v.x * v.x + v.y * v.y);
                    if (!std::isfinite(v.x) || !std::isfinite(v.y)) {
                        v = V2{}; ++clampedHandles;
                    } else if (len > maxLen) {
                        v = v * (maxLen / len); ++clampedHandles;
                    }
                };
                fix(a.inHandle);
                fix(a.outHandle);
            }

            if (p.anchors.size() < 2) { ++removedPaths; continue; }
            rebuildSegments(p);
            keepPaths.push_back(p);
        }
        f.paths.swap(keepPaths);
    }

    std::ostringstream o;
    o << "Points removed: " << removedPoints
      << "\nPaths closed: " << closedPaths
      << "\nHandles clamped: " << clampedHandles
      << "\nEmpty paths removed: " << removedPaths;
    return env->NewStringUTF(o.str().c_str());
}

// ---------------------------------------------------------------------------
// Layers
// ---------------------------------------------------------------------------

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerCount(JNIEnv*, jclass) {
    ensureLayers();
    return static_cast<jint>(g.layers.size());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_activeLayer(JNIEnv*, jclass) {
    ensureLayers();
    return g.activeLayer;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_selectLayer(JNIEnv*, jclass, jint id) {
    ensureLayers();
    if (id >= 0 && id < static_cast<int>(g.layers.size())) g.activeLayer = id;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addLayer(JNIEnv*, jclass) {
    ensureLayers();
    Layer l;
    l.name = "Layer " + std::to_string(g.layers.size() + 1);
    g.layers.push_back(l);
    g.activeLayer = static_cast<int>(g.layers.size()) - 1;
    return g.activeLayer;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteLayer(JNIEnv*, jclass, jint id) {
    ensureLayers();
    if (g.layers.size() <= 1) return;
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    int inherited = g.layers[id].parent;
    std::vector<std::string> switchOrder;
    if (inherited >= 0 && inherited < static_cast<int>(g.layers.size()) &&
        g.layers[inherited].isSwitch)
        switchOrder = switchChildOrder(inherited);
    for (Layer& l : g.layers) if (l.parent == id) l.parent = inherited;
    g.layers.erase(g.layers.begin() + id);
    for (Layer& l : g.layers) {
        if (l.parent > id) --l.parent;
        else if (l.parent == id) l.parent = std::max(0, id - 1);
    }
    // Keep the artwork: content of the removed layer folds into its
    // neighbour and higher layer ids shift down.
    for (Frame& f : g.frames) {
        for (Path& p : f.paths) {
            if (p.layerId == id) p.layerId = std::max(0, id - 1);
            else if (p.layerId > id) --p.layerId;
        }
        for (Shape& s : f.shapes) {
            if (s.layerId == id) s.layerId = std::max(0, id - 1);
            else if (s.layerId > id) --s.layerId;
        }
    }
    if (g.activeLayer > id) --g.activeLayer;
    else if (g.activeLayer == id) g.activeLayer = std::max(0, id - 1);
    if (g.activeLayer >= static_cast<int>(g.layers.size()))
        g.activeLayer = static_cast<int>(g.layers.size()) - 1;
    if (!switchOrder.empty())
        remapSwitchChildKeys(inherited > id ? inherited - 1 : inherited, switchOrder);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerVisible(
        JNIEnv*, jclass, jint id, jboolean visible) {
    ensureLayers();
    if (id >= 0 && id < static_cast<int>(g.layers.size())) {
        g.layers[id].visible = visible == JNI_TRUE;
        g.layers[id].base[CH_VISIBLE] = g.layers[id].visible ? 1.0f : 0.0f;
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerOpacity(
        JNIEnv*, jclass, jint id, jfloat value) {
    ensureLayers();
    if (id >= 0 && id < static_cast<int>(g.layers.size())) {
        g.layers[id].opacity = std::max(0.0f, std::min(1.0f, value));
        g.layers[id].base[CH_OPACITY] = g.layers[id].opacity;
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_moveLayer(
        JNIEnv*, jclass, jint id, jint delta) {
    ensureLayers();
    int to = id + delta;
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (to < 0 || to >= static_cast<int>(g.layers.size())) return;
    // Reordering changes every child index, so remember the current order to
    // keep switch keys pointing at the same child afterwards.
    std::vector<std::pair<int, std::vector<std::string>>> switchOrders;
    auto rememberOrder = [&](int parent) {
        if (parent < 0 || parent >= static_cast<int>(g.layers.size())) return;
        if (!g.layers[parent].isSwitch) return;
        for (const auto& o : switchOrders) if (o.first == parent) return;
        switchOrders.emplace_back(parent, switchChildOrder(parent));
    };
    rememberOrder(g.layers[id].parent);
    rememberOrder(g.layers[to].parent);
    std::swap(g.layers[id], g.layers[to]);
    // Layer ids stay attached to their artwork; order is only stacking.
    for (Frame& f : g.frames) {
        for (Path& p : f.paths) {
            if (p.layerId == id) p.layerId = to;
            else if (p.layerId == to) p.layerId = id;
        }
        for (Shape& s : f.shapes) {
            if (s.layerId == id) s.layerId = to;
            else if (s.layerId == to) s.layerId = id;
        }
    }
    if (g.activeLayer == id) g.activeLayer = to;
    else if (g.activeLayer == to) g.activeLayer = id;
    // Parent links refer to ids, so they follow the swap too.
    for (Layer& l : g.layers) {
        if (l.parent == id) l.parent = to;
        else if (l.parent == to) l.parent = id;
    }
    for (auto& o : switchOrders) {
        int p = o.first == id ? to : (o.first == to ? id : o.first);
        remapSwitchChildKeys(p, o.second);
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_renameLayer(
        JNIEnv* env, jclass, jint id, jstring name) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()) || name == nullptr) return;
    const char* chars = env->GetStringUTFChars(name, nullptr);
    if (chars) {
        g.layers[id].name = chars;
        env->ReleaseStringUTFChars(name, chars);
    }
}

// A layer token is name|visible|opacity|parent|locked|color|channel bases|keys.
// ---------------------------------------------------------------------------
// Layer hierarchy. Parenting is a transform relationship (Moho groups): the
// parent's transform applies to every child, and opacity/visibility inherit.
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerParent(
        JNIEnv*, jclass, jint id, jint parent) {
    ensureLayers();
    int count = static_cast<int>(g.layers.size());
    if (id < 0 || id >= count || parent < -1 || parent >= count || parent == id) return;
    // Refuse cycles: walk up from the proposed parent.
    int cur = parent;
    int guard = 0;
    while (cur >= 0 && cur < count && guard++ <= count) {
        if (cur == id) return;
        cur = g.layers[cur].parent;
    }
    int oldParent = g.layers[id].parent;
    std::vector<std::string> oldOrder, newOrder;
    if (oldParent >= 0 && oldParent < count && g.layers[oldParent].isSwitch)
        oldOrder = switchChildOrder(oldParent);
    if (parent >= 0 && g.layers[parent].isSwitch)
        newOrder = switchChildOrder(parent);
    g.layers[id].parent = parent;
    // Both switches lose or gain a child, so their stored indices shift.
    if (!oldOrder.empty()) remapSwitchChildKeys(oldParent, oldOrder);
    if (!newOrder.empty()) remapSwitchChildKeys(parent, newOrder);
}

// ---------------------------------------------------------------------------
// Bones. Bone data is read back in the layer's own space; the UI applies the
// layer world matrix for drawing, and animations key the bone angle.
// ---------------------------------------------------------------------------

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addBone(
        JNIEnv*, jclass, jint id, jfloat x0, jfloat y0, jfloat x1, jfloat y1, jint parent) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return -1;
    std::vector<Bone>& bones = g.layers[id].bones;
    Bone b;
    b.name = "Bone " + std::to_string(bones.size() + 1);
    // A zero-length bone is a pin: it anchors points instead of rotating them.
    b.length = std::hypot(x1 - x0, y1 - y0);
    float worldAngle = std::atan2(y1 - y0, x1 - x0);
    int par = (parent >= 0 && parent < static_cast<int>(bones.size())) ? parent : -1;
    b.parent = par;
    if (par >= 0) {
        // The drawn head is in layer space; store it in the parent's space.
        // Like Moho's Add Bone (fMovedMatrix outside frame 0), convert
        // through the parent's current posed world so the bone appears
        // exactly where it was drawn even when the parent is rotated.
        Aff rw = bonePoseWorld(bones, par, g.current);
        b.head = affInverse(rw).apply(V2{x0, y0});
        b.restAngle = worldAngle - std::atan2(rw.b, rw.a);
    } else {
        b.head = V2{x0, y0};
        b.restAngle = worldAngle;
    }
    bones.push_back(b);
    g.selectedBone = static_cast<int>(bones.size()) - 1;
    return g.selectedBone;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneCount(JNIEnv*, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    return static_cast<jint>(g.layers[id].bones.size());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneInfo(
        JNIEnv* env, jclass, jint id, jint bone) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return env->NewStringUTF("");
    const std::vector<Bone>& bones = g.layers[id].bones;
    if (bone < 0 || bone >= static_cast<int>(bones.size())) return env->NewStringUTF("");
    std::ostringstream o;
    o << bones[bone].name << "|" << bones[bone].parent << "|" << bones[bone].strength
      << "|" << bones[bone].smartAction
      << "|" << bones[bone].targetBone
      << "|" << bones[bone].minAngle << "|" << bones[bone].maxAngle
      << "|" << (bones[bone].locked ? 1 : 0)
      << "|" << bones[bone].set
      << "|" << (bones[bone].hidden ? 1 : 0)
      << "|" << (bones[bone].shy ? 1 : 0)
      << "|" << bones[bone].color
      << "|" << (bones[bone].ignoredByIk ? 1 : 0)
      << "|" << (bones[bone].fixedAngle ? 1 : 0)
      << "|" << bones[bone].angleControlParent
      << "|" << bones[bone].angleControlScale
      << "|" << bones[bone].angleControlDelay
      << "|" << (bones[bone].constraints ? 1 : 0)
      << "|" << (bones[bone].showLabel ? 1 : 0)
      << "|" << bones[bone].posControlParent
      << "|" << bones[bone].posControlScale
      << "|" << bones[bone].scaleControlParent
      << "|" << bones[bone].scaleControlScale
      << "|" << bones[bone].baseScaleX << "|" << bones[bone].baseScaleY;
    return env->NewStringUTF(o.str().c_str());
}

// Per bone: parent, rest head, rest tail, pose head, pose tail, strength,
// angle value, length.
JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneData(
        JNIEnv* env, jclass, jint id, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return env->NewFloatArray(0);
    const std::vector<Bone>& bones = g.layers[id].bones;
    const size_t stride = 12;
    std::vector<jfloat> out;
    out.reserve(bones.size() * stride);
    for (int i = 0; i < static_cast<int>(bones.size()); ++i) {
        Aff rest = boneRestWorld(bones, i);
        Aff pose = bonePoseWorld(bones, i, frame);
        V2 restTail = rest.apply(V2{bones[i].length, 0.0f});
        V2 poseTail = pose.apply(V2{bones[i].length, 0.0f});
        out.push_back(static_cast<jfloat>(bones[i].parent));
        out.push_back(rest.e); out.push_back(rest.f);
        out.push_back(restTail.x); out.push_back(restTail.y);
        out.push_back(pose.e); out.push_back(pose.f);
        out.push_back(poseTail.x); out.push_back(poseTail.y);
        out.push_back(bones[i].strength);
        out.push_back(boneValue(bones[i], 0, frame));
        out.push_back(bones[i].length);
    }
    jfloatArray arr = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (arr) env->SetFloatArrayRegion(arr, 0, static_cast<jsize>(out.size()), out.data());
    return arr;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_selectBone(
        JNIEnv*, jclass, jint id, jint bone) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < -1 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.activeLayer = id;
    g.selectedBone = bone;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_selectedBone(JNIEnv*, jclass) {
    return g.selectedBone;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteBone(
        JNIEnv*, jclass, jint id, jint bone) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    std::vector<Bone>& bones = g.layers[id].bones;
    if (bone < 0 || bone >= static_cast<int>(bones.size())) return;
    int inherited = bones[bone].parent;
    bones.erase(bones.begin() + bone);
    // Children keep their place in the rig: they inherit the removed parent.
    for (Bone& b : bones) {
        if (b.parent == bone) b.parent = inherited;
        else if (b.parent > bone) --b.parent;
    }
    if (g.selectedBone == bone) g.selectedBone = -1;
    else if (g.selectedBone > bone) --g.selectedBone;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneSmartAction(
        JNIEnv*, jclass, jint id, jint bone, jint action) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].smartAction =
        (action >= 0 && action < static_cast<int>(g.actions.size())) ? action : -1;
}

// Angle keys this bone has inside an action; 0 means the action cannot drive it.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_actionBoneKeyCount(
        JNIEnv*, jclass, jint action, jint layerId, jint boneIndex) {
    if (action < 0 || action >= static_cast<int>(g.actions.size())) return 0;
    int count = 0;
    for (const ActionKey& k : g.actions[action].keys)
        if (k.layer == layerId && k.bone == boneIndex && k.channel == 0) ++count;
    return count;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneTarget(
        JNIEnv*, jclass, jint id, jint bone, jint target) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (target == bone) return;
    if (target >= static_cast<int>(g.layers[id].bones.size())) target = -1;
    g.layers[id].bones[bone].targetBone = target;
}

// Bone dynamics: runs a damped spring over one channel's track and bakes the
// result as one key per frame. Baking means playback is plain keyframe
// interpolation: no simulation state, no per-frame solver and no background
// loop. Moho offers angle, position and scale dynamics; each channel is
// simulated on its own so a dangling ear can swing while its length stays put.
static int bakeBoneSpring(Bone& b, int channel, float stiffness, int dampingPercent) {
    if (channel < 0 || channel >= 6) return 0;
    int frames = static_cast<int>(g.frames.size());
    if (frames < 2) return 0;

    std::vector<float> input(static_cast<size_t>(frames));
    for (int f = 0; f < frames; ++f) input[f] = boneValue(b, channel, f);

    float k = std::max(0.01f, std::min(1.0f, stiffness));
    float c = std::max(0.02f, std::min(2.0f,
        static_cast<float>(dampingPercent) / 100.0f * 1.5f));
    float value = input[0];
    float velocity = 0.0f;
    std::vector<float> out(static_cast<size_t>(frames));
    out[0] = value;
    for (int f = 1; f < frames; ++f) {
        // Fixed substeps keep the spring stable at any frame rate.
        for (int sub = 0; sub < 8; ++sub) {
            float accel = k * (input[f] - value) - c * velocity;
            velocity += accel * 0.125f;
            value += velocity * 0.125f;
        }
        out[f] = value;
    }

    b.keys[channel].clear();
    for (int f = 0; f < frames; ++f) {
        Key key;
        key.frame = f;
        key.value = out[f];
        key.interp = INTERP_LINEAR;
        b.keys[channel].push_back(key);
    }
    return frames;
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_bakeBoneDynamics(
        JNIEnv*, jclass, jint id, jint bone, jfloat stiffness, jint dampingPercent) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    std::vector<Bone>& bones = g.layers[id].bones;
    if (bone < 0 || bone >= static_cast<int>(bones.size())) return 0;
    return bakeBoneSpring(bones[bone], 0, stiffness, dampingPercent);
}

// Channel 0 angle, 1 x, 2 y, 3 scale.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_bakeBoneDynamicsChannel(
        JNIEnv*, jclass, jint id, jint bone, jint channel,
        jfloat stiffness, jint dampingPercent) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    std::vector<Bone>& bones = g.layers[id].bones;
    if (bone < 0 || bone >= static_cast<int>(bones.size())) return 0;
    return bakeBoneSpring(bones[bone], static_cast<int>(channel), stiffness, dampingPercent);
}

// Inverse kinematics: CCD over a chain of bones ending at [endBone], pulling
// its tip towards the target bone's head, then baking the solved angles as keys
// at [frame]. Baking keeps playback free of solver state.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_solveIK(
        JNIEnv*, jclass, jint id, jint endBone, jint chainLength, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    std::vector<Bone>& bones = g.layers[id].bones;
    if (endBone < 0 || endBone >= static_cast<int>(bones.size())) return 0;
    int targetBone = bones[endBone].targetBone;
    if (targetBone < 0 || targetBone >= static_cast<int>(bones.size()) ||
        targetBone == endBone) return 0;

    // Chain: the end bone and its ancestors, nearest first. Bones Moho
    // excludes from IK (ignored-by-IK or fixed-angle) are passed through:
    // they still carry the pose, but the solver never rotates or keys them.
    std::vector<int> chain;
    int cur = endBone;
    int guard = 0;
    int want = std::max(1, std::min(8, static_cast<int>(chainLength)));
    while (cur >= 0 && cur < static_cast<int>(bones.size()) &&
           static_cast<int>(chain.size()) < want && guard++ <= static_cast<int>(bones.size())) {
        if (!bones[cur].ignoredByIk && !bones[cur].fixedAngle) chain.push_back(cur);
        cur = bones[cur].parent;
    }
    if (chain.empty()) return 0;
    const float pi = 3.14159265f;

    // Freeze every channel of a working copy at the current frame so the solver
    // sees exactly the pose on screen.
    std::vector<Bone> work = bones;
    for (int i = 0; i < static_cast<int>(work.size()); ++i) {
        for (int ch = 0; ch < 6; ++ch) {
            float v = boneValue(bones[i], ch, frame);
            work[i].keys[ch].clear();
            Key k;
            k.frame = 0;
            k.value = v;
            k.interp = INTERP_LINEAR;
            work[i].keys[ch].push_back(k);
        }
        work[i].baseAngle = boneValue(bones[i], 0, frame);
        work[i].baseX = boneValue(bones[i], 1, frame);
        work[i].baseY = boneValue(bones[i], 2, frame);
        work[i].baseScale = boneValue(bones[i], 3, frame);
        work[i].baseScaleX = boneValue(bones[i], 4, frame);
        work[i].baseScaleY = boneValue(bones[i], 5, frame);
    }

    Aff targetM = bonePoseWorld(bones, targetBone, frame);
    V2 target{targetM.e, targetM.f};

    for (int iter = 0; iter < 16; ++iter) {
        Aff endM = bonePoseWorld(work, endBone, 0);
        V2 effector = endM.apply(V2{work[endBone].length, 0.0f});
        if (std::hypot(effector.x - target.x, effector.y - target.y) < 0.001f) break;
        for (int bi : chain) {
            if (work[bi].locked || work[bi].ignoredByIk || work[bi].fixedAngle) continue;
            Aff jm = bonePoseWorld(work, bi, 0);
            V2 joint{jm.e, jm.f};
            Aff em = bonePoseWorld(work, endBone, 0);
            V2 eff = em.apply(V2{work[endBone].length, 0.0f});
            float a1 = std::atan2(eff.y - joint.y, eff.x - joint.x);
            float a2 = std::atan2(target.y - joint.y, target.x - joint.x);
            float delta = a2 - a1;
            while (delta > pi) delta -= 2.0f * pi;
            while (delta < -pi) delta += 2.0f * pi;
            float value = work[bi].keys[0][0].value + delta;
            if (work[bi].constraints)
                value = std::max(work[bi].minAngle, std::min(work[bi].maxAngle, value));
            work[bi].keys[0][0].value = value;
            work[bi].baseAngle = value;
        }
    }

    int keyed = 0;
    for (int bi : chain) {
        if (bones[bi].locked || bones[bi].ignoredByIk || bones[bi].fixedAngle) continue;
        float value = work[bi].keys[0][0].value;
        if (std::abs(value - boneValue(bones[bi], 0, frame)) < 1e-5f) continue;
        std::vector<Key>& keys = bones[bi].keys[0];
        bool found = false;
        for (Key& k : keys) {
            if (k.frame == frame) { k.value = value; found = true; break; }
        }
        if (!found) {
            Key k;
            k.frame = frame;
            k.value = value;
            keys.push_back(k);
            std::sort(keys.begin(), keys.end(),
                [](const Key& a, const Key& b) { return a.frame < b.frame; });
        }
        ++keyed;
    }
    return keyed;
}

// Reparents a bone without moving it: its head and rest angle are converted
// into the new parent's space, and cycles are refused.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneParent(
        JNIEnv*, jclass, jint id, jint bone, jint parent) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    std::vector<Bone>& bones = g.layers[id].bones;
    if (bone < 0 || bone >= static_cast<int>(bones.size())) return;
    if (parent == bone) return;
    if (parent < -1 || parent >= static_cast<int>(bones.size())) parent = -1;
    int cur = parent;
    int guard = 0;
    while (cur >= 0 && cur < static_cast<int>(bones.size()) &&
           guard++ <= static_cast<int>(bones.size())) {
        if (cur == bone) return; // would be a cycle
        cur = bones[cur].parent;
    }
    Aff world = boneRestWorld(bones, bone);
    V2 worldHead{world.e, world.f};
    float worldAngle = std::atan2(world.b, world.a);
    Aff target;
    if (parent >= 0) target = boneRestWorld(bones, parent);
    Aff inv = affInverse(target);
    bones[bone].head = inv.apply(worldHead);
    bones[bone].restAngle = worldAngle - std::atan2(target.b, target.a);
    bones[bone].parent = parent;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneSet(
        JNIEnv*, jclass, jint id, jint bone, jint set) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].set = std::max(0, static_cast<int>(set));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneHidden(
        JNIEnv*, jclass, jint id, jint bone, jboolean hidden) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].hidden = hidden == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneShy(
        JNIEnv*, jclass, jint id, jint bone, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].shy = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneColor(
        JNIEnv*, jclass, jint id, jint bone, jint color) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].color = color;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneIgnoredByIk(
        JNIEnv*, jclass, jint id, jint bone, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].ignoredByIk = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneConstraints(
        JNIEnv*, jclass, jint id, jint bone, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].constraints = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneShowLabel(
        JNIEnv*, jclass, jint id, jint bone, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].showLabel = value == JNI_TRUE;
}

// Bendy bone: segment count (1 = rigid) plus its curve profile.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneSegments(
        JNIEnv*, jclass, jint id, jint bone, jint segments) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].segments = std::max(1, std::min(32, static_cast<int>(segments)));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneBendy(
        JNIEnv*, jclass, jint id, jint bone, jfloat easeIn, jfloat easeOut,
        jfloat scaleInX, jfloat scaleInY, jfloat scaleOutX, jfloat scaleOutY) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    Bone& b = g.layers[id].bones[bone];
    b.easeIn = std::max(0.05f, std::min(4.0f, easeIn));
    b.easeOut = std::max(0.05f, std::min(4.0f, easeOut));
    b.scaleInX = scaleInX; b.scaleInY = scaleInY;
    b.scaleOutX = scaleOutX; b.scaleOutY = scaleOutY;
}

// Lattice modifier on a layer (manual grid). Points bind to bones with
// weights (vertex groups); the anchor mask decides which artwork moves.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerLattice(
        JNIEnv*, jclass, jint id, jint cols, jint rows,
        jfloat x0, jfloat y0, jfloat x1, jfloat y1) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Lattice& lat = g.layers[id].lattice;
    lat.cols = std::max(0, std::min(64, static_cast<int>(cols)));
    lat.rows = std::max(0, std::min(64, static_cast<int>(rows)));
    lat.x0 = x0; lat.y0 = y0; lat.x1 = x1; lat.y1 = y1;
    lat.bindings.assign(static_cast<size_t>(lat.count()), {});
    lat.rest.clear();
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerLatticeInterp(
        JNIEnv*, jclass, jint id, jint interp, jint outside) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].lattice.interp = std::max(0, std::min(1, static_cast<int>(interp)));
    g.layers[id].lattice.outside = std::max(0, std::min(1, static_cast<int>(outside)));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLatticeBone(
        JNIEnv*, jclass, jint id, jint point, jint bone, jfloat weight) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Lattice& lat = g.layers[id].lattice;
    if (point < 0 || point >= lat.count()) return;
    if (static_cast<int>(lat.bindings.size()) != lat.count())
        lat.bindings.assign(static_cast<size_t>(lat.count()), {});
    auto& binds = lat.bindings[point];
    binds.erase(std::remove_if(binds.begin(), binds.end(),
                               [bone](const std::pair<int, float>& b) { return b.first == bone; }),
                binds.end());
    if (weight > 0.0f && bone >= 0) binds.emplace_back(bone, weight);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLatticePoint(
        JNIEnv*, jclass, jint id, jint point, jfloat x, jfloat y) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Lattice& lat = g.layers[id].lattice;
    if (point < 0 || point >= lat.count()) return;
    if (static_cast<int>(lat.rest.size()) != lat.count())
        lat.rest.assign(static_cast<size_t>(lat.count()), V2());
    lat.rest[point] = V2{x, y};
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clearLayerLattice(
        JNIEnv*, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].lattice = Lattice();
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_latticeInfo(
        JNIEnv* env, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return env->NewStringUTF("");
    const Lattice& lat = g.layers[id].lattice;
    std::ostringstream o;
    o << lat.cols << "|" << lat.rows << "|" << lat.x0 << "|" << lat.y0
      << "|" << lat.x1 << "|" << lat.y1 << "|" << lat.interp << "|" << lat.outside;
    for (int pi = 0; pi < lat.count(); ++pi) {
        o << "|" << pi << ":" << (pi < static_cast<int>(lat.rest.size()) ? 1 : 0);
        if (pi < static_cast<int>(lat.bindings.size())) {
            for (const auto& bind : lat.bindings[pi]) {
                o << "," << bind.first << ":" << bind.second;
            }
        }
    }
    return env->NewStringUTF(o.str().c_str());
}

// Set the lattice-mask weight of the nearest anchor (vertex-group masking).
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setAnchorMaskAt(
        JNIEnv*, jclass, jint id, jint frameIndex, jfloat x, jfloat y, jfloat mask) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return -1;
    if (frameIndex < 0 || frameIndex >= static_cast<int>(g.frames.size())) return -1;
    float best = 0.06f;
    int bestPath = -1, bestAnchor = -1;
    Frame& f = g.frames[frameIndex];
    for (int pi = 0; pi < static_cast<int>(f.paths.size()); ++pi) {
        if (f.paths[pi].layerId != id) continue;
        for (int ai = 0; ai < static_cast<int>(f.paths[pi].anchors.size()); ++ai) {
            const Anchor& a = f.paths[pi].anchors[ai];
            float d = std::hypot(a.pos.x - x, a.pos.y - y);
            if (d < best) { best = d; bestPath = pi; bestAnchor = ai; }
        }
    }
    if (bestPath < 0) return -1;
    f.paths[bestPath].anchors[bestAnchor].mask =
        std::max(0.0f, std::min(1.0f, static_cast<float>(mask)));
    return bestPath;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneFixedAngle(
        JNIEnv*, jclass, jint id, jint bone, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].fixedAngle = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneAngleControl(
        JNIEnv*, jclass, jint id, jint bone, jint parent, jfloat scale, jint delay) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    Bone& b = g.layers[id].bones[bone];
    if (parent == bone || parent >= static_cast<int>(g.layers[id].bones.size())) parent = -1;
    b.angleControlParent = parent;
    b.angleControlScale = scale;
    b.angleControlDelay = std::max(0, static_cast<int>(delay));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneLimits(
        JNIEnv*, jclass, jint id, jint bone, jfloat minAngle, jfloat maxAngle) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (minAngle > maxAngle) std::swap(minAngle, maxAngle);
    g.layers[id].bones[bone].minAngle = minAngle;
    g.layers[id].bones[bone].maxAngle = maxAngle;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneLocked(
        JNIEnv*, jclass, jint id, jint bone, jboolean locked) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    g.layers[id].bones[bone].locked = locked != JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneStrength(
        JNIEnv*, jclass, jint id, jint bone, jfloat strength) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    // Zero is allowed: a control bone drives actions without deforming art.
    g.layers[id].bones[bone].strength = std::max(0.0f, strength);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneChannelKey(
        JNIEnv*, jclass, jint id, jint bone, jint channel, jint frame, jfloat value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (channel < 0 || channel > 5) return;
    std::vector<Key>& keys = g.layers[id].bones[bone].keys[channel];
    for (Key& k : keys) {
        if (k.frame == frame) { k.value = value; return; }
    }
    Key k;
    k.frame = frame;
    k.value = value;
    keys.push_back(k);
    std::sort(keys.begin(), keys.end(),
        [](const Key& a, const Key& b) { return a.frame < b.frame; });
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneBaseValue(
        JNIEnv*, jclass, jint id, jint bone, jint channel, jfloat value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    Bone& b = g.layers[id].bones[bone];
    if (channel == 0) b.baseAngle = value;
    else if (channel == 1) b.baseX = value;
    else if (channel == 2) b.baseY = value;
    else if (channel == 3) b.baseScale = std::max(0.01f, value);
    else if (channel == 4) b.baseScaleX = value;
    else if (channel == 5) b.baseScaleY = value;
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneChannelValue(
        JNIEnv*, jclass, jint id, jint bone, jint channel, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0.0f;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return 0.0f;
    return boneValue(g.layers[id].bones[bone], channel, frame);
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneChannelHasKeys(
        JNIEnv*, jclass, jint id, jint bone, jint channel) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return JNI_FALSE;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return JNI_FALSE;
    if (channel < 0 || channel > 5) return JNI_FALSE;
    return g.layers[id].bones[bone].keys[channel].empty() ? JNI_FALSE : JNI_TRUE;
}

// ---------------------------------------------------------------------------
// Point animation: record the selected anchors' positions as keys.
// ---------------------------------------------------------------------------

// Rigid-binds every selected anchor to one bone of its skeleton owner.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_bindSelectedPoints(
        JNIEnv*, jclass, jint bone) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) continue;
        for (Anchor& a : p.anchors) {
            if (!a.selected || a.hidden) continue;
            if (a.uid <= 0) a.uid = nextAnchorUid++;
            PointTrack* tr = findPointTrack(g.layers[p.layerId], a.uid, true);
            if (tr) tr->bindings = {{bone, 1.0f}};
        }
    }
}

// Sets one anchor's binding by uid; -1 unbinds. Used by MCP clients that
// address points directly instead of selecting them on the canvas.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setPointBinding(
        JNIEnv*, jclass, jint id, jint uid, jint bone) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    PointTrack* tr = findPointTrack(g.layers[id], uid, bone >= 0);
    if (!tr) return;
    // point.bind is the rigid bind: one bone at full weight. point.weight is
    // the tool for mixing several.
    if (bone >= 0) tr->bindings = {{bone, 1.0f}};
    else tr->bindings.clear();
}

// Adds one bone to the selected points' weights; with two bones the weights
// normalize, so the joint bends smoothly instead of creasing.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addSelectedWeight(
        JNIEnv*, jclass, jint bone) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) continue;
        for (Anchor& a : p.anchors) {
            if (!a.selected || a.hidden) continue;
            PointTrack* tr = findPointTrack(g.layers[p.layerId], a.uid, true);
            if (!tr) continue;
            bool found = false;
            for (auto& bind : tr->bindings) {
                if (bind.first == bone) { bind.second += 1.0f; found = true; break; }
            }
            if (!found) tr->bindings.emplace_back(bone, 1.0f);
        }
    }
}

// Sets one bone's weight on an anchor (0 removes it), for weight editing from
// clients without a canvas selection.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setPointWeight(
        JNIEnv*, jclass, jint id, jint uid, jint bone, jfloat weight) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    PointTrack* tr = findPointTrack(g.layers[id], uid, weight > 0.0f);
    if (!tr) return;
    for (size_t i = 0; i < tr->bindings.size(); ++i) {
        if (tr->bindings[i].first != bone) continue;
        if (weight > 0.0f) tr->bindings[i].second = weight;
        else tr->bindings.erase(tr->bindings.begin() + i);
        return;
    }
    if (weight > 0.0f) tr->bindings.emplace_back(bone, weight);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_unbindSelectedPoints(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) continue;
        for (Anchor& a : p.anchors) {
            if (!a.selected || a.hidden) continue;
            PointTrack* tr = findPointTrack(g.layers[p.layerId], a.uid, false);
            if (tr) tr->bindings.clear();
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_recordPointKeys(
        JNIEnv*, jclass, jint frame, jboolean autoKey) {
    Frame& f = currentFrame();
    for (Path& p : f.paths) {
        if (p.layerId < 0 || p.layerId >= static_cast<int>(g.layers.size())) continue;
        Layer& l = g.layers[p.layerId];
        for (Anchor& a : p.anchors) {
            if (!a.selected || a.hidden) continue;
            // Anchors created by a split or merge get their id here, since
            // only this frame has them.
            if (a.uid <= 0) a.uid = nextAnchorUid++;
            // With auto-key off, only already animated anchors get new keys,
            // matching how layer channels behave.
            if (autoKey != JNI_TRUE && findPointTrack(l, a.uid) == nullptr) continue;
            setPointKey(l, a.uid, 0, frame, a.pos.x);
            setPointKey(l, a.uid, 1, frame, a.pos.y);
        }
    }
}

// Writes one point channel key directly (used by MCP clients).
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setPointChannelKey(
        JNIEnv*, jclass, jint id, jint uid, jint ch, jint frame, jfloat value) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    setPointKey(g.layers[id], uid, ch, frame, value);
}

// "anchorUid,channel,frame,easing" for every point key on a layer.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pointKeyString(
        JNIEnv* env, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return env->NewStringUTF("");
    std::ostringstream o;
    bool first = true;
    for (const PointTrack& t : g.layers[id].pointTracks) {
        for (int ch = 0; ch < 3; ++ch) {
            for (const Key& k : t.keys[ch]) {
                if (!first) o << ";";
                first = false;
                o << t.anchorUid << "," << ch << "," << k.frame << "," << k.interp;
            }
        }
    }
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_pointChannelValue(
        JNIEnv*, jclass, jint id, jint uid, jint ch, jint frame) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0.0f;
    if (ch < 0 || ch > 2) return 0.0f;
    const PointTrack* t = findPointTrack(g.layers[id], uid);
    if (!t) return 0.0f;
    return evalKeyTrack(t->keys[ch], 0.0f, frame);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removePointKeysAt(
        JNIEnv*, jclass, jint id, jint frame) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    for (PointTrack& t : g.layers[id].pointTracks) {
        for (int ch = 0; ch < 3; ++ch) {
            t.keys[ch].erase(std::remove_if(t.keys[ch].begin(), t.keys[ch].end(),
                [frame](const Key& k) { return k.frame == frame; }), t.keys[ch].end());
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removePointChannelKey(
        JNIEnv*, jclass, jint id, jint uid, jint ch, jint frame) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    removePointKey(g.layers[id], uid, ch, frame);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setPointKeyInterp(
        JNIEnv*, jclass, jint id, jint uid, jint ch, jint frame, jint interp) {
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    PointTrack* t = findPointTrack(g.layers[id], uid, false);
    if (!t || ch < 0 || ch > 2) return;
    for (Key& k : t->keys[ch]) {
        if (k.frame == frame) {
            k.interp = std::max(0, std::min(2, static_cast<int>(interp)));
            return;
        }
    }
}

// Anchor ids of one path, in order, so a client can address animated points.
JNIEXPORT jintArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_vectorAnchorUids(
        JNIEnv* env, jclass, jint pathId) {
    Frame& f = currentFrame();
    if (pathId < 0 || pathId >= static_cast<int>(f.paths.size()))
        return env->NewIntArray(0);
    const Path& p = f.paths[pathId];
    jintArray arr = env->NewIntArray(static_cast<jsize>(p.anchors.size()));
    if (!arr) return arr;
    std::vector<jint> uids;
    uids.reserve(p.anchors.size());
    for (const Anchor& a : p.anchors) uids.push_back(static_cast<jint>(a.uid));
    env->SetIntArrayRegion(arr, 0, static_cast<jsize>(uids.size()), uids.data());
    return arr;
}

// "bone,channel,frame,easing" for every bone key on a layer.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneKeyString(
        JNIEnv* env, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return env->NewStringUTF("");
    std::ostringstream o;
    bool first = true;
    const std::vector<Bone>& bones = g.layers[id].bones;
    for (int bi = 0; bi < static_cast<int>(bones.size()); ++bi) {
        for (int ch = 0; ch < 6; ++ch) {
            for (const Key& k : bones[bi].keys[ch]) {
                if (!first) o << ";";
                first = false;
                o << bi << "," << ch << "," << k.frame << "," << k.interp;
            }
        }
    }
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBoneKeyInterp(
        JNIEnv*, jclass, jint id, jint bone, jint channel, jint frame, jint interp) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (channel < 0 || channel > 5) return;
    for (Key& k : g.layers[id].bones[bone].keys[channel]) {
        if (k.frame == frame) {
            k.interp = std::max(0, std::min(2, static_cast<int>(interp)));
            return;
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeBoneChannelKey(
        JNIEnv*, jclass, jint id, jint bone, jint channel, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (channel < 0 || channel > 5) return;
    std::vector<Key>& keys = g.layers[id].bones[bone].keys[channel];
    keys.erase(std::remove_if(keys.begin(), keys.end(),
        [frame](const Key& k) { return k.frame == frame; }), keys.end());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeBoneKeysAt(
        JNIEnv*, jclass, jint id, jint bone, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    for (int ch = 0; ch < 6; ++ch) {
        std::vector<Key>& keys = g.layers[id].bones[bone].keys[ch];
        keys.erase(std::remove_if(keys.begin(), keys.end(),
            [frame](const Key& k) { return k.frame == frame; }), keys.end());
    }
}

// Mirror a layer around its origin, like Moho's Flip Layer.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerFlip(
        JNIEnv*, jclass, jint id, jboolean flipH, jboolean flipV) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].flipH = flipH != JNI_FALSE;
    g.layers[id].flipV = flipV != JNI_FALSE;
}

// Soft-focus radius in paper units; 0 turns it off.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerBlur(
        JNIEnv*, jclass, jint id, jfloat value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].blur = std::max(0.0f, std::min(0.1f, value));
}

// Motion smear length in frames (0..12); 0 turns it off.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerSmear(
        JNIEnv*, jclass, jint id, jint frames) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].smearFrames = std::max(0, std::min(12, static_cast<int>(frames)));
}

// Drop shadow: offset in paper units and opacity (0 turns it off).
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerShadow(
        JNIEnv*, jclass, jint id, jfloat x, jfloat y, jfloat opacity) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].shadowX = x;
    g.layers[id].shadowY = y;
    g.layers[id].shadowOpacity = std::max(0.0f, std::min(1.0f, opacity));
}

// Makes a layer a switch: its children become alternatives and the switch
// channel (channel 10) picks the visible one.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setSwitchLayer(
        JNIEnv*, jclass, jint id, jboolean enabled) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].isSwitch = enabled != JNI_FALSE;
}

// Mask role of a layer inside its group: 0 none, 1 add, 2 subtract.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerMask(
        JNIEnv*, jclass, jint id, jint mode) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].maskMode = std::max(0, std::min(2, static_cast<int>(mode)));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerMaskOptions(
        JNIEnv*, jclass, jint id, jboolean invisible, jboolean expand) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].maskInvisible = invisible != JNI_FALSE;
    g.layers[id].maskExpand = expand != JNI_FALSE;
}

// Base alpha of a group's mask: -1 no masking, 0 reveal all, 1 hide all.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setGroupMaskBase(
        JNIEnv*, jclass, jint id, jint base) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].maskBase = std::max(-1, std::min(1, static_cast<int>(base)));
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerWorldMatrix(
        JNIEnv* env, jclass, jint id, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()))
        return env->NewFloatArray(0);
    Aff m = layerWorldAff(id, frame);
    jfloat vals[6] = {m.a, m.b, m.c, m.d, m.e, m.f};
    jfloatArray arr = env->NewFloatArray(6);
    if (arr) env->SetFloatArrayRegion(arr, 0, 6, vals);
    return arr;
}

// ---------------------------------------------------------------------------
// Layer channel keys (animation). The timeline reads frames from here and the
// canvas writes edits back, so keying never has to walk the scene graph.
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerChannelKey(
        JNIEnv*, jclass, jint id, jint channel, jint frame, jfloat value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    setLayerKey(g.layers[id], channel, frame, value);
}

// Interpolation of one key: 0 smooth, 1 linear, 2 hold.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerKeyInterp(
        JNIEnv*, jclass, jint id, jint channel, jint frame, jint interp) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (channel < 0 || channel > CH_SCALE_Y) return;
    for (Key& k : channelKeys(g.layers[id], channel)) {
        if (k.frame == frame) {
            k.interp = std::max(0, std::min(2, static_cast<int>(interp)));
            return;
        }
    }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeLayerChannelKey(
        JNIEnv*, jclass, jint id, jint channel, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    removeLayerKey(g.layers[id], channel, frame);
}

// Moves every key of a layer (channels, bones and points) by [delta] frames,
// clamped at frame 0. Used by the Sequencer to retime a whole part.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_shiftLayerKeys(
        JNIEnv*, jclass, jint id, jint delta) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()) || delta == 0) return;
    Layer& l = g.layers[id];
    auto shift = [delta](std::vector<Key>& keys) {
        for (Key& k : keys) k.frame = std::max(0, k.frame + static_cast<int>(delta));
        normalizeKeys(keys);
    };
    for (int ch = 0; ch <= CH_SCALE_Y; ++ch) shift(channelKeys(l, ch));
    for (Bone& b : l.bones)
        for (int ch = 0; ch < 6; ++ch) shift(b.keys[ch]);
    for (PointTrack& tr : l.pointTracks)
        for (int ch = 0; ch < 3; ++ch) shift(tr.keys[ch]);
}

// Moves only the keys sitting on one frame, for dragging a key in the timeline.
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_shiftLayerKeysAt(
        JNIEnv*, jclass, jint id, jint from, jint delta) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()) || delta == 0) return;
    Layer& l = g.layers[id];
    auto shift = [from, delta](std::vector<Key>& keys) {
        bool touched = false;
        for (Key& k : keys) {
            if (k.frame != from) continue;
            k.frame = std::max(0, k.frame + static_cast<int>(delta));
            touched = true;
        }
        if (touched) normalizeKeys(keys);
    };
    for (int ch = 0; ch <= CH_SCALE_Y; ++ch) shift(channelKeys(l, ch));
    for (Bone& b : l.bones)
        for (int ch = 0; ch < 6; ++ch) shift(b.keys[ch]);
    for (PointTrack& tr : l.pointTracks)
        for (int ch = 0; ch < 3; ++ch) shift(tr.keys[ch]);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeLayerKeysAt(
        JNIEnv*, jclass, jint id, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    for (int ch = 0; ch <= CH_SCALE_Y; ++ch) removeLayerKey(g.layers[id], ch, frame);
    for (Bone& b : g.layers[id].bones)
        for (int ch = 0; ch < 6; ++ch) {
            b.keys[ch].erase(std::remove_if(b.keys[ch].begin(), b.keys[ch].end(),
                [frame](const Key& k) { return k.frame == frame; }), b.keys[ch].end());
        }
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clearLayerKeys(
        JNIEnv*, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    for (int ch = 0; ch <= CH_SCALE_Y; ++ch) channelKeys(g.layers[id], ch).clear();
    for (Bone& b : g.layers[id].bones)
        for (int ch = 0; ch < 6; ++ch) b.keys[ch].clear();
}

JNIEXPORT jboolean JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerChannelHasKeys(
        JNIEnv*, jclass, jint id, jint channel) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return JNI_FALSE;
    if (channel < 0 || channel > CH_SCALE_Y) return JNI_FALSE;
    return channelKeys(g.layers[id], channel).empty() ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerChannelValue(
        JNIEnv*, jclass, jint id, jint channel, jint frame) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0.0f;
    return layerChannel(g.layers[id], channel, frame);
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerBaseValue(
        JNIEnv*, jclass, jint id, jint channel) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0.0f;
    if (channel < 0 || channel > CH_SCALE_Y) return 0.0f;
    return channelBase(g.layers[id], channel);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerBaseValue(
        JNIEnv*, jclass, jint id, jint channel, jfloat value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (channel < 0 || channel > CH_SCALE_Y) return;
    if (channel == CH_SWITCH) g.layers[id].switchBase = static_cast<int>(std::lround(value));
    else if (channel == CH_BONE_SET)
        g.layers[id].boneSetBase = static_cast<int>(std::lround(value));
    else if (channel == CH_SCALE_X) g.layers[id].scaleXBase = value;
    else if (channel == CH_SCALE_Y) g.layers[id].scaleYBase = value;
    else g.layers[id].base[channel] = value;
    if (channel == CH_OPACITY)
        g.layers[id].opacity = std::max(0.0f, std::min(1.0f, value));
    if (channel == CH_VISIBLE) g.layers[id].visible = value >= 0.5f;
}

// "channel,frame;channel,frame;..." for every key on the layer. One JNI call
// per layer instead of one per timeline cell.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerKeyString(
        JNIEnv* env, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()))
        return env->NewStringUTF("");
    const Layer& l = g.layers[id];
    std::ostringstream o;
    bool first = true;
    for (int ch = 0; ch <= CH_SCALE_Y; ++ch) {
        for (const Key& k : channelKeys(l, ch)) {
            if (!first) o << ";";
            first = false;
            o << ch << "," << k.frame << "," << k.interp;
        }
    }
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerInfo(
        JNIEnv* env, jclass, jint id) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()))
        return env->NewStringUTF("");
    const Layer& l = g.layers[id];
    std::ostringstream o;
    o << l.name << "|" << (l.visible ? 1 : 0) << "|" << l.opacity << "|" << l.parent
      << "|" << (l.locked ? 1 : 0) << "|" << l.color
      << "|" << l.maskMode << "|" << (l.maskInvisible ? 1 : 0)
      << "|" << (l.maskExpand ? 1 : 0) << "|" << l.maskBase
      << "|" << (l.isSwitch ? 1 : 0)
      << "|" << l.bones.size()
      << "|" << (l.flipH ? 1 : 0) << "," << (l.flipV ? 1 : 0)
      << "|" << l.blur
      << "|" << l.smearFrames
      << "|" << l.blend
      << "|" << l.shadowX << "," << l.shadowY << "," << l.shadowOpacity
      << "|" << (l.dofImmune ? 1 : 0)
      << "|" << (l.frameByFrame ? 1 : 0)
      << "|" << (l.isParticle ? 1 : 0)
      << "|" << l.pRate << "," << l.pLifetime << "," << l.pSpeed << "," << l.pAngle
      << "," << l.pSpread << "," << l.pGravity << "," << l.pSize << ","
      << l.pColor << "," << l.pSeed
      << "|" << l.outlineWidth << "|" << l.outlineColor
      << "|" << (l.depthSort ? 1 : 0) << "|" << (l.distanceSort ? 1 : 0)
      << "|" << l.shadingAngle << "," << l.shadingOffset << ","
      << l.shadingBlur << "," << l.shadingColor
      << "|" << l.followLayer << "|" << l.followU
      << "|" << (l.followRotate ? 1 : 0)
      << "|" << (l.isImage ? 1 : 0)
      << "|" << l.followBoneLayer << "|" << l.followBone
      << "|" << (l.followLockX ? 1 : 0) << "|" << (l.followLockY ? 1 : 0)
      << "|" << l.noiseAmp << "|" << l.noiseInterval
      << "|" << l.rigidBoneLayer << "|" << l.rigidBone;
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerBlend(
        JNIEnv*, jclass, jint id, jint mode) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].blend = std::max(0, std::min(12, static_cast<int>(mode)));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerOutline(
        JNIEnv*, jclass, jint id, jfloat width, jint color) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    l.outlineWidth = std::max(0.0f, std::min(0.25f, width));
    l.outlineColor = color;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerDepthSort(
        JNIEnv*, jclass, jint id, jboolean depth, jboolean distance) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].depthSort = depth == JNI_TRUE;
    g.layers[id].distanceSort = distance == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerShading(
        JNIEnv*, jclass, jint id, jfloat angle, jfloat offset, jfloat blur,
        jint color) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    l.shadingAngle = angle;
    l.shadingOffset = std::max(0.0f, std::min(0.5f, offset));
    l.shadingBlur = std::max(0.0f, std::min(0.5f, blur));
    l.shadingColor = color;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerImage(
        JNIEnv*, jclass, jint id, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].isImage = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerFollow(
        JNIEnv*, jclass, jint id, jint layer, jfloat u, jboolean rotate) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    l.followLayer = (layer == id || layer < 0 ||
        layer >= static_cast<int>(g.layers.size())) ? -1 : layer;
    l.followU = std::max(0.0f, std::min(1.0f, u));
    l.followRotate = rotate == JNI_TRUE;
    l.followBoneLayer = -1;
    l.followBone = -1;
    l.rigidBoneLayer = -1;
    l.rigidBone = -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerFollowBone(
        JNIEnv*, jclass, jint id, jint layer, jint bone, jboolean rotate) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (layer < 0 || layer >= static_cast<int>(g.layers.size()) ||
        layer == id) {
        g.layers[id].followBoneLayer = -1;
        g.layers[id].followBone = -1;
        return;
    }
    if (bone < 0 || bone >= static_cast<int>(g.layers[layer].bones.size())) return;
    Layer& l = g.layers[id];
    l.followBoneLayer = layer;
    l.followBone = bone;
    l.followRotate = rotate == JNI_TRUE;
    l.followLayer = -1;
    l.rigidBoneLayer = -1;
    l.rigidBone = -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerFollowLocks(
        JNIEnv*, jclass, jint id, jboolean lockX, jboolean lockY) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].followLockX = lockX == JNI_TRUE;
    g.layers[id].followLockY = lockY == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerRigidBone(
        JNIEnv*, jclass, jint id, jint layer, jint bone) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    if (layer < 0 || layer >= static_cast<int>(g.layers.size()) || layer == id ||
        bone < 0 || bone >= static_cast<int>(g.layers[layer].bones.size())) {
        l.rigidBoneLayer = -1;
        l.rigidBone = -1;
        return;
    }
    l.rigidBoneLayer = layer;
    l.rigidBone = bone;
    // Rigid attachment and follow constraints are alternative rigs: the
    // last one set wins, as in Moho's layer dialog.
    l.followLayer = -1;
    l.followBoneLayer = -1;
    l.followBone = -1;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setBonePosScaleControl(
        JNIEnv*, jclass, jint id, jint bone, jint posParent, jfloat posScale,
        jint scaleParent, jfloat scaleScale) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    Bone& b = g.layers[id].bones[bone];
    int n = static_cast<int>(g.layers[id].bones.size());
    b.posControlParent = (posParent == bone || posParent >= n) ? -1 : posParent;
    b.posControlScale = posScale;
    b.scaleControlParent = (scaleParent == bone || scaleParent >= n) ? -1 : scaleParent;
    b.scaleControlScale = scaleScale;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerNoise(
        JNIEnv*, jclass, jint id, jfloat amp, jint interval) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].noiseAmp = std::max(0.0f, std::min(0.1f, amp));
    g.layers[id].noiseInterval = std::max(1, std::min(60, static_cast<int>(interval)));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerDofImmune(
        JNIEnv*, jclass, jint id, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].dofImmune = value == JNI_TRUE;
}

// "enabled|focusDepth|focusRange|focusBlur"
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_depthOfFieldInfo(JNIEnv* env, jclass) {
    std::ostringstream o;
    o << (g.dofEnabled ? 1 : 0) << "|" << g.focusDepth << "|" << g.focusRange
      << "|" << g.focusBlur;
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerFrameByFrame(
        JNIEnv*, jclass, jint id, jboolean value) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    g.layers[id].frameByFrame = value == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setParticleLayer(
        JNIEnv*, jclass, jint id, jboolean enabled) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    l.isParticle = enabled == JNI_TRUE;
    if (l.isParticle)
        l.pSeed = static_cast<int>(2654435761u *
            static_cast<uint32_t>(id + 1) + 1234567u);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setParticleSettings(
        JNIEnv*, jclass, jint id, jfloat rate, jfloat lifetime, jfloat speed,
        jfloat angle, jfloat spread, jfloat gravity, jfloat size, jint color) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    Layer& l = g.layers[id];
    l.pRate = std::max(0.1f, std::min(500.0f, rate));
    l.pLifetime = std::max(0.05f, std::min(60.0f, lifetime));
    l.pSpeed = std::max(0.0f, std::min(5.0f, speed));
    l.pAngle = angle;
    l.pSpread = std::max(0.0f, std::min(6.2831853f, spread));
    l.pGravity = std::max(-5.0f, std::min(5.0f, gravity));
    l.pSize = std::max(0.0005f, std::min(0.25f, size));
    l.pColor = color;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setDepthOfField(
        JNIEnv*, jclass, jboolean enabled, jfloat depth, jfloat range, jfloat blur) {
    g.dofEnabled = enabled == JNI_TRUE;
    g.focusDepth = depth;
    g.focusRange = std::max(0.001f, range);
    g.focusBlur = std::max(0.0f, std::min(0.25f, blur));
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerCompCount(JNIEnv*, jclass) {
    return static_cast<jint>(g.layerComps.size());
}

JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerCompInfo(
        JNIEnv* env, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.layerComps.size()))
        return env->NewStringUTF("");
    const Project::LayerComp& comp = g.layerComps[index];
    std::ostringstream o;
    o << comp.name << "|" << comp.names.size();
    return env->NewStringUTF(o.str().c_str());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_captureLayerComp(
        JNIEnv* env, jclass, jstring name) {
    ensureLayers();
    Project::LayerComp comp;
    if (name != nullptr) {
        const char* chars = env->GetStringUTFChars(name, nullptr);
        if (chars) {
            comp.name = chars;
            env->ReleaseStringUTFChars(name, chars);
        }
    }
    if (comp.name.empty())
        comp.name = "Comp " + std::to_string(g.layerComps.size() + 1);
    for (const Layer& l : g.layers) {
        comp.names.push_back(l.name);
        comp.visible.push_back(l.visible ? 1 : 0);
        comp.opacity.push_back(l.opacity);
    }
    g.layerComps.push_back(comp);
    return static_cast<jint>(g.layerComps.size()) - 1;
}

// Applies a comp by layer name; returns how many layers it matched.
JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_applyLayerComp(JNIEnv*, jclass, jint index) {
    ensureLayers();
    if (index < 0 || index >= static_cast<int>(g.layerComps.size())) return 0;
    const Project::LayerComp& comp = g.layerComps[index];
    int applied = 0;
    for (size_t e = 0; e < comp.names.size(); ++e) {
        for (Layer& l : g.layers) {
            if (l.name != comp.names[e]) continue;
            l.visible = comp.visible[e] != 0;
            l.base[CH_VISIBLE] = l.visible ? 1.0f : 0.0f;
            l.opacity = std::max(0.0f, std::min(1.0f, comp.opacity[e]));
            l.base[CH_OPACITY] = l.opacity;
            ++applied;
            break;
        }
    }
    return applied;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeLayerComp(JNIEnv*, jclass, jint index) {
    if (index < 0 || index >= static_cast<int>(g.layerComps.size())) return;
    g.layerComps.erase(g.layerComps.begin() + index);
}

JNIEXPORT jfloat JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_cameraShake(JNIEnv*, jclass) {
    return g.cameraShake;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setCameraShake(
        JNIEnv*, jclass, jfloat amplitude) {
    g.cameraShake = std::max(0.0f, std::min(0.5f, amplitude));
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerLocked(
        JNIEnv*, jclass, jint id, jboolean locked) {
    ensureLayers();
    if (id >= 0 && id < static_cast<int>(g.layers.size()))
        g.layers[id].locked = locked == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_setLayerColor(
        JNIEnv*, jclass, jint id, jint color) {
    ensureLayers();
    if (id >= 0 && id < static_cast<int>(g.layers.size()))
        g.layers[id].color = color;
}

// Frames where this layer owns at least one path or shape. Computed in one
// pass in C++ so the timeline does not walk the project per cell.
JNIEXPORT jintArray JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_layerContentFrames(
        JNIEnv* env, jclass, jint layerId) {
    std::vector<jint> out;
    for (int fi = 0; fi < static_cast<int>(g.frames.size()); ++fi) {
        const Frame& f = g.frames[fi];
        bool has = false;
        for (const Path& p : f.paths) if (p.layerId == layerId) { has = true; break; }
        if (!has) for (const Shape& s : f.shapes) if (s.layerId == layerId) { has = true; break; }
        if (has) out.push_back(static_cast<jint>(fi));
    }
    jintArray arr = env->NewIntArray(static_cast<jsize>(out.size()));
    if (!out.empty()) {
        env->SetIntArrayRegion(arr, 0, static_cast<jsize>(out.size()), out.data());
    }
    return arr;
}

// Action constraint on a bone: driver channel mapped onto an action range
// (Blender's Action constraint as used by the head-turn rigs).
JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addBoneActionConstraint(
        JNIEnv*, jclass, jint id, jint bone, jint action, jint channel,
        jfloat rangeMin, jfloat rangeMax, jint frameStart, jint frameEnd,
        jfloat influence) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return;
    if (action < 0 || action >= static_cast<int>(g.actions.size())) return;
    BoneActionConstraint ac;
    ac.action = action;
    ac.channel = std::max(0, std::min(5, static_cast<int>(channel)));
    ac.rangeMin = rangeMin;
    ac.rangeMax = rangeMax;
    ac.frameStart = std::max(0, static_cast<int>(frameStart));
    ac.frameEnd = std::max(ac.frameStart, static_cast<int>(frameEnd));
    ac.influence = std::max(0.0f, std::min(1.0f, influence));
    g.layers[id].bones[bone].actionCons.push_back(ac);
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_removeBoneActionConstraint(
        JNIEnv*, jclass, jint id, jint bone, jint index) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return 0;
    auto& vec = g.layers[id].bones[bone].actionCons;
    if (index < 0 || index >= static_cast<int>(vec.size()))
        return static_cast<jint>(vec.size());
    vec.erase(vec.begin() + index);
    return static_cast<jint>(vec.size());
}

JNIEXPORT jint JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneActionConstraintCount(
        JNIEnv*, jclass, jint id, jint bone) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size())) return 0;
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size())) return 0;
    return static_cast<jint>(g.layers[id].bones[bone].actionCons.size());
}

// One line per constraint: action|channel|min|max|start|end|influence.
JNIEXPORT jstring JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_boneActionConstraintInfo(
        JNIEnv* env, jclass, jint id, jint bone, jint index) {
    ensureLayers();
    if (id < 0 || id >= static_cast<int>(g.layers.size()))
        return env->NewStringUTF("");
    if (bone < 0 || bone >= static_cast<int>(g.layers[id].bones.size()))
        return env->NewStringUTF("");
    const auto& vec = g.layers[id].bones[bone].actionCons;
    if (index < 0 || index >= static_cast<int>(vec.size()))
        return env->NewStringUTF("");
    const BoneActionConstraint& ac = vec[index];
    std::ostringstream o;
    o << ac.action << "|" << ac.channel << "|" << ac.rangeMin << "|" << ac.rangeMax
      << "|" << ac.frameStart << "|" << ac.frameEnd << "|" << ac.influence;
    return env->NewStringUTF(o.str().c_str());
}

}  // extern "C"
