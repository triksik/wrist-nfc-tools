/*
 * Wrist NFC Tools for AsteroidOS — watch-as-tag profiles plus
 * nfcd tag read/write (contract: ../../SPEC.md).
 *
 * UI follows the asteroid-launcher design language (same
 * patterns as Pocket Arcade and the Cosmic Surf shell):
 * Application FlatMesh #04252E -> #0E7C86 (deep teal, matching the Wear OS icon), PageHeader + ListItem
 * list pages over a LayerStack, bare labels, no cards/pills/
 * borders. Only qml-asteroid properties already used by those
 * apps appear here (LayerStack firstPage/push/pop/currentLayer,
 * PageHeader text, ListItem title/iconName/clicked, TextField
 * text/previewText/fontPixelSize/enterKeyClicked, FlatMesh
 * centerColor/outerColor/animated, Label
 * text/color/font.pixelSize/elide/horizontalAlignment).
 * Icons are from the verified asteroid-icons-ion list.
 *
 * Profiles persist as the shared SPEC JSON in Qt.labs.settings.
 * NDEF encoding is done by the C++ backend (shared codec), not
 * reimplemented in JS.
 *
 * NOT yet run on hardware: see ../README.md for what is and is
 * not verified. On most AsteroidOS watches NFC does not work
 * yet; the Diagnostics page is expected to say so plainly.
 */
import QtQuick
import Qt.labs.settings
import QtQuick.VirtualKeyboard.Settings
import org.asteroid.controls
import org.asteroid.utils
import org.asteroid.nfctools

