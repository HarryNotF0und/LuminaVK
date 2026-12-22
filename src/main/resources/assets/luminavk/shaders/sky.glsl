// LuminaRT sky.glsl and atmosphere.glsl adapted to the Vulkan sky-view table.
// Camera and light directions are world-space. A negative phase selects vanilla sky.
float sq(float v) { return v*v; }
float weatherOvercast() { float w = uFrame.sunDirAndRain.w; return w < -1.0 ? clamp(-w - 1.0, 0.0, 1.0) : abs(w); }
float weatherRain()     { return max(0.0, uFrame.sunDirAndRain.w); }
float weatherSnow()     { float w = uFrame.sunDirAndRain.w; return w < -1.0 ? clamp(-w - 1.0, 0.0, 1.0) : 0.0; }
float skyHash(vec3 p) {
    p = fract(p * vec3(.1031,.1030,.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.x + p.y)*p.z);
}
float skyNoise(vec3 p) {
    vec3 i=floor(p), f=fract(p);
    f=f*f*(3.0-2.0*f);
    vec3 x=vec3(1,0,0), y=x.zxy, z=x.yzx;
    return mix(mix(mix(skyHash(i),skyHash(i+x),f.x),mix(skyHash(i+y),skyHash(i+x+y),f.x),f.y),
               mix(mix(skyHash(i+z),skyHash(i+z+x),f.x),mix(skyHash(i+z+y),skyHash(i+1.),f.x),f.y),f.z);
}
vec3 skyRadiance(vec3 d) {
    vec3 sun = uFrame.sunDirAndRain.xyz;
    float mu = dot(d.xz,sun.xz)/max(length(d.xz)*length(sun.xz),1e-6);
    vec2 uv=vec2(acos(clamp(mu,-1.,1.))/PI, .5+.5*sqrt(asin(clamp(d.y,0.,1.))*2./PI));
    vec3 c=textureLod(uSky,(uv*127.+.5)/128.,0.).rgb;
    c*=mix(1.,.42,smoothstep(0.,.45,-d.y));
    return mix(c,vec3(.82,.89,1.)*dot(c,vec3(.2126,.7152,.0722))*.65,weatherOvercast());
}
vec3 discLight(vec3 d) {
    vec3 sun=uFrame.sunDirAndRain.xyz, moon=uFrame.moonAndHeld.xyz;
    float a=acos(clamp(dot(d,sun),-1.,1.));
    float r=radians(1.);
    vec3 tint=mix(vec3(1,.28,.055),vec3(1,.96,.86),smoothstep(0.,.38,sun.y));
    float limb=.4+.6*pow(max(0.,1.-sq(a/r)),.3);
    vec3 c=tint*(20.*limb*(1.-smoothstep(.92*r,r,a))+.6*exp(-a*60.)+.12*exp(-a*9.))*smoothstep(-.03,.02,sun.y);
    float m=acos(clamp(dot(d,moon),-1.,1.));
    float phase=uFrame.cameraAndPhase.w*PI*.25;
    float rm=radians(1.25);
    if (m < rm) {
        vec2 uv=vec2(d.z,dot(d,vec3(-moon.y,moon.x,0)))/sin(rm);
        float side=sin(phase)*uv.x+cos(phase)*sqrt(max(0.,1.-dot(uv,uv)));
        float albedo=.48+.34*skyNoise(vec3(uv*4.,.7))+.15*skyNoise(vec3(uv*15.,.1));
        c+=vec3(.85,.9,1.)*2.5*albedo*(.03+.97*smoothstep(-.04,.08,side))*(1.-smoothstep(.94*rm,rm,m));
    }
    c+=vec3(.5,.6,.85)*.06*exp(-m*18.)*(.75+.25*cos(phase));
    return c*(1.-weatherOvercast())*smoothstep(-.025,.01,d.y);
}
vec3 stars(vec3 d) {
    vec3 s=uFrame.sunDirAndRain.xyz;
    vec3 cd=vec3(dot(s,d),dot(vec3(-s.y,s.x,0),d),d.z);
    vec3 p=cd*220., cell=floor(p);
    float h=skyHash(cell), b=skyHash(cell+7.);
    vec3 star=vec3(0.);
    if(h>.965) {
        vec3 center=cell+.25+.5*vec3(b,skyHash(cell+17.),skyHash(cell+31.));
        float tw=.75+.25*sin(uFrame.cameraDeltaAndTime.w*(2.+b*4.)+h*40.);
        star=mix(vec3(.65,.75,1),vec3(1,.82,.62),b)*pow((h-.965)/.035,3.)*tw*(1.-smoothstep(0.,.32,length(p-center)))*.6;
    }
    float band=sq(dot(cd,normalize(vec3(.35,.25,.9))));
    star+=mix(vec3(.55,.62,1.),vec3(1,.85,.7),exp(-80.*band))*.006*exp(-22.*band)
        *(.35+skyNoise(cd*8.)*skyNoise(cd*28.));
    return star*smoothstep(-.05,.15,d.y);
}
// Wind-stretched high cirrus, above the low cumulus layer (LuminaRT sky.glsl).
float cirrus(vec3 d) {
    vec2 p=d.xz/(d.y+.09)*6.1+vec2(uFrame.cameraDeltaAndTime.w*.014,0.);
    vec2 q=vec2(p.x*.42+p.y*.22,p.y*1.75);
    q.y+=.55*skyNoise(vec3(p*.64,1.3));
    float n=.56*skyNoise(vec3(q,.23))+.29*skyNoise(vec3(q*2.9+.37,.61))
           +.15*skyNoise(vec3(q*8.1,.39));
    return smoothstep(.49,.81,n)*smoothstep(.32,.74,skyNoise(vec3(p*.27,.83)))
         *smoothstep(.04,.27,d.y);
}

