// SVG subset parser for Mantis. See svg_import.h for what is supported.
#include "svg_import.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <map>

namespace svgimp {
namespace {

const float kPi = 3.14159265358979323846f;

float clampf(float v, float lo, float hi) { return std::max(lo, std::min(hi, v)); }

std::string lower(std::string s) {
    for (char& c : s) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return s;
}

std::string trim(const std::string& s) {
    size_t a = 0, b = s.size();
    while (a < b && std::isspace(static_cast<unsigned char>(s[a]))) ++a;
    while (b > a && std::isspace(static_cast<unsigned char>(s[b - 1]))) --b;
    return s.substr(a, b - a);
}

// ---------------------------------------------------------------------------
// 2D affine matrix, same layout as the engine: x' = a x + c y + e
// ---------------------------------------------------------------------------
struct Mat {
    float a = 1, b = 0, c = 0, d = 1, e = 0, f = 0;

    V2 apply(V2 p) const { return {a * p.x + c * p.y + e, b * p.x + d * p.y + f}; }
    V2 applyVector(V2 v) const { return {a * v.x + c * v.y, b * v.x + d * v.y}; }
    float det() const { return a * d - b * c; }
};

// m then n: n is applied first.
Mat mul(const Mat& m, const Mat& n) {
    Mat r;
    r.a = m.a * n.a + m.c * n.b;
    r.b = m.b * n.a + m.d * n.b;
    r.c = m.a * n.c + m.c * n.d;
    r.d = m.b * n.c + m.d * n.d;
    r.e = m.a * n.e + m.c * n.f + m.e;
    r.f = m.b * n.e + m.d * n.f + m.f;
    return r;
}

// ---------------------------------------------------------------------------
// Tag tokenizer
// ---------------------------------------------------------------------------
struct Tag {
    std::string name;
    bool closing = false;
    bool selfClosing = false;
    std::vector<std::pair<std::string, std::string>> attrs;
    std::string text; // contents of <style>