Application {
    id: app
    centerColor: "#04252E"
    outerColor: "#0E7C86"

    readonly property bool round: DeviceSpecs.hasRoundScreen

    // Profile kinds from SPEC.md, with list icon and form labels.
    readonly property var kinds: [
        { kind: "url",    name: "Link",     icon: "ios-link-outline",
          valueLabel: "URL", extraLabel: "" },
        { kind: "text",   name: "Text",     icon: "ios-document-outline",
          valueLabel: "Text", extraLabel: "" },
        { kind: "phone",  name: "Phone",    icon: "ios-call-outline",
          valueLabel: "Number", extraLabel: "" },
        { kind: "email",  name: "Email",    icon: "ios-mail-outline",
          valueLabel: "Address", extraLabel: "" },
        { kind: "sms",    name: "SMS",      icon: "ios-chatbubbles-outline",
          valueLabel: "Number", extraLabel: "Message (optional)" },
        { kind: "geo",    name: "Location", icon: "ios-pin-outline",
          valueLabel: "lat,lon", extraLabel: "" },
        { kind: "vcard",  name: "Contact",  icon: "ios-person-outline",
          valueLabel: "vCard text", extraLabel: "" },
        { kind: "wifi",   name: "Wi-Fi",    icon: "ios-wifi-outline",
          valueLabel: "Network name (SSID)",
          extraLabel: "Password (empty = open)" },
        { kind: "custom", name: "Custom",   icon: "ios-barcode-outline",
          valueLabel: "Raw NDEF hex", extraLabel: "" }
    ]

    Settings {
        id: store
        property string profilesJson: ""
    }

    property var profiles: []
    property string activeId: ""
    property string lastReadHex: ""

    // Form state, set before pushing the form page.
    property string formId: ""
    property string formKind: "url"
    property string formName: ""
    property string formValue: ""
    property string formExtra: ""

    NfcBackend {
        id: backend
        onLearnedTag: (ndefHex) => app.addCustomProfile(ndefHex, "Learned tag", true)
        onTagRead: (ndefHex) => app.lastReadHex = ndefHex
    }

    function kindInfo(kind) {
        for (var i = 0; i < kinds.length; i++)
            if (kinds[i].kind === kind) return kinds[i]
        return kinds[0]
    }

    function activeProfile() {
        for (var i = 0; i < profiles.length; i++)
            if (profiles[i].id === activeId) return profiles[i]
        return profiles.length > 0 ? profiles[0] : null
    }

    function loadProfiles() {
        try {
            var data = JSON.parse(store.profilesJson)
            profiles = data.profiles
            activeId = data.activeId
        } catch (e) {
            profiles = []
            activeId = ""
        }
        if (!profiles || profiles.length === 0) {
            profiles = [
                { id: "p1", name: "My link", kind: "url",
                  value: "https://example.org", extra: "" },
                { id: "p2", name: "Hello", kind: "text",
                  value: "Hello from my watch", extra: "" }
            ]
            activeId = "p1"
            saveProfiles()
        }
        if (!activeProfile())
            activeId = profiles[0].id
    }

    function saveProfiles() {
        store.profilesJson = JSON.stringify(
            { version: 1, activeId: activeId, profiles: profiles })
        // Reassign so Repeaters refresh.
        profiles = profiles.slice()
    }

    function applyActive() {
        var p = activeProfile()
        if (!p) return
        activeId = p.id
        backend.setActiveNdefHex(
            backend.encodeProfile(p.kind, p.value, p.extra))
    }

    function activate(id) {
        activeId = id
        saveProfiles()
        applyActive()
    }

    function newId() {
        return "p" + Date.now()
    }

    function addCustomProfile(hex, name, makeActive) {
        var p = { id: newId(), name: name, kind: "custom",
                  value: hex, extra: "" }
        profiles.push(p)
        if (makeActive) activeId = p.id
        saveProfiles()
        applyActive()
    }

    function deleteProfile(id) {
        var kept = []
        for (var i = 0; i < profiles.length; i++)
            if (profiles[i].id !== id) kept.push(profiles[i])
        profiles = kept
        if (activeId === id)
            activeId = kept.length > 0 ? kept[0].id : ""
        saveProfiles()
        applyActive()
    }

    function openForm(id, kind, name, value, extra) {
        formId = id
        formKind = kind
        formName = name
        formValue = value
        formExtra = extra
        stack.push(formPage)
    }

    function popPage() {
        if (stack.layers.length > 0)
            stack.pop(stack.currentLayer)
    }

    Component.onCompleted: {
        // asteroid-virtualkeyboard "watch" style, like the
        // browser shell; harmless if the keyboard is absent.
        VirtualKeyboardSettings.styleName = "watch"
        loadProfiles()
        applyActive()
        backend.refresh()
    }

    LayerStack {
        id: stack
        firstPage: homePage
    }

    Component {
        id: homePage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("NFC Tools")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: homeColumn.height
                clip: true
                Column {
                    id: homeColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Item {
                        width: parent.width
                        height: homeStatus.implicitHeight + Dims.h(2)
                        Label {
                            id: homeStatus
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    ListItem {
                        title: qsTr("Profiles")
                        iconName: "ios-list-box-outline"
                        onClicked: stack.push(profilesPage)
                    }
                    ListItem {
                        title: qsTr("Share")
                        iconName: "ios-radio-outline"
                        onClicked: stack.push(sharePage)
                    }
                    ListItem {
                        title: qsTr("Read tag")
                        iconName: "ios-eye-outline"
                        onClicked: stack.push(readPage)
                    }
                    ListItem {
                        title: qsTr("Write tag")
                        iconName: "ios-create-outline"
                        onClicked: stack.push(writePage)
                    }
                    ListItem {
                        title: qsTr("Diagnostics")
                        iconName: "ios-information-circle-outline"
                        onClicked: stack.push(diagnosticsPage)
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: profilesPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Profiles")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: profilesColumn.height
                clip: true
                Column {
                    id: profilesColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Repeater {
                        model: app.profiles
                        delegate: ListItem {
                            title: modelData.name
                                   + (modelData.id === app.activeId
                                      ? " ·" : "")
                            iconName: app.kindInfo(modelData.kind).icon
                            onClicked: {
                                app.activate(modelData.id)
                                stack.push(sharePage)
                            }
                        }
                    }
                    ListItem {
                        title: qsTr("Add profile")
                        iconName: "ios-add-circle-outline"
                        onClicked: stack.push(kindPage)
                    }
                    ListItem {
                        title: qsTr("Edit profiles")
                        iconName: "ios-settings-outline"
                        onClicked: stack.push(editListPage)
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: editListPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Edit profiles")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: editListColumn.height
                clip: true
                Column {
                    id: editListColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Repeater {
                        model: app.profiles
                        delegate: ListItem {
                            title: modelData.name
                            iconName: app.kindInfo(modelData.kind).icon
                            onClicked: app.openForm(
                                modelData.id, modelData.kind,
                                modelData.name, modelData.value,
                                modelData.extra)
                        }
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: kindPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("New profile")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: kindColumn.height
                clip: true
                Column {
                    id: kindColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Repeater {
                        model: app.kinds
                        delegate: ListItem {
                            title: modelData.name
                            iconName: modelData.icon
                            onClicked: app.openForm(
                                "", modelData.kind, modelData.name,
                                "", "")
                        }
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: formPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: app.kindInfo(app.formKind).name
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: formColumn.height
                clip: true
                Column {
                    id: formColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        color: "#8e8e8e"
                        font.pixelSize: Dims.l(6)
                        text: qsTr("Name")
                    }
                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: nameField
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Profile name")
                            Component.onCompleted: text = app.formName
                        }
                    }
                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        color: "#8e8e8e"
                        font.pixelSize: Dims.l(6)
                        text: app.kindInfo(app.formKind).valueLabel
                    }
                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: valueField
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText:
                                app.kindInfo(app.formKind).valueLabel
                            Component.onCompleted: text = app.formValue
                        }
                    }
                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        color: "#8e8e8e"
                        font.pixelSize: Dims.l(6)
                        visible: app.kindInfo(app.formKind).extraLabel
                                 !== ""
                        text: app.kindInfo(app.formKind).extraLabel
                    }
                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        visible: app.kindInfo(app.formKind).extraLabel
                                 !== ""
                        TextField {
                            id: extraField
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText:
                                app.kindInfo(app.formKind).extraLabel
                            Component.onCompleted: text = app.formExtra
                        }
                    }
                    ListItem {
                        title: qsTr("Save")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: {
                            var name = nameField.text.trim() !== ""
                                ? nameField.text.trim()
                                : app.kindInfo(app.formKind).name
                            if (app.formId === "") {
                                app.profiles.push({
                                    id: app.newId(), name: name,
                                    kind: app.formKind,
                                    value: valueField.text,
                                    extra: extraField.text })
                            } else {
                                for (var i = 0;
                                     i < app.profiles.length; i++) {
                                    if (app.profiles[i].id
                                            === app.formId) {
                                        app.profiles[i] = {
                                            id: app.formId, name: name,
                                            kind: app.formKind,
                                            value: valueField.text,
                                            extra: extraField.text }
                                    }
                                }
                            }
                            app.saveProfiles()
                            app.applyActive()
                            app.popPage()
                        }
                    }
                    ListItem {
                        title: qsTr("Delete profile")
                        iconName: "ios-trash-outline"
                        visible: app.formId !== ""
                        onClicked: {
                            app.deleteProfile(app.formId)
                            app.popPage()
                        }
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: sharePage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Share")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: shareColumn.height
                clip: true
                Column {
                    id: shareColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        elide: Text.ElideRight
                        color: "#ffffff"
                        font.pixelSize: Dims.l(8)
                        text: app.activeProfile()
                              ? app.activeProfile().name : ""
                    }
                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        elide: Text.ElideRight
                        color: "#8e8e8e"
                        font.pixelSize: Dims.l(6)
                        text: app.activeProfile()
                              ? app.kindInfo(app.activeProfile().kind).name
                                + " · " + app.activeProfile().value
                              : ""
                    }
                    ListItem {
                        title: backend.cardEmulationOn
                               ? qsTr("Sharing: on")
                               : qsTr("Sharing: off")
                        iconName: "ios-radio-outline"
                        onClicked: backend.setCardEmulation(
                                       !backend.cardEmulationOn)
                    }
                    Item {
                        width: parent.width
                        height: shareStatus.implicitHeight + Dims.h(2)
                        Label {
                            id: shareStatus
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    ListItem {
                        title: qsTr("Change profile")
                        iconName: "ios-list-box-outline"
                        onClicked: stack.push(profilesPage)
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: readPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Read tag")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: readColumn.height
                clip: true
                Column {
                    id: readColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    ListItem {
                        title: backend.readerOn
                               ? qsTr("Reader: on")
                               : qsTr("Reader: off")
                        iconName: "ios-eye-outline"
                        onClicked: backend.setReaderMode(
                                       !backend.readerOn)
                    }
                    Item {
                        width: parent.width
                        height: readStatus.implicitHeight + Dims.h(2)
                        Label {
                            id: readStatus
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    Item {
                        width: parent.width
                        visible: backend.lastTagSummary !== ""
                        height: visible
                                ? tagSummary.implicitHeight + Dims.h(2)
                                : 0
                        Label {
                            id: tagSummary
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: backend.lastTagSummary
                        }
                    }
                    ListItem {
                        title: qsTr("Save as profile")
                        iconName: "ios-download-outline"
                        visible: app.lastReadHex !== ""
                        onClicked: {
                            app.addCustomProfile(app.lastReadHex,
                                                 "Saved tag", true)
                            stack.push(sharePage)
                        }
                    }
                    ListItem {
                        title: qsTr("Refresh")
                        iconName: "ios-refresh"
                        onClicked: backend.refresh()
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: writePage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Write tag")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: writeColumn.height
                clip: true
                Column {
                    id: writeColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        elide: Text.ElideRight
                        color: "#ffffff"
                        font.pixelSize: Dims.l(8)
                        text: app.activeProfile()
                              ? app.activeProfile().name : ""
                    }
                    ListItem {
                        title: backend.readerOn
                               ? qsTr("Reader: on")
                               : qsTr("Reader: off")
                        iconName: "ios-eye-outline"
                        onClicked: backend.setReaderMode(
                                       !backend.readerOn)
                    }
                    ListItem {
                        title: qsTr("Write active profile")
                        iconName: "ios-cloud-upload-outline"
                        onClicked: backend.writeActiveToTag()
                    }
                    ListItem {
                        title: qsTr("Erase tag")
                        iconName: "ios-trash-outline"
                        onClicked: backend.eraseTag()
                    }
                    Item {
                        width: parent.width
                        height: writeStatus.implicitHeight + Dims.h(2)
                        Label {
                            id: writeStatus
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    Label {
                        width: parent.width
                        horizontalAlignment: Text.AlignHCenter
                        color: "#8e8e8e"
                        font.pixelSize: Dims.l(6)
                        text: qsTr("Type 2 tags (NTAG/Ultralight)")
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }

    Component {
        id: diagnosticsPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader {
                text: qsTr("Diagnostics")
                z: 5
            }
            Flickable {
                anchors.fill: parent
                contentHeight: diagColumn.height
                clip: true
                Column {
                    id: diagColumn
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }

                    Repeater {
                        model: backend.diagnostics
                        delegate: Item {
                            width: diagColumn.width
                            height: diagLine.implicitHeight + Dims.h(1)
                            Label {
                                id: diagLine
                                anchors.centerIn: parent
                                width: parent.width
                                       - Dims.w(app.round ? 28 : 16)
                                horizontalAlignment: Text.AlignHCenter
                                wrapMode: Text.Wrap
                                color: "#ffffff"
                                font.pixelSize: Dims.l(6)
                                text: modelData
                            }
                        }
                    }
                    Item {
                        width: parent.width
                        height: diagStatus.implicitHeight + Dims.h(2)
                        Label {
                            id: diagStatus
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    ListItem {
                        title: qsTr("Start nfcd")
                        iconName: "ios-settings-outline"
                        visible: !backend.daemonPresent
                        onClicked: backend.startDaemon()
                    }
                    ListItem {
                        title: qsTr("Refresh")
                        iconName: "ios-refresh"
                        onClicked: backend.refresh()
                    }
                    ListItem {
                        title: qsTr("Back")
                        iconName: "ios-arrow-back"
                        onClicked: app.popPage()
                    }

                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }
}
