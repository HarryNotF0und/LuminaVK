// Physically based single-scattering atmosphere (Rayleigh + Mie + ozone).
// Units: kilometres. Used by shadowcomp_b.csh to bake the sky LUT.
#ifndef SKYMODEL_GLSL
#define SKYMODEL_GLSL

const float ATM_RE = 6360.0;
const float ATM_RA = 6460.0;
const vec3  ATM_BETA_R  = vec3(5.802e-3, 13.558e-3, 33.1e-3);
const float ATM_BETA_MS = 3.996e-3;
const float ATM_BETA_ME = 4.40e-3;
const vec3  ATM_BETA_O  = vec3(0.650e-3, 1.881e-3, 0.085e-3);
const vec3  ATM_VIEWER  = vec3(0.0, ATM_RE + 0.35, 0.0);

vec3 atmDensity(float h) {
    return vec3(exp(-h / 8.0), exp(-h / 1.2), max(0.0, 1.0 - abs(h - 25.0) / 15.0));
}
vec3 atmExtinction(float h) {
    vec3 d = atmDensity(h);
    return ATM_BETA_R * d.x + ATM_BETA_ME * d.y + ATM_BETA_O * d.z;
}
// x = near, y = far; y < 0 -> no hit
vec2 raySphere(vec3 ro, vec3 rd, float r) {
    float b = dot(ro, rd);
    float c = dot(ro, ro) - r * r;
    float d = b * b - c;
    if (d < 0.0) return vec2(-1.0);
    float s = sqrt(d);
    return vec2(-b - s, -b + s);
}

vec3 transmittanceToLight(vec3 p, vec3 L) {
    vec2 g = raySphere(p, L, ATM_RE);
    if (g.x > 0.0) return vec3(0.0);
    float t = raySphere(p, L, ATM_RA).y;
    float ds = t / 6.0;
    vec3 od = vec3(0.0);
    for (int i = 0; i < 6; i++) {
        vec3 q = p + L * ((float(i) + 0.5) * ds);
        od += atmExtinction(length(q) - ATM_RE) * ds;
    }
    return exp(-od);
}

float atmPhaseMie(float mu, float g) {
    float g2 = g * g;
    return (1.0 - g2) / (4.0 * PI * pow(max(1.0 + g2 - 2.0 * g * mu, 1e-4), 1.5));
}

// Radiance for unit light illuminance
vec3 atmScatter(vec3 dir, vec3 L) {
    vec3 ro = ATM_VIEWER;
    float tTop = raySphere(ro, dir, ATM_RA).y;
    vec2 gr = raySphere(ro, dir, ATM_RE);
    bool ground = gr.y > 0.0 && gr.x > 0.0;
    float tMax = ground ? gr.x : tTop;

    float mu = dot(dir, L);
    float pR = 3.0 / (16.0 * PI) * (1.0 + mu * mu);
    float pM = atmPhaseMie(mu, 0.72) * 0.6;

    vec3 T = vec3(1.0);
    vec3 S = vec3(0.0);
    float tPrev = 0.0;
    const int N = 16;
    for (int i = 0; i < N; i++) {
        float t = tMax * sq(float(i + 1) / float(N));
        float ds = t - tPrev;
        vec3 q = ro + dir * (0.5 * (t + tPrev));
        tPrev = t;
        float h = length(q) - ATM_RE;
        vec3 d = atmDensity(h);
        vec3 sc = ATM_BETA_R * d.x * pR + ATM_BETA_MS * d.y * pM;
        // cheap multiple scattering: a little isotropic in-scatter
        vec3 ms = (ATM_BETA_R * d.x + ATM_BETA_MS * d.y) * 0.012;
        vec3 TL = transmittanceToLight(q, L);
        S += T * (TL * sc + ms * TL.g) * ds;
        vec3 ext = ATM_BETA_R * d.x + ATM_BETA_ME * d.y + ATM_BETA_O * d.z;
        T *= exp(-ext * ds);
    }
    if (ground) {
        vec3 gp = ro + dir * tMax;
        vec3 gn = normalize(gp);
        S += T * transmittanceToLight(gp, L) * max(dot(gn, L), 0.0) * (0.3 / PI);
    }
    return S;
}

#endif
