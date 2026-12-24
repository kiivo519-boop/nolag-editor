"""Shaders of this fork's own effects, ported from Beatframe."""

HASH = """float h1(float n) { n = fract(n * 0.1031); n *= n + 33.33; n *= n + n; return fract(n); }
float h2(float2 p) { float3 q = fract(float3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
"""
NOISE = """float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h2(i), h2(i + float2(1.0, 0.0)), f.x), mix(h2(i + float2(0.0, 1.0)), h2(i + float2(1.0, 1.0)), f.x), f.y);
}
"""
LUMA = "float luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }\n"

SCHIZO = HASH + LUMA + """float2 fold(float2 uv) { return 1.0 - abs(1.0 - mod(uv, 2.0)); }
float tier(float x, float a, float b) { return smoothstep(a, b, x); }
half4 main(float2 xy) {
    float l = clamp(chaos / 100.0, 0.0, 1.0);
    if (l < 0.001) return image.eval(xy);
    float beatOn = step(0.5, sync);
    float turn = floor(cycles) + beatOn * floor(beatIndex) * 53.0;
    float id = mod(turn, 997.0) * 13.0 + floor(seed) * 7.0 + 1.0;
    float t1 = tier(l, 0.0, 0.25);
    float t2 = tier(l, 0.2, 0.5);
    float t3 = tier(l, 0.45, 0.75);
    float t4 = tier(l, 0.75, 1.0);
    float pulse = mix(exp(-fract(cycles) * 5.0) * (h1(id) > 0.4 ? 1.0 : 0.35), beat, beatOn);
    float shake = (0.012 * t1 + 0.05 * t3 + 0.06 * t4) * (0.4 + pulse);
    float2 jump = (float2(h1(id + 1.0), h1(id + 2.0)) - 0.5) * 2.0 * shake;
    float zoom = 1.0 + pulse * (0.05 * t1 + 0.15 * t2 + 0.25 * t4);
    float twist = (h1(id + 3.0) - 0.5) * (0.35 * t3 + 0.6 * t4) + (h1(id + 9.0) > 0.5 ? 1.0 : -1.0) * pulse * 0.2 * t4;
    float fish = (0.45 * t3 + 0.45 * t4) * (0.6 + 0.4 * h1(id + 4.0));
    float split = 0.006 * t1 + 0.012 * t2 + 0.02 * t3 + 0.03 * pulse * t2;
    float glitch = clamp(t3 * (h1(id + 5.0) > 0.35 ? 1.0 : 0.25) + 0.3 * t4, 0.0, 1.4);
    float pix = h1(id + 6.0) > 0.55 ? 0.012 * t3 + 0.03 * t4 : 0.0;
    float2 box = max(size, float2(1.0));
    float2 ar = float2(box.x / box.y, 1.0);
    float2 p = (xy / box - 0.5) * ar / zoom;
    float cs = cos(twist);
    float sn = sin(twist);
    p = float2(cs * p.x - sn * p.y, sn * p.x + cs * p.y);
    p *= 1.0 + fish * (dot(p, p) * 1.3 - 0.35);
    float2 uv = p / ar + 0.5 + jump;
    float rows = mix(8.0, 40.0, h1(id + 2.7));
    float row = floor(uv.y * rows);
    float hit = step(1.0 - glitch * 0.6, h2(float2(row, mod(id, 977.0))));
    uv.x += (h2(float2(row, mod(id, 977.0) + 4.1)) - 0.5) * 0.3 * glitch * hit;
    if (pix > 0.0005) {
        float2 bs = float2(pix, pix * ar.x);
        uv = (floor(uv / bs) + 0.5) * bs;
    }
    float s = split * (1.0 + hit);
    float2 inside = box - 1.0;
    half4 c = image.eval(fold(uv) * inside + 0.5);
    half4 r = image.eval(fold(uv + float2(s, 0.0)) * inside + 0.5);
    half4 b = image.eval(fold(uv - float2(s, 0.0)) * inside + 0.5);
    float a = float(max(max(r.a, c.a), b.a));
    if (a <= 0.0) return half4(0.0);
    float3 col = float3(r.r, c.g, b.b) / a;
    float spin = colors < 0.5 ? h1(id + 7.0) * 6.2832 * t3 : 0.0;
    float3 k = float3(0.57735);
    col = col * cos(spin) + cross(k, col) * sin(spin) + k * dot(k, col) * (1.0 - cos(spin));
    float y = luma(col);
    col = mix(float3(y), col, 1.0 + 1.2 * t2 + 1.3 * t4);
    col = (col - 0.5) * (1.0 + 0.4 * t2 + 0.7 * t4) + 0.5;
    float3 tint = colors < 0.5 ? float3(0.4, 1.5, 0.3) : (colors < 1.5 ? float3(1.6, 0.15, 0.1) : float3(1.0));
    float tintBy = colors > 1.5 ? 0.5 * t2 + 0.5 * t4 : 0.3 * t2 + 0.35 * t4;
    col = mix(col, clamp(y * tint, 0.0, 1.0), tintBy);
    col = mix(col, 1.0 - col, h1(id + 8.0) > 0.55 ? t4 : 0.0);
    col = mix(col, float3(1.0), pulse * pulse * (0.45 * t2 + 0.35 * t4) * clamp(flash, 0.0, 1.0));
    return half4(half3(clamp(col, 0.0, 1.0) * a), half(a));
}
"""

BREAKCORE = HASH + LUMA + """half4 main(float2 xy) {
    float flare = sync < 0.5 ? 0.0 : beat;
    float a = clamp(strength, 0.0, 1.0) * (sync > 1.5 ? beat : 1.0);
    if (a < 0.002) return image.eval(xy);
    float step_ = mod(floor(cycles) + (sync < 0.5 ? 0.0 : floor(beatIndex) * 37.0), 997.0) + 1.0;
    float2 box = max(size, float2(1.0));
    float2 uv = xy / box;
    float cells = mix(110.0, 9.0, clamp(pixels, 0.0, 1.0));
    float2 grid = float2(cells * box.x / box.y, cells);
    float2 big = floor(uv * grid / 4.0) + step_ * 3.17;
    float2 cell = (floor(uv * grid) + 0.5) / grid;
    float2 at = mix(uv, cell, step(1.0 - a * 0.9, h2(big + 3.1)));
    at.x += step(1.0 - a * 0.45, h2(big + 7.7)) * (h2(big + 1.3) - 0.5) * 0.3 * a;
    float2 inside = box - 1.0;
    bool within = uv.x >= 0.0 && uv.x <= 1.0 && uv.y >= 0.0 && uv.y <= 1.0;
    if (within) at = clamp(at, 0.0, 1.0);
    half4 c = image.eval(at * inside + 0.5);
    float strip = floor(uv.x * grid.x * 0.5) + step_ * 1.31;
    if (within && h2(float2(strip, 11.0)) > 1.0 - clamp(sorting, 0.0, 1.0) * a) {
        float len = 0.06 + 0.34 * h2(float2(strip, 5.0));
        half4 best = c;
        float top = luma(float3(c.rgb));
        for (int i = 1; i < 14; i++) {
            half4 s = image.eval(float2(at.x, clamp(at.y - float(i) / 13.0 * len, 0.0, 1.0)) * inside + 0.5);
            float l = luma(float3(s.rgb));
            if (l > top) { top = l; best = s; }
        }
        if (top > 0.2) c = best;
    }
    float alpha = float(c.a);
    if (alpha <= 0.0) return half4(0.0);
    float3 col = float3(c.rgb) / alpha;
    float l = luma(col);
    float3 pal = 0.5 + 0.5 * cos(6.2832 * (float3(0.0, 0.33, 0.67) + l * 1.6 + step_ * 0.131));
    float3 post = floor(col * 4.0 + 0.5) / 4.0;
    float acidBy = clamp(acid, 0.0, 1.0) * mix(0.55, 1.0, step(0.5, h2(big + 9.0)));
    col = mix(col, mix(post, pal, 0.7), acidBy * a);
    col = mix(col, pal.bgr, step(1.0 - a * 0.14, h2(big + 13.0)));
    float f = clamp(flare * flash * clamp(strength, 0.0, 1.0), 0.0, 1.0);
    col = mix(col, 1.0 - col, smoothstep(0.3, 0.6, f)) + f * 0.2;
    return half4(half3(clamp(col, 0.0, 1.0) * alpha), half(alpha));
}
"""

