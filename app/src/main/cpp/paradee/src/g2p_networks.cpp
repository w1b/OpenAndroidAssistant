// SPDX-License-Identifier: AGPL-3.0-or-later
// Two small networks. The tagger is that of spaCy's en_core_web_sm 3.8 (weights and method: Copyright (C) ExplosionAI GmbH, MIT licence;
// hashing after MurmurHash by Austin Appleby, public domain). The model for unknown words is Paradee's (paradee/g2p.py and data/g2p.onnx,
// Apache License 2.0). This file is compiled with -ffp-contract=off: every CPU then gives the same tags and phonemes.
#include "g2p.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#if defined(__aarch64__)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace g2p {
namespace {
// y += a*w0 + b*w1 + c*w2 + d*w3
void add4(float* __restrict y, const float* w, int stride, int n, float a, float b, float c, float d) {
  const float *p = w, *q = w + stride, *r = q + stride, *s = r + stride; for (int i = 0; i < n; i++) y[i] += a * p[i] + b * q[i] + c * r[i] + d * s[i];
}
// y += a*w0 + b*w1, in whole numbers
void add2(int32_t* __restrict y, const int8_t* w, int n, int16_t a, int16_t b) {
  const int8_t* v = w + n; int i = 0;
#if defined(__aarch64__)
  for (; i + 16 <= n; i += 16) {
    const int8x16_t p = vld1q_s8(w + i), q = vld1q_s8(v + i); const int16x8_t p0 = vmovl_s8(vget_low_s8(p)), p1 = vmovl_high_s8(p), q0 = vmovl_s8(vget_low_s8(q)), q1 = vmovl_high_s8(q);
    int32x4x4_t s = vld1q_s32_x4(y + i);
    s.val[0] = vmlal_n_s16(vmlal_n_s16(s.val[0], vget_low_s16(p0), a), vget_low_s16(q0), b); s.val[1] = vmlal_high_n_s16(vmlal_high_n_s16(s.val[1], p0, a), q0, b);
    s.val[2] = vmlal_n_s16(vmlal_n_s16(s.val[2], vget_low_s16(p1), a), vget_low_s16(q1), b); s.val[3] = vmlal_high_n_s16(vmlal_high_n_s16(s.val[3], p1, a), q1, b); vst1q_s32_x4(y + i, s);
  }
#elif defined(__SSE2__)
  const __m128i ab = _mm_set1_epi32(int32_t(uint32_t(uint16_t(b)) << 16 | uint16_t(a)));
  for (; i + 16 <= n; i += 16) {
    const __m128i p = _mm_loadu_si128((const __m128i*)(w + i)), q = _mm_loadu_si128((const __m128i*)(v + i)), z = _mm_setzero_si128(), sp = _mm_cmpgt_epi8(z, p), sq = _mm_cmpgt_epi8(z, q);
    const __m128i p0 = _mm_unpacklo_epi8(p, sp), p1 = _mm_unpackhi_epi8(p, sp), q0 = _mm_unpacklo_epi8(q, sq), q1 = _mm_unpackhi_epi8(q, sq), x[4] = {_mm_unpacklo_epi16(p0, q0), _mm_unpackhi_epi16(p0, q0), _mm_unpacklo_epi16(p1, q1), _mm_unpackhi_epi16(p1, q1)};
    for (int k = 0; k < 4; k++) { __m128i* o = (__m128i*)(y + i + 4 * k); _mm_storeu_si128(o, _mm_add_epi32(_mm_loadu_si128(o), _mm_madd_epi16(x[k], ab))); }
  }
#endif
  for (; i < n; i++) y[i] += a * w[i] + b * v[i];
}

struct Reader {     // walks a section; everything it hands out is inside the section
  Bytes b; size_t at = 0; bool ok = true;
  const uint8_t* take(size_t n) { if (!ok || n > b.n - at) { ok = false; return nullptr; } const uint8_t* p = b.p + at; at += n; return p; }
  uint32_t u32() { uint32_t v = 0; if (const uint8_t* p = take(4)) memcpy(&v, p, 4); return v; }
  float f32() { float v = 0; if (const uint8_t* p = take(4)) memcpy(&v, p, 4); return v; }
  void floats(float* out, size_t n) { if (const uint8_t* p = take(4 * n)) memcpy(out, p, 4 * n); else std::fill(out, out + n, 0.0f); }
  std::vector<float> floats(size_t n) { std::vector<float> v; if (n > b.n) { ok = false; return v; } v.resize(n); floats(v.data(), n); return v; }
  std::vector<std::string> lines() { const uint32_t n = u32(); std::vector<std::string> v; const char* p = (const char*)take(n); if (p) { std::string s; for (uint32_t i = 0; i < n; i++) { if (p[i] == '\n') { v.push_back(s); s.clear(); } else s += p[i]; } v.push_back(s); } align(); return v; }
  void align() { at = std::min(b.n, (at + 3) & ~size_t(3)); }
};

Str from_utf8(const std::string& s) {   // the phonemes; none lies outside the BMP
  Str o; for (size_t i = 0; i < s.size();) { const uint8_t a = uint8_t(s[i]); const int k = a < 0x80 ? 1 : a < 0xE0 ? 2 : 3; char32_t c = k == 1 ? a : k == 2 ? a & 31 : a & 15; for (int j = 1; j < k && i + j < s.size(); j++) c = c << 6 | (uint8_t(s[i + j]) & 63); o += char16_t(c); i += k; }
  return o;
}
}  // namespace

