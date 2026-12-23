#include "BoardArt.h"

#include <QCache>
#include <QLinearGradient>
#include <QMutex>
#include <QPainter>
#include <QPainterPath>
#include <QQuickWindow>
#include <QRadialGradient>
#include <QtMath>
#include <QtQml>

namespace {

struct Stop {
    qreal at;
    QColor color;
};
using Stops = QVector<Stop>;

QColor white(qreal alpha) { return QColor::fromRgbF(1, 1, 1, alpha); }
QColor black(qreal alpha) { return QColor::fromRgbF(0, 0, 0, alpha); }
QColor rgba(int r, int g, int b, qreal a) { return QColor(r, g, b, qRound(a * 255)); }

/// A CSS linear gradient: 0 degrees runs up, 90 to the right, 180 down.
QBrush linear(const QRectF &box, qreal angle, const Stops &stops)
{
    const qreal rad = qDegreesToRadians(angle), s = qSin(rad), c = qCos(rad);
    const qreal half = (qAbs(box.width() * s) + qAbs(box.height() * c)) / 2;
    const QPointF mid = box.center(), d(s * half, -c * half);
    QLinearGradient g(mid - d, mid + d);
    for (const Stop &stop : stops) g.setColorAt(stop.at, stop.color);
    return g;
}

/// A CSS radial gradient; the centre and the radii are fractions of the box.
QBrush radial(const QRectF &box, qreal cx, qreal cy, qreal rx, qreal ry, const Stops &stops)
{
    QRadialGradient g(QPointF(0, 0), 1);
    for (const Stop &stop : stops) g.setColorAt(stop.at, stop.color);
    QBrush b(g);
    b.setTransform(QTransform::fromScale(rx * box.width(), ry * box.height()) *
                   QTransform::fromTranslate(box.left() + cx * box.width(), box.top() + cy * box.height()));
    return b;
}

QPainterPath rounded(const QRectF &box, qreal radius)
{
    QPainterPath path;
    const qreal r = qMin(radius, qMin(box.width(), box.height()) / 2);
    path.addRoundedRect(box, r, r);
    return path;
}

/// A soft shadow, built up from a few outlines of growing size.
void shadow(QPainter &p, const QRectF &box, qreal radius, qreal dy, qreal blur, const QColor &color)
{
    const int steps = 6;
    QColor c = color;
    c.setAlphaF(1 - qPow(1 - color.alphaF(), 1.0 / steps));
    p.setPen(Qt::NoPen);
    p.setBrush(c);
    for (int i = 0; i < steps; ++i) {
        const qreal grow = blur * ((i + 0.5) / steps - 0.5);
        p.drawPath(rounded(box.translated(0, dy).adjusted(-grow, -grow, grow, grow), qMax(0.0, radius + grow)));
    }
}

enum class Side { Top, Right, Bottom, Left };

/// A line of light or shade along the inside of an edge, fading over `blur`.
void inset(QPainter &p, const QPainterPath &shape, Side side, qreal thickness, qreal blur, const QColor &color)
{
    const QRectF b = shape.boundingRect();
    const qreal depth = thickness + blur;
    if (depth <= 0) return;
    QPointF from, to;
    switch (side) {
    case Side::Top: from = b.topLeft(); to = from + QPointF(0, depth); break;
    case Side::Bottom: from = b.bottomLeft(); to = from - QPointF(0, depth); break;
    case Side::Left: from = b.topLeft(); to = from + QPointF(depth, 0); break;
    case Side::Right: from = b.topRight(); to = from - QPointF(depth, 0); break;
    }
    QColor none = color;
    none.setAlpha(0);
    QLinearGradient g(from, to);
    g.setColorAt(0, color);
    g.setColorAt(qMin(0.999, thickness / depth), color);
    g.setColorAt(1, none);
    p.setPen(Qt::NoPen);
    p.fillPath(shape, g);
}

void border(QPainter &p, const QRectF &box, qreal radius, qreal width, const QColor &color)
{
    p.setBrush(Qt::NoBrush);
    p.setPen(QPen(color, width));
    p.drawPath(rounded(box.adjusted(width / 2, width / 2, -width / 2, -width / 2), radius - width / 2));
}

} // namespace