STROBE = """float ease(float x) { return smoothstep(0.0, 1.0, x); }
half4 main(float2 xy) {
    half4 c = image.eval(xy);
    float on = clamp(length_, 0.01, 0.99);
    bool byBeat = sync > 0.5;
    float phase = byBeat ? beatTime * max(frequency, 0.01) : fract(cycles);
    float index = byBeat ? floor(beatIndex) : floor(cycles);
    float edge = clamp(softness, 0.0, 1.0) * on * 0.5;
    float k = phase >= on || phase < 0.0 || (byBeat && beat <= 0.0) ? 0.0 : (edge < 0.0001 ? 1.0 : ease(phase / edge) * ease((on - phase) / edge));
    half4 flash = alternate > 0.5 && mod(index, 2.0) > 0.5 ? color2 : color;
    k *= clamp(strength, 0.0, 1.0) * float(flash.a);
    return half4(mix(c.rgb, flash.rgb * c.a, half(k)), c.a);
}
"""

# The shape an outline or a fire hugs: r is how solid a point is, g is 1 when it was read from the picture's bright parts.
SHAPE = LUMA + """float open(float2 at) { return float(image.eval(at * size).a); }
half4 main(float2 xy) {
    float bright = source > 1.5 ? 1.0 : 0.0;
    if (source < 0.5) {
        float full = min(min(min(open(float2(0.02, 0.02)), open(float2(0.98, 0.02))), min(open(float2(0.02, 0.98)), open(float2(0.98, 0.98)))),
                         min(min(open(float2(0.5, 0.02)), open(float2(0.5, 0.98))), min(open(float2(0.02, 0.5)), open(float2(0.98, 0.5)))));
        bright = step(0.99, full);
    }
    half4 c = 0.25 * (image.eval(xy + float2(-0.25, -0.25)) + image.eval(xy + float2(0.25, -0.25)) + image.eval(xy + float2(-0.25, 0.25)) + image.eval(xy + float2(0.25, 0.25)));
    float m = bright > 0.5 ? smoothstep(0.45, 0.62, luma(float3(c.rgb))) : float(c.a);
    return half4(half(m), half(bright), 0.0, 1.0);
}
"""


def soften(name, source, reach):
    """A round blur of [source] over [reach] of the layer's short side."""
    return f"""half4 main(float2 xy) {{
    float r = {reach} * min(size.x, size.y);
    float sum = float({source}.eval(xy).r) * 0.14;
    float w = 0.14;
    for (int i = 0; i < 16; i++) {{
        float f = sqrt((float(i) + 0.5) / 16.0);
        float a = float(i) * 2.39996;
        float k = 1.0 - 0.75 * f * f;
        sum += k * float({source}.eval(xy + float2(cos(a), sin(a)) * f * r).r);
        w += k;
    }}
    return half4(half(sum / w), 0.0, 0.0, 1.0);
}}
"""


FIRE_RISE = """half4 main(float2 xy) {
    float power = max(strength, 0.0) * (1.0 + flare * beat);
    float climb = 0.33 * height * (0.85 + 0.4 * beat * min(flare, 1.0)) * (0.7 + 0.5 * min(power, 1.5)) * size.y;
    float sum = 0.0;
    float w = 0.0;
    for (int i = 0; i < 16; i++) {
        float f = float(i) / 15.0;
        float k = exp(-f * 3.2);
        sum += k * float(soft.eval(xy + float2(0.0, f * climb)).r);
        w += k;
    }
    return half4(half(clamp(sum / w * 2.4, 0.0, 1.0)), 0.0, 0.0, 1.0);
}
"""

FIRE_FLAME = HASH + NOISE + """float fbm(float2 p) {
    float a = 0.0;
    float amp = 0.5;
    for (int i = 0; i < 4; i++) {
        a += amp * noise(p);
        p = p * 2.03 + float2(1.7, 9.2);
        amp *= 0.55;
    }
    return a / 0.9;
}
half4 main(float2 xy) {
    float power = max(strength, 0.0) * (1.0 + flare * beat);
    float2 p = float2(xy.x, -xy.y) / max(size.y, 1.0) + float2(20.0, 20.0);
    float go = mod(cycles, 600.0);
    float sway = (noise(float2(p.y * 4.0 - go * 1.3, 3.1)) - 0.5) * 0.025 * size.x;
    float up = float(rise.eval(xy + float2(sway, 0.0)).r);
    float na = fbm(float2(p.x * 7.0, p.y * 4.5 - go * 1.1 + 700.0));
    float nb = fbm(float2(p.x * 11.0 + 5.0, p.y * 7.0 - go * 0.7 + 700.0));
    float n = 0.6 * na + 0.4 * nb;
    float ms = float(shape.eval(xy).r);
    float edge = clamp(up - 0.85 * ms, 0.0, 1.0);
    float tongues = smoothstep(0.28, 0.72, n);
    float f = edge * (0.12 + 1.25 * tongues * tongues) * (0.6 + 0.6 * min(power, 2.0));
    f = max(f * 1.2 - 0.1 - 0.3 * (1.0 - up), 0.0);
    f = f / (1.0 + 0.32 * f * f);
    return half4(half(f), half(n), half(up), 1.0);
}
"""

