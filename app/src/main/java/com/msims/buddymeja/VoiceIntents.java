package com.msims.buddymeja;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Mengenal pasti niat ucapan pendek (Bahasa Melayu + sedikit Inggeris) supaya
 * lulus / tolak / status / tamat dijawab terus di telefon tanpa memanggil API.
 * Java tulen, diuji pada JVM.
 */
public final class VoiceIntents {

    private VoiceIntents() {}

    public enum Intent { APPROVE, DENY, STATUS, END, STOP, CHAT }

    /** Nama watak dan kata panggilan. */
    public static final String NAME = "Jarvis";

    /** Grammar Vosk untuk kata panggilan (perkataan yang tiada dalam model diabaikan oleh Vosk). */
    public static final String WAKE_GRAMMAR = "[\"hey jarvis\", \"hi jarvis\", \"jarvis\", \"[unk]\"]";

    private static final String[] WAKE_WORDS = {"jarvis", "jervis", "jarvi"};

    private static final String[] APPROVE = {
            "lulus", "luluskan", "lulu", "benarkan", "setuju", "approve", "approved", "yes", "ya lulus", "boleh"
    };
    private static final String[] DENY = {
            "tolak", "tolakkan", "jangan", "tak boleh", "tidak boleh", "deny", "reject", "no", "batal", "batalkan"
    };
    private static final String[] STATUS = {"status", "apa status", "macam mana claude", "claude buat apa"};
    private static final String[] END = {
            "terima kasih", "thanks", "thank you", "selamat tinggal", "bye", "itu sahaja", "itu saja", "ok bye"
    };
    private static final String[] STOP = {"diam", "senyap", "berhenti", "stop", "cukup", "shh"};

    /** Huruf kecil, tanpa tanda baca/aksen, ruang tunggal. */
    public static String normalize(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        n = n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]+", " ").replaceAll("\\s+", " ").trim();
        return n;
    }

    /** Buang kata panggilan di depan ("hai jarvis, lulus" → "lulus"). */
    public static String stripWake(String normalized) {
        String n = normalized;
        n = n.replaceFirst("^(hai|hi|hey|hello|helo|ok|okay)\\s+", "");
        for (String w : WAKE_WORDS) {
            if (n.startsWith(w + " ")) return n.substring(w.length() + 1).trim();
            if (n.equals(w)) return "";
        }
        return n;
    }

    public static boolean isWake(String text) {
        String n = normalize(text);
        for (String w : WAKE_WORDS) if (n.contains(w)) return true;
        return false;
    }

    private static boolean containsPhrase(String n, String[] phrases) {
        String padded = " " + n + " ";
        for (String p : phrases) if (padded.contains(" " + p + " ")) return true;
        return false;
    }

    private static int words(String n) {
        return n.isEmpty() ? 0 : n.split(" ").length;
    }

    /**
     * @param text      teks yang dicam
     * @param hasPrompt ada permintaan kebenaran yang menunggu
     */
    public static Intent classify(String text, boolean hasPrompt) {
        String n = stripWake(normalize(text));
        int w = words(n);
        if (w == 0) return Intent.CHAT;

        // Lulus/tolak hanya untuk ucapan pendek, dan hanya bila ada permintaan
        if (hasPrompt && w <= 5) {
            boolean deny = containsPhrase(n, DENY);
            boolean approve = containsPhrase(n, APPROVE);
            if (deny) return Intent.DENY;       // "jangan lulus" = tolak
            if (approve) return Intent.APPROVE;
        }
        if (w <= 3 && containsPhrase(n, STOP)) return Intent.STOP;
        if (w <= 4 && containsPhrase(n, END)) return Intent.END;
        if (w <= 6 && containsPhrase(n, STATUS)) return Intent.STATUS;
        return Intent.CHAT;
    }

    /** Ayat status untuk dibacakan, daripada snapshot terkini. */
    public static String statusSentence(Protocol.Snapshot s, Protocol.Prompt prompt, boolean connected) {
        if (!connected) return "Saya belum bersambung dengan app Claude di PC.";
        if (s == null) return "Saya bersambung, tetapi belum terima data sesi.";
        StringBuilder sb = new StringBuilder();
        if (s.total == 0) {
            sb.append("Tiada sesi Claude dibuka sekarang.");
        } else {
            sb.append(s.total == 1 ? "Ada satu sesi" : "Ada " + s.total + " sesi");
            if (s.running > 0) sb.append(", ").append(s.running).append(" sedang berjalan");
            if (s.waiting > 0) sb.append(", ").append(s.waiting).append(" menunggu anda");
            sb.append('.');
        }
        if (prompt != null) {
            sb.append(" Claude minta kebenaran untuk ")
                    .append(prompt.tool.isEmpty() ? "satu alat" : prompt.tool)
                    .append(". Sebut lulus atau tolak.");
        }
        if (s.tokensToday > 0) sb.append(" Token hari ini lebih kurang ").append(roundTokens(s.tokensToday)).append('.');
        return sb.toString();
    }

    static String roundTokens(long n) {
        if (n >= 1_000_000) return String.format(Locale.US, "%.1f juta", n / 1_000_000.0).replace('.', ',');
        if (n >= 1000) return (n / 1000) + " ribu";
        return String.valueOf(n);
    }

    /** Buang simbol markdown/kod supaya TTS membaca dengan bersih. */
    public static String forSpeech(String s) {
        if (s == null) return "";
        return s.replaceAll("```[\\s\\S]*?```", " ")
                .replaceAll("[*_#`>|~]", "")
                .replaceAll("\\[(.*?)\\]\\((.*?)\\)", "$1")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
