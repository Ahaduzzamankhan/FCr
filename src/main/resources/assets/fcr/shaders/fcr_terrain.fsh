#version 330 core

// Fast OpenGL 3.3 fragment shader tuned for Intel iGPUs (single tap by default).
in vec4 v_Color;
in vec2 v_TexCoord;
in float v_FragDistance;

uniform sampler2D u_BlockTex;
uniform vec4 u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform float u_AlphaCutout; // 0.0 for SOLID/TRANSLUCENT, e.g. 0.1 or 0.5 for CUTOUT

out vec4 fragColor;

void main() {
    vec4 tex = texture(u_BlockTex, v_TexCoord);
    vec4 color = tex * v_Color;

    if (u_AlphaCutout > 0.0 && color.a < u_AlphaCutout) {
        discard;
    }

    float fogRange = max(u_FogEnd - u_FogStart, 0.0001);
    float fogFactor = clamp((u_FogEnd - v_FragDistance) / fogRange, 0.0, 1.0);
    vec3 finalRgb = mix(u_FogColor.rgb, color.rgb, fogFactor);
    fragColor = vec4(finalRgb, color.a);
}
