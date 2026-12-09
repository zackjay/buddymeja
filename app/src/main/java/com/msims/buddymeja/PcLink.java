package com.msims.buddymeja;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pautan telefon ⇄ Jarvis Hub (PC devpx) melalui relay jarvis.msims.tech.
 * Long-poll dalam benang sendiri; acara dihantar kepada pendengar di benang utama.
 */
public final class PcLink {

    public interface Listener {
        /** Mesej daripada hub (t = reply | activity | ask | ask_done | done | state | brain_idle | hub_online) atau "link". */
        void onPcEvent(JSONObject m);
    }

    public static final String DEFAULT_RELAY = "https://jarvis.msims.tech/r/api.php";
    private static final String CH_PC = "pc_ask";
    private static final int NOTIF_PC = 7301;
    private static final int MAX_LOG = 40;

    private static PcLink instance;

    // Keadaan yang dibaca oleh UI/suara
    public static volatile boolean hubOnline;
    public static volatile boolean reachable;
    public static volatile String active = "";
    public static volatile boolean busy;
    public static volatile String pendingQid;
    public static volatile String pendingText = "";
    public static volatile String lastActivity = "";
    public static volatile long lastEventAt;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private volatile Thread poller;
    private volatile boolean running;
    private long cursor;

    private PcLink(Context c) {
        app = c.getApplicationContext();
    }

    public static synchronized PcLink get(Context c) {
        if (instance == null) instance = new PcLink(c);
        return instance;
    }

