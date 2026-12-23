#pragma once

#include "Text.h"

#include <cstdint>
#include <string>
#include <vector>

namespace ckp {

struct Clip {
    U16 text;
    int64_t at = 0; // when it was copied, in milliseconds
    bool sensitive = false;
    bool pinned = false;
};

/// Copied texts, newest first: port of ClipStore (the clip part of HorizKeebService.kt). At most MAX_CLIPS,
/// each forgotten after a day unless pinned. Times come from the caller.
class ClipHistory {
public:
    static const size_t MAX_CLIPS = 20;
    static const size_t MAX_LENGTH = 20000; // longer texts are not kept
    static const int64_t KEEP_MS = 24LL * 60 * 60 * 1000;

    /// Copying a text again moves it to the front and keeps its pin. False when nothing changed.
    bool record(const U16 &text, int64_t now);
    /// Drops what has expired. True when something went.
    bool purge(int64_t now);
    bool pin(const U16 &text, bool pinned);
    bool remove(const U16 &text);
    void clear() { m_clips.clear(); }
    void restore(std::vector<Clip> clips);
    const std::vector<Clip> &clips() const { return m_clips; }

private:
    std::vector<Clip> m_clips;
};

/// Looks like a card number, a one-time code or a token: shown as dots until tapped. Port of ClipSensitivity.kt.
bool looksSensitive(const U16 &text);

} // namespace ckp
