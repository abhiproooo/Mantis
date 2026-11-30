#include <jni.h>
#include <algorithm>
#include <cmath>
#include <vector>
#include <android/log.h>

namespace {

struct Point {
    float x;
    float y;
};

static float perpendicularDistance(const Point& p, const Point& a, const Point& b) {
    float dx = b.x - a.x;
    float dy = b.y - a.y;
    if (dx == 0.0f && dy == 0.0f) {
        return std::hypot(p.x - a.x, p.y - a.y);
    }
    float t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy);
    if (t < 0.0f) t = 0.0f;
    if (t > 1.0f) t = 1.0f;
    float px = a.x + t * dx;
    float py = a.y + t * dy;
    return std::hypot(p.x - px, p.y - py);
}

static void rdp(const std::vector<Point>& pts, int first, int last, float epsilon,
                std::vector<int>& keep) {
    if (last <= first + 1) return;
    float maxDist = 0.0f;
    int index = -1;
    for (int i = first + 1; i < last; ++i) {
        float d = perpendicularDistance(pts[i], pts[first], pts[last]);
        if (d > maxDist) {
            maxDist = d;
            index = i;
        }
    }
    if (maxDist > epsilon && index > 0) {
        keep.push_back(index);
        rdp(pts, first, index, epsilon, keep);
        rdp(pts, index, last, epsilon, keep);
    }
}

static std::vector<Point> readPoints(JNIEnv* env, jfloatArray array) {
    jsize size = env->GetArrayLength(array);
    std::vector<Point> pts;
    pts.reserve(size / 2);
    jfloat* raw = env->GetFloatArrayElements(array, nullptr);
    for (jsize i = 0; i + 1 < size; i += 2) {
        pts.push_back({raw[i], raw[i + 1]});
    }
    env->ReleaseFloatArrayElements(array, raw, JNI_ABORT);
    return pts;
}

}  // namespace

extern "C" {

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeVector_nativeSimplify(
        JNIEnv* env, jclass, jfloatArray points, jfloat tolerance) {
    std::vector<Point> pts = readPoints(env, points);
    if (pts.size() < 3) return points;

    std::vector<int> keep;
    keep.push_back(0);
    rdp(pts, 0, static_cast<int>(pts.size()) - 1, tolerance, keep);
    keep.push_back(static_cast<int>(pts.size()) - 1);

    std::vector<jfloat> out;
    out.reserve(keep.size() * 2);
    for (int idx : keep) {
        out.push_back(pts[idx].x);
        out.push_back(pts[idx].y);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeVector_nativeBounds(
        JNIEnv* env, jclass, jfloatArray points) {
    std::vector<Point> pts = readPoints(env, points);
    jfloat bounds[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    if (!pts.empty()) {
        bounds[0] = bounds[2] = pts[0].x;
        bounds[1] = bounds[3] = pts[0].y;
        for (const Point& p : pts) {
            if (p.x < bounds[0]) bounds[0] = p.x;
            if (p.y < bounds[1]) bounds[1] = p.y;
            if (p.x > bounds[2]) bounds[2] = p.x;
            if (p.y > bounds[3]) bounds[3] = p.y;
        }
    }
    jfloatArray result = env->NewFloatArray(4);
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, 4, bounds);
    return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_mantis_animation_nativebridge_NativeVector_nativeInterpolate(
        JNIEnv* env, jclass, jfloatArray a, jfloatArray b, jfloat t) {
    std::vector<Point> pa = readPoints(env, a);
    std::vector<Point> pb = readPoints(env, b);
    size_t count = std::min(pa.size(), pb.size());
    std::vector<jfloat> out;
    out.reserve(count * 2);
    float clamped = t < 0.0f ? 0.0f : (t > 1.0f ? 1.0f : t);
    for (size_t i = 0; i < count; ++i) {
        out.push_back(pa[i].x + (pb[i].x - pa[i].x) * clamped);
        out.push_back(pa[i].y + (pb[i].y - pa[i].y) * clamped);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (result != nullptr && !out.empty()) {
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    }
    return result;
}

}  // extern "C"
