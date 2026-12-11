package com.inklayer.app

/**
 * AGSL (Android Graphics Shading Language) shader, applied on the GPU to the whole
 * overlay as a RenderEffect. `cur` is the overlay's own drawn content: wallpaper +
 * captured app windows composited in z-order (+ the previous frame while fading).
 *
 * Per pixel:
 *  1. colour -> grey, minus a chroma term so coloured areas separate from white
 *     (white text on a yellow button stays readable),
 *  2. light 1-pixel sharpening (no halos) so glyph edges stay crisp,
 *  3. "text darkness" gamma: pushes anti-aliased text greys towards solid ink, the
 *     way e-readers render fonts,
 *  4. contrast, quantise to N grey levels (optional ordered dithering for photos),
 *  5. optional invert (full-refresh flash), map onto paper/ink tones, optional grain.
 */
object InkShader {
    val SRC = """
        uniform shader cur;
        uniform float levels;
        uniform float dither;
        uniform float contrast;
        uniform float darkness;
        uniform float invert;
        uniform float grain;
        uniform float sharpen;
        uniform float colorBoost;
        uniform float3 paper;
        uniform float3 ink;

        float grey(half4 c) {
            // premultiplied colour composited over white
            float3 rgb = float3(c.rgb) + (1.0 - float(c.a));
            float l = dot(rgb, float3(0.299, 0.587, 0.114));
            float ch = max(rgb.r, max(rgb.g, rgb.b)) - min(rgb.r, min(rgb.g, rgb.b));
            // Push coloured areas towards the middle: bright colours get darker (stand out
            // from white), dark colours get lighter (stand out from black / dark mode).
            return l + colorBoost * ch * (1.0 - 2.0 * l);
        }
        float bayer2(float2 a) {
            a = floor(a);
            return fract(dot(a, float2(0.5, a.y * 0.75)));
        }
        float bayer4(float2 a) {
            return bayer2(0.5 * a) * 0.25 + bayer2(a);
        }
        float hash(float2 p) {
            p = mod(p, 256.0);
            return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
        }

        half4 main(float2 p) {
            float v = grey(cur.eval(p));
            if (sharpen > 0.0) {
                float m = grey(cur.eval(p + float2( 1.0,  0.0)))
                        + grey(cur.eval(p + float2(-1.0,  0.0)))
                        + grey(cur.eval(p + float2( 0.0,  1.0)))
                        + grey(cur.eval(p + float2( 0.0, -1.0)));
                v = v + sharpen * (v - m * 0.25);
            }
            v = clamp(v, 0.0, 1.0);
            v = pow(v, darkness);
            v = clamp((v - 0.5) * contrast + 0.5, 0.0, 1.0);
            float n = max(levels - 1.0, 1.0);
            float d = dither > 0.5 ? bayer4(p) : 0.5;
            v = clamp(floor(v * n + d) / n, 0.0, 1.0);
            if (invert > 0.5) { v = 1.0 - v; }
            float3 col = mix(ink, paper, v);
            if (grain > 0.0) { col += (hash(floor(p)) - 0.5) * grain; }
            return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
        }
    """.trimIndent()

    // Warm off-white paper and soft (not AMOLED-pure) black ink.
    val PAPER = floatArrayOf(0.92f, 0.91f, 0.87f)
    val INK = floatArrayOf(0.10f, 0.10f, 0.11f)
    const val GRAIN_AMOUNT = 0.025f
}