    std::string attr(const std::string& key) const {
        for (const auto& kv : attrs)
            if (kv.first == key) return kv.second;
        return std::string();
    }
    bool has(const std::string& key) const {
        for (const auto& kv : attrs)
            if (kv.first == key) return true;
        return false;
    }
};

size_t tagEnd(const std::string& s, size_t from) {
    char quote = 0;
    for (size_t i = from; i < s.size(); ++i) {
        char c = s[i];
        if (quote) {
            if (c == quote) quote = 0;
        } else if (c == '"' || c == '\'') {
            quote = c;
        } else if (c == '>') {
            return i;
        }
    }
    return std::string::npos;
}

std::vector<Tag> tokenize(const std::string& s) {
    std::vector<Tag> tags;
    size_t i = 0;
    while (i < s.size()) {
        size_t lt = s.find('<', i);
        if (lt == std::string::npos) break;
        if (s.compare(lt, 4, "<!--") == 0) {
            size_t e = s.find("-->", lt + 4);
            i = e == std::string::npos ? s.size() : e + 3;
            continue;
        }
        if (s.compare(lt, 2, "<?") == 0) {
            size_t e = s.find("?>", lt + 2);
            i = e == std::string::npos ? s.size() : e + 2;
            continue;
        }
        if (s.compare(lt, 9, "<!DOCTYPE") == 0 || s.compare(lt, 2, "<!") == 0) {
            size_t e = s.find('>', lt + 2);
            i = e == std::string::npos ? s.size() : e + 1;
            continue;
        }
        size_t gt = tagEnd(s, lt + 1);
        if (gt == std::string::npos) break;

        Tag tag;
        size_t p = lt + 1;
        auto skipWs = [&]() {
            while (p < gt && std::isspace(static_cast<unsigned char>(s[p]))) ++p;
        };
        skipWs();
        if (p < gt && s[p] == '/') { tag.closing = true; ++p; }
        skipWs();
        size_t nameStart = p;
        while (p < gt && !std::isspace(static_cast<unsigned char>(s[p])) &&
               s[p] != '/' && s[p] != '>') {
            ++p;
        }
        tag.name = lower(s.substr(nameStart, p - nameStart));

        while (p < gt) {
            skipWs();
            if (p < gt && s[p] == '/') { tag.selfClosing = true; ++p; continue; }
            size_t keyStart = p;
            while (p < gt && !std::isspace(static_cast<unsigned char>(s[p])) &&
                   s[p] != '=' && s[p] != '>' && s[p] != '/') {
                ++p;
            }
            if (p == keyStart) { ++p; continue; }
            std::string key = lower(s.substr(keyStart, p - keyStart));
            skipWs();
            std::string value;
            if (p < gt && s[p] == '=') {
                ++p;
                skipWs();
                if (p < gt && (s[p] == '"' || s[p] == '\'')) {
                    char q = s[p++];
                    size_t vStart = p;
                    while (p < gt && s[p] != q) ++p;
                    value = s.substr(vStart, p - vStart);
                    if (p < gt) ++p;
                } else {
                    size_t vStart = p;
                    while (p < gt && !std::isspace(static_cast<unsigned char>(s[p])) && s[p] != '>') ++p;
                    value = s.substr(vStart, p - vStart);
                }
            }
            tag.attrs.emplace_back(key, value);
        }

        // <style> contents are text, not tags; capture them here.
        if (!tag.closing && tag.name == "style") {
            size_t textStart = gt + 1;
            size_t close = s.find("</style", textStart);
            if (close != std::string::npos) {
                tag.text = s.substr(textStart, close - textStart);
                gt = s.find('>', close);
                if (gt == std::string::npos) gt = s.size() - 1;
            }
        }
        tags.push_back(tag);
        i = gt + 1;
    }
    return tags;
}

// ---------------------------------------------------------------------------
// Style properties (inherited values, presentation attributes, CSS, inline)
// ---------------------------------------------------------------------------
struct StyleProps {
    bool hasFill = false;
    bool hasStroke = false;
    bool hasStrokeWidth = false;
    bool hasFillOpacity = false;
    bool hasStrokeOpacity = false;
    std::string fill;
    std::string stroke;
    float strokeWidth = 1.0f;
    float fillOpacity = 1.0f;
    float strokeOpacity = 1.0f;
    float opacity = 1.0f; // accumulated from group opacity
};

void applyDecl(const std::string& propRaw, const std::string& valRaw, StyleProps& out) {
    std::string prop = lower(trim(propRaw));
    std::string val = trim(valRaw);
    if (prop == "fill") { out.hasFill = true; out.fill = val; }
    else if (prop == "stroke") { out.hasStroke = true; out.stroke = val; }
    else if (prop == "stroke-width") {
        out.hasStrokeWidth = true;
        out.strokeWidth = static_cast<float>(std::atof(val.c_str()));
    } else if (prop == "fill-opacity") {
        out.hasFillOpacity = true;
        out.fillOpacity = clampf(static_cast<float>(std::atof(val.c_str())), 0.0f, 1.0f);
    } else if (prop == "stroke-opacity") {
        out.hasStrokeOpacity = true;
        out.strokeOpacity = clampf(static_cast<float>(std::atof(val.c_str())), 0.0f, 1.0f);
    }
}

void applyInlineStyle(const std::string& style, StyleProps& out) {
    size_t i = 0;
    while (i < style.size()) {
        size_t semi = style.find(';', i);
        std::string decl = style.substr(i, semi == std::string::npos ? std::string::npos : semi - i);
        size_t colon = decl.find(':');
        if (colon != std::string::npos)
            applyDecl(decl.substr(0, colon), decl.substr(colon + 1), out);
        if (semi == std::string::npos) break;
        i = semi + 1;
    }
}

// Only class selectors are needed for typical exported artwork.
std::map<std::string, StyleProps> parseCss(const std::string& css) {
    std::map<std::string, StyleProps> rules;
    size_t i = 0;
    while (i < css.size()) {
        size_t open = css.find('{', i);
        if (open == std::string::npos) break;
        size_t close = css.find('}', open);
        if (close == std::string::npos) break;
        std::string selectors = css.substr(i, open - i);
        std::string body = css.substr(open + 1, close - open - 1);
        // Comments may sit in the selector text.
        size_t c;
        while ((c = selectors.find("/*")) != std::string::npos) {
            size_t e = selectors.find("*/", c);
            selectors.erase(c, (e == std::string::npos ? selectors.size() : e + 2) - c);
        }
        StyleProps props;
        size_t p = 0;
        while (p < body.size()) {
            size_t semi = body.find(';', p);
            std::string decl = body.substr(p, semi == std::string::npos ? std::string::npos : semi - p);
            size_t colon = decl.find(':');
            if (colon != std::string::npos)
                applyDecl(decl.substr(0, colon), decl.substr(colon + 1), props);
            if (semi == std::string::npos) break;
            p = semi + 1;
        }
        size_t k = 0;
        while (k < selectors.size()) {
            size_t comma = selectors.find(',', k);
            std::string sel = trim(selectors.substr(
                k, comma == std::string::npos ? std::string::npos : comma - k));
            if (!sel.empty()) rules[sel] = props;
            if (comma == std::string::npos) break;
            k = comma + 1;
        }
        i = close + 1;
    }
    return rules;
}

// ---------------------------------------------------------------------------
// Colours
// ---------------------------------------------------------------------------
int hexDigit(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    return c - 'A' + 10;
}

unsigned parseColor(const std::string& raw, float alpha) {
    std::string v = lower(trim(raw));
    if (v.empty() || v == "none" || v == "transparent") return 0;
    unsigned rgb = 0x000000u;
    unsigned a8 = 255;
    if (v[0] == '#') {
        std::string hex = v.substr(1);
        if (hex.size() >= 6) {
            rgb = (hexDigit(hex[0]) << 20) | (hexDigit(hex[1]) << 16) |
                  (hexDigit(hex[2]) << 12) | (hexDigit(hex[3]) << 8) |
                  (hexDigit(hex[4]) << 4) | hexDigit(hex[5]);
            if (hex.size() >= 8) a8 = (hexDigit(hex[6]) << 4) | hexDigit(hex[7]);
        } else if (hex.size() >= 3) {
            int r = hexDigit(hex[0]), g = hexDigit(hex[1]), b = hexDigit(hex[2]);
            rgb = (r * 17) << 16 | (g * 17) << 8 | (b * 17);
        }
    } else if (v.rfind("rgb", 0) == 0) {
        size_t open = v.find('(');
        size_t close = v.find(')', open == std::string::npos ? 0 : open);
        if (open != std::string::npos && close != std::string::npos) {
            std::string inner = v.substr(open + 1, close - open - 1);
            for (char& c : inner) if (c == ',') c = ' ';
            int comp[4] = {0, 0, 0, -1};
            int n = 0;
            size_t p = 0;
            while (n < 4 && p < inner.size()) {
                while (p < inner.size() && std::isspace(static_cast<unsigned char>(inner[p]))) ++p;
                if (p >= inner.size()) break;
                size_t start = p;
                while (p < inner.size() && !std::isspace(static_cast<unsigned char>(inner[p]))) ++p;
                std::string token = inner.substr(start, p - start);
                if (!token.empty() && token.back() == '%')
                    comp[n] = static_cast<int>(std::atof(token.substr(0, token.size() - 1).c_str()) * 2.55f + 0.5f);
                else if (n < 3)
                    comp[n] = static_cast<int>(std::atof(token.c_str()) + 0.5f);
                else
                    comp[n] = static_cast<int>(std::atof(token.c_str()) * 255.0f + 0.5f);
                ++n;
            }
            rgb = (static_cast<unsigned>(comp[0] & 0xFF) << 16) |
                  (static_cast<unsigned>(comp[1] & 0xFF) << 8) |
                  static_cast<unsigned>(comp[2] & 0xFF);
            if (n > 3) a8 = static_cast<unsigned>(comp[3] & 0xFF);
        }
    } else if (v.rfind("url(", 0) == 0) {
        // Gradient reference. Gradients are not supported yet; a neutral grey
        // keeps the shape visible instead of silently disappearing.
        rgb = 0x808080u;
    } else {
        static const std::map<std::string, unsigned> named = {
            {"black", 0x000000u}, {"white", 0xFFFFFFu}, {"red", 0xFF0000u},
            {"green", 0x008000u}, {"blue", 0x0000FFu}, {"yellow", 0xFFFF00u},
            {"cyan", 0x00FFFFu}, {"aqua", 0x00FFFFu}, {"magenta", 0xFF00FFu},
            {"fuchsia", 0xFF00FFu}, {"gray", 0x808080u}, {"grey", 0x808080u},
            {"silver", 0xC0C0C0u}, {"maroon", 0x800000u}, {"olive", 0x808000u},
            {"lime", 0x00FF00u}, {"teal", 0x008080u}, {"navy", 0x000080u},
            {"purple", 0x800080u}, {"orange", 0xFFA500u}, {"pink", 0xFFC0CBu},
            {"brown", 0xA52A2Au}, {"gold", 0xFFD700u}, {"darkgray", 0xA9A9A9u},
            {"darkgrey", 0xA9A9A9u}, {"lightgray", 0xD3D3D3u},
            {"lightgrey", 0xD3D3D3u}
        };
        auto it = named.find(v);
        if (it != named.end()) rgb = it->second;
    }
    unsigned a = static_cast<unsigned>(clampf(alpha, 0.0f, 1.0f) *
        static_cast<float>(a8) + 0.5f);
    return ((a & 0xFF) << 24) | (rgb & 0xFFFFFFu);
}

// ---------------------------------------------------------------------------
// Transform lists
// ---------------------------------------------------------------------------
std::vector<float> numberList(const std::string& s) {
    std::vector<float> out;
    size_t i = 0;
    while (i < s.size()) {
        while (i < s.size() && (std::isspace(static_cast<unsigned char>(s[i])) || s[i] == ',')) ++i;
        if (i >= s.size()) break;
        size_t start = i;
        if (s[i] == '-' || s[i] == '+') ++i;
        bool digits = false;
        while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; digits = true; }
        if (i < s.size() && s[i] == '.') {
            ++i;
            while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; digits = true; }
        }
        if (digits && i < s.size() && (s[i] == 'e' || s[i] == 'E')) {
            size_t save = i;
            ++i;
            if (i < s.size() && (s[i] == '-' || s[i] == '+')) ++i;
            bool exp = false;
            while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; exp = true; }
            if (!exp) i = save;
        }
        if (!digits) { ++i; continue; }
        out.push_back(static_cast<float>(std::atof(s.substr(start, i - start).c_str())));
    }
    return out;
}

