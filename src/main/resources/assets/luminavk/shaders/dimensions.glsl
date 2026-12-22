// LuminaRT End sky, adapted to procedural noise and world-space camera.
vec3 hash33(vec3 p) { return vec3(skyHash(p),skyHash(p+17.),skyHash(p+34.)); }
vec3 noiseTex(vec3 p) { return vec3(skyNoise(p*4.),skyNoise(p*5.+17.),skyNoise(p*6.+34.)); }

// ---- End: ringed gas giant ------------------------------------------------
// A sphere one unit away with an inclined ring system; lit by the star
// (lightDirWorld), with ring shadow on the planet and planet shadow on the rings.
const vec3 PLANET_DIR = vec3(-0.62, 0.30, 0.72);      // normalised in code
const float PLANET_R = 0.23;                          // radius (~13 deg)

vec2 planetSphere(vec3 ro, vec3 rd, vec3 c, float r) {
    vec3 oc = ro - c;
    float b = dot(oc, rd);
    float h = b * b - (dot(oc, oc) - r * r);
    if (h < 0.0) return vec2(-1.0);
    h = sqrt(h);
    return vec2(-b - h, -b + h);
}
// rings opened ~35 deg towards the viewer and rolled a little for a diagonal look
vec3 ringNormal() {
    vec3 C = normalize(PLANET_DIR);
    return normalize(vec3(0.0, 1.0, 0.0) - C * 0.62 + normalize(cross(C, vec3(0.0, 1.0, 0.0))) * 0.38);
}

// optical density of the rings at radius x (in planet radii)
float ringDensity(float x) {
    if (x < 1.32 || x > 2.55) return 0.0;
    float d = 0.55 + 0.45 * sin(x * 37.0) * sin(x * 11.3 + 1.2);
    d *= 0.75 + 0.25 * sin(x * 140.0);
    d *= smoothstep(1.32, 1.42, x) * (1.0 - smoothstep(2.35, 2.55, x));
    d *= 1.0 - 0.92 * exp(-sq((x - 1.93) * 28.0));          // Cassini division
    d *= 1.0 - 0.6 * exp(-sq((x - 2.28) * 45.0));           // Encke gap
    float inner = smoothstep(1.32, 1.6, x);                 // faint inner C ring
    return clamp(d, 0.0, 1.0) * mix(0.35, 1.0, inner);
}

