// SPDX-License-Identifier: AGPL-3.0-or-later
// English text to the phoneme ids of the Paradee voice, the way misaki and spaCy (which made the voice's training data) do it. Ported from
// misaki (https://github.com/hexgrad/misaki, misaki/en.py 0.9.4), Copyright hexgrad, and Paradee (https://github.com/sahilmahendrakar/paradee,
// paradee/g2p.py), both Apache License 2.0.
#include "g2p.h"
#include "../include/paradee_g2p.h"
#include "../include/paradee_tts.h"
#include <algorithm>
#include <new>

namespace g2p {
namespace {
constexpr int kSpaceId = 16, kLastPauseId = 10;       // ids of the space and of ; : , . ! ? — … (1 to 10) in Paradee's vocabulary
constexpr int kMaxGuesses = 1000;                     // unknown words and numbers inside words read in one call, about a second's work
constexpr View kSpoken = u";:,.!?—…\"“”", kPauses = u";:,.!?—…", kJunk = u"',-._‘’/", kConsonants = u"bdfhjklmnpstvwzðŋɡɹɾʃʒʤʧθ";
constexpr View kLong = u"AIOQWYʤʧ";                   // diphthongs and affricates count twice when stresses are compared
using Tag = std::string_view;

bool is_quote(char32_t c) { return c == '\'' || c == u'‘' || c == u'’'; }
bool is_currency(View s) { return s == u"$" || s == u"£" || s == u"€"; }
bool is_punctuation(Tag t) { return t == "." || t == "," || t == "-LRB-" || t == "-RRB-" || t == "``" || t == "\"\"" || t == "''" || t == ":" || t == "$" || t == "#" || t == "NFP"; }
bool all_in(View s, View set) { return s.find_first_not_of(set) == View::npos; }
template <class F> bool any(View s, F f) { return std::any_of(s.begin(), s.end(), f); }
// Punctuation, symbols, spaces and zero-width characters, one UTF-16 unit at a time.
bool is_edge(char16_t c) { const Class k = class_of(c); return k == kPunctuation || k == kSymbol || k == kSeparator || (c >= 0xD800 && c < 0xE000) || c == 0x200B || c == 0x200C || c == 0x200D || c == 0xFEFF; }

// misaki's SUBTOKEN_REGEX by hand: the length of the part of s that starts at i, or 0 if nothing does. Parts are runs of capitals and small
// letters, numbers, dashes, quotes and single symbols.
size_t part_at(View s, size_t i) {
  const auto at = [&](size_t k) { return k < s.size() ? code_point(s, k) : CodePoint{0, 0}; };
  const auto quotes = [&] { size_t k = i; while (k < s.size() && is_quote(s[k])) k++; return k - i; };
  const auto [c, n] = at(i); const Class k = class_of(c);
  if (i == 0 && is_quote(c)) return quotes();
  if (k == kUpper) { const CodePoint b = at(i + n); if (b.size && class_of(b.c) == kUpper) { const CodePoint d = at(i + n + b.size); if (d.size && class_of(d.c) == kLower) return size_t(n); } }
  {                                                     // (?:^-)?(?:\d?[,.]?\d)+
    size_t p = i + (i == 0 && c == '-'), from = p;
    for (;;) { CodePoint d = at(p); size_t q = p; if (d.c == ',' || d.c == '.') { q++; d = at(q); } if (!d.size || !is_digit(d.c)) break; p = q + size_t(d.size); }
    if (p > from) return p - i;
  }
  if (c == '-' || c == '_') { size_t p = i; while (p < s.size() && (s[p] == '-' || s[p] == '_')) p++; return p - i; }
  if (is_quote(c)) { const size_t q = quotes(); return q >= 2 || i + q == s.size() ? q : 0; }
  if (is_letter(c)) {
    size_t run = i; while (run < s.size()) { const CodePoint d = at(run); if (!is_letter(d.c)) break; run += size_t(d.size); }
    const auto pairs = [&](size_t p, auto stop) { for (;;) { if (stop(p)) return p; if (p >= s.size() || !is_quote(s[p])) return size_t(0); const CodePoint d = at(p + 1); if (!d.size || !is_letter(d.c)) return size_t(0); p += 1 + size_t(d.size); } };
    size_t found = 0;                                   // up to the first small letter with a capital after it
    const auto turn = [&](size_t p) { const CodePoint a = at(p); if (!a.size || class_of(a.c) != kLower) return false; const CodePoint b = at(p + size_t(a.size)); if (!b.size || class_of(b.c) != kUpper) return false; found = p + size_t(a.size); return true; };
    for (size_t p = i; p < run && !found; p += size_t(at(p).size)) turn(p);
    if (!found) pairs(run, turn);
    if (found) return found - i;
    size_t p = run; while (p < s.size() && is_quote(s[p])) { const CodePoint d = at(p + 1); if (!d.size || !is_letter(d.c)) break; p += 1 + size_t(d.size); }
    return p - i;
  }
  return size_t(n);
}

int weight(View s) { int w = 0; for (char16_t c : s) w += lower(char32_t(c)) == char32_t(c) ? 1 : 2; return w; }
int sound_weight(View s) { int w = 0; for (char16_t c : s) w += contains(kLong, c) ? 2 : 1; return w; }
}  // namespace

struct Phonemizer::Piece {   // a word or punctuation mark, or part of a word
  View text; int start; Tag tag; bool space;
  bool said = false; Str phonemes = {};               // said: phonemes is set, if only to nothing
  bool head = true, to = false, space_before = false; char16_t currency = 0;   // to: a 2 between letters, read "to"
  void say(Str p) { phonemes = std::move(p); said = true; }
};

// Reads one text. exact: do as misaki does even where it is wrong.
struct Phonemizer::Reader {
  using Run = std::pair<size_t, size_t>;               // pieces [first, second)
  const Phonemizer& g; const Voice& voice; bool british; View all; int* guesses; std::vector<Piece> pieces; std::vector<Run> words;

