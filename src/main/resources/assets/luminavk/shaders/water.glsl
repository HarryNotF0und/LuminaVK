float hash12(vec2 p) {
    vec3 q = fract(vec3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

// Gradient (d height / d xz) of directional waves with gentle domain warp
vec2 waveGrad(vec2 p, float t, float footprint) {
    vec2 g = vec2(0.0);
    float amp = 0.075, freq = 0.52;
    for (int i = 0; i < 5; i++) {
        float a = float(i) * 2.39996 + 0.4;
        vec2 d = vec2(cos(a), sin(a));
        float ph = dot(d, p) * freq + t * sqrt(freq * 9.8) * 0.62;
        float s = sin(ph);
        // subtle crest sharpening + domain warp for organic water
        g += d * (amp * freq * (1.-smoothstep(.6,2.8,footprint*freq)) * cos(ph + 0.18 * s));
        p += d * (0.06 * s);
        amp *= 0.58;
        freq *= 1.65;
    }
    return g;
}

// Procedural underwater caustics pattern (0..~1.5)
float waterCaustics(vec2 xz, float t) {
    vec2 p1 = xz * 0.65 + vec2(t * 0.28, -t * 0.19);
    vec2 p2 = xz * 0.92 + vec2(-t * 0.22, t * 0.31);
    float w1 = sin(p1.x * 2.1 + cos(p1.y * 1.9 + t * 0.7)) * cos(p1.y * 2.3 - sin(p1.x * 1.7));
    float w2 = sin(p2.x * 2.5 - sin(p2.y * 2.2 - t * 0.9)) * cos(p2.y * 2.0 + cos(p2.x * 2.4));
    float c = abs(w1 + w2) * 0.5;
    return pow(clamp(1.0 - c, 0.0, 1.0), 3.0) * 1.35;
}

// Expanding rings from rain drops; p in blocks. Returns a height gradient.
vec2 rainRippleGrad(vec2 p, float t) {
    p *= 2.2;                                  // cells of ~0.45 blocks
    vec2 cell = floor(p);
    vec2 g = vec2(0.0);
    for (int y = -1; y <= 1; y++)
    for (int x = -1; x <= 1; x++) {
        vec2 c = cell + vec2(x, y);
        float h1 = hash12(c), h2 = hash12(c + 17.31), h3 = hash12(c + 41.77);
        float cyc = t * 0.9 + h3;
        vec2 ctr = c + 0.15 + 0.7 * vec2(h1, hash12(c + floor(cyc) * 3.17));  // new spot every cycle
        float life = fract(cyc);
        vec2 d = p - ctr;
        float dist = length(d);
        float x0 = dist - life * 1.1;
        float env = exp(-x0 * x0 * 60.0) * sq(1.0 - life) * step(h2, 0.75);
        g += d / max(dist, 1e-3) * sin(x0 * 30.0) * env;
    }
    return g * 0.35 * 2.2;
}
