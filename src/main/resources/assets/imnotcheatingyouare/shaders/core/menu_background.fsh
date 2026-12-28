#version 330

in vec2 texCoord;
out vec4 fragColor;

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
    mat4 TextureMat;
};

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}
float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x),
               mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x), u.y);
}
float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    for (int i = 0; i < 5; i++) {
        v += a * noise(p);
        p = p * 2.03 + vec2(1.7, 9.2);
        a *= 0.5;
    }
    return v;
}
void main() {
    vec2 uv = texCoord;
    float uTime = TextureMat[0].x;
    vec2 uResolution = TextureMat[0].yz;
    vec2 p = vec2(uv.x * uResolution.x / max(uResolution.y, 1.0), 1.0 - uv.y) * 2.2;
    float t = uTime * 0.11;
    vec2 q = vec2(fbm(p + vec2(0.0, t)), fbm(p + vec2(5.2, 1.3 - t)));
    vec2 r = vec2(fbm(p + 3.0 * q + vec2(1.7, 9.2) + t * 1.5), fbm(p + 3.0 * q + vec2(8.3, 2.8) - t));
    float f = fbm(p + 3.0 * r);
    vec3 lavender = vec3(0.78, 0.66, 0.98);
    vec3 lilac = vec3(0.92, 0.72, 0.95);
    vec3 periwinkle = vec3(0.62, 0.64, 0.97);
    vec3 deep = vec3(0.34, 0.24, 0.55);
    vec3 col = mix(periwinkle, lavender, clamp(f * 1.6, 0.0, 1.0));
    col = mix(col, lilac, clamp(length(q) * 0.9, 0.0, 1.0));
    col = mix(col, deep, clamp(r.x * r.y * 1.4, 0.0, 0.55));
    float vignette = smoothstep(1.35, 0.25, length(uv - 0.5) * 1.6);
    col *= mix(0.72, 1.0, vignette);
    col += (hash(uv * uResolution + uTime) - 0.5) * 0.015;
    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