FIRE = LUMA + """float3 heat(float x) {
    float3 c = max(float3(color.rgb), 0.02);
    float3 o = mix(float3(0.0), c * c * 0.5, smoothstep(0.0, 0.25, x));
    o = mix(o, mix(c * c, c, 0.6), smoothstep(0.25, 0.45, x));
    o = mix(o, min(c * 1.15, 1.0), smoothstep(0.45, 0.65, x));
    o = mix(o, mix(sqrt(c), float3(1.0), 0.2), smoothstep(0.65, 0.85, x));
    return mix(o, float3(1.0, 1.0, 0.95), smoothstep(0.85, 1.0, x));
}
half4 main(float2 xy) {
    half4 src = image.eval(xy);
    float power = max(strength, 0.0) * (1.0 + flare * beat);
    if (power < 0.005) return src;
    float4 sh = float4(shape.eval(xy));
    float bright = step(0.5, sh.g);
    float ms = bright > 0.5 ? smoothstep(0.45, 0.62, luma(float3(src.rgb))) : float(src.a);
    float4 fl = float4(flame.eval(xy));
    float3 col = heat(fl.r) * (1.0 - 0.92 * ms) * min(1.0, 0.65 + 0.35 * power);
    float side = min(size.x, size.y);
    float g = 0.0;
    for (int i = 0; i < 8; i++) {
        float an = float(i) * 0.7854;
        g += float(flame.eval(xy + float2(cos(an), sin(an)) * side * (i < 4 ? 0.02 : 0.042)).r);
    }
    float3 haze = heat(g / 8.0 * 0.85) * 0.5 * min(1.0, power);
    col += haze * (1.0 - ms) * (1.0 - col);
    float wide = float(broad.eval(xy).r);
    float rim = ms * clamp((1.0 - wide) * 2.2, 0.0, 1.0) * clamp(fl.b * 1.5, 0.0, 1.0);
    float lit = clamp(light, 0.0, 1.0) * min(1.0, power);
    float3 glow = mix(float3(color.rgb), float3(1.0), 0.15) * rim * lit * (0.6 + 0.6 * fl.g) + haze * ms * lit;
    float a = float(src.a);
    if (bright > 0.5) {
        float3 base = float3(src.rgb) + glow * (a - float3(src.rgb));
        return half4(half3(a - (a - base) * (1.0 - col)), src.a);
    }
    float3 base = float3(src.rgb) + glow * a * (1.0 - float3(src.rgb));
    float over = clamp(max(col.r, max(col.g, col.b)) * 0.9, 0.0, 1.0) * smoothstep(0.0, 0.35, max(fl.r, g / 8.0));
    over = max(over, min(col.r, min(col.g, col.b)));
    float outA = clamp(a + (1.0 - a) * over, 0.0, 1.0);
    return half4(half3(min(base + (1.0 - a) * col, float3(outA))), half(outA));
}
"""

NEON = HASH + NOISE + LUMA + """half4 main(float2 xy) {
    half4 src = image.eval(xy);
    float bright = max(brightness, 0.0) * (1.0 + flare * beat);
    if (bright < 0.005) return src;
    float by = step(0.5, float(shape.eval(xy).g));
    float ms = by > 0.5 ? smoothstep(0.45, 0.62, luma(float3(src.rgb))) : float(src.a);
    float own = float(shape.eval(xy).r);
    float dil = own;
    float reach = max(width, 0.5) + 2.0;
    for (int i = 0; i < 12; i++) {
        float an = float(i) * 0.5236;
        float2 d = float2(cos(an), sin(an)) * reach;
        dil = max(dil, float(shape.eval(xy + d).r));
        dil = max(dil, float(shape.eval(xy + d * 0.5).r) * 0.9);
    }
    float edge = smoothstep(0.05, 0.6, clamp(dil - ms, 0.0, 1.0));
    float wide = float(broad.eval(xy).r);
    float halo = clamp(wide * 1.25, 0.0, 1.0) * (1.0 - ms);
    float2 p = xy / max(size.y, 1.0);
    float clock = mod(time, 600.0);
    float run = noise(p * 38.0 + float2(clock * 6.0, 900.0 - clock * 4.0));
    float shim = clamp(flicker, 0.0, 1.0);
    float buzz = 1.0 - shim * 0.6 * step(0.82, h2(float2(floor(clock * 18.0), 2.3)));
    float line = edge * (1.0 - shim * 0.5 + shim * 0.9 * run) * buzz;
    halo *= max(glow, 0.0) * (0.85 + 0.15 * run) * buzz;
    float3 tint = float3(color.rgb) * float(color.a);
    float3 core = mix(tint, float3(1.0), smoothstep(0.1, 0.6, own) * 0.65 * float(color.a));
    float3 col = min((core * line * 1.3 + tint * halo * 0.9) * bright, float3(1.0));
    float inner = ms * clamp((1.0 - wide) * 2.0, 0.0, 1.0) * clamp(glow, 0.0, 2.0);
    float3 light = tint * inner * 0.45 * bright;
    float a = float(src.a);
    if (by > 0.5) {
        float3 base = min(float3(src.rgb) + light * (a - float3(src.rgb)), float3(a));
        return half4(half3(a - (a - base) * (1.0 - col * (1.0 - ms))), src.a);
    }
    float3 base = min(float3(src.rgb) + light * a * (1.0 - float3(src.rgb)), float3(a));
    float over = clamp(max(col.r, max(col.g, col.b)), 0.0, 1.0);
    float outA = a + (1.0 - a) * over;
    return half4(half3(min(base + (1.0 - a) * col, float3(outA))), half(outA));
}
"""

# How far the nearest solid point is (r: 0 at the shape, 1 at the outline's far side) and how much of the outline covers a point (g).
RING = HASH + """half4 main(float2 xy) {
    float unit = size.x > 0.0 ? 1.0 : 0.0;
    float reach = max(width, 0.0) * DOWN;
    float2 at = xy;
    if (style > 5.5) {
        float row = floor(xy.y / max(size.y, 1.0) * 28.0);
        float tick = mod(floor(cycles * 8.0), 997.0);
        at.x += step(0.78, h2(float2(row, tick))) * (h2(float2(row, tick + 3.7)) - 0.5) * reach * 5.0;
    }
    float own = float(shape.eval(at).r);
    float cover = own;
    float near = 3.0 * (1.0 - own);
    for (int i = 0; i < 16; i++) {
        float an = float(i) * 0.3927;
        float2 d = float2(cos(an), sin(an)) * reach;
        for (int k = 1; k <= 3; k++) {
            float f = float(k) / 3.0;
            float m = float(shape.eval(at + d * f).r);
            cover = max(cover, m);
            near = min(near, f + (1.0 - m) * 2.0);
        }
    }
    return half4(half(clamp(near, 0.0, 1.0)), half(cover), 0.0, unit);
}
"""