Mat parseTransform(const std::string& text) {
    Mat m;
    size_t i = 0;
    while (i < text.size()) {
        size_t open = text.find('(', i);
        if (open == std::string::npos) break;
        size_t close = text.find(')', open);
        if (close == std::string::npos) break;
        std::string name = lower(trim(text.substr(i, open - i)));
        std::vector<float> v = numberList(text.substr(open + 1, close - open - 1));
        Mat t;
        if (name == "matrix" && v.size() >= 6) {
            t.a = v[0]; t.b = v[1]; t.c = v[2]; t.d = v[3]; t.e = v[4]; t.f = v[5];
        } else if (name == "translate" && !v.empty()) {
            t.e = v[0];
            t.f = v.size() > 1 ? v[1] : 0.0f;
        } else if (name == "scale" && !v.empty()) {
            t.a = v[0];
            t.d = v.size() > 1 ? v[1] : v[0];
        } else if (name == "rotate" && !v.empty()) {
            float rad = v[0] * kPi / 180.0f;
            Mat r;
            r.a = std::cos(rad); r.b = std::sin(rad);
            r.c = -std::sin(rad); r.d = std::cos(rad);
            if (v.size() >= 3) {
                Mat to, back;
                to.e = v[1]; to.f = v[2];
                back.e = -v[1]; back.f = -v[2];
                t = mul(mul(to, r), back);
            } else {
                t = r;
            }
        } else if (name == "skewx" && !v.empty()) {
            t.c = std::tan(v[0] * kPi / 180.0f);
        } else if (name == "skewy" && !v.empty()) {
            t.b = std::tan(v[0] * kPi / 180.0f);
        }
        m = mul(m, t);
        i = close + 1;
    }
    return m;
}

