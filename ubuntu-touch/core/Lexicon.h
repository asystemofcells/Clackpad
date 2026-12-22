#pragma once

#include "Autocorrect.h"
#include "CasingRules.h"
#include "Dictionary.h"
#include "GlideDecoder.h"
#include "NgramModel.h"

#include <memory>
#include <string>

namespace ckp {

/// Everything built from the bundled data files. Loading takes a moment on a phone, so hosts do it off
/// the main thread and hand the finished object to TypingEngine::setLexicon.
struct Lexicon {
    std::shared_ptr<const Dictionary> dictionary;
    Autocorrect autocorrect;
    CasingRules casing;
    std::unique_ptr<GlideDecoder> glide;
    std::unique_ptr<NgramModel> ngram; // null when the model file is missing or was built for other words

    /// Null when the dictionary cannot be read.
    static std::shared_ptr<Lexicon> load(const std::string &dataDir);
};

} // namespace ckp