OUTLINE = HASH + NOISE + LUMA + """float3 rainbow(float h) { return clamp(abs(fract(h + float3(0.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0) - 1.0, 0.0, 1.0); }
half4 main(float2 xy) {
    half4 src = image.eval(xy);
    float boost = 1.0 + flare * beat;
    float4 sh = float4(shape.eval(xy));
    float by = step(0.5, sh.g);
    float own = by > 0.5 ? smoothstep(0.45, 0.62, luma(float3(src.rgb))) : float(src.a);
    float4 rg = float4(ring.eval(xy));
    float cover = smoothstep(0.15, 0.85, rg.g);
    float near = rg.r;
    float soft = clamp(float(broad.eval(xy).r) * 1.6, 0.0, 1.0) * clamp(glow * boost, 0.0, 2.0);
    float2 box = max(size, float2(1.0));
    float2 p = (xy / box - 0.5) * float2(box.x / box.y, 1.0);
    float ang = atan(p.y, p.x + 0.00001) / 6.2831853;
    float go = mod(cycles, 600.0);
    float tick = floor(go * 8.0);
    float3 one = float3(color.rgb);
    float3 two = float3(color2.rgb);
    float3 col = one;
    float a = max(cover, soft);
    if (style > 0.5 && style < 1.5) {
        col = rainbow(ang + go * 0.25);
    } else if (style > 1.5 && style < 2.5) {
        col = mix(one, float3(1.0), (1.0 - smoothstep(0.3, 0.75, near)) * cover * 0.7);
        a = max(cover, min(1.0, soft * 1.6)) * (0.88 + 0.12 * sin(go * 25.0 + h2(float2(tick, 1.0)) * 6.0));
    } else if (style > 2.5 && style < 3.5) {
        float2 q = float2(p.x, -p.y) * 9.0 + 50.0;
        float n = noise(q - float2(0.0, go * 3.0) + 1900.0) * 0.6 + noise(q * 2.3 - float2(0.0, go * 5.0) + 3900.0) * 0.4;
        float lick = 0.0;
        float weight = 0.0;
        for (int j = 0; j < 12; j++) {
            float fj = float(j) / 11.0;
            float k = 1.0 - 0.75 * fj;
            lick += k * float(ring.eval(xy + float2((n - 0.5) * max(width, 0.0) * 1.5 * fj, max(width, 0.0) * 4.5 * fj)).g);
            weight += k;
        }
        float tongues = smoothstep(0.25, 0.72, n);
        float hot = max(max(cover * (0.4 + 0.75 * tongues), lick / weight * 2.1 * tongues), soft * n);
        col = mix(one * one * 0.75, one, smoothstep(0.25, 0.6, hot));
        col = mix(col, mix(sqrt(max(one, 0.02)), float3(1.0), 0.45), smoothstep(0.75, 1.05, hot));
        a = smoothstep(0.12, 0.45, hot);
    } else if (style > 3.5 && style < 4.5) {
        float inner = 1.0 - smoothstep(0.4, 0.55, near);
        float outer = smoothstep(0.75, 0.9, near) * cover;
        col = inner > 0.5 ? one : two;
        a = max(max(inner * cover, outer), soft * 0.7);
    } else if (style > 4.5 && style < 5.5) {
        col = mix(one, two, step(0.5, fract(ang * 36.0 - go)));
    } else if (style > 5.5) {
        float pick = h2(float2(floor(xy.y / box.y * 28.0), tick + 9.1));
        col = pick < 0.4 ? float3(1.0, 0.1, 0.25) : (pick < 0.8 ? float3(0.1, 0.95, 1.0) : one);
        a *= step(0.12, h2(float2(tick, 4.2)));
    }
    a = clamp(a, 0.0, 1.0) * clamp(opacity, 0.0, 1.0);
    if (by > 0.5) return half4(half3(mix(float3(src.rgb), col * float(src.a), a * (1.0 - own))), src.a);
    return src + (1.0 - src.a) * half4(half3(col * a), half(a));
}
"""

# Blob tracking works on a grid of cells: the strongest spot of each cell, then its centre and size, then the marks.
TRACK_SMALL = LUMA + """half4 main(float2 xy) {
    half4 c = half4(0.0);
    for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) c += image.eval(xy + (float2(float(x), float(y)) - 1.0) * 0.33);
    c /= 9.0;
    return half4(half(luma(float3(c.rgb))), c.a, 0.0, 1.0);
}
"""

TRACK_FIELD = """float cellSide() { return max(min(size.x, size.y) / max(floor(density + 0.5), 1.0), 1.0); }
float want(float2 at) {
    if (at.x < 0.0 || at.y < 0.0 || at.x > size.x || at.y > size.y) return 0.0;
    half4 c = small.eval(at);
    if (find < 0.5) return float(c.r);
    if (find < 1.5) return float(c.g - c.r);
    float e = min(size.x, size.y) / 90.0;
    float gx = float(small.eval(at + float2(e, 0.0)).r - small.eval(at - float2(e, 0.0)).r);
    float gy = float(small.eval(at + float2(0.0, e)).r - small.eval(at - float2(0.0, e)).r);
    return clamp(length(float2(gx, gy)) + min(abs(gx), abs(gy)), 0.0, 1.0);
}
"""

TRACK_PEAK = TRACK_FIELD + """half4 main(float2 xy) {
    float c = cellSide();
    float2 cell = floor(xy / c);
    // Only the middle of a cell is read later.
    float2 off = abs(xy - (cell + 0.5) * c);
    if (max(off.x, off.y) > 2.0) return half4(0.0, 0.0, 0.0, 1.0);
    float best = 0.0;
    float mean = 0.0;
    float2 at = float2(0.5);
    for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
        float2 q = (float2(float(x), float(y)) + 0.5) / 8.0;
        float v = want((cell + q) * c);
        mean += v / 64.0;
        if (v > best) { best = v; at = q; }
    }
    return half4(half(at.x), half(at.y), half(best * step(0.03, best - mean)), 1.0);
}
"""

TRACK_SPOT = TRACK_FIELD + """half4 main(float2 xy) {
    float c = cellSide();
    float2 cell = floor(xy / c);
    // Only the middle of a cell is read later.
    float2 off = abs(xy - (cell + 0.5) * c);
    if (max(off.x, off.y) > 2.0) return half4(0.0, 0.0, 0.0, 1.0);
    half4 mine = peak.eval((cell + 0.5) * c);
    float best = float(mine.b);
    float need = find > 1.5 ? mix(0.6, 0.06, clamp(sensitivity, 0.0, 1.0)) : mix(0.97, 0.3, clamp(sensitivity, 0.0, 1.0));
    if (best < need) return half4(0.0, 0.0, 0.0, 1.0);
    float2 at = cell + float2(mine.rg);
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
        if (x == 0 && y == 0) continue;
        float2 other = cell + float2(float(x), float(y));
        half4 o = peak.eval((other + 0.5) * c);
        float ahead = float(o.b) - best + 0.0001 * float(x + 2 * y);
        if (ahead > 0.0 && distance(other + float2(o.rg), at) < 0.62) return half4(0.0, 0.0, 0.0, 1.0);
    }
    float sum = 0.0;
    float2 mid = float2(0.0);
    float2 wide = float2(0.0);
    for (int y = -3; y <= 3; y++) for (int x = -3; x <= 3; x++) {
        float2 q = float2(float(x), float(y)) / 3.0 * 0.5;
        float v = want((at + q) * c);
        float w = max(v - best * 0.72, 0.0);
        sum += w;
        mid += w * q;
        wide += w * q * q;
    }
    if (sum <= 0.0001) return half4(0.0, 0.0, 0.0, 1.0);
    mid /= sum;
    wide = sqrt(max(wide / sum - mid * mid, 0.0));
    float2 to = clamp((at + mid - cell + 0.5) / 2.0, 0.0, 1.0);
    return half4(half(to.x), half(to.y), half(clamp(0.25 + 0.75 * clamp(max(wide.x, wide.y) * 2.6, 0.0, 1.0), 0.0, 1.0)), 1.0);
}
"""

