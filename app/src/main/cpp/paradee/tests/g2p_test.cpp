// SPDX-License-Identifier: AGPL-3.0-or-later
// Checks the phonemizer on this computer: g2p_test <g2p-en.bin> <phonemes.tsv>. The expected phonemes are what misaki 0.9.4 with spaCy 3.8
// and Paradee's model for unknown words give, which the voice was trained on.
#include "../include/paradee_g2p.h"
#include "../src/g2p.h"
#include <cstdio>
#include <fstream>
#include <string>
using namespace g2p;

static Str utf16(const std::string& s) {
  Str o;
  for (size_t i = 0; i < s.size();) {
    const uint8_t a = uint8_t(s[i]); const int k = a < 0x80 ? 1 : a < 0xE0 ? 2 : a < 0xF0 ? 3 : 4; char32_t c = k == 1 ? a : k == 2 ? a & 31 : k == 3 ? a & 15 : a & 7;
    for (int j = 1; j < k; j++) c = c << 6 | (uint8_t(s[i + size_t(j)]) & 63);
    if (c < 0x10000) o += char16_t(c); else { o += char16_t(0xD7C0 + (c >> 10)); o += char16_t(0xDC00 + (c & 0x3FF)); }
    i += size_t(k);
  }
  return o;
}

int main(int argc, char** argv) {
  if (argc < 3) return 2;
  auto d = std::make_unique<Data>(); if (!d->open(argv[1])) return 2;
  auto g = Phonemizer::make(std::move(d)); if (!g) return 2;
  int failed = 0, n = 0; std::ifstream in(argv[2]); std::string line;
  while (std::getline(in, line)) {
    const size_t a = line.find('\t'), b = line.find('\t', a + 1); const std::string text = line.substr(a + 1, b - a - 1), want = line.substr(b + 1), got = utf8(g->misaki(utf16(text), line[0] == 'g'));
    n++; if (got != want) { failed++; printf("%s\n  expected %s\n  got      %s\n", text.c_str(), want.c_str(), got.c_str()); }
  }
  // Whatever comes in, every word lies inside the text and the ids.
  int error = 0; paradee_g2p* p = paradee_g2p_load(argv[1], &error); if (!p) return 2;
  for (const Str& t : {Str(), Str(u" "), Str(u"\U0001F600"), Str(1, char16_t(0xD83D)), Str(u"a\0b", 3), Str(u"$$$ (((( ''''"), Str(400, u'1'), Str(100000, u'a'), Str(u"Hello, \u201Cworld\u201D \u2013 it's $5 at Zyx-Corp!")}) for (int gb : {0, 1}) {
    const paradee_phonemes* r = paradee_phonemize(p, (const uint16_t*)t.data(), int32_t(t.size()), gb, &error); n++;
    bool ok = r && r->id_count >= 2 && !r->ids[0] && !r->ids[r->id_count - 1];
    for (int i = 0; ok && i < r->word_count; i++) { const paradee_word w = r->words[i]; ok = w.start >= 0 && w.start < w.end && w.end <= int(t.size()) && w.first_id >= 1 && w.first_id < w.end_id && w.end_id < r->id_count; }
    if (!ok) { failed++; printf("bad result for an input of %zu\n", t.size()); }
    paradee_phonemes_free(r);
  }
  paradee_g2p_free(p); printf("%d checks, %d failed\n", n, failed); return failed ? 1 : 0;
}