  // Tags that would make misaki drop digits, or read the letter A as the article.
  static void correct(const std::vector<Token>& tokens, std::vector<Tag>& tags) {
    const bool shouting = std::none_of(tokens.begin(), tokens.end(), [](const Token& t) { return any(t.text, [](char16_t c) { return class_of(c) == kLower || c == u'ª' || c == u'º'; }); });
    const auto letter = [&](size_t i) { return i < tokens.size() && tokens[i].text.size() == 1 && tokens[i].text[0] - 'A' < 26u && tokens[i].text[0] >= 'A'; };
    for (size_t i = 0; i < tokens.size(); i++) {
      const View t = tokens[i].text;
      if (is_punctuation(tags[i]) && tags[i] != "$" && any(t, [](char16_t c) { return is_letter_or_digit(c); })) tags[i] = is_digit(t[0]) ? "CD" : "NN";
      if (!shouting && (t == u"US" || t == u"ID" || t == u"ETA")) tags[i] = "NNP";      // in capitals US may be "us"
      if (t == u"A" && tags[i] == "DT" && ((i && letter(i - 1)) || letter(i + 1) || (i && (i + 1 == tokens.size() || contains(u".,;:!?)", tokens[i + 1].text[0]))))) tags[i] = "NN";
    }
  }

  void read(View text, bool guess, bool exact) {
    all = text; const std::vector<Token> tokens = g.tokenizer_.tokenize(text); if (tokens.empty()) return;
    std::vector<Tag> tags; tags.reserve(tokens.size()); for (int i : g.tagger_.run(tokens)) tags.push_back(g.tagger_.label(i));
    if (!exact) correct(tokens, tags);
    split(tokens, tags);
    Context ctx;
    for (size_t w = words.size(); w-- > 0;) {
      const auto [first, last] = words[w];
      if (last - first > 1) { ctx = read_parts(first, last, ctx, guess); continue; }
      Piece& p = pieces[first];
      if (!p.said) { if (auto s = pronounce(p, ctx)) p.say(std::move(*s)); else if (guess) p.say(fallback(p.text)); }
      ctx = after(ctx, p.phonemes, p);
    }
    std::vector<Piece> whole; whole.reserve(words.size());
    for (const auto [first, last] : words) {
      whole.push_back(last - first > 1 ? merge(first, last) : std::move(pieces[first]));
      for (char16_t& c : whole.back().phonemes) c = c == u'ɾ' ? u'T' : c == u'ʔ' ? u't' : c;
    }
    pieces = std::move(whole);
  }