# Where a mark, a line or a label may be: everywhere else the last shader has nothing to do, and that is most of the picture.
TRACK_NEAR = """float cellSide() { return max(min(size.x, size.y) / max(floor(density + 0.5), 1.0), 1.0); }
float3 spotAt(float2 cell) {
    if (cell.x < 0.0 || cell.y < 0.0) return float3(0.0);
    half4 s = spot.eval((cell + 0.5) * cellSide());
    return float3((cell + float2(s.rg) * 2.0 - 0.5) * cellSide() * 8.0, float(s.b));
}
float segment(float2 p, float2 a, float2 b) {
    float2 d = b - a;
    return length(p - a - d * clamp(dot(p - a, d) / max(dot(d, d), 0.001), 0.0, 1.0));
}
half4 main(float2 xy) {
    float2 home = floor(xy / cellSide());
    float c = cellSide() * 8.0;
    float2 at = xy * 8.0;
    float w = max(width, 0.5);
    float h = max(textSize, 4.0);
    float room = 8.0;
    float pop = sync > 0.5 ? beat : 0.0;
    float near = 1000.0;
    for (int y = -3; y <= 3; y++) for (int x = -3; x <= 3; x++) {
        float2 cell = home + float2(float(x), float(y));
        float3 s = spotAt(cell);
        if (s.z < 0.1) continue;
        float2 p = at - s.xy;
        float r = s.z * 0.42 * c * max(scale, 0.0) * (1.0 + 0.35 * pop);
        float2 q = abs(p);
        float square = max(q.x, q.y);
        float d = abs(square - r);
        if (mark > 2.5) d = abs(length(p) - r);
        else if (mark > 1.5) d = min(max(min(q.x, q.y), square - r * 1.5), abs(square - r * 0.35));
        near = min(near, min(d - w * 0.5, length(p) - w * 1.1));
        if (text > 0.5) {
            float top = -r - w * 1.5 - h;
            if (s.y + top < 0.0) top = r + w * 1.5;
            float left = clamp(s.x - r, 2.0, max(size.x * 8.0 - h * 10.6, 2.0)) - s.x;
            float2 box = float2(h * 10.4, h) * 0.5;
            float2 off = abs(p - float2(left, top) - box) - box;
            near = min(near, max(off.x, off.y));
        }
        if (lines > 0.5) {
            float3 e = spotAt(cell + float2(1.0, 0.0));
            float3 g = spotAt(cell + float2(0.0, 1.0));
            if (e.z > 0.1) near = min(near, segment(at, s.xy, e.xy) - w * 0.3);
            if (g.z > 0.1) near = min(near, segment(at, s.xy, g.xy) - w * 0.3);
            if (lines > 1.5) {
                e = spotAt(cell + float2(1.0, 1.0));
                g = spotAt(cell + float2(-1.0, 1.0));
                if (e.z > 0.1) near = min(near, segment(at, s.xy, e.xy) - w * 0.3);
                if (g.z > 0.1) near = min(near, segment(at, s.xy, g.xy) - w * 0.3);
            }
        }
    }
    return half4(half(step(near, room)), 0.0, 0.0, 1.0);
}
"""

TRACK = """float cellSide() { return max(min(size.x, size.y) / max(floor(density + 0.5), 1.0), 1.0); }
float3 spotAt(float2 cell) {
    if (cell.x < 0.0 || cell.y < 0.0) return float3(0.0);
    half4 s = spot.eval((cell + 0.5) * cellSide());
    return float3((cell + float2(s.rg) * 2.0 - 0.5) * cellSide(), float(s.b));
}
float bar(float d, float w) { return 1.0 - smoothstep(w * 0.5 - 0.5, w * 0.5 + 0.5, d); }
float segment(float2 p, float2 a, float2 b) {
    float2 d = b - a;
    return length(p - a - d * clamp(dot(p - a, d) / max(dot(d, d), 0.001), 0.0, 1.0));
}
float digitBits(float d) {
    if (d < 0.5) return 31599.0;
    if (d < 1.5) return 11415.0;
    if (d < 2.5) return 29671.0;
    if (d < 3.5) return 29647.0;
    if (d < 4.5) return 23497.0;
    if (d < 5.5) return 31183.0;
    if (d < 6.5) return 31215.0;
    if (d < 7.5) return 29257.0;
    if (d < 8.5) return 31727.0;
    return 31695.0;
}
float letter(float bits, float2 q) {
    float2 c = floor(q * float2(3.0, 5.0));
    if (c.x < 0.0 || c.y < 0.0 || c.x > 2.0 || c.y > 4.0) return 0.0;
    return step(0.5, mod(floor(bits / exp2(14.0 - (c.y * 3.0 + c.x)) + 0.001), 2.0));
}
float figure(float value, float place) { return mod(floor(value / place + 0.001), 10.0); }
float label(float2 p, float2 value, float h) {
    float w = h * 0.8;
    if (p.x < 0.0 || p.y < 0.0 || p.y >= h || p.x >= w * 13.0) return 0.0;
    float n = floor(p.x / w);
    float2 q = float2(fract(p.x / w) * 1.3, p.y / h);
    if (n < 0.5) return letter(23213.0, q);
    if (n > 6.5 && n < 7.5) return letter(23186.0, q);
    float v = n < 6.5 ? value.x : value.y;
    float k = n < 6.5 ? n - 2.0 : n - 9.0;
    if (k < -0.5 || k > 3.5) return 0.0;
    float place = k < 0.5 ? 1000.0 : (k < 1.5 ? 100.0 : (k < 2.5 ? 10.0 : 1.0));
    return letter(digitBits(figure(v, place)), q);
}
half4 main(float2 xy) {
    half4 src = image.eval(xy);
    float show = clamp(opacity, 0.0, 1.0) * float(color.a);
    float pop = 0.0;
    if (sync > 0.5) { pop = beat; show *= 0.25 + 0.75 * beat; }
    if (show < 0.004) return src;
    if (float(near.eval(xy).r) < 0.004) return only > 0.5 ? half4(0.0) : src;
    float c = cellSide();
    float2 home = floor(xy / c);
    float ink = 0.0;
    float links = 0.0;
    float w = max(width, 0.5);
    float h = max(textSize, 4.0);
    for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
        float2 cell = home + float2(float(x), float(y));
        float3 s = spotAt(cell);
        if (s.z < 0.1) continue;
        float2 p = xy - s.xy;
        float r = s.z * 0.42 * c * max(scale, 0.0) * (1.0 + 0.35 * pop);
        float2 q = abs(p);
        float rim = abs(max(q.x, q.y) - r);
        if (mark < 0.5) ink = max(ink, bar(rim, w));
        else if (mark < 1.5) ink = max(ink, bar(rim, w) * step(r * 0.44, min(q.x, q.y)));
        else if (mark < 2.5) {
            ink = max(ink, bar(min(q.x, q.y), w) * step(r * 0.35, max(q.x, q.y)) * step(max(q.x, q.y), r * 1.5));
            ink = max(ink, bar(abs(max(q.x, q.y) - r * 0.35), w));
        } else ink = max(ink, bar(abs(length(p) - r), w));
        ink = max(ink, bar(length(p), w * 2.2));
        if (text > 0.5) {
            float top = -r - w * 1.5 - h;
            if (s.y + top < 0.0) top = r + w * 1.5;
            float left = clamp(s.x - r, 2.0, max(size.x - h * 10.6, 2.0)) - s.x;
            ink = max(ink, label(p - float2(left, top), clamp(floor(s.xy / max(drawn, 0.01)), 0.0, 9999.0), h));
        }
        if (lines > 0.5) {
            float3 e = spotAt(cell + float2(1.0, 0.0));
            float3 d = spotAt(cell + float2(0.0, 1.0));
            if (e.z > 0.1) links = max(links, bar(segment(xy, s.xy, e.xy), w * 0.6));
            if (d.z > 0.1) links = max(links, bar(segment(xy, s.xy, d.xy), w * 0.6));
            if (lines > 1.5) {
                float3 f = spotAt(cell + float2(1.0, 1.0));
                float3 g = spotAt(cell + float2(-1.0, 1.0));
                if (f.z > 0.1) links = max(links, bar(segment(xy, s.xy, f.xy), w * 0.6));
                if (g.z > 0.1) links = max(links, bar(segment(xy, s.xy, g.xy), w * 0.6));
            }
        }
    }
    float k = max(ink, links * 0.7) * show;
    if (only > 0.5) return half4(color.rgb * half(k), half(k));
    return half4(color.rgb * half(k), half(k)) + src * half(1.0 - k);
}
"""

