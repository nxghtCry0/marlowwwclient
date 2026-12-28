#include "glass.h"

#include <objidl.h>

#include <algorithm>
#include <cmath>
#include <sstream>

namespace Gdiplus {
using std::max;
using std::min;
}
#include <gdiplus.h>
#include <shlwapi.h>

#include "font_metrics.h"
#include "status.h"

namespace {

float clamp01(float value) {
    return std::clamp(value, 0.0f, 1.0f);
}

const Mask& atlas() {
    static const Mask mask = load_mask(RES_FONT_ATLAS);
    return mask;
}

const Glyph& glyph(wchar_t code, Weight weight) {
    const Glyph* table = weight == Weight::kSemibold ? kSemiboldGlyphs : kMediumGlyphs;
    const int index = code >= 32 && code < 127 ? code - 32 : L'?' - 32;
    return table[index];
}

float distance(const Box& box, float radius, float x, float y) {
    const float r = std::min(radius, std::min(box.w, box.h) * 0.5f);
    const float dx = std::fabs(x - box.x - box.w * 0.5f) - box.w * 0.5f + r;
    const float dy = std::fabs(y - box.y - box.h * 0.5f) - box.h * 0.5f + r;
    return std::hypot(std::max(dx, 0.0f), std::max(dy, 0.0f)) + std::min(std::max(dx, dy), 0.0f) - r;
}

Color at(const Gradient& gradient, float x, float y) {
    const Color top = mix(gradient.top_left, gradient.top_right, clamp01(x));
    const Color bottom = mix(gradient.bottom_left, gradient.bottom_right, clamp01(x));
    return mix(top, bottom, clamp01(y));
}

}

Color rgb(int value, float alpha) {
    return {((value >> 16) & 255) / 255.0f, ((value >> 8) & 255) / 255.0f, (value & 255) / 255.0f, alpha};
}

Color white(float alpha_of_255) {
    return {1, 1, 1, clamp01(alpha_of_255 / 255.0f)};
}

Color mix(Color from, Color to, float t) {
    return {from.r + (to.r - from.r) * t, from.g + (to.g - from.g) * t, from.b + (to.b - from.b) * t,
            from.a + (to.a - from.a) * t};
}

Gradient mix(const Gradient& from, const Gradient& to, float t) {
    return {mix(from.top_left, to.top_left, t), mix(from.top_right, to.top_right, t),
            mix(from.bottom_left, to.bottom_left, t), mix(from.bottom_right, to.bottom_right, t)};
}

Gradient solid(Color color) {
    return {color, color, color, color};
}

Gradient fade(Gradient gradient, float opacity) {
    for (Color* color : {&gradient.top_left, &gradient.top_right, &gradient.bottom_left, &gradient.bottom_right}) {
        color->a *= opacity;
    }
    return gradient;
}

float Mask::sample(float x, float y) const {
    const float px = std::clamp(x - 0.5f, 0.0f, static_cast<float>(width - 1));
    const float py = std::clamp(y - 0.5f, 0.0f, static_cast<float>(height - 1));
    const int x0 = static_cast<int>(px);
    const int y0 = static_cast<int>(py);
    const int x1 = std::min(x0 + 1, width - 1);
    const int y1 = std::min(y0 + 1, height - 1);
    const float fx = px - static_cast<float>(x0);
    const float fy = py - static_cast<float>(y0);
    const auto get = [this](int cx, int cy) { return static_cast<float>(alpha[cy * width + cx]); };
    const float top = get(x0, y0) * (1 - fx) + get(x1, y0) * fx;
    const float bottom = get(x0, y1) * (1 - fx) + get(x1, y1) * fx;
    return (top * (1 - fy) + bottom * fy) / 255.0f;
}

