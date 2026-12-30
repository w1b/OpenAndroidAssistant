// SPDX-License-Identifier: AGPL-3.0-or-later
// The parts of the English phonemizer. Text is UTF-16 throughout, as Java hands it over; it may contain lone surrogates.
#pragma once
#include <cstddef>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace g2p {

using Str = std::u16string;
using View = std::u16string_view;

// ---- characters (g2p_text.cpp) ----
enum Class : uint8_t { kNone, kUpper, kLower, kTitleOrModifier, kOtherLetter, kDigit, kPunctuation, kSymbol, kSeparator };
Class class_of(char32_t c);
char32_t lower(char32_t c);
Str lower(View s);
inline bool is_letter(char32_t c) { if (c < 128) return (c | 32) - 'a' < 26u; const Class k = class_of(c); return k >= kUpper && k <= kOtherLetter; }
inline bool is_digit(char32_t c) { return c < 128 ? c - '0' < 10u : class_of(c) == kDigit; }
inline bool is_letter_or_digit(char32_t c) { return is_letter(c) || is_digit(c); }
bool is_space(char16_t c);                         // Python's str.isspace
Str ascii_form(View s);                            // characters with a plain ASCII equivalent (NFKC, digits of other scripts) replaced
std::string utf8(View s);                          // lone surrogates become '?'
struct CodePoint { char32_t c; int size; };
CodePoint code_point(View s, size_t i);            // the one that starts at i
CodePoint code_point_before(View s, size_t i);     // the one that ends at i
inline bool contains(View set, char32_t c) { return c < 0x10000 && set.find(char16_t(c)) != View::npos; }

// ---- the data file (g2p_text.cpp) ----
struct Bytes {
  const uint8_t* p = nullptr; size_t n = 0;
  uint8_t operator[](size_t i) const { return i < n ? p[i] : 0; }     // a damaged file gives wrong words, not a crash
  uint32_t u32(size_t i) const; uint16_t u16(size_t i) const;
};

class Data {
 public:
  Data() = default; Data(const Data&) = delete; Data& operator=(const Data&) = delete; ~Data();
  bool open(const char* path); bool open_fd(int fd, int64_t offset, int64_t length);
  Bytes section(std::string_view name) const;      // empty if there is none
 private:
  void* map_ = nullptr; size_t map_size_ = 0; Bytes all_;
};

// Sorted strings in blocks of 16 that store only what differs from the entry before; see build_phonemizer_data.py.
class StringTable {
 public:
  explicit StringTable(Bytes data);
  bool has(View key) const { return find(key) != 0; }
  std::optional<Str> get(View key) const;
 private:
  size_t find(View key) const;                     // where the value is, or 0
  int compare_head(size_t at, View key) const;
  Bytes d_; std::vector<Str> key_codes_, value_codes_; size_t offsets_ = 0, blocks_ = 0; uint32_t count_ = 0, block_count_ = 0;
};

class CharRanges {
 public:
  explicit CharRanges(Bytes data);
  bool has(char32_t c) const;
 private:
  std::vector<uint32_t> r_;
};

// ---- tokens (g2p_tokenizer.cpp) ----
struct Token { View text; int start; Str norm; bool space = false; };  // text is a part of the input; space: a space follows

class Tokenizer {
 public:
  explicit Tokenizer(const Data& d);
  std::vector<Token> tokenize(View text) const;
 private:
  void piece(View all, size_t from, size_t to, std::vector<Token>& out) const;
  void middle(View all, size_t from, size_t to, std::vector<Token>& out) const;
  bool exception(View all, size_t from, size_t to, std::vector<Token>& out) const;
  Token token(View all, size_t from, size_t to) const;
  void rejoin(View all, std::vector<Token>& t) const;
  int prefix(View s) const, suffix(View s) const, infix(View s, size_t i) const;
  bool is_icon(char32_t c) const { return c > 127 && icons_.has(c); }
  StringTable rules_, joins_, norms_; CharRanges alpha_, lower_, upper_, icons_;
};