vec3 endPlanet(vec3 dir, vec3 col) {
    vec3 C = normalize(PLANET_DIR);
    vec3 Nr = ringNormal();
    vec3 Ls = normalize(vec3(.55,.42,-.68));
    vec2 hp = planetSphere(vec3(0.0), dir, C, PLANET_R);

    // ring plane hit
    float dn = dot(dir, Nr);
    float tr = abs(dn) > 1e-4 ? dot(C, Nr) / dn : -1.0;
    float ringA = 0.0;
    vec3 ringC = vec3(0.0);
    if (tr > 0.0) {
        vec3 X = dir * tr;
        float x = length(X - C) / PLANET_R;
        float dens = ringDensity(x);
        if (dens > 0.0) {
            // planet shadow on the rings
            vec2 sh = planetSphere(X, Ls, C, PLANET_R);
            float lit = sh.y > 0.0 ? 0.04 : 1.0;
            float fwd = pow(max(dot(dir, Ls), 0.0), 6.0);
            vec3 tint = mix(vec3(0.82, 0.78, 0.95), vec3(0.62, 0.70, 0.95), smoothstep(1.6, 2.4, x));
            tint *= 0.85 + 0.3 * sin(x * 23.0);
            ringC = tint * (0.55 * lit * (0.35 + 0.65 * abs(dot(Ls, Nr))) + 0.9 * fwd * lit + 0.03);
            ringA = dens * 0.9;
        }
    }

    vec3 planetC = vec3(0.0);
    bool planetHit = hp.x > 0.0;
    if (planetHit) {
        vec3 P = dir * hp.x;
        vec3 n = normalize(P - C);
        float lat = dot(n, Nr);
        vec3 east = normalize(cross(Nr, C));
        float lon = atan(dot(n, east), dot(n, cross(Nr, east)));
        // banded atmosphere with turbulence
        float turb = noiseTex(vec3(lon * 0.35 + uFrame.cameraDeltaAndTime.w * 0.0015, lat * 2.5, 0.53)).r;
        float bands = sin(lat * 26.0 + turb * 4.0) * 0.5 + 0.5;
        float fine = sin(lat * 71.0 + turb * 9.0) * 0.5 + 0.5;
        vec3 c1 = vec3(0.30, 0.22, 0.48), c2 = vec3(0.62, 0.55, 0.78), c3 = vec3(0.22, 0.42, 0.55);
        vec3 alb = mix(c1, c2, bands);
        alb = mix(alb, c3, smoothstep(0.55, 0.9, fine) * 0.45);
        // a large storm
        vec2 st = vec2(lon - 0.9, (lat + 0.32) * 2.4);
        alb = mix(alb, vec3(0.85, 0.62, 0.78), exp(-dot(st, st) * 40.0) * 0.7);
        // lighting: soft terminator + ring shadow
        float ndl = dot(n, Ls);
        float lit = smoothstep(-0.08, 0.35, ndl);
        float trs = dot(P, Nr) - dot(C, Nr);
        float dl = dot(Ls, Nr);
        if (abs(dl) > 1e-4) {
            float t2 = -trs / dl;
            if (t2 > 0.0) lit *= 1.0 - 0.85 * ringDensity(length(P + Ls * t2 - C) / PLANET_R);
        }
        float rim = pow(1.0 - max(dot(n, -dir), 0.0), 3.0);
        planetC = alb * (0.85 * lit + 0.03) + vec3(0.45, 0.35, 0.85) * rim * (0.25 + 0.5 * lit);
    }
    // atmospheric halo around the limb
    float ang = acos(clamp(dot(dir, C), -1.0, 1.0));
    float limb = ang - asin(PLANET_R);
    if (!planetHit) col += vec3(0.30, 0.22, 0.60) * exp(-max(limb, 0.0) * 60.0) * 0.18;

    // composite: rings behind or in front of the planet
    if (planetHit) {
        if (ringA > 0.0 && tr < hp.x) col = mix(planetC, ringC, ringA);
        else col = planetC;
    } else if (ringA > 0.0) {
        col = mix(col, ringC, ringA);
    }
    return col;
}