Mask load_mask(int resource) {
    Mask mask;
    HRSRC found = FindResourceW(nullptr, MAKEINTRESOURCEW(resource), MAKEINTRESOURCEW(10));
    if (found == nullptr) return mask;
    const auto* bytes = static_cast<const BYTE*>(LockResource(LoadResource(nullptr, found)));
    IStream* stream = SHCreateMemStream(bytes, SizeofResource(nullptr, found));
    if (stream == nullptr) return mask;
    {
        Gdiplus::Bitmap bitmap(stream);
        const int width = static_cast<int>(bitmap.GetWidth());
        const int height = static_cast<int>(bitmap.GetHeight());
        Gdiplus::Rect area(0, 0, width, height);
        Gdiplus::BitmapData data{};
        if (width > 0 && bitmap.LockBits(&area, Gdiplus::ImageLockModeRead, PixelFormat32bppARGB, &data) == Gdiplus::Ok) {
            mask.width = width;
            mask.height = height;
            mask.alpha.resize(static_cast<size_t>(width) * height);
            for (int y = 0; y < height; ++y) {
                const BYTE* row = static_cast<const BYTE*>(data.Scan0) + static_cast<ptrdiff_t>(y) * data.Stride;
                for (int x = 0; x < width; ++x) mask.alpha[y * width + x] = row[x * 4 + 3];
            }
            bitmap.UnlockBits(&data);
        }
    }
    stream->Release();
    return mask;
}

float text_width(const std::wstring& text, float size, Weight weight) {
    float width = 0;
    for (wchar_t code : text) width += glyph(code, weight).advance;
    return width * size;
}

std::vector<std::wstring> wrap(const std::wstring& text, float width, float size, Weight weight) {
    std::vector<std::wstring> lines;
    std::wistringstream words(text);
    std::wstring line;
    for (std::wstring word; words >> word;) {
        const std::wstring longer = line.empty() ? word : line + L" " + word;
        if (line.empty() || text_width(longer, size, weight) <= width) {
            line = longer;
        } else {
            lines.push_back(line);
            line = word;
        }
    }
    if (!line.empty()) lines.push_back(line);
    return lines;
}

std::wstring shorten(const std::wstring& text, float width, float size, Weight weight) {
    if (text_width(text, size, weight) <= width) return text;
    std::wstring shorter = text;
    while (!shorter.empty() && text_width(shorter + L"...", size, weight) > width) shorter.pop_back();
    return shorter + L"...";
}

Canvas::Canvas(int width, int height, float scale, float margin)
    : width_(width), height_(height), scale_(scale), margin_(margin),
      buffer_(static_cast<size_t>(width) * height), output_(static_cast<size_t>(width) * height) {}

template <typename Shade>
void Canvas::paint(const Box& box, float grow, Shade shade) {
    const float left = (box.x - grow + margin_) * scale_ - 1;
    const float top = (box.y - grow + margin_) * scale_ - 1;
    const float right = (box.x + box.w + grow + margin_) * scale_ + 1;
    const float bottom = (box.y + box.h + grow + margin_) * scale_ + 1;
    const int x0 = std::max(0, static_cast<int>(left));
    const int y0 = std::max(0, static_cast<int>(top));
    const int x1 = std::min(width_, static_cast<int>(std::ceil(right)));
    const int y1 = std::min(height_, static_cast<int>(std::ceil(bottom)));
    for (int y = y0; y < y1; ++y) {
        for (int x = x0; x < x1; ++x) {
            const Color color = shade((x + 0.5f) / scale_ - margin_, (y + 0.5f) / scale_ - margin_);
            if (color.a <= 0.0f) continue;
            Pixel& pixel = buffer_[static_cast<size_t>(y) * width_ + x];
            const float keep = 1 - color.a;
            pixel.r = pixel.r * keep + color.r * color.a;
            pixel.g = pixel.g * keep + color.g * color.a;
            pixel.b = pixel.b * keep + color.b * color.a;
            pixel.a = pixel.a * keep + color.a;
        }
    }
}

void Canvas::fill(const Box& box, float radius, Color top, Color bottom) {
    paint(box, 0, [&](float x, float y) {
        Color color = mix(top, bottom, clamp01((y - box.y) / box.h));
        color.a *= clamp01(0.5f - distance(box, radius, x, y) * scale_);
        return color;
    });
}

