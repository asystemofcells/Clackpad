#pragma once

#include <QColor>
#include <QQuickPaintedItem>
#include <QString>

/// Draws the parts of the board for one of the built-in looks: the deck behind the keys, the metal frets
/// between the rows and the keycaps. The recipes and colours are those of SkinTokens.kt and
/// KeycapPainter.kt, in design units of which `unit` pixels make one.
///
/// Looks: classic, ortho, fast, vintage, chalk (qml/core/Looks.js has their names and text colours).
class BoardArt : public QQuickPaintedItem {
    Q_OBJECT
    Q_PROPERTY(QString look MEMBER m_look NOTIFY changed)
    Q_PROPERTY(QString part MEMBER m_part NOTIFY changed)   // deck, fret, cap
    Q_PROPERTY(bool space MEMBER m_space NOTIFY changed)    // cap: the space bar
    Q_PROPERTY(bool fromRight MEMBER m_right NOTIFY changed)    // cap: on the right half, lit from the other side
    Q_PROPERTY(bool held MEMBER m_held NOTIFY changed)
    Q_PROPERTY(qreal unit MEMBER m_unit NOTIFY changed)
    Q_PROPERTY(qreal corner MEMBER m_corner NOTIFY changed) // deck: rounded corners, in pixels
    Q_PROPERTY(qreal bleed MEMBER m_bleed NOTIFY changed)   // room around the part for its shadow

public:
    explicit BoardArt(QQuickItem *parent = nullptr);
    void paint(QPainter *painter) override;

signals:
    void changed();

private:
    void paintDeck(QPainter &p, const QRectF &box) const;
    void paintFret(QPainter &p, const QRectF &box) const;
    void paintCap(QPainter &p, const QRectF &box) const;

    QString m_look = QStringLiteral("classic");
    QString m_part = QStringLiteral("cap");
    bool m_space = false, m_right = false, m_held = false;
    qreal m_unit = 1, m_bleed = 0, m_corner = 0;
};

/// A line icon in one colour. Drawn, because the glyphs are missing from many phone fonts.
class LineIcon : public QQuickPaintedItem {
    Q_OBJECT
    Q_PROPERTY(QString name MEMBER m_name NOTIFY changed)
    Q_PROPERTY(QColor color MEMBER m_color NOTIFY changed)

public:
    explicit LineIcon(QQuickItem *parent = nullptr);
    void paint(QPainter *painter) override;

signals:
    void changed();

private:
    QString m_name;
    QColor m_color = Qt::white;
};

/// Makes both available to QML as `import Clackpad 1.0`.
void registerBoardArt();
