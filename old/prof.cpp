#include "garasu_gradients.h"
#include <chrono>
#include <cstdio>
#include <random>
int main() {
    const int w = 1800, h = 3000; std::vector<uint8_t> px(4 * w * h); std::mt19937 r(1); std::normal_distribution<float> n(0, 1);
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) for (int c = 0; c < 4; c++) px[4 * (y * w + x) + c] = c == 3 ? 255 : (uint8_t)std::max(0.f, 30 + 10.f * c + 8.f * x / w + 12.f * y / h + n(r));
    garasu::GradientOptions o; o.threads = 1;
    for (int k = 0; k < 3; k++) { auto copy = px; auto t = std::chrono::steady_clock::now(); garasu::Gradients::run(copy.data(), 4 * w, w, h, o);
        printf("%.0f ms\n", std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count()); }
}
