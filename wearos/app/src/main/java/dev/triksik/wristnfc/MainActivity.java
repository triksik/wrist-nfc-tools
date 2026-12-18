package dev.triksik.wristnfc;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.nfc.FormatException;
import android.nfc.NdefMessage;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.cardemulation.CardEmulation;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/**
 * Wrist NFC Tools, Wear OS side. One activity, screens rebuilt as plain
 * view trees (zero dependencies, like Pocket Arcade). Dark UI, generous
 * edge padding so round screens don't clip, large tap targets, crown
 * scrolling.
 *
 * The honest platform split (see SPEC.md): most Wear OS watches do not
 * expose tag reading to apps, only host card emulation. So Share/Learn
 * (watch-as-tag) work wherever HCE exists, while Read/Write are
 * capability-gated on FEATURE_NFC and explain themselves when absent.
 */
public class MainActivity extends Activity {

    private enum Screen {
        HOME, PROFILES, SHARE, LEARN, READ, WRITE, DIAGNOSTICS,
        KIND_PICKER, FORM, PROFILE_MENU, DELETE_CONFIRM
    }

    private static final String[] KINDS = {
            "url", "text", "phone", "email", "sms", "geo", "vcard", "wifi" };
    private static final String[] KIND_LABELS = {
            "Link (URL)", "Text", "Phone number", "Email", "SMS",
            "Location (lat,lon)", "Contact (vCard)", "Wi-Fi network" };

    private Screen screen = Screen.HOME;
    private ScrollView scrollView;
    private LinearLayout content;

    // Form / menu state
    private String formKind = "url";
    private ProfileStore.Profile editing;   // null = new profile
    private ProfileStore.Profile menuFor;

    // Read/write state
    private String readStatus = "";
    private String readUid = "";
    private String readTechs = "";
    private List<String> readLines;
    private String readRawHex = "";
    private String writeStatus = "";
    private boolean writeArmed = true;

    // Share/learn live status, updated by HCE broadcasts
    private TextView liveStatus;

