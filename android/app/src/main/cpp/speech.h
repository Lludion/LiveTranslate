// What the app asks of whisper.cpp. Shared with android/models/speech_test.cpp, so that what is
// measured is what runs on the phone.
#pragma once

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

// [steps]: how much to listen to, 20 ms each; 0 = always 30 s. False when whisper.cpp failed.
inline bool transcribe(whisper_context *ctx, const std::vector<float> &pcm, const std::string &language,
                       const std::string &before, int beams, int steps, int threads, std::string &out) {
    whisper_full_params p =
        whisper_full_default_params(beams > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = language.c_str();
    p.no_context = true;  // what was said before comes from the app, per speaker
    p.no_timestamps = true;
    p.single_segment = true;
    p.suppress_nst = true;
    p.audio_ctx = steps;
    p.beam_search.beam_size = beams;
    p.greedy.best_of = 1;
    p.print_progress = p.print_realtime = p.print_special = p.print_timestamps = false;
    p.initial_prompt = before.empty() ? nullptr : before.c_str();
    if (whisper_full(ctx, p, pcm.data(), static_cast<int>(pcm.size())) != 0) return false;
    out.clear();
    for (int i = 0; i < whisper_full_n_segments(ctx); ++i) out += whisper_full_get_segment_text(ctx, i);
    return true;
}

}  // namespace speech
