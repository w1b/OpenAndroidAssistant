// SPDX-License-Identifier: AGPL-3.0-or-later
#include "g2p.h"
#include <algorithm>
#include <cstring>
#include <fcntl.h>
#include <iterator>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace g2p {
namespace {
#include "g2p_unicode.inc"

template <class Run> const Run* run_of(const Run* first, const Run* last, char32_t c) {
  const Run* r = std::upper_bound(first, last, c, [](char32_t c, const Run& r) { return c < r.first; });
  return r != first && c <= r[-1].last ? r - 1 : nullptr;
}
bool is_high(char16_t c) { return (c & 0xFC00) == 0xD800; }
bool is_low(char16_t c) { return (c & 0xFC00) == 0xDC00; }
void append(Str& s, char32_t c) { if (c < 0x10000) s += char16_t(c); else { s += char16_t(0xD7C0 + (c >> 10)); s += char16_t(0xDC00 + (c & 0x3FF)); } }
}  // namespace

Class class_of(char32_t c) {
  const uint32_t* r = std::upper_bound(std::begin(kClassRuns), std::end(kClassRuns), c << 4 | 15); return r == std::begin(kClassRuns) ? kNone : Class(r[-1] & 15);
}

char32_t lower(char32_t c) {
  if (c < 128) return c - 'A' < 26u ? c + 32 : c;
  if (c == 0x130) return 'i';
  const LowerRun* r = run_of(std::begin(kLowerRuns), std::end(kLowerRuns), c); return r && (c - r->first) % r->step == 0 ? c + r->delta : c;
}

// Java's String.toLowerCase and Python's str.lower: letter by letter, except for the dotted I and a sigma at the end of a word.
Str lower(View s) {
  Str out; out.reserve(s.size());
  const auto cased = [](char32_t c) { const Class k = class_of(c); return k == kUpper || k == kLower || lower(c) != c; };
  const auto ignored = [](char32_t c) { return c == '\'' || c == '.' || c == ':' || c == '^' || c == '`' || c == 0xA8 || c == 0xAD || c == 0xAF || c == 0xB4 || c == 0xB7 || c == 0xB8 || c == 0x2019 || c == 0x2018 || c == 0x2024 || c == 0x2027 || (c >= 0x300 && c < 0x370) || (c >= 0x2B0 && c < 0x300) || c == 0x200B || c == 0x200C || c == 0x200D; };
  for (size_t i = 0; i < s.size();) {
    const auto [c, n] = code_point(s, i);
    if (c == 0x130) out += u"i\u0307";
    else if (c == 0x3A3) {
      size_t a = i, b = i + n; bool before = false, after = false;
      while (a > 0) { const CodePoint p = code_point_before(s, a); a -= p.size; if (!ignored(p.c)) { before = cased(p.c); break; } }
      while (b < s.size()) { const CodePoint p = code_point(s, b); b += p.size; if (!ignored(p.c)) { after = cased(p.c); break; } }
      out += before && !after ? u'ς' : u'σ';
    } else append(out, lower(c));
    i += n;
  }
  return out;
}

bool is_space(char16_t c) {
  if (c < 128) return c == ' ' || (c >= 9 && c <= 13) || (c >= 28 && c <= 31);
  return c == 0x85 || class_of(c) == kSeparator;
}

Str ascii_form(View s) {
  Str out;
  for (size_t i = 0; i < s.size();) {
    const auto [c, n] = code_point(s, i); i += n;
    if (c < 128) { out += char16_t(c); continue; }
    if (const AsciiRun* r = run_of(std::begin(kAsciiRuns), std::end(kAsciiRuns), c)) {
      const size_t k = strlen(r->text); for (size_t j = 0; j < k; j++) out += char16_t(r->text[j] + (j + 1 == k ? c - r->first : 0));
    } else if (c < 0x10000 && is_digit(c)) {
      char32_t zero = c; while (is_digit(zero - 1)) zero--;                // digits come in runs of ten
      out += char16_t('0' + (c - zero) % 10);
    } else append(out, c);
  }
  return out;
}

std::string utf8(View s) {
  std::string o; o.reserve(s.size() + 8);
  for (size_t i = 0; i < s.size();) {
    auto [c, n] = code_point(s, i); i += n; if (c >= 0xD800 && c < 0xE000) c = '?';
    if (c < 0x80) o += char(c);
    else if (c < 0x800) { o += char(0xC0 | c >> 6); o += char(0x80 | (c & 63)); }
    else if (c < 0x10000) { o += char(0xE0 | c >> 12); o += char(0x80 | (c >> 6 & 63)); o += char(0x80 | (c & 63)); }
    else { o += char(0xF0 | c >> 18); o += char(0x80 | (c >> 12 & 63)); o += char(0x80 | (c >> 6 & 63)); o += char(0x80 | (c & 63)); }
  }
  return o;
}

CodePoint code_point(View s, size_t i) {
  const char16_t a = s[i]; if (is_high(a) && i + 1 < s.size() && is_low(s[i + 1])) return {0x10000 + (char32_t(a & 0x3FF) << 10) + (s[i + 1] & 0x3FF), 2};
  return {a, 1};
}
CodePoint code_point_before(View s, size_t i) { if (i > 1 && is_low(s[i - 1]) && is_high(s[i - 2])) return code_point(s, i - 2); return {s[i - 1], 1}; }

// ---- the data file ----
uint32_t Bytes::u32(size_t i) const { uint32_t v = 0; if (i + 4 <= n) memcpy(&v, p + i, 4); return v; }
uint16_t Bytes::u16(size_t i) const { uint16_t v = 0; if (i + 2 <= n) memcpy(&v, p + i, 2); return v; }

