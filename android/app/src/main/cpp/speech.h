// The two things the app asks of whisper.cpp. Shared with android/models/speech_test.cpp, so that what is
// measured is what runs on the phone.
#pragma once

#include <algorithm>
#include <cmath>
#include <string>
#include <vector>

#include "whisper.h"

namespace speech {

inline whisper_context *open(const std::string &path) {
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    return whisper_init_from_file_with_params(path.c_str(), params);
}

// Whisper listens to 30 s (1500 steps) whatever it is given. Fewer steps save most of the time.
inline whisper_full_params params(const char *language, int beams, int steps, int threads) {
    whisper_full_params p =
        whisper_full_default_params(beams > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = language;
    p.no_context = true;  // what was said before comes from the app, per speaker
    p.no_timestamps = true;
    p.single_segment = true;
    p.suppress_nst = true;
    p.audio_ctx = steps;
    p.beam_search.beam_size = beams;
    p.greedy.best_of = 1;
    p.print_progress = p.print_realtime = p.print_special = p.print_timestamps = false;
    return p;
}

// False when whisper.cpp failed.
inline bool transcribe(whisper_context *ctx, const std::vector<float> &pcm, const std::string &language,
                       const std::string &before, int beams, int steps, int threads, std::string &out) {
    whisper_full_params p = params(language.c_str(), beams, steps, threads);
    p.initial_prompt = before.empty() ? nullptr : before.c_str();
    if (whisper_full(ctx, p, pcm.data(), static_cast<int>(pcm.size())) != 0) return false;
    out.clear();
    for (int i = 0; i < whisper_full_n_segments(ctx); ++i) out += whisper_full_get_segment_text(ctx, i);
    return true;
}

// Probabilities of the given languages only, adding up to 1; empty when whisper.cpp failed.
inline std::vector<float> languages(whisper_context *ctx, const std::vector<float> &pcm,
                                    const std::vector<std::string> &candidates, int steps, int threads) {
    // whisper_lang_auto_detect() always listens to 30 s. Instead: let whisper_full() listen to [steps] and write
    // one word, then ask what the very first thing it would write is, which is the language.
    whisper_full_params p = params(candidates.front().c_str(), 1, steps, threads);
    p.max_tokens = 1;
    p.temperature_inc = 0;
    if (whisper_full(ctx, p, pcm.data(), static_cast<int>(pcm.size())) != 0) return {};
    const whisper_token start = whisper_token_sot(ctx);
    if (whisper_decode(ctx, &start, 1, 0, threads) != 0) return {};
    const float *logits = whisper_get_logits(ctx);

    std::vector<float> out;
    for (const std::string &c : candidates) out.push_back(logits[whisper_token_lang(ctx, whisper_lang_id(c.c_str()))]);
    const float top = *std::max_element(out.begin(), out.end());
    float sum = 0;
    for (float &x : out) sum += x = std::exp(x - top);
    for (float &x : out) x /= sum;
    return out;
}

}  // namespace speech
