#pragma once

#include <QDateTime>
#include <QObject>
#include <QString>
#include <QVariantList>
#include <QVector>

/// The pages of the Clackpad app: one text file each in the app's private folder. A page that is left empty
/// leaves no file behind.
class Notes : public QObject {
    Q_OBJECT
    Q_PROPERTY(QVariantList list READ list NOTIFY changed) // { id, title, preview, when }, the newest first
    Q_PROPERTY(QString current READ current NOTIFY changed)
    Q_PROPERTY(QString text READ text NOTIFY changed)      // of the current one, as last saved

public:
    /// Opens the page that was open last.
    explicit Notes(const QString &folder, QObject *parent = nullptr);

    QVariantList list() const;
    QString current() const { return m_current; }
    QString text() const { return m_text; }

    Q_INVOKABLE void open(const QString &id);
    Q_INVOKABLE void create();
    /// Stores the current page; false when it could not be written.
    Q_INVOKABLE bool save(const QString &text);
    Q_INVOKABLE void remove(const QString &id);
    /// Brings back the page removed last.
    Q_INVOKABLE void undoRemove();

signals:
    void changed();

private:
    struct Note {
        QString id, title, preview;
        QDateTime when;
    };

    QString path(const QString &id) const { return m_folder + QLatin1Char('/') + id + QStringLiteral(".txt"); }
    QString read(const QString &id) const;
    static void describe(Note &note, const QString &text);
    void sort();
    void setCurrent(const QString &id, const QString &text);
    bool write(const QString &id, const QString &text) const;

    QString m_folder, m_current, m_text;
    QVector<Note> m_notes;
    QString m_removedId, m_removedText;
    QDateTime m_removedWhen;
    bool m_removedWasOpen = false;
};
