#version 330 core

// Direct compact vertex format for FCR's OpenGL 3.3 terrain pipeline.
// Avoids vanilla TerrainVertexBuffer (GL_TEXTURE_BUFFER / RGBA32UI) texelFetch indirection.
layout(location = 0) in vec3 a_Position;
layout(location = 1) in vec4 a_Color;     // normalized RGBA8 vertex tint * AO brightness
layout(location = 2) in vec2 a_TexCoord;  // block atlas UV
layout(location = 3) in vec2 a_LightUV;   // normalized [0..1] block/sky lightmap UV

uniform mat4 u_ProjMat;
uniform mat4 u_ModelViewMat;
uniform vec3 u_ChunkOffset;
uniform sampler2D u_LightTex;

out vec4 v_Color;
out vec2 v_TexCoord;
out float v_FragDistance;

void main() {
    vec3 worldPos = a_Position + u_ChunkOffset;
    vec4 viewPos = u_ModelViewMat * vec4(worldPos, 1.0);
    gl_Position = u_ProjMat * viewPos;

    v_FragDistance = length(viewPos.xyz);
    v_TexCoord = a_TexCoord;

    // Sample the 16x16 lightmap directly (same strategy as Sodium), clamped to texel centers
    // so edge texels never wrap or bleed into black.
    vec2 lmUv = clamp(a_LightUV, vec2(0.03125), vec2(0.96875));
    vec3 lightColor = texture(u_LightTex, lmUv).rgb;
    v_Color = vec4(a_Color.rgb * lightColor, a_Color.a);
}
