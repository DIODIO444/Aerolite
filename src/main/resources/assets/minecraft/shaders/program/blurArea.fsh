#version 120

/*
 * One directional pass of the area blur.
 *
 * Only fragments inside the rectangle stored in BlurXY/BlurCoord (pixels, origin bottom-left)
 * are blurred; everything else is copied straight through, which keeps the two passes cheap for
 * small HUD regions. The rectangle used to be compared in half-scaled units, so it only lined up
 * with the requested area when the GUI scale happened to be 2.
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
    float radiusMultiplier = 1.0 / radius;

    vec4 sum = vec4(0.0);
    float divisor = 0.0;

    for (float x = -radius; x <= radius; x += 1.0) {
        float weight = SCurve(1.0 - (abs(x) * radiusMultiplier));
        sum += texture2D(DiffuseSampler, texCoord + vec2(x * oneTexel.x, x * oneTexel.y) * BlurDir) * weight;
        divisor += weight;
    }

    gl_FragColor = vec4(sum.rgb / max(divisor, 0.0001), 1.0);
}
