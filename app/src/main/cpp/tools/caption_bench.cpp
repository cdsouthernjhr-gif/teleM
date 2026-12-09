// Host-only harness: runs the app's caption core on a 16 kHz mono 16-bit WAV in fixed
// chunks and prints the text plus the real-time factor. Not part of the APK.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

#include "caption_core.h"

int main(int argc, char ** argv) {
    if (argc < 3) { fprintf(stderr, "usage: %s model.bin audio.wav [lang=auto] [translate=0] [chunk_s=8] [threads=4] [fast=1] [vad.bin]\n", argv[0]); return 1; }
    const char * lang = argc > 3 ? argv[3] : "auto";
    int translate = argc > 4 ? atoi(argv[4]) : 0;
    int chunk = (argc > 5 ? atoi(argv[5]) : 8) * 16000;
    int threads = argc > 6 ? atoi(argv[6]) : 4;
    int fast = argc > 7 ? atoi(argv[7]) : 1;
    FILE * f = fopen(argv[2], "rb");
    if (!f) return 2;
    fseek(f, 44, SEEK_SET);
    std::vector<float> pcm;
    short s;
    while (fread(&s, 2, 1, f) == 1) pcm.push_back(s / 32768.0f);
    fclose(f);
    cc_ctx * c = cc_init(argv[1], nullptr, argc > 8 ? argv[8] : nullptr);
    if (!c) { fprintf(stderr, "model load failed\n"); return 3; }
    double total = 0;
    for (size_t off = 0; off + 16000 <= pcm.size(); off += chunk) {
        int n = (int) std::min<size_t>(chunk, pcm.size() - off);
        auto t0 = std::chrono::steady_clock::now();
        int segs = cc_transcribe(c, pcm.data() + off, n, lang, translate, threads, fast);
        double dt = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
        total += dt;
        printf("[%5.1fs %.2fs %s]", off / 16000.0, dt, cc_lang(c));
        for (int i = 0; i < segs; i++) printf(" (%.2f)%s", cc_segment_no_speech(c, i), cc_segment_text(c, i));
        printf("\n");
    }
    printf("audio %.1fs, compute %.1fs, RTF %.2f\n", pcm.size() / 16000.0, total, total / (pcm.size() / 16000.0));
    cc_free(c);
    return 0;
}
