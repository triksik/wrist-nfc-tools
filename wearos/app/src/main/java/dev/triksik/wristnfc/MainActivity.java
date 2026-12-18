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
import android.nfc.FormatException;
import android.nfc.NdefMessage;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.cardemulation.CardEmulation;
import android.nfc.tech.Ndef;
import android.nfc.tech.MifareClassic;
import android.nfc.tech.NdefFormatable;
import android.nfc.tech.NfcA;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Wrist NFC Tools, Wear OS side. One activity, screens rebuilt as plain
 * view trees (zero dependencies, like Pocket Arcade). The presentation
 * matches the AsteroidOS version: faceted deep-teal FlatMesh-style
 * background, centred light PageHeader titles, and bare icon+text list
 * rows with no pills or cards. Generous edge padding so round screens
 * don't clip, large tap targets, crown scrolling.
 *
 * The honest platform split (see SPEC.md): most Wear OS watches do not
 * expose tag reading to apps, only host card emulation. So Share/Learn
 * (watch-as-tag) work wherever HCE exists, while Read/Write are
 * capability-gated on FEATURE_NFC and explain themselves when absent.
 */
public class MainActivity extends Activity {

    private enum Screen {
        HOME, PROFILES, SHARE, LEARN, READ, WRITE, DIAGNOSTICS,
        KIND_PICKER, FORM, PROFILE_MENU, DELETE_CONFIRM,
        TOOLS, PASSGEN, DICE, TOOLBOX, DUMP, CLONE, ERASE, NTAG,
        MIFARE, HISTORY, HEX, PIN, PIN_SETTINGS, DECRYPT,
        SAVED, SAVED_DETAIL, SAVED_ADD, DETECT
    }

    /** What the next tag presented to the reader should do. */
    private enum ReaderOp {
        NONE, DUMP, CLONE, ERASE, NTAG_SET, NTAG_REMOVE, NTAG_AUTH_DUMP,
        MIFARE_DUMP, MIFARE_WRITE
    }

    private static final String[] KINDS = {
            "url", "text", "phone", "email", "sms", "geo", "vcard", "wifi",
            "secret", "bt", "crypto", "totp", "fortune", "counter" };
    private static final String[] KIND_LABELS = {
            "Link (URL)", "Text", "Phone number", "Email", "SMS",
            "Location (lat,lon)", "Contact (vCard)", "Wi-Fi network",
            "Encrypted secret", "Bluetooth pairing", "Crypto address",
            "TOTP code", "Fortune (random line)", "Tap counter" };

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

    // v0.2 state
    private ReaderOp pendingOp = ReaderOp.NONE;
    private String toolboxStatus = "";
    private List<String> dumpLines;
    private String dumpInfo = "";
    private List<String> mifareLines;
    private EditText opPasswordField;
    private EditText opPackField;
    private EditText opKeyField;
    private EditText opBlockField;
    private EditText opHexField;
    private Runnable afterPin;
    private String pinPurpose = "";
    private byte[] decryptPayload;
    private String decryptResult = "";
    private ProfileStore.Profile hexFor;
    private int passLength = 16;
    private boolean passLower = true, passUpper = true,
            passDigits = true, passSymbols = true;
    private String generatedPassword = "";
    private String diceResult = "";
    private ProfileStore.SavedTag savedFor;
    private String readAtqa = "";
    private String readSak = "";
    private String readChip = "";
    private byte[] lastDumpMemory;
    private int lastDumpPages = 0;
    private String lastDumpUid = "";
    private String lastDumpAtqa = "";
    private String lastDumpSak = "";
    private EditText opKeysField;
    private final android.os.Handler ticker = new android.os.Handler();
    private Runnable tickRunnable;

