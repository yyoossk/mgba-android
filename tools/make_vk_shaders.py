#!/usr/bin/env python3
"""Vulkan 用のシェーダー（SPIR-V）を作る。

OpenGL ES 用のシェーダー（mgba_jni.c の VERT_SRC / FRAG_SRC）を GLSL 4.50 に書き換えて
glslangValidator で SPIR-V にし、app/src/main/cpp/vk_shaders.h に C の配列として書き出す。
シェーダーを変えたら、これを動かし直す:
    python3 tools/make_vk_shaders.py [glslangValidator のパス]
"""
import os, re, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CPP = os.path.join(ROOT, "app/src/main/cpp")
GLSLANG = sys.argv[1] if len(sys.argv) > 1 else "glslangValidator"

src = open(os.path.join(CPP, "mgba_jni.c"), encoding="utf-8").read()


def c_string(name):
    i = src.index("static const char* %s =" % name)
    j = src.index(";\n", i)
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', src[i:j])
    return "".join(parts).encode().decode("unicode_escape").encode("latin-1").decode("utf-8")


frag = c_string("FRAG_SRC")
# 頭の precision の部分を取り、uniform を push constant に置き換える
body = frag[frag.index("varying vec2 vUv;"):]
body = body.replace("varying vec2 vUv;", "layout(location = 0) in vec2 vUv;\nlayout(location = 0) out vec4 outColor;")
body = body.replace("texture2D(", "texture(").replace("gl_FragColor", "outColor")
frag450 = """#version 450
layout(binding = 0) uniform sampler2D uTex;
layout(binding = 1) uniform sampler2D uPrev;
layout(push_constant) uniform P {
  vec2 uvMax; vec2 texSize; vec2 scale; vec2 maxUv;
  float sharp; float blend; float fx; float color; float gain;
} pc;
#define uTexSize pc.texSize
#define uScale pc.scale
#define uSharp pc.sharp
#define uBlend pc.blend
#define uFx pc.fx
#define uColor pc.color
#define uMaxUv pc.maxUv
#define uGain pc.gain
""" + body

vert450 = """#version 450
layout(push_constant) uniform P {
  vec2 uvMax; vec2 texSize; vec2 scale; vec2 maxUv;
  float sharp; float blend; float fx; float color; float gain;
} pc;
layout(location = 0) out vec2 vUv;
void main() {
  /* 4 つの頂点で画面いっぱいの四角（Vulkan は上が -1） */
  vec2 p = vec2(float(gl_VertexIndex & 1), float(gl_VertexIndex >> 1));
  vUv = p * pc.uvMax;
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""


def compile_spv(text, stage):
    with tempfile.TemporaryDirectory() as d:
        s = os.path.join(d, "s." + stage)
        o = os.path.join(d, "s.spv")
        open(s, "w").write(text)
        subprocess.run([GLSLANG, "-V", "-o", o, s], check=True, stdout=subprocess.PIPE)
        data = open(o, "rb").read()
    words = [int.from_bytes(data[i:i + 4], "little") for i in range(0, len(data), 4)]
    return words


out = ["/* tools/make_vk_shaders.py で作ったファイル（手で書き換えない） */", "#include <stdint.h>"]
for name, text, stage in (("vkVertSpv", vert450, "vert"), ("vkFragSpv", frag450, "frag")):
    w = compile_spv(text, stage)
    out.append("static const uint32_t %s[] = {" % name)
    for i in range(0, len(w), 8):
        out.append("\t" + ", ".join("0x%08x" % x for x in w[i:i + 8]) + ",")
    out.append("};")
open(os.path.join(CPP, "vk_shaders.h"), "w").write("\n".join(out) + "\n")
print("vk_shaders.h を書きました")
