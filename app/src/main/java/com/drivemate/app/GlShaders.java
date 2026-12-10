package com.drivemate.app;

/**
 * GLSL ES 3.0 sources of the GPU map engine (GlBaseView). Plain Java with no Android types, so a unit test can
 * write every shader to files and CI can compile them with glslangValidator before a release: a shader mistake
 * otherwise only shows up as a broken map on a phone.
 */
final class GlShaders {
    private GlShaders() { }

    static final String AREA_VS = "#version 300 es\n"
            + "layout(location=0) in vec3 a;\n"
            + "uniform mat4 u_m; uniform vec4 u_area[4]; uniform float u_alpha;\n"
            + "out vec4 v_c;\n"
            + "void main(){ gl_Position=u_m*vec4(a.xy,0.0,1.0); vec4 c=u_area[int(a.z)]; v_c=vec4(c.rgb,c.a*u_alpha); }\n";

    /** Quads pushed out by half the width plus one pixel; the fragment shader fades that pixel (anti-aliasing). */
    static final String LINE_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 p; layout(location=1) in vec2 o; layout(location=2) in vec2 sk;\n"
            + "uniform mat4 u_m; uniform vec2 u_view; uniform float u_w[16]; uniform vec4 u_col[16]; uniform float u_alpha;\n"
            + "out vec4 v_c; out float v_edge; out float v_hw; out highp vec2 v_local; flat out highp int v_slot;\n"
            + "void main(){\n"
            + "  int slot=int(sk.y); float hw=u_w[slot]*0.5; v_local=p; v_slot=slot;\n"
            + "  vec4 a=u_m*vec4(p,0.0,1.0); vec4 b=u_m*vec4(o,0.0,1.0);\n"
            // Edge distance must have the same sign on the same side of the road at both ends of a segment. Each
            // end pushes out along its own normal (self minus other), which flips between ends, so the raw side
            // flag disagreed at the far end: the anti-aliasing then faded to transparent along the quad's diagonal,
            // a see-through seam down every road (owner screenshots, 30 Nov 2026). Order the ends canonically.
            + "  bool first=p.x<o.x||(p.x==o.x&&p.y<o.y);\n"
            + "  v_c=u_col[slot]; v_c.a*=u_alpha; v_edge=first?-sk.x:sk.x; v_hw=hw;\n"
            + "  if(hw<=0.0||a.w<0.05||b.w<0.05){gl_Position=vec4(2.0,2.0,2.0,1.0);return;}\n"
            + "  vec2 half_=u_view*0.5; vec2 sa=a.xy/a.w*half_; vec2 sb=b.xy/b.w*half_;\n"
            + "  vec2 d=sa-sb; float len=length(d); d=len<1e-4?vec2(1.0,0.0):d/len;\n"
            + "  vec2 n=vec2(-d.y,d.x);\n"
            + "  sa+=n*sk.x*(hw+1.0)+d;\n"
            + "  gl_Position=vec4(sa/half_*a.w,a.z,a.w);\n"
            + "}\n";

    static final String LINE_FS = "#version 300 es\nprecision mediump float;\n"
            + "in vec4 v_c; in float v_edge; in float v_hw; out vec4 colour;\n"
            // Tile roads are left out where the exact routing roads are drawn (u_hide, mesh coordinates), so each
            // road appears once and the route line always lies on the road shown (owner screenshots, 1 Dec 2026).
            + "in highp vec2 v_local; flat in highp int v_slot; uniform highp vec4 u_hide; uniform highp int u_hideMask;\n"
            + "void main(){ if(u_hideMask!=0&&((u_hideMask>>v_slot)&1)==1&&v_local.x>=u_hide.x&&v_local.x<=u_hide.z&&v_local.y>=u_hide.y&&v_local.y<=u_hide.w) discard; float dist=abs(v_edge)*(v_hw+1.0); float k=clamp(v_hw+0.5-dist,0.0,1.0); colour=vec4(v_c.rgb,v_c.a*k); }\n";

    static final String JOINT_VS = "#version 300 es\n"
            + "layout(location=0) in vec3 a;\n"
            + "uniform mat4 u_m; uniform vec2 u_view; uniform float u_w[16]; uniform vec4 u_col[16]; uniform float u_alpha;\n"
            + "out vec4 v_c; out float v_size; out highp vec2 v_local; flat out highp int v_slot;\n"
            + "void main(){ int slot=int(a.z); v_local=a.xy; v_slot=slot; vec4 q=u_m*vec4(a.xy,0.0,1.0); v_c=u_col[slot]; v_c.a*=u_alpha; v_size=u_w[slot]+2.0;\n"
            + "  if(u_w[slot]<=0.0||q.w<0.05){gl_Position=vec4(2.0,2.0,2.0,1.0);gl_PointSize=1.0;return;}\n"
            + "  gl_Position=q; gl_PointSize=v_size; }\n";

    static final String JOINT_FS = "#version 300 es\nprecision mediump float;\n"
            + "in vec4 v_c; in float v_size; out vec4 colour;\n"
            + "in highp vec2 v_local; flat in highp int v_slot; uniform highp vec4 u_hide; uniform highp int u_hideMask;\n"
            + "void main(){ if(u_hideMask!=0&&((u_hideMask>>v_slot)&1)==1&&v_local.x>=u_hide.x&&v_local.x<=u_hide.z&&v_local.y>=u_hide.y&&v_local.y<=u_hide.w) discard; float r=length(gl_PointCoord-vec2(0.5))*v_size; float k=clamp(v_size*0.5-0.5-r+0.5,0.0,1.0); if(k<=0.0) discard; colour=vec4(v_c.rgb,v_c.a*k); }\n";