// ---- the tagger ----
Tagger::Tagger(const Data& d) : symbols_(d.section("symbols")) {
  Reader r{d.section("tagger")}; labels_ = r.lines(); uint32_t total = 0;
  for (int i = 0; i < kTables; i++) { rows_[i] = r.u32(); starts_[i] = total; if (rows_[i] == 0 || rows_[i] > 100000) return; total += rows_[i]; }
  row_scales_ = r.floats(total); std::vector<float> scales[5];
  for (int i = 0; i < 5; i++) { scales[i] = r.floats(kHidden); r.floats(layers_[i].bias, kHidden); r.floats(layers_[i].gain, kWidth); r.floats(layers_[i].shift, kWidth); }
  output_ = r.floats(labels_.size() * kWidth); output_bias_ = r.floats(labels_.size());
  const size_t bytes = size_t(total) * kWidth; if (const uint8_t* p = r.take(bytes)) embeddings_ = {p, bytes};
  for (int i = 0; i < 5; i++) {
    Maxout& m = layers_[i]; m.inputs = i ? 3 * kWidth : kTables * kWidth; const int8_t* w = (const int8_t*)r.take(size_t(m.inputs) * kHidden); if (!w) return;
    m.w.resize(size_t(m.inputs) * kHidden); for (int j = 0; j < m.inputs; j++) for (int k = 0; k < kHidden; k++) m.w[size_t(j) * kHidden + k] = float(w[size_t(j) * kHidden + k]) * scales[i][k];
  }
  ok_ = r.ok && !labels_.empty();
}

// spaCy's id of a string: a few names have fixed ids, everything else is its 64-bit MurmurHash.
uint64_t Tagger::hash(View text) const {
  if (const auto id = symbols_.get(text)) return strtoull(utf8(*id).c_str(), nullptr, 10);
  const std::string s = utf8(text); constexpr uint64_t m = 0xc6a4a7935bd1e995; uint64_t h = 1 ^ (s.size() * m); size_t i = 0;
  for (; i + 8 <= s.size(); i += 8) { uint64_t k; memcpy(&k, s.data() + i, 8); k *= m; k ^= k >> 47; k *= m; h = (h ^ k) * m; }
  if (i < s.size()) { for (size_t j = s.size(); j-- > i;) h ^= uint64_t(uint8_t(s[j])) << (8 * (j - i)); h *= m; }
  h ^= h >> 47; h *= m; return h ^ (h >> 47);
}

// Adds the four rows that `key` hashes to in a table.
void Tagger::embed(float* x, int t, uint64_t key) const {
  const auto scramble = [](uint64_t h) { h ^= h >> 33; h *= 0xff51afd7ed558ccd; h ^= h >> 33; h *= 0xc4ceb9fe1a85ec53; return h ^ (h >> 33); };
  const uint64_t seed = 8 + uint64_t(t); uint64_t h1 = key * 0x87c37b91114253d5, h2 = seed ^ 8; h1 = (h1 << 31 | h1 >> 33) * 0x4cf5ad432745937f; h1 = h1 ^ seed ^ 8;
  h1 += h2; h2 += h1; h1 = scramble(h1); h2 = scramble(h2); h1 += h2; h2 += h1;
  for (const uint64_t h : {h1 & 0xFFFFFFFF, h1 >> 32, h2 & 0xFFFFFFFF, h2 >> 32}) {
    const size_t r = starts_[t] + h % rows_[t]; const int8_t* row = (const int8_t*)embeddings_.p + r * kWidth; const float scale = row_scales_[r];
    for (int i = 0; i < kWidth; i++) x[i] += float(row[i]) * scale;
  }
}