BoardArt::BoardArt(QQuickItem *parent) : QQuickPaintedItem(parent)
{
    setAntialiasing(true);
    connect(this, &BoardArt::changed, this, [this] { update(); });
}

void BoardArt::paint(QPainter *painter)
{
    painter->setRenderHint(QPainter::Antialiasing);
    const QRectF box = boundingRect().adjusted(m_bleed, m_bleed, -m_bleed, -m_bleed);
    if (box.width() <= 0 || box.height() <= 0) return;
    if (m_part == QLatin1String("deck")) {
        if (m_corner > 0) painter->setClipPath(rounded(box, m_corner));
        paintDeck(*painter, box);
    }
    else if (m_part == QLatin1String("fret")) paintFret(*painter, box);
    else {
        // Most keys of a board are the same cap, so each kind is painted once and then copied.
        static QMutex lock;
        static QCache<QString, QImage> caps(8 * 1024); // KiB
        const qreal scale = window() ? window()->effectiveDevicePixelRatio() : 1;
        const QSize size = (boundingRect().size() * scale).toSize();
        const QString key = QStringLiteral("%1 %2x%3 %4%5%6 %7 %8").arg(m_look).arg(width()).arg(height()).arg(m_space).arg(m_right).arg(m_held).arg(m_unit).arg(scale);
        const QMutexLocker locked(&lock);
        if (!caps.contains(key)) {
            auto *const cap = new QImage(size.expandedTo(QSize(1, 1)), QImage::Format_ARGB32_Premultiplied);
            cap->setDevicePixelRatio(scale);
            cap->fill(Qt::transparent);
            QPainter p(cap);
            p.setRenderHint(QPainter::Antialiasing);
            paintCap(p, box);
            p.end();
            caps.insert(key, cap, qMax(1, cap->width() * cap->height() * 4 / 1024));
        }
        if (const QImage *const cap = caps.object(key)) painter->drawImage(QPointF(0, 0), *cap);
        else paintCap(*painter, box); // larger than the whole cache
    }
}

void BoardArt::paintDeck(QPainter &p, const QRectF &box) const
{
    const qreal u = m_unit;
    QPainterPath all;
    all.addRect(box);
    if (m_look == QLatin1String("ortho")) {
        p.fillRect(box, Qt::black);
    } else if (m_look == QLatin1String("chalk")) {
        p.fillRect(box, linear(box, 135, {{0, QColor("#f5f3ed")}, {1, QColor("#dddcd6")}}));
        p.fillRect(QRectF(box.left(), box.top(), box.width(), qMax(1.0, 2 * u)), QColor("#c8c7c0"));
    } else if (m_look == QLatin1String("vintage")) {
        p.fillRect(box, linear(box, 178, {{0, QColor("#f4f4f4")}, {0.45, QColor("#e9e9e9")}, {1, QColor("#dbdbdb")}}));
        p.fillRect(box, rgba(110, 110, 110, 0.12));
        inset(p, all, Side::Top, qMax(1.0, 2 * u), 0, white(1));
        inset(p, all, Side::Bottom, 0, 90 * u, black(0.10));
    } else {
        p.fillRect(box, QColor("#0a0a0c"));
        if (m_look == QLatin1String("fast")) p.fillRect(box, linear(box, 180, {{0, rgba(150, 30, 18, 0.34)}, {1, rgba(60, 10, 6, 0.40)}}));
        p.fillRect(box, radial(box, 0.5, 0, 1.2, 0.7, {{0, white(0.07)}, {0.6, white(0)}, {1, white(0)}}));
        inset(p, all, Side::Top, qMax(1.0, 2 * u), 0, white(0.10));
        inset(p, all, Side::Bottom, 0, 90 * u, black(0.6));
    }
}

