package tachiyomi.presentation.core.glass

// KMK -->
/**
 * The Liquid Glass lens, as in Prism Player: what's behind the glass seen through it, blurred a little
 * and made more vivid, bent at the edges into a compressed ring like a thick lens, with a colour fringe
 * where the light splits, a thin bright rim on the side facing the light and on the opposite inner wall,
 * and a glow from within when pressed.
 *
 * Adapted from Liquid Glass Android by pandadog (github.com/QWEA0/liquid-glass-android, MIT licence):
 * the rounded box SDF, the inverse-power refraction profile, the per-channel dispersion, the vibrancy
 * curve and the two-lobe rim light.
 *
 * The shader runs over a layer that holds the backdrop with a margin of [margin] pixels on every side
 * (room for the blur, which runs first), and draws nothing outside the glass shape.
 */
internal const val GLASS_LENS_AGSL = """
uniform shader content;
uniform float  margin;
uniform float2 viewSize;
uniform float  radius;
uniform float  bevel;
uniform float  refractPx;
uniform float  falloff;
uniform float2 sampleHi;
uniform float  dispersion;
uniform float2 lightDir;
uniform float  specStrength;
uniform float  rimBandMax;
uniform float4 tintColor;
uniform float  dimAmount;
uniform float  satFactor;
uniform float  press;

float sdRoundedBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float lensSDF(float2 p) {
    return sdRoundedBox(p - viewSize * 0.5, viewSize * 0.5, radius);
}

half4 main(float2 coord) {
    float2 p = coord - float2(margin, margin);
    if (p.x < 0.0 || p.y < 0.0 || p.x > viewSize.x || p.y > viewSize.y) {
        return half4(0.0);
    }
    float d = lensSDF(p);
    float cov = clamp(0.5 - d / 1.5, 0.0, 1.0);
    if (cov <= 0.004) {
        return half4(0.0);
    }
    float2 n = float2(lensSDF(p + float2(1.0, 0.0)) - lensSDF(p - float2(1.0, 0.0)),
                      lensSDF(p + float2(0.0, 1.0)) - lensSDF(p - float2(0.0, 1.0)));
    float nLen = length(n);
    if (nLen > 0.0001) { n = n / nLen; } else { n = float2(0.0, -1.0); }

    // Thickness profile: flat inside, a bevel band at the edge, inverse-power falloff
    float t = clamp(-d / max(bevel, 1.0), 0.0, 1.0);
    float gB = pow(5.0, -falloff);
    float slope = (pow(1.0 + 4.0 * t, -falloff) - gB) / (1.0 - gB);

    // Refraction: sample inwards along the normal, a compressed mirror of the inside at the edge
    float refr = refractPx * (1.0 + 0.6 * press);
    float2 offset = n * (-slope * refr);
    float2 lo = float2(0.5, 0.5);
    float2 cR = clamp(coord + offset * (1.0 - dispersion * slope), lo, sampleHi);
    float2 cG = clamp(coord + offset, lo, sampleHi);
    float2 cB = clamp(coord + offset * (1.0 + dispersion * slope), lo, sampleHi);
    float3 col = float3(content.eval(cR).r, content.eval(cG).g, content.eval(cB).b);

    // Vibrancy: more saturation for muted colours, less for strong ones, highlights protected
    float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
    float satNow = max(col.r, max(col.g, col.b)) - min(col.r, min(col.g, col.b));
    float room = 1.0 - smoothstep(0.2, 0.85, satNow);
    float hl = 1.0 - smoothstep(0.75, 0.98, lum);
    float amount = 1.0 + (satFactor - 1.0) * mix(0.3, 1.0, room * hl);
    col = clamp(mix(float3(lum), col, amount), float3(0.0), float3(1.0));
    col = mix(col, tintColor.rgb, tintColor.a);
    col = col * (1.0 - dimAmount);

    // Light: two symmetric lobes of the rim (facing the light, and the inner wall opposite)
    float facing = dot(n, -lightDir);
    float lobeF = pow(max(facing, 0.0), 4.5);
    float lobeB = pow(max(-facing, 0.0), 4.5);
    float bandW = clamp(bevel * 0.3, 2.0, rimBandMax);
    float glowIn = clamp((-d - 1.0) / 2.0, 0.0, 1.0);
    float glow = glowIn * pow(clamp(1.0 - (-d - 3.0) / bandW, 0.0, 1.0), 1.5) * cov;
    float hair = clamp(1.0 - abs(d + 1.0) / 2.0, 0.0, 1.0) * cov;
    float spec = (hair * 0.70 * (lobeF + lobeB) + glow * 0.10 * lobeF) * specStrength * (1.0 - 0.35 * press);
    col += float3(spec);

    // Pressed: lit from within
    col += float3(0.07 * press);
    col = clamp(col, float3(0.0), float3(1.0));
    return half4(half3(col * cov), half(cov));
}
"""
// KMK <--