// A dense layer that keeps the largest of three outputs per unit, then normalizes and rescales. Rows are done side by side, four inputs at
// a time, so that the weights stay in the cache.
void Tagger::apply(const Maxout& m, const float* const* in, int rows, float* const* out) {
  std::vector<float> hidden(size_t(rows) * kHidden); for (int r = 0; r < rows; r++) memcpy(&hidden[size_t(r) * kHidden], m.bias, sizeof m.bias);
  for (int j = 0; j < m.inputs; j += 4) for (int r = 0; r < rows; r++) { const float* x = in[r] + j; if (x[0] != 0 || x[1] != 0 || x[2] != 0 || x[3] != 0) add4(&hidden[size_t(r) * kHidden], &m.w[size_t(j) * kHidden], kHidden, kHidden, x[0], x[1], x[2], x[3]); }
  for (int r = 0; r < rows; r++) {
    const float* h = &hidden[size_t(r) * kHidden]; float y[kWidth], sum = 0, variance = 0;
    for (int i = 0; i < kWidth; i++) { y[i] = std::max(std::max(h[3 * i], h[3 * i + 1]), h[3 * i + 2]); sum += y[i]; }
    const float mean = sum / kWidth; for (int i = 0; i < kWidth; i++) variance += (y[i] - mean) * (y[i] - mean);
    const float scale = 1.0f / std::sqrt(variance / kWidth + 1e-8f); for (int i = 0; i < kWidth; i++) out[r][i] = (y[i] - mean) * scale * m.gain[i] + m.shift[i];
  }
}

// "Xxxxx" for "Hello", "d.dd" for "3.14": letters and digits as classes, runs cut at four.
static Str shape(View t) {
  Str out; char32_t last = 0xFFFFFFFF; int run = 0, count = 0;
  for (size_t i = 0; i < t.size();) {
    const auto [c, n] = code_point(t, i); if (++count >= 100) return u"LONG";
    const bool digit = is_digit(c) || c == 0xB2 || c == 0xB3 || c == 0xB9 || c == 0x2070 || (c >= 0x2074 && c < 0x207A) || (c >= 0x2080 && c < 0x208A) || (c >= 0x2460 && c < 0x2469);
    const char32_t s = is_letter(c) ? (class_of(c) == kUpper ? 'X' : 'x') : digit ? 'd' : c;
    run = s == last ? run + 1 : 0; last = s; if (run < 4) { if (s == c) out += t.substr(i, n); else out += char16_t(s); }
    i += n;
  }
  return out;
}

std::vector<int> Tagger::run(const std::vector<Token>& tokens) const {
  const int n = int(tokens.size()), count = n + 2 * kPad; constexpr int kBatch = 32;
  std::vector<float> x(size_t(count) * kWidth), y(x.size()), wide(size_t(std::max(kTables, 3)) * kWidth * kBatch); const float* in[kBatch]; float* out[kBatch];
  for (int b = 0; b < kBatch; b++) in[b] = &wide[size_t(b) * kTables * kWidth];
  for (int from = 0; from < n; from += kBatch) {   // x starts and ends with four empty tokens, as spaCy pads
    const int rows = std::min(kBatch, n - from); std::fill(wide.begin(), wide.end(), 0.0f);
    for (int b = 0; b < rows; b++) {
      const Token& t = tokens[size_t(from + b)]; float* f = &wide[size_t(b) * kTables * kWidth]; size_t tail = t.text.size(); for (int k = 0; k < 3 && tail; k++) tail -= size_t(code_point_before(t.text, tail).size);
      embed(f, 0, hash(t.norm)); embed(f + kWidth, 1, hash(t.text.substr(0, size_t(code_point(t.text, 0).size)))); embed(f + 2 * kWidth, 2, hash(t.text.substr(tail))); embed(f + 3 * kWidth, 3, hash(shape(t.text)));
      embed(f + 4 * kWidth, 4, t.space); embed(f + 5 * kWidth, 5, std::all_of(t.text.begin(), t.text.end(), is_space)); out[b] = &x[size_t(from + b + kPad) * kWidth];
    }
    apply(layers_[0], in, rows, out);
  }
  for (int k = 0; k < 4; k++) {                    // each layer sees one token further, so the outermost rows no longer matter
    std::fill(y.begin(), y.end(), 0.0f);
    for (int from = k + 1; from < count - 1 - k; from += kBatch) {
      const int rows = std::min(kBatch, count - 1 - k - from); for (int b = 0; b < rows; b++) { in[b] = &x[size_t(from + b - 1) * kWidth]; out[b] = &y[size_t(from + b) * kWidth]; }
      apply(layers_[k + 1], in, rows, out); for (int b = 0; b < rows; b++) for (int i = 0; i < kWidth; i++) out[b][i] += x[size_t(from + b) * kWidth + i];
    }
    x.swap(y);
  }
  const int labels = int(labels_.size()); std::vector<int> tags(size_t(n), 0); std::vector<float> scores;
  for (int i = 0; i < n; i++) {
    scores = output_bias_; const float* f = &x[size_t(i + kPad) * kWidth]; for (int j = 0; j < kWidth; j += 4) add4(scores.data(), &output_[size_t(j) * labels], labels, labels, f[j], f[j + 1], f[j + 2], f[j + 3]);
    tags[size_t(i)] = int(std::max_element(scores.begin(), scores.end()) - scores.begin());
  }
  return tags;
}