// Rotate successive noise bands so the cloud rims don't follow the voxel grid.
const mat3 cloudRot=mat3(.8,0.,.6, .36,.8,-.48, -.48,.6,.64);
float cloudShape(vec3 wp, float detail) {
    float h=(wp.y-256.)/70.;
    if(h<=0. || h>=1.) return 0.;
    float rain=weatherOvercast();
    vec3 p=(wp+vec3(uFrame.cameraDeltaAndTime.w*1.8,0.,0.))*vec3(.008,.010,.008);
    float envelope=smoothstep(0.,.18,h)*(1.-smoothstep(.48,1.,h));
    float threshold=.61-.19*rain+.24*(1.-envelope);
    float field=.53*skyNoise(p);
    if(field+.47<threshold) return 0.;
    p=cloudRot*p*3.15+vec3(.31,.17,.57);
    field+=.26*skyNoise(p);
    if(field+.21<threshold) return 0.;
    p=cloudRot*p*2.8+vec3(.73,.41,.11);
    field+=.13*skyNoise(p);
    if(detail>0. && abs(field+.04-threshold)<.19) {
        vec3 q=cloudRot*p*2.45;
        float billows=1.-abs(2.*skyNoise(q)-1.);
        float fine=.025*skyNoise(q*2.37+3.1)+.013*skyNoise(q*5.23);
        field+=mix(.04,.042*billows+mix(.019,fine,detail),detail);
    } else field+=.04;
    return envelope*smoothstep(0.,mix(.115,.067,detail),field-threshold)*(1.+rain*.6);
}
float cloudShadow(vec3 world,vec3 light) {
    if(light.y<.06 || world.y>291.) return 1.;
    return 1.-.65*cloudShape(world+light*((291.-world.y)/light.y),0.);
}
vec3 renderSky(vec3 d, bool reflected) {
    vec3 sun=uFrame.sunDirAndRain.xyz;
    float day=smoothstep(-.12,.18,sun.y);
    vec3 sky=skyRadiance(d);
    float clear=day*(1.-weatherOvercast());
    sky*=mix(vec3(1.),vec3(.72,.88,1.06),clear*smoothstep(.02,.55,d.y));
    if(d.y>.04 && !reflected) {
        vec3 high=mix(vec3(.96,.53,.28),vec3(.96,.98,1.),smoothstep(.02,.35,sun.y));
        sky=mix(sky,high,.135*clear*cirrus(d));
    }
    sky+=discLight(d);
    if(day<1.) sky+=stars(d)*(1.-day)*(1.-weatherOvercast());
    vec3 eye=uFrame.cameraAndPhase.xyz;
    if(abs(d.y)<.01) return sky;
    vec2 span=(vec2(256.,326.)-eye.y)/d.y;
    float start=max(0.,min(span.x,span.y)), end=min(4800.,max(span.x,span.y));
    if(end<=start) return sky;
    vec3 light=sun.y>0.?sun:uFrame.moonAndHeld.xyz;
    vec3 sunTint=mix(vec3(1.,.39,.15),vec3(1.,.96,.9),smoothstep(.03,.48,sun.y));
    float silver=pow(max(dot(light,d),0.),8.);
    float rain=weatherOvercast();
    float trans=1.;
    vec3 cloud=vec3(0.);
    int count=reflected ? 12 : 32;
    float stepLen=(end-start)/float(count);
    // Break up distant, shallow-angle sample bands with a stable subpixel pattern.
    float detail=reflected ? 0. : 1.-smoothstep(3.,16.,stepLen);
    float jitter=fract(52.9829189*fract(dot(vec2(gl_GlobalInvocationID.xy),vec2(.06711056,.00583715))));
    float offset=reflected ? .5 : .5+.82*(jitter-.5);
    for(int i=0;i<count && trans>.025;i++) {
        vec3 wp=eye+d*(start+(float(i)+offset)*stepLen);
        float density=cloudShape(wp,detail);
        if(density<=.001) continue;
        float od=1.65*cloudShape(wp+light*19.,0.)+3.2*cloudShape(wp+light*46.,0.);
        if(detail>0.) {
            od+=detail*1.05*cloudShape(wp+light*5.,detail);
            od+=detail*.55*cloudShape(wp+light*2.,detail);
        }
        float direct=.75*exp(-od)+.25*exp(-od*.25);
        float h=clamp((wp.y-256.)/70.,0.,1.);
        vec3 scatter=mix(vec3(.105,.154,.245),vec3(.49,.61,.81),h);
        scatter+=sunTint*(1.24+silver*1.65)*direct*(1.-rain);
        scatter*=mix(vec3(.005,.008,.016),vec3(1.),day)*(1.-.46*rain);
        float opacity=1.-exp(-density*stepLen*.115);
        cloud+=trans*opacity*scatter;
        trans*=1.-opacity;
    }
    return mix(sky,sky*trans+cloud,(1.-smoothstep(850.,3700.,start))*smoothstep(.025,.16,abs(d.y)));
}
