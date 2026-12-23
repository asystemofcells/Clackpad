// Pictures of the app and the board, for looking at: `shots FOLDER` writes contact sheets as JPEG files.
// Not a test; the Ubuntu Touch workflow runs it when it is started by hand.
#include "rig.h"

#include <QFont>
#include <QGuiApplication>
#include <QPainter>

#include <functional>

namespace {

const QSize PORTRAIT(480, 880), LANDSCAPE(880, 480);

struct Scene {
    QString look;
    std::function<void(App &)> setUp;
};

void write(App &app) { app.type("Lunch on Thursday?\nI can book the place by the river. Thank "); }
std::function<void(App &)> panel(const char *name)
{
    return [name](App &app) { write(app); app.item("board")->setProperty("panel", name); };
}
std::function<void(App &)> sheet(const char *name)
{
    return [name](App &app) { write(app); app.view.rootObject()->setProperty("sheet", name); };
}
std::function<void(App &)> page(const char *name)
{
    return [name](App &app) { write(app); app.item("board")->setProperty("page", name); };
}

/// Two fingers down: one key pressed, and one held until its accents come up.
void holding(App &app)
{
    write(app);
    QQuickItem *const board = app.item("board");
    const QRectF keys(app.item("keys")->mapToScene(QPointF(0, 0)), QSizeF(app.item("keys")->width(), app.item("keys")->height()));
    QMetaObject::invokeMethod(board, "press", Q_ARG(QVariant, 1), Q_ARG(QVariant, keys.width() * 0.25), Q_ARG(QVariant, keys.height() * 0.1));
    QTest::qWait(500);
    QMetaObject::invokeMethod(board, "press", Q_ARG(QVariant, 2), Q_ARG(QVariant, keys.width() * 0.8), Q_ARG(QVariant, keys.height() * 0.6));
}

QImage shoot(const Scene &scene, const QSize &size)
{
    QTemporaryDir dir;
    App app(dir.path(), size);
    if (!QTest::qWaitFor([&app] { return app.view.isExposed() && app.engine.isReady(); }, 20000)) qFatal("the app did not come up");
    app.user.setLook(scene.look);
    app.type("Groceries\nRice, dal, coffee");
    app.notes.save(app.text());
    app.notes.create();
    app.engine.startPage();
    app.type("asystemofcells asystemofcells asystemofcells chaipani chaipani chaipani chaipani mdhv mdhv ");
    QMetaObject::invokeMethod(app.view.rootObject(), "show", Q_ARG(QVariant, QString()));
    app.user.saveSnippet("", "/addr", "221B Baker Street, London");
    app.user.saveSnippet("", "/sig", "Best wishes,{cursor} Jane");
    app.user.saveSnippet("", "brb", "be right back");
    app.user.setKeepClips(true);
    for (const char *clip : {"https://ubuntu-touch.io", "493817", "Platform 4, 18:20, coach B"}) app.user.seeClipboard(clip);
    for (const char *e : {"\xF0\x9F\x99\x8F", "\xF0\x9F\x8E\x82", "\xF0\x9F\x98\x82", "\xF0\x9F\x91\x8D"}) app.user.addRecentEmoji(QString::fromUtf8(e));
    scene.setUp(app);
    QTest::qWait(350);
    return picture(app.view);
}

void sheetOf(const QString &file, const QSize &size, const QVector<Scene> &scenes, int columns)
{
    const int gap = 16, rows = (scenes.size() + columns - 1) / columns;
    QImage all(columns * (size.width() + gap) - gap, rows * (size.height() + gap) - gap, QImage::Format_RGB32);
    all.fill(QColor("#808080"));
    QPainter p(&all);
    for (int i = 0; i < scenes.size(); ++i)
        p.drawImage((i % columns) * (size.width() + gap), (i / columns) * (size.height() + gap), shoot(scenes[i], size));
    p.end();
    all.save(file, "JPG", 82);
}

} // namespace

int main(int argc, char **argv)
{
    QGuiApplication app(argc, argv);
    app.setFont(QFont(QStringLiteral("Ubuntu")));
    QLocale::setDefault(QLocale(QLocale::English, QLocale::UnitedKingdom));
    const QString to = argc > 1 ? QString::fromLocal8Bit(argv[1]) : QStringLiteral(".");
    QDir().mkpath(to);
    sheetOf(to + "/1-looks.jpg", PORTRAIT, {{"classic", write}, {"fast", write}, {"chalk", write}}, 3);
    sheetOf(to + "/2-looks.jpg", PORTRAIT, {{"ortho", write}, {"vintage", write}, {"classic", holding}}, 3);
    sheetOf(to + "/3-panels.jpg", PORTRAIT, {{"classic", [](App &a) { panel("emoji")(a); a.click("group_1"); }}, {"chalk", panel("clips")}, {"vintage", panel("settings")}}, 3);
    sheetOf(to + "/4-pages.jpg", PORTRAIT, {{"classic", sheet("settings")}, {"chalk", sheet("settings")}, {"classic", sheet("notes")}}, 3);
    sheetOf(to + "/5-pages.jpg", PORTRAIT,
            {{"vintage", sheet("words")}, {"classic", sheet("snippets")}, {"chalk", [](App &a) {
                  write(a);
                  QMetaObject::invokeMethod(a.view.rootObject(), "editSnippet", Q_ARG(QVariant, "/addr"), Q_ARG(QVariant, "221B Baker Street, London"));
              }}}, 3);
    sheetOf(to + "/6-landscape.jpg", LANDSCAPE, {{"classic", write}, {"chalk", panel("emoji")}, {"fast", sheet("settings")}, {"ortho", page("number")}}, 2);
    sheetOf(to + "/7-share.jpg", PORTRAIT, {{"classic", [](App &a) { write(a); a.click("shareButton"); }},
            {"vintage", [](App &a) { write(a); a.click("shareButton"); QTest::qWait(50); a.click("share_0"); QTest::qWait(500); }},
            {"chalk", [](App &a) { write(a); a.notes.save(a.text()); a.click("notesButton"); QTest::qWait(50); a.click("removeNote_1"); }}}, 3);
    return 0;
}
