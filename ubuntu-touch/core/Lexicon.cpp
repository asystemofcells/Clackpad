#include "Lexicon.h"

namespace ckp {

std::shared_ptr<Lexicon> Lexicon::load(const std::string &dir)
{
    std::string text;
    if (!readFile(dir + "/dict_full_en.txt", text)) return nullptr;
    auto lex = std::make_shared<Lexicon>();
    lex->dictionary = std::make_shared<Dictionary>(text);
    if (lex->dictionary->size() == 0) return nullptr;
    lex->autocorrect.setDictionary(lex->dictionary);
    lex->glide.reset(new GlideDecoder(lex->dictionary));
    if (readFile(dir + "/typo_map_en.txt", text)) lex->autocorrect.extraTypos = parseTypoMap(text);
    for (const char *const name : {"/chat_words_en.txt", "/loan_words_en.txt"}) {
        if (!readFile(dir + name, text)) continue;
        const auto words = parseWordList(text);
        lex->autocorrect.protectedWords.insert(words.begin(), words.end());
    }
    if (readFile(dir + "/casing_en.txt", text)) lex->casing = CasingRules(text);
    if (readFile(dir + "/ngram_en.bin", text)) lex->ngram = NgramModel::parse(text, lex->dictionary);
    if (lex->ngram) {
        NgramModel *const model = lex->ngram.get();
        lex->autocorrect.followersOf = [model](const std::string &prev) {
            std::vector<std::string> out;
            const int id = model->idOf(prev);
            if (id < 0) return out;
            for (const int code : model->rank({id}, std::string(), 6)) out.push_back(model->text(code));
            return out;
        };
    }
    return lex;
}

} // namespace ckp
