// SPDX-License-Identifier: AGPL-3.0-or-later
// Interface between the C API and the build variants of the engine (see simd.h).
#pragma once
#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>

namespace prd {

struct Tensor { int type = -1, n0 = 0, n1 = 0; const void* data = nullptr; size_t bytes = 0; };

// The weights file, mapped read-only: its pages are shared, clean, and can be dropped by the kernel at any time.
class Weights {
 public:
  Weights() = default;
  Weights(const Weights&) = delete;
  ~Weights();
  bool open(const char* path, std::string& error);
  bool open_fd(int fd, int64_t offset, int64_t length, std::string& error);
  Tensor find(const char* name) const;              // type -1 if there is none
  int voices() const { return voices_; }
 private:
  struct Entry { char name[40]; uint32_t type, n0, n1, pad; uint64_t off, bytes; };
  void* map_ = nullptr; size_t map_size_ = 0; const uint8_t* base_ = nullptr; size_t size_ = 0; int count_ = 0, voices_ = 0;
};

struct Job {
  const int32_t* ids;            // token ids, pads included
  int n;
  int voice;
  float speed;
  uint64_t seed;
  std::function<bool(const float*, int)> sink;      // returns false to stop
  std::function<bool(const int32_t*, int, int)> durations;   // frames of 600 samples per token (count, total frames); false stops
  const float* noise = nullptr;                      // tests: use this noise instead of the generator
  std::function<void(const char*, const float*, size_t)> tap;  // tests: sees intermediate results
};

constexpr int kVocabulary = 178;

enum Result { kDone = 0, kStopped = 1 };

class Engine {
 public:
  virtual ~Engine() = default;
  virtual Result run(const Job& job) = 0;
  virtual size_t scratch_bytes() const = 0;
  virtual void trim() = 0;
  virtual const char* variant() const = 0;
};

}  // namespace prd
