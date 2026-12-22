#include "garasu_gradients.h"
#include <cstdio>
#include <cstdlib>
int main(int n, char** a) { const int w = 1800, h = 3000; std::vector<uint8_t> px(4 * w * h), q; for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) for (int c = 0; c < 4; c++) px[4 * (y * w + x) + c] = 20 + x / 60 + y / 100 + rand() % 3;
    for (int model = 0; model < 2; model++) { printf(model ? " with model: " : "without: "); for (int k = 0; k < 4; k++) { q = px; garasu::GradientOptions o; o.threads = n > 1 ? atoi(a[1]) : 1; o.model = model; auto t = std::chrono::steady_clock::now(); garasu::Gradients::run(q.data(), 4 * w, w, h, o); printf("%.0f ", std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count()); } } puts("ms"); }