// End sky: deep void, violet-cyan nebula, stars, a blue-white star that lights
// the End (lightDirWorld) and a ringed gas giant.
vec3 endSky(vec3 dir) {
    vec3 sDir = normalize(vec3(.55,.42,-.68));
    if (sDir.y < 0.12) sDir = normalize(vec3(sDir.x, 0.42, sDir.z));
    vec3 bgDir = dir;

    // Base velvety cosmic void + subtle violet horizon glow
    float horizonGlow = exp(-abs(bgDir.y) * 4.5);
    vec3 col = vec3(0.007, 0.004, 0.016) + vec3(0.038, 0.018, 0.068) * horizonGlow;

    // Swirling violet & ethereal cyan cosmic nebula band
    vec3 bandN = normalize(vec3(0.28, 0.65, 0.70));
    float bd = dot(bgDir, bandN);
    float band = exp(-bd * bd * 7.5);
    float n1 = noiseTex( bgDir * 0.85 + vec3(0.12, 0.34, uFrame.cameraDeltaAndTime.w * 0.001)).r;
    float n2 = noiseTex( bgDir * 2.1 + vec3(0.45, 0.17, 0.63)).g;
    float n3 = noiseTex( bgDir * 3.8 + vec3(0.21, 0.73, 0.19)).b;
    float nebMask = smoothstep(0.22, 0.82, n1 * 0.6 + n2 * 0.4) * (0.35 + 0.65 * band);
    vec3 nebViolet = vec3(0.16, 0.05, 0.30);
    vec3 nebCyan   = vec3(0.06, 0.16, 0.34);
    vec3 nebCol = mix(nebViolet, nebCyan, smoothstep(0.35, 0.72, n3));
    col += nebCol * nebMask * (0.45 + 0.55 * n2);

    // Crisp twinkling starfield
    vec3 sp = bgDir * 230.0;
    vec3 scell = floor(sp);
    vec3 sh = hash33(scell);
    if (sh.x > 0.962) {
        vec3 spt = scell + 0.25 + 0.5 * hash33(scell + 19.0);
        float d = length(sp - spt);
        float mag = pow((sh.x - 0.962) / 0.038, 2.8);
        float tw = 0.75 + 0.25 * sin(uFrame.cameraDeltaAndTime.w * (1.8 + sh.y * 3.5) + sh.z * 50.0);
        vec3 stin = mix(vec3(0.68, 0.78, 1.0), vec3(0.95, 0.78, 1.0), sh.y);
        col += stin * mag * tw * (1.-smoothstep(0.,.32,d)) * 0.75;
    }

    // The star: limb-darkened disc with boiling granulation, streamered corona, wide halo
    float cosA = dot(dir, sDir);
    if (cosA > 0.0) {
        float ang = acos(min(cosA, 1.0));
        const float R_S = 0.045;                                   // ~2.6 deg
        vec3 refUp = abs(sDir.y) < 0.95 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
        vec3 sr = normalize(cross(refUp, sDir));
        vec3 su = cross(sDir, sr);
        vec2 q = vec2(dot(dir, sr), dot(dir, su));                 // ~angle units near the star
        float pa = atan(q.y, q.x);
        vec3 hot = vec3(0.80, 0.84, 1.0), warm = vec3(0.78, 0.62, 1.0);
        if (ang < R_S) {
            float x = ang / R_S;
            float mu = sqrt(max(1.0 - x * x, 0.0));
            float limb = 1.0 - 0.55 * (1.0 - mu) - 0.2 * (1.0 - mu * mu);
            float gran = noiseTex(vec3(q / R_S * 0.9, uFrame.cameraDeltaAndTime.w * 0.02)).r * 0.6
                       + noiseTex(vec3(q / R_S * 2.3 + 0.37, uFrame.cameraDeltaAndTime.w * 0.035)).g * 0.4;
            vec3 disc = mix(warm, hot, mu) * (0.82 + 0.3 * gran) * limb;
            col = disc * 45.0 * (1.-smoothstep(.985,1.,x)) + col * smoothstep(0.985, 1.0, x);
        }
        float e = max(ang - R_S, 0.0);
        // corona: radial streamers that slowly turn
        float streak = noiseTex(vec3(pa * 0.6 + uFrame.cameraDeltaAndTime.w * 0.003, e * 4.0, 0.19)).r;
        float corona = exp(-e / 0.012) * (0.55 + 0.9 * smoothstep(0.35, 0.85, streak));
        col += mix(warm, hot, exp(-e / 0.01)) * corona * 4.0 * step(R_S * 0.985, ang);
        // soft halo and faint diffraction spikes
        col += vec3(0.55, 0.45, 0.95) * exp(-ang * 9.0) * 0.12;
        float spikes = exp(-abs(q.x) * 900.0) * exp(-abs(q.y) * 18.0)
                     + exp(-abs(q.y) * 900.0) * exp(-abs(q.x) * 18.0);
        col += hot * spikes * 0.9 * step(R_S, ang);
    }

    col = endPlanet(dir, col);
    return col;
}
vec3 netherMist(vec3 color, vec3 dir, float distanceToSurface) {
    float dt=min(85.,distanceToSurface)/6.;
    vec3 wind=vec3(.08,.12,.03)*uFrame.cameraDeltaAndTime.w;
    float tau=0.;
    vec3 ember=vec3(0.);
    for(int i=0;i<6;i++) {
        vec3 p=uFrame.cameraAndPhase.xyz+dir*(float(i)+.5)*dt-wind;
        tau+=dt*(.004+.013*skyNoise(p*.085));
        vec3 cell=floor(p*.5);
        vec3 center=(cell+.2+.6*hash33(cell))*2.+wind-uFrame.cameraAndPhase.xyz;
        float t=dot(center,dir);
        if(skyHash(cell+2.)>.89 && t>0. && t<distanceToSurface)
            ember+=vec3(1.,.22,.035)*(1.-smoothstep(.012,.045,length(center-dir*t)))*exp(-tau);
    }
    return mix(color,vec3(.16,.033,.017),1.-exp(-tau))+ember;
}
