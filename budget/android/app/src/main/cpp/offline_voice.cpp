#include <jni.h>
#include <whisper.h>
#include <algorithm>
#include <memory>
#include <string>
#include <vector>

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_budget_tracker_1app_OfflineExpenseNative_transcribe(
    JNIEnv *env, jobject, jstring model, jfloatArray audio, jint threads) {
    if (!model || !audio) return nullptr;
    const jsize count = env->GetArrayLength(audio);
    if (count < 3200 || count > 16000 * 12) return nullptr;
    try {
        const char *path = env->GetStringUTFChars(model, nullptr);
        if (!path) return nullptr;
        auto context_params = whisper_context_default_params();
        context_params.use_gpu = false;
        std::unique_ptr<whisper_context, decltype(&whisper_free)> context(
            whisper_init_from_file_with_params(path, context_params), &whisper_free);
        env->ReleaseStringUTFChars(model, path);
        if (!context || !whisper_is_multilingual(context.get())) return nullptr;
        std::vector<float> samples(count);
        env->GetFloatArrayRegion(audio, 0, count, samples.data());
        if (env->ExceptionCheck()) return nullptr;
        auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.language = "ar";
        params.translate = false;
        params.n_threads = std::clamp(static_cast<int>(threads), 1, 4);
        params.no_context = true;
        params.no_timestamps = true;
        params.print_progress = false;
        params.print_realtime = false;
        params.print_timestamps = false;
        params.print_special = false;
        params.suppress_blank = true;
        params.suppress_nst = true;
        params.temperature_inc = 0.0f;
        const int code = whisper_full(context.get(), params, samples.data(), count);
        std::fill(samples.begin(), samples.end(), 0.0f);
        if (code) return nullptr;
        std::string text;
        for (int i = 0; i < whisper_full_n_segments(context.get()); ++i) {
            if (const char *segment = whisper_full_get_segment_text(context.get(), i)) text += segment;
            if (text.size() > 2048) return nullptr;
        }
        if (text.empty()) return nullptr;
        auto data = env->NewByteArray(static_cast<jsize>(text.size()));
        if (data) env->SetByteArrayRegion(data, 0, static_cast<jsize>(text.size()),
            reinterpret_cast<const jbyte *>(text.data()));
        return data;
    } catch (...) {
        return nullptr;
    }
}