// ---- words that no lexicon has (names, mostly): a three-layer transformer over a word's letters ----
UnknownWords::UnknownWords(const Data& d) {
  Reader r{d.section("unknown")}; const uint32_t n = r.u32(); if (n > 10000) return;
  letters_.resize(n); if (const uint8_t* p = r.take(2 * size_t(n))) memcpy(letters_.data(), p, 2 * size_t(n));
  for (const std::string& s : r.lines()) sounds_.push_back(from_utf8(s));
  embedding_scale_ = r.f32(); embedding_zero_ = int(r.f32()); positions_ = r.floats(size_t(kPositions) * kWidth);
  const auto dense = [&](Dense& l, int inputs, int outputs) { l.inputs = inputs; l.scale = r.f32(); l.bias = r.floats(size_t(outputs)); };
  for (Layer& l : layers_) { l.gain1 = r.floats(kWidth); l.shift1 = r.floats(kWidth); l.gain2 = r.floats(kWidth); l.shift2 = r.floats(kWidth); dense(l.qkv, kWidth, 3 * kWidth); dense(l.proj, kWidth, kWidth); dense(l.ff1, kWidth, kInner); dense(l.ff2, kInner, kWidth); }
  gain_ = r.floats(kWidth); shift_ = r.floats(kWidth); dense(out_, kWidth, int(sounds_.size())); embedding_ = r.take(size_t(n) * kWidth);
  const auto weights = [&](Dense& l) { l.w = (const int8_t*)r.take(size_t(l.inputs) * l.bias.size()); };
  for (Layer& l : layers_) for (Dense* q : {&l.qkv, &l.proj, &l.ff1, &l.ff2}) weights(*q);
  weights(out_); ok_ = r.ok && !sounds_.empty() && letter(5) >= 0;
}

int UnknownWords::letter(char16_t c) const { const auto i = std::find(letters_.begin(), letters_.end(), c); return i == letters_.end() ? -1 : int(i - letters_.begin()); }

// The input of every layer is rounded to 8 bits over its own range, as in the released model; the products are then exact integers.
std::vector<float> UnknownWords::dense(const Dense& l, std::vector<float>& x, int rows) {
  const int n = l.inputs, m = int(l.bias.size()); float lo = 0, hi = 0; for (float v : x) { lo = std::min(lo, v); hi = std::max(hi, v); }
  const float step = hi == lo ? 1.0f : (hi - lo) / 255.0f, zero = std::nearbyint(std::clamp(-lo / step, 0.0f, 255.0f)); std::vector<int16_t> q(x.size());
  for (size_t i = 0; i < x.size(); i++) q[i] = int16_t(std::clamp(std::nearbyint(x[i] / step) + zero, 0.0f, 255.0f) - zero);
  std::vector<int32_t> sum(size_t(rows) * m); for (int j = 0; j < n; j += 2) for (int r = 0; r < rows; r++) { const int16_t *p = &q[size_t(r) * n + j]; if (p[0] || p[1]) add2(&sum[size_t(r) * m], l.w + size_t(j) * m, m, p[0], p[1]); }
  std::vector<float> y(sum.size()); const float s = step * l.scale; for (int r = 0; r < rows; r++) for (int i = 0; i < m; i++) y[size_t(r) * m + i] = float(sum[size_t(r) * m + i]) * s + l.bias[size_t(i)];
  return y;
}

