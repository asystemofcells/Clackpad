import QtQuick 2.9

// One drawn key. It takes no input itself: KeyboardView tracks every finger on the whole board, which is
// what lets two thumbs overlap and a glide cross keys.
Item {
    id: key

    property string kind: "char"
    property string label: ""
    property string hint: ""
    property bool held: false
    property bool on: false        // shift armed
    property bool locked: false    // caps lock
    readonly property color ink: locked ? "#3da5ff" : on ? "#8e7bff" : "#f2f2f2"

    Rectangle {
        anchors.fill: parent
        anchors.margins: Math.max(1, Math.round(Math.min(key.width, key.height) * 0.05))
        radius: Math.round(Math.min(width, height) * 0.14)
        color: key.held ? "#4b4470" : key.kind === "char" || key.kind === "space" ? "#24222e" : "#181720"
    }

    Text {
        anchors.centerIn: parent
        visible: text !== ""
        text: key.label
        color: key.ink
        font.pixelSize: Math.max(1, Math.round(Math.min(key.height * 0.42, key.width * (key.label.length > 1 ? 0.3 : 0.55))))
    }

    Text {
        anchors { top: parent.top; right: parent.right; margins: Math.round(key.height * 0.1) }
        visible: key.hint !== ""
        text: key.hint
        color: "#8c889c"
        font.pixelSize: Math.max(1, Math.round(key.height * 0.18))
    }

    // Drawn, not typed: the glyphs for these are missing from many phone fonts.
    Canvas {
        id: icon
        readonly property color stroke: key.ink
        anchors.centerIn: parent
        width: Math.round(Math.min(key.width, key.height) * 0.46)
        height: width
        visible: key.kind === "shift" || key.kind === "back" || key.kind === "enter"
        onStrokeChanged: requestPaint()
        onWidthChanged: requestPaint()
        onPaint: {
            var c = getContext("2d"), s = width;
            c.reset();
            if (!visible || s <= 0) return;
            function line(points, close) {
                c.beginPath();
                for (var i = 0; i < points.length; i++) c[i === 0 ? "moveTo" : "lineTo"](points[i][0] * s, points[i][1] * s);
                if (close) c.closePath();
                c.stroke();
            }
            c.strokeStyle = stroke;
            c.fillStyle = stroke;
            c.lineWidth = Math.max(1, s * 0.09);
            c.lineJoin = "round";
            c.lineCap = "round";
            if (key.kind === "shift") {
                line([[0.5, 0.08], [0.92, 0.5], [0.7, 0.5], [0.7, 0.78], [0.3, 0.78], [0.3, 0.5], [0.08, 0.5]], true);
                if (key.on || key.locked) c.fill();
                if (key.locked) line([[0.3, 0.95], [0.7, 0.95]], false);
            } else if (key.kind === "back") {
                line([[0.34, 0.18], [0.95, 0.18], [0.95, 0.82], [0.34, 0.82], [0.05, 0.5]], true);
                line([[0.5, 0.37], [0.76, 0.63]], false);
                line([[0.76, 0.37], [0.5, 0.63]], false);
            } else {
                line([[0.9, 0.2], [0.9, 0.58], [0.1, 0.58]], false);
                line([[0.34, 0.34], [0.1, 0.58], [0.34, 0.82]], false);
            }
        }
    }
}