FABRIC = """float3 hash(float2 p) {
    float3 q = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yxz + 33.33);
    return fract((q.xxy + q.yzz) * q.zyx);
}
half4 main(float2 coord) {
    half4 src = image.eval(coord);
    if (src.a <= 0.0) return src;
    float period = max(size.x / max(threads, 1.0), 0.01);
    float a = radians(angle);
    float2 along = float2(cos(a), -sin(a));
    float2 across = float2(sin(a), cos(a));
    float2 mid = coord - size * 0.5;
    float2 p = float2(dot(mid, along), dot(mid, across)) / period;
    float frame = mod(floor(max(time, 0.0) * speed + 0.001), 512.0) * 7.0 + seed * 13.0;
    float2 u = float2(p.x + p.y * 0.2, p.y - p.x * 0.2) / float2(0.78, 0.44);
    float2 i = floor(u);
    float2 f = u - i;
    f = f * f * (3.0 - 2.0 * f);
    i += float2(503.0, 709.0 + frame);
    float3 h = mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + 1.0), f.x), f.y) - 0.5;
    float weave = 0.42 * cos(6.28318 * p.y) + 0.16 * cos(6.28318 * p.x);
    float lift = weave * (1.0 + h.y) + 2.5 * h.x;
    float seen = smoothstep(1.6, 3.2, period);
    float2 shift = (along * h.y + across * h.x) * period * 0.35 * seen;
    half4 t = image.eval(clamp(coord + shift, float2(0.5), max(size - 0.5, float2(0.5))));
    half4 c = t.a > 0.0 ? t * (src.a / t.a) : src;
    half3 rgb = c.rgb / c.a;
    if (crisp > 0.0) {
        float2 o = float2(0.71, 0.71) * max(period * 0.4, 1.0);
        half4 near = image.eval(coord + o) + image.eval(coord - o);
        if (near.a > 1.9 * src.a) rgb += clamp((rgb - near.rgb / near.a) * half(crisp), half3(-0.2), half3(0.2));
    }
    float l = clamp(dot(float3(rgb), float3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
    float dark = smoothstep(0.02, 0.14, l);
    float shade = 1.0 - (1.0 - lights) * smoothstep(0.38, 0.72, l);
    float k = strength * seen * shade;
    float3 tint = float3(h.y, h.z, -0.6 * (h.y + h.z));
    tint -= dot(tint, float3(0.2126, 0.7152, 0.0722));
    float gain = lift * min(0.23 * l, 0.1) * (0.2 + 0.8 * smoothstep(0.02, 0.3, l));
    float3 add = float3(gain) + tint * color * (0.006 + 0.13 * smoothstep(0.12, 0.4, l)) * dark;
    return half4(half3(clamp(float3(rgb) + add * k, 0.0, 1.0)) * c.a, c.a);
}
"""

HITS_BRIGHT = """half4 main(float2 xy) {
    half4 c = image.eval(xy);
    half l = max(max(c.r, c.g), c.b);
    return c * smoothstep(0.4, 0.75, l);
}
"""



def bloom(source, reach):
    """A round blur of [source] in all colors."""
    return f"""half4 main(float2 xy) {{
    float r = {reach} * min(size.x, size.y);
    half4 sum = {source}.eval(xy);
    float w = 1.0;
    for (int i = 0; i < 14; i++) {{
        float f = sqrt((float(i) + 0.5) / 14.0);
        float a = float(i) * 2.39996;
        float k = 1.0 - 0.75 * f * f;
        sum += half(k) * {source}.eval(xy + float2(cos(a), sin(a)) * f * r);
        w += k;
    }}
    return sum / half(w);
}}
"""


