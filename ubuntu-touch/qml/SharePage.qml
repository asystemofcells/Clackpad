import QtQuick 2.9
import Lomiri.Content 1.3

// The Content Hub's list of apps that take a text, or a file. Loaded only when it is asked for, so that the
// app also starts where the Content Hub's module is missing.
Item {
    id: share

    property bool asFile: false
    property string text: ""
    property url file: ""
    signal done()

    Component { id: item; ContentItem {} }

    ContentPeerPicker {
        objectName: "peers"
        anchors.fill: parent
        contentType: share.asFile ? ContentType.Documents : ContentType.Text
        handler: share.asFile ? ContentHandler.Destination : ContentHandler.Share
        onPeerSelected: {
            var transfer = peer.request();
            transfer.items = [item.createObject(share, share.asFile ? { url: share.file } : { text: share.text })];
            transfer.state = ContentTransfer.Charged;
            share.done();
        }
        onCancelPressed: share.done()
    }
}
