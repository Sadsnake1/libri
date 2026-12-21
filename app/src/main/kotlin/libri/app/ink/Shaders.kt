package libri.app.ink

/**
 * The ink as AGSL programs (RuntimeShader): what makes a page's text look printed. They run once per page as it is
 * baked (InkLayer), never per frame. Steps and numbers follow the SVG ink filter in core (Inks.inkFilter); its fractal
 * noise is rebuilt with other random numbers, a different pattern with the same spread.
 */
object Shaders {
    /** How a drop cap's edge and its grain grow with its size: powers of it, 0 not at all, 1 as the letter does. */
    private const val EDGE_GROWS = "0.3"
    private const val GRAIN_GROWS = "0.7"

    /**
     * Gradient noise as SVG's feTurbulence makes it. The lattice repeats every 251 cells (a prime): 251 is small enough
     * that every step below is exact in 32-bit floats on any chip, and a page's seed moves the pattern within it.
     */
    private const val NOISE = """
        // The theme's text color, opaque; clear when not known.
        layout(color) uniform half4 inkColor;

        // The letters' own color, unless their picture came back on the wrong side of the page (light text drawn dark or
        // the reverse, as a forced dark theme can do): then the theme's text color.
        float3 trueInk(float3 c) {
            if (inkColor.a < 0.5) { return c; }
            float3 k = float3(inkColor.rgb);
            float lc = dot(c, float3(0.2126, 0.7152, 0.0722));
            float lk = dot(k, float3(0.2126, 0.7152, 0.0722));
            if (lk > 0.5 && lc < lk * 0.5) { return k; }
            if (lk <= 0.5 && lc > lk + 0.5) { return k; }
            return c;
        }

        // The drop caps' boxes (left, top, right, bottom; empty where there are fewer) and sizes, in times the text's.
        uniform float4 capBox[4];
        uniform float capSize[4];
        // How large the letter at a pixel is, in times the text's size: an ink's lengths are worked out for the text's. On
        // a drop cap what is measured against a stroke (its rim, its middle, how thick it is) is as many times as long; the
        // grain and wear a good part of it (GRAIN_GROWS); the edge, which on paper is as sharp round a large letter as
        // round a small one, a little (EDGE_GROWS). At the text's own size each is 1.
        float sizeAt(float2 xy) {
            // The places are filled from the first: most pages have none.
            if (capSize[0] <= 1.0) { return 1.0; }
            float k = 1.0;
            for (int i = 0; i < 4; i++) {
                float4 b = capBox[i];
                if (xy.x >= b.x && xy.x < b.z && xy.y >= b.y && xy.y < b.w) { k = capSize[i]; }
            }
            return k;
        }
        float edgeOf(float k) { return k <= 1.0 ? 1.0 : pow(k, $EDGE_GROWS); }
        float grainOf(float k) { return k <= 1.0 ? 1.0 : pow(k, $GRAIN_GROWS); }

        // A permutation of 0..250: 3 (x + 17)^3 + 89, modulo 251 (cubing is one-to-one modulo 251, as 3 shares no factor
        // with 250). Kept under 2^20 at each step so mod() is exact.
        float perm(float x) {
            float t = mod(x + 17.0, 251.0);
            float t2 = mod(t * t, 251.0);
            return mod(3.0 * mod(t2 * t, 251.0) + 89.0, 251.0);
        }
        // A lattice point's random number in 0..1, one of several channels (k) at the same point.
        float lattice(float2 c, float k) {
            float2 m = mod(c, 251.0);
            return perm(perm(perm(m.x) + m.y) + 37.0 * k) / 251.0;
        }
        float slope(float2 c, float k, float2 f) {
            float a = lattice(c, k) * 6.2831853;
            return dot(float2(cos(a), sin(a)), f);
        }
        // Perlin's noise, about -0.7..0.7.
        float gnoise(float2 p, float k) {
            float2 i = floor(p);
            float2 f = p - i;
            float2 u = f * f * (3.0 - 2.0 * f);
            float n0 = slope(i, k, f);
            float n1 = slope(i + float2(1.0, 0.0), k, f - float2(1.0, 0.0));
            float n2 = slope(i + float2(0.0, 1.0), k, f - float2(0.0, 1.0));
            float n3 = slope(i + float2(1.0, 1.0), k, f - float2(1.0, 1.0));
            return mix(mix(n0, n1, u.x), mix(n2, n3, u.x), u.y);
        }
        // feTurbulence type="fractalNoise", one and two octaves: 0..1 around 0.5.
        float fractal1(float2 p, float k) { return (gnoise(p, k) + 1.0) * 0.5; }
        float fractal2(float2 p, float k) { return (gnoise(p, k) + gnoise(p * 2.0, k) * 0.5 + 1.0) * 0.5; }
    """