  std::optional<Str> pronounce(const Piece& p, Context ctx) const { return voice.lexicon.pronounce(p.to ? View(u"to") : p.text, p.tag, p.currency, p.head, ctx); }

  // Splits tokens further ("iPhone12" into i, Phone, 12) and groups the parts that have no space between them.
  void split(const std::vector<Token>& tokens, const std::vector<Tag>& tags) {
    bool open = false; char16_t currency = 0;          // open: the last word can take more parts
    for (size_t i = 0; i < tokens.size(); i++) {
      const Tag tag = tags[i]; const View t = tokens[i].text; const size_t base = pieces.size(); std::vector<Piece> parts;
      for (size_t k = 0; k < t.size();) { const size_t n = part_at(t, k); if (n) parts.push_back({t.substr(k, n), tokens[i].start + int(k), tag, false}); k += n ? n : size_t(code_point(t, k).size); }
      if (parts.empty()) parts.push_back({t, tokens[i].start, tag, false});
      parts.back().space = tokens[i].space;
      for (size_t j = 0; j < parts.size(); j++) {
        Piece& p = parts[j];
        if (tag == "$" && is_currency(p.text)) { currency = p.text[0]; p.say({}); }
        else if (tag == ":" && (p.text == u"-" || p.text == u"–")) p.say(u"—");
        else if (is_punctuation(tag) && any(p.text, [](char16_t c) { return lower(char32_t(c)) - 'a' >= 26u; })) {
          Str s; if (tag == "-LRB-") s = u"("; else if (tag == "-RRB-") s = u")"; else if (tag == "``") s = u"“"; else if (tag == "''") s = u"”"; else for (char16_t c : p.text) if (contains(kSpoken, c)) s += c;
          p.say(std::move(s));
        } else if (currency) { if (tag != "CD") currency = 0; else if (j + 1 == parts.size() && (i + 1 == tokens.size() || tags[i + 1] != "CD")) p.currency = currency; }
        else if (j && j + 1 < parts.size() && p.text == u"2" && is_letter(parts[j - 1].text.back()) && is_letter(parts[j + 1].text[0])) p.to = true;
        const size_t at = base + j;
        if (p.to || p.said) { words.push_back({at, at + 1}); open = false; }
        else if (open && !(j ? parts[j - 1] : pieces[at - 1]).space) { p.head = false; words.back().second = at + 1; }
        else { words.push_back({at, at + 1}); open = !p.space; }
      }
      std::move(parts.begin(), parts.end(), std::back_inserter(pieces));
    }
  }

  // Reads a word of several parts: the longest runs of parts the lexicon knows, from the right.
  Context read_parts(size_t first, size_t last, Context ctx, bool guess) {
    size_t right = last; Starts starts = longest(first, right); size_t left = starts.pop();
    while (left < right) {
      std::optional<Str> ps; Piece whole = merge(left, right); if (!whole.said && std::none_of(&pieces[left], &pieces[right - 1] + 1, [](const Piece& p) { return p.to || p.said; })) ps = pronounce(whole, ctx);
      if (ps) { for (size_t k = left; k < right; k++) pieces[k].say({}); ctx = after(ctx, *ps, whole); pieces[left].say(std::move(*ps)); right = left; if (first < right) left = (starts = longest(first, right)).pop(); }
      else if (left + 1 < right) left = starts.pop();
      else {
        Piece& p = pieces[--right];
        if (!p.said) { if (all_in(p.text, kJunk)) p.say({}); else if (guess) { const Str s = fallback(merge(first, last).text); for (size_t k = first; k < last; k++) pieces[k].say({}); pieces[first].say(s); return ctx; } }
        if (first < right) left = (starts = longest(first, right)).pop(); else break;
      }
    }
    balance(first, last);
    return ctx;
  }

