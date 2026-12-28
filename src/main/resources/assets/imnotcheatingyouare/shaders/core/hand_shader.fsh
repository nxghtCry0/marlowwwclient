#version 330
in vec2 texCoord;
out vec4 fragColor;
uniform sampler2D Sampler0;

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};

vec3 pastel(vec2 p) {
    float t = TextureMat[0].x * 0.6;
    float a = sin(p.x * 6.0 + t) * 0.5 + 0.5;
    float b = sin(p.y * 5.0 - t * 1.3 + a * 2.0) * 0.5 + 0.5;
    vec3 lavender = vec3(0.78, 0.66, 0.98);
    vec3 lilac = vec3(0.95, 0.72, 0.95);
    vec3 periwinkle = vec3(0.62, 0.66, 1.0);
    return mix(mix(periwinkle, lavender, a), lilac, b * 0.7);
}

void main() {
    vec2 uv = texCoord;
    vec2 uTexel = 1.0 / vec2(textureSize(Sampler0, 0));
    vec3 uColor = ColorModulator.rgb;
    float uFill = ColorModulator.a;
    float uRadius = ModelOffset.x;
    float uGlow = ModelOffset.y;
    vec4 hand = texture(Sampler0, uv);
    vec3 tint = ModelOffset.z > 0.5 ? pastel(uv) : uColor;

    float edge = 0.0;
    float glow = 0.0;
    for (int ring = 1; ring <= 8; ring++) {
        float r = float(ring) * uRadius * 0.5;
        for (int i = 0; i < 16; i++) {
            float ang = 6.2831853 * float(i) / 16.0;
            float a = texture(Sampler0, uv + vec2(cos(ang), sin(ang)) * r * uTexel).a;
            if (r <= uRadius) edge = max(edge, a);
            glow = max(glow, a * (1.0 - float(ring - 1) / 8.0));
        }
    }

    if (hand.a > 0.01) {
        float shimmer = 0.08 * sin(TextureMat[0].x * 2.0 + uv.y * 12.0);
        vec3 filled = mix(hand.rgb, tint, clamp(uFill + shimmer * uFill, 0.0, 1.0));
        fragColor = vec4(filled, hand.a);
        return;
    }

    float outline = edge;
    float halo = glow * glow * uGlow;
    float alpha = max(outline, halo);
    if (alpha <= 0.001) discard;
    fragColor = vec4(tint * (outline > 0.0 ? 1.0 : 0.9), alpha);
}
