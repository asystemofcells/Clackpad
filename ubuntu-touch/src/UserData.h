#pragma once

#include "ClipHistory.h"
#include "LearnedWords.h"

#include <QObject>
#include <QString>
#include <QStringList>
#include <QVariantList>

#include <string>
#include <unordered_set>
#include <vector>

/// Everything the user chose or the keyboard remembers, in one private folder on the device: the settings
/// (keyboard.ini), learned words (learned_words.json, shaped as on Android), snippets (snippets.txt) and
/// copied texts (clips.json). The app and the system keyboard use the same folder, so what is set in one
/// holds in the other; each calls reload() when it comes to the front.
class UserData : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool corrections READ corrections WRITE setCorrections NOTIFY settingsChanged)
    Q_PROPERTY(bool suggestions READ suggestions WRITE setSuggestions NOTIFY settingsChanged)
    Q_PROPERTY(bool learning READ learning WRITE setLearning NOTIFY settingsChanged)
    Q_PROPERTY(bool vibrate READ vibrate WRITE setVibrate NOTIFY settingsChanged)
    Q_PROPERTY(bool keepClips READ keepClips WRITE setKeepClips NOTIFY settingsChanged)
    Q_PROPERTY(int keyHeight READ keyHeight WRITE setKeyHeight NOTIFY settingsChanged) // per cent
    Q_PROPERTY(QString look READ look WRITE setLook NOTIFY settingsChanged)
    Q_PROPERTY(QStringList recentEmoji READ recentEmoji NOTIFY recentEmojiChanged)
    Q_PROPERTY(QVariantList snippets READ snippets NOTIFY snippetsChanged) // { key, text }
    Q_PROPERTY(QVariantList clips READ clips NOTIFY clipsChanged)          // { text, sensitive, pinned }

public:
    using Words = std::vector<ckp::WordCounts::Entry>;

    /// An empty folder name keeps everything in memory only.
    explicit UserData(const QString &folder = QString(), QObject *parent = nullptr);

    bool corrections() const { return m_corrections; }
    bool suggestions() const { return m_suggestions; }
    bool learning() const { return m_learning; }
    bool vibrate() const { return m_vibrate; }
    bool keepClips() const { return m_keepClips; }
    int keyHeight() const { return m_keyHeight; }
    QString look() const { return m_look; }
    void setCorrections(bool on) { set(m_corrections, on, "corrections"); }
    void setSuggestions(bool on) { set(m_suggestions, on, "suggestions"); }
    void setLearning(bool on) { set(m_learning, on, "learning"); }
    void setVibrate(bool on) { set(m_vibrate, on, "vibrate"); }
    /// Switching the history off forgets it.
    void setKeepClips(bool on);
    void setKeyHeight(int percent) { set(m_keyHeight, qBound(70, percent, 140), "keyHeight"); }
    void setLook(const QString &look) { set(m_look, look, "look"); }

    QStringList recentEmoji() const { return m_recentEmoji; }
    void addRecentEmoji(const QString &emoji);

    QVariantList snippets() const;
    QString snippetLines() const { return m_snippets; }
    /// Adds a snippet, or changes the one that had the shortcut `was`. False when it cannot be stored.
    Q_INVOKABLE bool saveSnippet(const QString &was, const QString &key, const QString &text);
    Q_INVOKABLE void removeSnippet(const QString &key);

    QVariantList clips() const;
    /// The clipboard as it is now. The text seen last is not taken again, so a deleted clip stays deleted.
    void seeClipboard(const QString &text);
    /// What is on the clipboard when the history is switched on was copied before that, and is not kept.
    void skipClipboard(const QString &text) { m_lastClip = text; }
    Q_INVOKABLE void pinClip(const QString &text, bool pinned);
    Q_INVOKABLE void removeClip(const QString &text);

    const Words &words() const { return m_words; }
    const Words &pairs() const { return m_pairs; }
    const std::unordered_set<std::string> &neverCorrect() const { return m_never; }
    void storeWords(const Words &words, const Words &pairs, const std::unordered_set<std::string> &never);

    /// Reads the files again if the other of the two (app, keyboard) has changed them.
    Q_INVOKABLE void reload();

signals:
    void settingsChanged();
    void recentEmojiChanged();
    void snippetsChanged();
    void clipsChanged();
    void wordsLoaded();

private:
    template <typename T> void set(T &member, const T &value, const char *key)
    {
        if (member == value) return;
        member = value;
        write(key, value);
        emit settingsChanged();
    }
    void load();
    void write(const char *key, const QVariant &value);
    void writeFile(const char *name, const QByteArray &bytes);
    QByteArray readFile(const char *name) const;
    QString path(const char *name) const { return m_folder + QLatin1Char('/') + QLatin1String(name); }
    QString stamp() const;
    void storeSnippets(const QString &lines);
    void storeClips();

    QString m_folder;
    QString m_stamp; // what the files looked like when they were last read or written
    bool m_corrections = true, m_suggestions = true, m_learning = true, m_vibrate = false, m_keepClips = false;
    int m_keyHeight = 100;
    QString m_look = QStringLiteral("classic");
    QStringList m_recentEmoji;
    QString m_snippets;
    ckp::ClipHistory m_clips;
    QString m_lastClip; // the clipboard text seen last; not stored
    Words m_words, m_pairs;
    std::unordered_set<std::string> m_never;
};
