#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <sstream>
#include <string>
#include <vector>

namespace {

struct Pt { float x; float y; };

struct Shape {
    int type = 0;              // 0 stroke, 1 line, 2 rect, 3 ellipse, 4 text, 5 fill
    int color = 0xFF000000;
    float width = 0.005f;
    bool fill = false;
    std::vector<Pt> pts;
    std::string text;
    float size = 0.07f;
};

struct Frame {
    std::vector<Shape> shapes;
    long durationMs = 83;
};

struct Project {
    std::string name = "Untitled";
    int width = 1280;
    int height = 720;
    int fps = 12;
    std::vector<Frame> frames;
    int current = 0;
    int selected = -1;
    std::vector<Shape> clipboard;
    bool ruler = false;
    int background = 0xFFFFFFFF;
};

Project g;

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

std::vector<Pt> simplify(const std::vector<Pt>& pts) {
    if (pts.size() < 3) return pts;
    std::vector<int> keep;
    keep.push_back(0);
    simplifyRdp(pts, 0, static_cast<int>(pts.size()) - 1, 0.003f, keep);
    keep.push_back(static_cast<int>(pts.size()) - 1);
    std::sort(keep.begin(), keep.end());
    keep.erase(std::unique(keep.begin(), keep.end()), keep.end());
    std::vector<Pt> out;
    for (int i : keep) out.push_back(pts[i]);
    return out;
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

std::string sanitize(const std::string& s) {
    std::string out;
    for (char c : s) out.push_back((c == ';' || c == '|') ? '_' : c);
    if (out.empty()) out = "Untitled";
    return out;
}

Frame& currentFrame() {
    if (g.frames.empty()) g.frames.push_back(Frame());
    g.current = std::max(0, std::min(g.current, static_cast<int>(g.frames.size()) - 1));
    return g.frames[g.current];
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
        default:
            break; // text is stored but not rasterized yet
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

std::string frameSvg(const Frame& frame) {
    std::ostringstream o;
    o << "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " << g.width << " " << g.height
      << "\"><rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>";
    for (const Shape& s : frame.shapes) o << shapeSvg(s, g.width, g.height);
    o << "</svg>";
    return o.str();
}

std::string serialize() {
    std::ostringstream o;
    o << "MANTIS1;" << sanitize(g.name) << ";" << g.width << ";" << g.height << ";" << g.fps << ";F" << g.frames.size() << ";";
    for (const Frame& f : g.frames) {
        o << "D" << f.durationMs << ";S" << f.shapes.size() << ";";
        for (const Shape& s : f.shapes) {
            o << "Y" << s.type << "," << s.color << "," << s.width << "," << (s.fill ? 1 : 0)
              << "," << s.pts.size();
            for (const Pt& p : s.pts) o << "," << p.x << "," << p.y;
            if (s.type == 4) o << "," << sanitize(s.text);
            o << ";";
        }
    }
    return o.str();
}

void load(const std::string& data) {
    std::vector<std::string> t = split(data, ';');
    if (t.size() < 6 || t[0] != "MANTIS1") return;
    Project next;
    next.name = t[1];
    next.width = std::atoi(t[2].c_str());
    next.height = std::atoi(t[3].c_str());
    next.fps = std::atoi(t[4].c_str());
    int frameCount = std::atoi(t[5].substr(1).c_str());
    size_t index = 6;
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
            if (s.type == 4 && p.size() > 5 + static_cast<size_t>(n) * 2) s.text = p[5 + n * 2];
            f.shapes.push_back(s);
        }
        next.frames.push_back(f);
    }
    if (next.frames.empty()) next.frames.push_back(Frame());
    g = next;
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
    g.frames.push_back(Frame());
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
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addFrame(JNIEnv*, jclass) {
    g.frames.insert(g.frames.begin() + g.current + 1, Frame());
    ++g.current;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_duplicateFrame(JNIEnv*, jclass) {
    g.frames.insert(g.frames.begin() + g.current + 1, g.frames[g.current]);
    ++g.current;
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_deleteFrame(JNIEnv*, jclass) {
    if (g.frames.size() <= 1) return;
    g.frames.erase(g.frames.begin() + g.current);
    g.current = std::max(0, g.current - 1);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addStroke(
        JNIEnv* env, jclass, jfloatArray points, jint color, jfloat width) {
    Shape s;
    s.type = 0; s.color = color; s.width = width;
    s.pts = simplify(pointsFromArray(env, points));
    currentFrame().shapes.push_back(s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addLine(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width) {
    Shape s;
    s.type = 1; s.color = color; s.width = width;
    s.pts = {{x1, y1}, {x2, y2}};
    currentFrame().shapes.push_back(s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addRect(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width, jboolean fill) {
    Shape s;
    s.type = 2; s.color = color; s.width = width; s.fill = fill == JNI_TRUE;
    s.pts = {{x1, y1}, {x2, y2}};
    currentFrame().shapes.push_back(s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addEllipse(
        JNIEnv*, jclass, jfloat x1, jfloat y1, jfloat x2, jfloat y2, jint color, jfloat width, jboolean fill) {
    Shape s;
    s.type = 3; s.color = color; s.width = width; s.fill = fill == JNI_TRUE;
    s.pts = {{x1, y1}, {x2, y2}};
    currentFrame().shapes.push_back(s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_addText(
        JNIEnv* env, jclass, jstring text, jfloat x, jfloat y, jfloat size, jint color) {
    const char* chars = env->GetStringUTFChars(text, nullptr);
    Shape s;
    s.type = 4; s.color = color; s.size = size; s.text = chars ? chars : "";
    s.pts = {{x, y}};
    currentFrame().shapes.push_back(s);
    if (chars) env->ReleaseStringUTFChars(text, chars);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_fill(JNIEnv*, jclass, jint color) {
    Shape s;
    s.type = 5; s.color = color; s.fill = true;
    Frame& f = currentFrame();
    f.shapes.insert(f.shapes.begin(), s);
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_undo(JNIEnv*, jclass) {
    Frame& f = currentFrame();
    if (!f.shapes.empty()) f.shapes.pop_back();
}

JNIEXPORT void JNICALL
Java_com_mantis_animation_nativebridge_NativeEngine_clear(JNIEnv*, jclass) {
    currentFrame().shapes.clear();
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
    std::vector<uint32_t> tmp(static_cast<size_t>(w * h), static_cast<uint32_t>(g.background));
    if (g.ruler) {
        for (int i = 1; i < 10; ++i) {
            int x = w * i / 10, y = h * i / 10;
            for (int k = 0; k < h; ++k) blend(&tmp[static_cast<size_t>(k * w + x)], 0x22000000);
            for (int k = 0; k < w; ++k) blend(&tmp[static_cast<size_t>(y * w + k)], 0x22000000);
        }
    }
    for (const Shape& s : g.frames[index].shapes) drawShape(tmp.data(), w, h, s);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) px[y * stride + x] = tmp[static_cast<size_t>(y * w + x)];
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
    currentFrame().shapes.push_back(s);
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

}  // extern "C"