    private final BroadcastReceiver nfcReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ProfileStore.ACTION_APDU.equals(intent.getAction())) {
                if (screen == Screen.DETECT) show(Screen.DETECT);
            } else if (ProfileStore.ACTION_TAP.equals(intent.getAction())) {
                if (liveStatus != null) {
                    liveStatus.setText("Reader connected just now — "
                            + "keep the phone against the watch.");
                }
            } else if (ProfileStore.ACTION_LEARNED.equals(intent.getAction())) {
                // A tag was written to us; it is already the active profile.
                ProfileStore.Profile learned = ProfileStore.activeProfile(context);
                byte[] payload = "custom".equals(learned.kind)
                        ? safeSecretPayload(learned.value) : null;
                if (payload != null) {
                    decryptPayload = payload;
                    decryptResult = "";
                    show(Screen.DECRYPT);
                } else if (screen == Screen.LEARN || screen == Screen.SHARE) {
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
        filter.addAction(ProfileStore.ACTION_APDU);
        registerReceiver(nfcReceiver, filter);
        if (ProfileStore.hasPin(this)) {
            requirePin("Enter your PIN to open the app.", () -> show(Screen.HOME));
        } else {
            show(Screen.HOME);
        }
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
        if (isReaderScreen(screen)) {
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
            case PASSGEN:
            case DICE:
            case PIN_SETTINGS:
                show(Screen.TOOLS);
                break;
            case DUMP:
            case CLONE:
            case ERASE:
            case NTAG:
            case MIFARE:
                pendingOp = ReaderOp.NONE;
                show(Screen.TOOLBOX);
                break;
            case HEX:
                show(Screen.PROFILE_MENU);
                break;
            case SAVED_DETAIL:
            case SAVED_ADD:
                show(Screen.SAVED);
                break;
            case PIN:
                // No way around the PIN except leaving the app.
                super.onBackPressed();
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

    private boolean isReaderScreen(Screen s) {
        return s == Screen.READ || s == Screen.WRITE || s == Screen.TOOLBOX
                || s == Screen.DUMP || s == Screen.CLONE || s == Screen.ERASE
                || s == Screen.NTAG || s == Screen.MIFARE;
    }

    private void show(Screen next) {
        if (!isReaderScreen(next)) {
            disableReader();
            pendingOp = ReaderOp.NONE;
        }
        if (tickRunnable != null) {
            ticker.removeCallbacks(tickRunnable);
            tickRunnable = null;
        }
        screen = next;
        liveStatus = null;

        // Same UI as AsteroidOS: the faceted teal mesh stays fixed
        // while the bare list rows scroll over it.
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF04252E);
        root.addView(new AsteroidUi.MeshView(this),
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.TRANSPARENT);
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // Generous padding: on a round watch the corners are not there.
        content.setPadding(dp(24), dp(28), dp(24), dp(38));
        scrollView.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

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
            case TOOLS:          buildTools(); break;
            case PASSGEN:        buildPassgen(); break;
            case DICE:           buildDice(); break;
            case TOOLBOX:        buildToolbox(); break;
            case DUMP:           buildDump(); break;
            case CLONE:          buildClone(); break;
            case ERASE:          buildErase(); break;
            case NTAG:           buildNtag(); break;
            case MIFARE:         buildMifare(); break;
            case HISTORY:        buildHistory(); break;
            case HEX:            buildHex(); break;
            case PIN:            buildPin(); break;
            case PIN_SETTINGS:   buildPinSettings(); break;
            case DECRYPT:        buildDecrypt(); break;
            case SAVED:          buildSaved(); break;
            case SAVED_DETAIL:   buildSavedDetail(); break;
            case SAVED_ADD:      buildSavedAdd(); break;
            case DETECT:         buildDetect(); break;
        }
        if (isReaderScreen(next)) {
            enableReaderIfPossible();
        }
    }

    private static Typeface lightTypeface() {
        // AsteroidOS launcher text is a light sans; fall back gracefully
        // on watches whose font stack lacks the named family.
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        return light != null ? light : Typeface.DEFAULT;
    }

    /** Centred white PageHeader title, AsteroidOS proportion. */
    private TextView title(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(22);
        t.setTypeface(lightTypeface());
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), 0, dp(8), dp(14));
        content.addView(t);
        return t;
    }

    /** Grey secondary/status text, centred like the launcher pages. */
    private TextView body(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFB4B4B4);
        t.setTextSize(15);
        t.setTypeface(lightTypeface());
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.12f);
        t.setPadding(dp(4), dp(2), dp(4), dp(10));
        content.addView(t);
        return t;
    }

    private TextView small(String text) {
        TextView t = body(text);
        t.setTextSize(13);
        t.setTextColor(0xFF9A9A9A);
        return t;
    }

    /** Big centred code/result, like the AsteroidOS TOTP page. */
    private TextView bigCode(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(40);
        t.setTypeface(lightTypeface());
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(4), 0, dp(6));
        content.addView(t);
        return t;
    }

    /**
     * Bare AsteroidOS list row: large white outline icon, large white
     * primary text, optional grey secondary line, no pill/card/border —
     * only a subtle pressed ripple. Text after the first newline is the
     * secondary line. Leading marker glyphs from callers (star, plus,
     * check) become the icon instead of text.
     */
    private View button(String text, View.OnClickListener listener) {
        return row(null, text, listener);
    }

    private View button(String icon, String text,
                        View.OnClickListener listener) {
        return row(icon, text, listener);
    }

    /** Non-clickable status row (e.g. "Reader: off" in the toolbox). */
    private View statusRow(String icon, String text) {
        return row(icon, text, null);
    }

    private View row(String icon, String text,
                     View.OnClickListener listener) {
        String[] lines = text.split("\n", -1);
        String primary = lines[0].trim();
        StringBuilder secondary = new StringBuilder();
        for (int i = 1; i < lines.length; i++) {
            if (secondary.length() > 0) secondary.append("\n");
            secondary.append(lines[i].trim());
        }
        boolean checked = primary.startsWith("\u2713 ");
        if (primary.startsWith("\u2605 ") || primary.startsWith("\u2606 ")) {
            // AsteroidOS marks favorites with a plain asterisk in text.
            primary = "* " + primary.substring(2);
        } else if (primary.startsWith("+ ") || checked) {
            primary = primary.substring(2);
        }
        if (icon == null) icon = iconFor(primary, checked);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(2), dp(7), dp(2), dp(7));
        if (listener != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setBackground(AsteroidUi.rowBackground());
            row.setOnClickListener(listener);
        }
        row.setContentDescription(primary);

        AsteroidUi.IconView iconView = new AsteroidUi.IconView(this, icon);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                dp(38), dp(38));
        iconLp.setMargins(0, 0, dp(15), 0);
        row.addView(iconView, iconLp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        TextView primaryView = new TextView(this);
        primaryView.setText(primary);
        primaryView.setTextColor(Color.WHITE);
        primaryView.setTextSize(19);
        primaryView.setTypeface(lightTypeface());
        primaryView.setLineSpacing(0, 1.05f);
        texts.addView(primaryView);
        if (secondary.length() > 0) {
            TextView secondaryView = new TextView(this);
            secondaryView.setText(secondary.toString());
            secondaryView.setTextColor(0xFF9A9A9A);
            secondaryView.setTextSize(13);
            secondaryView.setTypeface(lightTypeface());
            secondaryView.setPadding(0, dp(2), 0, 0);
            texts.addView(secondaryView);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        row.setLayoutParams(lp);
        content.addView(row);
        return row;
    }

    /** Icon for a profile kind, matching the AsteroidOS profile list. */
    private static String iconForKind(String kind) {
        switch (kind) {
            case "url":     return "link";
            case "text":    return "doc";
            case "phone":   return "phone";
            case "email":   return "mail";
            case "sms":     return "chat";
            case "geo":     return "pin";
            case "vcard":   return "person";
            case "wifi":    return "wifi";
            case "secret":  return "lock";
            case "bt":      return "bluetooth";
            case "crypto":  return "crypto";
            case "totp":    return "timer";
            case "fortune": return "smile";
            case "counter": return "hash";
            default:        return "archive";
        }
    }

    /** Best-matching outline icon for a row label. */
    private static String iconFor(String label, boolean checked) {
        String s = label.toLowerCase(java.util.Locale.US);
        if (s.equals("back")) return "back";
        if (s.startsWith("* ") || s.contains("favorite")) return "star";
        if (s.startsWith("add")) return "plus";
        if (checked) return "check-circle";
        if (s.equals("lowercase") || s.equals("uppercase")
                || s.equals("digits") || s.equals("symbols")) return "circle";
        if (s.contains("shorter")) return "minus";
        if (s.contains("longer")) return "plus";
        if (s.contains("delete") || s.contains("clear")
                || s.contains("erase")) return "trash";
        if (s.contains("cancel")) return "close";
        if (s.contains("keep it") || s.equals("done")) return "check";
        if (s.contains("edit") || s.contains("rename")) return "pencil";
        if (s.contains("diagnostics")) return "pulse";
        if (s.contains("history")) return "history";
        if (s.contains("detect reader")) return "radio";
        if (s.contains("saved") || s.contains("tag library")) return "archive";
        if (s.contains("toolbox")) return "wrench";
        if (s.contains("mifare")) return "card";
        if (s.contains("clone")) return "copy";
        if (s.contains("dump") || s.contains("memory")) return "hash";
        if (s.contains("raw ndef") || s.contains("hex")) return "code";
        if (s.contains("decrypt") || s.contains("unlock")) return "unlock";
        if (s.contains("remove password")) return "unlock";
        if (s.contains("password") || s.contains("pin")) return "key";
        if (s.contains("authenticate")) return "key";
        if (s.contains("generate")) return "refresh";
        if (s.contains("dice") || s.contains("roll")
                || s.contains("flip coin")) return "dice";
        if (s.contains("tools")) return "gear";
        if (s.contains("profiles") || s.contains("change profile")) return "list";
        if (s.contains("learn")) return "download";
        if (s.contains("read") || s.contains("view")
                || s.contains("reveal")) return "eye";
        if (s.contains("write")) return "upload";
        if (s.contains("share") || s.contains("emulate")) return "radio";
        if (s.contains("waiting")) return "clock";
        if (s.contains("arm")) return "play";
        if (s.contains("save")) return "check";
        for (int i = 0; i < KINDS.length; i++) {
            if (KIND_LABELS[i].toLowerCase(java.util.Locale.US).equals(s)) {
                return iconForKind(KINDS[i]);
            }
        }
        return "tag";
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
        title("NFC Tools");
        ProfileStore.Profile active = ProfileStore.activeProfile(this);
        if (hceAvailable()) {
            body("Active: " + active.name + "\n" + active.summary());
        } else {
            body("Card emulation is not available right now "
                    + "(NFC off, or this watch has no HCE). See Diagnostics.");
        }
        for (ProfileStore.SavedTag fav : ProfileStore.loadSavedTags(this)) {
            if (!fav.favorite) continue;
            button("star", "★ " + fav.name + "\n" + fav.summary(), v -> {
                savedFor = fav;
                show(Screen.SAVED_DETAIL);
            });
        }
        button("Profiles", v -> show(Screen.PROFILES));
        button("Share", v -> show(Screen.SHARE));
        button("Saved tags", v -> show(Screen.SAVED));
        button("Detect reader", v -> show(Screen.DETECT));
        button("Tag toolbox", v -> show(Screen.TOOLBOX));
        button("Learn from phone", v -> show(Screen.LEARN));
        button("Read a tag", v -> show(Screen.READ));
        button("Write a tag", v -> show(Screen.WRITE));
        button("Tools", v -> show(Screen.TOOLS));
        button("History", v -> show(Screen.HISTORY));
        button("Diagnostics", v -> show(Screen.DIAGNOSTICS));
    }

    private void buildProfiles() {
        title("Profiles");
        ProfileStore.Data data = ProfileStore.load(this);
        for (ProfileStore.Profile p : data.profiles) {
            boolean active = p.id.equals(data.activeId);
            View b = button(iconForKind(p.kind),
                    p.name + (active ? " ·" : "") + "\n" + p.summary(), v -> {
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
        boolean totp = "totp".equals(active.kind);
        title(totp ? "TOTP code" : active.name);
        body(totp ? active.name
                        + (active.extra.length() > 0 ? "\n" + active.extra : "")
                  : kindLabel(active.kind) + "\n" + active.summary());
        if (hceAvailable()) {
            body("Hold a phone against the watch.\n"
                    + "The phone gets this profile, like tapping an NFC tag.");
        } else {
            body("Card emulation is not available on this watch right now, "
                    + "so a tap will not answer. Check NFC is on — "
                    + "Diagnostics shows exactly what this watch exposes.");
        }
        if (totp) {
            final TextView codeView = bigCode("");
            final TextView countView = small("");
            tickRunnable = new Runnable() {
                @Override public void run() {
                    try {
                        codeView.setText(Totp.code(active.value,
                                System.currentTimeMillis()));
                        countView.setText("New code in "
                                + Totp.secondsRemaining(System.currentTimeMillis())
                                + " s");
                    } catch (RuntimeException e) {
                        codeView.setText("Bad TOTP secret");
                        countView.setText(e.getMessage());
                    }
                    ticker.postDelayed(this, 1000);
                }
            };
            ticker.post(tickRunnable);
            small("Tapping shares the otpauth link.");
        }
        if ("secret".equals(active.kind)) {
            small("Shared encrypted (AES-256-GCM). The phone only gets "
                    + "ciphertext; the password stays on this watch.");
        }
        if ("fortune".equals(active.kind)) {
            small("Each tap serves a random line.");
        }
        if ("counter".equals(active.kind)) {
            small("Each tap increments the counter for the next tap.");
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
            button(iconForKind(kind), KIND_LABELS[i], v -> {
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
        e.setHintTextColor(0xFF8A8A8A);
        e.setTextSize(17);
        e.setTypeface(lightTypeface());
        e.setMinHeight(dp(56));
        // Minimal AsteroidOS-style field: transparent, teal underline.
        e.setBackground(new AsteroidUi.UnderlineDrawable(
                getResources().getDisplayMetrics().density));
        e.setPadding(dp(2), dp(12), dp(2), dp(10));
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
        lp.setMargins(0, dp(4), 0, dp(8));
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
            case "secret": valueHint = "Secret text"; multiline = true;
                          extraHint = "Password (never shared)"; break;
            case "bt":    valueHint = "AA:BB:CC:DD:EE:FF"; break;
            case "crypto": valueHint = "Wallet address";
                          extraHint = "bitcoin/ethereum/litecoin/dogecoin"; break;
            case "totp":  valueHint = "Base32 secret";
                          extraHint = "Issuer or Issuer:Label"; break;
            case "fortune": valueHint = "One fortune per line"; multiline = true; break;
            case "counter": valueHint = "Label (e.g. Taps)";
                          extraHint = "Current count"; break;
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
        if ("wifi".equals(kind) || "secret".equals(kind)) {
            extraField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        if ("secret".equals(kind)) {
            small("Shared as AES-256-GCM ciphertext. Whoever taps gets "
                    + "gibberish without the password. If you forget the "
                    + "password, the secret is gone — no recovery.");
        }
        if ("totp".equals(kind)) {
            small("The watch shows the live 6-digit code. Tapping shares "
                    + "the otpauth link, which lets the phone generate "
                    + "codes too — only tap phones you trust.");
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
        if ("secret".equals(menuFor.kind)) {
            button("Reveal secret", v -> requirePin(
                    "PIN needed to reveal a secret.", () -> {
                        decryptPayload = null;
                        decryptResult = menuFor.value;
                        show(Screen.DECRYPT);
                    }));
        }
        if ("custom".equals(menuFor.kind)
                && safeSecretPayload(menuFor.value) != null) {
            button("Decrypt secret", v -> {
                decryptPayload = safeSecretPayload(menuFor.value);
                decryptResult = "";
                show(Screen.DECRYPT);
            });
        }
        if ("custom".equals(menuFor.kind)) {
            button("Save to tag library", v -> {
                ProfileStore.SavedTag tag = new ProfileStore.SavedTag();
                tag.name = menuFor.name;
                tag.type = "Learned tag";
                tag.ndefHex = menuFor.value;
                ProfileStore.upsertSavedTag(this, tag);
                toast("Saved to the tag library.");
                show(Screen.SAVED);
            });
            button("Raw NDEF hex", v -> {
                hexFor = menuFor;
                show(Screen.HEX);
            });
        }
        button("Edit", v -> {
            if ("secret".equals(menuFor.kind)) {
                requirePin("PIN needed to edit a secret.", () -> {
                    editing = menuFor;
                    show(Screen.FORM);
                });
            } else {
                editing = menuFor;
                show(Screen.FORM);
            }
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
            if (readChip.length() > 0) body(readChip);
            small("UID: " + readUid);
            if (readAtqa.length() > 0) {
                small("ATQA " + readAtqa + " · SAK " + readSak);
            }
            small("Tech: " + readTechs);
            button("Save to tag library", v -> {
                ProfileStore.SavedTag tag = new ProfileStore.SavedTag();
                tag.name = readChip.length() > 0 ? readChip : "Saved tag";
                tag.type = readChip;
                tag.uid = readUid;
                tag.atqa = readAtqa;
                tag.sak = readSak;
                tag.ndefHex = readRawHex;
                ProfileStore.upsertSavedTag(this, tag);
                toast("Saved to the tag library.");
                show(Screen.SAVED);
            });
            if (readLines != null) {
                for (String line : readLines) small(line);
            }
            if (readRawHex.length() > 0
                    && safeSecretPayload(readRawHex) != null) {
                button("Decrypt secret", v -> {
                    decryptPayload = safeSecretPayload(readRawHex);
                    decryptResult = "";
                    show(Screen.DECRYPT);
                });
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
                } else if (pendingOp != ReaderOp.NONE) {
                    handleToolboxTag(tag);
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
        String atqa = "";
        String sak = "";
        String chip = "";
        NfcA nfca = NfcA.get(tag);
        if (nfca != null) {
            byte[] atqaBytes = nfca.getAtqa();
            int atqaValue = atqaBytes != null && atqaBytes.length == 2
                    ? ((atqaBytes[0] & 0xFF) << 8) | (atqaBytes[1] & 0xFF) : 0;
            int sakValue = nfca.getSak() & 0xFF;
            atqa = String.format(java.util.Locale.US, "%04X", atqaValue);
            sak = String.format(java.util.Locale.US, "%02X", sakValue);
            chip = TagTools.identifyChip(atqaValue, sakValue,
                    tag.getId() == null ? 0 : tag.getId().length, 0);
        }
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
        ProfileStore.addHistory(this, "Read tag " + uid);
        final String fStatus = status;
        final List<String> fLines = lines;
        final String fRaw = rawHex;
        final String fAtqa = atqa;
        final String fSak = sak;
        final String fChip = chip;
        runOnUiThread(() -> {
            readUid = uid;
            readAtqa = fAtqa;
            readSak = fSak;
            readChip = fChip;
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
        ProfileStore.addHistory(this, "Write: " + status);
        runOnUiThread(() -> {
            writeStatus = status;
            writeArmed = false;
            if (screen == Screen.WRITE) show(Screen.WRITE);
        });
    }

    // ------------------------------------------------------------------
    // v0.2: PIN, decrypt, tools, toolbox, history, hex
    // ------------------------------------------------------------------

    private byte[] safeSecretPayload(String hex) {
        try {
            return NdefCodec.secretPayloadOf(NdefCodec.fromHex(hex));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private TextView mono(String text) {
        TextView t = small(text);
        t.setTypeface(Typeface.MONOSPACE);
        t.setGravity(Gravity.LEFT);
        t.setTextSize(11);
        return t;
    }

    /** Gate an action behind the app PIN when one is set. */
    private void requirePin(String purpose, Runnable action) {
        if (!ProfileStore.hasPin(this)) {
            action.run();
            return;
        }
        pinPurpose = purpose;
        afterPin = action;
        show(Screen.PIN);
    }

    private void buildPin() {
        title("PIN lock");
        body(pinPurpose);
        EditText pinField = field("PIN (4-8 digits)", "", false);
        pinField.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        button("Unlock", v -> {
            String pin = pinField.getText().toString().trim();
            if (ProfileStore.verifyPin(this, pin)) {
                Runnable action = afterPin;
                afterPin = null;
                if (action != null) action.run();
                else show(Screen.HOME);
            } else {
                toast("Wrong PIN.");
            }
        });
        small("No PIN recovery exists. Forget it and the app stays locked "
                + "until its data is cleared (profiles included).");
    }

    private void buildPinSettings() {
        title("App PIN");
        boolean has = ProfileStore.hasPin(this);
        body(has ? "A PIN is set. It is asked on launch and before "
                        + "revealing or editing secrets."
                 : "No PIN set. A PIN locks the app and secret profiles "
                        + "behind 4-8 digits.");
        EditText current = has ? field("Current PIN", "", false) : null;
        if (current != null) current.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        EditText next = field(has ? "New PIN" : "Choose a PIN (4-8 digits)", "", false);
        next.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        button(has ? "Change PIN" : "Set PIN", v -> {
            if (has && !ProfileStore.verifyPin(this,
                    current.getText().toString().trim())) {
                toast("Current PIN is wrong.");
                return;
            }
            String pin = next.getText().toString().trim();
            if (!SecretCrypto.isValidPin(pin)) {
                toast("PIN must be 4-8 digits.");
                return;
            }
            ProfileStore.setPin(this, pin);
            toast("PIN set. There is no recovery if you forget it.");
            show(Screen.TOOLS);
        });
        if (has) {
            button("Remove PIN", v -> {
                if (!ProfileStore.verifyPin(this,
                        current.getText().toString().trim())) {
                    toast("Current PIN is wrong.");
                    return;
                }
                ProfileStore.clearPin(this);
                toast("PIN removed.");
                show(Screen.TOOLS);
            });
        }
        small("Warning: no PIN recovery. A forgotten PIN means clearing "
                + "app data, profiles and secrets included.");
        button("Back", v -> show(Screen.TOOLS));
    }

    private void buildDecrypt() {
        title("Secret");
        if (decryptResult != null && decryptResult.length() > 0) {
            body(decryptResult);
            button("Save as text profile", v -> {
                ProfileStore.Profile p = new ProfileStore.Profile(
                        null, "Decrypted secret", "text", decryptResult, "");
                ProfileStore.upsert(this, p);
                toast("Saved as a text profile (not encrypted).");
                show(Screen.PROFILES);
            });
            button("Done", v -> show(Screen.HOME));
            return;
        }
        if (decryptPayload == null) {
            body("No encrypted secret loaded.");
            button("Back", v -> show(Screen.HOME));
            return;
        }
        body("This is an encrypted secret (AES-256-GCM). "
                + "Enter its password to read it on this watch.");
        EditText pw = field("Password", "", false);
        pw.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        button("Decrypt", v -> {
            try {
                decryptResult = SecretCrypto.decrypt(
                        pw.getText().toString(), decryptPayload);
                ProfileStore.addHistory(this, "Decrypted a secret");
                show(Screen.DECRYPT);
            } catch (IllegalArgumentException e) {
                ProfileStore.addHistory(this, "Decrypt failed (wrong password)");
                toast(e.getMessage());
            }
        });
        button("Back", v -> show(Screen.HOME));
    }

    private void buildTools() {
        title("Tools");
        button("key", "Passwords", v -> show(Screen.PASSGEN));
        button("dice", "Dice and coin", v -> show(Screen.DICE));
        button("App PIN", v -> show(Screen.PIN_SETTINGS));
        button("History", v -> show(Screen.HISTORY));
        button("Back", v -> show(Screen.HOME));
    }

    private void buildPassgen() {
        title("Passwords");
        body("Length: " + passLength);
        button("Shorter", v -> {
            if (passLength > 8) passLength -= 2;
            show(Screen.PASSGEN);
        });
        button("Longer", v -> {
            if (passLength < 32) passLength += 2;
            show(Screen.PASSGEN);
        });
        button((passLower ? "✓ " : "") + "lowercase", v -> {
            passLower = !passLower; show(Screen.PASSGEN);
        });
        button((passUpper ? "✓ " : "") + "UPPERCASE", v -> {
            passUpper = !passUpper; show(Screen.PASSGEN);
        });
        button((passDigits ? "✓ " : "") + "digits", v -> {
            passDigits = !passDigits; show(Screen.PASSGEN);
        });
        button((passSymbols ? "✓ " : "") + "symbols", v -> {
            passSymbols = !passSymbols; show(Screen.PASSGEN);
        });
        button("Generate", v -> {
            try {
                generatedPassword = FunTools.generatePassword(passLength,
                        passLower, passUpper, passDigits, passSymbols);
            } catch (IllegalArgumentException e) {
                toast(e.getMessage());
            }
            show(Screen.PASSGEN);
        });
        if (generatedPassword.length() > 0) {
            mono(generatedPassword);
            EditText pw = field("Password to encrypt it with", "", false);
            pw.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            button("Save as encrypted secret", v -> {
                String password = pw.getText().toString();
                if (password.length() == 0) {
                    toast("Type a password to encrypt it with.");
                    return;
                }
                ProfileStore.Profile p = new ProfileStore.Profile(null,
                        "Generated password", "secret", generatedPassword, password);
                ProfileStore.upsert(this, p);
                ProfileStore.setActive(this, p.id);
                generatedPassword = "";
                toast("Saved as an encrypted secret profile.");
                show(Screen.SHARE);
            });
            button("Save as plain text profile", v -> {
                ProfileStore.Profile p = new ProfileStore.Profile(null,
                        "Generated password", "text", generatedPassword, "");
                ProfileStore.upsert(this, p);
                ProfileStore.setActive(this, p.id);
                generatedPassword = "";
                show(Screen.SHARE);
            });
        }
        button("Back", v -> show(Screen.TOOLS));
    }

    private void buildDice() {
        title("Dice and coin");
        if (diceResult.length() > 0) bigCode(diceResult);
        java.security.SecureRandom random = new java.security.SecureRandom();
        button("Roll d6", v -> {
            diceResult = "d6 · " + FunTools.rollDie(6, random);
            show(Screen.DICE);
        });
        button("Roll d20", v -> {
            diceResult = "d20 · " + FunTools.rollDie(20, random);
            show(Screen.DICE);
        });
        button("Flip coin", v -> {
            diceResult = FunTools.flipCoin(random);
            show(Screen.DICE);
        });
        if (diceResult.length() > 0) {
            button("Share result by tap", v -> {
                ProfileStore.Profile p = new ProfileStore.Profile(null,
                        "Dice result", "text", diceResult, "");
                ProfileStore.upsert(this, p);
                ProfileStore.setActive(this, p.id);
                show(Screen.SHARE);
            });
        }
        button("Back", v -> show(Screen.TOOLS));
    }

    private void buildHistory() {
        title("History");
        List<String> history = ProfileStore.loadHistory(this);
        if (history.isEmpty()) {
            body("Nothing yet. Taps, learns, reads, writes and decrypts "
                    + "will show up here (never secret text or passwords).");
        }
        for (String entry : history) {
            int bar = entry.indexOf('|');
            String when = "";
            String what = entry;
            if (bar > 0) {
                try {
                    when = DateFormat.getDateTimeInstance(
                            DateFormat.SHORT, DateFormat.SHORT)
                            .format(new Date(Long.parseLong(entry.substring(0, bar))));
                } catch (NumberFormatException e) {
                    when = "";
                }
                what = entry.substring(bar + 1);
            }
            small(when + "\n" + what);
        }
        if (!history.isEmpty()) {
            button("Clear history", v -> {
                ProfileStore.clearHistory(this);
                show(Screen.HISTORY);
            });
        }
        button("Back", v -> show(Screen.HOME));
    }

    private void buildHex() {
        if (hexFor == null) {
            show(Screen.PROFILES);
            return;
        }
        title("Raw NDEF hex");
        body(hexFor.name);
        try {
            for (String line : NdefCodec.decodeToLines(
                    NdefCodec.fromHex(hexFor.value))) {
                small(line);
            }
        } catch (RuntimeException e) {
            small("(stored message could not be decoded)");
        }
        EditText hexField = field("NDEF message hex", hexFor.value, true);
        hexField.setTypeface(Typeface.MONOSPACE);
        hexField.setTextSize(11);
        button("Save hex", v -> {
            String hex = hexField.getText().toString();
            try {
                byte[] msg = NdefCodec.fromHex(hex);
                if (!NdefCodec.isValidMessage(msg)) {
                    toast("That hex is not a valid NDEF message.");
                    return;
                }
                hexFor.value = NdefCodec.toHex(msg);
                ProfileStore.upsert(this, hexFor);
                toast("Saved.");
                show(Screen.PROFILE_MENU);
            } catch (IllegalArgumentException e) {
                toast(e.getMessage());
            }
        });
        button("Back", v -> show(Screen.PROFILE_MENU));
    }

    // ------------------------------------------------------------------
    // Tag toolbox screens (reader-gated)
    // ------------------------------------------------------------------

    private boolean toolboxGate() {
        if (readerAvailable()) return true;
        readerUnavailableText();
        button("Diagnostics", v -> show(Screen.DIAGNOSTICS));
        button("Back", v -> show(Screen.HOME));
        return false;
    }

    private void buildToolbox() {
        title("Tag toolbox");
        statusRow("eye", readerAvailable() ? "Reader: on" : "Reader: off");
        if (!toolboxGate()) return;
        body("Real tag surgery, where this watch exposes a reader. "
                + "NTAG/Ultralight and MIFARE Classic tools below; "
                + "anything the hardware hides is reported, not faked.");
        if (toolboxStatus.length() > 0) body(toolboxStatus);
        button("Memory dump", v -> {
            pendingOp = ReaderOp.DUMP;
            toolboxStatus = "Hold an NTAG/Ultralight tag against the watch…";
            show(Screen.DUMP);
        });
        button("Clone saved dump", v -> show(Screen.CLONE));
        button("Erase / format tag", v -> show(Screen.ERASE));
        button("NTAG password", v -> show(Screen.NTAG));
        button("MIFARE Classic", v -> show(Screen.MIFARE));
        button("Back", v -> show(Screen.HOME));
    }

    private void buildDump() {
        title("Memory dump");
        if (!toolboxGate()) return;
        if (toolboxStatus.length() > 0) body(toolboxStatus);
        if (dumpInfo.length() > 0) small(dumpInfo);
        if (dumpLines != null) {
            for (String line : dumpLines) mono(line);
            button("Save dump to tag library", v -> {
                if (lastDumpMemory == null) return;
                ProfileStore.SavedTag tag = new ProfileStore.SavedTag();
                int atqaValue = parseHexInt(lastDumpAtqa);
                int sakValue = parseHexInt(lastDumpSak);
                tag.type = TagTools.identifyChip(atqaValue, sakValue,
                        lastDumpUid.replace(":", "").length() / 2, lastDumpPages);
                tag.name = tag.type + " " + lastDumpUid;
                tag.uid = lastDumpUid;
                tag.atqa = lastDumpAtqa;
                tag.sak = lastDumpSak;
                tag.pages = lastDumpPages;
                tag.dumpHex = NdefCodec.toHex(lastDumpMemory);
                byte[] ndef = TagTools.extractNdefFromDump(lastDumpMemory);
                tag.ndefHex = ndef == null ? "" : NdefCodec.toHex(ndef);
                ProfileStore.upsertSavedTag(this, tag);
                toast("Saved to the tag library.");
                show(Screen.SAVED);
            });
            button("Clone this dump to a tag", v -> show(Screen.CLONE));
        }
        button(pendingOp == ReaderOp.DUMP ? "Waiting for tag…" : "Dump another tag",
                v -> {
                    pendingOp = ReaderOp.DUMP;
                    toolboxStatus = "Hold an NTAG/Ultralight tag against the watch…";
                    show(Screen.DUMP);
                });
        button("Back", v -> {
            pendingOp = ReaderOp.NONE;
            show(Screen.TOOLBOX);
        });
    }

    private void buildClone() {
        title("Clone tag");
        if (!toolboxGate()) return;
        Object[] dump = ProfileStore.loadDump(this);
        if (dump == null) {
            body("No dump saved yet. Dump a tag first, then clone it here.");
            button("Memory dump", v -> {
                pendingOp = ReaderOp.DUMP;
                show(Screen.DUMP);
            });
            button("Back", v -> show(Screen.TOOLBOX));
            return;
        }
        body("Writes the saved dump (" + dump[1] + " pages) onto the next "
                + "tag, skipping UID/lock/CC and config pages, then "
                + "verifies by re-reading.");
        opPasswordField = field("Tag password if protected (optional)", "", false);
        if (toolboxStatus.length() > 0) body(toolboxStatus);
        button(pendingOp == ReaderOp.CLONE ? "Waiting for target tag…" : "Arm clone",
                v -> {
                    pendingOp = ReaderOp.CLONE;
                    toolboxStatus = "Hold the TARGET tag against the watch…";
                    show(Screen.CLONE);
                });
        button("Back", v -> {
            pendingOp = ReaderOp.NONE;
            show(Screen.TOOLBOX);
        });
    }

    private void buildErase() {
        title("Erase / format");
        if (!toolboxGate()) return;
        body("Zeroes the tag's user pages and leaves an empty NDEF "
                + "message. UID and config pages are not touched. "
                + "This cannot be undone.");
        opPasswordField = field("Tag password if protected (optional)", "", false);
        if (toolboxStatus.length() > 0) body(toolboxStatus);
        button(pendingOp == ReaderOp.ERASE ? "Waiting for tag…" : "Erase next tag",
                v -> {
                    pendingOp = ReaderOp.ERASE;
                    toolboxStatus = "Hold the tag to ERASE against the watch…";
                    show(Screen.ERASE);
                });
        button("Back", v -> {
            pendingOp = ReaderOp.NONE;
            show(Screen.TOOLBOX);
        });
    }

    private void buildNtag() {
        title("NTAG password");
        if (!toolboxGate()) return;
        body("Set, remove or use an NTAG/Ultralight password "
                + "(PWD + PACK + AUTH0, protects from page 4).");
        small("Warning: wrong password config can lock a tag permanently. "
                + "This app never sets PROT or lock bits, and writes "
                + "the password before switching protection on — but if "
                + "you forget the password, the tag stays locked.");
        opPasswordField = field("Password (4 chars or 8 hex)", "", false);
        opPackField = field("PACK (2 chars or 4 hex)", "", false);
        if (toolboxStatus.length() > 0) body(toolboxStatus);
        button("Set password on next tag", v -> armNtag(ReaderOp.NTAG_SET));
        button("Remove password (needs current)", v -> armNtag(ReaderOp.NTAG_REMOVE));
        button("Authenticate + dump", v -> armNtag(ReaderOp.NTAG_AUTH_DUMP));
        button("Back", v -> {
            pendingOp = ReaderOp.NONE;
            show(Screen.TOOLBOX);
        });
    }

    private void armNtag(ReaderOp op) {
        if (opPasswordField.getText().toString().trim().length() == 0) {
            toast("Type the password first.");
            return;
        }
        pendingOp = op;
        toolboxStatus = "Hold the NTAG against the watch…";
        // Keep the typed values: rebuild would clear the fields, so just
        // update the status line in place via a fresh screen that
        // restores them.
        String pw = opPasswordField.getText().toString();
        String pack = opPackField.getText().toString();
        show(Screen.NTAG);
        opPasswordField.setText(pw);
        opPackField.setText(pack);
    }

    private void buildMifare() {
        title("MIFARE Classic");
        if (!toolboxGate()) return;
        body("Sector dump with the default-key dictionary, plus your "
                + "own key. Only works where this watch exposes "
                + "MifareClassic — many NFC chips hide Classic entirely, "
                + "and the app will say so.");
        opKeyField = field("Custom key (12 hex, optional)", "", false);
        opKeysField = field("Paste extra keys (one per line)", "", true);
        java.util.List<String> savedKeys = ProfileStore.savedMifareKeys(this);
        if (!savedKeys.isEmpty()) {
            small(savedKeys.size() + " saved keys will be tried first.");
        }
        liveStatus = body(toolboxStatus.length() > 0 ? toolboxStatus
                : "Dictionary attack tries saved + pasted + default keys per sector.");
        button(pendingOp == ReaderOp.MIFARE_DUMP ? "Waiting for tag…" : "Dump sectors",
                v -> {
                    pendingOp = ReaderOp.MIFARE_DUMP;
                    toolboxStatus = "Hold the MIFARE Classic tag against the watch…";
                    String key = opKeyField.getText().toString();
                    String keys = opKeysField.getText().toString();
                    show(Screen.MIFARE);
                    opKeyField.setText(key);
                    opKeysField.setText(keys);
                });
        if (mifareLines != null) {
            for (String line : mifareLines) mono(line);
        }
        small("Write one block (trailer blocks are refused — a bad "
                + "trailer bricks the sector):");
        opBlockField = field("Block number", "", false);
        opBlockField.setInputType(InputType.TYPE_CLASS_NUMBER);
        opHexField = field("16 bytes hex", "", false);
        button(pendingOp == ReaderOp.MIFARE_WRITE ? "Waiting for tag…" : "Write block",
                v -> {
                    pendingOp = ReaderOp.MIFARE_WRITE;
                    toolboxStatus = "Hold the MIFARE Classic tag against the watch…";
                    String key = opKeyField.getText().toString();
                    String keys = opKeysField.getText().toString();
                    String block = opBlockField.getText().toString();
                    String hex = opHexField.getText().toString();
                    show(Screen.MIFARE);
                    opKeyField.setText(key);
                    opKeysField.setText(keys);
                    opBlockField.setText(block);
                    opHexField.setText(hex);
                });
        button("Back", v -> {
            pendingOp = ReaderOp.NONE;
            show(Screen.TOOLBOX);
        });
    }

    // ------------------------------------------------------------------
    // Tag toolbox operations (binder thread; post UI results)
    // ------------------------------------------------------------------

    private void postToolbox(String status, Screen backTo) {
        runOnUiThread(() -> {
            toolboxStatus = status;
            if (screen == backTo) show(backTo);
        });
    }

    private void handleToolboxTag(Tag tag) {
        ReaderOp op = pendingOp;
        pendingOp = ReaderOp.NONE;
        String uid = NdefCodec.toColonHex(tag.getId());
        try {
            switch (op) {
                case DUMP:           doDump(tag, uid, null); break;
                case CLONE:          doClone(tag, uid); break;
                case ERASE:          doErase(tag, uid); break;
                case NTAG_SET:       doNtagSet(tag, uid); break;
                case NTAG_REMOVE:    doNtagRemove(tag, uid); break;
                case NTAG_AUTH_DUMP: doNtagAuthDump(tag, uid); break;
                case MIFARE_DUMP:    doMifareDump(tag, uid); break;
                case MIFARE_WRITE:   doMifareWrite(tag, uid); break;
                default: break;
            }
        } catch (Exception e) {
            postToolbox("Failed: " + e.getMessage()
                    + " — hold the tag steady and try again.", screen);
        }
    }

    private NfcA connectNfcA(Tag tag) throws IOException {
        NfcA nfca = NfcA.get(tag);
        if (nfca == null) {
            throw new IOException("not an NFC-A tag (no NfcA tech exposed)");
        }
        nfca.connect();
        nfca.setTimeout(1000);
        return nfca;
    }

    /** Total pages via GET_VERSION; -1 when the tag won't say. */
    private int detectPages(NfcA nfca) {
        try {
            return TagTools.pagesFromVersion(nfca.transceive(TagTools.getVersionCmd()));
        } catch (IOException e) {
            return -1;
        }
    }

    private void authenticate(NfcA nfca, String password) throws IOException {
        byte[] pack = nfca.transceive(
                TagTools.pwdAuthCmd(TagTools.parsePassword4(password)));
        if (pack == null || pack.length < 2) {
            throw new IOException("authentication failed (no PACK reply)");
        }
    }

    /** Read the whole memory; returns {memory, totalPages}. */
    private Object[] readMemory(NfcA nfca, String password) throws IOException {
        int total = detectPages(nfca);
        if (password != null && password.trim().length() > 0) {
            authenticate(nfca, password.trim());
        }
        int cap = total > 0 ? total : 231;
        byte[] memory = new byte[cap * 4];
        int pagesRead = 0;
        for (int page = 0; page < cap; page += 4) {
            byte[] chunk;
            try {
                chunk = nfca.transceive(TagTools.readCmd(page));
            } catch (IOException e) {
                if (total > 0) throw e;
                break; // unknown size: end of memory
            }
            if (chunk == null || chunk.length < 4) break;
            int copy = Math.min(chunk.length, memory.length - page * 4);
            System.arraycopy(chunk, 0, memory, page * 4, copy);
            pagesRead = Math.min(cap, page + copy / 4);
            if (total <= 0 && chunk.length < 16) break;
        }
        if (total <= 0) total = Math.max(pagesRead, 16);
        return new Object[] { Arrays.copyOf(memory, total * 4), total };
    }

    private void doDump(Tag tag, String uid, String password) throws IOException {
        NfcA nfca = connectNfcA(tag);
        try {
            Object[] result = readMemory(nfca, password);
            byte[] memory = (byte[]) result[0];
            int total = (Integer) result[1];
            ProfileStore.saveDump(this, memory, total);
            ProfileStore.addHistory(this, "Dumped tag " + uid + " (" + total + " pages)");
            final List<String> lines = TagTools.dumpLines(memory, total);
            final byte[] fMemory = memory;
            final int fTotal = total;
            final String[] atqaSak = atqaSakOf(tag);
            runOnUiThread(() -> {
                dumpLines = lines;
                lastDumpMemory = fMemory;
                lastDumpPages = fTotal;
                lastDumpUid = uid;
                lastDumpAtqa = atqaSak[0];
                lastDumpSak = atqaSak[1];
                dumpInfo = "UID " + uid + " · " + total + " pages · saved for cloning";
                toolboxStatus = "Dump complete.";
                if (screen == Screen.DUMP || screen == Screen.NTAG) show(Screen.DUMP);
            });
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doClone(Tag tag, String uid) throws IOException {
        Object[] dump = ProfileStore.loadDump(this);
        if (dump == null) {
            postToolbox("No saved dump to clone.", Screen.CLONE);
            return;
        }
        byte[] source = (byte[]) dump[0];
        int sourcePages = (Integer) dump[1];
        String password = fieldText(opPasswordField);
        NfcA nfca = connectNfcA(tag);
        try {
            int total = detectPages(nfca);
            if (total <= 0) total = sourcePages;
            if (password.length() > 0) authenticate(nfca, password);
            int written = 0;
            for (int page : TagTools.writableUserPages(Math.min(total, sourcePages))) {
                byte[] data = Arrays.copyOfRange(source, page * 4, page * 4 + 4);
                nfca.transceive(TagTools.writeCmd(page, data));
                written++;
            }
            // Verify by re-reading the user pages.
            Object[] verify = readMemory(nfca, null);
            byte[] target = (byte[]) verify[0];
            int mismatches = 0;
            for (int page : TagTools.writableUserPages(Math.min(total, sourcePages))) {
                for (int i = 0; i < 4; i++) {
                    if (target[page * 4 + i] != source[page * 4 + i]) mismatches++;
                }
            }
            ProfileStore.addHistory(this, "Cloned dump to tag " + uid);
            postToolbox("Cloned " + written + " pages to " + uid
                    + (mismatches == 0 ? " — verified identical."
                            : " — " + mismatches + " bytes differ on verify!"),
                    Screen.CLONE);
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doErase(Tag tag, String uid) throws IOException {
        String password = fieldText(opPasswordField);
        NfcA nfca = connectNfcA(tag);
        try {
            int total = detectPages(nfca);
            if (total <= 0) {
                postToolbox("Tag won't report its size (not NTAG?), "
                        + "so erase is refused rather than guessing.", Screen.ERASE);
                return;
            }
            if (password.length() > 0) authenticate(nfca, password);
            // Empty NDEF TLV on page 4, zeros everywhere else user-writable.
            nfca.transceive(TagTools.writeCmd(4,
                    new byte[] { 0x03, 0x00, (byte) 0xFE, 0x00 }));
            for (int page : TagTools.writableUserPages(total)) {
                if (page == 4) continue;
                nfca.transceive(TagTools.writeCmd(page, new byte[4]));
            }
            ProfileStore.addHistory(this, "Erased tag " + uid);
            postToolbox("Erased " + uid + " — empty NDEF, user pages zeroed.",
                    Screen.ERASE);
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doNtagSet(Tag tag, String uid) throws IOException {
        String password = fieldText(opPasswordField);
        String pack = fieldText(opPackField);
        NfcA nfca = connectNfcA(tag);
        try {
            int total = detectPages(nfca);
            if (total <= 0) {
                postToolbox("Tag won't report its size (not NTAG?), "
                        + "password set refused.", Screen.NTAG);
                return;
            }
            byte[] cfg0 = Arrays.copyOf(
                    nfca.transceive(TagTools.readCmd(TagTools.cfg0Page(total))), 4);
            List<TagTools.PageWrite> plan = TagTools.setPasswordPlan(total, cfg0,
                    TagTools.parsePassword4(password), TagTools.parsePack2(pack));
            for (TagTools.PageWrite write : plan) {
                nfca.transceive(write.command());
            }
            ProfileStore.addHistory(this, "Set NTAG password on " + uid);
            postToolbox("Password set on " + uid + " (protected from page 4). "
                    + "Do not forget it — there is no recovery.", Screen.NTAG);
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doNtagRemove(Tag tag, String uid) throws IOException {
        String password = fieldText(opPasswordField);
        NfcA nfca = connectNfcA(tag);
        try {
            int total = detectPages(nfca);
            if (total <= 0) {
                postToolbox("Tag won't report its size (not NTAG?).", Screen.NTAG);
                return;
            }
            authenticate(nfca, password);
            byte[] cfg0 = Arrays.copyOf(
                    nfca.transceive(TagTools.readCmd(TagTools.cfg0Page(total))), 4);
            nfca.transceive(TagTools.removePasswordPlan(total, cfg0).command());
            ProfileStore.addHistory(this, "Removed NTAG password on " + uid);
            postToolbox("Password protection removed from " + uid + ".", Screen.NTAG);
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doNtagAuthDump(Tag tag, String uid) throws IOException {
        String password = fieldText(opPasswordField);
        String expectedPack = fieldText(opPackField);
        NfcA nfca = connectNfcA(tag);
        try {
            int total = detectPages(nfca);
            byte[] pack = nfca.transceive(
                    TagTools.pwdAuthCmd(TagTools.parsePassword4(password)));
            if (pack == null || pack.length < 2) {
                postToolbox("Authentication failed — wrong password?", Screen.NTAG);
                return;
            }
            if (expectedPack.length() > 0) {
                byte[] expected = TagTools.parsePack2(expectedPack);
                if (pack[0] != expected[0] || pack[1] != expected[1]) {
                    postToolbox("PACK mismatch — this tag answered "
                            + NdefCodec.toHex(Arrays.copyOf(pack, 2))
                            + ", not your PACK. Dumping anyway is refused.",
                            Screen.NTAG);
                    return;
                }
            }
            ProfileStore.addHistory(this, "Authenticated NTAG " + uid);
            // Authenticated session is live; dump through it.
            Object[] result = readMemory(nfca, null);
            byte[] memory = (byte[]) result[0];
            int pages = (Integer) result[1];
            ProfileStore.saveDump(this, memory, pages);
            final List<String> lines = TagTools.dumpLines(memory, pages);
            final byte[] fMemory2 = memory;
            final int fPages2 = pages;
            final String[] atqaSak2 = atqaSakOf(tag);
            runOnUiThread(() -> {
                dumpLines = lines;
                lastDumpMemory = fMemory2;
                lastDumpPages = fPages2;
                lastDumpUid = uid;
                lastDumpAtqa = atqaSak2[0];
                lastDumpSak = atqaSak2[1];
                dumpInfo = "UID " + uid + " · " + pages
                        + " pages · authenticated · saved for cloning";
                toolboxStatus = "Authenticated and dumped.";
                show(Screen.DUMP);
            });
        } finally {
            try { nfca.close(); } catch (IOException e) { }
        }
    }

    private void doMifareDump(Tag tag, String uid) throws IOException {
        MifareClassic mfc = MifareClassic.get(tag);
        if (mfc == null) {
            postToolbox("This watch does not expose MifareClassic for that "
                    + "tag (chip hides Classic, or it is not a Classic tag). "
                    + "Nothing faked.", Screen.MIFARE);
            return;
        }
        String customKey = fieldText(opKeyField);
        List<String> keyHexes = new ArrayList<String>();
        if (customKey.length() > 0) {
            try {
                TagTools.parseMifareKey(customKey);
                keyHexes.add(customKey.toUpperCase(java.util.Locale.US));
            } catch (IllegalArgumentException e) {
                postToolbox(e.getMessage(), Screen.MIFARE);
                return;
            }
        }
        for (String hex : ProfileStore.savedMifareKeys(this)) {
            if (!keyHexes.contains(hex)) keyHexes.add(hex);
        }
        List<String> pasted = TagTools.parseKeyList(
                opKeysField == null ? "" : opKeysField.getText().toString());
        for (String hex : pasted) {
            if (!keyHexes.contains(hex)) keyHexes.add(hex);
        }
        if (!pasted.isEmpty()) ProfileStore.rememberMifareKeys(this, pasted);
        for (String hex : TagTools.MIFARE_DEFAULT_KEYS) {
            if (!keyHexes.contains(hex)) keyHexes.add(hex);
        }
        List<byte[]> keys = new ArrayList<byte[]>();
        for (String hex : keyHexes) keys.add(NdefCodec.fromHex(hex));
        List<String> keyNames = keyHexes;
        mfc.connect();
        try {
            List<String> lines = new ArrayList<String>();
            lines.add("UID " + uid + " · " + mfc.getSectorCount() + " sectors · "
                    + mfc.getSize() + " bytes");
            int opened = 0;
            List<String> foundKeys = new ArrayList<String>();
            for (int sector = 0; sector < mfc.getSectorCount(); sector++) {
                String usedKey = null;
                for (int k = 0; k < keys.size() && usedKey == null; k++) {
                    final String progress = "Sector " + sector + "/"
                            + mfc.getSectorCount() + " · trying key "
                            + keyNames.get(k) + " (" + (k + 1) + "/"
                            + keys.size() + ")";
                    runOnUiThread(() -> {
                        toolboxStatus = progress;
                        if (liveStatus != null && screen == Screen.MIFARE) {
                            liveStatus.setText(progress);
                        }
                    });
                    try {
                        if (mfc.authenticateSectorWithKeyA(sector, keys.get(k))
                                || mfc.authenticateSectorWithKeyB(sector, keys.get(k))) {
                            usedKey = keyNames.get(k);
                        }
                    } catch (IOException e) {
                        // Auth failure can drop the connection on some stacks.
                        try { mfc.connect(); } catch (IOException e2) { }
                    }
                }
                if (usedKey == null) {
                    lines.add("Sector " + sector + ": locked (no key matched)");
                    continue;
                }
                opened++;
                if (!foundKeys.contains(usedKey)) foundKeys.add(usedKey);
                lines.add("★ Sector " + sector + " · key found: " + usedKey);
                int first = mfc.sectorToBlock(sector);
                for (int b = 0; b < mfc.getBlockCountInSector(sector); b++) {
                    try {
                        byte[] data = mfc.readBlock(first + b);
                        lines.add("  blk " + (first + b) + " "
                                + NdefCodec.toHex(data).toUpperCase(java.util.Locale.US));
                    } catch (IOException e) {
                        lines.add("  blk " + (first + b) + " (read failed)");
                    }
                }
            }
            if (!foundKeys.isEmpty()) {
                ProfileStore.rememberMifareKeys(this, foundKeys);
            }
            ProfileStore.addHistory(this, "MIFARE dump " + uid
                    + " (" + opened + " sectors opened)");
            final List<String> fLines = lines;
            final int fOpened = opened;
            runOnUiThread(() -> {
                mifareLines = fLines;
                toolboxStatus = "Dumped " + fOpened
                        + " sectors; details below.";
                if (screen == Screen.MIFARE) show(Screen.MIFARE);
            });
        } finally {
            try { mfc.close(); } catch (IOException e) { }
        }
    }

    private void doMifareWrite(Tag tag, String uid) throws IOException {
        MifareClassic mfc = MifareClassic.get(tag);
        if (mfc == null) {
            postToolbox("MifareClassic not exposed for that tag.", Screen.MIFARE);
            return;
        }
        String customKey = fieldText(opKeyField);
        int block;
        byte[] data;
        try {
            block = Integer.parseInt(fieldText(opBlockField));
            data = NdefCodec.fromHex(fieldText(opHexField));
            if (data.length != 16) throw new IllegalArgumentException(
                    "Block data must be exactly 16 bytes (32 hex chars).");
        } catch (RuntimeException e) {
            postToolbox(e.getMessage(), Screen.MIFARE);
            return;
        }
        mfc.connect();
        try {
            int sector = mfc.blockToSector(block);
            int trailer = mfc.sectorToBlock(sector)
                    + mfc.getBlockCountInSector(sector) - 1;
            if (block == trailer) {
                postToolbox("Block " + block + " is a sector trailer — refused. "
                        + "A bad trailer bricks the sector.", Screen.MIFARE);
                return;
            }
            List<byte[]> keys = new ArrayList<byte[]>();
            if (customKey.length() > 0) {
                try { keys.add(TagTools.parseMifareKey(customKey)); }
                catch (IllegalArgumentException e) {
                    postToolbox(e.getMessage(), Screen.MIFARE);
                    return;
                }
            }
            for (String hex : TagTools.MIFARE_DEFAULT_KEYS) {
                keys.add(NdefCodec.fromHex(hex));
            }
            boolean authed = false;
            for (byte[] key : keys) {
                try {
                    if (mfc.authenticateSectorWithKeyA(sector, key)
                            || mfc.authenticateSectorWithKeyB(sector, key)) {
                        authed = true;
                        break;
                    }
                } catch (IOException e) {
                    try { mfc.connect(); } catch (IOException e2) { }
                }
            }
            if (!authed) {
                postToolbox("No key opened sector " + sector + ".", Screen.MIFARE);
                return;
            }
            mfc.writeBlock(block, data);
            byte[] verify = mfc.readBlock(block);
            ProfileStore.addHistory(this, "MIFARE write block " + block + " on " + uid);
            postToolbox(Arrays.equals(verify, data)
                    ? "Block " + block + " written and verified."
                    : "Block " + block + " written but verify differs!",
                    Screen.MIFARE);
        } finally {
            try { mfc.close(); } catch (IOException e) { }
        }
    }

    private String fieldText(EditText field) {
        return field == null ? "" : field.getText().toString().trim();
    }

    // ------------------------------------------------------------------
    // Saved tags library + detect reader (Flipper-style engagement)
    // ------------------------------------------------------------------

    private String[] atqaSakOf(Tag tag) {
        NfcA nfca = NfcA.get(tag);
        if (nfca == null) return new String[] { "", "" };
        byte[] atqaBytes = nfca.getAtqa();
        int atqaValue = atqaBytes != null && atqaBytes.length == 2
                ? ((atqaBytes[0] & 0xFF) << 8) | (atqaBytes[1] & 0xFF) : 0;
        return new String[] {
                String.format(java.util.Locale.US, "%04X", atqaValue),
                String.format(java.util.Locale.US, "%02X", nfca.getSak() & 0xFF) };
    }

    private int parseHexInt(String hex) {
        try {
            return Integer.parseInt(hex, 16);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private void buildSaved() {
        title("Saved tags");
        List<ProfileStore.SavedTag> tags = ProfileStore.loadSavedTags(this);
        if (tags.isEmpty()) {
            body("No saved tags yet. Read, learn or dump a tag and save "
                    + "it here — then emulate it, write it to another "
                    + "tag, or pin it as a favorite.");
        }
        // Favorites first, like a Flipper favorites list.
        List<ProfileStore.SavedTag> ordered = new ArrayList<ProfileStore.SavedTag>();
        for (ProfileStore.SavedTag tag : tags) if (tag.favorite) ordered.add(tag);
        for (ProfileStore.SavedTag tag : tags) if (!tag.favorite) ordered.add(tag);
        for (ProfileStore.SavedTag tag : ordered) {
            button("archive", (tag.favorite ? "★ " : "") + tag.name + "\n" + tag.summary(),
                    v -> {
                        savedFor = tag;
                        show(Screen.SAVED_DETAIL);
                    });
        }
        button("+ Add manually", v -> show(Screen.SAVED_ADD));
        button("Back", v -> show(Screen.HOME));
    }

    private void buildSavedAdd() {
        title("Add saved tag");
        body("Type a UID and chip type by hand — handy for tags you "
                + "have seen elsewhere.");
        EditText nameField = field("Name", "", false);
        EditText uidField = field("UID (04:A3:B2:C1)", "", false);
        EditText typeField = field("Type (NTAG215, Classic 1K…)", "", false);
        button("Save", v -> {
            String name = nameField.getText().toString().trim();
            if (name.length() == 0) {
                toast("Give it a name.");
                return;
            }
            ProfileStore.SavedTag tag = new ProfileStore.SavedTag();
            tag.name = name;
            tag.uid = uidField.getText().toString().trim().toUpperCase(java.util.Locale.US);
            tag.type = typeField.getText().toString().trim();
            if (tag.type.length() == 0) tag.type = "Manual entry";
            ProfileStore.upsertSavedTag(this, tag);
            show(Screen.SAVED);
        });
        button("Back", v -> show(Screen.SAVED));
    }

    private void buildSavedDetail() {
        if (savedFor == null) {
            show(Screen.SAVED);
            return;
        }
        ProfileStore.SavedTag tag = savedFor;
        title(tag.name);
        body(tag.type);
        if (tag.uid.length() > 0) small("UID: " + tag.uid);
        if (tag.atqa.length() > 0) small("ATQA " + tag.atqa + " · SAK " + tag.sak);
        if (tag.pages > 0) {
            small("Memory: " + tag.pages + " pages (" + tag.pages * 4 + " bytes)");
        }
        if (tag.ndefHex.length() > 0) {
            try {
                for (String line : NdefCodec.decodeToLines(
                        NdefCodec.fromHex(tag.ndefHex))) {
                    small(line);
                }
            } catch (RuntimeException e) {
                small("(NDEF could not be decoded)");
            }
        } else {
            small("No NDEF stored — emulate/write need a read or dump first.");
        }
        if (tag.dumpHex.length() > 0) {
            small("Full memory dump stored (" + tag.dumpHex.length() / 2 + " bytes).");
        }

        button(tag.favorite ? "★ Unfavorite" : "☆ Favorite", v -> {
            tag.favorite = !tag.favorite;
            ProfileStore.upsertSavedTag(this, tag);
            show(Screen.SAVED_DETAIL);
        });
        if (tag.ndefHex.length() > 0) {
            button("Emulate (tap a phone)", v -> {
                ProfileStore.Profile p = new ProfileStore.Profile(
                        null, tag.name, "custom", tag.ndefHex, "");
                ProfileStore.upsert(this, p);
                ProfileStore.setActive(this, p.id);
                ProfileStore.addHistory(this, "Emulating saved tag " + tag.name);
                show(Screen.SHARE);
            });
            button("Write to a tag", v -> {
                ProfileStore.Profile p = new ProfileStore.Profile(
                        null, tag.name, "custom", tag.ndefHex, "");
                ProfileStore.upsert(this, p);
                ProfileStore.setActive(this, p.id);
                show(Screen.WRITE);
            });
        }
        if (tag.dumpHex.length() > 0 && tag.pages > 0) {
            button("Clone dump to a tag", v -> {
                try {
                    ProfileStore.saveDump(this,
                            NdefCodec.fromHex(tag.dumpHex), tag.pages);
                    show(Screen.CLONE);
                } catch (RuntimeException e) {
                    toast("Stored dump is damaged.");
                }
            });
            button("View dump", v -> {
                try {
                    byte[] memory = NdefCodec.fromHex(tag.dumpHex);
                    dumpLines = TagTools.dumpLines(memory, tag.pages);
                    dumpInfo = tag.name + " · " + tag.pages + " pages";
                    toolboxStatus = "";
                    show(Screen.DUMP);
                } catch (RuntimeException e) {
                    toast("Stored dump is damaged.");
                }
            });
        }
        EditText renameField = field("Rename", tag.name, false);
        button("Rename", v -> {
            String name = renameField.getText().toString().trim();
            if (name.length() == 0) {
                toast("Name is empty.");
                return;
            }
            tag.name = name;
            ProfileStore.upsertSavedTag(this, tag);
            show(Screen.SAVED_DETAIL);
        });
        button("Delete", v -> {
            ProfileStore.deleteSavedTag(this, tag.id);
            savedFor = null;
            show(Screen.SAVED);
        });
        small("Emulate serves this tag's NDEF over HCE. The UID cannot "
                + "be emulated — Wear OS always answers with a random "
                + "UID (see Diagnostics).");
        button("Back", v -> show(Screen.SAVED));
    }

    private void buildDetect() {
        title("Detect reader");
        body("Hold a phone or reader against the watch. Every APDU it "
                + "sends shows up here live — what it selects, reads, "
                + "and tries to write.");
        if (!hceAvailable()) {
            body("Card emulation is not available right now, so readers "
                    + "will not see the watch. See Diagnostics.");
        }
        List<String> log = ProfileStore.apduLog();
        if (log.isEmpty()) {
            small("No reader seen yet this session.");
        }
        for (String line : log) mono(line);
        if (!log.isEmpty()) {
            button("Clear log", v -> {
                ProfileStore.clearApduLog();
                show(Screen.DETECT);
            });
        }
        button("Share active profile", v -> show(Screen.SHARE));
        button("Back", v -> show(Screen.HOME));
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
        small("UID emulation: not possible — Wear OS HCE always answers "
                + "with a random UID and apps cannot set it. Emulating a "
                + "saved tag serves its NDEF, not its UID.");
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
