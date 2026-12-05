#version 120

/*
 * Liquid glass composite pass.
 *
 * Runs after the two blurArea passes: DiffuseSampler already holds the blurred screen.
 * Every fragment inside the widget rectangle is bent like a thick glass slab (edge
 * refraction + chromatic dispersion + fresnel rim + glare), everything outside is left
 * untouched. Geometry is expressed in "screen heights" so the maths is resolution
 * independent: 1.0 == the height of the framebuffer.
 */

uniform sampler2D DiffuseSampler;

varying vec2 texCoord;
varying vec2 oneTexel;

uniform vec4  Rect;       // x, y, width, height (0..1, origin bottom-left)
uniform float Aspect;     // width / height of the framebuffer
uniform float Radius;     // corner radius, in screen heights
uniform float Thickness;  // glass thickness, in screen heights
uniform float Refract;    // refraction index
uniform float Refraction; // refraction strength multiplier (0 = flat glass)
uniform float Dispersion; // chromatic dispersion strength
uniform float Fresnel;    // rim light strength
uniform vec4  Tint;       // rgba tint

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
    vec2 halfSize = max(vec2(Rect.z * Aspect, Rect.w) * 0.5, vec2(0.0001));
    vec2 center = vec2((Rect.x + Rect.z * 0.5) * Aspect, Rect.y + Rect.w * 0.5);

    vec2 p = vec2(texCoord.x * Aspect, texCoord.y);
    vec2 pc = p - center;

    float r = clamp(Radius, 0.0, min(halfSize.x, halfSize.y));
    float dist = sdRoundBox(pc, halfSize, r);

    // One pixel wide antialiasing band; also used as the composite coverage so the rounded
    // corners are smooth instead of being cut out by a hard stencil mask.
    float aa = max(oneTexel.y, 0.000001);
    float coverage = clamp(0.5 - dist / aa, 0.0, 1.0);

    // Outside the widget: draw nothing, the blurred image underneath stays visible.
    if (coverage <= 0.0) {
        gl_FragColor = vec4(0.0);
        return;
    }

    // Outward normal from the SDF gradient (one pixel step).
    float eps = max(oneTexel.y, 0.000001);
    vec2 n = vec2(
        sdRoundBox(pc + vec2(eps, 0.0), halfSize, r) - sdRoundBox(pc - vec2(eps, 0.0), halfSize, r),
        sdRoundBox(pc + vec2(0.0, eps), halfSize, r) - sdRoundBox(pc - vec2(0.0, eps), halfSize, r)
    );
    float nlen = length(n);
    n = nlen > 1e-6 ? n / nlen : vec2(0.0);

    float inside = -dist;
    float thickness = max(Thickness, 0.0001);

    // Refraction through a slab of the given thickness: rays hitting the bevel are bent
    // towards the edge normal, which is what makes the border look thick and glassy.
    float xR = clamp(1.0 - inside / thickness, 0.0, 1.0);
    float thetaI = asin(xR * xR);
    float thetaT = asin(clamp(sin(thetaI) / max(Refract, 1.0), -1.0, 1.0));
    float edgeFactor = inside < thickness ? clamp(-tan(thetaT - thetaI), 0.0, 4.0) : 0.0;

    // Cap the bend so the very edge cannot drag content from far outside the widget (that is
    // what made the corners look torn apart).
    float bend = min(edgeFactor * 0.08, 0.02);
    vec2 offset = -n * bend * Refraction;

    // Chromatic dispersion: R and B are sampled slightly further/closer than G.
    vec3 glass;
    glass.r = texture2D(DiffuseSampler, texCoord + vec2(offset.x / Aspect, offset.y) * (1.0 + 0.02 * Dispersion)).r;
    glass.g = texture2D(DiffuseSampler, texCoord + vec2(offset.x / Aspect, offset.y)).g;
    glass.b = texture2D(DiffuseSampler, texCoord + vec2(offset.x / Aspect, offset.y) * (1.0 - 0.02 * Dispersion)).b;

    // Body tint.
    vec3 col = mix(glass, Tint.rgb, Tint.a * 0.8);

    // Fresnel rim: bright band right at the border, fading towards the middle.
    float fres = pow(clamp(1.0 + dist / max(thickness * 1.5, 0.0001), 0.0, 1.0), 5.0);
    col = mix(col, mix(vec3(1.0), Tint.rgb, Tint.a * 0.5), fres * Fresnel * 0.7 * nlen);

    // Soft glare just inside the border.
    float glare = exp(-abs(dist) / 0.006);
    col = mix(col, mix(glass, Tint.rgb, Tint.a * 0.5), 0.25 * glare * nlen);

    gl_FragColor = vec4(col, coverage);
}