    // Route-only shader variants keep the road tile vertex layouts unchanged.
    // High precision is essential for cumulative distance on long journeys.
    static final String ROUTE_LINE_VS = LINE_VS
            .replace("out vec4 v_c;", "layout(location=3) in float a_along; out highp float v_along; out vec4 v_c;")
            .replace("void main(){", "void main(){ v_along=a_along;");
    static final String ROUTE_LINE_FS = LINE_FS
            .replace("in vec4 v_c;", "in highp float v_along; uniform highp float u_progress; in vec4 v_c;")
            .replace("void main(){", "void main(){ if(v_along<u_progress) discard;");
    static final String ROUTE_JOINT_VS = JOINT_VS
            .replace("out vec4 v_c;", "layout(location=1) in float a_along; out highp float v_along; out vec4 v_c;")
            .replace("void main(){", "void main(){ v_along=a_along;");
    static final String ROUTE_JOINT_FS = JOINT_FS
            .replace("in vec4 v_c;", "in highp float v_along; uniform highp float u_progress; in vec4 v_c;")
            .replace("void main(){", "void main(){ if(v_along<u_progress) discard;");

    /** Raised buildings: height lifts the vertex up the screen, scaled by distance. */
    static final String BUILDING_VS = "#version 300 es\n"
            + "layout(location=0) in vec4 a;\n"
            + "uniform mat4 u_m; uniform float u_lift; uniform float u_depth; uniform float u_anchorY; uniform vec4 u_col;\n"
            + "out vec4 v_c;\n"
            + "void main(){ vec4 q=u_m*vec4(a.xy,0.0,1.0); float dw=a.z*u_depth; q.y+=a.z*u_lift+u_anchorY*dw; q.z+=dw; q.w+=dw; gl_Position=q; float s=a.w/100.0; v_c=vec4(u_col.rgb*s,1.0); }\n";

    static final String FILL_FS = "#version 300 es\nprecision mediump float;\n"
            + "in vec4 v_c; out vec4 colour; void main(){ colour=v_c; }\n";

    /** Names and markers from a texture page: clip-space position, page position, opacity. */
    static final String ATLAS_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 p; layout(location=1) in vec2 uv; layout(location=2) in float a; layout(location=3) in float mode;\n"
            + "out vec2 v_uv; out float v_a; flat out mediump float v_mode; void main(){ gl_Position=vec4(p,0.0,1.0); v_uv=uv; v_a=a; v_mode=mode; }\n";

    static final String ATLAS_FS = "#version 300 es\nprecision mediump float;\n"
            + "uniform sampler2D u_tex; in vec2 v_uv; in float v_a; flat in mediump float v_mode; out vec4 colour;\n"
            + "void main(){ vec4 s=texture(u_tex,v_uv); float d=s.r; float aa=clamp(fwidth(d)*0.5,0.015,0.15); if(v_mode<0.5){colour=s*v_a;return;} bool night=v_mode>2.5; bool secondary=v_mode==2.0||v_mode==4.0; vec3 fg=night?(secondary?vec3(0.788,0.839,0.871):vec3(0.933,0.957,0.973)):(secondary?vec3(0.290,0.345,0.384):vec3(0.122,0.176,0.220)); vec3 halo=night?vec3(0.078,0.153,0.216):vec3(0.973,0.980,0.969); float ink=smoothstep(0.5-aa,0.5+aa,d); float h=smoothstep(0.3125-aa,0.3125+aa,d)*0.95*(1.0-ink); colour=vec4(fg*ink+halo*h,ink+h)*v_a; }\n";

    /** Horizon haze: clip-space position and opacity, one colour. */
    static final String HAZE_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 p; layout(location=1) in float a; out float v_a;\n"
            + "void main(){ gl_Position=vec4(p,0.0,1.0); v_a=a; }\n";

    static final String HAZE_FS = "#version 300 es\nprecision mediump float;\n"
            + "uniform vec3 u_col; in float v_a; out vec4 colour; void main(){ colour=vec4(u_col,v_a); }\n";

    /** Plain shapes in screen pixels (the turn arrow). */
    static final String FLAT_VS = "#version 300 es\n"
            + "layout(location=0) in vec2 p; uniform vec2 u_view;\n"
            + "void main(){ gl_Position=vec4(p.x/u_view.x*2.0-1.0, 1.0-p.y/u_view.y*2.0, 0.0, 1.0); }\n";

    static final String FLAT_FS = "#version 300 es\nprecision mediump float;\n"
            + "uniform vec4 u_col; out vec4 colour; void main(){ colour=u_col; }\n";

    /** Every program's sources, by name: name, vertex shader, fragment shader. */
    static final String[][] PROGRAMS = {
            {"area", AREA_VS, FILL_FS}, {"line", LINE_VS, LINE_FS}, {"joint", JOINT_VS, JOINT_FS},
            {"route_line", ROUTE_LINE_VS, ROUTE_LINE_FS}, {"route_joint", ROUTE_JOINT_VS, ROUTE_JOINT_FS},
            {"building", BUILDING_VS, FILL_FS}, {"atlas", ATLAS_VS, ATLAS_FS}, {"flat", FLAT_VS, FLAT_FS},
            {"haze", HAZE_VS, HAZE_FS},
    };
}