  // Where runs that end at `right` may start, longest first. The lexicon has no long words, only long numbers and initials ("1,2,3",
  // "a.b.c"), so of the runs over kLongestWord letters only the longest of these two kinds is tried.
  struct Starts { size_t numbers, initials, near; size_t pop() { const size_t s = std::min({numbers, initials, near}); if (numbers == s) numbers = size_t(-1); if (initials == s) initials = size_t(-1); if (near == s) near++; return s; } };
  Starts longest(size_t first, size_t right) const {
    size_t near = right - 1, length = pieces[near].text.size(); while (near > first && length + pieces[near - 1].text.size() <= size_t(Lexicon::kLongestWord)) length += pieces[--near].text.size();
    if (near == first) return {near, near, near};
    const auto reach = [&](size_t from, auto fits) { while (from > first && !any(pieces[from - 1].text, [&](char16_t c) { return !fits(c); })) from--; return from; };
    size_t end = right; while (end > first && right - end < 3 && !any(pieces[end - 1].text, [](char16_t c) { return !(is_quote(c) || c - 'a' < 26u); })) end--;
    const size_t numbers = reach(end, [](char16_t c) { return is_digit(c) || c >= 128 || c == ',' || c == '.' || c == '-'; }), initials = reach(right, [](char16_t c) { return is_letter(c) || is_quote(c) || c >= 128 || c == '.'; });
    return {numbers < near ? numbers : near, initials < near ? initials : near, near};
  }

  // Decides on spaces between the parts of a word and keeps at most half of its main stresses.
  void balance(size_t first, size_t last) {
    bool spaced = false, kinds[3] = {}; for (size_t k = first; k < last; k++) for (char16_t c : pieces[k].text) { spaced |= c == ' ' || c == '/'; if (!contains(kJunk, c)) kinds[is_letter(c) ? 0 : c - '0' < 10u ? 1 : 2] = true; }
    spaced |= kinds[0] + kinds[1] + kinds[2] > 1;
    for (size_t k = first; k < last; k++) {
      Piece& p = pieces[k];
      if (!p.said) { if (k + 1 == last && p.text.size() == 1 && contains(kPauses, p.text[0])) p.say(Str(p.text)); else if (all_in(p.text, kJunk)) p.say({}); } else if (k > first) p.space_before = spaced;
    }
    if (spaced) return;
    std::vector<Piece*> said; for (size_t k = first; k < last; k++) if (!pieces[k].phonemes.empty()) said.push_back(&pieces[k]);
    const auto soften = [](Piece* p) { p->phonemes = stressed(p->phonemes, -0.5f); }; const auto main = [](const Piece* p) { return contains(p->phonemes, kPrimary); };
    if (said.size() == 2 && said[0]->text.size() == 1) return soften(said[1]);
    if (said.size() < 2 || size_t(std::count_if(said.begin(), said.end(), main)) <= (said.size() + 1) / 2) return;
    std::stable_sort(said.begin(), said.end(), [&](const Piece* a, const Piece* b) { const bool x = main(a), y = main(b); return x != y ? y : sound_weight(a->phonemes) < sound_weight(b->phonemes); });
    said.resize(said.size() / 2); for (Piece* p : said) soften(p);
  }

  // The parts [first, last) as one piece. They follow each other in the text, but misaki skips some characters ("5'6"), and so does the text here.
  Piece merge(size_t first, size_t last) {
    const Piece &a = pieces[first], &z = pieces[last - 1]; if (last - first == 1 && !a.to) return a;
    size_t length = 0, best = first; int most = -1; Piece out{{}, a.start, {}, z.space}; bool said = false;
    for (size_t k = first; k < last; k++) { const Piece& p = pieces[k]; length += p.text.size() + (p.space && k + 1 < last); const int w = weight(p.text); if (w > most) { most = w; best = k; } out.currency = std::max(out.currency, p.currency); said |= p.said; }
    out.tag = pieces[best].tag; out.head = a.head; out.space_before = a.space_before;
    const size_t span = size_t(z.start) + z.text.size() - size_t(a.start);
    if (span == length) out.text = all.substr(size_t(a.start), span);
    else { Str s; for (size_t k = first; k < last; k++) { s += pieces[k].text; if (pieces[k].space && k + 1 < last) s += ' '; } joined.push_back(std::make_unique<Str>(std::move(s))); out.text = *joined.back(); }
    if (said) { Str ps; for (size_t k = first; k < last; k++) { const Piece& p = pieces[k]; if (p.space_before && !ps.empty() && ps.back() != ' ' && !p.phonemes.empty()) ps += ' '; ps += p.phonemes; } out.say(std::move(ps)); }
    return out;
  }
  std::vector<std::unique_ptr<Str>> joined;            // texts of merged pieces that are not in one stretch of the input