// ---- networks (g2p_networks.cpp) ----
class Tagger {
 public:
  explicit Tagger(const Data& d);
  bool ok() const { return ok_; }
  const std::string& label(int i) const { return labels_[size_t(i)]; }  // a Penn Treebank tag
  std::vector<int> run(const std::vector<Token>& tokens) const;        // the label of each token
 private:
  static constexpr int kWidth = 96, kPieces = 3, kHidden = kWidth * kPieces, kTables = 6, kPad = 4;
  struct Maxout { std::vector<float> w; float bias[kHidden], gain[kWidth], shift[kWidth]; int inputs; };
  void embed(float* x, int table, uint64_t key) const;
  uint64_t hash(View s) const;
  static void apply(const Maxout& m, const float* const* in, int rows, float* const* out);
  StringTable symbols_; std::vector<std::string> labels_; uint32_t rows_[kTables] = {}, starts_[kTables] = {};
  std::vector<float> row_scales_, output_; std::vector<float> output_bias_; Bytes embeddings_; Maxout layers_[5]; bool ok_ = false;
};

class UnknownWords {
 public:
  explicit UnknownWords(const Data& d);
  bool ok() const { return ok_; }
  Str phonemes(View word, bool british) const;     // in misaki's alphabet
 private:
  static constexpr int kWidth = 128, kInner = 512, kHeads = 4, kHead = kWidth / kHeads, kPositions = 256, kMaxWord = 60;
  struct Dense { float scale; std::vector<float> bias; const int8_t* w; int inputs; };
  struct Layer { std::vector<float> gain1, shift1, gain2, shift2; Dense qkv, proj, ff1, ff2; };
  static std::vector<float> dense(const Dense& l, std::vector<float>& x, int rows);
  int letter(char16_t c) const;
  std::vector<char16_t> letters_; std::vector<Str> sounds_; const uint8_t* embedding_ = nullptr; float embedding_scale_ = 0; int embedding_zero_ = 0;
  std::vector<float> positions_, gain_, shift_; Layer layers_[3]; Dense out_; bool ok_ = false;
};

// ---- pronunciation (g2p_lexicon.cpp) ----
enum class Next : uint8_t { kPause, kConsonant, kVowel };              // the sound after a word
struct Context { Next next = Next::kPause; bool to = false; };          // to: the next word is "to"

class Lexicon {
 public:
  Lexicon(const Data& d, bool british);
  // tag: Penn Treebank. currency: 0 or $, £, €. head: the first part of a word.
  std::optional<Str> pronounce(View text, std::string_view tag, char16_t currency, bool head, Context ctx) const;
  static constexpr int kLongestWord = 64;          // no entry is longer, endings included
 private:
  using Said = std::optional<Str>;
  Said find(const StringTable& t, View word) const; bool in(const StringTable& t, View word) const;
  Said letters(View word) const, special(View word, std::string_view tag, float stress, Context ctx) const, word(View text, std::string_view tag, float stress, Context ctx) const;
  Said lookup(View text, std::string_view tag, float stress, const Context* ctx) const, number(View text, char16_t currency, bool head) const;
  Said stem_s(View w, std::string_view tag, float stress, const Context* ctx) const, stem_ed(View w, std::string_view tag, float stress, const Context* ctx) const, stem_ing(View w, std::string_view tag, float stress, const Context* ctx) const;
  Said add_s(Said stem) const, add_ed(Said stem) const, add_ing(Said stem) const;
  bool known(View word) const;
  StringTable gold_, silver_; bool british_;
};

constexpr View kVowels = u"AIOQWYaiuæɑɒɔəɛɜɪʊʌᵻ";
constexpr char16_t kPrimary = u'ˈ', kSecondary = u'ˌ';
constexpr float kNoStress = 100;                    // leave the stress alone
Str stressed(View ps, float stress);               // -2 none, -1 and -0.5 secondary at most, 0 to 1 some, 2 primary

// ---- all of it (g2p.cpp) ----
struct Word { int32_t start, end, first_id, end_id; };
struct Result { Str text; std::vector<int32_t> ids; std::vector<Word> words; };

class Phonemizer {
 public:
  static std::unique_ptr<Phonemizer> make(std::unique_ptr<Data> data);  // null if the file is not what it should be
  bool british() const { return bool(voices_[1]); }
  Result phonemize(View text, bool british) const;
  Str misaki(View text, bool british) const;       // misaki's own output string, oddities and all, for the tests
  const Tokenizer& tokenizer() const { return tokenizer_; }
  const Tagger& tagger() const { return tagger_; }
  const UnknownWords& unknown() const { return unknown_; }
 private:
  explicit Phonemizer(std::unique_ptr<Data> data);
  struct Voice { Lexicon lexicon; StringTable names; };
  struct Piece; struct Reader;
  std::unique_ptr<Data> data_; Tokenizer tokenizer_; Tagger tagger_; UnknownWords unknown_; std::unique_ptr<Voice> voices_[2]; std::vector<uint32_t> vocabulary_;
};

}  // namespace g2p