// ---------------------------------------------------------------------------
// Path building
// ---------------------------------------------------------------------------
Anchor makeAnchor(V2 p) {
    Anchor a;
    a.pos = p;
    return a;
}

float length(V2 v) { return std::sqrt(v.x * v.x + v.y * v.y); }

void computeSmooth(Path& p) {
    for (size_t i = 0; i < p.anchors.size(); ++i) {
        Anchor& a = p.anchors[i];
        float li = length(a.in), lo = length(a.out);
        if (li < 1e-5f || lo < 1e-5f) { a.smooth = false; continue; }
        float dot = (a.in.x * a.out.x + a.in.y * a.out.y) / (li * lo);
        a.smooth = dot < -0.9f;
    }
}

struct SubPathBuilder {
    std::vector<Path>& out;
    Path cur;
    V2 start;
    V2 cursor;

    explicit SubPathBuilder(std::vector<Path>& sink) : out(sink) {}

    void moveTo(V2 p) {
        flush();
        cur = Path();
        cur.anchors.push_back(makeAnchor(p));
        start = cursor = p;
    }

    void lineTo(V2 p) {
        if (cur.anchors.empty()) moveTo(p);
        else { cur.anchors.push_back(makeAnchor(p)); cursor = p; }
    }

    void curveTo(V2 c1, V2 c2, V2 p) {
        if (cur.anchors.empty()) moveTo(c1);
        cur.anchors.back().out = {c1.x - cur.anchors.back().pos.x, c1.y - cur.anchors.back().pos.y};
        Anchor a = makeAnchor(p);
        a.in = {c2.x - p.x, c2.y - p.y};
        cur.anchors.push_back(a);
        cursor = p;
    }

    void close() {
        if (cur.anchors.size() > 1) {
            cur.closed = true;
            Anchor& first = cur.anchors.front();
            Anchor& last = cur.anchors.back();
            if (length({last.pos.x - first.pos.x, last.pos.y - first.pos.y}) < 1e-4f) {
                // The closing segment ended exactly on the start point; fold its
                // incoming handle into the first anchor instead of duplicating it.
                first.in = last.in;
                cur.anchors.pop_back();
            }
            finish();
        }
        cursor = start;
    }

    void flush() {
        finish();
    }

    void finish() {
        if (cur.anchors.size() > 1) {
            computeSmooth(cur);
            out.push_back(cur);
        }
        cur = Path();
    }
};

struct PathScanner {
    const std::string& s;
    size_t i = 0;
    explicit PathScanner(const std::string& src) : s(src) {}

    void skip() {
        while (i < s.size() && (std::isspace(static_cast<unsigned char>(s[i])) || s[i] == ',')) ++i;
    }
    bool atEnd() { skip(); return i >= s.size(); }
    bool command(char& c) {
        skip();
        if (i < s.size() && std::isalpha(static_cast<unsigned char>(s[i]))) { c = s[i++]; return true; }
        return false;
    }
    bool number(float& out) {
        skip();
        size_t start = i;
        if (i < s.size() && (s[i] == '-' || s[i] == '+')) ++i;
        bool digits = false;
        while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; digits = true; }
        if (i < s.size() && s[i] == '.') {
            ++i;
            while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; digits = true; }
        }
        if (!digits) { i = start; return false; }
        if (i < s.size() && (s[i] == 'e' || s[i] == 'E')) {
            size_t save = i;
            ++i;
            if (i < s.size() && (s[i] == '-' || s[i] == '+')) ++i;
            bool exp = false;
            while (i < s.size() && std::isdigit(static_cast<unsigned char>(s[i]))) { ++i; exp = true; }
            if (!exp) i = save;
        }
        out = static_cast<float>(std::atof(s.substr(start, i - start).c_str()));
        return true;
    }
};

V2 add(V2 a, V2 b) { return {a.x + b.x, a.y + b.y}; }
V2 sub(V2 a, V2 b) { return {a.x - b.x, a.y - b.y}; }
V2 scal(V2 a, float k) { return {a.x * k, a.y * k}; }

