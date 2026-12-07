// SVG import for Mantis.
//
// This is a small, dependency-free subset of SVG aimed at character parts and
// icon artwork: paths, basic shapes, groups, transforms, presentation
// attributes, inline styles and simple class-based CSS. It deliberately has no
// Android or JNI dependencies so it can be exercised on its own.
//
// Coordinates stay in the SVG's own user units; the caller maps them into its
// document space using the viewBox carried by Document.
#pragma once

#include <string>
#include <vector>

namespace svgimp {

struct V2 {
    float x = 0.0f;
    float y = 0.0f;
};

struct Anchor {
    V2 pos;
    V2 in;   // incoming handle, relative to pos
    V2 out;  // outgoing handle, relative to pos
    bool smooth = false;
};

struct Path {
    std::vector<Anchor> anchors;
    bool closed = false;
    bool hasFill = false;
    bool hasStroke = false;
    unsigned fill = 0xFF000000u;    // ARGB
    unsigned stroke = 0xFF000000u;  // ARGB
    float strokeWidth = 1.0f;       // SVG user units
};

struct Document {
    float viewX = 0.0f;
    float viewY = 0.0f;
    float viewW = 100.0f;
    float viewH = 100.0f;
    std::vector<Path> paths; // document order, so later shapes paint on top
};

Document parse(const std::string& svg);

} // namespace svgimp
