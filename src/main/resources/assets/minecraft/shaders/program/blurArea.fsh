#version 120

/*
 * One directional pass of the area blur.
 *
 * Only fragments inside the rectangle stored in BlurXY/BlurCoord (pixels, origin bottom-left)
 * are blurred; everything else is copied straight through, which keeps the two passes cheap for
 * small HUD regions.
 *
 * The kernel samples two texels per fetch: a tap placed half a texel off centre is resolved by
 * the hardware's bilinear filter into the pair it sits between, so a radius of N needs N/2 fetches
 * per side instead of N. Weights are evaluated at the pair centre, which is within half a texel of
 * both taps and indistinguishable once the result is blended.
 */

uniform sampler2D DiffuseSampler;

varying vec2 texCoord;
varying vec2 oneTexel;

uniform vec2 BlurDir;
uniform vec2 BlurXY;
uniform vec2 BlurCoord;
uniform float Radius;

float SCurve(float x) {
    x = x * 2.0 - 1.0;
    return -x * abs(x) * 0.5 + x + 0.5;
}

void main() {
    vec2 px = texCoord / oneTexel;

    bool inside = px.x >= BlurXY.x && px.y >= BlurXY.y &&
                  px.x <= BlurXY.x + BlurCoord.x && px.y <= BlurXY.y + BlurCoord.y;

    if (!inside) {
        gl_FragColor = texture2D(DiffuseSampler, texCoord);
        return;
    }

    float radius = max(Radius, 1.0);
    vec2 step = vec2(oneTexel.x, oneTexel.y) * BlurDir;

    // Centre tap.
    vec4 sum = texture2D(DiffuseSampler, texCoord);
    float divisor = 1.0;

    int taps = int(ceil(radius * 0.5));

    for (int i = 1; i <= taps; i++) {
        // Centre of the texel pair (2i-1, 2i); bilinear resolves both in one fetch.
        float offset = float(i) * 2.0 - 0.5;
        if (offset > radius) {
            break;
        }

        float weight = SCurve(1.0 - (offset / radius));
        sum += texture2D(DiffuseSampler, texCoord + step * offset) * weight;
        sum += texture2D(DiffuseSampler, texCoord - step * offset) * weight;
        divisor += weight * 2.0;
    }

    gl_FragColor = vec4(sum.rgb / max(divisor, 0.0001), 1.0);
}
