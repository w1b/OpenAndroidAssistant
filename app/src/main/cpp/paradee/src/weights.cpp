// SPDX-License-Identifier: AGPL-3.0-or-later
#include "engine.h"
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace prd {

Weights::~Weights() { if (map_) munmap(map_, map_size_); }

bool Weights::open(const char* path, std::string& error) {
  const int fd = ::open(path, O_RDONLY | O_CLOEXEC); if (fd < 0) { error = std::string("cannot open ") + path; return false; }
  struct stat st; const bool ok = fstat(fd, &st) == 0 && open_fd(fd, 0, st.st_size, error); ::close(fd); return ok;
}

bool Weights::open_fd(int fd, int64_t offset, int64_t length, std::string& error) {
  const int64_t page = sysconf(_SC_PAGESIZE), skip = offset < 0 ? 0 : offset % page;
  if (offset < 0 || length < 16 || length > (int64_t(1) << 31) || offset % 4) { error = "bad weights range"; return false; }
  struct stat st; if (fstat(fd, &st) || offset + length > st.st_size) { error = "weights file is too short"; return false; }
  void* m = mmap(nullptr, size_t(length + skip), PROT_READ, MAP_PRIVATE, fd, off_t(offset - skip)); if (m == MAP_FAILED) { error = "cannot map the weights"; return false; }
  map_ = m; map_size_ = size_t(length + skip); base_ = (const uint8_t*)m + skip; size_ = size_t(length);
  uint32_t head[4]; memcpy(head, base_, 16); const uint64_t table = 16 + uint64_t(head[2]) * sizeof(Entry);
  if (memcmp(base_, "PRDE", 4) || head[1] != 1 || table > size_ || head[3] < 1 || head[3] > 64) { error = "not a weights file of this version"; return false; }
  count_ = int(head[2]); voices_ = int(head[3]);
  for (int i = 0; i < count_; i++) { Entry e; memcpy(&e, base_ + 16 + i * sizeof(Entry), sizeof e); if (e.off > size_ || e.bytes > size_ - e.off || e.off % 4 || e.name[39]) { error = "damaged weights file"; return false; } }
  return true;
}

Tensor Weights::find(const char* name) const {
  for (int i = 0; i < count_; i++) { Entry e; memcpy(&e, base_ + 16 + i * sizeof(Entry), sizeof e); if (!strcmp(e.name, name)) return {int(e.type), int(e.n0), int(e.n1), base_ + e.off, size_t(e.bytes)}; }
  return {};
}

}  // namespace prd
