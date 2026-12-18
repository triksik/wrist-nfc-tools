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
        { kind: "secret", name: "Secret",   icon: "ios-lock-outline",
          valueLabel: "Secret text",
          extraLabel: "Password (never shared)" },
        { kind: "bt",     name: "Bluetooth", icon: "ios-bluetooth-outline",
          valueLabel: "MAC AA:BB:CC:DD:EE:FF", extraLabel: "" },
        { kind: "crypto", name: "Crypto",   icon: "ios-cash-outline",
          valueLabel: "Wallet address",
          extraLabel: "bitcoin/ethereum/litecoin/dogecoin" },
        { kind: "totp",   name: "TOTP code", icon: "ios-timer-outline",
          valueLabel: "Base32 secret",
          extraLabel: "Issuer:Label" },
        { kind: "fortune", name: "Fortune", icon: "ios-happy-outline",
          valueLabel: "Lines, one per fortune", extraLabel: "" },
        { kind: "counter", name: "Counter", icon: "ios-calculator-outline",
          valueLabel: "Label", extraLabel: "Current count" },
        { kind: "custom", name: "Custom",   icon: "ios-barcode-outline",
          valueLabel: "Raw NDEF hex", extraLabel: "" }
    ]

    Settings {
        id: store
        property string profilesJson: ""
        property string pinHash: ""
        property string historyJson: "[]"
        property string savedDumpHex: ""
        property string savedTagsJson: "[]"
    }

    property var profiles: []
    property string activeId: ""
    property string lastReadHex: ""
    property var history: []
    property bool unlocked: false
    property string pendingPinAction: ""
    property var pendingProfile: null
    property string decryptPayloadHex: ""
    property string decryptResult: ""
    property string confirmTitle: ""
    property string confirmText: ""
    property string confirmAction: ""
    property string totpProfileId: ""
    property string generatedPassword: ""
    property int pwLength: 16
    property bool pwLower: true
    property bool pwUpper: true
    property bool pwDigits: true
    property bool pwSymbols: false
    property string diceResult: ""
    property var savedTags: []
    property var favoriteTags: []
    property int savedTagIndex: -1
    property string pendingSaveKind: ""
    property string dictStatus: ""
    property string pinError: ""
    property string totpNow: ""
    property string pendingTagPassword: ""
    property string pendingTagPack: ""

    // Form state, set before pushing the form page.
    property string formId: ""
    property string formKind: "url"
    property string formName: ""
    property string formValue: ""
    property string formExtra: ""

    NfcBackend {
        id: backend
        onLearnedTag: (ndefHex) => {
            app.addCustomProfile(ndefHex, "Learned tag", true)
            app.logHistory("Learned tag from phone")
            var payload = backend.secretPayloadInNdef(ndefHex)
            if (payload !== "") {
                app.decryptPayloadHex = payload
                app.decryptResult = ""
                stack.push(decryptPage)
            }
        }
        onTagRead: (ndefHex) => {
            app.lastReadHex = ndefHex
            app.logHistory("Read tag")
        }
        onCeTap: {
            app.logHistory("Phone tapped watch (share)")
            var p = app.activeProfile()
            if (p && p.kind === "counter") {
                var n = parseInt(p.extra)
                if (isNaN(n)) n = 0
                p.extra = String(n + 1)
                app.saveProfiles()
                app.applyActive()
            } else if (p && p.kind === "fortune") {
                app.applyActive() // next tap, next fortune
            }
        }
        onToolboxResult: (action, ok, detail) =>
            app.logHistory("Toolbox " + action + ": "
                           + (ok ? "ok" : "failed"))
        onDictProgress: (tried, total, found) => {
            app.dictStatus = found !== ""
                ? "Found: " + found
                : "Tried " + tried + " / " + total
        }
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

    function logHistory(msg) {
        var entry = { t: new Date().toISOString(), msg: msg }
        history.unshift(entry)
        if (history.length > 100)
            history = history.slice(0, 100)
        store.historyJson = JSON.stringify(history)
        history = history.slice()
    }

    function loadHistory() {
        try { history = JSON.parse(store.historyJson) }
        catch (e) { history = [] }
        if (!history) history = []
    }

    // PIN gate: runs action() after PIN entry when a PIN is
    // set; immediately when no PIN is set. Secret reveal/edit
    // always re-asks, even after launch unlock (SPEC).
    function pinGate(actionName, profile) {
        if (store.pinHash === "") {
            runPinAction(actionName, profile)
            return
        }
        pendingPinAction = actionName
        pendingProfile = profile
        stack.push(pinPage)
    }

    function runPinAction(actionName, profile) {
        if (actionName === "launch") {
            unlocked = true
        } else if (actionName === "revealSecret" && profile) {
            decryptPayloadHex = ""
            decryptResult = profile.value
            stack.push(decryptPage)
        } else if (actionName === "editSecret" && profile) {
            openForm(profile.id, profile.kind, profile.name,
                     profile.value, profile.extra)
        }
    }

    function askConfirm(title, text, action) {
        confirmTitle = title
        confirmText = text
        confirmAction = action
        stack.push(confirmPage)
    }

    function profileSubtitle(p) {
        if (!p) return ""
        if (p.kind === "secret")
            return "Secret · encrypted, password never shared"
        if (p.kind === "counter")
            return "Counter · " + p.value + ": " + p.extra
        if (p.kind === "fortune")
            return "Fortune · random line per tap"
        if (p.kind === "totp")
            return "TOTP · " + p.extra
        return kindInfo(p.kind).name + " · " + p.value
    }

    function loadSavedTags() {
        savedTags = []
        try {
            var lines = JSON.parse(store.savedTagsJson)
            for (var i = 0; i < lines.length; i++) {
                var tag = backend.parseSavedTagLine(lines[i])
                if (tag.name !== undefined)
                    savedTags.push(tag)
            }
        } catch (e) { savedTags = [] }
        savedTags = savedTags.slice()
        refreshFavorites()
    }

    function refreshFavorites() {
        favoriteTags = savedTags.filter(function(s) {
            return s.favorite
        })
    }

    function saveSavedTags() {
        var lines = []
        for (var i = 0; i < savedTags.length; i++) {
            var s = savedTags[i]
            lines.push(backend.makeSavedTagLine(
                s.name, s.uid, s.type, s.ndefHex, s.dumpHex,
                s.favorite))
        }
        store.savedTagsJson = JSON.stringify(lines)
        // Deep-copy so Repeater delegates (home favorites)
        // re-evaluate favorite/name after in-place edits.
        savedTags = savedTags.map(function(s) {
            return { name: s.name, uid: s.uid, type: s.type,
                     ndefHex: s.ndefHex, dumpHex: s.dumpHex,
                     favorite: s.favorite }
        })
        refreshFavorites()
    }

    function addSavedTag(name, uid, type, ndefHex, dumpHex) {
        savedTags.push({ name: name, uid: uid, type: type,
                         ndefHex: ndefHex, dumpHex: dumpHex,
                         favorite: false })
        saveSavedTags()
        logHistory("Saved tag: " + name)
    }

    function emulateSavedTag(tag) {
        if (tag.ndefHex !== "")
            backend.setActiveNdefHex(tag.ndefHex)
        logHistory("Emulating saved tag: " + tag.name)
        stack.push(sharePage)
        backend.setCardEmulation(true)
    }

    function totpProfile() {
        for (var i = 0; i < profiles.length; i++)
            if (profiles[i].id === totpProfileId)
                return profiles[i]
        return activeProfile()
    }

    function currentSavedTag() {
        return savedTagIndex >= 0
               && savedTagIndex < savedTags.length
               ? savedTags[savedTagIndex] : null
    }

    function rawHexCurrent() {
        var p = activeProfile()
        if (p && p.kind === "custom") return p.value
        return lastReadHex
    }

    function rawHexSource() {
        var p = activeProfile()
        if (p && p.kind === "custom")
            return "Active custom profile: " + p.name
        return lastReadHex !== "" ? "Last read tag"
                                  : "Nothing loaded yet"
    }

    function runConfirm(action) {
        if (action === "clone")
            backend.writeClone(store.savedDumpHex)
        else if (action === "erase")
            backend.eraseTag()
        else if (action === "format")
            backend.formatTag()
        else if (action === "setpwd")
            backend.setTagPassword(pendingTagPassword,
                                   pendingTagPack)
        else if (action === "removepwd")
            backend.removeTagPassword(pendingTagPassword)
        else if (action === "deletesaved") {
            savedTags.splice(savedTagIndex, 1)
            savedTagIndex = -1
            saveSavedTags()
            popPage()
        }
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
        loadHistory()
        loadSavedTags()
        applyActive()
        backend.refresh()
        if (store.pinHash !== "") {
            unlocked = false
            pendingPinAction = "launch"
            stack.push(pinPage)
        } else {
            unlocked = true
        }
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
                    Repeater {
                        model: app.favoriteTags
                        delegate: ListItem {
                            title: "* " + modelData.name
                            iconName: "ios-star-outline"
                            onClicked: app.emulateSavedTag(modelData)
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
                        title: qsTr("Saved tags")
                        iconName: "ios-archive-outline"
                        onClicked: stack.push(savedTagsPage)
                    }
                    ListItem {
                        title: qsTr("Detect reader")
                        iconName: "ios-eye-outline"
                        onClicked: stack.push(detectReaderPage)
                    }
                    ListItem {
                        title: qsTr("Tag toolbox")
                        iconName: "ios-construct-outline"
                        onClicked: stack.push(toolboxPage)
                    }
                    ListItem {
                        title: qsTr("Tools")
                        iconName: "ios-hammer-outline"
                        onClicked: stack.push(toolsPage)
                    }
                    ListItem {
                        title: qsTr("History")
                        iconName: "ios-time-outline"
                        onClicked: stack.push(historyPage)
                    }
                    ListItem {
                        title: qsTr("Settings")
                        iconName: "ios-settings-outline"
                        onClicked: stack.push(settingsPage)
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
                                if (modelData.kind === "totp") {
                                    app.totpProfileId = modelData.id
                                    stack.push(totpPage)
                                } else if (modelData.kind === "secret") {
                                    app.pinGate("revealSecret",
                                                modelData)
                                } else {
                                    stack.push(sharePage)
                                }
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
                            onClicked: {
                                if (modelData.kind === "secret")
                                    app.pinGate("editSecret",
                                                modelData)
                                else
                                    app.openForm(
                                        modelData.id, modelData.kind,
                                        modelData.name,
                                        modelData.value,
                                        modelData.extra)
                            }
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
                        text: app.profileSubtitle(
                                  app.activeProfile())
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
                    Item {
                        width: parent.width
                        visible: backend.chipGuess !== ""
                        height: visible
                                ? chipInfo.implicitHeight + Dims.h(2)
                                : 0
                        Label {
                            id: chipInfo
                            anchors.centerIn: parent
                            width: parent.width
                                   - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: backend.chipGuess
                                + (backend.lastTagMemoryBytes > 0
                                   ? " · " + backend.lastTagMemoryBytes
                                     + " B" : "")
                                + (backend.tagIsType2
                                   ? " · writable (Type 2)"
                                   : backend.tagIsMifareClassic
                                     ? " · locked behind Crypto1"
                                     : "")
                        }
                    }
                    ListItem {
                        title: qsTr("Save to library")
                        iconName: "ios-archive-outline"
                        visible: app.lastReadHex !== ""
                        onClicked: {
                            app.pendingSaveKind = "read"
                            stack.push(namePage)
                        }
                    }
                    ListItem {
                        title: qsTr("Decrypt secret")
                        iconName: "ios-lock-outline"
                        visible: app.lastReadHex !== ""
                            && backend.secretPayloadInNdef(
                                   app.lastReadHex) !== ""
                        onClicked: {
                            app.decryptPayloadHex =
                                backend.secretPayloadInNdef(
                                    app.lastReadHex)
                            app.decryptResult = ""
                            stack.push(decryptPage)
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
                        title: qsTr("Write profile")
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

    Component {
        id: pinPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Enter PIN"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol1.height
                clip: true
                Column {
                    id: pageCol1
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl1.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl1
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("App is locked. No PIN recovery exists.")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: pinField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("PIN")
                        }
                    }                    Item {
                        width: parent.width
                        visible: app.pinError !== ""
                        height: visible ? lbl2.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl2
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ff8080"
                            font.pixelSize: Dims.l(6)
                            text: app.pinError
                        }
                    }                    ListItem {
                        title: qsTr("Unlock")
                        iconName: "ios-unlock-outline"
                        onClicked: {
                            if (backend.pinVerify(pinField.text,
                                                  store.pinHash)) {
                                app.pinError = ""
                                var action = app.pendingPinAction
                                var profile = app.pendingProfile
                                app.pendingPinAction = ""
                                app.pendingProfile = null
                                app.popPage()
                                app.runPinAction(action, profile)
                            } else {
                                app.pinError = "Wrong PIN."
                            }
                        }
                    }
                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }


    Component {
        id: confirmPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: app.confirmTitle; z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol2.height
                clip: true
                Column {
                    id: pageCol2
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl3.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl3
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: app.confirmText
                        }
                    }                    ListItem {
                        title: qsTr("Yes, do it")
                        iconName: "ios-warning-outline"
                        onClicked: {
                            var action = app.confirmAction
                            app.popPage()
                            app.runConfirm(action)
                        }
                    }                    ListItem {
                        title: qsTr("Cancel")
                        iconName: "ios-close-circle-outline"
                        onClicked: app.popPage()
                    }
                    Item { width: parent.width; height: parent.width * 0.2 }
                }
            }
        }
    }


    Component {
        id: decryptPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Secret"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol3.height
                clip: true
                Column {
                    id: pageCol3
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        visible: app.decryptPayloadHex !== ""
                        height: visible ? lbl4.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl4
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("Encrypted secret. Enter its password.")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: decryptField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Password")
                        }
                    }                    ListItem {
                        title: qsTr("Decrypt")
                        iconName: "ios-lock-outline"
                        visible: app.decryptPayloadHex !== ""
                        onClicked: {
                            var r = backend.decryptSecretPayloadHex(
                                app.decryptPayloadHex,
                                decryptField.text)
                            if (r.ok) {
                                app.decryptResult = r.text
                                app.logHistory("Decrypted secret")
                            } else {
                                app.decryptResult = r.error
                                app.logHistory(
                                    "Decrypt failed (wrong password)")
                            }
                        }
                    }                    Item {
                        width: parent.width
                        visible: app.decryptResult !== ""
                        height: visible ? lbl5.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl5
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(7)
                            text: app.decryptResult
                        }
                    }                    ListItem {
                        title: qsTr("Share encrypted")
                        iconName: "ios-radio-outline"
                        onClicked: stack.push(sharePage)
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
        id: totpPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("TOTP code"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol4.height
                clip: true
                Column {
                    id: pageCol4
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl6.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl6
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: app.totpProfile() ? app.totpProfile().extra : ""
                        }
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl7.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl7
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(14)
                            text: app.totpNow
                        }
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl8.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl8
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("New code in ") + backend.totpSecondsLeft() + " s"
                        }
                    }                    ListItem {
                        title: qsTr("Share otpauth")
                        iconName: "ios-radio-outline"
                        onClicked: stack.push(sharePage)
                    }
                    Timer {
                        interval: 1000
                        running: true
                        repeat: true
                        triggeredOnStart: true
                        onTriggered: {
                            var p = app.totpProfile()
                            app.totpNow = p
                                ? backend.totpCode(p.value) : ""
                            if (app.totpNow === "")
                                app.totpNow = "bad secret"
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
        id: toolboxPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Tag toolbox"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol5.height
                clip: true
                Column {
                    id: pageCol5
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    ListItem {
                        title: backend.readerOn ? qsTr("Reader: on") : qsTr("Reader: off")
                        iconName: "ios-eye-outline"
                        onClicked: backend.setReaderMode(!backend.readerOn)
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl9.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl9
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }                    Item {
                        width: parent.width
                        visible: backend.chipGuess !== ""
                        height: visible ? lbl10.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl10
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: backend.chipGuess
                        }
                    }                    Item {
                        width: parent.width
                        visible: backend.tagIsMifareClassic
                        height: visible ? lbl11.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl11
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ff8080"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("MIFARE Classic: nfcd has no Crypto1 auth, sector tools unsupported here.")
                        }
                    }                    ListItem {
                        title: qsTr("Dump memory")
                        iconName: "ios-grid-outline"
                        onClicked: backend.dumpTag()
                    }                    ListItem {
                        title: qsTr("View dump")
                        iconName: "ios-eye-outline"
                        visible: backend.dumpHex !== ""
                        onClicked: stack.push(dumpPage)
                    }                    ListItem {
                        title: qsTr("Save for clone")
                        iconName: "ios-archive-outline"
                        visible: backend.dumpHex !== ""
                        onClicked: {
                            store.savedDumpHex = backend.dumpHex
                            app.logHistory("Saved dump for clone")
                        }
                    }                    ListItem {
                        title: qsTr("Write clone")
                        iconName: "ios-copy-outline"
                        visible: store.savedDumpHex !== ""
                        onClicked: app.askConfirm("Write clone?",
                "User pages of the tag in range will be "
                + "overwritten with the saved dump and "
                + "verified. UID/lock/config pages are "
                + "never written.", "clone")
                    }                    ListItem {
                        title: qsTr("Save to library")
                        iconName: "ios-archive-outline"
                        visible: backend.dumpHex !== ""
                        onClicked: {
                            app.pendingSaveKind = "dump"
                            stack.push(namePage)
                        }
                    }                    ListItem {
                        title: qsTr("Tag password")
                        iconName: "ios-key-outline"
                        onClicked: stack.push(tagPasswordPage)
                    }                    ListItem {
                        title: qsTr("Dictionary")
                        iconName: "ios-list-box-outline"
                        onClicked: stack.push(dictionaryPage)
                    }                    ListItem {
                        title: qsTr("Raw NDEF hex")
                        iconName: "ios-code"
                        onClicked: stack.push(rawHexPage)
                    }                    ListItem {
                        title: qsTr("Erase NDEF")
                        iconName: "ios-trash-outline"
                        onClicked: app.askConfirm("Erase tag?",
                "Writes an empty NDEF message to the tag.",
                "erase")
                    }                    ListItem {
                        title: qsTr("Format tag")
                        iconName: "ios-trash-outline"
                        onClicked: app.askConfirm("Format tag?",
                "Zeroes every user page. This cannot be "
                + "undone.", "format")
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
        id: dumpPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Memory dump"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol6.height
                clip: true
                Column {
                    id: pageCol6
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl12.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl12
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(4)
                            text: backend.dumpText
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
        id: tagPasswordPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Tag password"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol7.height
                clip: true
                Column {
                    id: pageCol7
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl13.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl13
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ff8080"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("NTAG/Ultralight. Password = first 4 chars, PACK = first 2. Wrong config can lock a tag permanently; this app never sets PROT/LOCK bits.")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: tagPwField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Password")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: tagPackField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("PACK (2 chars)")
                        }
                    }                    ListItem {
                        title: qsTr("Authenticate")
                        iconName: "ios-unlock-outline"
                        onClicked: backend.authenticateTag(tagPwField.text, tagPackField.text)
                    }                    ListItem {
                        title: qsTr("Set password")
                        iconName: "ios-lock-outline"
                        onClicked: {
                            app.pendingTagPassword = tagPwField.text
                            app.pendingTagPack = tagPackField.text
                            app.askConfirm("Set password?",
                                "Pages from 4 become protected. "
                                + "Forget the password and the "
                                + "tag stays locked. Continue?",
                                "setpwd")
                        }
                    }                    ListItem {
                        title: qsTr("Remove password")
                        iconName: "ios-unlock-outline"
                        onClicked: {
                            app.pendingTagPassword = tagPwField.text
                            app.askConfirm("Remove password?",
                                "Authenticates, then turns "
                                + "protection off (AUTH0=FF).",
                                "removepwd")
                        }
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl14.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl14
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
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
        id: dictionaryPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Dictionary"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol8.height
                clip: true
                Column {
                    id: pageCol8
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl15.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl15
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ff8080"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("Candidate passwords, comma separated. Warning: tags with an auth limit can lock after failed attempts.")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: dictField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("passwords, comma separated")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: dictPackField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Expected PACK")
                        }
                    }                    ListItem {
                        title: qsTr("Try passwords")
                        iconName: "ios-key-outline"
                        onClicked: {
                            var list = dictField.text.split(",")
                            for (var i = 0; i < list.length; i++)
                                list[i] = list[i].trim()
                            app.dictStatus = ""
                            backend.ntagDictionary(
                                list, dictPackField.text)
                        }
                    }                    Item {
                        width: parent.width
                        visible: app.dictStatus !== ""
                        height: visible ? lbl16.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl16
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: app.dictStatus
                        }
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl17.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl17
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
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
        id: rawHexPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Raw NDEF hex"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol9.height
                clip: true
                Column {
                    id: pageCol9
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl18.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl18
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: app.rawHexSource()
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: rawHexField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("NDEF hex")
                        }
                    }                    ListItem {
                        title: qsTr("Load current")
                        iconName: "ios-download-outline"
                        onClicked: rawHexField.text = app.rawHexCurrent()
                    }                    ListItem {
                        title: qsTr("Save as custom")
                        iconName: "ios-archive-outline"
                        onClicked: {
                            app.addCustomProfile(rawHexField.text,
                                                 "Raw NDEF", true)
                            app.logHistory("Saved raw NDEF profile")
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
        id: savedTagsPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Saved tags"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol10.height
                clip: true
                Column {
                    id: pageCol10
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        visible: app.savedTags.length === 0
                        height: visible ? lbl19.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl19
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("No saved tags yet. Read or dump a tag and save it, or add one manually.")
                        }
                    }
                    Repeater {
                        model: app.savedTags
                        delegate: ListItem {
                            title: (modelData.favorite ? "* " : "")
                                   + modelData.name
                            iconName: "ios-archive-outline"
                            onClicked: {
                                app.savedTagIndex = index
                                stack.push(savedTagPage)
                            }
                        }
                    }                    ListItem {
                        title: qsTr("Add manually")
                        iconName: "ios-add-circle-outline"
                        onClicked: stack.push(addSavedTagPage)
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
        id: savedTagPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: app.currentSavedTag() ? app.currentSavedTag().name : ""; z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol11.height
                clip: true
                Column {
                    id: pageCol11
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl20.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl20
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(6)
                            text: app.currentSavedTag() ? app.currentSavedTag().type : ""
                        }
                    }                    Item {
                        width: parent.width
                        visible: app.currentSavedTag() !== null
                        height: visible ? lbl21.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl21
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: app.currentSavedTag() && app.currentSavedTag().uid !== "" ? "UID: " + app.currentSavedTag().uid : ""
                        }
                    }                    Item {
                        width: parent.width
                        visible: app.currentSavedTag() !== null
                        height: visible ? lbl22.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl22
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: app.currentSavedTag() && app.currentSavedTag().dumpHex !== "" ? "Memory: " + (app.currentSavedTag().dumpHex.length / 2) + " B" : ""
                        }
                    }                    ListItem {
                        title: qsTr("Emulate")
                        iconName: "ios-radio-outline"
                        visible: app.currentSavedTag() !== null && app.currentSavedTag().ndefHex !== ""
                        onClicked: app.emulateSavedTag(app.currentSavedTag())
                    }                    ListItem {
                        title: qsTr("Write to tag")
                        iconName: "ios-cloud-upload-outline"
                        visible: app.currentSavedTag() !== null && app.currentSavedTag().ndefHex !== ""
                        onClicked: {
                            backend.setActiveNdefHex(
                                app.currentSavedTag().ndefHex)
                            backend.writeActiveToTag()
                        }
                    }                    ListItem {
                        title: app.currentSavedTag() && app.currentSavedTag().favorite ? qsTr("Unfavorite") : qsTr("Favorite")
                        iconName: "ios-star-outline"
                        onClicked: {
                            var s = app.savedTags[app.savedTagIndex]
                            s.favorite = !s.favorite
                            app.saveSavedTags()
                        }
                    }                    ListItem {
                        title: qsTr("Rename")
                        iconName: "ios-create-outline"
                        onClicked: {
                            app.pendingSaveKind = "rename"
                            stack.push(namePage)
                        }
                    }                    ListItem {
                        title: qsTr("Delete")
                        iconName: "ios-trash-outline"
                        onClicked: app.askConfirm("Delete saved tag?",
                "Removes it from the library on this watch.",
                "deletesaved")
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
        id: addSavedTagPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Add tag"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol12.height
                clip: true
                Column {
                    id: pageCol12
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: manualNameField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Name")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: manualUidField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("UID hex")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: manualTypeField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Type (e.g. NTAG215)")
                        }
                    }                    ListItem {
                        title: qsTr("Save")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: {
                            app.addSavedTag(
                                manualNameField.text || "Tag",
                                manualUidField.text,
                                manualTypeField.text || "manual",
                                "", "")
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
        id: namePage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Name"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol13.height
                clip: true
                Column {
                    id: pageCol13
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: saveNameField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Tag name")
                        }
                    }                    ListItem {
                        title: qsTr("Save")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: {
                            var name = saveNameField.text || "Tag"
                            if (app.pendingSaveKind === "read"
                                || app.pendingSaveKind === "dump") {
                                app.addSavedTag(name,
                                    backend.lastTagUid,
                                    backend.chipGuess,
                                    app.lastReadHex,
                                    backend.dumpHex)
                            } else if (app.pendingSaveKind
                                       === "rename") {
                                app.savedTags[app.savedTagIndex]
                                    .name = name
                                app.saveSavedTags()
                            }
                            app.pendingSaveKind = ""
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
        id: detectReaderPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Detect reader"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol14.height
                clip: true
                Column {
                    id: pageCol14
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl23.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl23
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("Turn sharing on, tap a phone/reader, and watch the APDUs it sends this watch.")
                        }
                    }                    ListItem {
                        title: backend.cardEmulationOn ? qsTr("Sharing: on") : qsTr("Sharing: off")
                        iconName: "ios-radio-outline"
                        onClicked: backend.setCardEmulation(!backend.cardEmulationOn)
                    }                    Item {
                        width: parent.width
                        height: visible ? lbl24.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl24
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: backend.statusText
                        }
                    }
                    Repeater {
                        model: backend.apduLog
                        delegate: Item {
                            width: parent.width
                            height: apduLine.implicitHeight + Dims.h(1)
                            Label {
                                id: apduLine
                                anchors.centerIn: parent
                                width: parent.width
                                       - Dims.w(app.round ? 24 : 12)
                                horizontalAlignment: Text.AlignHCenter
                                wrapMode: Text.Wrap
                                color: "#ffffff"
                                font.pixelSize: Dims.l(5)
                                text: modelData
                            }
                        }
                    }                    ListItem {
                        title: qsTr("Clear log")
                        iconName: "ios-trash-outline"
                        onClicked: backend.clearApduLog()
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
        id: historyPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("History"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol15.height
                clip: true
                Column {
                    id: pageCol15
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        visible: app.history.length === 0
                        height: visible ? lbl25.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl25
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: qsTr("Nothing yet.")
                        }
                    }
                    Repeater {
                        model: app.history
                        delegate: Item {
                            width: parent.width
                            height: histLine.implicitHeight + Dims.h(1)
                            Label {
                                id: histLine
                                anchors.centerIn: parent
                                width: parent.width
                                       - Dims.w(app.round ? 28 : 16)
                                horizontalAlignment: Text.AlignHCenter
                                wrapMode: Text.Wrap
                                color: "#ffffff"
                                font.pixelSize: Dims.l(5)
                                text: modelData.t.substring(0, 16)
                                      .replace("T", " ")
                                      + "  " + modelData.msg
                            }
                        }
                    }                    ListItem {
                        title: qsTr("Clear history")
                        iconName: "ios-trash-outline"
                        onClicked: {
                            app.history = []
                            store.historyJson = "[]"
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
        id: toolsPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Tools"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol16.height
                clip: true
                Column {
                    id: pageCol16
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    ListItem {
                        title: qsTr("Passwords")
                        iconName: "ios-key-outline"
                        onClicked: stack.push(pwGenPage)
                    }                    ListItem {
                        title: qsTr("Dice and coin")
                        iconName: "ios-cube-outline"
                        onClicked: stack.push(dicePage)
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
        id: pwGenPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Passwords"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol17.height
                clip: true
                Column {
                    id: pageCol17
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    ListItem {
                        title: qsTr("Length: ") + app.pwLength
                        iconName: "ios-settings-outline"
                        onClicked: app.pwLength = app.pwLength >= 24 ? 12 : app.pwLength + 4
                    }                    ListItem {
                        title: qsTr("Lowercase: ") + (app.pwLower ? "on" : "off")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: app.pwLower = !app.pwLower
                    }                    ListItem {
                        title: qsTr("Uppercase: ") + (app.pwUpper ? "on" : "off")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: app.pwUpper = !app.pwUpper
                    }                    ListItem {
                        title: qsTr("Digits: ") + (app.pwDigits ? "on" : "off")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: app.pwDigits = !app.pwDigits
                    }                    ListItem {
                        title: qsTr("Symbols: ") + (app.pwSymbols ? "on" : "off")
                        iconName: "ios-checkmark-circle-outline"
                        onClicked: app.pwSymbols = !app.pwSymbols
                    }                    ListItem {
                        title: qsTr("Generate")
                        iconName: "ios-refresh"
                        onClicked: app.generatedPassword = backend.generatePassword(
                app.pwLength, app.pwLower, app.pwUpper,
                app.pwDigits, app.pwSymbols)
                    }                    Item {
                        width: parent.width
                        visible: app.generatedPassword !== ""
                        height: visible ? lbl26.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl26
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(7)
                            text: app.generatedPassword
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: pwSaveField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("Secret password (for save)")
                        }
                    }                    ListItem {
                        title: qsTr("Save as secret")
                        iconName: "ios-lock-outline"
                        visible: app.generatedPassword !== ""
                        onClicked: {
                            if (app.generatedPassword !== ""
                                && pwSaveField.text !== "") {
                                app.profiles.push({
                                    id: app.newId(),
                                    name: "Generated password",
                                    kind: "secret",
                                    value: app.generatedPassword,
                                    extra: pwSaveField.text })
                                app.saveProfiles()
                                app.logHistory(
                                    "Saved generated password")
                                app.popPage()
                            }
                        }
                    }                    ListItem {
                        title: qsTr("Save as text")
                        iconName: "ios-document-outline"
                        visible: app.generatedPassword !== ""
                        onClicked: {
                            if (app.generatedPassword !== "") {
                                app.profiles.push({
                                    id: app.newId(),
                                    name: "Generated password",
                                    kind: "text",
                                    value: app.generatedPassword,
                                    extra: "" })
                                app.saveProfiles()
                                app.popPage()
                            }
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
        id: dicePage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Dice and coin"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol18.height
                clip: true
                Column {
                    id: pageCol18
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        visible: app.diceResult !== ""
                        height: visible ? lbl27.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl27
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#ffffff"
                            font.pixelSize: Dims.l(12)
                            text: app.diceResult
                        }
                    }                    ListItem {
                        title: qsTr("Roll d6")
                        iconName: "ios-cube-outline"
                        onClicked: app.diceResult = "d6: " + (backend.randomBelow(6) + 1)
                    }                    ListItem {
                        title: qsTr("Roll d20")
                        iconName: "ios-cube-outline"
                        onClicked: app.diceResult = "d20: " + (backend.randomBelow(20) + 1)
                    }                    ListItem {
                        title: qsTr("Flip coin")
                        iconName: "ios-cash-outline"
                        onClicked: app.diceResult = backend.randomBelow(2) === 0 ? "Heads" : "Tails"
                    }                    ListItem {
                        title: qsTr("Share result")
                        iconName: "ios-radio-outline"
                        visible: app.diceResult !== ""
                        onClicked: {
                            if (app.diceResult !== "") {
                                app.profiles.push({
                                    id: app.newId(), name: "Dice",
                                    kind: "text",
                                    value: app.diceResult,
                                    extra: "" })
                                app.activeId =
                                    app.profiles[
                                        app.profiles.length - 1].id
                                app.saveProfiles()
                                app.applyActive()
                                stack.push(sharePage)
                            }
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
        id: settingsPage
        Item {
            property var pop
            property int depth: 0
            FlatMesh {
                anchors.fill: parent
                centerColor: "#04252E"
                outerColor: "#0E7C86"
                animated: false
            }
            PageHeader { text: qsTr("Settings"); z: 5 }
            Flickable {
                anchors.fill: parent
                contentHeight: pageCol19.height
                clip: true
                Column {
                    id: pageCol19
                    width: parent.width
                    Item { width: parent.width; height: parent.width * 0.2 }
                    Item {
                        width: parent.width
                        height: visible ? lbl28.implicitHeight + Dims.h(2) : 0
                        Label {
                            id: lbl28
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 28 : 16)
                            horizontalAlignment: Text.AlignHCenter
                            wrapMode: Text.Wrap
                            color: "#8e8e8e"
                            font.pixelSize: Dims.l(6)
                            text: store.pinHash !== "" ? qsTr("PIN lock is on. Asked on launch and before secret reveal/edit. No recovery.") : qsTr("PIN lock is off. Set a 4-8 digit PIN; there is no recovery if forgotten.")
                        }
                    }                    Item {
                        width: parent.width
                        height: Dims.h(15)
                        TextField {
                            id: newPinField
                            anchors.centerIn: parent
                            width: parent.width - Dims.w(app.round ? 30 : 20)
                            height: Dims.h(13)
                            fontPixelSize: Dims.l(6)
                            previewText: qsTr("New PIN (4-8 digits)")
                        }
                    }                    ListItem {
                        title: qsTr("Set PIN")
                        iconName: "ios-lock-outline"
                        onClicked: {
                            if (newPinField.text.length >= 4
                                && newPinField.text.length <= 8) {
                                store.pinHash = backend.pinHash(
                                    newPinField.text)
                                app.unlocked = true
                                app.logHistory("PIN lock set")
                                app.popPage()
                            }
                        }
                    }                    ListItem {
                        title: qsTr("Remove PIN")
                        iconName: "ios-unlock-outline"
                        visible: store.pinHash !== ""
                        onClicked: {
                            store.pinHash = ""
                            app.logHistory("PIN lock removed")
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


}
