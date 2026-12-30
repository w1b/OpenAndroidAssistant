// SPDX-License-Identifier: AGPL-3.0-or-later
// misaki's English pronunciation rules (https://github.com/hexgrad/misaki, misaki/en.py 0.9.4, Copyright hexgrad, Apache License 2.0): a
// hand-checked and a larger machine-made word list, the endings -s, -ed and -ing, words that change with their part of speech or with what
// follows (a, the, to, used, read), initials, symbols and numbers. Changes: C++, no confidence ratings, no markup for stress and number style.
#include "g2p.h"
#include <algorithm>

namespace g2p {
namespace {
using Tags = std::string_view;
constexpr char16_t kMany = 1, kDefault = 2;   // marks an entry with several pronunciations (and a missing one inside it); the tag DEFAULT
constexpr Tags kTags[] = {"DEFAULT", "None", "VERB", "NOUN", "ADJ", "ADV", "DT", "VBD", "VBN", "VBP"};   // stored as 2 + index
constexpr View kFlapAfter = u"AIOWYiuæɑəɛɪɹʊʌ";    // American t becomes a flap after these

bool starts(Tags s, Tags with) { return s.substr(0, with.size()) == with; }
bool ends(View s, View with) { return s.size() >= with.size() && s.substr(s.size() - with.size()) == with; }
bool ascii_lower(char16_t c) { return c - 'a' < 26u; }
bool ascii_upper(char16_t c) { return c - 'A' < 26u; }
bool digit(char16_t c) { return c - '0' < 10u; }
View drop(View s, size_t n) { return s.substr(0, s.size() - n); }
Str to_lower(View s) { Str o(s); for (char16_t& c : o) if (ascii_upper(c)) c += 32; return o; }
bool no_lower(View s) { return std::none_of(s.begin(), s.end(), ascii_lower); }     // the word equals its upper-case form
bool no_upper(View s) { return std::none_of(s.begin(), s.end(), ascii_upper); }
bool ascii_letter(char16_t c) { return ascii_lower(c) || ascii_upper(c); }

const char16_t* symbol(View w) { return w == u"%" ? u"percent" : w == u"&" ? u"and" : w == u"+" ? u"plus" : w == u"@" ? u"at" : nullptr; }
struct Money { View name, part; };
const Money* money(char16_t c) { static constexpr Money d{u"dollar", u"cent"}, p{u"pound", u"pence"}, e{u"euro", u"cent"}; return c == '$' ? &d : c == u'£' ? &p : c == u'€' ? &e : nullptr; }

Tags parent(Tags t) { return starts(t, "VB") ? "VERB" : starts(t, "NN") ? "NOUN" : starts(t, "ADV") || starts(t, "RB") ? "ADV" : starts(t, "ADJ") || starts(t, "JJ") ? "ADJ" : t; }
char16_t mark(Tags t) { const auto i = std::find(std::begin(kTags), std::end(kTags), t); return i == std::end(kTags) ? 0 : char16_t(2 + (i - std::begin(kTags))); }
bool has_tag(View entry, Tags t) { const char16_t c = mark(t); return c && entry.find(c) != View::npos; }
// The pronunciation for a tag in an entry with several; nothing when the entry says there is none.
std::optional<Str> choose(View entry, Tags t) {
  const char16_t c = mark(t); size_t at = c ? entry.find(c) : View::npos; if (at == View::npos) at = entry.find(kDefault);
  size_t end = at = at == View::npos ? 0 : at + 1; while (end < entry.size() && entry[end] >= ' ') end++;
  if (end < entry.size() && entry[end] == kMany) return {}; else return Str(entry.substr(at, end - at));
}

// ---- number words, without "and", hyphens or commas ----
using Words = std::vector<View>;
constexpr View kSmall[] = {u"zero", u"one", u"two", u"three", u"four", u"five", u"six", u"seven", u"eight", u"nine", u"ten", u"eleven", u"twelve", u"thirteen", u"fourteen", u"fifteen", u"sixteen", u"seventeen", u"eighteen", u"nineteen"};
constexpr View kTens[] = {u"", u"ten", u"twenty", u"thirty", u"forty", u"fifty", u"sixty", u"seventy", u"eighty", u"ninety"};
constexpr View kGroups[] = {u"hundred", u"thousand", u"million", u"billion", u"trillion", u"quadrillion", u"quintillion", u"sextillion", u"septillion", u"octillion", u"nonillion", u"decillion"};
View strip_zeros(View s) { size_t i = 0; while (i < s.size() && s[i] == '0') i++; return s.substr(i); }

// The whole number written as digits; past 36 digits it is read digit by digit.
void cardinal(View digits, Words& out) {
  const View n = strip_zeros(digits); if (n.empty()) { out.push_back(kSmall[0]); return; }
  if (n.size() > 3 * std::size(kGroups)) { for (char16_t c : digits) out.push_back(kSmall[c - '0']); return; }
  for (size_t g = (n.size() + 2) / 3; g-- > 0;) {
    const size_t end = n.size() - 3 * g, from = end > 3 ? end - 3 : 0; int value = 0; for (size_t i = from; i < end; i++) value = 10 * value + (n[i] - '0');
    if (!value) continue;
    if (value >= 100) { out.push_back(kSmall[value / 100]); out.push_back(kGroups[0]); }
    const int rest = value % 100; if (rest >= 20) { out.push_back(kTens[rest / 10]); if (rest % 10) out.push_back(kSmall[rest % 10]); } else if (rest) out.push_back(kSmall[rest]);
    if (g) out.push_back(kGroups[g]);
  }
}
Str ordinal(View w) {
  constexpr View odd[][2] = {{u"one", u"first"}, {u"two", u"second"}, {u"three", u"third"}, {u"five", u"fifth"}, {u"eight", u"eighth"}, {u"nine", u"ninth"}, {u"twelve", u"twelfth"}};
  for (const auto& o : odd) if (o[0] == w) return Str(o[1]);
  return ends(w, u"y") ? Str(drop(w, 1)) + u"ieth" : Str(w) + u"th";
}
// A four-digit number read as a year: "nineteen eighty four", "twenty oh five", "two thousand one".
void year(View d, Words& out) {
  const int high = 10 * (d[0] - '0') + d[1] - '0', low = 10 * (d[2] - '0') + d[3] - '0'; if (!high || (high % 10 == 0 && low < 10)) return cardinal(d, out);
  cardinal(d.substr(0, 2), out); if (!low) { out.push_back(kGroups[0]); return; }
  if (low < 10) out.push_back(u"oh");
  cardinal(d.substr(2), out);
}
}  // namespace

// Raises or lowers the stress of a pronunciation.
Str stressed(View ps, float stress) {
  const bool primary = contains(ps, kPrimary), secondary = contains(ps, kSecondary); Str o;
  if (stress == kNoStress) return Str(ps);
  if (stress < -1) { for (char16_t c : ps) if (c != kPrimary && c != kSecondary) o += c; return o; }
  if (stress == -1 || ((stress == 0 || stress == -0.5f) && primary)) { for (char16_t c : ps) if (c != kSecondary) o += c == kPrimary ? kSecondary : c; return o; }
  if (stress >= 0 && !primary && !secondary) { const size_t v = ps.find_first_of(kVowels); o = ps; if (v != View::npos) o.insert(o.begin() + ptrdiff_t(v), stress > 1 ? kPrimary : kSecondary); return o; }
  o = ps; if (stress >= 1 && !primary && secondary) std::replace(o.begin(), o.end(), kSecondary, kPrimary);
  return o;
}

Lexicon::Lexicon(const Data& d, bool british) : gold_(d.section(british ? "gb.gold" : "us.gold")), silver_(d.section(british ? "gb.silver" : "us.silver")), british_(british) {}

// The phonemes of a text, or nothing when neither the word lists nor the rules know it.
Lexicon::Said Lexicon::pronounce(View text, std::string_view tag, char16_t currency, bool head, Context ctx) const {
  Str w(text); for (char16_t& c : w) if (c == u'‘' || c == u'’') c = '\'';
  const auto plain = [](char16_t c) { return c < 128; }; if (!std::all_of(w.begin(), w.end(), plain)) w = ascii_form(w);
  Said said; const bool words = std::any_of(w.begin(), w.end(), [](char16_t c) { return c >= 128 || digit(c) || ascii_letter(c); }); if (!words && w.size() > 1) return {};
  if (std::all_of(w.begin(), w.end(), plain)) said = word(w, tag, no_upper(w) ? kNoStress : no_lower(w) ? 2 : 0.5f, ctx);
  else for (size_t i = 0; i < w.size(); i++) if (w[i] == u'ı') { w[i] = 'I'; if (std::all_of(w.begin(), w.end(), plain)) { const Said s = special(w, "", kNoStress, ctx); if (w.find(u'.') != Str::npos) said = s; } }   // the one foreign letter whose capital is ASCII
  if (said) { if (const Money* m = money(currency)) { const Said unit = stem_s(Str(m->name) + u"s", "", kNoStress, nullptr); if (unit) *said += u" " + *unit; } return said; }
  View body = w; for (const View e : {u"ing", u"'d", u"ed", u"'s", u"st", u"nd", u"rd", u"th", u"s"}) if (ends(body, e)) { body = drop(body, e.size()); break; }
  bool any = false; for (size_t i = 0; i < body.size(); i++) { any |= digit(body[i]); if (!(digit(body[i]) || body[i] == ',' || body[i] == '.' || (head && !i && body[i] == '-'))) return {}; }
  return any ? number(w, currency, head) : Said();
}

// The word lists also know "Word" for "word" and "word" for "Word".
template <class Look> static auto with_case(View w, Look look) -> decltype(look(w)) {
  if (auto v = look(w)) return v;
  if (w.size() < 2) return {};
  Str other(w); if (ascii_lower(w[0]) && no_upper(w)) other[0] -= 32; else if (ascii_upper(w[0]) && no_upper(w.substr(1))) other[0] += 32; else return {};
  return look(View(other));
}
Lexicon::Said Lexicon::find(const StringTable& t, View w) const { return with_case(w, [&](View k) { return t.get(k); }); }
bool Lexicon::in(const StringTable& t, View w) const { return with_case(w, [&](View k) { return t.has(k); }); }

Lexicon::Said Lexicon::letters(View word) const {
  Str ps; for (char16_t c : word) if (ascii_letter(c)) { const char16_t up = ascii_lower(c) ? char16_t(c - 32) : c; const Said s = find(gold_, View(&up, 1)); if (!s) return {}; ps += *s; }
  ps = stressed(ps, 0); if (const size_t last = ps.rfind(kSecondary); last != Str::npos) ps[last] = kPrimary;
  return ps;
}

Lexicon::Said Lexicon::special(View w, std::string_view tag, float stress, Context ctx) const {
  const auto is = [&](View lower, View capital, View all) { return w == lower || w == capital || w == all; };
  if (tag == "ADD" && (w == u"." || w == u"/")) return lookup(w == u"." ? u"dot" : u"slash", "", -0.5f, &ctx);
  if (const char16_t* s = symbol(w)) return lookup(s, "", kNoStress, &ctx);
  if (w.find(u'.') != View::npos && std::all_of(w.begin(), w.end(), [](char16_t c) { return c == '.' || ascii_letter(c); })) {
    size_t a = 0, b = w.size(), longest = 0, run = 0; while (a < b && w[a] == '.') a++; while (b > a && w[b - 1] == '.') b--;
    for (char16_t c : w) { run = c == '.' ? 0 : run + 1; longest = std::max(longest, run); }
    if (w.substr(a, b - a).find(u'.') != View::npos && longest < 3) return letters(w);
  }
  if (is(u"a", u"A", u"A")) return tag == "DT" ? u"ɐ" : u"ˈA";
  if (is(u"am", u"Am", u"AM")) return starts(tag, "NN") ? letters(w) : ctx.next == Next::kPause || w != u"am" || (stress != kNoStress && stress > 0) ? find(gold_, u"am") : u"ɐm";
  if (is(u"an", u"An", u"AN")) return w == u"AN" && starts(tag, "NN") ? letters(w) : u"ɐn";
  if (w == u"I" && tag == "PRP") return u"ˌI";
  if (is(u"by", u"By", u"BY") && parent(tag) == "ADV") return u"bˈI";
  if (is(u"to", u"To", u"") || (w == u"TO" && (tag == "TO" || tag == "IN"))) return ctx.next == Next::kPause ? find(gold_, u"to") : ctx.next == Next::kVowel ? u"tʊ" : u"tə";
  if (is(u"in", u"In", u"") || (w == u"IN" && tag != "NNP")) return ctx.next == Next::kPause || tag != "IN" ? u"ˈɪn" : u"ɪn";
  if (is(u"the", u"The", u"") || (w == u"THE" && tag == "DT")) return ctx.next == Next::kVowel ? u"ði" : u"ðə";
  if (is(u"used", u"Used", u"USED")) { const Said e = find(gold_, u"used"); return e ? choose(*e, (tag == "VBD" || tag == "JJ") && ctx.to ? "VBD" : "") : e; }
  if (tag == "IN") { const Str l = to_lower(w); if (l == u"vs" || l == u"vs.") return lookup(u"versus", "", kNoStress, &ctx); }
  return {};
}

bool Lexicon::known(View w) const {
  if (in(gold_, w) || symbol(w) || in(silver_, w)) return true;
  if (w.empty() || !std::all_of(w.begin(), w.end(), ascii_letter)) return false;
  return w.size() == 1 || (no_lower(w) && in(gold_, to_lower(w))) || no_lower(w.substr(1));
}

Lexicon::Said Lexicon::lookup(View text, std::string_view tag, float stress, const Context* ctx) const {
  Str w(text); Said entry = find(gold_, w); bool name = false;
  if (!entry && no_lower(w)) { w = to_lower(w); name = tag == "NNP"; entry = find(gold_, w); }
  if (!entry && !name) entry = find(silver_, w);
  if (entry && !entry->empty() && (*entry)[0] == kMany) entry = choose(*entry, ctx && ctx->next == Next::kPause && has_tag(*entry, "None") ? "None" : has_tag(*entry, tag) ? tag : parent(tag));
  if (!entry || (name && !contains(*entry, kPrimary))) if (Said s = letters(w)) return s;
  if (entry) entry = stressed(*entry, stress);
  return entry;
}

Lexicon::Said Lexicon::add_s(Said s) const {
  if (!s || s->empty()) return {};
  const char16_t c = s->back(); *s += contains(u"ptkfθ", c) ? u"s" : contains(u"szʃʒʧʤ", c) ? (british_ ? u"ɪz" : u"ᵻz") : u"z"; return s;
}
Lexicon::Said Lexicon::add_ed(Said s) const {
  if (!s || s->empty()) return {};
  const char16_t c = s->back(); const char16_t before = s->size() > 1 ? (*s)[s->size() - 2] : u' ';
  if (contains(u"pkfθʃsʧ", c)) *s += u"t"; else if (c == 'd') *s += british_ ? u"ɪd" : u"ᵻd"; else if (c != 't') *s += u"d"; else if (british_ || s->size() < 2) *s += u"ɪd";
  else if (contains(kFlapAfter, before)) { s->pop_back(); *s += u"ɾᵻd"; } else *s += u"ᵻd";
  return s;
}
Lexicon::Said Lexicon::add_ing(Said s) const {
  if (!s || s->empty()) return {};
  const char16_t c = s->back(); if (british_) { if (c == u'ə' || c == u'ː') return {}; } else if (c == 't' && s->size() > 1 && contains(kFlapAfter, (*s)[s->size() - 2])) s->back() = u'ɾ';
  *s += u"ɪŋ"; return s;
}

Lexicon::Said Lexicon::stem_s(View w, std::string_view tag, float stress, const Context* ctx) const {
  if (w.size() < 3 || w.back() != 's') return {};
  Str stem;
  if (!ends(w, u"ss") && known(drop(w, 1))) stem = drop(w, 1);
  else if ((ends(w, u"'s") || (w.size() > 4 && ends(w, u"es") && !ends(w, u"ies"))) && known(drop(w, 2))) stem = drop(w, 2);
  else if (w.size() > 4 && ends(w, u"ies") && known(Str(drop(w, 3)) + u"y")) stem = Str(drop(w, 3)) + u"y";
  else return {};
  return add_s(lookup(stem, tag, stress, ctx));
}
Lexicon::Said Lexicon::stem_ed(View w, std::string_view tag, float stress, const Context* ctx) const {
  if (w.size() < 4 || w.back() != 'd') return {};
  Str stem;
  if (!ends(w, u"dd") && known(drop(w, 1))) stem = drop(w, 1);
  else if (w.size() > 4 && ends(w, u"ed") && !ends(w, u"eed") && known(drop(w, 2))) stem = drop(w, 2);
  else return {};
  return add_ed(lookup(stem, tag, stress, ctx));
}
Lexicon::Said Lexicon::stem_ing(View w, std::string_view tag, float stress, const Context* ctx) const {
  const size_t n = w.size(); if (n < 5 || !ends(w, u"ing")) return {};
  Str stem;
  if (n > 5 && known(drop(w, 3))) stem = drop(w, 3);
  else if (known(Str(drop(w, 3)) + u"e")) stem = Str(drop(w, 3)) + u"e";
  else if (n > 5 && ((w[n - 4] == w[n - 5] && contains(u"bcdgklmnprstvxz", w[n - 4])) || ends(w, u"cking")) && known(drop(w, 4))) stem = drop(w, 4);
  else return {};
  return add_ing(lookup(stem, tag, stress, ctx));
}

Lexicon::Said Lexicon::word(View text, std::string_view tag, float stress, Context ctx) const {
  if (Said s = special(text, tag, stress, ctx)) return s;
  Str w(text); const Str low = to_lower(w); const auto apostrophe = [](char16_t c) { return c == '\''; };
  if (w.size() > 1 && w != low && !std::all_of(w.begin(), w.end(), apostrophe) && std::all_of(w.begin(), w.end(), [&](char16_t c) { return apostrophe(c) || ascii_letter(c); }) && (tag != "NNP" || w.size() > 7) &&
      !in(gold_, w) && !in(silver_, w) && (no_lower(w) || no_upper(View(w).substr(1))) &&
      (in(gold_, low) || in(silver_, low) || stem_s(low, tag, stress, &ctx) || stem_ed(low, tag, stress, &ctx) || stem_ing(low, tag, stress, &ctx))) w = low;
  if (known(w)) return lookup(w, tag, stress, &ctx);
  if (ends(w, u"s'") && known(Str(drop(w, 2)) + u"'s")) return lookup(Str(drop(w, 2)) + u"'s", tag, stress, &ctx);
  if (ends(w, u"'") && known(drop(w, 1))) return lookup(drop(w, 1), tag, stress, &ctx);
  if (Said s = stem_s(w, tag, stress, &ctx)) return s;
  if (Said s = stem_ed(w, tag, stress, &ctx)) return s;
  return stem_ing(w, tag, stress == kNoStress ? 0.5f : stress, &ctx);
}

Lexicon::Said Lexicon::number(View text, char16_t currency, bool head) const {
  size_t cut = text.size(); while (cut && (ascii_lower(text[cut - 1]) || text[cut - 1] == '\'')) cut--;
  View n = text.substr(0, cut); const View ending = text.substr(cut); std::vector<Str> out;
  const auto say = [&](View w, float stress = kNoStress) { if (Said s = lookup(w, "", stress, nullptr)) out.push_back(std::move(*s)); };
  const auto say_all = [&](const Words& words) { for (const View w : words) say(w, w == u"point" ? -2 : kNoStress); };
  const auto whole_number = [&](View d) { Words w; cardinal(d, w); say_all(w); };
  const auto digits = [&](View d) { for (char16_t c : d) say(kSmall[c - '0']); };
  const auto ordinals = [&](View d) { Words w; cardinal(d, w); const Str last = ordinal(w.back()); w.pop_back(); say_all(w); say(last); };
  const auto without_commas = [](View s) { Str o; for (char16_t c : s) if (c != ',') o += c; return o; };
  const auto split = [](View s) { std::vector<View> v; for (size_t i = 0;;) { const size_t e = s.find(u'.', i); v.push_back(s.substr(i, e == View::npos ? e : e - i)); if (e == View::npos) return v; i = e + 1; } };
  if (!n.empty() && n[0] == '-') { say(u"minus"); n = n.substr(1); }
  const bool whole = !n.empty() && std::all_of(n.begin(), n.end(), digit), nth = ending == u"st" || ending == u"nd" || ending == u"rd" || ending == u"th", point = n.find(u'.') != View::npos;
  const Money* m = money(currency); const Str plain = without_commas(n);
  if (whole && nth) ordinals(n);
  else if (out.empty() && n.size() == 4 && !m && whole) { Words w; year(n, w); say_all(w); }
  else if (!head && !point) {
    if (plain.empty()) {}
    else if (plain[0] == '0' || plain.size() > 3) digits(plain);
    else if (plain.size() == 3 && !ends(plain, u"00")) { digits(View(plain).substr(0, 1)); if (plain[1] == '0') { say(u"O", -2); digits(View(plain).substr(2)); } else whole_number(View(plain).substr(1)); }
    else whole_number(plain);
  } else if (std::count(n.begin(), n.end(), u'.') > 1 || !head) {
    for (const View part : split(plain)) { if (part.empty()) continue; if (part[0] == '0' || (part.size() != 2 && part.substr(1).find_first_not_of(u'0') != View::npos)) digits(part); else whole_number(part); }
  } else if (m && (!point || n.size() - n.find(u'.') - 1 < 3)) {
    struct Amount { View n, unit; }; std::vector<Amount> v; for (const View part : split(plain)) if (v.size() < 2) v.push_back({part.empty() ? View(u"0") : part, v.empty() ? m->name : m->part});
    if (v.size() > 1) { if (strip_zeros(v[1].n).empty()) v.pop_back(); else if (strip_zeros(v[0].n).empty()) v.erase(v.begin()); }
    for (size_t i = 0; i < v.size(); i++) {
      if (i) say(u"and");
      whole_number(v[i].n); if (strip_zeros(v[i].n) != u"1" && v[i].unit != u"pence") { if (Said s = stem_s(Str(v[i].unit) + u"s", "", kNoStress, nullptr)) out.push_back(std::move(*s)); } else say(v[i].unit);
    }
  } else if (!point) { if (plain.empty()) return {}; if (nth) ordinals(plain); else whole_number(plain); }
  else if (plain[0] == '.') { Words w{u"point"}; for (char16_t c : View(plain).substr(1)) w.push_back(kSmall[c - '0']); say_all(w); }
  else {                                       // trailing zeros go, as in Python's float
    const size_t dot = plain.find(u'.'); Words w; cardinal(View(plain).substr(0, dot), w); View part = View(plain).substr(dot + 1); while (!part.empty() && part.back() == '0') part.remove_suffix(1);
    if (!part.empty()) { w.push_back(u"point"); for (char16_t c : part) w.push_back(kSmall[c - '0']); }
    say_all(w);
  }
  if (out.empty()) return {};
  Str said; for (const Str& s : out) { if (!said.empty()) said += ' '; said += s; }
  return ending == u"s" || ending == u"'s" ? add_s(said) : ending == u"ed" || ending == u"'d" ? add_ed(said) : ending == u"ing" ? add_ing(said) : Said(said);
}

}  // namespace g2p
