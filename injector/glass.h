#pragma once
#include <windows.h>

#include <cstdint>
#include <string>
#include <vector>

struct Color {
    float r, g, b, a;
};

struct Gradient {
    Color top_left, top_right, bottom_left, bottom_right;
};

struct Box {
    float x, y, w, h;
    bool contains(float px, float py) const { return px >= x && px < x + w && py >= y && py < y + h; }
};

struct Mask {
    int width = 0;
    int height = 0;
    std::vector<uint8_t> alpha;
    float sample(float x, float y) const;
};

enum class Weight { kMedium, kSemibold };

Color rgb(int value, float alpha = 1.0f);
Color white(float alpha_of_255);
Color mix(Color from, Color to, float amount);
Gradient mix(const Gradient& from, const Gradient& to, float amount);
Gradient solid(Color color);
Gradient fade(Gradient gradient, float opacity);
Mask load_mask(int resource);

float text_width(const std::wstring& text, float size, Weight weight);
std::vector<std::wstring> wrap(const std::wstring& text, float width, float size, Weight weight);
std::wstring shorten(const std::wstring& text, float width, float size, Weight weight);

class Canvas {
public:
    Canvas(int width, int height, float scale, float margin);
    void fill(const Box& box, float radius, Color top, Color bottom);
    void border(const Box& box, float radius, float thickness, Color top, Color bottom);
    void shadow(const Box& box, float radius, float spread, Color color);
    void card(const Box& box, float radius, float tint, float hover);
    void icon(const Mask& mask, const Box& box, const Gradient& colors);
    void text(const std::wstring& value, float x, float y, float size, Weight weight, const Gradient& colors);
    const std::vector<uint32_t>& pixels();

private:
    struct Pixel {
        float r, g, b, a;
    };
    template <typename Shade>
    void paint(const Box& box, float grow, Shade shade);
    void image(const Mask& mask, const Box& source, const Box& target, const Box& whole, const Gradient& colors);

    int width_;
    int height_;
    float scale_;
    float margin_;
    std::vector<Pixel> buffer_;
    std::vector<uint32_t> output_;
};

constexpr int kAccent = 0x2AA8FF;
constexpr int kSecondary = 0x2A53FF;
constexpr int kGreen = 0x2ED89A;
constexpr int kPink = 0xFF5C8A;