HITS = HASH + """float hitFor(float seconds) {
    float x = clamp(beatTime / max(seconds * decay * 2.5, 0.01), 0.0, 1.0);
    return beatTime < 0.0 ? 0.0 : (1.0 - x) * (1.0 - x);
}
float sway(float x, float s) {
    float i = floor(x);
    float f = x - i;
    return mix(h1(mod(i, 991.0) + s), h1(mod(i + 1.0, 991.0) + s), f * f * (3.0 - 2.0 * f)) * 2.0 - 1.0;
}
float2 fold(float2 uv) { return 1.0 - abs(1.0 - mod(uv, 2.0)); }
// The edges are mirrored only where the picture itself was; past it stands just what moved there.
half4 tap(float2 uv, bool own) {
    if (!own && (min(uv.x, uv.y) < 0.0 || max(uv.x, uv.y) > 1.0)) return half4(0.0);
    return image.eval(fold(uv) * (size - 1.0) + 0.5);
}
half4 main(float2 xy) {
    float k = floor(kind + 0.5);
    float g = max(strength, 0.0);
    float t = max(time, 0.0);
    float2 box = max(size, float2(1.0));
    float2 ar = float2(box.x / box.y, 1.0);
    float zoom = 0.0;
    float turn = 0.0;
    float shake = 0.0;
    float light = 0.0;
    float split = 0.0;
    float glitch = 0.0;
    float rush = 0.0;
    float wave = 0.0;
    float leak = 0.0;
    float tape = 0.0;
    float film = 0.0;
    float glow = 0.0;
    float side = mod(floor(max(beatIndex, 0.0)), 2.0) < 0.5 ? 1.0 : -1.0;
    if (k < 0.5) zoom = 0.2 * hitFor(0.28);
    else if (k < 1.5) shake = 0.22 * hitFor(0.35);
    else if (k < 2.5) light = 0.65 * hitFor(0.22);
    else if (k < 3.5) light = -0.6 * hitFor(0.26);
    else if (k < 4.5) split = 0.8 * hitFor(0.26);
    else if (k < 5.5) glitch = 0.9 * hitFor(0.2);
    else if (k < 6.5) rush = 0.55 * hitFor(0.24);
    else if (k < 7.5) { turn = 6.0 * side * hitFor(0.3); zoom = 0.08 * hitFor(0.3); }
    else if (k < 8.5) wave = 0.45 * hitFor(0.3);
    else if (k < 9.5) {
        zoom = (beatTime < 0.145 ? 0.12 * (1.0 - 0.2 * clamp(beatTime / 0.13, 0.0, 1.0)) : 0.28 * pow(1.0 - clamp((beatTime - 0.145) / max(0.8 * decay, 0.01), 0.0, 1.0), 2.0)) * step(0.0, beatTime);
    }
    else if (k < 10.5) { zoom = 0.15 * hitFor(0.28); shake = 0.15 * hitFor(0.3); split = 0.6 * hitFor(0.22); }
    else if (k < 11.5) { light = 0.5 * hitFor(0.22); zoom = 0.1 * hitFor(0.24); }
    else if (k < 12.5) { zoom = 0.12 * hitFor(0.32); leak = 0.9 * hitFor(0.45); }
    else if (k < 13.5) { leak = 0.8 * hitFor(0.38); light = 0.35 * hitFor(0.18); }
    else if (k < 14.5) { tape = 0.55; glitch = 0.6 * hitFor(0.18); }
    else if (k < 15.5) { film = 0.75; leak = 0.25; }
    else if (k < 16.5) glow = 0.1 + 1.5 * hitFor(0.4);
    else { zoom = 0.25 * hitFor(0.36); shake = 0.25 * hitFor(0.38); light = 0.55 * hitFor(0.2); glow = 0.1 + 1.3 * hitFor(0.36); }
    float jolt = hitFor(0.26);
    zoom *= g; turn *= g; shake *= g; light *= g; split *= g; glitch *= min(g, 1.6); rush *= g; wave *= g; leak *= g; glow *= g;
    tape = min(tape * g, 1.6);
    film = min(film * g, 1.6);
    float2 p = (xy / box - 0.5) * ar / (1.0 + max(zoom, 0.0));
    float a = radians(turn);
    p = float2(cos(a) * p.x - sin(a) * p.y, sin(a) * p.x + cos(a) * p.y);
    p += float2(sway(t * 16.0, 11.0), sway(t * 16.0 + 0.37, 23.0)) * shake * 0.7 * min(ar.x, 1.0);
    p.x += wave * 0.06 * sin(6.28318 * (p.y / 0.25 - t * 2.0));
    float step24 = mod(floor(t * 24.0), 997.0) + 1.0;
    p += (float2(h1(step24), h1(step24 + 3.0)) - 0.5) * float2(0.004, 0.006) * film;
    float2 uv = p / ar + 0.5;
    float drift = split * 0.03 * (1.0 + 0.45 * (h1(mod(floor(t * 15.0), 997.0) + 3.0) * 2.0 - 1.0)) / ar.x;
    float torn = 0.0;
    if (glitch > 0.001) {
        float s = mod(floor(t * 14.0), 997.0) + 1.0;
        float amt = glitch * (h1(s * 1.31) < 0.3 ? 0.5 : 1.0);
        float row = floor(uv.y * mix(6.0, 36.0, h1(s + 2.7)));
        torn = step(1.0 - 0.45 * amt, h2(float2(row, s)));
        float2 block = floor(uv * float2(6.0, 10.0));
        float2 moved = h2(block + s * 0.37) > 1.0 - amt * 0.18 ? (float2(h2(block + s + 1.3), h2(block + s + 5.1)) - 0.5) * 0.12 * amt : float2(0.0);
        uv.x += (h2(float2(row, s + 4.1)) - 0.5) * 0.25 * amt * torn;
        uv += moved;
        drift += 0.01 * amt * (0.5 + h1(s + 9.2)) * (1.0 + torn);
    }
    float band = 0.0;
    if (tape > 0.001) {
        float lines = 0.5 + 0.5 * jolt;
        float shiver = 0.2 + 0.8 * jolt;
        band = smoothstep(0.06, 0.0, abs(uv.y - fract(t * 0.11))) * lines;
        float wob = sin(uv.y * 240.0 + mod(t, 100.0) * 9.0) * 0.0015 + (h2(float2(floor(uv.y * 300.0), step24)) - 0.5) * 0.003;
        uv.x += (wob * shiver * 2.0 + band * (h2(float2(floor(uv.y * 90.0), step24)) - 0.5) * 0.06) * tape;
        drift += (0.004 + 0.008 * shiver) * tape;
    }
    float spread = rush * 0.45 + zoom * 0.22;
    half4 c = half4(0.0);
    float2 off = float2(drift, 0.0);
    bool own = min(xy.x, xy.y) >= 0.0 && max(xy.x - box.x, xy.y - box.y) <= 0.0;
    if (spread > 0.004) {
        float jitter = fract(52.9829189 * fract(dot(xy, float2(0.06711056, 0.00583715))));
        for (int i = 0; i < 8; i++) {
            float2 q = 0.5 + (uv - 0.5) * (1.0 + spread * ((float(i) + jitter) / 8.0 - 0.5));
            float3 w = drift > 0.0002 ? (i < 3 ? float3(1.0, 0.0, 0.0) : (i < 5 ? float3(0.0, 1.0, 0.0) : float3(0.0, 0.0, 1.0))) : float3(1.0);
            half4 s = tap(q + off * (w.x - w.z) * step(0.0002, drift), own);
            c += drift > 0.0002 ? half4(s.rgb * half3(w * float3(0.33333, 0.5, 0.33333)), s.a * 0.125) : s * 0.125;
        }
    } else {
        c = tap(uv, own);
        if (drift > 0.0002) {
            half4 r = tap(uv + off, own);
            half4 b = tap(uv - off, own);
            c = half4(r.r, c.g, b.b, max(max(r.a, c.a), b.a));
        }
    }
    if (c.a <= 0.0) return half4(0.0);
    float alpha = float(c.a);
    float3 col = float3(c.rgb) / alpha;
    if (glow > 0.001) {
        float3 halo = float3(broad.eval(fold(uv) * size).rgb) * 0.75 + float3(soft.eval(fold(uv) * size).rgb) * 0.45;
        col = 1.0 - (1.0 - clamp(col, 0.0, 1.0)) * exp(-halo * glow);
    }
    float2 e = xy / box;
    float grain = h2(floor(xy / max(drawn, 0.05)) * 0.37 + step24) - 0.5;
    if (tape > 0.001) {
        float l = dot(col, float3(0.299, 0.587, 0.114));
        col = mix(col, float3(l), 0.3 * tape);
        col *= 1.0 - (0.5 + 0.5 * jolt) * tape * 0.14 * step(0.5, fract(e.y * 180.0));
        col += grain * tape * 0.13 + band * tape * 0.35 * step(0.1, grain);
        col = mix(col, col * 0.88 + float3(0.06, 0.05, 0.09), 0.4 * tape);
    }
    if (film > 0.001) {
        col *= 1.0 + (h1(step24 + 7.0) - 0.5) * 0.06 * film;
        col += grain * 0.13 * film;
        for (int i = 0; i < 2; i++) {
            float n = float(i);
            col = mix(col, float3(0.92), step(0.75, h1(step24 * 2.1 + n)) * smoothstep(0.0015, 0.0, abs(e.x - h1(step24 + n * 13.0)) * ar.x) * film * 0.7);
        }
        float l = dot(col, float3(0.299, 0.587, 0.114));
        col = mix(col, mix(col, float3(l * 1.07 + 0.03, l * 0.95 + 0.02, l * 0.78), 0.6) * 0.92 + 0.04, 0.5 * film);
        col *= 1.0 - film * 0.35 * smoothstep(0.4, 1.0, length((e - 0.5) * ar) / length(ar * 0.5));
    }
    if (leak > 0.001) {
        float slow = mod(t, 600.0) * 1.5;
        float3 light3 = float3(0.0);
        for (int i = 0; i < 3; i++) {
            float n = float(i);
            float s = slow * (0.35 + n * 0.13) + n * 2.1;
            float2 m = normalize(float2(cos(s * 0.9 + n) * 0.75 * ar.x, sin(s * 0.7 + n * 1.7) * 0.75) + 0.001) * float2(0.55 * ar.x + 0.15, 0.65);
            float d = length((e - 0.5) * ar - m) / 0.8;
            light3 += mix(float3(1.0, 0.35, 0.08), float3(1.0, 0.78, 0.35), fract(n * 0.37 + d * 0.25)) * exp(-d * d * 2.2) * (0.6 + 0.4 * sin(s * 1.3 + n * 4.0));
        }
        col = 1.0 - (1.0 - clamp(col, 0.0, 1.0)) * (1.0 - clamp(light3 * leak * 1.3, 0.0, 1.0));
    }
    col += light * 0.5;
    return half4(half3(clamp(col, 0.0, 1.0) * alpha), half(alpha));
}
"""

