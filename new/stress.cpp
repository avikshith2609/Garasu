// Odd sizes, extreme pages, threads and the resting while scrolling, for the sanitizers; and that the threads don't change the result
#include "garasu_gradients.h"
#include <cstdio>
#include <cstdlib>
static std::atomic<int> starts{0};
int main() {
    int bad = 0, runs = 0; std::atomic<bool> gently{false};
    for (int w : {30, 32, 34, 62, 64, 66, 130, 258, 514, 1078}) for (int h : {32, 34, 36, 62, 66, 126, 130, 262, 1026}) for (int kind = 0; kind < 4; kind++) {
        const size_t stride = 4 * w + 12; std::vector<uint8_t> px(stride * h - 12), one, two; const size_t last = px.size();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) for (int c = 0; c < 4; c++) px[y * stride + 4 * x + c] = c == 3 ? 255 : kind == 0 ? rand() : kind == 1 ? 255 : kind == 2 ? ((x / 8 + y / 8) % 2 ? 255 : 0) : 5 + (x + 2 * y) / 40 + rand() % 2;
        for (int t : {1, 2, 4}) { two = px; garasu::GradientOptions o; o.threads = t; o.started = [] { starts++; }; gently = (runs % 7 == 0); o.gently = &gently; garasu::Gradients::run(two.data(), stride, w, h, o); if (t == 1) one = two; else if (one != two) bad++; runs++; if (two.size() != last) bad++; }
        if (kind == 1 && one != px) { bad++; printf("white changed at %d x %d\n", w, h); }
        for (int y = 0; y < h; y++) if (one[y * stride + 3] != 255) bad++;
    }
    printf("%d runs, %d bad, %d starts\n", runs, bad, starts.load()); return bad != 0;
}