void Canvas::border(const Box& box, float radius, float thickness, Color top, Color bottom) {
    paint(box, 0, [&](float x, float y) {
        Color color = mix(top, bottom, clamp01((y - box.y) / box.h));
        const float d = distance(box, radius, x, y);
        color.a *= clamp01(0.5f - d * scale_) * clamp01(0.5f + (d + thickness) * scale_);
        return color;
    });
}

void Canvas::shadow(const Box& box, float radius, float spread, Color color) {
    paint(box, spread, [&](float x, float y) {
        const float falloff = 1 - clamp01(distance(box, radius, x, y) / spread);
        Color shaded = color;
        shaded.a *= falloff * falloff;
        return shaded;
    });
}

void Canvas::card(const Box& box, float radius, float tint, float hover) {
    const float blend = clamp01(tint) * 0.42f;
    const float rim = clamp01(tint) * 0.45f;
    const Color top = mix(white(34 + 14 * hover), rgb(kAccent, 80 / 255.0f), blend);
    const Color bottom = mix(white(18 + 8 * hover), rgb(kSecondary, 48 / 255.0f), blend * 0.85f);
    fill(box, radius, top, bottom);
    border(box, radius, 0.6f, mix(white(46 + 26 * hover), rgb(kAccent, 0.78f), rim),
           mix(white(20 + 12 * hover), rgb(kSecondary, 0.42f), rim));
}

void Canvas::image(const Mask& mask, const Box& source, const Box& target, const Box& whole, const Gradient& colors) {
    if (mask.width == 0) return;
    const float ratio = source.w / (target.w * scale_);
    const int steps = std::clamp(static_cast<int>(std::ceil(ratio)), 1, 6);
    paint(target, 0, [&](float x, float y) {
        float covered = 0;
        for (int j = 0; j < steps; ++j) {
            for (int i = 0; i < steps; ++i) {
                const float sx = x + ((i + 0.5f) / steps - 0.5f) / scale_;
                const float sy = y + ((j + 0.5f) / steps - 0.5f) / scale_;
                if (!target.contains(sx, sy)) continue;
                covered += mask.sample(source.x + (sx - target.x) / target.w * source.w,
                                       source.y + (sy - target.y) / target.h * source.h);
            }
        }
        Color color = at(colors, (x - whole.x) / whole.w, (y - whole.y) / whole.h);
        color.a *= covered / static_cast<float>(steps * steps);
        return color;
    });
}

void Canvas::icon(const Mask& mask, const Box& box, const Gradient& colors) {
    const Box all{0, 0, static_cast<float>(mask.width), static_cast<float>(mask.height)};
    image(mask, all, box, box, colors);
}

void Canvas::text(const std::wstring& value, float x, float y, float size, Weight weight, const Gradient& colors) {
    const Box whole{x, y, std::max(1.0f, text_width(value, size, weight)), size};
    const auto atlas_width = static_cast<float>(atlas().width);
    const auto atlas_height = static_cast<float>(atlas().height);
    float pen = x;
    for (wchar_t code : value) {
        const Glyph& g = glyph(code, weight);
        if (g.w > 0) {
            const Box source{g.u0 * atlas_width, g.v0 * atlas_height, (g.u1 - g.u0) * atlas_width,
                             (g.v1 - g.v0) * atlas_height};
            const Box target{pen + g.x * size, y + g.y * size, g.w * size, g.h * size};
            image(atlas(), source, target, whole, colors);
        }
        pen += g.advance * size;
    }
}

const std::vector<uint32_t>& Canvas::pixels() {
    const auto byte = [](float value) { return static_cast<uint32_t>(clamp01(value) * 255.0f + 0.5f); };
    for (size_t i = 0; i < buffer_.size(); ++i) {
        const Pixel& p = buffer_[i];
        output_[i] = byte(p.a) << 24 | byte(p.r) << 16 | byte(p.g) << 8 | byte(p.b);
    }
    return output_;
}