// Elliptical arc, endpoint parameterisation from the SVG spec, emitted as
// cubic segments of at most 90 degrees.
void arcTo(SubPathBuilder& b, V2 from, float rx, float ry, float rotation,
           bool largeArc, bool sweep, V2 to) {
    if (rx == 0.0f || ry == 0.0f) { b.lineTo(to); return; }
    rx = std::fabs(rx);
    ry = std::fabs(ry);
    float phi = rotation * kPi / 180.0f;
    float cosPhi = std::cos(phi), sinPhi = std::sin(phi);

    V2 half = {(from.x - to.x) * 0.5f, (from.y - to.y) * 0.5f};
    float x1 = cosPhi * half.x + sinPhi * half.y;
    float y1 = -sinPhi * half.x + cosPhi * half.y;

    float lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry);
    if (lambda > 1.0f) {
        float k = std::sqrt(lambda);
        rx *= k;
        ry *= k;
    }

    float rx2 = rx * rx, ry2 = ry * ry;
    float num = rx2 * ry2 - rx2 * y1 * y1 - ry2 * x1 * x1;
    float den = rx2 * y1 * y1 + ry2 * x1 * x1;
    float coef = den > 0.0f ? std::sqrt(std::max(0.0f, num / den)) : 0.0f;
    if (largeArc == sweep) coef = -coef;
    float cx1 = coef * rx * y1 / ry;
    float cy1 = -coef * ry * x1 / rx;
    float cx = cosPhi * cx1 - sinPhi * cy1 + (from.x + to.x) * 0.5f;
    float cy = sinPhi * cx1 + cosPhi * cy1 + (from.y + to.y) * 0.5f;

    auto angle = [](float ux, float uy, float vx, float vy) {
        return std::atan2(ux * vy - uy * vx, ux * vx + uy * vy);
    };
    float ux = (x1 - cx1) / rx, uy = (y1 - cy1) / ry;
    float vx = (-x1 - cx1) / rx, vy = (-y1 - cy1) / ry;
    float theta1 = angle(1, 0, ux, uy);
    float dtheta = angle(ux, uy, vx, vy);
    if (!sweep && dtheta > 0) dtheta -= 2 * kPi;
    if (sweep && dtheta < 0) dtheta += 2 * kPi;

    int segments = std::max(1, static_cast<int>(std::ceil(std::fabs(dtheta) / (kPi * 0.5f))));
    float delta = dtheta / segments;
    float alpha = 4.0f / 3.0f * std::tan(delta * 0.25f);
    float t = theta1;
    for (int i = 0; i < segments; ++i) {
        float t2 = t + delta;
        float cosT = std::cos(t), sinT = std::sin(t);
        float cosT2 = std::cos(t2), sinT2 = std::sin(t2);

        auto ellipse = [&](float ct, float st) {
            return V2{cx + rx * cosPhi * ct - ry * sinPhi * st,
                      cy + rx * sinPhi * ct + ry * cosPhi * st};
        };
        auto derivative = [&](float ct, float st) {
            return V2{-rx * cosPhi * st - ry * sinPhi * ct,
                      -rx * sinPhi * st + ry * cosPhi * ct};
        };
        V2 p1 = ellipse(cosT, sinT);
        V2 p2 = ellipse(cosT2, sinT2);
        V2 d1 = derivative(cosT, sinT);
        V2 d2 = derivative(cosT2, sinT2);
        b.curveTo(add(p1, scal(d1, alpha)), sub(p2, scal(d2, alpha)), p2);
        t = t2;
    }
}

