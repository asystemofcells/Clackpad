#pragma once

#include "KeyboardEngine.h"

#include <QObject>
#include <QString>
#include <QUrl>

/// The Clackpad app's own page as a typing target. QML owns the text; this passes the engine's edits to it.
class PadHost : public QObject, public KeyboardHost {
    Q_OBJECT

public:
    /// `exports` is where a page is put for another app to take it as a file.
    explicit PadHost(const QString &exports, QObject *parent = nullptr) : QObject(parent), m_exports(exports) {}

    void insertText(const QString &text) override { emit insertRequested(text); }
    void deleteBackward(int count) override { emit deleteRequested(count); }
    void pressReturn() override { emit insertRequested(QStringLiteral("\n")); }
    void moveCaret(int steps) override { emit moveRequested(steps); }
    bool textBefore(QString &text) override;

    /// The text before the caret, kept current by QML.
    Q_INVOKABLE void setBefore(const QString &text);
    /// Where the caret is one whole character before (-1) or after (1) `at`: an emoji can be many units long.
    Q_INVOKABLE int step(const QString &text, int at, int by) const;
    Q_INVOKABLE void copy(const QString &text);
    Q_INVOKABLE QString clipboard() const;
    /// Writes the text to a file named after its first line; an empty address when that fails.
    Q_INVOKABLE QUrl exportFile(const QString &text) const;

signals:
    void insertRequested(const QString &text);
    void deleteRequested(int count);
    void moveRequested(int steps);

private:
    QString m_exports;
    QString m_before;
};
