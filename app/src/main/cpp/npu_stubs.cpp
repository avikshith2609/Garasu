// Garasu: the upscaler runs on the GPU (Vulkan) only. Mihon Upscale's Qualcomm and MediaTek NPU
// backends are left out; these stand-ins report them as unavailable.
#include "litert_backend.h"
#include "qnn_backend.h"

namespace qnn_backend {
bool is_runtime_loadable() { return false; }
int architecture() { return 0; }
bool initialize(const std::string &, int) { return false; }
bool is_initialized() { return false; }
int process_rgba(const uint8_t *, int, int, int, uint8_t *, int,
                 periodic_texture_guard::Analysis &, std::atomic<int> *,
                 const std::atomic<bool> *) {
  return -1;
}
void shutdown() {}
} // namespace qnn_backend

namespace litert_backend {
bool initialize(const std::string &, const std::string &, const std::string &,
                int, int, bool) {
  return false;
}
std::string prepare(const std::string &, const std::string &,
                    const std::string &, int, int) {
  return "MediaTek NPU is not included in Garasu";
}
bool is_initialized() { return false; }
bool is_npu_active() { return false; }
std::string last_error() { return "MediaTek NPU is not included in Garasu"; }
bool run_tile(const std::vector<float> &, std::vector<float> &) { return false; }
int process_rgba(const uint8_t *, int, int, int, uint8_t *, int,
                 periodic_texture_guard::Analysis &, std::atomic<int> *,
                 const std::atomic<bool> *) {
  return -1;
}
void shutdown() {}
} // namespace litert_backend
