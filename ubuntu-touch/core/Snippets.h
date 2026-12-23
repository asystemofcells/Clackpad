#pragma once

#include "Text.h"

#include <string>
#include <utility>
#include <vector>

namespace ckp {

/// Text shortcuts: "/addr" and a space types an address. Stored one per line as `shortcut=text`, as in the
/// Android and iOS apps.
struct Snippet {
    U16 key, text;
};

std::vector<Snippet> parseSnippets(const U16 &lines);
U16 formatSnippets(const std::vector<Snippet> &snippets);
/// What can be stored: both parts trimmed, no line breaks, no "=" in the shortcut. An empty key when it cannot be.
Snippet cleanSnippet(const U16 &key, const U16 &text);
/// The snippet whose shortcut ends `before`, or null. A plain word must stand alone; "/x" and "@x" need not.
const Snippet *snippetAt(const std::vector<Snippet> &snippets, const U16 &before);
/// Splits the text at the first {cursor}: what goes before the caret and what goes after it.
std::pair<U16, U16> splitAtCursor(const U16 &text);

U16 trimmed(const U16 &s);
U16 replaced(U16 s, const U16 &what, const U16 &with);

} // namespace ckp
