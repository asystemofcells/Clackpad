#pragma once

#include <string>

// UTF-16 code-unit helpers shared by the typing core. The core is plain C++14 with no Qt, so the
// same files build in the Maliit plugin, in the Clackpad app and in the unit tests.
namespace ckp {

using U16 = std::u16string;

std::string toUtf8(const U16 &s);
U16 toUtf16(const std::string &s);

bool isAsciiLetter(char16_t c);
/// Letters of any alphabet the Latin, Greek and Cyrillic blocks cover (accents included).
bool isLetter(char16_t c);
bool isDigit(char16_t c);
bool isSpace(char16_t c);
bool isApostrophe(char16_t c); // ' or U+2019
bool isWordChar(char16_t c);   // letter or apostrophe
bool isTerminal(char16_t c);   // . ! ?

char16_t lowerUnit(char16_t c);
char16_t upperUnit(char16_t c);
U16 lower(const U16 &s);
U16 upper(const U16 &s);
/// First letter to a capital, the rest untouched.
U16 capFirst(const U16 &s);

bool endsWith(const U16 &s, const U16 &suffix);
bool startsWith(const std::string &s, const std::string &prefix);
bool endsWith(const std::string &s, const std::string &suffix);

/// The run of word characters that ends `before` (leading apostrophes are not part of a word).
U16 trailingWord(const U16 &before);

/// True where a new sentence starts: nothing typed, a new line, or `.!?` plus white space.
bool sentenceStartArmed(const U16 &before);

} // namespace ckp
