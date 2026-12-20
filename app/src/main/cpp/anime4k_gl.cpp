// Garasu: runs an Anime4K upscaling shader (an mpv user shader: passes of GLSL with //! directives) with
// OpenGL ES 3 on an offscreen context, a band of rows at a time, so a caller can pause between bands and a
// tall page never needs huge textures. Intermediate results are half floats (the network's values go below
// zero); the last pass writes 8-bit colour, which is read back into the destination bitmap.

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cstdlib>
#include <map>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#define LOG_TAG "GarasuAnime4K"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Pass {
    std::string desc;
    std::vector<std::string> binds;
    std::string save;  // "MAIN" when the pass replaces the hooked image
    std::string width;
    std::string height;
    std::string body;
    GLuint program = 0;
    std::vector<GLint> samplers;
    std::vector<GLint> sizes;
    std::vector<std::string> releaseAfter;  // textures no later pass reads
};

struct Texture {
    GLuint id = 0;
    int w = 0;
    int h = 0;
    bool half = false;
};

std::mutex gLock;
EGLDisplay gDisplay = EGL_NO_DISPLAY;
EGLContext gContext = EGL_NO_CONTEXT;
EGLSurface gSurface = EGL_NO_SURFACE;
bool gReady = false;
GLuint gVao = 0;
GLuint gVbo = 0;
GLuint gFbo = 0;
GLint gMaxTexture = 4096;
std::vector<Pass> gPasses;
std::vector<Texture> gPool;

const char* kVertex = R"(#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTex;
out vec2 vTex;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vTex = aTex;
}
)";

bool makeCurrent() {
    if (gReady) return eglMakeCurrent(gDisplay, gSurface, gSurface, gContext) == EGL_TRUE;

    gDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (gDisplay == EGL_NO_DISPLAY || !eglInitialize(gDisplay, nullptr, nullptr)) return false;
    const EGLint configAttributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
    };
    EGLConfig config;
    EGLint count = 0;
    if (!eglChooseConfig(gDisplay, configAttributes, &config, 1, &count) || count < 1) return false;
    const EGLint pbuffer[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    gSurface = eglCreatePbufferSurface(gDisplay, config, pbuffer);
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    gContext = eglCreateContext(gDisplay, config, EGL_NO_CONTEXT, contextAttributes);
    if (gSurface == EGL_NO_SURFACE || gContext == EGL_NO_CONTEXT) return false;
    if (!eglMakeCurrent(gDisplay, gSurface, gSurface, gContext)) return false;

    // A quad over the whole target; texture coordinates run with the rows (row 0 is the top of the image)
    const float quad[] = {
        -1.f, -1.f, 0.f, 0.f, 1.f, -1.f, 1.f, 0.f, -1.f, 1.f, 0.f, 1.f, 1.f, 1.f, 1.f, 1.f,
    };
    glGenVertexArrays(1, &gVao);
    glBindVertexArray(gVao);
    glGenBuffers(1, &gVbo);
    glBindBuffer(GL_ARRAY_BUFFER, gVbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), nullptr);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), reinterpret_cast<void*>(2 * sizeof(float)));
    glEnableVertexAttribArray(1);
    glGenFramebuffers(1, &gFbo);
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &gMaxTexture);
    gReady = true;
    LOGI("GL: %s, %s, max texture %d", glGetString(GL_RENDERER), glGetString(GL_VERSION), gMaxTexture);
    return true;
}

void release() { eglMakeCurrent(gDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT); }

std::string trim(const std::string& s) {
    const auto start = s.find_first_not_of(" \t\r");
    if (start == std::string::npos) return "";
    const auto end = s.find_last_not_of(" \t\r");
    return s.substr(start, end - start + 1);
}

