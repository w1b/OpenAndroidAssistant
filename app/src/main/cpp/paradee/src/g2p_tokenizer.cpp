// SPDX-License-Identifier: AGPL-3.0-or-later
// spaCy's English tokenizer (spacy/tokenizer.pyx, spacy/lang/punctuation.py), Copyright (C) 2016-2024 ExplosionAI GmbH, 2016 spaCy GmbH,
// 2015 Matthew Honnibal, MIT licence: split at spaces, peel punctuation, contractions and units off both ends of each piece and split it at
// infixes, with a table of exceptions ("don't", "a.m.", ":)"). misaki's rules and the tagger both need exactly these tokens.
#include "g2p.h"
#include <algorithm>

namespace g2p {
namespace {
#define QUOTES u"'\"”“`‘´’‚,„»«「」『』（）〔〕【】《》〈〉〈〉⟦⟧"
constexpr View kQuotes = QUOTES, kMarks = u"…,:;!?¿؟¡()[]{}<>_#*&。？！，、；：～·।،۔؛٪" QUOTES, kPrefixes = u"§%=—–", kCurrency = u"$£€¥฿₽﷼₴₠₡₢₣₤₥₦₧₨₩₪₫₭₮₯₰₱₲₳₵₶₷₸₹₺₻₼₾₿";
constexpr View kUnits[] = {u"US$", u"C$", u"A$", u"km", u"km²", u"km³", u"m", u"m²", u"m³", u"dm", u"dm²", u"dm³", u"cm", u"cm²", u"cm³", u"mm", u"mm²", u"mm³", u"ha", u"µm", u"nm", u"yd", u"in", u"ft", u"kg", u"g", u"mg", u"µg", u"t", u"lb", u"oz",
  u"m/s", u"km/h", u"kmh", u"mph", u"hPa", u"Pa", u"mbar", u"mb", u"MB", u"kb", u"KB", u"gb", u"GB", u"tb", u"TB", u"T", u"G", u"M", u"K", u"%"};
constexpr size_t kMaxUrl = 1000, kMaxJoin = 12;

bool ascii_digit(char32_t c) { return c - '0' < 10u; }
size_t dots(View s, size_t i) { size_t n = 0; while (i + n < s.size() && s[i + n] == '.') n++; return n; }

// ---- spaCy's URL_PATTERN by hand, with "a lower-case letter" for its list of scripts in the top-level domain ----
bool url_letter(View s, size_t i) {   // [A-Za-z0-9\u00a1-\uffff]
  const char16_t c = s[i]; if (c < 128) return is_letter_or_digit(c);
  return c >= 0xA1 && code_point(s, i).size == 1 && !(i > 0 && code_point_before(s, i + 1).size == 2);
}
bool url_end(View s) {                // (?::\d{2,5})?(?:[/?#]\S*)?$
  size_t i = 0; if (!s.empty() && s[0] == ':') { i = 1; while (i < s.size() && ascii_digit(s[i])) i++; if (i < 3 || i > 6) return false; }
  return i == s.size() || s[i] == '/' || s[i] == '?' || s[i] == '#';
}
bool url_ip(View s) {
  int v[4]; size_t i = 0;
  for (int k = 0; k < 4; k++) {
    if (k && (i >= s.size() || s[i++] != '.')) return false;
    const size_t from = i; int x = 0; while (i < s.size() && ascii_digit(s[i]) && i - from < 4) x = 10 * x + (s[i++] - '0');
    const size_t n = i - from; if (n < 1 || n > 3 || x > 255 || (n == 3 && s[from] == '0')) return false;
    if ((k == 0 || k == 3) && s[from] == '0') return false;
    v[k] = x;
  }
  if (v[0] > 223 || v[3] > 254 || v[0] == 10 || v[0] == 127 || (v[0] == 169 && v[1] == 254) || (v[0] == 192 && v[1] == 168) || (v[0] == 172 && v[1] >= 16 && v[1] <= 31)) return false;
  return url_end(s.substr(i));
}
bool url_domain(View s) {
  for (size_t i = 0;;) {
    size_t e = i; while (e < s.size() && (url_letter(s, e) || s[e] == '_' || s[e] == '-')) e++;
    if (e == i || e - i > 64 || e >= s.size() || s[e] != '.' || !url_letter(s, i) || !url_letter(s, e - 1)) return false;
    i = e + 1;
    size_t t = i; int n = 0; while (t < s.size()) { const CodePoint c = code_point(s, t); const Class k = class_of(c.c); if (k != kLower && k != kOtherLetter) break; t += c.size; n++; }
    if (n >= 2 && n <= 63 && url_end(s.substr(t))) return true;
  }
}
bool url_host(View s) { return url_ip(s) || url_domain(s); }
bool url_user(View s) {               // (?:\S+(?::\S*)?@)? and the host
  if (url_host(s)) return true;
  for (size_t i = 1; i < s.size(); i++) if (s[i] == '@' && url_host(s.substr(i + 1))) return true;
  return false;
}
bool is_url(View s) {
  if (url_user(s)) return true;
  size_t i = 0; while (i < s.size() && (s[i] == '_' || s[i] == '+' || s[i] == '-' || s[i] == '.' || (s[i] < 128 && is_letter_or_digit(s[i])))) i++;
  return i >= 2 && s.substr(i, 3) == u"://" && url_user(s.substr(i + 3));
}
}  // namespace

Tokenizer::Tokenizer(const Data& d) : rules_(d.section("rules")), joins_(d.section("joins")), norms_(d.section("norms")), alpha_(d.section("chars.alpha")), lower_(d.section("chars.lower")), upper_(d.section("chars.upper")), icons_(d.section("chars.icons")) {}

std::vector<Token> Tokenizer::tokenize(View text) const {
  std::vector<Token> out; if (text.empty()) return out;
  out.reserve(text.size() / 4 + 4); size_t start = 0; bool in_space = is_space(text[0]);
  for (size_t i = 0; i < text.size(); i++) {
    if (is_space(text[i]) == in_space) continue;
    if (start < i) piece(text, start, i, out);
    if (text[i] == ' ') { out.back().space = true; start = i + 1; } else start = i;
    in_space = !in_space;
  }
  if (start < text.size()) { piece(text, start, text.size(), out); out.back().space = text.back() == ' ' && !in_space; }
  rejoin(text, out);
  return out;
}

Token Tokenizer::token(View all, size_t from, size_t to) const { const View t = all.substr(from, to - from); auto n = norms_.get(t); return {t, int(from), n ? std::move(*n) : lower(t)}; }

// Adds the tokens of the exception all[from, to), if it is one.
bool Tokenizer::exception(View all, size_t from, size_t to, std::vector<Token>& out) const {
  const auto rule = rules_.get(all.substr(from, to - from)); if (!rule) return false;
  for (size_t i = 0; i < rule->size() && from < to;) {        // each token: its length + 32, its norm, a line break
    const size_t end = std::min(rule->find(u'\n', i), rule->size()), next = std::min(to, from + std::max(1, (*rule)[i] - 32));
    if (end == i) { i++; continue; }
    if (end > i + 1) out.push_back({all.substr(from, next - from), int(from), rule->substr(i + 1, end - i - 1)}); else out.push_back(token(all, from, next));
    from = next; i = end + 1;
  }
  return true;
}

// Tokens of all[begin, end), which has no spaces (or only spaces).
void Tokenizer::piece(View all, size_t begin, size_t end, std::vector<Token>& out) const {
  if (exception(all, begin, end, out)) return;
  size_t from = begin, to = end; std::vector<size_t> ends;    // where each peeled-off suffix starts, outermost first
  while (from < to) {
    const View s = all.substr(from, to - from);
    if ((from > begin || to < end) && rules_.has(s)) break;
    const size_t pre = prefix(s);
    if (pre && pre < s.size() && rules_.has(s.substr(pre))) { out.push_back(token(all, from, from + pre)); from += pre; break; }
    const size_t suf = pre < s.size() ? suffix(s.substr(pre)) : 0;
    if (suf && suf < s.size() && rules_.has(s.substr(0, s.size() - suf))) { to -= suf; ends.push_back(to); break; }
    if (!pre && !suf) break;
    if (pre) out.push_back(token(all, from, from + pre));
    from += pre; if (suf) { to -= suf; ends.push_back(to); }
  }
  if (from < to) middle(all, from, to, out);
  for (size_t i = ends.size(); i-- > 0;) out.push_back(token(all, ends[i], i ? ends[i - 1] : end));
}

void Tokenizer::middle(View all, size_t from, size_t to, std::vector<Token>& out) const {
  if (exception(all, from, to, out)) return;
  const View s = all.substr(from, to - from); const size_t dot = s.find(u'.');
  if (s.size() >= 4 && s.size() <= kMaxUrl && dot != View::npos && dot > 0 && is_url(s)) { out.push_back(token(all, from, to)); return; }
  size_t start = 0;
  for (size_t i = 0; i < s.size();) {
    const size_t n = infix(s, i); if (!n) { i++; continue; }
    if (i) { if (i > start) out.push_back(token(all, from + start, from + i)); out.push_back(token(all, from + i, from + i + n)); start = i + n; }
    i += n;
  }
  if (start < s.size()) out.push_back(token(all, from + start, to));
}

// Length of the punctuation at the start of s that is a token of its own, or 0.
int Tokenizer::prefix(View s) const {
  const auto [c, size] = code_point(s, 0);
  if (c - 'a' < 26u) return 0;
  if (c == '+') return s.size() > 1 && ascii_digit(s[1]) ? 0 : 1;
  if (c == '.') { const size_t n = dots(s, 0); return n > 1 ? int(n) : 0; }
  if (c == 'U' && s.substr(0, 3) == u"US$") return 3;
  if ((c == 'C' || c == 'A') && s.size() > 1 && s[1] == '$') return 2;
  if (contains(kMarks, c) || contains(kPrefixes, c) || contains(kCurrency, c)) return 1;
  return is_icon(c) ? size : 0;
}

// Length of the longest suffix of s that is a token of its own, or 0.
int Tokenizer::suffix(View s) const {
  const size_t n = s.size(); const auto [c, size] = code_point_before(s, n); const char16_t before = n > 1 ? s[n - 2] : u' ';
  if (c == '.') {
    size_t k = 0; while (k < n && s[n - 1 - k] == '.') k++;
    if (k > 1) return int(k);
    if (n == 1) return 0;
    const CodePoint b = code_point_before(s, n - 1);
    if (ascii_digit(b.c) || lower_.has(b.c) || contains(kMarks, b.c) || contains(u"%²-+|:?", b.c)) return 1;
    if (n > 2 && upper_.has(b.c) && size_t(b.size) < n - 1 && upper_.has(code_point_before(s, n - 1 - b.size).c)) return 1;
    return n > 2 && s[n - 3] == u'°' && contains(u"FfCcKk", b.c) ? 1 : 0;
  }
  if (c == u'…' && before == u'…') return 2;
  if ((c == 's' || c == 'S') && (before == '\'' || before == u'’')) return 2;
  for (size_t k = std::min<size_t>(5, n - 1); k; k--) if (ascii_digit(s[n - k - 1]) && std::find(std::begin(kUnits), std::end(kUnits), s.substr(n - k)) != std::end(kUnits)) return int(k);
  if (n > 1 && ascii_digit(before) && (c == '+' || contains(kCurrency, c))) return 1;
  if (contains(kMarks, c) || c == u'—' || c == u'–') return 1;
  return is_icon(c) ? size : 0;
}

// Length of the infix that starts at i, or 0.
int Tokenizer::infix(View s, size_t i) const {
  const char16_t c = s[i]; if (c < 128 && is_letter_or_digit(c)) return 0;
  constexpr char32_t kNothing = 0xFFFFFFFF; const CodePoint here = code_point(s, i); const char32_t before = i ? code_point_before(s, i).c : kNothing;
  const auto after = [&](size_t n) { return i + n < s.size() ? code_point(s, i + n).c : kNothing; };
  if (c == '.') { const size_t n = dots(s, i); if (n > 1) return int(n); const char32_t next = after(1); return (lower_.has(before) || contains(kQuotes, before)) && (upper_.has(next) || contains(kQuotes, next)) ? 1 : 0; }
  if (c == u'…') return 1;
  if (is_icon(here.c)) return here.size;
  if (contains(u"+-*^", c) && ascii_digit(before) && (ascii_digit(after(1)) || after(1) == '-')) return 1;
  if (before == kNothing) return 0;
  if (c == ',') return alpha_.has(before) && alpha_.has(after(1)) ? 1 : 0;
  const bool word_before = alpha_.has(before) || ascii_digit(before);
  if (contains(u":<>=/", c)) return word_before && alpha_.has(after(1)) ? 1 : 0;
  if (!word_before) return 0;
  if (c == '-') { for (size_t n = 1; n <= 3 && i + n <= s.size() && s[i + n - 1] == '-'; n++) if (alpha_.has(after(n))) return int(n); }
  if (c == u'–' || c == u'—' || c == '~') { if (alpha_.has(after(1))) return 1; if (c == u'—' && after(1) == u'—' && alpha_.has(after(2))) return 2; }
  return 0;
}

// Puts back together exceptions that were split at punctuation (the ":)" of "hello:)"), longest first.
void Tokenizer::rejoin(View all, std::vector<Token>& t) const {
  std::vector<Token> out; out.reserve(t.size());
  for (size_t i = 0; i < t.size();) {
    size_t n = 0; const size_t start = size_t(t[i].start);
    if (t[i].text.size() <= kMaxJoin && !t[i].space) {
      size_t length = t[i].text.size();
      for (size_t j = i + 1; j < t.size() && length + t[j].text.size() <= kMaxJoin; j++) {
        length += t[j].text.size();
        if (const auto sizes = joins_.get(all.substr(start, length)); sizes && sizes->size() == j - i + 1) { bool same = true; for (size_t k = 0; k < sizes->size(); k++) same = same && (*sizes)[k] == t[i + k].text.size(); if (same) n = j - i + 1; }
        if (t[j].space) break;
      }
    }
    if (n) { const size_t end = size_t(t[i + n - 1].start) + t[i + n - 1].text.size(); exception(all, start, end, out); out.back().space = t[i + n - 1].space; i += n; }
    else out.push_back(std::move(t[i++]));
  }
  t = std::move(out);
}

}  // namespace g2p
