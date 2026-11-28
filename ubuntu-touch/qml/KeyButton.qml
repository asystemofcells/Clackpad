import QtQuick 2.7

// A single key cap. Deliberately plain (flat colour, system font) — see
// ubuntu-touch/README.md for why this port doesn't attempt Android
// Clackpad's key-shape/colourway customisation system.
Rectangle {
    id: keyRoot
    property string label: ""
    property real widthFactor: 1
    signal tapped()

    width: 40 * widthFactor
    height: 44
    radius: 6
    color: mouseArea.pressed ? "#3a3a3c" : "#2c2c2e"

    Text {
        anchors.centerIn: parent
        text: keyRoot.label
        color: "white"
        font.pixelSize: 18
    }

    MouseArea {
        id: mouseArea
        anchors.fill: parent
        onClicked: keyRoot.tapped()
    }
}
