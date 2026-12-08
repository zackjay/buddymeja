package com.msims.buddymeja;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Protokol Hardware Buddy app Claude desktop (rujukan: REFERENCE.md dalam
 * repo anthropics/claude-desktop-buddy).
 *
 * Kelas ini tiada kod Android selain org.json, supaya boleh diuji pada JVM.
 */
public final class Protocol {

    private Protocol() {}

    /** Permintaan kebenaran daripada desktop. */
    public static final class Prompt {
        public final String id;
        public final String tool;
        public final String hint;

        public Prompt(String id, String tool, String hint) {
            this.id = id;
            this.tool = tool;
            this.hint = hint;
        }
    }

    /** Snapshot keadaan sesi (dihantar bila berubah + setiap 10 s). */
    public static final class Snapshot {
        public int total;
        public int running;
        public int waiting;
        public String msg = "";
        public List<String> entries = Collections.emptyList();
        public long tokens;
        public long tokensToday;
        public Prompt prompt; // null jika tiada keputusan diperlukan
    }

    /** Penerima mesej yang telah dihurai. */
    public interface Handler {
        void onSnapshot(Snapshot snapshot);

        void onTurn(String role, String text);

        void onTimeSync(long epochSec, int offsetSec);

        /** Arahan yang memerlukan ack (status, name, owner, unpair, char_begin, ...). */
        void onCommand(String cmd, JSONObject message);

        void onUnknown(String line);
    }

    /** Hurai satu baris JSON dan hantar kepada handler yang sesuai. */
    public static void dispatch(String line, Handler h) {
        JSONObject o;
        try {
            o = new JSONObject(line);
        } catch (JSONException e) {
            h.onUnknown(line);
            return;
        }

        String cmd = o.optString("cmd", "");
        if (!cmd.isEmpty()) {
            h.onCommand(cmd, o);
            return;
        }

        if ("turn".equals(o.optString("evt", ""))) {
            h.onTurn(o.optString("role", ""), turnText(o));
            return;
        }

        JSONArray time = o.optJSONArray("time");
        if (time != null) {
            h.onTimeSync(time.optLong(0, 0), time.optInt(1, 0));
            return;
        }

        if (o.has("total") || o.has("running") || o.has("waiting")
                || o.has("prompt") || o.has("entries") || o.has("msg")) {
            h.onSnapshot(parseSnapshot(o));
            return;
        }

        h.onUnknown(line);
    }

    static Snapshot parseSnapshot(JSONObject o) {
        Snapshot s = new Snapshot();
        s.total = o.optInt("total", 0);
        s.running = o.optInt("running", 0);
        s.waiting = o.optInt("waiting", 0);
        s.msg = o.optString("msg", "");
        s.tokens = o.optLong("tokens", 0);
        s.tokensToday = o.optLong("tokens_today", 0);

        JSONArray e = o.optJSONArray("entries");
        if (e != null) {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < e.length(); i++) {
                String v = e.optString(i, "");
                if (!v.isEmpty()) list.add(v);
            }
            s.entries = list;
        }

        JSONObject p = o.optJSONObject("prompt");
        if (p != null) {
            String id = p.optString("id", "");
            if (!id.isEmpty()) {
                s.prompt = new Prompt(id, p.optString("tool", ""), p.optString("hint", ""));
            }
        }
        return s;
    }

    static String turnText(JSONObject o) {
        JSONArray content = o.optJSONArray("content");
        if (content == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject part = content.optJSONObject(i);
            if (part == null) continue;
            if ("text".equals(part.optString("type", ""))) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(part.optString("text", ""));
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- binaan

    /** {"cmd":"permission","id":...,"decision":"once"|"deny"} */
    public static String permission(String id, boolean approve) {
        JSONObject o = new JSONObject();
        put(o, "cmd", "permission");
        put(o, "id", id);
        put(o, "decision", approve ? "once" : "deny");
        return o.toString();
    }

    /** {"ack":cmd,"ok":ok,"n":n[,"error":...]} */
    public static String ack(String cmd, boolean ok, int n, String error) {
        JSONObject o = new JSONObject();
        put(o, "ack", cmd);
        put(o, "ok", ok);
        put(o, "n", n);
        if (!ok && error != null && !error.isEmpty()) put(o, "error", error);
        return o.toString();
    }

    /** Data untuk balasan {"cmd":"status"}. Medan bernilai negatif ditinggalkan. */
    public static final class Status {
        public String name = "";
        public boolean secure;
        public int batteryPct = -1;
        public int batteryMv = -1;
        public int batteryMa = Integer.MIN_VALUE;
        public boolean usb;
        public long uptimeSec;
        public long heap;
        public int approved;
        public int denied;
    }

    public static String statusAck(Status st) {
        JSONObject data = new JSONObject();
        put(data, "name", st.name);
        if (st.secure) put(data, "sec", true);

        if (st.batteryPct >= 0) {
            JSONObject bat = new JSONObject();
            put(bat, "pct", st.batteryPct);
            if (st.batteryMv >= 0) put(bat, "mV", st.batteryMv);
            if (st.batteryMa != Integer.MIN_VALUE) put(bat, "mA", st.batteryMa);
            put(bat, "usb", st.usb);
            put(data, "bat", bat);
        }

        JSONObject sys = new JSONObject();
        put(sys, "up", st.uptimeSec);
        put(sys, "heap", st.heap);
        put(data, "sys", sys);

        JSONObject stats = new JSONObject();
        put(stats, "appr", st.approved);
        put(stats, "deny", st.denied);
        put(data, "stats", stats);

        JSONObject o = new JSONObject();
        put(o, "ack", "status");
        put(o, "ok", true);
        put(o, "data", data);
        return o.toString();
    }

    /** Langkah tolakan folder watak; Fasa 1 hanya membalas ack tanpa menyimpan. */
    public static boolean isFolderPushStep(String cmd) {
        switch (cmd) {
            case "char_begin":
            case "file":
            case "chunk":
            case "file_end":
            case "char_end":
                return true;
            default:
                return false;
        }
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
