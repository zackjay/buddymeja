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

    public static int approved(Context c) {
        return sp(c).getInt("appr", 0);
    }

    public static int denied(Context c) {
        return sp(c).getInt("deny", 0);
    }

    public static void setCounts(Context c, int appr, int deny) {
        sp(c).edit().putInt("appr", appr).putInt("deny", deny).apply();
    }
}
