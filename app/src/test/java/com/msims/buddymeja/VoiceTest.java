package com.msims.buddymeja;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

public class VoiceTest {

    // ------------------------------------------------------------ niat ucapan

    @Test
    public void approveAndDenyOnlyWithPendingPrompt() {
        assertEquals(VoiceIntents.Intent.APPROVE, VoiceIntents.classify("Lulus", true));
        assertEquals(VoiceIntents.Intent.APPROVE, VoiceIntents.classify("Hai Jarvis, luluskan!", true));
        assertEquals(VoiceIntents.Intent.APPROVE, VoiceIntents.classify("ok boleh", true));
        assertEquals(VoiceIntents.Intent.DENY, VoiceIntents.classify("tolak", true));
        assertEquals(VoiceIntents.Intent.DENY, VoiceIntents.classify("jangan lulus", true));
        assertEquals(VoiceIntents.Intent.DENY, VoiceIntents.classify("tak boleh", true));
        // Tiada permintaan: dianggap perbualan
        assertEquals(VoiceIntents.Intent.CHAT, VoiceIntents.classify("lulus", false));
        // Ayat panjang yang kebetulan ada "boleh" bukan kelulusan
        assertEquals(VoiceIntents.Intent.CHAT,
                VoiceIntents.classify("boleh terangkan apa yang Claude sedang buat sekarang", true));
    }

    @Test
    public void statusEndStop() {
        assertEquals(VoiceIntents.Intent.STATUS, VoiceIntents.classify("apa status?", false));
        assertEquals(VoiceIntents.Intent.STATUS, VoiceIntents.classify("Hey Jarvis status", false));
        assertEquals(VoiceIntents.Intent.END, VoiceIntents.classify("terima kasih Jarvis", false));
        assertEquals(VoiceIntents.Intent.STOP, VoiceIntents.classify("diam", false));
        assertEquals(VoiceIntents.Intent.CHAT, VoiceIntents.classify("dah siap ke kerja tadi", false));
        assertEquals(VoiceIntents.Intent.CHAT, VoiceIntents.classify("ceritakan satu lawak", false));
    }

    @Test
    public void wakeWordDetection() {
        assertTrue(VoiceIntents.isWake("hey jarvis"));
        assertTrue(VoiceIntents.isWake("{\"partial\" : \"hi jarvis\"}"));
        assertFalse(VoiceIntents.isWake("[unk]"));
        assertFalse(VoiceIntents.isWake("hello there"));
        assertEquals("lulus", VoiceIntents.stripWake(VoiceIntents.normalize("Hai Jarvis, lulus")));
        assertEquals("", VoiceIntents.stripWake(VoiceIntents.normalize("Hey Jarvis")));
    }

    @Test
    public void normalizeStripsAccentsAndPunctuation() {
        assertEquals("cafe ok", VoiceIntents.normalize("Café, OK!!"));
    }

    @Test
    public void statusSentence() {
        Protocol.Snapshot s = new Protocol.Snapshot();
        s.total = 3;
        s.running = 1;
        s.waiting = 1;
        s.tokensToday = 31200;
        Protocol.Prompt p = new Protocol.Prompt("req_1", "Bash", "ls");
        String t = VoiceIntents.statusSentence(s, p, true);
        assertTrue(t, t.startsWith("Ada 3 sesi, 1 sedang berjalan, 1 menunggu anda."));
        assertTrue(t, t.contains("kebenaran untuk Bash"));
        assertTrue(t, t.contains("31 ribu"));
        assertEquals("Saya belum bersambung dengan app Claude di PC.", VoiceIntents.statusSentence(s, null, false));
    }

    @Test
    public void forSpeechRemovesMarkdown() {
        assertEquals("Ini penting dan kod", VoiceIntents.forSpeech("**Ini** _penting_ dan `kod`"));
        assertEquals("Lihat laman", VoiceIntents.forSpeech("Lihat [laman](https://x.y)"));
    }

    // ------------------------------------------------------------ Claude API

    @Test
    public void buildsRequestBody() throws Exception {
        JSONArray msgs = new JSONArray();
        msgs.put(ClaudeClient.message("user", "Hai"));
        JSONObject body = new JSONObject(ClaudeClient.buildBody(ClaudeClient.MODEL_FAST, "sys", msgs, 300));
        assertEquals("claude-haiku-5-5", body.getString("model"));
        assertEquals(300, body.getInt("max_tokens"));
        assertEquals("sys", body.getString("system"));
        assertEquals("user", body.getJSONArray("messages").getJSONObject(0).getString("role"));
        assertEquals("Hai", body.getJSONArray("messages").getJSONObject(0).getString("content"));
    }

    @Test
    public void parsesResponseText() throws Exception {
        String resp = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Hai! Saya Jarvis.\"},{\"type\":\"text\",\"text\":\"Apa khabar?\"}],"
                + "\"stop_reason\":\"end_turn\"}";
        assertEquals("Hai! Saya Jarvis. Apa khabar?", ClaudeClient.parseText(resp));
    }

    @Test
    public void friendlyErrors() {
        assertTrue(ClaudeClient.errorMessage(401, "{}").contains("tidak sah"));
        assertTrue(ClaudeClient.errorMessage(429, "").contains("Terlalu banyak"));
        assertTrue(ClaudeClient.errorMessage(400,
                "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Your credit balance is too low\"}}")
                .contains("kredit"));
        assertTrue(ClaudeClient.errorMessage(500, "not json").contains("500"));
    }

    @Test
    public void systemPromptCarriesStatus() {
        Protocol.Snapshot s = new Protocol.Snapshot();
        s.total = 2;
        s.running = 1;
        s.msg = "menulis ujian";
        s.entries = Arrays.asList("10:42 git push");
        String ctx = ClaudeClient.statusContext(s, null, true, "Siap!");
        assertTrue(ctx.contains("2 jumlah, 1 berjalan"));
        assertTrue(ctx.contains("menulis ujian"));
        assertTrue(ctx.contains("10:42 git push"));
        assertTrue(ctx.contains("Siap!"));
        String sys = ClaudeClient.systemPrompt("Zack", ctx);
        assertTrue(sys.startsWith("Anda ialah Jarvis"));
        assertTrue(sys.contains("milik Zack"));
        assertFalse(ClaudeClient.systemPrompt("", ctx).contains("milik ."));
    }
}