Data::~Data() { if (map_) munmap(map_, map_size_); }

bool Data::open(const char* path) {
  const int fd = path ? ::open(path, O_RDONLY | O_CLOEXEC) : -1; if (fd < 0) return false;
  struct stat st; const bool ok = fstat(fd, &st) == 0 && open_fd(fd, 0, st.st_size); ::close(fd); return ok;
}

bool Data::open_fd(int fd, int64_t offset, int64_t length) {
  struct stat st; const int64_t page = sysconf(_SC_PAGESIZE);
  if (map_ || offset < 0 || length < 12 || length > (int64_t(1) << 30) || fstat(fd, &st) || offset > st.st_size || length > st.st_size - offset) return false;
  const int64_t skip = offset % page; void* m = mmap(nullptr, size_t(length + skip), PROT_READ, MAP_PRIVATE, fd, off_t(offset - skip)); if (m == MAP_FAILED) return false;
  map_ = m; map_size_ = size_t(length + skip); all_ = {(const uint8_t*)m + skip, size_t(length)};
  if (memcmp(all_.p, "OAAG2P01", 8) || all_.u32(8) > 256) return false;
  for (uint32_t i = 0; i < all_.u32(8); i++) { const uint64_t at = all_.u32(12 + 24 * i + 16), size = all_.u32(12 + 24 * i + 20); if (at + size > all_.n) return false; }
  return true;
}

Bytes Data::section(std::string_view name) const {
  for (uint32_t i = 0; i < all_.u32(8); i++) {
    const char* s = (const char*)all_.p + 12 + 24 * i; if (std::string_view(s, strnlen(s, 16)) == name) return {all_.p + all_.u32(12 + 24 * i + 16), all_.u32(12 + 24 * i + 20)};
  }
  return {};
}

StringTable::StringTable(Bytes data) : d_(data), count_(data.u32(0)) {
  size_t p = 4;
  for (auto* codes : {&key_codes_, &value_codes_}) {
    const int n = d_.u16(p); p += 2; codes->reserve(n);
    for (int i = 0; i < n; i++) {
      Str s; size_t e = p + 1 + d_[p]; p++;
      while (p < e) {   // UTF-8, never outside the BMP
        const uint8_t a = d_[p]; const int k = a < 0x80 ? 1 : a < 0xE0 ? 2 : 3; char16_t c = k == 1 ? a : k == 2 ? a & 31 : a & 15; for (int j = 1; j < k; j++) c = char16_t(c << 6 | (d_[p + j] & 63)); s += c; p += k;
      }
      codes->push_back(std::move(s));
    }
  }
  p = (p + 3) & ~size_t(3); block_count_ = d_.u32(p); offsets_ = p + 4; blocks_ = offsets_ + 4 * size_t(block_count_);
  if (blocks_ > d_.n) block_count_ = count_ = 0;
}

int StringTable::compare_head(size_t p, View key) const {
  int n = d_[p++] & 15; if (n == 15) n = d_[p++];
  size_t at = 0;
  while (n--) { const size_t code = d_[p++]; if (code >= key_codes_.size()) return 1; for (char16_t c : key_codes_[code]) { if (at == key.size()) return 1; const int d = int(c) - key[at++]; if (d) return d; } }
  return at < key.size() ? -1 : 0;
}

size_t StringTable::find(View key) const {
  if (!block_count_) return 0;
  uint32_t lo = 0, hi = block_count_ - 1;
  while (lo < hi) { const uint32_t mid = (lo + hi + 1) / 2; if (compare_head(blocks_ + d_.u32(offsets_ + 4 * size_t(mid)), key) <= 0) lo = mid; else hi = mid - 1; }
  size_t p = blocks_ + d_.u32(offsets_ + 4 * size_t(lo)), matched = 0;    // matched: letters the entry before shares with the key
  for (uint32_t i = lo * 16; i < std::min(count_, lo * 16 + 16); i++) {
    const uint8_t head = d_[p++]; const size_t shared = head >> 4; size_t n = head & 15; if (n == 15) n = d_[p++];
    if (shared < matched && shared < 15) return 0;                         // past where the key would be
    if (shared <= matched) {
      size_t at = shared; bool same = true;
      for (size_t k = 0; k < n && same; k++) { const size_t code = d_[p + k]; if (code >= key_codes_.size()) return 0; for (char16_t c : key_codes_[code]) { if (at < key.size() && key[at] == c) at++; else { same = false; break; } } }
      matched = at; if (same && at == key.size()) return p + n;
    }
    p += n; p += 1 + d_[p];
  }
  return 0;
}

std::optional<Str> StringTable::get(View key) const {
  size_t p = find(key); if (!p) return {};
  Str out; for (int n = d_[p++]; n > 0; n--) { const size_t code = d_[p++]; if (code < value_codes_.size()) out += value_codes_[code]; }
  return out;
}

CharRanges::CharRanges(Bytes d) { const size_t n = std::min<size_t>(2 * size_t(d.u32(0)), d.n / 4); r_.reserve(n); for (size_t i = 0; i < n; i++) r_.push_back(d.u32(4 + 4 * i)); }

bool CharRanges::has(char32_t c) const {   // starts and ends alternate, so c is inside if an odd number of borders lie before it
  const auto r = std::upper_bound(r_.begin(), r_.end(), uint32_t(c)); return (r - r_.begin()) % 2 || (r != r_.begin() && r[-1] == c);
}

}  // namespace g2p