  static Context after(Context ctx, View ps, const Piece& p) {
    for (char16_t c : ps) { if (contains(kPauses, c)) ctx.next = Next::kPause; else if (contains(kVowels, c)) ctx.next = Next::kVowel; else if (contains(kConsonants, c)) ctx.next = Next::kConsonant; else continue; break; }
    ctx.to = p.text == u"to" || p.text == u"To" || (p.text == u"TO" && (p.tag == "TO" || p.tag == "IN")); return ctx;
  }

  // Paradee's reading of a word misaki has no entry for; punctuation around it is kept, digits are read as numbers.
  Str fallback(View text) const {
    Str out; bool first = true;
    for (size_t b = 0; b <= text.size();) {
      size_t e = b; while (e < text.size() && !is_space(text[e])) e++;
      const View piece = text.substr(b, e - b); b = e + 1; size_t from = 0, to = piece.size(); while (from < to && is_edge(piece[from])) from++;
      while (to > from && is_edge(piece[to - 1])) to--;
      if (!any(piece.substr(from, to - from), [](char16_t c) { return is_letter_or_digit(c); })) continue;
      if (!first) out += ' ';
      first = false; out += piece.substr(0, from); bool inner = false;
      for (size_t i = from; i < to;) {
        size_t j = i + 1; const bool digits = is_digit(piece[i]); while (j < to && is_digit(piece[j]) == digits) j++;
        View part = piece.substr(i, j - i); i = j; Str said;
        if (digits) { if (--*guesses < 0) continue; Reader r{g, voice, british, {}, guesses, {}, {}, {}}; r.read(part, false, true); said = r.said(); }
        else {
          const auto edge = [](char16_t c) { return contains(u"-.,/:'", c); }; while (!part.empty() && edge(part.front())) part.remove_prefix(1);
          while (!part.empty() && edge(part.back())) part.remove_suffix(1);
          if (!any(part, [](char16_t c) { return is_letter_or_digit(c); })) continue;
          said = name(part);
        }
        if (inner) out += ' ';
        inner = true; out += said;
      }
      out += piece.substr(to);
    }
    return out;
  }
  Str name(View w) const { if (auto s = voice.names.get(w)) return *s; if (*guesses <= 0) return {}; --*guesses; return g.unknown_.phonemes(w, british); }

