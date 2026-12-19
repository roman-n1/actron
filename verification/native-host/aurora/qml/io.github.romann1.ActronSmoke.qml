import QtQuick 2.6
import Sailfish.Silica 1.0
import Actron.Verification 1.0

ApplicationWindow {
    initialPage: Component {
        Page {
            Column {
                width: parent.width
                spacing: Theme.paddingLarge

                PageHeader { title: qsTr("Actron verification") }

                Button {
                    anchors.horizontalCenter: parent.horizontalCenter
                    text: qsTr("Run state-machine check")
                    enabled: smoke.status !== SmokeController.Running
                    onClicked: smoke.run()
                }

                Label {
                    objectName: "smokeStatus"
                    width: parent.width - 2 * Theme.horizontalPageMargin
                    anchors.horizontalCenter: parent.horizontalCenter
                    wrapMode: Text.WordWrap
                    horizontalAlignment: Text.AlignHCenter
                    text: {
                        switch (smoke.status) {
                        case SmokeController.Idle: return qsTr("Ready")
                        case SmokeController.Running: return qsTr("Running")
                        case SmokeController.Passed: return qsTr("Actron check passed")
                        case SmokeController.Failed: return qsTr("Actron check failed (%1)").arg(smoke.result)
                        }
                        return qsTr("Unknown result")
                    }
                }
            }
        }
    }
}