    private final BroadcastReceiver nfcReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ProfileStore.ACTION_TAP.equals(intent.getAction())) {
                if (liveStatus != null) {
                    liveStatus.setText("Reader connected just now — "
                            + "keep the phone against the watch.");
                }
            } else if (ProfileStore.ACTION_LEARNED.equals(intent.getAction())) {
                // A tag was written to us; it is already the active profile.
                if (screen == Screen.LEARN || screen == Screen.SHARE) {
                    show(screen);
                }
            }
        }
    };

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ProfileStore.load(this); // seeds sample profiles on first run
        IntentFilter filter = new IntentFilter();
        filter.addAction(ProfileStore.ACTION_TAP);
        filter.addAction(ProfileStore.ACTION_LEARNED);
        registerReceiver(nfcReceiver, filter);
        show(Screen.HOME);
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(nfcReceiver);
        } catch (IllegalArgumentException e) {
            // Already unregistered; nothing to do.
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // While we are in the foreground, our HCE service should win the
        // NDEF AID over any other "other"-category service.
        setPreferredHce(true);
        if (screen == Screen.READ || screen == Screen.WRITE) {
            enableReaderIfPossible();
        }
    }

    @Override
    protected void onPause() {
        disableReader();
        setPreferredHce(false);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case HOME:
                super.onBackPressed();
                break;
            case FORM:
            case PROFILE_MENU:
            case DELETE_CONFIRM:
            case KIND_PICKER:
                show(Screen.PROFILES);
                break;
            default:
                show(Screen.HOME);
                break;
        }
    }

    /** Crown / rotary bezel scrolling, same pattern as Pocket Arcade. */
    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL
                && (e.getSource() & InputDevice.SOURCE_ROTARY_ENCODER) != 0
                && scrollView != null) {
            float v = e.getAxisValue(MotionEvent.AXIS_SCROLL);
            scrollView.smoothScrollBy(0, Math.round(v * dp(48)));
            return true;
        }
        return super.onGenericMotionEvent(e);
    }

    // ------------------------------------------------------------------
    // Capability checks — the ground truth, per device
    // ------------------------------------------------------------------

    private NfcAdapter adapter() {
        try {
            return NfcAdapter.getDefaultAdapter(this);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean hasFeature(String feature) {
        return getPackageManager().hasSystemFeature(feature);
    }

    private boolean readerAvailable() {
        NfcAdapter a = adapter();
        return a != null && a.isEnabled()
                && hasFeature(PackageManager.FEATURE_NFC);
    }

    private boolean hceAvailable() {
        NfcAdapter a = adapter();
        return a != null && a.isEnabled()
                && hasFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION);
    }

    private void setPreferredHce(boolean preferred) {
        NfcAdapter a = adapter();
        if (a == null) return;
        try {
            CardEmulation ce = CardEmulation.getInstance(a);
            ComponentName service = new ComponentName(this, NfcHceService.class);
            if (preferred) {
                ce.setPreferredService(this, service);
            } else {
                ce.unsetPreferredService(this);
            }
        } catch (RuntimeException e) {
            // No HCE on this watch, or NFC off. Share screen says so.
        }
    }

    // ------------------------------------------------------------------
    // Screen scaffolding
    // ------------------------------------------------------------------

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void show(Screen next) {
        if (next != Screen.READ && next != Screen.WRITE) {
            disableReader();
        }
        screen = next;
        liveStatus = null;

        scrollView = new ScrollView(this);
        // Deep teal, matching the AsteroidOS FlatMesh center (#04252E):
        // NFC's color on both platforms, not plain black.
        scrollView.setBackgroundColor(0xFF04252E);
        scrollView.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // Generous padding: on a round watch the corners are not there.
        content.setPadding(dp(34), dp(26), dp(34), dp(34));
        scrollView.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scrollView);

        switch (next) {
            case HOME:           buildHome(); break;
            case PROFILES:       buildProfiles(); break;
            case SHARE:          buildShare(); break;
            case LEARN:          buildLearn(); break;
            case READ:           buildRead(); break;
            case WRITE:          buildWrite(); break;
            case DIAGNOSTICS:    buildDiagnostics(); break;
            case KIND_PICKER:    buildKindPicker(); break;
            case FORM:           buildForm(); break;
            case PROFILE_MENU:   buildProfileMenu(); break;
            case DELETE_CONFIRM: buildDeleteConfirm(); break;
        }
        if (next == Screen.READ || next == Screen.WRITE) {
            enableReaderIfPossible();
        }
    }

    private TextView title(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(20);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 0, 0, dp(10));
        content.addView(t);
        return t;
    }

    private TextView body(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFCCCCCC);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(2), 0, dp(8));
        content.addView(t);
        return t;
    }

    private TextView small(String text) {
        TextView t = body(text);
        t.setTextSize(12);
        t.setTextColor(0xFF999999);
        return t;
    }

    private Button button(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0A3A47);
        bg.setCornerRadius(dp(26));
        bg.setStroke(dp(1), 0xFF0E7C86);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        content.addView(b);
        return b;
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private static String kindLabel(String kind) {
        for (int i = 0; i < KINDS.length; i++) {
            if (KINDS[i].equals(kind)) return KIND_LABELS[i];
        }
        if ("custom".equals(kind)) return "Learned / saved tag";
        return kind;
    }

    // ------------------------------------------------------------------
    // Screens: home, profiles, share, learn
    // ------------------------------------------------------------------

    private void buildHome() {
        title("Wrist NFC Tools");
        ProfileStore.Profile active = ProfileStore.activeProfile(this);
        body("Active: " + active.name + "\n" + active.summary());
        button("Share — tap a phone", v -> show(Screen.SHARE));
        button("Profiles", v -> show(Screen.PROFILES));
        button("Learn from phone", v -> show(Screen.LEARN));
        button("Read a tag", v -> show(Screen.READ));
        button("Write a tag", v -> show(Screen.WRITE));
        button("Diagnostics", v -> show(Screen.DIAGNOSTICS));
        if (!hceAvailable()) {
            small("Note: card emulation is not available right now "
                    + "(NFC off, or this watch has no HCE). See Diagnostics.");
        }
    }

    private void buildProfiles() {
        title("Profiles");
        ProfileStore.Data data = ProfileStore.load(this);
        for (ProfileStore.Profile p : data.profiles) {
            boolean active = p.id.equals(data.activeId);
            Button b = button((active ? "● " : "") + p.name + "\n" + p.summary(), v -> {
                ProfileStore.setActive(this, p.id);
                show(Screen.SHARE);
            });
            b.setOnLongClickListener(v -> {
                menuFor = p;
                show(Screen.PROFILE_MENU);
                return true;
            });
        }
        small("Tap = share it. Long-press = edit / delete.");
        button("+ Add profile", v -> {
            editing = null;
            show(Screen.KIND_PICKER);
        });
        button("Back", v -> show(Screen.HOME));
    }

    private void buildShare() {
        ProfileStore.Profile active = ProfileStore.activeProfile(this);
        title(active.name);
        body(kindLabel(active.kind) + "\n" + active.summary());
        if (hceAvailable()) {
            body("Hold a phone against the watch.\n"
                    + "The phone gets this profile, like tapping an NFC tag.");
        } else {
            body("Card emulation is not available on this watch right now, "
                    + "so a tap will not answer. Check NFC is on — "
                    + "Diagnostics shows exactly what this watch exposes.");
        }
        long lastTap = ProfileStore.lastTapMs(this);
        liveStatus = small(lastTap == 0
                ? "No reader has connected yet."
                : "Last reader: " + DateFormat.getTimeInstance(DateFormat.SHORT)
                        .format(new Date(lastTap)));
        button("Change profile", v -> show(Screen.PROFILES));
        button("Back", v -> show(Screen.HOME));
    }

    private void buildLearn() {
        title("Learn from phone");
        body("Turn the watch into a blank tag:\n"
                + "1. Open an NFC writing app on a phone (e.g. NFC Tools).\n"
                + "2. Build a record there and choose Write.\n"
                + "3. Hold the phone against this watch.\n\n"
                + "What the phone writes becomes a new \"Learned tag\" "
                + "profile here, ready to share back.");
        if (!hceAvailable()) {
            body("Card emulation is not available right now, so the phone "
                    + "will not see the watch as a tag. See Diagnostics.");
        }
        String learnedId = ProfileStore.lastLearnedId(this);
        ProfileStore.Data data = ProfileStore.load(this);
        ProfileStore.Profile learned = learnedId == null
                ? null : ProfileStore.find(data, learnedId);
        if (learned != null) {
            body("Last learned: " + learned.summary());
            try {
                for (String line : NdefCodec.decodeToLines(
                        NdefCodec.fromHex(learned.value))) {
                    small(line);
                }
            } catch (RuntimeException e) {
                small("(stored message could not be decoded)");
            }
        }
        liveStatus = small("Waiting for a phone to write…");
        button("Share active profile", v -> show(Screen.SHARE));
        button("Back", v -> show(Screen.HOME));
    }

    // ------------------------------------------------------------------
    // Screens: add / edit profile
    // ------------------------------------------------------------------

    private void buildKindPicker() {
        title("New profile");
        for (int i = 0; i < KINDS.length; i++) {
            final String kind = KINDS[i];
            button(KIND_LABELS[i], v -> {
                formKind = kind;
                show(Screen.FORM);
            });
        }
        button("Back", v -> show(Screen.PROFILES));
    }

    private EditText field(String hint, String value, boolean multiline) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value == null ? "" : value);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF777777);
        e.setTextSize(15);
        e.setMinHeight(dp(52));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF062E3A);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFF0E7C86);
        e.setBackground(bg);
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (multiline) {
            e.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            e.setMinLines(4);
        } else {
            e.setSingleLine(true);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        e.setLayoutParams(lp);
        content.addView(e);
        return e;
    }

    private void buildForm() {
        String kind = editing != null ? editing.kind : formKind;
        title(editing != null ? "Edit profile" : "New " + kindLabel(kind));
        if ("custom".equals(kind)) {
            body("This is a learned/saved tag. Its raw NDEF message is "
                    + "kept as-is; you can rename it here.");
        }
        EditText nameField = field("Name",
                editing != null ? editing.name : "", false);

        String valueHint;
        String extraHint = null;
        boolean multiline = false;
        switch (kind) {
            case "url":   valueHint = "https://example.org"; break;
            case "text":  valueHint = "Text to share"; multiline = true; break;
            case "phone": valueHint = "Phone number"; break;
            case "email": valueHint = "Email address"; break;
            case "sms":   valueHint = "Phone number"; extraHint = "Message (optional)"; break;
            case "geo":   valueHint = "lat,lon"; break;
            case "vcard":
                valueHint = "vCard text";
                multiline = true;
                break;
            case "wifi":  valueHint = "Network name (SSID)";
                          extraHint = "Password (empty = open)"; break;
            default:      valueHint = "Value"; break;
        }
        String initialValue = editing != null ? editing.value : "";
        if (editing == null && "vcard".equals(kind)) {
            initialValue = "BEGIN:VCARD\nVERSION:3.0\nFN:Your Name\n"
                    + "TEL:+123456789\nEMAIL:you@example.org\nEND:VCARD";
        }
        final EditText valueField = "custom".equals(kind)
                ? null : field(valueHint, initialValue, multiline);
        final EditText extraField = extraHint == null ? null
                : field(extraHint, editing != null ? editing.extra : "", false);
        if ("wifi".equals(kind)) {
            extraField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        small("Tip: long values are easier to write from a phone — "
                + "see Learn from phone.");

        button("Save", v -> {
            String name = nameField.getText().toString().trim();
            String value = valueField == null
                    ? editing.value : valueField.getText().toString().trim();
            String extra = extraField == null
                    ? (editing != null ? editing.extra : "")
                    : extraField.getText().toString();
            if (!"wifi".equals(kind)) extra = extra.trim();
            if (name.length() == 0) {
                toast("Give the profile a name.");
                return;
            }
            if (value.length() == 0) {
                toast("The value is empty.");
                return;
            }
            try {
                // Encode once here so oversize/invalid profiles are
                // caught at save time, not at tap time.
                NdefCodec.encodeProfile(kind, value, extra);
            } catch (IllegalArgumentException e) {
                toast(e.getMessage());
                return;
            }
            ProfileStore.Profile p = new ProfileStore.Profile(
                    editing != null ? editing.id : null, name, kind, value, extra);
            ProfileStore.upsert(this, p);
            ProfileStore.setActive(this, p.id);
            editing = null;
            show(Screen.SHARE);
        });
        button("Cancel", v -> {
            editing = null;
            show(Screen.PROFILES);
        });
    }

    private void buildProfileMenu() {
        if (menuFor == null) {
            show(Screen.PROFILES);
            return;
        }
        title(menuFor.name);
        body(kindLabel(menuFor.kind) + "\n" + menuFor.summary());
        button("Share", v -> {
            ProfileStore.setActive(this, menuFor.id);
            show(Screen.SHARE);
        });
        button("Edit", v -> {
            editing = menuFor;
            show(Screen.FORM);
        });
        button("Delete", v -> show(Screen.DELETE_CONFIRM));
        button("Back", v -> show(Screen.PROFILES));
    }

    private void buildDeleteConfirm() {
        if (menuFor == null) {
            show(Screen.PROFILES);
            return;
        }
        title("Delete?");
        body("\"" + menuFor.name + "\" will be removed from this watch.");
        button("Delete profile", v -> {
            ProfileStore.delete(this, menuFor.id);
            menuFor = null;
            show(Screen.PROFILES);
        });
        button("Keep it", v -> show(Screen.PROFILE_MENU));
    }

    // ------------------------------------------------------------------
    // Screens: read / write real tags (capability-gated)
    // ------------------------------------------------------------------

    private void readerUnavailableText() {
        NfcAdapter a = adapter();
        if (a == null) {
            body("This watch has no NFC adapter that apps can see.");
        } else if (!a.isEnabled()) {
            body("NFC is turned off. Turn it on in watch Settings, "
                    + "then come back.");
        } else {
            body("This watch does not expose tag reading to apps — its "
                    + "NFC is for payments / card emulation only. That is "
                    + "a platform limit on most Wear OS watches, not a "
                    + "fault. Share and Learn still work: the watch acts "
                    + "as the tag instead.");
        }
    }

    private void buildRead() {
        title("Read a tag");
        if (!readerAvailable()) {
            readerUnavailableText();
            button("Diagnostics", v -> show(Screen.DIAGNOSTICS));
            button("Back", v -> show(Screen.HOME));
            return;
        }
        body("Hold a tag against the watch.");
        if (readStatus.length() > 0) body(readStatus);
        if (readUid.length() > 0) {
            small("UID: " + readUid);
            small("Tech: " + readTechs);
            if (readLines != null) {
                for (String line : readLines) small(line);
            }
            if (readRawHex.length() > 0) {
                button("Save as profile", v -> {
                    ProfileStore.Profile p = new ProfileStore.Profile(
                            null, "Saved tag", "custom", readRawHex, "");
                    ProfileStore.upsert(this, p);
                    ProfileStore.setActive(this, p.id);
                    toast("Saved and made active.");
                    show(Screen.SHARE);
                });
            }
        }
        button("Back", v -> show(Screen.HOME));
    }

    private void buildWrite() {
        title("Write a tag");
        ProfileStore.Profile active = ProfileStore.activeProfile(this);
        body("Writes the active profile:\n" + active.name + "\n" + active.summary());
        if (!readerAvailable()) {
            readerUnavailableText();
            button("Diagnostics", v -> show(Screen.DIAGNOSTICS));
            button("Back", v -> show(Screen.HOME));
            return;
        }
        body(writeArmed
                ? "Hold a writable NFC tag against the watch."
                : "Done with that tag. Arm again to write another.");
        if (writeStatus.length() > 0) body(writeStatus);
        if (!writeArmed) {
            button("Write another tag", v -> {
                writeArmed = true;
                writeStatus = "";
                show(Screen.WRITE);
            });
        }
        small("Tags are never made read-only here — that cannot be undone.");
        button("Change profile", v -> show(Screen.PROFILES));
        button("Back", v -> show(Screen.HOME));
    }

    // ------------------------------------------------------------------
    // Reader mode
    // ------------------------------------------------------------------

    private void enableReaderIfPossible() {
        if (!readerAvailable()) return;
        try {
            int flags = NfcAdapter.FLAG_READER_NFC_A
                    | NfcAdapter.FLAG_READER_NFC_B
                    | NfcAdapter.FLAG_READER_NFC_F
                    | NfcAdapter.FLAG_READER_NFC_V
                    | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK;
            adapter().enableReaderMode(this, tag -> {
                // Binder thread: do the tag I/O here, post UI after.
                if (screen == Screen.READ) {
                    handleReadTag(tag);
                } else if (screen == Screen.WRITE) {
                    handleWriteTag(tag);
                }
            }, flags, null);
        } catch (RuntimeException e) {
            // FEATURE_NFC said yes but the stack said no; stay truthful.
            runOnUiThread(() -> {
                readStatus = "Reader mode was refused: " + e.getMessage();
                writeStatus = readStatus;
                if (screen == Screen.READ || screen == Screen.WRITE) show(screen);
            });
        }
    }

    private void disableReader() {
        NfcAdapter a = adapter();
        if (a == null) return;
        try {
            a.disableReaderMode(this);
        } catch (RuntimeException e) {
            // Reader mode was not on; fine.
        }
    }

    private void handleReadTag(Tag tag) {
        String uid = NdefCodec.toColonHex(tag.getId());
        StringBuilder techs = new StringBuilder();
        for (String tech : tag.getTechList()) {
            if (techs.length() > 0) techs.append(", ");
            techs.append(tech.substring(tech.lastIndexOf('.') + 1));
        }
        List<String> lines = null;
        String rawHex = "";
        String status;
        Ndef ndef = Ndef.get(tag);
        if (ndef != null) {
            NdefMessage message = ndef.getCachedNdefMessage();
            if (message != null) {
                byte[] raw = message.toByteArray();
                rawHex = NdefCodec.toHex(raw);
                lines = NdefCodec.decodeToLines(raw);
                status = "Tag read. Type " + ndef.getType() + ", "
                        + (ndef.isWritable() ? "writable" : "read-only")
                        + ", max " + ndef.getMaxSize() + " bytes.";
            } else {
                status = "NDEF tag, but it holds no message.";
            }
        } else if (NdefFormatable.get(tag) != null) {
            status = "Blank tag that can be formatted as NDEF "
                    + "(Write a tag can do that).";
        } else {
            status = "Tag seen, but it is not an NDEF tag this app can decode.";
        }
        final String fStatus = status;
        final List<String> fLines = lines;
        final String fRaw = rawHex;
        runOnUiThread(() -> {
            readUid = uid;
            readTechs = techs.toString();
            readLines = fLines;
            readRawHex = fRaw;
            readStatus = fStatus;
            if (screen == Screen.READ) show(Screen.READ);
        });
    }

    private void handleWriteTag(Tag tag) {
        if (!writeArmed) return;
        byte[] messageBytes;
        try {
            messageBytes = ProfileStore.activeMessage(this);
        } catch (RuntimeException e) {
            postWriteResult("Could not encode the active profile: " + e.getMessage());
            return;
        }
        NdefMessage message;
        try {
            message = new NdefMessage(messageBytes);
        } catch (FormatException e) {
            postWriteResult("Active profile is not a valid NDEF message.");
            return;
        }
        Ndef ndef = Ndef.get(tag);
        if (ndef != null) {
            try {
                ndef.connect();
                if (!ndef.isWritable()) {
                    postWriteResult("That tag is read-only; nothing written.");
                    return;
                }
                if (messageBytes.length > ndef.getMaxSize()) {
                    postWriteResult("Profile is " + messageBytes.length
                            + " bytes but the tag holds " + ndef.getMaxSize() + ".");
                    return;
                }
                ndef.writeNdefMessage(message);
                postWriteResult("Written to tag (" + messageBytes.length + " bytes).");
            } catch (IOException | FormatException e) {
                postWriteResult("Write failed: " + e.getMessage()
                        + " — hold the tag steady and try again.");
            } finally {
                try {
                    ndef.close();
                } catch (IOException e) {
                    // Already gone.
                }
            }
            return;
        }
        NdefFormatable formatable = NdefFormatable.get(tag);
        if (formatable != null) {
            try {
                formatable.connect();
                formatable.format(message);
                postWriteResult("Tag formatted and written ("
                        + messageBytes.length + " bytes).");
            } catch (IOException | FormatException e) {
                postWriteResult("Format/write failed: " + e.getMessage());
            } finally {
                try {
                    formatable.close();
                } catch (IOException e) {
                    // Already gone.
                }
            }
            return;
        }
        postWriteResult("That tag does not accept NDEF writes.");
    }

    private void postWriteResult(String status) {
        runOnUiThread(() -> {
            writeStatus = status;
            writeArmed = false;
            if (screen == Screen.WRITE) show(Screen.WRITE);
        });
    }

    // ------------------------------------------------------------------
    // Diagnostics: plain words, nothing assumed from the model
    // ------------------------------------------------------------------

    private void buildDiagnostics() {
        title("Diagnostics");
        NfcAdapter a = adapter();
        boolean featureNfc = hasFeature(PackageManager.FEATURE_NFC);
        boolean featureHce = hasFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION);

        body(Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")");
        small("NFC adapter: " + (a == null ? "not visible to apps"
                : a.isEnabled() ? "present, on" : "present, OFF"));
        small("Tag reading (FEATURE_NFC): " + (featureNfc
                ? "exposed — Read/Write should work"
                : "NOT exposed — payments/HCE only, like most Wear OS watches"));
        small("Card emulation (HCE): " + (featureHce
                ? "exposed — Share/Learn should work"
                : "NOT exposed"));

        if (a != null) {
            try {
                CardEmulation ce = CardEmulation.getInstance(a);
                ComponentName service = new ComponentName(this, NfcHceService.class);
                small("This app is default for 'other' AIDs: "
                        + yesNo(ce.isDefaultServiceForCategory(
                                service, CardEmulation.CATEGORY_OTHER)));
                small("This app is default for payment AIDs: "
                        + yesNo(ce.isDefaultServiceForCategory(
                                service, CardEmulation.CATEGORY_PAYMENT))
                        + " (expected: no — we never touch payments)");
            } catch (RuntimeException e) {
                small("Card emulation defaults: could not query ("
                        + e.getMessage() + ")");
            }
        }
        ProfileStore.Profile active = ProfileStore.activeProfile(this);
        small("Active profile: " + active.name + " (" + active.kind + ")");
        long lastTap = ProfileStore.lastTapMs(this);
        small("Last reader tap: " + (lastTap == 0 ? "never"
                : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        .format(new Date(lastTap))));
        button("Back", v -> show(Screen.HOME));
    }

    private static String yesNo(boolean value) {
        return value ? "yes" : "no";
    }
}