std::vector<Path> parsePathData(const std::string& d) {
    std::vector<Path> out;
    SubPathBuilder b(out);
    PathScanner sc(d);
    char cmd = 0;
    V2 cursor{0, 0};
    V2 start{0, 0};
    V2 lastCubic{0, 0};
    V2 lastQuad{0, 0};
    bool wasCubic = false;
    bool wasQuad = false;

    auto read = [&](float& v) { return sc.number(v); };
    auto readPoint = [&](V2& p) {
        float x, y;
        if (!read(x) || !read(y)) return false;
        p = {x, y};
        return true;
    };

    while (!sc.atEnd()) {
        char c;
        bool explicitCmd = sc.command(c);
        if (explicitCmd) cmd = c;
        if (!cmd) break;
        bool rel = std::islower(static_cast<unsigned char>(cmd)) != 0;
        char op = static_cast<char>(std::toupper(static_cast<unsigned char>(cmd)));

        if (op == 'M') {
            V2 p;
            if (!readPoint(p)) break;
            V2 target = rel ? add(cursor, p) : p;
            b.moveTo(target);
            cursor = start = target;
            // Repeated pairs after a move are lineto.
            cmd = rel ? 'l' : 'L';
            wasCubic = wasQuad = false;
            continue;
        }
        if (op == 'Z') {
            b.close();
            cursor = start;
            cmd = 0;
            wasCubic = wasQuad = false;
            continue;
        }
        if (op == 'L') {
            V2 p;
            if (!readPoint(p)) break;
            V2 target = rel ? add(cursor, p) : p;
            b.lineTo(target);
            cursor = target;
            wasCubic = wasQuad = false;
            continue;
        }
        if (op == 'H') {
            float x;
            if (!read(x)) break;
            cursor = {rel ? cursor.x + x : x, cursor.y};
            b.lineTo(cursor);
            wasCubic = wasQuad = false;
            continue;
        }
        if (op == 'V') {
            float y;
            if (!read(y)) break;
            cursor = {cursor.x, rel ? cursor.y + y : y};
            b.lineTo(cursor);
            wasCubic = wasQuad = false;
            continue;
        }
        if (op == 'C') {
            V2 c1, c2, p;
            if (!readPoint(c1) || !readPoint(c2) || !readPoint(p)) break;
            if (rel) { c1 = add(cursor, c1); c2 = add(cursor, c2); p = add(cursor, p); }
            b.curveTo(c1, c2, p);
            lastCubic = c2;
            cursor = p;
            wasCubic = true;
            wasQuad = false;
            continue;
        }
        if (op == 'S') {
            V2 c2, p;
            if (!readPoint(c2) || !readPoint(p)) break;
            if (rel) { c2 = add(cursor, c2); p = add(cursor, p); }
            V2 c1 = wasCubic ? sub(scal(cursor, 2.0f), lastCubic) : cursor;
            b.curveTo(c1, c2, p);
            lastCubic = c2;
            cursor = p;
            wasCubic = true;
            wasQuad = false;
            continue;
        }
        if (op == 'Q') {
            V2 q, p;
            if (!readPoint(q) || !readPoint(p)) break;
            if (rel) { q = add(cursor, q); p = add(cursor, p); }
            V2 c1 = add(cursor, scal(sub(q, cursor), 2.0f / 3.0f));
            V2 c2 = add(p, scal(sub(q, p), 2.0f / 3.0f));
            b.curveTo(c1, c2, p);
            lastQuad = q;
            cursor = p;
            wasQuad = true;
            wasCubic = false;
            continue;
        }
        if (op == 'T') {
            V2 p;
            if (!readPoint(p)) break;
            if (rel) p = add(cursor, p);
            V2 q = wasQuad ? sub(scal(cursor, 2.0f), lastQuad) : cursor;
            V2 c1 = add(cursor, scal(sub(q, cursor), 2.0f / 3.0f));
            V2 c2 = add(p, scal(sub(q, p), 2.0f / 3.0f));
            b.curveTo(c1, c2, p);
            lastQuad = q;
            cursor = p;
            wasQuad = true;
            wasCubic = false;
            continue;
        }
        if (op == 'A') {
            float rx, ry, rot, large, sweep, x, y;
            if (!read(rx) || !read(ry) || !read(rot) || !read(large) ||
                !read(sweep) || !read(x) || !read(y)) break;
            V2 p = rel ? add(cursor, {x, y}) : V2{x, y};
            arcTo(b, cursor, rx, ry, rot, large != 0.0f, sweep != 0.0f, p);
            cursor = p;
            wasCubic = wasQuad = false;
            continue;
        }
        break; // unknown command: stop rather than spin
    }
    b.flush();
    return out;
}

// ---------------------------------------------------------------------------
// Primitive elements
// ---------------------------------------------------------------------------
const float kKappa = 0.5522847498f;

std::vector<Path> ellipsePath(float cx, float cy, float rx, float ry) {
    std::vector<Path> out;
    Path p;
    p.closed = true;
    Anchor right = makeAnchor({cx + rx, cy});
    right.out = {0, kKappa * ry};
    Anchor bottom = makeAnchor({cx, cy + ry});
    bottom.in = {-kKappa * rx, 0};
    Anchor left = makeAnchor({cx - rx, cy});
    left.out = {0, -kKappa * ry};
    Anchor top = makeAnchor({cx, cy - ry});
    top.in = {kKappa * rx, 0};
    right.in = {0, -kKappa * ry};
    bottom.out = {kKappa * rx, 0};
    left.in = {0, kKappa * ry};
    top.out = {-kKappa * rx, 0};
    p.anchors = {right, bottom, left, top};
    computeSmooth(p);
    out.push_back(p);
    return out;
}

std::vector<Path> rectPath(float x, float y, float w, float h, float rx, float ry) {
    if (w <= 0 || h <= 0) return {};
    if (rx <= 0.0f && ry > 0.0f) rx = ry;
    if (ry <= 0.0f && rx > 0.0f) ry = rx;
    rx = std::min(std::fabs(rx), w * 0.5f);
    ry = std::min(std::fabs(ry), h * 0.5f);
    if (rx <= 0 || ry <= 0) {
        std::vector<Path> out;
        Path p;
        p.closed = true;
        p.anchors = {makeAnchor({x, y}), makeAnchor({x + w, y}),
                     makeAnchor({x + w, y + h}), makeAnchor({x, y + h})};
        out.push_back(p);
        return out;
    }
    std::vector<Path> out;
    SubPathBuilder b(out);
    b.moveTo({x + rx, y});
    b.lineTo({x + w - rx, y});
    b.curveTo({x + w - rx + kKappa * rx, y}, {x + w, y + ry - kKappa * ry}, {x + w, y + ry});
    b.lineTo({x + w, y + h - ry});
    b.curveTo({x + w, y + h - ry + kKappa * ry}, {x + w - rx + kKappa * rx, y + h}, {x + w - rx, y + h});
    b.lineTo({x + rx, y + h});
    b.curveTo({x + rx - kKappa * rx, y + h}, {x, y + h - ry + kKappa * ry}, {x, y + h - ry});
    b.lineTo({x, y + ry});
    b.curveTo({x, y + ry - kKappa * ry}, {x + rx - kKappa * rx, y}, {x + rx, y});
    b.close();
    return out;
}