  Str said() const { Str s; for (const Piece& p : pieces) { s += p.phonemes; if (p.space) s += ' '; } return s; }
};

Phonemizer::Phonemizer(std::unique_ptr<Data> data) : data_(std::move(data)), tokenizer_(*data_), tagger_(*data_), unknown_(*data_) {
  for (int b = 0; b < 2; b++) if (data_->section(b ? "gb.gold" : "us.gold").n) voices_[b].reset(new Voice{Lexicon(*data_, b), StringTable(data_->section(b ? "gb.names" : "us.names"))});
  const Bytes v = data_->section("tokens"); for (size_t i = 0; i + 4 <= v.n; i += 4) vocabulary_.push_back(uint32_t(v.u16(i)) << 16 | v.u16(i + 2));
  std::sort(vocabulary_.begin(), vocabulary_.end());
}

std::unique_ptr<Phonemizer> Phonemizer::make(std::unique_ptr<Data> data) {
  std::unique_ptr<Phonemizer> g(new Phonemizer(std::move(data))); if (!g->tagger_.ok() || !g->unknown_.ok() || !g->voices_[0] || g->vocabulary_.empty()) return nullptr; else return g;
}

Str Phonemizer::misaki(View text, bool british) const {
  while (!text.empty() && is_space(text[0])) text.remove_prefix(1);
  int guesses = kMaxGuesses; Reader r{*this, *voices_[british], british, {}, &guesses, {}, {}, {}}; r.read(text, true, true); return r.said();
}

Result Phonemizer::phonemize(View input, bool british) const {
  Str text(input); int guesses = kMaxGuesses;          // the tagger takes the curly apostrophe of "John’s" for a closing quote
  for (size_t i = 1; i + 1 < text.size(); i++) if ((input[i] == u'’' || input[i] == u'ʼ') && is_letter(code_point_before(input, i).c) && is_letter(code_point(input, i + 1).c)) text[i] = '\'';
  Reader r{*this, *voices_[british], british, {}, &guesses, {}, {}, {}}; r.read(text, true, false);
  Result out; out.ids.reserve(text.size() + 8); out.ids.push_back(0); int lead = -1;   // where unspoken text right before a word starts, such as the $ of $5
  const auto id = [&](char16_t c) { const auto i = std::lower_bound(vocabulary_.begin(), vocabulary_.end(), uint32_t(c) << 16); return i != vocabulary_.end() && *i >> 16 == c ? int(*i & 0xFFFF) : -1; };
  const auto add = [&](char16_t c, int i) { out.ids.push_back(i); out.text += c; };
  for (const Piece& p : r.pieces) {
    const int first = int(out.ids.size()); for (char16_t c : p.phonemes) if (const int i = id(c); i >= 0) add(c, i);
    const int last = int(out.ids.size());
    if (last > first && any(p.text, [](char16_t c) { return is_letter_or_digit(c); })) { out.words.push_back({lead >= 0 ? lead : p.start, p.start + int(p.text.size()), first, last}); lead = -1; }
    else lead = last == first && !p.space ? (lead >= 0 ? lead : p.start) : -1;
    if (p.space && last > 1 && out.ids.back() != kSpaceId) add(' ', kSpaceId);
  }
  while (out.ids.size() > 1 && out.ids.back() == kSpaceId) { out.ids.pop_back(); out.text.pop_back(); }
  size_t e = text.size(); while (e && (class_of(text[e - 1]) == kSeparator || (text[e - 1] < 128 && is_space(text[e - 1])) || contains(u"\"'”’)]", text[e - 1]))) e--;
  if (e && contains(u".!?…", text[e - 1]) && out.ids.size() > 1 && !(out.ids.back() >= 1 && out.ids.back() <= kLastPauseId)) add(text[e - 1], id(text[e - 1]));   // "Seat 14C." loses its stop inside the last word
  out.ids.push_back(0);
  return out;
}

}  // namespace g2p

// ---- C interface ----
struct paradee_g2p { std::unique_ptr<g2p::Phonemizer> p; };

namespace {
struct Phonemes { paradee_phonemes view; std::vector<int32_t> ids; std::vector<paradee_word> words; };

template <class Open> paradee_g2p* load(Open open, int* error) {
  int code = PARADEE_ERR_FILE; paradee_g2p* out = nullptr;
  try { auto d = std::make_unique<g2p::Data>(); if (open(*d)) if (auto p = g2p::Phonemizer::make(std::move(d))) { out = new paradee_g2p{std::move(p)}; code = PARADEE_OK; } } catch (const std::exception&) { code = PARADEE_ERR_MEMORY; }
  if (error) *error = code;
  return out;
}
}  // namespace

extern "C" {
paradee_g2p* paradee_g2p_load(const char* path, int* error) { return load([&](g2p::Data& d) { return d.open(path); }, error); }
paradee_g2p* paradee_g2p_load_fd(int fd, int64_t offset, int64_t length, int* error) { return load([&](g2p::Data& d) { return d.open_fd(fd, offset, length); }, error); }
void paradee_g2p_free(paradee_g2p* g) { delete g; }

const paradee_phonemes* paradee_phonemize(const paradee_g2p* g, const uint16_t* text, int32_t length, int british, int* error) {
  int code = PARADEE_OK; Phonemes* out = nullptr;
  if (!g || length < 0 || (length && !text) || (british && !g->p->british())) code = PARADEE_ERR_ARGUMENT;
  else try {
    g2p::Result r = g->p->phonemize(g2p::Str(text, text + length), british != 0); auto o = std::make_unique<Phonemes>(); o->ids = std::move(r.ids); o->words.reserve(r.words.size());
    for (const g2p::Word& w : r.words) o->words.push_back({w.start, w.end, w.first_id, w.end_id});
    o->view = {o->ids.data(), int32_t(o->ids.size()), o->words.data(), int32_t(o->words.size())}; out = o.release();
  } catch (const std::exception&) { code = PARADEE_ERR_MEMORY; }
  if (error) *error = code;
  return out ? &out->view : nullptr;
}
void paradee_phonemes_free(const paradee_phonemes* p) { delete (const Phonemes*)p; }
}
