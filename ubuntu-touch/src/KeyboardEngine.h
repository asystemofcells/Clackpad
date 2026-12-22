#pragma once

#include "TypingEngine.h"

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

public:
    enum FieldKind { TextField, NumberField, PhoneField, EmailField, UrlField };
    Q_ENUM(FieldKind)

    /// `settingsFile` keeps the words the user told Clackpad to leave alone; empty keeps nothing.
    KeyboardEngine(KeyboardHost *host, const QString &dataDir, const QString &settingsFile, QObject *parent = nullptr);
    ~KeyboardEngine() override;

    bool isReady() const { return m_engine.hasLexicon(); }
    QStringList suggestions() const { return m_suggestions; }
    QString undoWord() const;
    bool wantsCapital() const { return m_engine.wantsCapital(); }
    int fieldKind() const { return m_kind; }

    void startField(FieldKind kind, const ckp::FieldTraits &traits);
    /// The host says its text or caret changed. Looked at once typing pauses, because the same signal also
    /// follows our own edits, late and with stale text.
    void hostChanged();
    /// The Clackpad app's own page: an ordinary text field, and a caret it always knows about.
    Q_INVOKABLE void startPage() { startField(TextField, ckp::FieldTraits()); }
    Q_INVOKABLE void pageMoved() { syncNow(); }

    Q_INVOKABLE void typeText(const QString &text);
    Q_INVOKABLE void space();
    Q_INVOKABLE void enter();
    Q_INVOKABLE void backspace();
    Q_INVOKABLE void pick(const QString &word);
    Q_INVOKABLE void undoCorrection();
    Q_INVOKABLE void moveCaret(int steps);
    /// `points` is a flat x, y, x, y… list and `centers` maps a letter to its [x, y].
    Q_INVOKABLE bool glide(const QVariantList &points, const QVariantMap &centers, qreal keyWidth, bool capital);

signals:
    void readyChanged();
    void changed();
    void capsLockChanged();
    void fieldStarted();

private:
    void edit(int deleteBefore, const ckp::U16 &text) override;
    void refresh();
    void syncNow();
    void takeLexicon();
    void loadNeverCorrect();
    void saveNeverCorrect();

    KeyboardHost *m_host;
    QString m_settingsFile;
    ckp::TypingEngine m_engine;
    std::future<std::shared_ptr<ckp::Lexicon>> m_loading;
    QTimer m_loadPoll;
    QTimer m_syncDelay;
    QStringList m_suggestions;
    size_t m_savedWords = 0;
    bool m_capsLock = false;
    int m_kind = TextField;
};
