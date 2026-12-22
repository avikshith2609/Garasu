// Garasu: evens out faint shading (dark gradients, fades to black, night skies) in an upscaled page.
//
// Shading that changes by a few levels over a wide area shows its rounding: bands, and patches with a tint of their
// own. Here every pixel moves towards the mean of its surroundings, as far as 31 source pixels away, counting only
// those within a level or so of it, so lines, edges and anything that stands out stay as they are, also right beside a
// bright drawing. The result keeps fractions of a level, and dark parts are dithered (noise of a quarter of a level,
// too fine to see) so the fractions survive rounding and the JPEG. One flat colour stays exactly that.
//
// Measured on made-up dark panels with a known clean original, saved at quality 99: patterns left in flat parts 0.54
// levels where they were 0.61, beside something bright 0.61 where they were 0.72. Counting neighbours from further off
// (2 levels and up) is worse again: soft streaks and smoke that belong to the drawing go too.
#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <thread>
#include <vector>

namespace garasu {

struct GradientOptions {
    float luma = 1.f;           // how far from a pixel's brightness its neighbours may be, in levels
    float chroma = 1.5f;        // and from its colour (each of the two values it's made of)
    float ditherLuma = 0.25f;   // the noise's strength (standard deviation, levels)
    float ditherChroma = 0.25f;
    int threads = 2;
    // Called at the start of each thread, the caller's too (to give it a low priority, say)
    void (*started)() = nullptr;
    // While this is true, a thread rests three times as long as each part took: the reader is scrolling, and what's
    // on screen comes first
    const std::atomic<bool>* gently = nullptr;
};

class Gradients {
public:
    static constexpr int kSteps = 5;                      // distances 1, 2, 4, 8, 16
    // Half-size rows needed around a part: what the distances add up to, and the row beside it that write() reads
    static constexpr int kReach = 1 << kSteps;
    static constexpr int kOne = 32;                       // a level, in the planes' fixed point
    static constexpr int kBand = 128;                     // half-size rows done at a time
    static constexpr int kNoise = 64;

    // The [width] x [height] RGBA page at [px], in place
    static void run(uint8_t* px, size_t stride, int width, int height, const GradientOptions& options) {
        const int w = width / 2;
        const int h = height / 2;
        if (w < 2 * kReach || h < 2) return;
        const Noise& noise = Noise::get();
        const int chunks = std::max(1, std::min(options.threads, h / (2 * kBand)));
        // Each thread takes a stretch of the page. The rows just outside it are its neighbours' to change, so they're
        // read before anyone starts
        std::vector<Gradients> parts;
        parts.reserve(chunks);
        for (int i = 0; i < chunks; i++) {
            parts.push_back(Gradients(px, stride, w, h, static_cast<int>(static_cast<int64_t>(h) * i / chunks),
                                      static_cast<int>(static_cast<int64_t>(h) * (i + 1) / chunks), options, noise));
        }
        std::vector<std::thread> threads;
        for (int i = 1; i < chunks; i++) {
            threads.emplace_back([&parts, &options, i] {
                if (options.started) options.started();
                parts[i].work();
            });
        }
        if (options.started) options.started();
        parts[0].work();
        for (std::thread& t : threads) t.join();
    }

private:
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

    using Plane = std::vector<int16_t>;

    uint8_t* px_;
    size_t stride_;
    int w_, h_, from_, to_;
    int16_t near_, nearColour_;
    GradientOptions o_;
    const Noise* noise_;
    Plane above_[3], below_[3];   // the kReach rows before from_ and after to_ (as far as the page goes)
    Plane first_[3], in_[3], out_[3], busy_;
    std::vector<int16_t> column_, row_[3];

    Gradients(uint8_t* px, size_t stride, int w, int h, int from, int to, const GradientOptions& o, const Noise& noise)
        : px_(px), stride_(stride), w_(w), h_(h), from_(from), to_(to),
          near_(static_cast<int16_t>(std::lround(o.luma * kOne))),
          nearColour_(static_cast<int16_t>(std::lround(o.chroma * kOne))), o_(o), noise_(&noise) {
        for (int c = 0; c < 3; c++) {
            above_[c].resize(static_cast<size_t>(kReach) * w);
            below_[c].resize(static_cast<size_t>(kReach) * w);
        }
        for (int i = 0; i < kReach; i++) {
            half(mirror(from - kReach + i), above_, i);
            half(mirror(to + i), below_, i);
        }
    }

    int mirror(int y) const {
        if (h_ == 1) return 0;
        const int period = 2 * (h_ - 1);
        y = std::abs(y) % period;
        return y < h_ ? y : period - y;
    }

