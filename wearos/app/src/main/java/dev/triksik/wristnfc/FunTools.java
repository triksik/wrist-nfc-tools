package dev.triksik.wristnfc;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Fun/useful pure logic (SPEC v0.2): password generator, fortune and
 * counter profile helpers, dice/coin. Random is injectable for tests;
 * production callers pass SecureRandom.
 */
public final class FunTools {

    private FunTools() { }

    // ------------------------------------------------------------------
    // Password generator
    // ------------------------------------------------------------------

    public static final String LOWER = "abcdefghjkmnpqrstuvwxyz"; // no i/l/o
    public static final String UPPER = "ABCDEFGHJKMNPQRSTUVWXYZ"; // no I/L/O
    public static final String DIGITS = "23456789";               // no 0/1
    public static final String SYMBOLS = "!@#$%^&*()-_=+[]{}<>?";

    public static String charset(boolean lower, boolean upper,
                                 boolean digits, boolean symbols) {
        StringBuilder sb = new StringBuilder();
        if (lower) sb.append(LOWER);
        if (upper) sb.append(UPPER);
        if (digits) sb.append(DIGITS);
        if (symbols) sb.append(SYMBOLS);
        return sb.toString();
    }

    /**
     * Generate a password. Guarantees at least one character from each
     * enabled class (when length allows), then shuffles.
     */
    public static String generatePassword(int length, boolean lower, boolean upper,
                                          boolean digits, boolean symbols, Random random) {
        String all = charset(lower, upper, digits, symbols);
        if (all.length() == 0) {
            throw new IllegalArgumentException("Pick at least one character type.");
        }
        if (length < 4) length = 4;
        if (length > 64) length = 64;
        List<String> classes = new ArrayList<String>();
        if (lower) classes.add(LOWER);
        if (upper) classes.add(UPPER);
        if (digits) classes.add(DIGITS);
        if (symbols) classes.add(SYMBOLS);

        char[] out = new char[length];
        int pos = 0;
        for (String cls : classes) {
            if (pos >= length) break;
            out[pos++] = cls.charAt(random.nextInt(cls.length()));
        }
        while (pos < length) {
            out[pos++] = all.charAt(random.nextInt(all.length()));
        }
        // Fisher-Yates so the guaranteed chars are not up front.
        for (int i = length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char tmp = out[i]; out[i] = out[j]; out[j] = tmp;
        }
        return new String(out);
    }

    public static String generatePassword(int length, boolean lower, boolean upper,
                                          boolean digits, boolean symbols) {
        return generatePassword(length, lower, upper, digits, symbols, new SecureRandom());
    }

    // ------------------------------------------------------------------
    // Fortune / counter profiles
    // ------------------------------------------------------------------

    public static List<String> fortuneLines(String value) {
        List<String> lines = new ArrayList<String>();
        if (value != null) {
            for (String line : value.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.length() > 0) lines.add(trimmed);
            }
        }
        if (lines.isEmpty()) lines.add("The watch has nothing to say.");
        return lines;
    }

    public static String pickFortune(String value, Random random) {
        List<String> lines = fortuneLines(value);
        return lines.get(random.nextInt(lines.size()));
    }

    public static int parseCount(String extra) {
        try {
            return Integer.parseInt(extra == null ? "0" : extra.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String counterText(String label, int count) {
        String clean = label == null || label.trim().length() == 0
                ? "Count" : label.trim();
        return clean + ": " + count;
    }

    // ------------------------------------------------------------------
    // Dice / coin
    // ------------------------------------------------------------------

    public static int rollDie(int sides, Random random) {
        if (sides < 2) sides = 6;
        return 1 + random.nextInt(sides);
    }

    public static String flipCoin(Random random) {
        return random.nextBoolean() ? "Heads" : "Tails";
    }
}
