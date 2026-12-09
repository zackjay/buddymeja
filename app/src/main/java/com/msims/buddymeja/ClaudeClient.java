package com.msims.buddymeja;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

/** Klien ringkas Claude Messages API (tanpa pustaka luar). Java tulen + org.json. */
public final class ClaudeClient {

    private ClaudeClient() {}

    public static final String ENDPOINT = "https://api.anthropic.com/v1/messages";
    public static final String VERSION = "2023-06-01";
    public static final String MODEL_FAST = "claude-haiku-5-5";
    public static final String MODEL_SMART = "claude-sonnet-5-5";

    /** Hasil panggilan: sama ada teks jawapan, atau mesej ralat yang boleh dibacakan. */
    public static final class Result {
        public final String text;
        public final String error;
        public final int httpCode;

        Result(String text, String error, int httpCode) {
            this.text = text;
            this.error = error;
            this.httpCode = httpCode;
        }

        public boolean ok() {
            return error == null;
        }
    }

    /** Arahan sistem: watak Jarvis, jawapan pendek untuk dibacakan, konteks status semasa. */
    public static String systemPrompt(String owner, String statusContext) {
        String who = (owner == null || owner.isEmpty()) ? "pengguna" : owner;
        return "Anda ialah " + VoiceIntents.NAME + ", robot meja kecil yang comel dan mesra milik " + who
                + ". Anda tinggal dalam telefon di sebelah PC dan bercakap dengan " + who + " melalui suara.\n"
                + "Cara menjawab:\n"
                + "- Jawapan anda akan dibacakan oleh suara robot. Gunakan Bahasa Melayu yang santai dan jelas, "
                + "biasanya 1 hingga 3 ayat pendek. Panjangkan hanya jika diminta.\n"
                + "- Jangan guna markdown, senarai, emoji, jadual atau blok kod. Sebut nombor dengan cara yang mudah didengar.\n"
                + "- Jika soalan kurang jelas, tanya satu soalan ringkas.\n"
                + "Apa yang anda tahu tentang kerja Claude di PC (dihantar oleh app Claude desktop):\n"
                + statusContext + "\n"
                + "Had anda: anda tidak boleh meluluskan atau menolak kebenaran sendiri; minta " + who
                + " sebut \"lulus\" atau \"tolak\". Anda tidak boleh memberi arahan atau kerja baharu kepada Claude di PC, "
                + "membuka fail, atau melihat skrin PC. Jika diminta, terangkan had ini dengan ringkas.";
    }

    /** Ringkasan status untuk konteks model. */
    public static String statusContext(Protocol.Snapshot s, Protocol.Prompt p, boolean connected, String lastTurn) {
        StringBuilder sb = new StringBuilder();
        if (!connected) {
            sb.append("- Tidak bersambung dengan app Claude desktop sekarang.");
            return sb.toString();
        }
        if (s == null) {
            sb.append("- Bersambung, tetapi belum ada data sesi.");
        } else {
            sb.append("- Sesi: ").append(s.total).append(" jumlah, ").append(s.running).append(" berjalan, ")
                    .append(s.waiting).append(" menunggu kebenaran.\n");
            if (!s.msg.isEmpty()) sb.append("- Aktiviti terkini: ").append(s.msg).append('\n');
            for (int i = 0; i < Math.min(5, s.entries.size()); i++) {
                sb.append("- Log: ").append(s.entries.get(i)).append('\n');
            }
            sb.append("- Token hari ini: ").append(s.tokensToday).append('.');
        }
        if (p != null) {
            sb.append("\n- Permintaan kebenaran menunggu: alat ").append(p.tool).append(", butiran: ").append(p.hint);
        }
        if (lastTurn != null && !lastTurn.isEmpty()) {
            String t = lastTurn.length() > 600 ? lastTurn.substring(0, 600) + "…" : lastTurn;
            sb.append("\n- Mesej terakhir Claude di PC: ").append(t);
        }
        return sb.toString();
    }

    public static String buildBody(String model, String system, JSONArray messages, int maxTokens) {
        try {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", maxTokens);
            body.put("system", system);
            body.put("messages", messages);
            return body.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    public static JSONObject message(String role, String text) {
        try {
            JSONObject m = new JSONObject();
            m.put("role", role);
            m.put("content", text);
            return m;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ambil teks daripada respons API (gabung semua blok "text"). */
    public static String parseText(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        JSONArray content = o.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.optJSONObject(i);
                if (b != null && "text".equals(b.optString("type", ""))) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(b.optString("text", ""));
                }
            }
        }
        return sb.toString().trim();
    }

    /** Mesej ralat yang mesra untuk dibacakan. */
    public static String errorMessage(int code, String body) {
        String detail = "";
        try {
            JSONObject err = new JSONObject(body).optJSONObject("error");
            if (err != null) detail = err.optString("message", "");
        } catch (JSONException | RuntimeException ignored) {
        }
        switch (code) {
            case 401:
                return "Kunci API Claude tidak sah. Semak semula dalam tetapan.";
            case 403:
                return "Kunci API ini tiada kebenaran untuk model tersebut.";
            case 404:
                return "Model Claude tidak dijumpai. Cuba pilih model lain dalam tetapan.";
            case 429:
                return "Terlalu banyak permintaan. Cuba lagi sebentar.";
            case 529:
            case 503:
                return "Claude sedang sibuk. Cuba lagi sebentar.";
            default:
                if (code == 400 && detail.toLowerCase().contains("credit")) {
                    return "Baki kredit API tidak mencukupi.";
                }
                return "Maaf, Claude membalas ralat " + code + ".";
        }
    }

    /** Panggilan sebenar (jalankan di luar thread utama). */
    public static Result send(String apiKey, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(ENDPOINT).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(10_000);
            c.setReadTimeout(45_000);
            c.setDoOutput(true);
            c.setRequestProperty("content-type", "application/json");
            c.setRequestProperty("x-api-key", apiKey);
            c.setRequestProperty("anthropic-version", VERSION);
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(out.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(out);
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String resp = in == null ? "" : readAll(in);
            if (code != 200) return new Result(null, errorMessage(code, resp), code);
            String text = parseText(resp);
            if (text.isEmpty()) return new Result(null, "Claude tidak memberi jawapan.", code);
            return new Result(text, null, code);
        } catch (UnknownHostException e) {
            return new Result(null, "Tiada sambungan internet.", 0);
        } catch (SocketTimeoutException e) {
            return new Result(null, "Claude mengambil masa terlalu lama. Cuba lagi.", 0);
        } catch (IOException | JSONException e) {
            return new Result(null, "Maaf, saya tidak dapat menghubungi Claude.", 0);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString(StandardCharsets.UTF_8.name());
        }
    }
}
