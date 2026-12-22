// Garasu: evens out faint shading after a page was upscaled in 8-bit.
//
// Shading that changes by a few levels over a wide area comes out in blotches and tinted squares: the page's own JPEG
// or WebP blocks, which the upscaler partly keeps, and 8-bit rounding. That's far wider than what the upscaler sees at
// once, so it's done here, on the page shrunk to cells of 4 x 4 pixels:
//  1. a tiny network (tools/shade) says how far each cell is from what was drawn. It was trained on drawings and what
//     compression makes of them, and leaves lines and detail alone;
//  2. every cell then moves towards the mean of its surroundings, up to 60 pixels away, counting only those within a
//     level or so of it: what's left of the blotches goes, and edges stay, also right beside a bright drawing;
//  3. the change, not the cells, is spread smoothly over the page's pixels, so nothing gets less sharp; with a little
//     fine noise in dark parts, too fine to see, that keeps the result from falling into bands when it's rounded.
// One colour (between panels) and black stay as they are.
//
// Measured on 68 made-up and drawn scenes with a known original, 640 pixels square, served as JPEG or WebP and saved
// at quality 99, where the drawing itself is smooth: patterns left beside something bright 0.25 levels (0.44 with the
// step before this one, which had no network; 0.14 for the original saved the same way), in night scenes 0.19 (0.39;
// 0.14), in dark panels 0.22 (0.27; 0.18). It takes two thirds of that step's time on an ARM server core: 62 ms for
// 1800 x 3000 pixels in one thread, where that took 96. Of faint patterns that were drawn, 86% of the strength is left
// (90%).
#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <thread>
#include <vector>

#include "garasu_shade_weights.h"

namespace garasu {

struct GradientOptions {
    // How far a cell's surroundings can be from it and still count, in levels: brightness and colour
    float luma = 1.f;
    float chroma = 1.5f;
    float ditherLuma = 0.25f;   // the noise's strength (standard deviation, levels)
    float ditherChroma = 0.25f;
    bool model = true;          // (off to see what the network adds)
    int threads = 2;
    // Called first in each thread, this one too
    void (*started)() = nullptr;
    // While it's true, each thread rests three times as long as it worked, every few rows
    const std::atomic<bool>* gently = nullptr;
};

class Gradients {
public:
    // [px]: RGBA, changed in place. Pages are twice their originals, so both sides are even
    static void run(uint8_t* px, size_t stride, int w, int h, const GradientOptions& options) {
        if (w < 32 || h < 32 || w % 2 != 0 || h % 2 != 0) return;
        Gradients(px, stride, w, h, options).work();
    }

private:
    static constexpr int kOne = 32;                        // a level, in the whole numbers here
    static constexpr int kNoise = 64;                      // the noise repeats after twice as many pixels
    static constexpr int kGrid = 16;                       // the network takes sides of a multiple of this many cells
    static constexpr int kPasses = 4;                      // over 1, 2, 4 and 8 cells
    static constexpr int kReach = (1 << kPasses) - 1;
    static constexpr int kSeen = shade::kSeen;
    static constexpr int kWidth = shade::kWidth;
    static constexpr float kLimit = 8.f;                   // the most the network changes a cell, in levels

    typedef float Four __attribute__((vector_size(16), aligned(4)));

    struct Noise {
        std::vector<int16_t> luma;    // kNoise * 2 square, fixed point for a strength of 1
        std::vector<int16_t> first;   // kNoise square
        std::vector<int16_t> second;

        static const Noise& get() {
            static const Noise* noise = new Noise();
            return *noise;
        }

        Noise() {
            uint32_t seed = 0x9E3779B9u;
            luma = highPass(kNoise * 2, seed);
            first = highPass(kNoise, seed);
            second = highPass(kNoise, seed);
        }

