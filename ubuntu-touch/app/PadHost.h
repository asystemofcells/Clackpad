#pragma once

#include "KeyboardEngine.h"

#include <QObject>
#include <QString>

/// The Clackpad app's own page as a typing target. QML owns the text; this passes the engine's edits to it
/// and keeps the page in a file in the app's private folder.
class PadHost : public QObject, public KeyboardHost {
    Q_OBJECT
    Q_PROPERTY(QString saved READ saved CONSTANT)

public:
    explicit PadHost(const QString &file, QObject *parent = nullptr);

    void insertText(const QString &text) override { emit insertRequested(text); }
    void deleteBackward(int count) override { emit deleteRequested(count); }
    void pressReturn() override { emit insertRequested(QStringLiteral("\n")); }
    void moveCaret(int steps) override { emit moveRequested(steps); }
    bool textBefore(QString &text) override;

    QString saved() const { return m_saved; }

    /// The page before the caret, kept current by QML.
    Q_INVOKABLE void setBefore(const QString &text);
    Q_INVOKABLE bool save(const QString &text);
    Q_INVOKABLE void copy(const QString &text);
    Q_INVOKABLE QString clipboard() const;

signals:
    void insertRequested(const QString &text);
    void deleteRequested(int count);
    void moveRequested(int steps);

private:
    QString m_file;
    QString m_saved;
    QString m_before;
};
