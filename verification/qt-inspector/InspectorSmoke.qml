import QtQuick 2.12

Rectangle {
    width: 420
    height: 180
    color: "#f6f7fa"

    Row {
        id: actions
        spacing: 8

        Repeater {
            model: ["Select", "Live", "Re-preview"]
            Rectangle {
                objectName: modelData
                width: 124
                height: 40
                color: "#cfd8ff"
                Text { anchors.centerIn: parent; text: modelData }
                MouseArea {
                    anchors.fill: parent
                    onClicked: {
                        if (index === 0)
                            inspector.select(weatherFrameId)
                        else if (index === 1)
                            inspector.returnToLive()
                        else
                            inspector.previewSelected()
                    }
                }
            }
        }
    }

    Text {
        objectName: "selectedFrame"
        anchors.top: actions.bottom
        text: inspector.selectedId
    }

    Text {
        objectName: "previewScreen"
        anchors.top: actions.bottom
        anchors.topMargin: 24
        width: parent.width
        wrapMode: Text.Wrap
        text: inspector.previewJson
    }
}