    /**
     * The ink over a page's area. `content` is the page's text alone on nothing, read blended between pixels. Per pixel,
     * as the SVG filter: (1) the rough edge (feDisplacementMap); (2) a blur (feGaussianBlur as four blended samples);
     * (3) the weight, the stroke's soft edge moved a fraction of a pixel (moving the font's weight axis would re-lay the
     * book), and a dry ink's edge moved by the paper's height; (4) the seven-step alpha table at four points a quarter
     * pixel apart, so its steep rise does not stair-step edges; (5) density and breaks; (6) the paper's height felt by
     * its tooth; (7) Carbon's blue, the hairline, the carved and specked finishes; (8) the opacity. Lengths are device
     * px; `unit` is device px per CSS px of the filter at its tuned size, so the effect scales with the letters.
     */
    const val INK = NOISE + """
        uniform shader content;
        uniform shader relief;
        uniform float unit;
        uniform float css;         // device pixels per CSS px
        uniform float grain;       // how much of a CSS px widens the blur (a twelfth would be a CSS pixel's box)
        uniform float2 seed;
        uniform float2 roughF;
        uniform float rough;
        uniform float blur;
        uniform float4 tableA;     // the alpha table's first four steps
        uniform float3 tableB;     // and its last three
        uniform float2 densF;
        uniform float densMul;
        uniform float densAdd;
        uniform float2 holesF;
        uniform float holesMul;
        uniform float holesAdd;
        uniform float hair;        // the hairline's alpha under the letters, 0 for none
        uniform float cool;        // 0 none, 1 by day, 2 by night
        uniform float finish;      // 0 none, 1 carved, 2 specked
        uniform float opacity;
        uniform float thicken;     // device pixels a stroke's edge moves out (in, below 0)
        uniform float tooth;       // how much of the paper's height the ink feels, 0 (flat) to 1 (all of it)
        uniform float grip;        // how hard a dry ink meets that height: its breaks moved by this much at the full tooth
        uniform float paperGrain;  // how wide the height's ridges and valleys are, device pixels (0 none): the guard
        uniform shader coverage;   // the text drawn at 1/coverStep: a pixel of it is a square of coverStep px of the page
        uniform float coverStep;   // device pixels a coverage pixel stands for: the reach, rounded up

        float alphaAt(float2 q) { return float(content.eval(q).a); }
        // Above 0 when a letter is within reach of xy: four blended reads half a coverage pixel each way take in the 3 × 3
        // coverage pixels round it, with no gap a thin stroke could slip through.
        float nearby(float2 xy) {
            float2 c = xy / coverStep;
            return float(coverage.eval(c + float2(0.5, 0.5)).a) + float(coverage.eval(c - float2(0.5, 0.5)).a)
                + float(coverage.eval(c + float2(0.5, -0.5)).a) + float(coverage.eval(c + float2(-0.5, 0.5)).a);
        }

        float curve(float a) {
            float x = clamp(a, 0.0, 1.0) * 6.0;
            if (x < 1.0) { return mix(tableA.x, tableA.y, x); }
            if (x < 2.0) { return mix(tableA.y, tableA.z, x - 1.0); }
            if (x < 3.0) { return mix(tableA.z, tableA.w, x - 2.0); }
            if (x < 4.0) { return mix(tableA.w, tableB.x, x - 3.0); }
            if (x < 5.0) { return mix(tableB.x, tableB.y, x - 4.0); }
            return mix(tableB.y, tableB.z, x - 5.0);
        }

        // The weight (the stroke's soft edge moved out or in by `th` pixels), then the table.
        float shape(float a, float spread, float th) {
            float b = clamp(a + th / spread * 1.6 * a * (1.0 - a), 0.0, 1.0);
            return curve(b);
        }

        // feFuncA type="table" tableValues="0 0 0 0 0.2 1 1": Aged's mask of the strokes' middles by night.
        float middles(float a) {
            float x = clamp(a, 0.0, 1.0) * 6.0;
            if (x <= 3.0) { return 0.0; }
            if (x <= 4.0) { return 0.2 * (x - 3.0); }
            if (x <= 5.0) { return 0.2 + 0.8 * (x - 4.0); }
            return 1.0;
        }

        // Read with blending, so an edge moved by a fraction of a pixel moves by that fraction.
        float4 textAt(float2 q) { return float4(content.eval(q)); }

        // A Gaussian blur of `sigma` px: four blended samples set apart so that, with the blend's own spread (a sixth of a
        // pixel, squared), they add up to it.
        float4 soften(float2 at, float sigma) {
            float d = sqrt(max(sigma * sigma - 0.1667, 0.0));
            // Under a twentieth of a pixel the four reads are one.
            if (d < 0.05) { return textAt(at); }
            return (textAt(at + float2(d, d)) + textAt(at - float2(d, d)) + textAt(at + float2(d, -d)) + textAt(at + float2(-d, d))) * 0.25;
        }

        // soften for what is measured against a drop cap's stroke, which is long: two rings of reads, so no copy of the
        // letter shows in it. Kept short, as every read of it adds to the shader's compile, the wait at an ink's first page.
        float4 broad(float2 at, float sigma, float k) {
            bool large = k > 1.0 && sigma >= 1.6;
            float4 c = soften(at, large ? 1.32 * sigma : sigma);
            if (!large) { return c; }
            float r = 0.7 * sigma;
            return c * 0.5 + (textAt(at + float2(r, 0.0)) + textAt(at - float2(r, 0.0)) + textAt(at + float2(0.0, r)) + textAt(at - float2(0.0, r))) * 0.125;
        }

        // The guard: how much of the paper a stroke here feels, 0 to 1. None under about half the paper's grain, all from
        // about its grain up, so a coarse paper cannot cut small type through. The stroke's width is its coverage blurred
        // by half the grain over its own (at least 0.75, so an edge reads as its stroke).
        float paperShare(float2 at, float a) {
            if (paperGrain <= 0.0) { return 1.0; }
            return smoothstep(0.3, 0.65, soften(at, 0.5 * paperGrain).a / max(a, 0.75));
        }

        half4 main(float2 xy) {
            // Most of a page is far from any letter: nothing to draw there, and no noise worked out.
            // A drop cap's larger ink reaches past what the coverage says, so its whole box is worked out.
            float k = sizeAt(xy);
            float around = alphaAt(xy) + nearby(xy);
            if (around <= 0.0 && k <= 1.0) { return half4(0.0); }

            // A length measured against the stroke, one of the edge, and the place in the grain's noise.
            float u = unit * k;
            float ue = unit * edgeOf(k);
            float2 p = xy / (unit * grainOf(k));
            // 1. The rough edge.
            float2 q = xy / ue * roughF + seed;
            float2 push = float2(fractal2(q, 0.0), fractal2(q, 1.0)) - 0.5;
            float2 at = xy + push * rough * ue;
            // 2. Softened by the filter's blur (`grain` of a CSS px could widen it).
            // On a drop cap the blur, which makes the darker rim, grows as the grain does: all of it left a haze outside.
            float soft = blur * unit * grainOf(k);
            float sigma = sqrt(soft * soft + css * css * grain);
            float spread = max(0.35, sigma);
            // The paper's height as the ink feels it: a dry ink's edge goes in where the paper dips, out on its peaks, by
            // its grip; thin strokes are spared (the guard). The paper is one size under every letter.
            float h = 0.5 + (float(relief.eval(xy).r) - 0.5) * tooth;
            float share = tooth > 0.0 && grip > 0.0 ? paperShare(xy, alphaAt(xy)) : 1.0;
            float th = thicken * k + max(grip, 0.0) * share * (h - 0.5) * rough * unit;
            // 3 and 4, the weight and the table, at four points a quarter pixel about this one, averaged.
            float4 c0 = soften(at + float2(0.25, 0.25), sigma);
            float4 c1 = soften(at + float2(-0.25, 0.25), sigma);
            float4 c2 = soften(at + float2(-0.25, -0.25), sigma);
            float4 c3 = soften(at + float2(0.25, -0.25), sigma);
            float ink = (shape(c0.a, spread, th) + shape(c1.a, spread, th) + shape(c2.a, spread, th) + shape(c3.a, spread, th)) * 0.25;
            float4 c = (c0 + c1 + c2 + c3) * 0.25;
            float a = c.a;
            float3 rgb = a > 0.0 ? trueInk(c.rgb / a) : float3(0.0);
            // 5. Density and breaks.
            float dens = clamp(fractal2(p * densF + seed + 31.0, 2.0) * densMul + densAdd, 0.0, 1.0);
            // 6. The paper's height (h, above): in a valley a break's noise rises, on a peak it falls, by the ink's grip.
            float holes = clamp((fractal1(p * holesF + seed + 67.0, 3.0) + grip * share * (0.5 - h)) * holesMul + holesAdd, 0.0, 1.0);
            float outA = ink * dens * holes;
            // 7. Carbon's blue: by day the dark letters a hair toward blue-black, by night the light ones a hair cooler.
            if (cool > 1.5) { rgb = float3(rgb.r * 0.94, rgb.g * 0.97, rgb.b); }
            else if (cool > 0.5) { rgb = clamp(float3(rgb.r * 0.9, rgb.g * 0.95, rgb.b + 0.06), 0.0, 1.0); }
            float4 o = float4(rgb * outA, outA);
            if (finish > 0.5 && finish < 1.5) {
                // Carved: 55% at the letter's upper edge, 90% in its body, all of it at its foot; a thing of the edge.
                float down = textAt(xy - float2(0.0, 0.5 * ue)).a;
                float up = textAt(xy + float2(0.0, 0.5 * ue)).a;
                o *= clamp((0.55 + 0.35 * down) * up - up + 1.0, 0.0, 1.0);
            } else if (finish > 1.5) {
                // Specked: the middle of each stroke kept at 62% under the wear, so it never cuts a letter through.
                float wide = broad(xy, 0.45 * u, k).a;
                float4 cc = float4(content.eval(xy));
                float4 core = float4((cc.a > 0.0 ? trueInk(cc.rgb / cc.a) : float3(0.0)) * cc.a, cc.a) * (middles(wide) * 0.62);
                o = o + core * (1.0 - o.a);
            }
            if (hair > 0.0) {
                // A light copy of the letters half a pixel down, under them (#fffdf5).
                float h = textAt(xy - float2(0.0, 0.5 * ue)).a * hair;
                o = o + float4(1.0, 0.99216, 0.96078, 1.0) * h * (1.0 - o.a);
            }
            return half4(o * opacity);
        }
    """

