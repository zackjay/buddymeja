package com.msims.buddymeja;

import android.content.Context;
import android.content.SharedPreferences;

/** Tetapan app yang disimpan. */
public final class Prefs {

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("buddy", Context.MODE_PRIVATE);
    }

    /** Wajibkan pairing (LE Secure Connections) sebelum data dihantar. Lalai: hidup. */
    public static boolean requireEncryption(Context c) {
        return sp(c).getBoolean("enc", true);
    }

    public static void setRequireEncryption(Context c, boolean v) {
        sp(c).edit().putBoolean("enc", v).apply();
    }

    /** Mod meja: skrin sentiasa hidup + pelindung burn-in. Lalai: hidup. */
    public static boolean deskMode(Context c) {
        return sp(c).getBoolean("desk", true);
    }

    public static void setDeskMode(Context c, boolean v) {
        sp(c).edit().putBoolean("desk", v).apply();
    }

    /** Nama Bluetooth asal telefon sebelum ditukar oleh app (untuk dipulihkan). */
    public static String originalBtName(Context c) {
        return sp(c).getString("origName", "");
    }

    public static void setOriginalBtName(Context c, String v) {
        sp(c).edit().putString("origName", v == null ? "" : v).apply();
    }

    public static String buddyName(Context c) {
        return sp(c).getString("buddyName", "");
    }

    public static void setBuddyName(Context c, String v) {
        sp(c).edit().putString("buddyName", v == null ? "" : v).apply();
    }

    public static String owner(Context c) {
        return sp(c).getString("owner", "");
    }

    public static void setOwner(Context c, String v) {
        sp(c).edit().putString("owner", v == null ? "" : v).apply();
    }

    // ------------------------------------------------------------ suara

    /** "Hai Jarvis" sentiasa didengar semasa paparan terbuka. Lalai: hidup. */
    public static boolean wakeWord(Context c) {
        return sp(c).getBoolean("wake", true);
    }

    public static void setWakeWord(Context c, boolean v) {
        sp(c).edit().putBoolean("wake", v).apply();
    }

    /** Jarvis menyebut permintaan kebenaran dan terus mendengar "lulus"/"tolak". Lalai: hidup. */
    public static boolean announcePrompts(Context c) {
        return sp(c).getBoolean("announce", true);
    }

    public static void setAnnouncePrompts(Context c, boolean v) {
        sp(c).edit().putBoolean("announce", v).apply();
    }

    /** Kunci Claude API (disimpan dalam storan peribadi app sahaja). */
    public static String apiKey(Context c) {
        return sp(c).getString("apiKey", "");
    }

    public static void setApiKey(Context c, String v) {
        sp(c).edit().putString("apiKey", v == null ? "" : v.trim()).apply();
    }

    public static String model(Context c) {
        return sp(c).getString("model", ClaudeClient.MODEL_FAST);
    }

    public static void setModel(Context c, String v) {
        sp(c).edit().putString("model", v).apply();
    }

    public static int approved(Context c) {
        return sp(c).getInt("appr", 0);
    }

    public static int denied(Context c) {
        return sp(c).getInt("deny", 0);
    }

    public static void setCounts(Context c, int appr, int deny) {
        sp(c).edit().putInt("appr", appr).putInt("deny", deny).apply();
    }

    // ------------------------------------------------------------------ Mod PC (Jarvis Hub)

    public static String pcRelay(Context c) {
        String v = sp(c).getString("pcRelay", "");
        return v.isEmpty() ? PcLink.DEFAULT_RELAY : v;
    }

    public static void setPcRelay(Context c, String v) {
        sp(c).edit().putString("pcRelay", v == null ? "" : v.trim()).apply();
    }

    public static String pcToken(Context c) {
        return sp(c).getString("pcToken", "");
    }

    public static void setPcToken(Context c, String v) {
        sp(c).edit().putString("pcToken", v == null ? "" : v.trim()).apply();
    }

    /** Hantar perbualan ke PC (otak Jarvis Hub) dan bukan terus ke API Claude. */
    public static boolean pcMode(Context c) {
        return sp(c).getBoolean("pcMode", true);
    }

    public static void setPcMode(Context c, boolean v) {
        sp(c).edit().putBoolean("pcMode", v).apply();
    }

    /** Jarvis membacakan aktiviti penting Claude di PC. */
    public static boolean pcNarrate(Context c) {
        return sp(c).getBoolean("pcNarrate", true);
    }

    public static void setPcNarrate(Context c, boolean v) {
        sp(c).edit().putBoolean("pcNarrate", v).apply();
    }
}