    // Row y at half size: brightness (R + 2G + B) / 4, and colour (R - B) / 2 and (2G - R - B) / 4, of 2 x 2 pixels
    void half(int y, Plane* planes, int row) const {
        const uint8_t* a = px_ + static_cast<size_t>(2 * y) * stride_;
        const uint8_t* b = a + stride_;
        int16_t* p0 = planes[0].data() + static_cast<size_t>(row) * w_;
        int16_t* p1 = planes[1].data() + static_cast<size_t>(row) * w_;
        int16_t* p2 = planes[2].data() + static_cast<size_t>(row) * w_;
        for (int x = 0; x < w_; x++) {
            const int r = a[8 * x] + a[8 * x + 4] + b[8 * x] + b[8 * x + 4];
            const int g = a[8 * x + 1] + a[8 * x + 5] + b[8 * x + 1] + b[8 * x + 5];
            const int l = a[8 * x + 2] + a[8 * x + 6] + b[8 * x + 2] + b[8 * x + 6];
            p0[x] = static_cast<int16_t>((r + 2 * g + l) * (kOne / 16));
            p1[x] = static_cast<int16_t>((r - l) * (kOne / 8));
            p2[x] = static_cast<int16_t>((2 * g - r - l) * (kOne / 16));
        }
    }

    // Whether the rows at half size [rows] are one colour (white or black between panels): nothing to do there
    bool plain(int rows) const {
        for (int c = 0; c < 3; c++) {
            const int16_t* p = first_[c].data();
            const size_t n = static_cast<size_t>(rows) * w_;
            int16_t lo = p[0], hi = p[0];
            for (size_t i = 0; i < n; i++) {
                lo = std::min(lo, p[i]);
                hi = std::max(hi, p[i]);
            }
            if (lo != hi) return false;
        }
        return true;
    }

    void work() {
        const int most = kBand + 2 * kReach;
        for (int c = 0; c < 3; c++) {
            first_[c].resize(static_cast<size_t>(most) * w_);
            in_[c].resize(first_[c].size());
            out_[c].resize(first_[c].size());
            row_[c].resize(2 * w_);
        }
        column_.resize(w_ + 2);
        busy_.resize(first_[0].size());
        for (int y0 = from_; y0 < to_; y0 += kBand) {
            const auto begun = std::chrono::steady_clock::now();
            part(y0, std::min(to_, y0 + kBand));
            if (o_.gently && o_.gently->load(std::memory_order_relaxed)) {
                std::this_thread::sleep_for(3 * (std::chrono::steady_clock::now() - begun));
            }
        }
    }

    // Rows y0 to y1 (at half size)
    void part(int y0, int y1) {
        const int rows = y1 - y0 + 2 * kReach;
        // The rows above were changed already (their originals were kept), those below not yet
        for (int c = 0; c < 3; c++) std::copy(above_[c].begin(), above_[c].end(), first_[c].begin());
        for (int i = kReach; i < rows; i++) {
            const int y = y0 - kReach + i;
            if (y < to_) {
                half(y, first_, i);
            } else {
                for (int c = 0; c < 3; c++) {
                    const int16_t* from = below_[c].data() + static_cast<size_t>(y - to_) * w_;
                    std::copy(from, from + w_, first_[c].begin() + static_cast<ptrdiff_t>(i) * w_);
                }
            }
        }
        for (int c = 0; c < 3; c++) {
            const auto at = first_[c].begin() + static_cast<ptrdiff_t>(y1 - y0) * w_;
            std::copy(at, at + static_cast<ptrdiff_t>(kReach) * w_, above_[c].begin());
        }
        if (plain(rows)) return;
        smooth(rows);
        for (int y = y0; y < y1; y++) write(y, y - y0 + kReach);
    }

    // [in_] ends up smoothed. Each pass takes the 8 neighbours at its distance (1, 2, 4, 8, 16), weighing 2 for those
    // beside and above, 1 for the corners and 4 for the pixel itself, which also stands in for any that's too far off
    void smooth(int rows) {
        for (int c = 0; c < 3; c++) in_[c] = first_[c];
        std::fill(busy_.begin(), busy_.end(), 0);
        int margin = 0;
        std::vector<int16_t> sum[3];
        for (auto& s : sum) s.resize(w_);
        for (int pass = 0; pass < kSteps; pass++) {
            const int d = 1 << pass;
            margin += d;
            for (int y = margin; y < rows - margin; y++) {
                const size_t at = static_cast<size_t>(y) * w_;
                for (auto& s : sum) std::fill(s.begin(), s.end(), 0);
                for (int k = 0; k < 8; k++) {
                    static const int dy[8] = {-1, 1, 0, 0, -1, -1, 1, 1};
                    static const int dx[8] = {0, 0, -1, 1, -1, 1, -1, 1};
                    neighbours(at, dy[k] * d, dx[k] * d, k < 4 ? 2 : 1, sum);
                }
                for (int c = 0; c < 3; c++) {
                    const int16_t* p = in_[c].data() + at;
                    const int16_t* s = sum[c].data();
                    int16_t* q = out_[c].data() + at;
                    for (int x = 0; x < w_; x++) q[x] = static_cast<int16_t>(p[x] + ((s[x] + 8) >> 4));
                }
            }
            for (int c = 0; c < 3; c++) in_[c].swap(out_[c]);
        }
    }

