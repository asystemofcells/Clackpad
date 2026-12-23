#pragma once

#include "Haptics.h"
#include "TypingEngine.h"
#include "UserData.h"

#include <QObject>
#include <QString>
#include <QStringList>
#include <QTimer>
#include <QVariantList>
#include <QVariantMap>

#include <future>
#include <memory>

/// How the keyboard reaches the text it types into. The Maliit plugin sends the edits to the focused
/// application; the Clackpad app applies them to its own page.
class KeyboardHost {
public:
    virtual ~KeyboardHost() = default;
    virtual void insertText(const QString &text) = 0;
    virtual void deleteBackward(int count) = 0;
    virtual void pressReturn() = 0;
    virtual void moveCaret(int steps) = 0; // negative is left
    /// The text before the caret; false when the host cannot tell.
    virtual bool textBefore(QString &text) = 0;
};

/// The QML face of ckp::TypingEngine, set on the root context as `clackpadEngine`. Loads the word lists on
/// a worker thread; until they are in, keys type without corrections or suggestions.
class KeyboardEngine : public QObject, private ckp::TextTarget {
    Q_OBJECT
    Q_PROPERTY(bool ready READ isReady NOTIFY readyChanged)
    Q_PROPERTY(QStringList suggestions READ suggestions NOTIFY changed)
    Q_PROPERTY(QString undoWord READ undoWord NOTIFY changed)
    Q_PROPERTY(bool wantsCapital READ wantsCapital NOTIFY changed)
    Q_PROPERTY(bool capsLock MEMBER m_capsLock NOTIFY capsLockChanged)
    Q_PROPERTY(int fieldKind READ fieldKind NOTIFY fieldStarted)
    Q_PROPERTY(QVariantList words READ words NOTIFY wordsChanged) // { word, count }, the most used first
    Q_PROPERTY(bool vibrationRefused READ vibrationRefused NOTIFY vibrationRefusedChanged)

public:
    enum FieldKind { TextField, NumberField, PhoneField, EmailField, UrlField };
    Q_ENUM(FieldKind)

    /// `user` holds the settings and what is remembered; it must outlive the engine.
    KeyboardEngine(KeyboardHost *host, const QString &dataDir, UserData *user, QObject *parent = nullptr);
    ~KeyboardEngine() override;

    bool isReady() const { return m_engine.hasLexicon(); }
    QStringList suggestions() const { return m_suggestions; }
    QString undoWord() const;
    bool wantsCapital() const { return m_engine.wantsCapital(); }
    int fieldKind() const { return m_kind; }
    /// Learned words, and the ones the user told Clackpad to leave alone.
    QVariantList words() const;
    bool vibrationRefused() const { return m_vibrationRefused; }

    void startField(FieldKind kind, const ckp::FieldTraits &traits);
    /// The host says its text or caret changed. Looked at once typing pauses, because the same signal also
    /// follows our own edits, late and with stale text.
    void hostChanged();
    /// The Clackpad app's own page: an ordinary text field, and a caret it always knows about.
    Q_INVOKABLE void startPage() { startField(TextField, ckp::FieldTraits()); }
    /// A field of the app that takes text exactly as typed.
    Q_INVOKABLE void startPlain();
    /// The app or the keyboard came to the front, or left it.
    Q_INVOKABLE void wake();
    Q_INVOKABLE void rest();
    Q_INVOKABLE void pageMoved() { syncNow(); }

    Q_INVOKABLE void typeText(const QString &text);
    Q_INVOKABLE void space();
    Q_INVOKABLE void enter();
    Q_INVOKABLE void backspace();
    Q_INVOKABLE void pick(const QString &word);
    Q_INVOKABLE void undoCorrection();
    Q_INVOKABLE void moveCaret(int steps);
    Q_INVOKABLE void putEmoji(const QString &emoji);
    Q_INVOKABLE void putText(const QString &text);
    Q_INVOKABLE void putSnippet(const QString &text);
    Q_INVOKABLE void forgetWord(const QString &word);
    Q_INVOKABLE void forgetAllWords();
    /// A key went down: the phone buzzes when the user wants it to.
    Q_INVOKABLE void feel();
    /// `points` is a flat x, y, x, y… list and `centers` maps a letter to its [x, y].
    Q_INVOKABLE bool glide(const QVariantList &points, const QVariantMap &centers, qreal keyWidth, bool capital);

signals:
    void readyChanged();
    void changed();
    void capsLockChanged();
    void fieldStarted();
    void wordsChanged();
    void vibrationRefusedChanged();

private:
    void edit(int deleteBefore, const ckp::U16 &text) override;
    void stepBack(int steps) override;
    void refresh();
    void syncNow();
    void takeLexicon();
    void takeSettings();
    void takeWords();
    void noteWords();
    void storeWords();
    void lookAtClipboard();

    KeyboardHost *m_host;
    UserData *m_user;
    Haptics m_haptics;
    ckp::TypingEngine m_engine;
    std::future<std::shared_ptr<ckp::Lexicon>> m_loading;
    QTimer m_loadPoll;
    QTimer m_syncDelay;
    QTimer m_storeDelay;
    QStringList m_suggestions;
    unsigned long m_wordsVersion = 0;       // of the learned words, when last looked at
    std::unordered_set<std::string> m_never; // likewise
    bool m_capsLock = false;
    bool m_hidden = false;
    bool m_awake = false;
    bool m_keptClips = false;
    bool m_vibrated = false;
    bool m_vibrationRefused = false;
    int m_kind = TextField;
};