/// The metal bar between two rows of keys.
void BoardArt::paintFret(QPainter &p, const QRectF &box) const
{
    const qreal u = m_unit, r = box.height() * 0.28;
    shadow(p, box, r, 3 * u, 8 * u, black(0.7));
    const QPainterPath bar = rounded(box, r);
    if (m_look == QLatin1String("fast"))
        p.fillPath(bar, linear(box, 180, {{0, QColor("#4a4a4a")}, {0.12, QColor("#2c2c2c")}, {0.5, QColor("#363636")}, {1, QColor("#151515")}}));
    else
        p.fillPath(bar, linear(box, 180, {{0, QColor("#6e6e6e")}, {0.14, QColor("#a2a2a2")}, {0.44, QColor("#c2c2c2")}, {0.5, QColor("#d2d2d2")},
                                          {0.6, QColor("#a8a8a8")}, {0.78, QColor("#6e6e6e")}, {1, QColor("#383838")}}));
    // Brushed metal catches the light in the middle and falls away to the sides.
    p.fillPath(bar, linear(box, 90, {{0, black(0.45)}, {0.16, black(0.08)}, {0.42, white(0.14)}, {0.7, black(0.05)}, {1, black(0.45)}}));
}

void BoardArt::paintCap(QPainter &p, const QRectF &full) const
{
    const qreal u = m_unit;
    const bool right = m_right;
    QRectF box = full;

    if (m_look == QLatin1String("ortho")) {
        const QColor accent("#8e7bff");
        QColor line = accent, fill = accent;
        line.setAlpha(m_held ? 170 : 58);
        fill.setAlpha(m_held ? 62 : 10);
        p.fillPath(rounded(box, 14 * u), fill);
        border(p, box, 14 * u, qMax(1.0, 2 * u), line);
        return;
    }

    if (m_look == QLatin1String("chalk")) {
        const qreal r = 9 * u;
        if (m_held) box.translate(0, 3 * u);
        else shadow(p, box, r, 5 * u, 5 * u, QColor("#aeada5"));
        p.fillPath(rounded(box, r), linear(box, 100, {{0, QColor(m_held ? "#e9e7df" : "#fbf9f3")}, {1, QColor(m_held ? "#dcdad2" : "#eceae3")}}));
        inset(p, rounded(box, r), Side::Top, qMax(1.0, 1.5 * u), 0, white(0.9));
        border(p, box, r, qMax(1.0, 1.5 * u), QColor("#c9c8c1"));
        return;
    }

    if (m_look == QLatin1String("vintage")) {
        const qreal r = 50 * u, w = qMax(1.2, 5.5 * u);
        if (m_held) box.translate(0, 3 * u);
        else shadow(p, box, r, 5 * u, 6 * u, black(0.24));
        const QPainterPath shape = rounded(box, r);
        p.fillPath(shape, linear(box, 168, {{0, QColor(m_held ? "#d9d9d9" : "#fbfbfb")}, {1, QColor(m_held ? "#cfcfcf" : "#e6e6e6")}}));
        p.fillPath(shape, rgba(110, 110, 110, m_space ? 0.22 : 0.06));
        inset(p, shape, Side::Top, w + 3 * u, 3 * u, white(0.75));
        inset(p, shape, Side::Bottom, w + 3 * u, 6 * u, black(0.08));
        border(p, box, r, w, QColor("#4a4a4c"));
        return;
    }

    const bool fast = m_look == QLatin1String("fast");
    const qreal r = (fast ? 7 : 11) * u;
    if (m_held) {
        box.translate(0, 3 * u);
    } else {
        shadow(p, box, r, 7 * u, 12 * u, black(0.55));
        shadow(p, box, r, 4 * u, 5 * u, black(0.66));
    }
    const QPainterPath shape = rounded(box, r);
    if (fast) {
        p.fillPath(shape, linear(box, 180, {{0, QColor("#4a4a52")}, {0.55, QColor("#2c2c33")}, {1, QColor("#161619")}}));
        if (!m_space) p.fillPath(shape, linear(box, right ? 254 : 106, {{0, black(0)}, {0.53, black(0)}, {0.565, white(0.55)}, {0.61, black(0.62)}, {0.8, black(0.92)}, {1, QColor("#050505")}}));
        p.fillPath(shape, linear(box, 180, {{0, white(0.36)}, {0.15, white(0)}, {1, white(0)}}));
        p.fillPath(shape, rgba(200, 36, 20, 0.70));
    } else if (m_space) {
        p.fillPath(shape, linear(box, 180, {{0, QColor("#a6a6a6")}, {0.09, QColor("#6e6e6e")}, {0.34, QColor("#565656")}, {0.64, QColor("#4e4e4e")}, {1, QColor("#454545")}}));
        p.fillPath(shape, black(0.62));
    } else {
        p.fillPath(shape, radial(box, right ? 0.6 : 0.4, 0.3, 1.35, 1.5, {{0, QColor("#4a4a4a")}, {0.3, QColor("#393939")}, {0.55, QColor("#2a2a2a")}, {0.8, QColor("#1d1d1d")}, {1, QColor("#181818")}}));
        p.fillPath(shape, linear(box, right ? 263 : 97, {{0, black(0)}, {0.64, black(0)}, {0.67, rgba(235, 235, 235, 0.07)}, {0.715, black(0.48)}, {0.77, black(0.82)}, {0.87, rgba(6, 6, 6, 0.97)}, {1, QColor("#141414")}}));
        p.fillPath(shape, linear(box, 180, {{0, rgba(240, 240, 240, 0.58)}, {0.1, rgba(125, 125, 125, 0.14)}, {0.24, black(0)}, {1, black(0)}}));
        p.fillPath(shape, radial(box, right ? 0.78 : 0.22, 0.04, 0.98, 0.84, {{0, rgba(220, 220, 220, 0.5)}, {0.34, rgba(125, 125, 125, 0.13)}, {0.6, black(0)}, {1, black(0)}}));
        p.fillPath(shape, black(0.58));
    }
    if (m_held) {
        inset(p, shape, Side::Top, 4 * u, 14 * u, black(0.8));
        p.fillPath(shape, black(0.25));
        inset(p, shape, Side::Bottom, qMax(1.0, 1.5 * u), 0, white(0.16));
        return;
    }
    inset(p, shape, Side::Bottom, 4 * u, 9 * u, black(0.46));
    inset(p, shape, right ? Side::Right : Side::Left, qMax(0.8, 1.5 * u), 0, white(fast ? 0.16 : 0.26));
    inset(p, shape, Side::Top, qMax(1.0, 2.2 * u), 2 * u, white(fast ? 0.62 : 0.66));
}