    public static boolean paired(Context c) {
        return !Prefs.pcToken(c).isEmpty();
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public static synchronized String logText() {
        StringBuilder sb = new StringBuilder();
        for (String s : LOG) sb.append(s).append('\n');
        return sb.toString().trim();
    }

    // Teks yang sudah direkod ke Sejarah oleh PcLink (supaya MainActivity tidak merekod dua kali)
    private static final ArrayDeque<String> RECENT = new ArrayDeque<>();

    public static synchronized boolean loggedRecently(String text) {
        return text != null && RECENT.contains(text.trim());
    }

    private void hist(String kind, String text, String spoken) {
        History.add(app, kind, text);
        synchronized (PcLink.class) {
            RECENT.addLast((spoken != null ? spoken : text).trim());
            while (RECENT.size() > 30) RECENT.removeFirst();
        }
    }

    private static synchronized void addLog(String s) {
        LOG.addLast(s);
        while (LOG.size() > MAX_LOG) LOG.removeFirst();
    }

    // ------------------------------------------------------------------ kitaran hidup

    public synchronized void start() {
        if (running || !paired(app)) return;
        running = true;
        cursor = 0;
        Thread t = new Thread(this::pollLoop, "jarvis-pc-poll");
        t.setDaemon(true);
        poller = t;
        t.start();
        send(obj("t", "hello", "app", "0.5"));
    }

    public synchronized void stop() {
        running = false;
        Thread t = poller;
        poller = null;
        if (t != null) t.interrupt();
        hubOnline = false;
        reachable = false;
        emit(obj("t", "link"));
    }

    /** Padankan dengan kod 6 digit (blok — panggil di luar benang utama). */
    public static String pair(String relay, String code) throws IOException {
        JSONObject r = http(relay, "pair_claim", "POST", obj("code", code).toString(), null, 15000);
        String token = r.optString("token", "");
        if (token.isEmpty()) throw new IOException(errorText(r.optString("error", "")));
        return token;
    }

    private static String errorText(String e) {
        switch (e) {
            case "code": return "Kod salah atau sudah tamat tempoh. Dapatkan kod baharu dari PC.";
            case "too_many": return "Terlalu banyak cubaan. Tunggu 30 minit.";
            default: return e.isEmpty() ? "Relay tidak menjawab." : "Ralat relay: " + e;
        }
    }

    // ------------------------------------------------------------------ hantar

    public void say(String text) {
        send(obj("t", "say", "text", text));
    }

    public void stopTask() {
        send(obj("t", "stop"));
    }

    public void resetBrain() {
        send(obj("t", "reset_brain"));
    }

    /** Jawab kelulusan yang sedang menunggu (qid null = yang paling awal). */
    public void decide(String qid, boolean allow) {
        final String askText = pendingText;
        JSONObject m = obj("t", "decision", "allow", allow);
        String q = qid != null ? qid : pendingQid;
        if (q != null) put(m, "qid", q);
        if (q == null || q.equals(pendingQid)) {
            pendingQid = null;
            pendingText = "";
        }
        cancelNotification();
        addLog((allow ? "✔ Lulus" : "✖ Tolak"));
        History.add(app, allow ? "ok" : "no", (allow ? "Diluluskan" : "Ditolak") + (askText.isEmpty() ? "" : ": " + askText));
        send(m);
        emit(obj("t", "link"));
    }

    public void send(JSONObject m) {
        final String token = Prefs.pcToken(app);
        final String relay = Prefs.pcRelay(app);
        if (token.isEmpty()) return;
        try {
            sender.execute(() -> {
                for (int attempt = 0; attempt < 3; attempt++) {
                    try {
                        JSONObject r = http(relay, "send", "POST", m.toString(), token, 15000);
                        presence(r);
                        return;
                    } catch (IOException e) {
                        BuddyState.log("PC send gagal: " + e.getMessage());
                        try {
                            Thread.sleep(1500L * (attempt + 1));
                        } catch (InterruptedException ie) {
                            return;
                        }
                    }
                }
                reachable = false;
                emit(obj("t", "link"));
            });
        } catch (RuntimeException ignored) {
        }
    }

    // ------------------------------------------------------------------ terima

    private void pollLoop() {
        long backoff = 1000;
        while (running && Thread.currentThread() == poller) {
            String token = Prefs.pcToken(app);
            if (token.isEmpty()) break;
            try {
                JSONObject r = http(Prefs.pcRelay(app), "recv&after=" + cursor + "&wait=20", "GET", null, token, 45000);
                backoff = 1000;
                presence(r);
                JSONArray msgs = r.optJSONArray("msgs");
                if (msgs != null) {
                    for (int i = 0; i < msgs.length(); i++) {
                        JSONObject m = msgs.optJSONObject(i);
                        if (m == null) continue;
                        cursor = Math.max(cursor, m.optLong("id", cursor));
                        handle(m);
                    }
                }
            } catch (IOException e) {
                if (!running) break;
                if (reachable) {
                    reachable = false;
                    emit(obj("t", "link"));
                }
                if (e.getMessage() != null && e.getMessage().contains("401")) {
                    BuddyState.log("PC: token ditolak relay — padankan semula");
                }
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    break;
                }
                backoff = Math.min(backoff * 2, 30000);
            }
        }
    }

    private void presence(JSONObject r) {
        boolean h = r.optBoolean("hub_online", hubOnline);
        boolean changed = h != hubOnline || !reachable;
        hubOnline = h;
        reachable = true;
        if (changed) emit(obj("t", "link"));
    }