Str UnknownWords::phonemes(View word, bool british) const {
  const Str w = lower(word); const int n = int(std::min<size_t>(w.size(), kMaxWord)), rows = 3 * (n + 5), other = letter(5); std::vector<int> ids;   // every letter has three output steps
  const auto add = [&](char16_t c) { const int i = letter(c); ids.push_back(i < 0 ? other : i); };
  add(british ? 4 : 3); add('#'); add(1); for (int i = 0; i < n; i++) add(w[size_t(i)]); add(2); add('#');
  std::vector<float> x(size_t(rows) * kWidth);
  for (int r = 0; r < rows; r++) for (int i = 0; i < kWidth; i++) x[size_t(r) * kWidth + i] = float(int(embedding_[size_t(ids[size_t(r / 3)]) * kWidth + i]) - embedding_zero_) * embedding_scale_ + positions_[size_t(r) * kWidth + i];
  const auto normalize = [&](const std::vector<float>& gain, const std::vector<float>& shift) {
    std::vector<float> y(x.size());
    for (int r = 0; r < rows; r++) {
      const float* p = &x[size_t(r) * kWidth]; float sum = 0, variance = 0; for (int i = 0; i < kWidth; i++) sum += p[i];
      const float mean = sum / kWidth; for (int i = 0; i < kWidth; i++) variance += (p[i] - mean) * (p[i] - mean);
      const float scale = 1.0f / std::sqrt(variance / kWidth + 1e-5f); for (int i = 0; i < kWidth; i++) y[size_t(r) * kWidth + i] = (p[i] - mean) * scale * gain[size_t(i)] + shift[size_t(i)];
    }
    return y;
  };
  const auto attend = [&](const std::vector<float>& qkv) {
    std::vector<float> y(x.size()), keys(size_t(kHead) * rows), weight(static_cast<size_t>(rows));
    for (int h = 0; h < kHeads; h++) {
      for (int c = 0; c < rows; c++) for (int i = 0; i < kHead; i++) keys[size_t(i) * rows + c] = qkv[size_t(c) * 3 * kWidth + kWidth + h * kHead + i];
      for (int r = 0; r < rows; r++) {
        const float* q = &qkv[size_t(r) * 3 * kWidth + h * kHead]; std::fill(weight.begin(), weight.end(), 0.0f);
        for (int i = 0; i < kHead; i++) { const float* k = &keys[size_t(i) * rows]; const float a = q[i]; float* __restrict o = weight.data(); for (int c = 0; c < rows; c++) o[c] += a * k[c]; }
        float top = -INFINITY, sum = 0; for (float& v : weight) { v /= 5.656854f; top = std::max(top, v); }
        for (float& v : weight) { v = float(std::exp(double(v - top))); sum += v; }
        float* __restrict to = &y[size_t(r) * kWidth + h * kHead];
        for (int c = 0; c < rows; c++) { const float a = weight[size_t(c)] / sum; if (a < 1e-9f) continue; const float* v = &qkv[size_t(c) * 3 * kWidth + 2 * kWidth + h * kHead]; for (int i = 0; i < kHead; i++) to[i] += a * v[i]; }
      }
    }
    return y;
  };
  const auto plus = [&](const std::vector<float>& y) { for (size_t i = 0; i < x.size(); i++) x[i] += y[i]; };
  for (const Layer& l : layers_) {
    auto a = normalize(l.gain1, l.shift1); a = attend(dense(l.qkv, a, rows)); plus(dense(l.proj, a, rows));
    a = normalize(l.gain2, l.shift2); a = dense(l.ff1, a, rows); for (float& v : a) v = v < 0 ? 0 : v;
    plus(dense(l.ff2, a, rows));
  }
  auto a = normalize(gain_, shift_); const auto scores = dense(out_, a, rows); const size_t k = sounds_.size(); Str said; size_t previous = 0;
  for (int r = 0; r < rows; r++) {                 // merge repeats, drop blanks
    const float* s = &scores[size_t(r) * k]; const size_t best = size_t(std::max_element(s, s + k) - s); if (best != previous && best) said += sounds_[best];
    previous = best;
  }
  return said;
}

}  // namespace g2p
