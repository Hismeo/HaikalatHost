#version 450 core
void main() {
    vec2 p=vec2((gl_VertexID&1)*4,(gl_VertexID&2)*2);
    gl_Position=vec4(p-1.0,0,1);
}