    private void handle(JSONObject m) {
        String t = m.optString("t", "");
        lastEventAt = System.currentTimeMillis();
        switch (t) {
            case "state":
                active = m.optString("active", "");
                if ("null".equals(active)) active = "";
                busy = m.optBoolean("busy", false);
                JSONArray pend = m.optJSONArray("pending");
                if (pend == null || pend.length() == 0) {
                    if (pendingQid != null) cancelNotification();
                    pendingQid = null;
                    pendingText = "";
                }
                break;
            case "activity":
                lastActivity = (m.optString("project", "").isEmpty() ? "" : m.optString("project") + ": ")
                        + m.optString("text", "");
                addLog("• " + lastActivity);
                hist("act", lastActivity, m.optString("text", ""));
                break;
            case "ask":
                pendingQid = m.optString("qid", null);
                pendingText = m.optString("text", "");
                addLog("? " + pendingText);
                hist("ask", pendingText, null);
                showAskNotification(pendingQid, pendingText, m.optString("detail", ""));
                break;
            case "ask_done":
                if (!"telefon".equals(m.optString("by", "telefon"))) {
                    History.add(app, "no", "Tidak dijawab / dibatalkan (" + m.optString("by", "") + ")");
                }
                if (m.optString("qid", "").equals(pendingQid)) {
                    pendingQid = null;
                    pendingText = "";
                    cancelNotification();
                }
                break;
            case "done":
                busy = false;
                addLog((m.optBoolean("ok", true) ? "✔ " : "✖ ") + m.optString("project", "") + " selesai ("
                        + m.optInt("secs", 0) + " s)");
                History.add(app, "done", m.optString("project", "") + (m.optBoolean("ok", true) ? " selesai" : " berhenti/ralat")
                        + " (" + m.optInt("secs", 0) + " s)\n" + m.optString("text", ""));
                break;
            case "reply":
                addLog("Jarvis: " + m.optString("text", ""));
                hist("jarvis", m.optString("text", ""), null);
                break;
            default:
                break;
        }
        emit(m);
    }

    private void emit(JSONObject m) {
        main.post(() -> {
            for (Listener l : listeners) {
                try {
                    l.onPcEvent(m);
                } catch (RuntimeException e) {
                    BuddyState.log("PC listener: " + e);
                }
            }
            BuddyState.changed();
        });
    }

    // ------------------------------------------------------------------ notifikasi kelulusan

    private void showAskNotification(String qid, String text, String detail) {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm == null || qid == null) return;
        if (nm.getNotificationChannel(CH_PC) == null) {
            NotificationChannel ch = new NotificationChannel(CH_PC, "Kelulusan Claude di PC", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Permintaan kebenaran daripada Claude Code pada PC devpx");
            nm.createNotificationChannel(ch);
        }
        Icon icon = Icon.createWithResource(app, R.drawable.ic_stat_buddy);
        PendingIntent yes = PendingIntent.getBroadcast(app, 21,
                new Intent(app, PcActionReceiver.class).setAction(PcActionReceiver.APPROVE).putExtra("qid", qid),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent no = PendingIntent.getBroadcast(app, 22,
                new Intent(app, PcActionReceiver.class).setAction(PcActionReceiver.DENY).putExtra("qid", qid),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open = PendingIntent.getActivity(app, 23, new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String body = detail.isEmpty() ? text : text + "\n\n" + detail;
        Notification n = new Notification.Builder(app, CH_PC)
                .setSmallIcon(R.drawable.ic_stat_buddy)
                .setContentTitle("Jarvis: kebenaran diperlukan")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(icon, "Tolak", no).build())
                .addAction(new Notification.Action.Builder(icon, "Lulus", yes).setAuthenticationRequired(true).build())
                .build();
        try {
            nm.notify(NOTIF_PC, n);
        } catch (SecurityException e) {
            BuddyState.log("PC notifikasi: " + e);
        }
    }

    private void cancelNotification() {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_PC);
    }

    // ------------------------------------------------------------------ HTTP

    private static JSONObject http(String relay, String action, String method, String body, String token, int readTimeout)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(relay + "?a=" + action).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(readTimeout);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/json");
            if (token != null) {
                c.setRequestProperty("X-Jarvis-Token", token);
                c.setRequestProperty("X-Jarvis-Role", "phone");
            }
            if (body != null) {
                c.setDoOutput(true);
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(b);
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = read(in);
            JSONObject j;
            try {
                j = new JSONObject(text.isEmpty() ? "{}" : text);
            } catch (JSONException e) {
                throw new IOException("Jawapan relay tidak sah (HTTP " + code + ")");
            }
            if (code >= 400 && !"pair_claim".equals(action)) throw new IOException("HTTP " + code + " " + j.optString("error"));
            return j;
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    // ------------------------------------------------------------------ JSON kecil

    static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        for (int i = 0; i + 1 < kv.length; i += 2) put(o, String.valueOf(kv[i]), kv[i + 1]);
        return o;
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (JSONException ignored) {
        }
    }
}
