// Garasu: Mihon Upscale's Qualcomm NPU backend is left out; this stand-in reports it as unavailable.
// (The MediaTek NPU backend, litert_backend.cpp, is included.)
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