std::vector<Path> polyPath(const std::string& points, bool closed) {
    std::vector<float> v = numberList(points);
    std::vector<Path> out;
    if (v.size() < 4) return out;
    Path p;
    p.closed = closed;
    for (size_t i = 0; i + 1 < v.size(); i += 2) p.anchors.push_back(makeAnchor({v[i], v[i + 1]}));
    out.push_back(p);
    return out;
}

// ---------------------------------------------------------------------------
// Element emission
// ---------------------------------------------------------------------------
struct Ctx {
    Mat m;
    std::string fill = "black";
    std::string stroke = "none";
    float strokeWidth = 1.0f;
    float fillOpacity = 1.0f;
    float strokeOpacity = 1.0f;
    float opacity = 1.0f; // accumulated from group opacity
};

bool drawable(const std::string& name) {
    return name == "path" || name == "rect" || name == "circle" || name == "ellipse" ||
           name == "line" || name == "polyline" || name == "polygon";
}

// Containers whose contents are definitions, not visible artwork.
bool definitionContainer(const std::string& name) {
    return name == "defs" || name == "clippath" || name == "mask" || name == "symbol" ||
           name == "marker" || name == "pattern" || name == "lineargradient" ||
           name == "radialgradient" || name == "filter" || name == "metadata";
}

void emitShapes(std::vector<Path> shapes, const Ctx& ctx, float opacity,
                std::vector<Path>& out) {
    float scale = std::sqrt(std::fabs(ctx.m.det()));
    if (!(scale > 1e-6f)) scale = 1.0f;
    for (Path& p : shapes) {
        for (Anchor& a : p.anchors) {
            a.pos = ctx.m.apply(a.pos);
            a.in = ctx.m.applyVector(a.in);
            a.out = ctx.m.applyVector(a.out);
        }
        computeSmooth(p);
        p.hasFill = lower(trim(ctx.fill)) != "none" && !ctx.fill.empty();
        p.hasStroke = lower(trim(ctx.stroke)) != "none" && !ctx.stroke.empty();
        p.fill = parseColor(ctx.fill, opacity * ctx.fillOpacity);
        p.stroke = parseColor(ctx.stroke, opacity * ctx.strokeOpacity);
        p.strokeWidth = ctx.strokeWidth * scale;
        if (p.hasFill || p.hasStroke) out.push_back(p);
    }
}

} // namespace