# Beatframe's colour correction in one pass. Everything is worked out from the pixel alone, so it is drawn together with other colour effects.
GRADE_HUES = [("red", 360, 300, 390), ("orange", 30, 0, 60), ("yellow", 60, 30, 120), ("green", 120, 60, 180),
              ("cyan", 180, 120, 240), ("blue", 240, 180, 270), ("violet", 270, 240, 300), ("magenta", 300, 270, 360)]
GRADE_CURVES = ["all", "red", "green", "blue"]


def _grade():
    near = "".join(f"        tune += float3({n}Hue, {n}Sat, {n}Light) * hat({'deg < 180.0 ? deg + 360.0 : deg' if n == 'red' else 'deg'}, {a}.0, {c}.0, {b}.0);\n" for n, c, a, b in GRADE_HUES)
    used = " + ".join(f"abs({n}Hue) + abs({n}Sat) + abs({n}Light)" for n, *_ in GRADE_HUES)
    bent = lambda c: f"abs({c}Dark - 0.25) + abs({c}Mid - 0.5) + abs({c}Bright - 0.75) > 0.0005"
    return """float hat(float x, float a, float c, float b) { return clamp(min((x - a) / (c - a), (b - x) / (b - c)), 0.0, 1.0); }
float2 slopes(float d, float m0, float m1) {
    if (abs(d) < 0.00001) return float2(0.0);
    float2 k = float2(m0, m1) / d;
    float s = dot(k, k);
    return float2(m0, m1) * (s > 9.0 ? 3.0 / sqrt(s) : 1.0);
}
float bend(float x, float p1, float p2, float p3) {
    float4 d = float4(p1, p2 - p1, p3 - p2, 1.0 - p3) * 4.0;
    float a = d.x * d.y <= 0.0 ? 0.0 : (d.x + d.y) * 0.5;
    float b = d.y * d.z <= 0.0 ? 0.0 : (d.y + d.z) * 0.5;
    float c = d.z * d.w <= 0.0 ? 0.0 : (d.z + d.w) * 0.5;
    float2 s0 = slopes(d.x, d.x, a);
    float2 s1 = slopes(d.y, s0.y, b);
    float2 s2 = slopes(d.z, s1.y, c);
    float2 s3 = slopes(d.w, s2.y, d.w);
    float i = min(floor(x * 4.0), 3.0);
    float t = x * 4.0 - i;
    float y0 = i < 0.5 ? 0.0 : (i < 1.5 ? p1 : (i < 2.5 ? p2 : p3));
    float y1 = i < 0.5 ? p1 : (i < 1.5 ? p2 : (i < 2.5 ? p3 : 1.0));
    float2 m = i < 0.5 ? s0 : (i < 1.5 ? s1 : (i < 2.5 ? s2 : s3));
    float t2 = t * t;
    float t3 = t2 * t;
    return clamp((2.0 * t3 - 3.0 * t2 + 1.0) * y0 + (t3 - 2.0 * t2 + t) * 0.25 * m.x + (3.0 * t2 - 2.0 * t3) * y1 + (t3 - t2) * 0.25 * m.y, 0.0, 1.0);
}
float light(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }
half4 main(float2 xy) {
    half4 src = image.eval(xy);
    if (src.a <= 0.0) return src;
    float3 c = float3(src.rgb) / float(src.a);
    c *= exp2(exposure);
    c *= float3(1.0 + 0.3 * temperature + 0.1 * tint, 1.0 - 0.25 * tint, 1.0 - 0.3 * temperature + 0.1 * tint);
    float l = light(c);
    c += (shadows * (1.0 - smoothstep(0.0, 0.55, l)) + highlights * smoothstep(0.45, 1.0, l)) * 0.35;
    c += brightness * 0.3;
    c = (c - 0.5) * (1.0 + contrast) + 0.5;
    l = light(c);
    float grey = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
    c = clamp(mix(float3(l), c, max(1.0 + saturation + vibrance * (1.0 - clamp(grey, 0.0, 1.0)), 0.0)), 0.0, 1.0);
    float tuned = """ + used + """;
    if (abs(hue) + tuned > 0.0005) {
        float top = max(max(c.r, c.g), c.b);
        float gap = top - min(min(c.r, c.g), c.b);
        float deg = gap < 0.0001 ? 0.0 : 60.0 * (top == c.r ? mod((c.g - c.b) / gap + 6.0, 6.0) : (top == c.g ? (c.b - c.r) / gap + 2.0 : (c.r - c.g) / gap + 4.0));
        float full = top < 0.0001 ? 0.0 : gap / top;
        float3 tune = float3(0.0);
""" + near + """        tune *= smoothstep(0.02, 0.2, full);
        deg = mod(deg + hue + tune.x * 30.0 + 720.0, 360.0) / 60.0;
        full = clamp(full * (1.0 + tune.y), 0.0, 1.0);
        top = clamp(top * (1.0 + tune.z * 0.6), 0.0, 1.0);
        c = top * mix(float3(1.0), clamp(abs(mod(deg + float3(0.0, 4.0, 2.0), 6.0) - 3.0) - 1.0, 0.0, 1.0), full);
    }
    if (""" + bent("all") + """) c = float3(bend(c.r, allDark, allMid, allBright), bend(c.g, allDark, allMid, allBright), bend(c.b, allDark, allMid, allBright));
""" + "".join(f"    if ({bent(n)}) c.{ch} = bend(c.{ch}, {n}Dark, {n}Mid, {n}Bright);\n" for n, ch in (("red", "r"), ("green", "g"), ("blue", "b"))) + """    return half4(half3(c) * src.a, src.a);
}
"""


GRADE = _grade()