GLuint compile(GLenum type, const std::string& source) {
    GLuint shader = glCreateShader(type);
    const char* text = source.c_str();
    glShaderSource(shader, 1, &text, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        LOGE("Shader didn't compile: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

// The fragment shader of a pass: mpv's names for each bound texture, then the pass's own code
std::string fragmentSource(const Pass& pass) {
    std::string s =
        "#version 300 es\n"
        "precision highp float;\n"
        "precision highp int;\n"
        "precision highp sampler2D;\n"
        "in vec2 vTex;\n"
        "out vec4 fragColor;\n";
    for (const auto& name : pass.binds) {
        s += "uniform sampler2D " + name + "_raw;\n";
        s += "uniform vec2 " + name + "_size;\n";
        s += "#define " + name + "_pos vTex\n";
        s += "#define " + name + "_pt (vec2(1.0) / " + name + "_size)\n";
        s += "#define " + name + "_mul 1.0\n";
        s += "#define " + name + "_tex(pos) texture(" + name + "_raw, pos)\n";
        s += "#define " + name + "_texOff(off) texture(" + name + "_raw, vTex + " + name + "_pt * vec2(off))\n";
    }
    s += pass.body;
    s += "\nvoid main() { fragColor = hook(); }\n";
    return s;
}

void deletePrograms() {
    for (auto& pass : gPasses) {
        if (pass.program) glDeleteProgram(pass.program);
    }
    gPasses.clear();
    for (auto& texture : gPool) glDeleteTextures(1, &texture.id);
    gPool.clear();
}

bool parse(const std::string& text, std::vector<Pass>& passes) {
    std::istringstream in(text);
    std::string line;
    Pass* current = nullptr;
    bool inHeader = false;
    while (std::getline(in, line)) {
        const std::string t = trim(line);
        if (t.rfind("//!", 0) == 0) {
            if (!inHeader) {
                passes.emplace_back();
                current = &passes.back();
                inHeader = true;
            }
            const auto space = t.find(' ');
            const std::string key = t.substr(3, space == std::string::npos ? std::string::npos : space - 3);
            const std::string value = space == std::string::npos ? "" : trim(t.substr(space + 1));
            if (key == "DESC") current->desc = value;
            else if (key == "BIND") current->binds.push_back(value);
            else if (key == "SAVE") current->save = value;
            else if (key == "WIDTH") current->width = value;
            else if (key == "HEIGHT") current->height = value;
            else if (key == "TEXTURE" || key == "BUFFER" || key == "PARAM") {
                LOGE("Unsupported directive //!%s", key.c_str());
                return false;
            }
            continue;
        }
        inHeader = false;
        if (current != nullptr) current->body += line + "\n";
    }
    for (auto& pass : passes) {
        if (pass.save.empty() || pass.save == "HOOKED") pass.save = "MAIN";
        for (auto& bind : pass.binds) {
            if (bind == "HOOKED") bind = "MAIN";
        }
    }
    return !passes.empty() && passes.back().save == "MAIN";
}

// mpv's size expressions: reverse Polish, with NAME.w / NAME.h, numbers and + - * / > <
float evaluate(const std::string& expression, const std::map<std::string, std::pair<int, int>>& sizes, float fallback) {
    if (expression.empty()) return fallback;
    std::vector<float> stack;
    std::istringstream in(expression);
    std::string token;
    while (in >> token) {
        if (token.size() == 1 && std::string("+-*/<>").find(token[0]) != std::string::npos) {
            if (stack.size() < 2) return fallback;
            const float b = stack.back();
            stack.pop_back();
            const float a = stack.back();
            stack.pop_back();
            float r = 0.f;
            switch (token[0]) {
                case '+': r = a + b; break;
                case '-': r = a - b; break;
                case '*': r = a * b; break;
                case '/': r = b != 0.f ? a / b : 0.f; break;
                case '>': r = a > b ? 1.f : 0.f; break;
                case '<': r = a < b ? 1.f : 0.f; break;
            }
            stack.push_back(r);
            continue;
        }
        const auto dot = token.rfind('.');
        if (dot != std::string::npos && (token.substr(dot) == ".w" || token.substr(dot) == ".h" ||
                                          token.substr(dot) == ".width" || token.substr(dot) == ".height")) {
            const auto it = sizes.find(token.substr(0, dot));
            if (it == sizes.end()) return fallback;
            const bool w = token[dot + 1] == 'w';
            stack.push_back(static_cast<float>(w ? it->second.first : it->second.second));
            continue;
        }
        stack.push_back(std::strtof(token.c_str(), nullptr));
    }
    return stack.size() == 1 ? stack.back() : fallback;
}

Texture takeTexture(int w, int h, bool half) {
    for (size_t i = 0; i < gPool.size(); i++) {
        if (gPool[i].w == w && gPool[i].h == h && gPool[i].half == half) {
            Texture t = gPool[i];
            gPool.erase(gPool.begin() + static_cast<long>(i));
            return t;
        }
    }
    Texture t;
    t.w = w;
    t.h = h;
    t.half = half;
    glGenTextures(1, &t.id);
    glBindTexture(GL_TEXTURE_2D, t.id);
    glTexStorage2D(GL_TEXTURE_2D, 1, half ? GL_RGBA16F : GL_RGBA8, w, h);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return t;
}

void giveBack(const Texture& t) {
    if (t.id == 0) return;
    gPool.push_back(t);
    // Keep the pool small: a band uses the same few sizes over and over
    while (gPool.size() > 24) {
        glDeleteTextures(1, &gPool.front().id);
        gPool.erase(gPool.begin());
    }
}

}  // namespace

// Compiles every pass of [source] (an mpv user shader); false if it can't be used.
extern "C" JNIEXPORT jboolean JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuAnime4K_nativeLoad(JNIEnv* env, jobject, jstring source) {
    std::lock_guard<std::mutex> lock(gLock);
    if (!makeCurrent()) {
        LOGE("No OpenGL ES 3 context");
        return JNI_FALSE;
    }
    deletePrograms();

    const char* chars = env->GetStringUTFChars(source, nullptr);
    std::string text(chars);
    env->ReleaseStringUTFChars(source, chars);

    std::vector<Pass> passes;
    if (!parse(text, passes)) {
        LOGE("Couldn't read the shader");
        release();
        return JNI_FALSE;
    }
    GLint units = 16;
    glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, &units);
    for (const auto& pass : passes) {
        if (static_cast<GLint>(pass.binds.size()) > units) {
            LOGE("Pass %s reads %zu textures; this GPU takes %d", pass.desc.c_str(), pass.binds.size(), units);
            release();
            return JNI_FALSE;
        }
    }

    GLuint vertex = compile(GL_VERTEX_SHADER, kVertex);
    bool ok = vertex != 0;
    for (auto& pass : passes) {
        if (!ok) break;
        GLuint fragment = compile(GL_FRAGMENT_SHADER, fragmentSource(pass));
        if (fragment == 0) {
            LOGE("In pass %s", pass.desc.c_str());
            ok = false;
            break;
        }
        pass.program = glCreateProgram();
        glAttachShader(pass.program, vertex);
        glAttachShader(pass.program, fragment);
        glLinkProgram(pass.program);
        glDeleteShader(fragment);
        GLint linked = 0;
        glGetProgramiv(pass.program, GL_LINK_STATUS, &linked);
        if (!linked) {
            LOGE("Pass %s didn't link", pass.desc.c_str());
            ok = false;
            break;
        }
        for (const auto& name : pass.binds) {
            pass.samplers.push_back(glGetUniformLocation(pass.program, (name + "_raw").c_str()));
            pass.sizes.push_back(glGetUniformLocation(pass.program, (name + "_size").c_str()));
        }
    }
    if (vertex) glDeleteShader(vertex);

    if (ok) {
        // After which pass each saved texture is last read, so it can go back to the pool
        std::map<std::string, size_t> lastRead;
        for (size_t i = 0; i < passes.size(); i++) {
            for (const auto& name : passes[i].binds) lastRead[name] = i;
        }
        for (const auto& entry : lastRead) {
            if (entry.first != "MAIN") passes[entry.second].releaseAfter.push_back(entry.first);
        }
        gPasses = std::move(passes);
        LOGI("Loaded %zu passes", gPasses.size());
    } else {
        for (auto& pass : passes) {
            if (pass.program) glDeleteProgram(pass.program);
        }
    }
    release();
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Upscales rows [y0, y1) of src (ARGB_8888) into rows [2 * y0, 2 * y1) of dst (twice src's size), reading
// [margin] rows more above and below for the network's view. 0 on success.
extern "C" JNIEXPORT jint JNICALL
Java_eu_kanade_tachiyomi_util_upscale_GarasuAnime4K_nativeUpscaleRows(
    JNIEnv* env, jobject, jobject src, jobject dst, jint y0, jint y1, jint margin) {
    std::lock_guard<std::mutex> lock(gLock);
    if (gPasses.empty()) return -1;

    AndroidBitmapInfo srcInfo;
    AndroidBitmapInfo dstInfo;
    if (AndroidBitmap_getInfo(env, src, &srcInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, dst, &dstInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return -2;
    }
    const int w = static_cast<int>(srcInfo.width);
    const int h = static_cast<int>(srcInfo.height);
    if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        static_cast<int>(dstInfo.width) != w * 2 || static_cast<int>(dstInfo.height) != h * 2 || y0 < 0 ||
        y1 > h || y0 >= y1 || srcInfo.stride % 4 != 0 || dstInfo.stride % 4 != 0) {
        return -3;
    }
    if (!makeCurrent()) return -4;

    const int top = std::max(0, static_cast<int>(y0 - margin));
    const int bottom = std::min(h, static_cast<int>(y1 + margin));
    const int bandH = bottom - top;
    if (w * 2 > gMaxTexture || bandH * 2 > gMaxTexture) {
        release();
        return -6;
    }

    void* srcPixels = nullptr;
    void* dstPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, src, &srcPixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        release();
        return -5;
    }
    if (AndroidBitmap_lockPixels(env, dst, &dstPixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, src);
        release();
        return -5;
    }

    int result = 0;
    std::map<std::string, Texture> textures;
    std::map<std::string, std::pair<int, int>> sizes;

    Texture main = takeTexture(w, bandH, false);
    glBindTexture(GL_TEXTURE_2D, main.id);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, static_cast<GLint>(srcInfo.stride / 4));
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, bandH, GL_RGBA, GL_UNSIGNED_BYTE,
                    static_cast<const uint8_t*>(srcPixels) + static_cast<size_t>(top) * srcInfo.stride);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    textures["MAIN"] = main;
    sizes["MAIN"] = {w, bandH};
    sizes["NATIVE_CROPPED"] = {w, bandH};
    sizes["OUTPUT"] = {w * 2, bandH * 2};

    glBindFramebuffer(GL_FRAMEBUFFER, gFbo);
    glBindVertexArray(gVao);
    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);

    for (size_t i = 0; i < gPasses.size() && result == 0; i++) {
        const Pass& pass = gPasses[i];
        const bool last = i + 1 == gPasses.size();
        const auto& hooked = sizes["MAIN"];
        const int outW = static_cast<int>(evaluate(pass.width, sizes, static_cast<float>(hooked.first)) + 0.5f);
        const int outH = static_cast<int>(evaluate(pass.height, sizes, static_cast<float>(hooked.second)) + 0.5f);
        if (outW <= 0 || outH <= 0 || outW > gMaxTexture || outH > gMaxTexture) {
            LOGE("Pass %s: size %dx%d", pass.desc.c_str(), outW, outH);
            result = -7;
            break;
        }
        Texture target = takeTexture(outW, outH, !last);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target.id, 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            LOGE("Can't draw into a %s texture", last ? "colour" : "half-float");
            giveBack(target);
            result = -8;
            break;
        }
        glViewport(0, 0, outW, outH);
        glUseProgram(pass.program);
        for (size_t b = 0; b < pass.binds.size(); b++) {
            const auto it = textures.find(pass.binds[b]);
            if (it == textures.end()) {
                LOGE("Pass %s reads %s before it's made", pass.desc.c_str(), pass.binds[b].c_str());
                result = -9;
                break;
            }
            glActiveTexture(GL_TEXTURE0 + static_cast<GLenum>(b));
            glBindTexture(GL_TEXTURE_2D, it->second.id);
            glUniform1i(pass.samplers[b], static_cast<GLint>(b));
            glUniform2f(pass.sizes[b], static_cast<float>(it->second.w), static_cast<float>(it->second.h));
        }
        if (result != 0) {
            giveBack(target);
            break;
        }
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

        const auto old = textures.find(pass.save);
        if (old != textures.end()) giveBack(old->second);
        textures[pass.save] = target;
        sizes[pass.save] = {outW, outH};
        for (const auto& name : pass.releaseAfter) {
            const auto done = textures.find(name);
            if (done != textures.end() && name != pass.save) {
                giveBack(done->second);
                textures.erase(done);
            }
        }
    }

    if (result == 0) {
        const Texture& out = textures["MAIN"];
        if (out.w != w * 2 || out.h != bandH * 2 || out.half) {
            LOGE("Result is %dx%d, not twice the band", out.w, out.h);
            result = -10;
        } else {
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, out.id, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 4);
            glPixelStorei(GL_PACK_ROW_LENGTH, static_cast<GLint>(dstInfo.stride / 4));
            auto* firstRow = static_cast<uint8_t*>(dstPixels) + static_cast<size_t>(y0) * 2 * dstInfo.stride;
            glReadPixels(0, (y0 - top) * 2, w * 2, (y1 - y0) * 2, GL_RGBA, GL_UNSIGNED_BYTE, firstRow);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            if (glGetError() != GL_NO_ERROR) {
                result = -11;
            } else {
                // Pages are opaque
                for (int y = 0; y < (y1 - y0) * 2; y++) {
                    auto* row = firstRow + static_cast<size_t>(y) * dstInfo.stride;
                    for (int x = 0; x < w * 2; x++) row[x * 4 + 3] = 255;
                }
            }
        }
    }

    for (auto& entry : textures) giveBack(entry.second);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    AndroidBitmap_unlockPixels(env, dst);
    AndroidBitmap_unlockPixels(env, src);
    release();
    return result;
}