Document parse(const std::string& svg) {
    Document doc;
    std::vector<Tag> tags = tokenize(svg);

    std::map<std::string, StyleProps> css;
    for (const Tag& tag : tags)
        if (tag.name == "style" && !tag.closing && !tag.text.empty()) {
            std::map<std::string, StyleProps> rules = parseCss(tag.text);
            for (const auto& kv : rules) css[kv.first] = kv.second;
        }

    // The viewBox defines the coordinate space; without one, width/height do.
    for (const Tag& tag : tags) {
        if (tag.name != "svg" || tag.closing) continue;
        std::string vb = tag.attr("viewbox");
        if (!vb.empty()) {
            std::vector<float> v = numberList(vb);
            if (v.size() >= 4 && v[2] > 0 && v[3] > 0) {
                doc.viewX = v[0]; doc.viewY = v[1];
                doc.viewW = v[2]; doc.viewH = v[3];
            }
        } else {
            float w = static_cast<float>(std::atof(tag.attr("width").c_str()));
            float h = static_cast<float>(std::atof(tag.attr("height").c_str()));
            if (w > 0 && h > 0) { doc.viewW = w; doc.viewH = h; }
        }
        break;
    }

    std::vector<Ctx> stack;
    stack.push_back(Ctx());
    int skipDepth = 0;

    for (const Tag& tag : tags) {
        if (tag.name == "style" || tag.name == "title" || tag.name == "desc") continue;
        if (tag.closing) {
            if (definitionContainer(tag.name)) { if (skipDepth > 0) --skipDepth; continue; }
            if (tag.name == "g" || tag.name == "svg" || tag.name == "a") {
                if (stack.size() > 1) stack.pop_back();
            }
            continue;
        }

        Ctx ctx = stack.back();

        // Transform composes with the ancestors; it does not inherit twice.
        if (tag.has("transform")) ctx.m = mul(ctx.m, parseTransform(tag.attr("transform")));

        // Presentation attributes, then class rules, then inline style.
        StyleProps props;
        if (tag.has("fill")) { props.hasFill = true; props.fill = tag.attr("fill"); }
        if (tag.has("stroke")) { props.hasStroke = true; props.stroke = tag.attr("stroke"); }
        if (tag.has("stroke-width")) {
            props.hasStrokeWidth = true;
            props.strokeWidth = static_cast<float>(std::atof(tag.attr("stroke-width").c_str()));
        }
        if (tag.has("fill-opacity")) {
            props.hasFillOpacity = true;
            props.fillOpacity = static_cast<float>(std::atof(tag.attr("fill-opacity").c_str()));
        }
        if (tag.has("stroke-opacity")) {
            props.hasStrokeOpacity = true;
            props.strokeOpacity = static_cast<float>(std::atof(tag.attr("stroke-opacity").c_str()));
        }
        std::string classes = tag.attr("class");
        size_t ci = 0;
        while (ci < classes.size()) {
            size_t sp = classes.find_first_of(" \t", ci);
            std::string cls = classes.substr(ci, sp == std::string::npos ? std::string::npos : sp - ci);
            auto it = css.find("." + cls);
            if (it != css.end()) {
                const StyleProps& r = it->second;
                if (r.hasFill) { props.hasFill = true; props.fill = r.fill; }
                if (r.hasStroke) { props.hasStroke = true; props.stroke = r.stroke; }
                if (r.hasStrokeWidth) { props.hasStrokeWidth = true; props.strokeWidth = r.strokeWidth; }
                if (r.hasFillOpacity) { props.hasFillOpacity = true; props.fillOpacity = r.fillOpacity; }
                if (r.hasStrokeOpacity) { props.hasStrokeOpacity = true; props.strokeOpacity = r.strokeOpacity; }
            }
            if (sp == std::string::npos) break;
            ci = sp + 1;
        }
        if (tag.has("style")) {
            StyleProps inlineProps;
            applyInlineStyle(tag.attr("style"), inlineProps);
            if (inlineProps.hasFill) { props.hasFill = true; props.fill = inlineProps.fill; }
            if (inlineProps.hasStroke) { props.hasStroke = true; props.stroke = inlineProps.stroke; }
            if (inlineProps.hasStrokeWidth) { props.hasStrokeWidth = true; props.strokeWidth = inlineProps.strokeWidth; }
            if (inlineProps.hasFillOpacity) { props.hasFillOpacity = true; props.fillOpacity = inlineProps.fillOpacity; }
            if (inlineProps.hasStrokeOpacity) { props.hasStrokeOpacity = true; props.strokeOpacity = inlineProps.strokeOpacity; }
        }
        if (props.hasFill) ctx.fill = props.fill;
        if (props.hasStroke) ctx.stroke = props.stroke;
        if (props.hasStrokeWidth) ctx.strokeWidth = props.strokeWidth;
        if (props.hasFillOpacity) ctx.fillOpacity = props.fillOpacity;
        if (props.hasStrokeOpacity) ctx.strokeOpacity = props.strokeOpacity;

        float opacity = 1.0f;
        if (tag.has("opacity"))
            opacity = clampf(static_cast<float>(std::atof(tag.attr("opacity").c_str())), 0.0f, 1.0f);

        if (definitionContainer(tag.name)) {
            if (!tag.selfClosing) ++skipDepth;
            continue;
        }
        if (skipDepth > 0) continue;

        if (tag.name == "g" || tag.name == "svg" || tag.name == "a") {
            ctx.opacity *= opacity;
            if (!tag.selfClosing) stack.push_back(ctx);
            continue;
        }

        if (!drawable(tag.name)) continue;

        std::vector<Path> shapes;
        if (tag.name == "path") {
            shapes = parsePathData(tag.attr("d"));
        } else if (tag.name == "rect") {
            shapes = rectPath(static_cast<float>(std::atof(tag.attr("x").c_str())),
                              static_cast<float>(std::atof(tag.attr("y").c_str())),
                              static_cast<float>(std::atof(tag.attr("width").c_str())),
                              static_cast<float>(std::atof(tag.attr("height").c_str())),
                              static_cast<float>(std::atof(tag.attr("rx").c_str())),
                              static_cast<float>(std::atof(tag.attr("ry").c_str())));
        } else if (tag.name == "circle" || tag.name == "ellipse") {
            float cx = static_cast<float>(std::atof(tag.attr("cx").c_str()));
            float cy = static_cast<float>(std::atof(tag.attr("cy").c_str()));
            if (tag.name == "circle") {
                float r = static_cast<float>(std::atof(tag.attr("r").c_str()));
                shapes = ellipsePath(cx, cy, r, r);
            } else {
                shapes = ellipsePath(cx, cy,
                    static_cast<float>(std::atof(tag.attr("rx").c_str())),
                    static_cast<float>(std::atof(tag.attr("ry").c_str())));
            }
        } else if (tag.name == "line") {
            Path p;
            p.anchors = {makeAnchor({static_cast<float>(std::atof(tag.attr("x1").c_str())),
                                    static_cast<float>(std::atof(tag.attr("y1").c_str()))}),
                         makeAnchor({static_cast<float>(std::atof(tag.attr("x2").c_str())),
                                    static_cast<float>(std::atof(tag.attr("y2").c_str()))})};
            shapes.push_back(p);
        } else if (tag.name == "polyline" || tag.name == "polygon") {
            shapes = polyPath(tag.attr("points"), tag.name == "polygon");
        }

        emitShapes(std::move(shapes), ctx, opacity * ctx.opacity, doc.paths);
    }

    return doc;
}

} // namespace svgimp
