
#include <jni.h>
#include <string>
#include <android/log.h>

#define TAG "GGUF_NATIVE"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)

struct ModelContext {
    bool is_initialized = false;
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_robin_videoapp_GgufVideoEngine_nativeInitModel(
        JNIEnv* env, jobject /* this */, jstring model_path) {

    const char* path = env->GetStringUTFChars(model_path, nullptr);
    LOGD("Model loading from: %s", path);

    ModelContext* ctx = new ModelContext();
    ctx->is_initialized = true;

    env->ReleaseStringUTFChars(model_path, path);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_robin_videoapp_GgufVideoEngine_nativeGenerateFrame(
        JNIEnv* env, jobject /* this */, jlong model_ptr, jstring prompt, jint width, jint height) {

    ModelContext* ctx = reinterpret_cast<ModelContext*>(model_ptr);
    if (!ctx || !ctx->is_initialized) return nullptr;

    int frame_size = width * height * 3;
    unsigned char* fake_frame = new unsigned char[frame_size];
    for(int i = 0; i < frame_size; i++) {
        fake_frame[i] = (i % 255);
    }

    jbyteArray output_array = env->NewByteArray(frame_size);
    env->SetByteArrayRegion(output_array, 0, frame_size, reinterpret_cast<jbyte*>(fake_frame));

    delete[] fake_frame;
    return output_array;
}

extern "C" JNIEXPORT void JNICALL
Java_com_robin_videoapp_GgufVideoEngine_nativeFreeModel(
        JNIEnv* env, jobject /* this */, jlong model_ptr) {

    ModelContext* ctx = reinterpret_cast<ModelContext*>(model_ptr);
    if (ctx) {
        delete ctx;
    }
}

