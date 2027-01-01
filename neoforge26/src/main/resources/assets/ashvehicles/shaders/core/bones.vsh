#version 330

// Minecraft's core/entity.vsh for many copies of one bone. Each copy's matrix (three rows) and light are among its 17 texels
// of Instances; ModelOffset.x is the first copy of this draw.

#moj_import <minecraft:light.glsl>
#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:sample_lightmap.glsl>

in vec3 Position;
in vec2 UV0;
in vec3 Normal;

uniform sampler2D Sampler2;
uniform samplerBuffer Instances;

out float sphericalVertexDistance;
out float cylindricalVertexDistance;
out vec4 vertexPerFaceColorBack;
out vec4 vertexPerFaceColorFront;
out vec4 lightMapColor;
out vec2 texCoord0;

uvec4 bytesAt(int texel) {
    return uvec4(texelFetch(Instances, texel) * 255.0 + 0.5);
}

float floatAt(int texel) {
    uvec4 bytes = bytesAt(texel);
    return uintBitsToFloat(bytes.x | bytes.y << 8 | bytes.z << 16 | bytes.w << 24);
}

vec4 rowAt(int texel) {
    return vec4(floatAt(texel), floatAt(texel + 1), floatAt(texel + 2), floatAt(texel + 3));
}

void main() {
    int first = (int(ModelOffset.x + 0.5) + gl_InstanceID) * 17;
    vec4 row0 = rowAt(first);
    vec4 row1 = rowAt(first + 4);
    vec4 row2 = rowAt(first + 8);
    uvec4 lit = bytesAt(first + 13);

    vec4 local = vec4(Position, 1.0);
    vec3 at = vec3(dot(row0, local), dot(row1, local), dot(row2, local));
    vec3 normal = normalize(vec3(dot(row0.xyz, Normal), dot(row1.xyz, Normal), dot(row2.xyz, Normal)));

    gl_Position = ProjMat * ModelViewMat * vec4(at, 1.0);
    sphericalVertexDistance = fog_spherical_distance(at);
    cylindricalVertexDistance = fog_cylindrical_distance(at);

    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, normal);
    vertexPerFaceColorBack = minecraft_mix_light_separate(-light, vec4(1.0));
    vertexPerFaceColorFront = minecraft_mix_light_separate(light, vec4(1.0));
    lightMapColor = sample_lightmap(Sampler2, ivec2(lit.x | lit.y << 8, lit.z | lit.w << 8));
    texCoord0 = UV0;
}