        // White noise less its own 5 x 5 blur (wrapping around), so nothing coarse enough to see is left in it
        static std::vector<int16_t> highPass(int size, uint32_t& seed) {
            std::vector<float> white(static_cast<size_t>(size) * size);
            for (float& v : white) {
                float sum = 0.f;
                for (int i = 0; i < 4; i++) {
                    seed ^= seed << 13;
                    seed ^= seed >> 17;
                    seed ^= seed << 5;
                    sum += static_cast<float>(seed >> 8) / 16777216.f - 0.5f;
                }
                v = sum;
            }
            static const float kernel[5] = {1.f / 16, 4.f / 16, 6.f / 16, 4.f / 16, 1.f / 16};
            std::vector<float> high(white.size());
            double power = 0.0;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    float low = 0.f;
                    for (int j = -2; j <= 2; j++) {
                        for (int i = -2; i <= 2; i++) {
                            low += kernel[j + 2] * kernel[i + 2] *
                                   white[static_cast<size_t>((y + j + size) % size) * size + (x + i + size) % size];
                        }
                    }
                    const float v = white[static_cast<size_t>(y) * size + x] - low;
                    high[static_cast<size_t>(y) * size + x] = v;
                    power += static_cast<double>(v) * v;
                }
            }
            const float scale = static_cast<float>(kOne / std::sqrt(power / static_cast<double>(high.size())));
            std::vector<int16_t> out(high.size());
            for (size_t i = 0; i < high.size(); i++) out[i] = static_cast<int16_t>(std::lround(high[i] * scale));
            return out;
        }
    };

    // The threads of one page. each() gives them [block] rows at a time, and comes back when all [count] are done
    class Crew {
    public:
        explicit Crew(const GradientOptions& options) : options_(options) {
            for (int i = 1; i < options.threads; i++) threads_.emplace_back([this] { stay(); });
            if (options_.started) options_.started();
        }

        ~Crew() {
            {
                std::lock_guard<std::mutex> lock(mutex_);
                over_ = true;
            }
            wake_.notify_all();
            for (std::thread& t : threads_) t.join();
        }

        template <class Work>
        void each(int count, int block, const Work& work) {
            {
                std::lock_guard<std::mutex> lock(mutex_);
                next_.store(0, std::memory_order_relaxed);
                count_ = count;
                block_ = block;
                work_ = &work;
                call_ = [](const void* w, int from, int to) { (*static_cast<const Work*>(w))(from, to); };
                busy_ = static_cast<int>(threads_.size());
                round_++;
            }
            wake_.notify_all();
            take();
            std::unique_lock<std::mutex> lock(mutex_);
            done_.wait(lock, [this] { return busy_ == 0; });
        }

    private:
        const GradientOptions& options_;
        std::vector<std::thread> threads_;
        std::mutex mutex_;
        std::condition_variable wake_, done_;
        std::atomic<int> next_{0};
        int count_ = 0, block_ = 1, busy_ = 0;
        uint32_t round_ = 0;
        bool over_ = false;
        const void* work_ = nullptr;
        void (*call_)(const void*, int, int) = nullptr;

        void stay() {
            if (options_.started) options_.started();
            uint32_t seen = 0;
            for (;;) {
                {
                    std::unique_lock<std::mutex> lock(mutex_);
                    wake_.wait(lock, [&] { return over_ || round_ != seen; });
                    if (over_) return;
                    seen = round_;
                }
                take();
                std::lock_guard<std::mutex> lock(mutex_);
                if (--busy_ == 0) done_.notify_one();
            }
        }

        void take() {
            for (;;) {
                const int from = next_.fetch_add(block_, std::memory_order_relaxed);
                if (from >= count_) return;
                const auto begun = std::chrono::steady_clock::now();
                call_(work_, from, std::min(count_, from + block_));
                if (options_.gently && options_.gently->load(std::memory_order_relaxed)) {
                    std::this_thread::sleep_for(3 * (std::chrono::steady_clock::now() - begun));
                }
            }
        }
    };

    using Plane = std::vector<int16_t>;

    uint8_t* px_;
    size_t stride_;
    int w_, h_;                   // the page, in pixels
    int cw_, ch_;                 // in cells; the last ones can be half outside it
    int gw_, gh_;                 // the cells with those added for the network, the last ones again
    int16_t near_, nearColour_;
    const GradientOptions& o_;
    const Noise& noise_;
    std::vector<float> cells_;    // gh_ x gw_: brightness, two colour values, how uneven the cell is; in levels
    std::vector<float> near4_, near16_;  // the first three's means over 4 x 4 and 16 x 16 cells
    Plane first_[3], in_[3], out_[3];    // the cells in whole numbers, with kReach rows of margin above and below
    std::vector<uint8_t> busy_;

    Gradients(uint8_t* px, size_t stride, int w, int h, const GradientOptions& o)
        : px_(px), stride_(stride), w_(w), h_(h), cw_((w + 3) / 4), ch_((h + 3) / 4),
          gw_((cw_ + kGrid - 1) / kGrid * kGrid), gh_((ch_ + kGrid - 1) / kGrid * kGrid),
          near_(static_cast<int16_t>(std::lround(o.luma * kOne))),
          nearColour_(static_cast<int16_t>(std::lround(o.chroma * kOne))), o_(o), noise_(Noise::get()) {}

    size_t row(int y) const { return static_cast<size_t>(y + kReach) * cw_; }

    void work() {
        cells_.resize(static_cast<size_t>(gw_) * gh_ * 4);
        const size_t size = static_cast<size_t>(cw_) * (ch_ + 2 * kReach);
        for (int c = 0; c < 3; c++) {
            first_[c].resize(size);
            in_[c].resize(size);
            out_[c].resize(size);
        }
        busy_.resize(static_cast<size_t>(cw_) * ch_);
        Crew crew(o_);
        crew.each(gh_, 32, [this](int from, int to) { sum(std::min(from, ch_), std::min(to, ch_)); });
        for (int y = ch_; y < gh_; y++) {
            std::memcpy(cell(y), cell(ch_ - 1), sizeof(float) * 4 * gw_);
        }
        for (Plane& p : first_) margins(p);
        near4_.resize(static_cast<size_t>(gw_ / 4) * (gh_ / 4) * 4);
        near16_.resize(static_cast<size_t>(gw_ / 16) * (gh_ / 16) * 4);
        crew.each(gh_ / 16, 2, [this](int from, int to) { means(from, to); });
        crew.each((ch_ + 1) / 2, 16, [this](int from, int to) { change(from, to); });
        for (int pass = 0; pass < kPasses; pass++) {
            for (Plane& p : in_) margins(p);
            crew.each(ch_, 32, [this, pass](int from, int to) { smooth(1 << pass, from, to); });
            for (int c = 0; c < 3; c++) in_[c].swap(out_[c]);
        }
        for (Plane& p : in_) edges(p);
        for (Plane& p : first_) edges(p);
        crew.each(ch_, 16, [this](int from, int to) { write(from, to); });
    }

    float* cell(int y) { return cells_.data() + static_cast<size_t>(y) * gw_ * 4; }

    // The rows beyond the page: those inside, mirrored
    void margins(Plane& p) const {
        const int period = std::max(1, 2 * (ch_ - 1));
        for (int i = 1; i <= kReach; i++) {
            const int above = i % period;
            const int below = std::abs(ch_ - 1 + i) % period;
            std::copy_n(p.begin() + row(above < ch_ ? above : period - above), cw_, p.begin() + row(-i));
            std::copy_n(p.begin() + row(below < ch_ ? below : period - below), cw_, p.begin() + row(ch_ - 1 + i));
        }
    }

    // Or the outermost again, for spreading the change
    void edges(Plane& p) const {
        std::copy_n(p.begin() + row(0), cw_, p.begin() + row(-1));
        std::copy_n(p.begin() + row(ch_ - 1), cw_, p.begin() + row(ch_));
    }

    // ---- 1. The page as cells --------------------------------------------------------------------------------------

    // Row y at half size: brightness (R + 2G + B) / 4, and colour (R - B) / 2 and (2G - R - B) / 4, of 2 x 2 pixels
    void half(int y, int16_t* __restrict p0, int16_t* __restrict p1, int16_t* __restrict p2) const {
        const uint8_t* __restrict a = px_ + static_cast<size_t>(2 * y) * stride_;
        const uint8_t* __restrict b = a + stride_;
        for (int x = 0; x < w_ / 2; x++) {
            const int r = a[8 * x] + a[8 * x + 4] + b[8 * x] + b[8 * x + 4];
            const int g = a[8 * x + 1] + a[8 * x + 5] + b[8 * x + 1] + b[8 * x + 5];
            const int l = a[8 * x + 2] + a[8 * x + 6] + b[8 * x + 2] + b[8 * x + 6];
            p0[x] = static_cast<int16_t>((r + 2 * g + l) * (kOne / 16));
            p1[x] = static_cast<int16_t>((r - l) * (kOne / 8));
            p2[x] = static_cast<int16_t>((2 * g - r - l) * (kOne / 16));
        }
        if (w_ % 4 != 0) {
            p0[w_ / 2] = p0[w_ / 2 - 1];
            p1[w_ / 2] = p1[w_ / 2 - 1];
            p2[w_ / 2] = p2[w_ / 2 - 1];
        }
    }

    void sum(int from, int to) {
        std::vector<int16_t> upper[3], lower[3];
        for (int c = 0; c < 3; c++) {
            upper[c].resize(2 * static_cast<size_t>(cw_));
            lower[c].resize(2 * static_cast<size_t>(cw_));
        }
        std::vector<int16_t> uneven(cw_);
        for (int y = from; y < to; y++) {
            half(2 * y, upper[0].data(), upper[1].data(), upper[2].data());
            if (4 * y + 2 < h_) {
                half(2 * y + 1, lower[0].data(), lower[1].data(), lower[2].data());
            } else {
                for (int c = 0; c < 3; c++) lower[c] = upper[c];
            }
            float* out = cell(y);
            for (int c = 0; c < 3; c++) {
                const int16_t* __restrict a = upper[c].data();
                const int16_t* __restrict b = lower[c].data();
                int16_t* __restrict p = first_[c].data() + row(y);
                for (int x = 0; x < cw_; x++) {
                    const int all = a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1];
                    p[x] = static_cast<int16_t>((all + 2) >> 2);
                    out[4 * x + c] = static_cast<float>(all) * (1.f / (4 * kOne));
                }
            }
            const int16_t* __restrict a = upper[0].data();
            const int16_t* __restrict b = lower[0].data();
            int16_t* __restrict u = uneven.data();
            for (int x = 0; x < cw_; x++) {
                const int16_t high = std::max(std::max(a[2 * x], a[2 * x + 1]), std::max(b[2 * x], b[2 * x + 1]));
                const int16_t low = std::min(std::min(a[2 * x], a[2 * x + 1]), std::min(b[2 * x], b[2 * x + 1]));
                u[x] = static_cast<int16_t>(high - low);
            }
            for (int x = 0; x < cw_; x++) out[4 * x + 3] = static_cast<float>(u[x]) * (1.f / kOne);
            for (int x = cw_; x < gw_; x++) std::memcpy(out + 4 * x, out + 4 * (cw_ - 1), 4 * sizeof(float));
        }
    }

    static Four load(const float* p) {
        Four v;
        std::memcpy(&v, p, sizeof(v));
        return v;
    }

    static void store(float* p, Four v) { std::memcpy(p, &v, sizeof(v)); }

    // Rows of 16 x 16 cells
    void means(int from, int to) {
        const int w4 = gw_ / 4;
        const int w16 = gw_ / 16;
        for (int y = 4 * from; y < 4 * to; y++) {
            for (int x = 0; x < w4; x++) {
                Four total = {0.f, 0.f, 0.f, 0.f};
                for (int j = 0; j < 4; j++) {
                    const float* c = cell(4 * y + j) + 16 * x;
                    total += load(c) + load(c + 4) + load(c + 8) + load(c + 12);
                }
                store(near4_.data() + (static_cast<size_t>(y) * w4 + x) * 4, total * (1.f / 16));
            }
        }
        for (int y = from; y < to; y++) {
            for (int x = 0; x < w16; x++) {
                Four total = {0.f, 0.f, 0.f, 0.f};
                for (int k = 0; k < 16; k++) {
                    total += load(near4_.data() + (static_cast<size_t>(4 * y + k / 4) * w4 + 4 * x + k % 4) * 4);
                }
                store(near16_.data() + (static_cast<size_t>(y) * w16 + x) * 4, total * (1.f / 16));
            }
        }
    }

    // ---- 2. The network --------------------------------------------------------------------------------------------
    // (Shade in tools/shade/shade_net.py, with one width: 1 x 1, 3 x 3 and 1 x 1 layers over 2 x 2 cells)

    static Four soft(Four v) {
        typedef int32_t Bits __attribute__((vector_size(16)));
        const Four size = reinterpret_cast<Four>(reinterpret_cast<Bits>(v) & 0x7FFFFFFF);
        return v / (1.f + size);
    }

    // Row y of [by] x [by] means, at the size of the cells and halfway between their middles
    void spread(const std::vector<float>& small, int by, int y, std::vector<float>& line) const {
        const int w = gw_ / by;
        const int h = gh_ / by;
        const float at = std::max(0.f, (static_cast<float>(y) + 0.5f) / static_cast<float>(by) - 0.5f);
        const int up = std::min(h - 1, static_cast<int>(at));
        const int down = std::min(h - 1, up + 1);
        const float part = at - static_cast<float>(up);
        const float* a = small.data() + static_cast<size_t>(up) * w * 4;
        const float* b = small.data() + static_cast<size_t>(down) * w * 4;
        Four left = load(a) + (load(b) - load(a)) * part;
        float* out = line.data();
        for (int i = 0; i < by / 2; i++, out += 4) store(out, left);
        for (int x = 0; x < w; x++) {
            const int next = 4 * std::min(w - 1, x + 1);
            const Four right = load(a + next) + (load(b + next) - load(a + next)) * part;
            const Four step = (right - left) * (1.f / static_cast<float>(by));
            Four v = left + step * 0.5f;
            const int count = x < w - 1 ? by : by / 2;
            for (int i = 0; i < count; i++, out += 4, v += step) store(out, v);
            left = right;
        }
    }

    // What the first layer gets of rows 2y and 2y + 1. For each of the 2 x 2 cells: how it differs from its
    // surroundings (4 x 4 cells: a level counts), how uneven it is, how it differs from wider ones (16 x 16: ten do),
    // and in the last places the means of the colours
    void see(int y, std::vector<float>& near, std::vector<float>& wide, float* seen) {
        for (int j = 0; j < 2; j++) {
            spread(near4_, 4, 2 * y + j, near);
            spread(near16_, 16, 2 * y + j, wide);
            const float* c = cell(2 * y + j);
            const Four uneven = {0.f, 0.f, 0.f, 0.5f};
            const Four colours = {1.f, 1.f, 1.f, 0.f};
            for (int x = 0; x < gw_; x++) {
                const Four v = load(c + 4 * x);
                float* s = seen + static_cast<size_t>(x / 2) * kSeen + 8 * (2 * j + x % 2);
                store(s, soft((v - load(near.data() + 4 * x)) * colours + v * uneven));
                store(s + 4, soft((v - load(wide.data() + 4 * x)) * (colours * 0.125f)));
            }
        }
        const float* a = cell(2 * y);
        const float* b = cell(2 * y + 1);
        for (int x = 0; x < gw_ / 2; x++) {
            float* s = seen + static_cast<size_t>(x) * kSeen;
            for (int c = 0; c < 3; c++) {
                s[8 * c + 7] = (a[8 * x + c] + a[8 * x + c + 4] + b[8 * x + c] + b[8 * x + c + 4]) * (0.25f / 128.f);
            }
            s[31] = 0.f;
        }
    }

    // [N] pixels next to each other of a layer: [Rows] rows of three pixels each, or one of one. [weights]: for each 8
    // outputs, 8 for each value it takes
    template <int N, int Rows>
    static void some(const float* const* from, int in, int groups, const float* weights, const float* bias, float* to,
                     bool positive) {
        const int across = Rows == 1 ? 1 : 3;
        const int values = across * in;
        for (int g = 0; g < groups; g++) {
            Four sum[N][2];
            for (int p = 0; p < N; p++) {
                sum[p][0] = load(bias + 8 * g);
                sum[p][1] = load(bias + 8 * g + 4);
            }
            const float* w = weights + static_cast<size_t>(g) * 8 * Rows * values;
            for (int r = 0; r < Rows; r++) {
                const float* v = from[r];
                for (int i = 0; i < values; i++, w += 8) {
                    const Four w0 = load(w);
                    const Four w1 = load(w + 4);
                    for (int p = 0; p < N; p++) {
                        sum[p][0] += w0 * v[p * in + i];
                        sum[p][1] += w1 * v[p * in + i];
                    }
                }
            }
            for (int p = 0; p < N; p++) {
                float out[8];
                store(out, sum[p][0]);
                store(out + 4, sum[p][1]);
                float* t = to + static_cast<size_t>(p) * groups * 8 + 8 * g;
                for (int o = 0; o < 8; o++) t[o] = positive ? std::max(out[o], 0.f) : out[o];
            }
        }
    }

    template <int Rows>
    static void layer(const float* const* rows, int in, int groups, const float* weights, const float* bias, float* to,
                      bool positive, int w) {
        const float* from[3] = {};
        int x = 0;
        for (; x + 4 <= w; x += 4) {
            for (int r = 0; r < Rows; r++) from[r] = rows[r] + static_cast<ptrdiff_t>(x) * in;
            some<4, Rows>(from, in, groups, weights, bias, to + static_cast<size_t>(x) * groups * 8, positive);
        }
        for (; x < w; x++) {
            for (int r = 0; r < Rows; r++) from[r] = rows[r] + static_cast<ptrdiff_t>(x) * in;
            some<1, Rows>(from, in, groups, weights, bias, to + static_cast<size_t>(x) * groups * 8, positive);
        }
    }

    // Rows of 2 x 2 cells: [in_] gets the cells with the network's change
    void change(int from, int to) {
        if (!o_.model) {
            for (int y = 2 * from; y < std::min(ch_, 2 * to); y++) settle(y, nullptr);
            return;
        }
        const int w = gw_ / 2;
        std::vector<float> near(4 * static_cast<size_t>(gw_)), wide(near.size());
        std::vector<float> seen(static_cast<size_t>(w) * kSeen);
        // The first layer's output for three rows, one pixel more at each side
        const size_t length = static_cast<size_t>(w + 2) * kWidth;
        std::vector<float> ring(3 * length), middle(static_cast<size_t>(w) * kWidth), last(static_cast<size_t>(w) * 16);
        std::vector<float> given(6 * static_cast<size_t>(gw_));
        const auto enter = [&](int y) {
            float* out = ring.data() + static_cast<size_t>((y + 3) % 3) * length;
            see(std::min(gh_ / 2 - 1, std::max(0, y)), near, wide, seen.data());
            const float* rows[1] = {seen.data()};
            layer<1>(rows, kSeen, kWidth / 8, shade::kEnter, shade::kEnterBias, out + kWidth, true, w);
            std::copy_n(out + kWidth, kWidth, out);
            std::copy_n(out + static_cast<size_t>(w) * kWidth, kWidth, out + static_cast<size_t>(w + 1) * kWidth);
        };
        enter(from - 1);
        enter(from);
        for (int y = from; y < to; y++) {
            enter(y + 1);
            const float* rows[3];
            for (int r = 0; r < 3; r++) rows[r] = ring.data() + static_cast<size_t>((y + 2 + r) % 3) * length;
            layer<3>(rows, kWidth, kWidth / 8, shade::kFirst, shade::kFirstBias, middle.data(), true, w);
            const float* one[1] = {middle.data()};
            layer<1>(one, kWidth, 2, shade::kLeave, shade::kLeaveBias, last.data(), false, w);
            for (int j = 0; j < 2 && 2 * y + j < ch_; j++) {
                float* g = given.data();
                for (int x = 0; x < w; x++) {
                    const float* o = last.data() + 16 * static_cast<size_t>(x) + 2 * j;
                    for (int c = 0; c < 3; c++) {
                        g[6 * x + c] = o[4 * c];
                        g[6 * x + 3 + c] = o[4 * c + 1];
                    }
                }
                settle(2 * y + j, g);
            }
        }
    }

    // Row y with the change [given] in levels. Where all is one colour around a cell (between panels), it stays as it
    // is; and where nothing around is nearly like it, but not the same, it isn't shading, and gets no noise
    void settle(int y, const float* given) {
        const size_t at = row(y);
        uint8_t* busy = busy_.data() + static_cast<size_t>(y) * cw_;
        std::vector<int16_t> some(cw_), any(cw_);
        for (int pass = 0; pass < kPasses; pass++) {
            const int d = 1 << pass;
            for (int k = 0; k < 4; k++) {
                static const int dy[4] = {-1, 1, 0, 0};
                static const int dx[4] = {0, 0, -1, 1};
                const ptrdiff_t offset = static_cast<ptrdiff_t>(dy[k]) * d * cw_ + dx[k] * d;
                const int left = std::max(0, -dx[k] * d);
                const int right = cw_ - std::max(0, dx[k] * d);
                const int16_t* __restrict a = first_[0].data() + at;
                const int16_t* __restrict b = first_[1].data() + at;
                const int16_t* __restrict c = first_[2].data() + at;
                int16_t* __restrict s = some.data();
                int16_t* __restrict n = any.data();
                for (int x = left; x < right; x++) {
                    const int16_t da = static_cast<int16_t>(std::abs(a[x + offset] - a[x]));
                    const int16_t db = static_cast<int16_t>(std::abs(b[x + offset] - b[x]));
                    const int16_t dc = static_cast<int16_t>(std::abs(c[x + offset] - c[x]));
                    const int16_t most = std::max(db, dc);
                    n[x] = static_cast<int16_t>(n[x] | da | most);
                    s[x] = static_cast<int16_t>(
                        s[x] | ((da <= near_ ? -1 : 0) & (most <= nearColour_ ? -1 : 0) & (da | most)));
                }
            }
        }
        for (int x = 0; x < cw_; x++) busy[x] = some[x] != 0 ? 1 : 0;
        // (how much of the change a cell takes: below one level less and less, so black stays black)
        const int16_t* __restrict light = first_[0].data() + at;
        int16_t* __restrict share = any.data();
        for (int x = 0; x < cw_; x++) {
            share[x] = static_cast<int16_t>(any[x] != 0 ? std::min<int>(kOne, light[x]) : 0);
        }
        for (int c = 0; c < 3; c++) {
            const int16_t* __restrict p = first_[c].data() + at;
            int16_t* __restrict q = in_[c].data() + at;
            if (!given) {
                std::copy_n(p, cw_, q);
                continue;
            }
            for (int x = 0; x < cw_; x++) {
                const float v = std::min(kLimit, std::max(-kLimit, given[3 * x + c])) * share[x];
                const int d = static_cast<int>(v + (v < 0.f ? -0.5f : 0.5f));
                q[x] = static_cast<int16_t>(p[x] + d);
            }
        }
    }

    // ---- 3. Smoothing ----------------------------------------------------------------------------------------------

    // One pass, from [in_] to [out_]: the 8 neighbours [d] cells away, weighing 2 for those beside and above, 1 for the
    // corners and 4 for the cell itself, which also stands in for any that's too far off
    void smooth(int d, int from, int to) {
        std::vector<int16_t> sum[3];
        for (auto& s : sum) s.resize(cw_);
        for (int y = from; y < to; y++) {
            const size_t at = row(y);
            for (auto& s : sum) std::fill(s.begin(), s.end(), 0);
            for (int k = 0; k < 8; k++) {
                static const int dy[8] = {-1, 1, 0, 0, -1, -1, 1, 1};
                static const int dx[8] = {0, 0, -1, 1, -1, 1, -1, 1};
                neighbours(at, dy[k] * d, dx[k] * d, k < 4 ? 2 : 1, sum);
            }
            for (int c = 0; c < 3; c++) {
                const int16_t* __restrict p = in_[c].data() + at;
                const int16_t* __restrict s = sum[c].data();
                int16_t* __restrict q = out_[c].data() + at;
                for (int x = 0; x < cw_; x++) q[x] = static_cast<int16_t>(p[x] + ((s[x] + 8) >> 4));
            }
        }
    }

    // One neighbour, at (dx, dy), of each cell in the row at [at], added to [sum] where it's near enough
    void neighbours(size_t at, int dy, int dx, int weight, std::vector<int16_t>* sum) const {
        const Row r = {in_[0].data() + at, in_[1].data() + at, in_[2].data() + at, sum[0].data(), sum[1].data(),
                       sum[2].data(),      near_,              nearColour_};
        const ptrdiff_t down = static_cast<ptrdiff_t>(dy) * cw_;
        // (columns past the edges are mirrored: the few at each side on their own, the rest in one simple loop)
        const int left = std::max(0, -dx);
        const int right = cw_ - std::max(0, dx);
        for (int x = 0; x < left; x++) add(r, x, x + 1, down - (x + dx) - x, weight);
        add(r, left, right, down + dx, weight);
        for (int x = right; x < cw_; x++) add(r, x, x + 1, down + 2 * (cw_ - 1) - (x + dx) - x, weight);
    }

    struct Row {
        const int16_t *y, *u, *v;
        int16_t *sumY, *sumU, *sumV;
        int16_t near, nearColour;
    };

    // (written so the compiler does 8 values at a time: no branches, and pointers that don't overlap)
    static void add(const Row& row, int from, int to, ptrdiff_t offset, int weight) {
        const int16_t* __restrict y = row.y;
        const int16_t* __restrict u = row.u;
        const int16_t* __restrict v = row.v;
        const int16_t* __restrict yn = row.y + offset;
        const int16_t* __restrict un = row.u + offset;
        const int16_t* __restrict vn = row.v + offset;
        const int16_t limit = row.near;
        const int16_t limitColour = row.nearColour;
        int16_t* __restrict sy = row.sumY;
        int16_t* __restrict su = row.sumU;
        int16_t* __restrict sv = row.sumV;
        for (int x = from; x < to; x++) {
            const int16_t a = static_cast<int16_t>(yn[x] - y[x]);
            const int16_t b = static_cast<int16_t>(un[x] - u[x]);
            const int16_t c = static_cast<int16_t>(vn[x] - v[x]);
            const int16_t aa = std::max(a, static_cast<int16_t>(-a));
            const int16_t bb = std::max(b, static_cast<int16_t>(-b));
            const int16_t cc = std::max(c, static_cast<int16_t>(-c));
            const int16_t bc = std::max(bb, cc);
            const int16_t near = static_cast<int16_t>((aa <= limit ? -1 : 0) & (bc <= limitColour ? -1 : 0));
            sy[x] = static_cast<int16_t>(sy[x] + static_cast<int16_t>(a & near) * weight);
            su[x] = static_cast<int16_t>(su[x] + static_cast<int16_t>(b & near) * weight);
            sv[x] = static_cast<int16_t>(sv[x] + static_cast<int16_t>(c & near) * weight);
        }
    }

    // ---- 4. Back to the page ---------------------------------------------------------------------------------------

    // Rows of cells: the change, spread over the page's pixels (between the cells' middles), with the noise
    void write(int from, int to) {
        const int half = w_ / 2;
        std::vector<int16_t> column(static_cast<size_t>(cw_) + 2), amount(2 * static_cast<size_t>(cw_)), across[3];
        for (auto& a : across) a.resize(4 * static_cast<size_t>(cw_));
        const int strength = static_cast<int>(std::lround(o_.ditherLuma * 64));
        const int strengthColour = static_cast<int>(std::lround(o_.ditherChroma * 64));
        for (int y = from; y < to; y++) {
            // How much noise each cell takes, 0 to 64: all of it in dark parts, none in bright ones, in black (which
            // it could only make lighter) or where nothing around is shading
            const int16_t* light = in_[0].data() + row(y);
            const uint8_t* busy = busy_.data() + static_cast<size_t>(y) * cw_;
            for (int x = 0; x < cw_; x++) {
                const int dark = std::min((112 * kOne - light[x]) / kOne, 2 * (light[x] - kOne / 4));
                const int all = std::min(64, std::max(0, dark));
                amount[2 * x] = amount[2 * x + 1] = static_cast<int16_t>(busy[x] != 0 ? all : 0);
            }
            for (int k = 0; k < 4 && 4 * y + k < h_; k++) {
                // (the pixel rows are 3/8 and 1/8 of a cell above its middle, then 1/8 and 3/8 below)
                static const int far[4] = {3, 1, 1, 3};
                const int f = far[k];
                const ptrdiff_t other = k < 2 ? -cw_ : cw_;
                for (int c = 0; c < 3; c++) {
                    const int16_t* __restrict a = in_[c].data() + row(y);
                    const int16_t* __restrict b = first_[c].data() + row(y);
                    int16_t* __restrict t = column.data() + 1;
                    int16_t* __restrict d = across[c].data();
                    for (int x = 0; x < cw_; x++) {
                        t[x] = static_cast<int16_t>(((8 - f) * (a[x] - b[x]) + f * (a[x + other] - b[x + other]) + 1)
                                                    >> 1);
                    }
                    // (past the edges: the cell there again; four times as fine as the rest here)
                    t[-1] = t[0];
                    t[cw_] = t[cw_ - 1];
                    for (int x = 0; x < cw_; x++) {
                        d[4 * x] = static_cast<int16_t>((5 * t[x] + 3 * t[x - 1] + 16) >> 5);
                        d[4 * x + 1] = static_cast<int16_t>((7 * t[x] + t[x - 1] + 16) >> 5);
                        d[4 * x + 2] = static_cast<int16_t>((7 * t[x] + t[x + 1] + 16) >> 5);
                        d[4 * x + 3] = static_cast<int16_t>((5 * t[x] + 3 * t[x + 1] + 16) >> 5);
                    }
                }
                const int line = 4 * y + k;
                uint8_t* px = px_ + static_cast<size_t>(line) * stride_;
                const int16_t* n0 = noise_.luma.data() + static_cast<size_t>(line % (2 * kNoise)) * 2 * kNoise;
                const int16_t* n1 = noise_.first.data() + static_cast<size_t>(line / 2 % kNoise) * kNoise;
                const int16_t* n2 = noise_.second.data() + static_cast<size_t>(line / 2 % kNoise) * kNoise;
                for (int x = 0; x < half; x += kNoise) {
                    finish(px + 8 * static_cast<size_t>(x), across[0].data() + 2 * x, across[1].data() + 2 * x,
                           across[2].data() + 2 * x, amount.data() + x, n0, n1, n2, strength, strengthColour,
                           std::min(kNoise, half - x));
                }
            }
        }
    }

    // [count] pairs of pixels: the change in brightness and colour with the noise, back to RGB, added on and rounded
    static void finish(uint8_t* __restrict px, const int16_t* __restrict dy, const int16_t* __restrict du,
                       const int16_t* __restrict dv, const int16_t* __restrict amount, const int16_t* __restrict n0,
                       const int16_t* __restrict n1, const int16_t* __restrict n2, int strength, int strengthColour,
                       int count) {
        // (each loop simple enough for the compiler to do several pixels at a time)
        int16_t noise[3][2 * kNoise];
        for (int x = 0; x < count; x++) {
            const int by = amount[x];
            const int a = by * strength;
            const int b = by * strengthColour;
            noise[0][2 * x] = static_cast<int16_t>((n0[2 * x] * a + 2048) >> 12);
            noise[0][2 * x + 1] = static_cast<int16_t>((n0[2 * x + 1] * a + 2048) >> 12);
            noise[1][2 * x] = noise[1][2 * x + 1] = static_cast<int16_t>((n1[x] * b + 2048) >> 12);
            noise[2][2 * x] = noise[2][2 * x + 1] = static_cast<int16_t>((n2[x] * b + 2048) >> 12);
        }
        int16_t red[2 * kNoise], green[2 * kNoise], blue[2 * kNoise];
        for (int x = 0; x < 2 * count; x++) {
            const int16_t y = static_cast<int16_t>(dy[x] + noise[0][x] + kOne / 2);
            const int16_t u = static_cast<int16_t>(du[x] + noise[1][x]);
            const int16_t v = static_cast<int16_t>(dv[x] + noise[2][x]);
            red[x] = static_cast<int16_t>(y - v + u);
            green[x] = static_cast<int16_t>(y + v);
            blue[x] = static_cast<int16_t>(y - v - u);
        }
        for (int x = 0; x < 2 * count; x++) {
            const int16_t r = static_cast<int16_t>((px[4 * x] * kOne + red[x]) >> 5);
            const int16_t g = static_cast<int16_t>((px[4 * x + 1] * kOne + green[x]) >> 5);
            const int16_t b = static_cast<int16_t>((px[4 * x + 2] * kOne + blue[x]) >> 5);
            px[4 * x] = static_cast<uint8_t>(std::min<int16_t>(255, std::max<int16_t>(0, r)));
            px[4 * x + 1] = static_cast<uint8_t>(std::min<int16_t>(255, std::max<int16_t>(0, g)));
            px[4 * x + 2] = static_cast<uint8_t>(std::min<int16_t>(255, std::max<int16_t>(0, b)));
            px[4 * x + 3] = 255;
        }
    }
};

}  // namespace garasu