// ---- icons ---------------------------------------------------------------------------------------------

LineIcon::LineIcon(QQuickItem *parent) : QQuickPaintedItem(parent)
{
    setAntialiasing(true);
    connect(this, &LineIcon::changed, this, [this] { update(); });
}

void LineIcon::paint(QPainter *painter)
{
    const qreal s = qMin(width(), height()) / 24;
    if (s <= 0 || m_name.isEmpty()) return;
    QPainter &p = *painter;
    p.setRenderHint(QPainter::Antialiasing);
    p.translate((width() - 24 * s) / 2, (height() - 24 * s) / 2);
    p.scale(s, s);
    p.setPen(QPen(m_color, 1.8, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
    p.setBrush(Qt::NoBrush);
    const auto line = [&p](std::initializer_list<QPointF> points, bool closed = false) {
        const QPolygonF shape{QVector<QPointF>(points)};
        if (closed) p.drawPolygon(shape);
        else p.drawPolyline(shape);
    };
    const auto dot = [this, &p](qreal x, qreal y, qreal r) {
        p.save();
        p.setPen(Qt::NoPen);
        p.setBrush(m_color);
        p.drawEllipse(QPointF(x, y), r, r);
        p.restore();
    };
    const QString &n = m_name;
    if (n.startsWith(QLatin1String("shift"))) {
        if (n != QLatin1String("shift")) p.setBrush(m_color); // armed or locked
        const qreal up = n == QLatin1String("shift-lock") ? -1.5 : 0;
        line({{12, 3.5 + up}, {21, 12.5 + up}, {16.5, 12.5 + up}, {16.5, 19.5 + up}, {7.5, 19.5 + up}, {7.5, 12.5 + up}, {3, 12.5 + up}}, true);
        if (up != 0) line({{7.5, 22}, {16.5, 22}});
    } else if (n == QLatin1String("back")) {
        line({{8.5, 5}, {22, 5}, {22, 19}, {8.5, 19}, {2, 12}}, true);
        line({{12, 9}, {18, 15}});
        line({{18, 9}, {12, 15}});
    } else if (n == QLatin1String("enter")) {
        line({{21, 5}, {21, 13}, {4, 13}});
        line({{9, 8}, {4, 13}, {9, 18}});
    } else if (n == QLatin1String("emoji")) {
        p.drawEllipse(QPointF(12, 12), 9, 9);
        dot(8.8, 9.8, 1.2);
        dot(15.2, 9.8, 1.2);
        p.drawArc(QRectF(7.5, 7.5, 9, 9), 200 * 16, 140 * 16);
    } else if (n == QLatin1String("snippet")) {
        line({{4, 6}, {13, 6}});
        line({{4, 12}, {20, 12}});
        line({{4, 18}, {16, 18}});
        line({{17, 3.5}, {17, 8.5}});
        line({{15.6, 3.5}, {18.4, 3.5}});
        line({{15.6, 8.5}, {18.4, 8.5}});
    } else if (n == QLatin1String("clip")) {
        p.drawRoundedRect(QRectF(5, 4.5, 14, 17), 2, 2);
        p.drawRoundedRect(QRectF(8.5, 2.5, 7, 4), 1.4, 1.4);
        line({{9, 12}, {15, 12}});
        line({{9, 16}, {13, 16}});
    } else if (n == QLatin1String("settings")) {
        for (const QPointF &knob : {QPointF(15.5, 6), QPointF(8.5, 12), QPointF(14, 18)}) {
            line({{3.5, knob.y()}, {knob.x() - 2.4, knob.y()}});
            line({{knob.x() + 2.4, knob.y()}, {20.5, knob.y()}});
            p.drawEllipse(knob, 2.4, 2.4);
        }
    } else if (n == QLatin1String("notes")) {
        for (const qreal y : {6.0, 12.0, 18.0}) {
            dot(4.5, y, 1.2);
            line({{9, y}, {20.5, y}});
        }
    } else if (n == QLatin1String("plus")) {
        line({{12, 4.5}, {12, 19.5}});
        line({{4.5, 12}, {19.5, 12}});
    } else if (n == QLatin1String("copy")) {
        p.drawRoundedRect(QRectF(8.5, 8.5, 12, 12), 2, 2);
        QPainterPath corner;
        corner.moveTo(5.5, 15.5);
        corner.arcTo(QRectF(3.5, 11.5, 4, 4), 270, -90);
        corner.lineTo(3.5, 5.5);
        corner.arcTo(QRectF(3.5, 3.5, 4, 4), 180, -90);
        corner.lineTo(13.5, 3.5);
        corner.arcTo(QRectF(11.5, 3.5, 4, 4), 90, -90);
        p.drawPath(corner);
    } else if (n == QLatin1String("paste")) {
        p.drawRoundedRect(QRectF(5, 4.5, 14, 17), 2, 2);
        p.drawRoundedRect(QRectF(8.5, 2.5, 7, 4), 1.4, 1.4);
        line({{12, 10}, {12, 17.5}});
        line({{8.8, 14.4}, {12, 17.6}, {15.2, 14.4}});
    } else if (n == QLatin1String("share")) {
        line({{12, 3}, {12, 15}});
        line({{7.5, 7.5}, {12, 3}, {16.5, 7.5}});
        line({{7.5, 11}, {5, 11}, {5, 21}, {19, 21}, {19, 11}, {16.5, 11}});
    } else if (n == QLatin1String("trash")) {
        line({{4, 6.5}, {20, 6.5}});
        line({{9, 6.5}, {9.5, 3.5}, {14.5, 3.5}, {15, 6.5}});
        line({{6, 6.5}, {7, 20.5}, {17, 20.5}, {18, 6.5}});
    } else if (n.startsWith(QLatin1String("pin"))) {
        if (n == QLatin1String("pinned")) p.setBrush(m_color);
        line({{8, 3.5}, {16, 3.5}, {15, 10.5}, {18, 14}, {6, 14}, {9, 10.5}}, true);
        line({{12, 14}, {12, 21}});
    } else if (n == QLatin1String("left")) {
        line({{14.5, 5}, {7.5, 12}, {14.5, 19}});
    } else if (n == QLatin1String("next")) {
        line({{9.5, 5}, {16.5, 12}, {9.5, 19}});
    } else if (n == QLatin1String("close")) {
        line({{6, 6}, {18, 18}});
        line({{18, 6}, {6, 18}});
    }
}

void registerBoardArt()
{
    qmlRegisterType<BoardArt>("Clackpad", 1, 0, "BoardArt");
    qmlRegisterType<LineIcon>("Clackpad", 1, 0, "LineIcon");
}
