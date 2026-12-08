package com.msims.buddymeja;

import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Keadaan bersama antara BuddyService (Bluetooth) dan MainActivity (paparan).
 * Satu proses sahaja, jadi medan statik sudah memadai.
 */
public final class BuddyState {

    public interface Listener {
        void onBuddyStateChanged();
    }

    private BuddyState() {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    private static final int LOG_MAX = 80;

    // Servis & Bluetooth
    public static volatile boolean serviceRunning;
    public static volatile boolean advertising;
    public static volatile boolean connected;
    public static volatile boolean subscribed;
    public static volatile boolean secure;
    public static volatile String deviceName = "";
    public static volatile String advertisedName = "";
    public static volatile String error = "";
    public static volatile String notice = "";

    // Data daripada desktop
    public static volatile Protocol.Snapshot snapshot;
    public static volatile long snapshotAt;
    public static volatile Protocol.Prompt prompt;
    public static volatile long promptAt;
    public static volatile String lastTurn = "";
    public static volatile String owner = "";

    // Statistik
    public static volatile int approved;
    public static volatile int denied;
    public static volatile long happyUntil;

    public static void addListener(Listener l) {
        LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    /** Beritahu paparan (sentiasa pada thread utama). */
    public static void changed() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) l.onBuddyStateChanged();
        });
    }

    public static void log(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG) {
            LOG.addLast(ts + "  " + line);
            while (LOG.size() > LOG_MAX) LOG.removeFirst();
        }
    }

    public static String logText() {
        StringBuilder sb = new StringBuilder();
        synchronized (LOG) {
            for (String s : LOG) sb.append(s).append('\n');
        }
        return sb.length() == 0 ? "(tiada log)" : sb.toString();
    }

    /** Tiada snapshot lebih 30 s semasa bersambung = anggap sambungan mati. */
    public static boolean isStale() {
        return connected && snapshotAt > 0
                && System.currentTimeMillis() - snapshotAt > 30_000;
    }
}
