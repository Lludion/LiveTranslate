// Runs the app's own speech code (app/src/main/cpp/speech.h) on a list of recordings, for compare.py:
//
//     speech_test <model> <fr|hu|which> <beams> <margin> < list
//
// Each input line is "file.f32<TAB>previous words". Prints one line per recording: the text, or for "which"
// the probability of French. <margin>: steps of 20 ms listened to after the speech; -1 = always 30 s.
#include <fstream>
#include <iostream>
#include <iterator>

#include "../app/src/main/cpp/speech.h"

int main(int argc, char **argv) {
    whisper_context *ctx = speech::open(argv[1]);
    if (argc < 5 || !ctx) return 1;
    const std::string language = argv[2];
    const int beams = std::stoi(argv[3]), margin = std::stoi(argv[4]);
    for (std::string line; std::getline(std::cin, line);) {
        const size_t tab = line.find('\t');
        std::ifstream in(line.substr(0, tab), std::ios::binary);
        const std::string bytes((std::istreambuf_iterator<char>(in)), {});
        const auto *data = reinterpret_cast<const float *>(bytes.data());
        const std::vector<float> pcm(data, data + bytes.size() / sizeof(float));
        const int steps = margin < 0 ? 0 : std::min(1500, static_cast<int>(pcm.size() / 320) + margin);
        std::string out;
        if (language == "which") {
            out = std::to_string(speech::languages(ctx, pcm, {"fr", "hu"}, steps, 4).at(0));
        } else if (!speech::transcribe(ctx, pcm, language, tab == std::string::npos ? "" : line.substr(tab + 1), beams,
                                       steps, 4, out)) {
            return 1;
        }
        std::replace(out.begin(), out.end(), '\n', ' ');
        std::cout << out << std::endl;
    }
    whisper_free(ctx);
}
