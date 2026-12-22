#include <jni.h>
#include <vector>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>

// Row-major matrix multiplication used by the differentiable tensor engine.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_phind_androidtest_lab_NativeMath_multiply(
        JNIEnv* env, jobject, jfloatArray a, jfloatArray b, jint rows, jint inner, jint cols) {
    if (rows <= 0 || inner <= 0 || cols <= 0 ||
        env->GetArrayLength(a) != rows * inner || env->GetArrayLength(b) != inner * cols) return nullptr;
    std::vector<float> left(rows * inner), right(inner * cols), result(rows * cols, 0.f);
    env->GetFloatArrayRegion(a, 0, left.size(), left.data());
    env->GetFloatArrayRegion(b, 0, right.size(), right.data());
    for (int r = 0; r < rows; ++r)
        for (int k = 0; k < inner; ++k)
            for (int c = 0; c < cols; ++c)
                result[r * cols + c] += left[r * inner + k] * right[k * cols + c];
    auto output = env->NewFloatArray(result.size());
    if (output) env->SetFloatArrayRegion(output, 0, result.size(), result.data());
    return output;
}

// Optional OpenGL ES compute backend for matrix benchmarks. A private context
// keeps GPU resources on the calling worker thread.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_phind_androidtest_lab_NativeMath_gpuMultiply(
        JNIEnv* env, jobject, jfloatArray a, jfloatArray b, jint rows, jint inner, jint cols) {
    if (rows <= 0 || inner <= 0 || cols <= 0 ||
        env->GetArrayLength(a) != rows * inner || env->GetArrayLength(b) != inner * cols) return nullptr;
    std::vector<float> left(rows * inner), right(inner * cols), result(rows * cols);
    env->GetFloatArrayRegion(a, 0, left.size(), left.data());
    env->GetFloatArrayRegion(b, 0, right.size(), right.data());
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return nullptr;
    const EGLint configAttrs[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_NONE};
    EGLConfig config;
    EGLint count = 0;
    if (!eglChooseConfig(display, configAttrs, &config, 1, &count) || !count) {
        eglTerminate(display); return nullptr;
    }
    const EGLint contextAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    const EGLint surfaceAttrs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttrs);
    EGLSurface surface = eglCreatePbufferSurface(display, config, surfaceAttrs);
    if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE ||
        !eglMakeCurrent(display, surface, surface, context)) {
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        eglTerminate(display); return nullptr;
    }
    const char* source = R"(#version 310 es
precision highp float;
layout(local_size_x=8, local_size_y=8) in;
layout(std430, binding=0) readonly buffer A { float a[]; };
layout(std430, binding=1) readonly buffer B { float b[]; };
layout(std430, binding=2) writeonly buffer C { float c[]; };
uniform int rows;
uniform int innerSize;
uniform int cols;
void main() {
    int r = int(gl_GlobalInvocationID.y);
    int col = int(gl_GlobalInvocationID.x);
    if (r >= rows || col >= cols) return;
    float sum = 0.0;
    for (int k = 0; k < innerSize; ++k) sum += a[r*innerSize+k] * b[k*cols+col];
    c[r*cols+col] = sum;
})";
    GLuint shader = glCreateShader(GL_COMPUTE_SHADER);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint compiled = 0, linked = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    GLuint program = glCreateProgram();
    if (compiled) {
        glAttachShader(program, shader);
        glLinkProgram(program);
        glGetProgramiv(program, GL_LINK_STATUS, &linked);
    }
    bool ok = false;
    GLuint buffers[3] = {};
    if (linked) {
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "rows"), rows);
        glUniform1i(glGetUniformLocation(program, "innerSize"), inner);
        glUniform1i(glGetUniformLocation(program, "cols"), cols);
        glGenBuffers(3, buffers);
        const void* data[] = {left.data(), right.data(), nullptr};
        const size_t sizes[] = {left.size(), right.size(), result.size()};
        for (int i = 0; i < 3; ++i) {
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffers[i]);
            glBufferData(GL_SHADER_STORAGE_BUFFER, sizes[i] * sizeof(float), data[i], GL_DYNAMIC_COPY);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, buffers[i]);
        }
        glDispatchCompute((cols + 7) / 8, (rows + 7) / 8, 1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffers[2]);
        void* mapped = glMapBufferRange(GL_SHADER_STORAGE_BUFFER, 0,
            result.size() * sizeof(float), GL_MAP_READ_BIT);
        if (mapped) {
            const float* values = static_cast<const float*>(mapped);
            for (size_t i = 0; i < result.size(); ++i) result[i] = values[i];
            ok = glUnmapBuffer(GL_SHADER_STORAGE_BUFFER) == GL_TRUE && glGetError() == GL_NO_ERROR;
        }
        glDeleteBuffers(3, buffers);
    }
    glDeleteProgram(program);
    glDeleteShader(shader);
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroySurface(display, surface);
    eglDestroyContext(display, context);
    eglTerminate(display);
    if (!ok) return nullptr;
    auto output = env->NewFloatArray(result.size());
    if (output) env->SetFloatArrayRegion(output, 0, result.size(), result.data());
    return output;
}