    /**
     * The lab inks (core LabInks) over the same picture of the page's letters. Lengths are device px; `L` is device px
     * per lab px (density × type size / 17). The lab works from each pixel's distance to the edge; here the edge is the
     * coverage moved by roughness, weight and softness, and `footStrip` (FootStrip) gives each row's place in its line.
     * The bleed comes from a wider blur of the letters, halved, so no word is blurred. Where a letter covers a pixel its
     * ink is never lighter than `least`, the alpha at which the text reaches 4.5:1 over the page.
     */
    const val LAB = NOISE + """
        uniform shader content;
        uniform shader relief;
        uniform shader footStrip;
        uniform float foot;
        uniform float carved;
        uniform float least;
        uniform float L;
        uniform float2 seed;
        uniform float strength;
        uniform float body;
        uniform float floorQ;
        uniform float thicken;     // device pixels the edge moves out (in, below 0)
        uniform float sigma;       // the softness, as a blur in device pixels
        uniform float rough;       // lab pixels the edge moves either way, at most a quarter of this
        uniform float roughGrain;  // lab pixels a cell of the roughness noise
        uniform float heavy;
        uniform float rim;
        uniform float dry;
        uniform float dryGrain;
        uniform float grip;
        uniform float bleed;
        uniform float bleedReach;  // device pixels
        uniform float feather;
        uniform float thirst;
        uniform float tooth;
        uniform float paperGrain;
        uniform float dent;
        uniform float lightText;   // 1 when the text is paler than the page
        uniform float ratio;       // the text's luminance over the page's, held 0.003..0.97
        uniform float2 lums;       // the page's luminance and the text's, in linear light
        uniform float2 encs;       // the same as the screen's own values (sRGB-encoded)
        uniform float opacity;
        uniform shader coverage;
        uniform float coverStep;

        // As INK's nearby.
        float nearby(float2 xy) {
            float2 c = xy / coverStep;
            return float(coverage.eval(c + float2(0.5, 0.5)).a) + float(coverage.eval(c - float2(0.5, 0.5)).a)
                + float(coverage.eval(c + float2(0.5, -0.5)).a) + float(coverage.eval(c + float2(-0.5, 0.5)).a);
        }

        // A lattice value 0..1 with no period across a page: the 251-cell lattice moved for each block of it.
        float cell(float2 c, float k) {
            float2 m = mod(c, 251.0);
            float2 b = mod(floor(c / 251.0), 251.0);
            return perm(perm(perm(m.x) + m.y) + mod(37.0 * k + 7.0 * b.x + 13.0 * b.y, 251.0)) / 251.0;
        }
        // Value noise, 0..1, cells of one unit.
        float vn(float2 p, float k) {
            float2 i = floor(p);
            float2 f = p - i;
            float2 u = f * f * (3.0 - 2.0 * f);
            return mix(mix(cell(i, k), cell(i + float2(1.0, 0.0), k), u.x), mix(cell(i + float2(0.0, 1.0), k), cell(i + float2(1.0, 1.0), k), u.x), u.y);
        }

        float4 textAt(float2 q) { return float4(content.eval(q)); }
        float4 soften(float2 at, float s) {
            float d = sqrt(max(s * s - 0.1667, 0.0));
            if (d < 0.05) { return textAt(at); }
            return (textAt(at + float2(d, d)) + textAt(at - float2(d, d)) + textAt(at + float2(d, -d)) + textAt(at + float2(-d, d))) * 0.25;
        }
        // As INK's broad.
        float4 broad(float2 at, float s, float k) {
            bool large = k > 1.0 && s >= 1.6;
            float4 c = soften(at, large ? 1.32 * s : s);
            if (!large) { return c; }
            float r = 0.7 * s;
            return c * 0.5 + (textAt(at + float2(r, 0.0)) + textAt(at - float2(r, 0.0)) + textAt(at + float2(0.0, r)) + textAt(at - float2(0.0, r))) * 0.125;
        }
        // soften with its four reads drawn out along `dir` (a unit vector, or none) by `k` of their length.
        float4 softenAlong(float2 at, float s, float2 dir, float k) {
            float d = sqrt(max(s * s - 0.1667, 0.0));
            if (d < 0.05) { return textAt(at); }
            float2 a = float2(d, d);
            float2 b = float2(d, -d);
            a += k * dot(a, dir) * dir;
            b += k * dot(b, dir) * dir;
            return (textAt(at + a) + textAt(at - a) + textAt(at + b) + textAt(at - b)) * 0.25;
        }

        // The guard, as INK's paperShare.
        float paperShare(float2 at, float a) {
            if (paperGrain <= 0.0) { return 1.0; }
            return smoothstep(0.3, 0.65, soften(at, 0.5 * paperGrain).a / max(a, 0.75));
        }
        // The letter's coverage with its edge moved out by `grow` pixels.
        float grown(float a, float grow, float soft) {
            float spread = max(0.35, soft);
            return clamp(a + grow / spread * 1.6 * a * (1.0 - a), 0.0, 1.0);
        }
        // A share of the way from the page to the text in linear light, as the lab mixes them, made the alpha that gives
        // the same luminance when the letters are drawn over the page in the screen's own values, as Android draws them.
        float shown(float A) {
            float d = encs.y - encs.x;
            if (abs(d) < 0.002) { return A; }
            float y = max(mix(lums.x, lums.y, A), 0.0);
            float e = y <= 0.0031308 ? 12.92 * y : 1.055 * pow(y, 1.0 / 2.4) - 0.055;
            return clamp((e - encs.x) / d, 0.0, 1.0);
        }
        // Ink amount to alpha: on a light page as the lab's multiply of the page by the ink; on a dark one its own curve.
        float alphaOf(float d) {
            if (d <= 0.0) { return 0.0; }
            float A;
            if (lightText < 0.5) {
                float g = mix(0.02, 3.0, body);
                float dd = (1.0 - exp(-g * d)) / (1.0 - exp(-g));
                A = clamp((1.0 - pow(ratio, dd)) / (1.0 - ratio), 0.0, 1.0);
            } else {
                float g = mix(0.3, 3.2, body);
                A = pow(clamp((1.0 - exp(-g * d)) / mix(1.0 - exp(-g), 1.0, body * body), 0.0, 1.0), mix(2.2, 1.0, body));
            }
            return shown(A);
        }

        half4 main(float2 xy) {
            // Nothing within reach: the pixel stays clear. A drop cap's box is worked out whole, as INK's.
            float k = sizeAt(xy);
            float around = textAt(xy).a + nearby(xy);
            if (around <= 0.0 && k <= 1.0) { return half4(0.0); }

            // A lab px measured against the stroke, how the edge grows, and the place in the grain's noise.
            float l = L * k;
            float ge = edgeOf(k);
            float soft = sigma * ge;
            float2 p = xy / (L * grainOf(k)) + seed;
            float r0 = float(relief.eval(xy).r);
            float h = 0.5 + (r0 - 0.5) * tooth;
            // The edge: pushed by the roughness, moved by the weight, softened; a dry ink's edge goes in where the paper
            // dips and out on its peaks, by its grip. Thin strokes are spared the paper (the guard).
            float share = tooth > 0.0 && grip > 0.0 ? paperShare(xy, textAt(xy).a) : 1.0;
            // The paper is one size under every letter: its part of the edge does not grow with a drop cap.
            float en = (vn((xy / (L * ge) + seed) / roughGrain + 31.0, 0.0) - 0.5) * ge + max(grip, 0.0) * share * 2.0 * (0.5 - h);
            float grow = thicken * k - en * rough * 0.5 * L;
            float4 c = soften(xy, soft);
            float bm = grown(c.a, grow, soft);
            float3 rgb = c.a > 0.0 ? trueInk(c.rgb / c.a) : float3(0.0);
            // How much ink: heavy strokes, toward the foot, the rim, the grip.
            float tone = 1.0;
            if (heavy != 0.0) {
                float thick = broad(xy, 0.55 * l, k).a;
                tone *= mix(1.0, 0.42 + 1.16 * smoothstep(0.27, 0.74, thick), heavy);
            }
            float4 strip = float4(footStrip.eval(float2(0.5, xy.y)));
            // Not on a drop cap: the strip is a line's, and a cap stands across several.
            if (k <= 1.0) { tone *= mix(1.0, 0.66 + 0.62 * strip.r, foot); }
            if (rim != 0.0) {
                float inner = soften(xy, 0.21 * l).a;
                tone *= 1.0 + rim * (clamp((1.0 - inner) * 2.0, 0.0, 1.0) - 0.55) * 0.9;
            }
            if (grip < 0.0) { tone *= 1.0 + (-grip) * 0.7 * (0.5 - h); }
            tone = max(tone, 0.05);
            // The break-up: where the type did not touch the paper.
            float pk = clamp(grip, 0.0, 1.0) * 0.8 * share;
            float n = vn(p / dryGrain + 71.0, 5.0) * 0.6 + vn(p / dryGrain * 2.3 + 77.0, 6.0) * 0.4;
            float fld = mix(n, 1.0 - h, pk);
            float contact = smoothstep(-0.22, 0.22, tone * 0.9 + 0.6 - dry * 1.15 - (fld - 0.5) * 1.4 * (0.25 + dry));
            float q = max(tone * (0.12 + 0.88 * contact), floorQ);
            // Pale text on a dark page: the coverage scales the alpha, as the letters' smoothed edge through the curve would
            // show a faint ring round each letter. Dark text on a light page keeps the lab's way.
            float a1 = lightText > 0.5 ? alphaOf(strength * q) * bm : alphaOf(bm * strength * q);
            // Which way the letter's edge faces the light from the top left: +1 its lower right sides, -1 its upper left
            // (for the dent beside it and the carved edge inside it).
            float facing = 0.0;
            if (dent != 0.0 || carved != 0.0) {
                float e = 1.5;
                float2 g = -float2(textAt(xy + float2(e, 0.0)).a - textAt(xy - float2(e, 0.0)).a, textAt(xy + float2(0.0, e)).a - textAt(xy - float2(0.0, e)).a);
                float len = length(g);
                if (len > 0.001) { facing = dot(g / len, float2(0.7071, 0.7071)); }
            }
            // Carved: inside the letter, to about 0.55 lab px in from its edge, the lit side takes more light (pale ink
            // brighter, dark ink lighter) and the shaded side less; nothing outside the letter.
            if (carved != 0.0) {
                float band = clamp((1.0 - soften(xy, 0.3 * L * ge).a) * 2.0, 0.0, 1.0);
                float carve = 1.0 + carved * facing * band * 0.9;
                a1 = clamp(a1 * (lightText > 0.5 ? carve : 2.0 - carve), 0.0, 1.0);
            }
            a1 = max(a1, least * bm);
            // The bleed: a halo outside the letters as far as the paper's thirst lets it go, broken up, halved.
            float ah = 0.0;
            float3 rgbh = rgb;
            if (bleed > 0.0) {
                float rp = bleedReach * ge * (0.35 + 1.3 * thirst);
                // Drawn out along the paper's fibers, across the height's slope: the wide blur most, the near half as much.
                float2 slope = float2(float(relief.eval(xy + float2(1.5, 0.0)).r) - r0, float(relief.eval(xy + float2(0.0, 1.5)).r) - r0);
                float sl = length(slope);
                float2 along = sl > 0.001 ? float2(-slope.y, slope.x) / sl : float2(0.0);
                float drawn = clamp(sl * 6.0, 0.0, 1.0) * tooth * 1.5;
                float4 cn = softenAlong(xy, max(rp * 0.5, 0.4), along, drawn * 0.5);
                float4 cw = softenAlong(xy, max(rp * 1.2, 0.6), along, drawn);
                if (cn.a > 0.0) { rgbh = trueInk(cn.rgb / cn.a); } else if (cw.a > 0.0) { rgbh = trueInk(cw.rgb / cw.a); }
                float near = cn.a;
                float wide = cw.a;
                float fn = vn(p / 0.8 + 91.0, 8.0);
                float soak = mix(fn, 0.5 * (fn + 1.0 - h), 0.5);
                float halo = clamp(near * 2.0 * (1.0 + (soak - 0.5) * feather * 1.6), 0.0, 1.0) * (1.0 - bm);
                float wash = wide * (1.0 - bm);
                ah = alphaOf((halo * 0.55 + wash * wash * 0.5 * soak) * bleed * (0.4 + 0.8 * thirst) * 0.5);
            }
            // Each part in the color of the letters it comes from: away from a letter there is no color of its own.
            float a = a1 + ah * (1.0 - a1);
            float4 o = float4(rgb * a1 + rgbh * ah * (1.0 - a1), a);
            // The dent: the page round the letter lit or shaded as its edge faces the light from the top left.
            if (dent != 0.0) {
                if (facing != 0.0) {
                    float edge = soften(xy, 0.3 * L * ge).a;
                    float band = 1.0 - abs(edge * 2.0 - 1.0);
                    float emb = facing * band * dent * 0.043 * mix(1.0, 0.4, bm);
                    float da = clamp(abs(emb), 0.0, 1.0);
                    float4 d = emb > 0.0 ? float4(da, da, da, da) : float4(0.0, 0.0, 0.0, da);
                    o = o + d * (1.0 - o.a);
                }
            }
            return half4(o * opacity);
        }
    """
}