    // One pass's neighbour at (dx, dy) of each pixel in the row at [at], added to [sum] where it's near enough
    void neighbours(size_t at, int dy, int dx, int weight, std::vector<int16_t>* sum) {
        const Row row = {in_[0].data() + at, in_[1].data() + at, in_[2].data() + at, sum[0].data(), sum[1].data(),
                         sum[2].data(),      busy_.data() + at,  near_,              nearColour_};
        const ptrdiff_t down = static_cast<ptrdiff_t>(dy) * w_;
        // (columns past the edges are mirrored: the few at each side on their own, the rest in one simple loop)
        const int left = std::max(0, -dx);
        const int right = w_ - std::max(0, dx);
        for (int x = 0; x < left; x++) add(row, x, x + 1, down - (x + dx) - x, weight);
        add(row, left, right, down + dx, weight);
        for (int x = right; x < w_; x++) add(row, x, x + 1, down + 2 * (w_ - 1) - (x + dx) - x, weight);
    }

    struct Row {
        const int16_t *y, *u, *v;
        int16_t *sumY, *sumU, *sumV, *busy;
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
        int16_t* __restrict busy = row.busy;
        for (int x = from; x < to; x++) {
            const int16_t a = static_cast<int16_t>(yn[x] - y[x]);
            const int16_t b = static_cast<int16_t>(un[x] - u[x]);
            const int16_t c = static_cast<int16_t>(vn[x] - v[x]);
            const int16_t aa = std::max(a, static_cast<int16_t>(-a));
            const int16_t bb = std::max(b, static_cast<int16_t>(-b));
            const int16_t cc = std::max(c, static_cast<int16_t>(-c));
            const int16_t bc = std::max(bb, cc);
            const int16_t near = static_cast<int16_t>((aa <= limit ? -1 : 0) & (bc <= limitColour ? -1 : 0));
            const int16_t ka = static_cast<int16_t>(a & near);
            const int16_t kb = static_cast<int16_t>(b & near);
            const int16_t kc = static_cast<int16_t>(c & near);
            sy[x] = static_cast<int16_t>(sy[x] + ka * weight);
            su[x] = static_cast<int16_t>(su[x] + kb * weight);
            sv[x] = static_cast<int16_t>(sv[x] + kc * weight);
            busy[x] = static_cast<int16_t>(busy[x] | ka | kb | kc);
        }
    }

    // The change, spread over the page's own rows 2y and 2y + 1 (halfway between half-size pixels), with the noise
    void write(int y, int row) {
        for (int half = 0; half < 2; half++) {
            uint8_t* px = px_ + static_cast<size_t>(2 * y + half) * stride_;
            const int other = half == 0 ? row - 1 : row + 1;
            for (int c = 0; c < 3; c++) {
                const int16_t* a = in_[c].data() + static_cast<size_t>(row) * w_;
                const int16_t* fa = first_[c].data() + static_cast<size_t>(row) * w_;
                const int16_t* b = in_[c].data() + static_cast<size_t>(other) * w_;
                const int16_t* fb = first_[c].data() + static_cast<size_t>(other) * w_;
                int16_t* __restrict t = column_.data() + 1;
                int16_t* __restrict d = row_[c].data();
                for (int x = 0; x < w_; x++) {
                    t[x] = static_cast<int16_t>((3 * (a[x] - fa[x]) + (b[x] - fb[x]) + 2) >> 2);
                }
                // (past the edges: the pixel there again)
                t[-1] = t[0];
                t[w_] = t[w_ - 1];
                for (int x = 0; x < w_; x++) {
                    d[2 * x] = static_cast<int16_t>((3 * t[x] + t[x - 1] + 2) >> 2);
                    d[2 * x + 1] = static_cast<int16_t>((3 * t[x] + t[x + 1] + 2) >> 2);
                }
            }
            const int16_t* light = in_[0].data() + static_cast<size_t>(row) * w_;
            const int16_t* busy = busy_.data() + static_cast<size_t>(row) * w_;
            const int16_t* n0 = noise_->luma.data() + static_cast<size_t>((2 * y + half) % (2 * kNoise)) * 2 * kNoise;
            const int16_t* n1 = noise_->first.data() + static_cast<size_t>(y % kNoise) * kNoise;
            const int16_t* n2 = noise_->second.data() + static_cast<size_t>(y % kNoise) * kNoise;
            // How much noise each half-size pixel takes, 0 to 64: all of it in dark parts, none in bright ones or
            // where every neighbour was the same colour
            for (int x = 0; x < w_; x++) {
                const int dark = std::min(64, std::max(0, (112 * kOne - light[x]) / kOne));
                column_[x] = static_cast<int16_t>(busy[x] != 0 ? dark : 0);
            }
            const int strength = static_cast<int>(std::lround(o_.ditherLuma * 64));
            const int strengthColour = static_cast<int>(std::lround(o_.ditherChroma * 64));
            for (int from = 0; from < 2 * w_; from += 2 * kNoise) {
                const int to = std::min(2 * w_, from + 2 * kNoise);
                finish(px + 4 * static_cast<size_t>(from), row_[0].data() + from, row_[1].data() + from,
                       row_[2].data() + from, column_.data() + from / 2, n0, n1, n2, strength, strengthColour,
                       (to - from) / 2);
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
