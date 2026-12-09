package com.msims.buddymeja;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Sejarah perbualan Jarvis yang disimpan dalam telefon (fail JSONL dalam storan app).
 * Jenis: you (Zack), jarvis (jawapan), act (aktiviti Claude di PC), ask (minta kebenaran),
 * ok / no (lulus / tolak), done (tugasan selesai), err.
 */
public final class History {

    public static final class Entry {
        public final long ts;
        public final String kind;
        public final String text;

        Entry(long ts, String kind, String text) {
            this.ts = ts;
            this.kind = kind;
            this.text = text;
        }
    }

    private static final String FILE = "sejarah.jsonl";
    private static final int MAX = 1500;
    private static final int KEEP = 1200;

    private static int lines = -1;
    private static String lastKey = "";
    private static long lastAt;

    private History() {
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), FILE);
    }

    public static synchronized void add(Context c, String kind, String text) {
        if (c == null || text == null) return;
        text = text.trim();
        if (text.isEmpty()) return;
        long now = System.currentTimeMillis();
        String key = kind + "|" + text;
        if (key.equals(lastKey) && now - lastAt < 5000) return;
        lastKey = key;
        lastAt = now;
        try {
            JSONObject o = new JSONObject();
            o.put("t", now);
            o.put("k", kind);
            o.put("x", text.length() > 4000 ? text.substring(0, 4000) + "…" : text);
            try (Writer w = new OutputStreamWriter(new FileOutputStream(file(c), true), StandardCharsets.UTF_8)) {
                w.write(o.toString());
                w.write('\n');
            }
            if (lines < 0) lines = load(c).size();
            else lines++;
            if (lines > MAX) trim(c);
        } catch (Exception e) {
            BuddyState.log("Sejarah: " + e);
        }
    }

    public static synchronized List<Entry> load(Context c) {
        List<Entry> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                try {
                    JSONObject o = new JSONObject(line);
                    out.add(new Entry(o.optLong("t"), o.optString("k", "act"), o.optString("x", "")));
                } catch (Exception ignored) {
                }
            }
        } catch (IOException e) {
            BuddyState.log("Sejarah baca: " + e);
        }
        return out;
    }

    public static synchronized void clear(Context c) {
        //noinspection ResultOfMethodCallIgnored
        file(c).delete();
        lines = 0;
    }

    private static void trim(Context c) throws Exception {
        List<Entry> all = load(c);
        List<Entry> keep = all.subList(Math.max(0, all.size() - KEEP), all.size());
        File tmp = new File(file(c).getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp, false), StandardCharsets.UTF_8)) {
            for (Entry e : keep) {
                JSONObject o = new JSONObject();
                o.put("t", e.ts);
                o.put("k", e.kind);
                o.put("x", e.text);
                w.write(o.toString());
                w.write('\n');
            }
        }
        if (!tmp.renameTo(file(c))) throw new IOException("rename");
        lines = keep.size();
    }
}
