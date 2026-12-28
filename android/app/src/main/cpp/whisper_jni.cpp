// Bridge between WhisperCpp.kt and whisper.cpp. A context is only ever used by one thread at a time.
#include <jni.h>

#include "speech.h"

namespace {

std::vector<float> samples(JNIEnv *env, jfloatArray audio) {
    std::vector<float> out(env->GetArrayLength(audio));
    env->GetFloatArrayRegion(audio, 0, static_cast<jsize>(out.size()), out.data());
    return out;
}

// Kotlin converts text to bytes itself: JNI's own strings cannot hold every UTF-8 character.
std::string text(JNIEnv *env, jbyteArray bytes) {
    std::string out(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

whisper_context *context(jlong handle) { return reinterpret_cast<whisper_context *>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_io_github_livetranslate_WhisperCpp_open(JNIEnv *env, jobject, jbyteArray path) {
    return reinterpret_cast<jlong>(speech::open(text(env, path)));
}

JNIEXPORT void JNICALL Java_io_github_livetranslate_WhisperCpp_close(JNIEnv *, jobject, jlong handle) {
    whisper_free(context(handle));
}

// UTF-8 text, or null when whisper.cpp failed.
JNIEXPORT jbyteArray JNICALL Java_io_github_livetranslate_WhisperCpp_transcribe(
    JNIEnv *env, jobject, jlong handle, jfloatArray audio, jbyteArray language, jbyteArray before, jint beams,
    jint steps, jint threads) {
    std::string out;
    if (!speech::transcribe(context(handle), samples(env, audio), text(env, language), text(env, before), beams, steps,
                            threads, out)) {
        return nullptr;
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

// One probability per language, or null when whisper.cpp failed.
JNIEXPORT jfloatArray JNICALL Java_io_github_livetranslate_WhisperCpp_languages(
    JNIEnv *env, jobject, jlong handle, jfloatArray audio, jobjectArray candidates, jint steps, jint threads) {
    std::vector<std::string> codes;
    for (jsize i = 0; i < env->GetArrayLength(candidates); ++i) {
        codes.push_back(text(env, static_cast<jbyteArray>(env->GetObjectArrayElement(candidates, i))));
    }
    const std::vector<float> out = speech::languages(context(handle), samples(env, audio), codes, steps, threads);
    if (out.empty()) return nullptr;
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

}  // extern "C"
