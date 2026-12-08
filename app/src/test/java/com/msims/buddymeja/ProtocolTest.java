package com.msims.buddymeja;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ProtocolTest {

    /** Rakam semua panggilan handler. */
    static class Rec implements Protocol.Handler {
        Protocol.Snapshot snap;
        String turnRole, turnText, cmd, unknown;
        JSONObject cmdMsg;
        long epoch = -1;
        int offset;

        @Override public void onSnapshot(Protocol.Snapshot s) { snap = s; }
        @Override public void onTurn(String role, String text) { turnRole = role; turnText = text; }
        @Override public void onTimeSync(long e, int o) { epoch = e; offset = o; }
        @Override public void onCommand(String c, JSONObject m) { cmd = c; cmdMsg = m; }
        @Override public void onUnknown(String line) { unknown = line; }
    }

    private static final String SNAPSHOT = "{\"total\":3,\"running\":1,\"waiting\":1,"
            + "\"msg\":\"approve: Bash\",\"entries\":[\"10:42 git push\",\"10:41 yarn test\","
            + "\"10:39 reading file...\"],\"tokens\":184502,\"tokens_today\":31200,"
            + "\"prompt\":{\"id\":\"req_abc123\",\"tool\":\"Bash\",\"hint\":\"rm -rf /tmp/foo\"}}";

    @Test
    public void parsesSnapshotWithPrompt() {
        Rec r = new Rec();
        Protocol.dispatch(SNAPSHOT, r);
        assertNotNull(r.snap);
        assertEquals(3, r.snap.total);
        assertEquals(1, r.snap.running);
        assertEquals(1, r.snap.waiting);
        assertEquals("approve: Bash", r.snap.msg);
        assertEquals(3, r.snap.entries.size());
        assertEquals("10:42 git push", r.snap.entries.get(0));
        assertEquals(184502L, r.snap.tokens);
        assertEquals(31200L, r.snap.tokensToday);
        assertNotNull(r.snap.prompt);
        assertEquals("req_abc123", r.snap.prompt.id);
        assertEquals("Bash", r.snap.prompt.tool);
        assertEquals("rm -rf /tmp/foo", r.snap.prompt.hint);
    }

    @Test
    public void snapshotWithoutPromptHasNullPrompt() {
        Rec r = new Rec();
        Protocol.dispatch("{\"total\":1,\"running\":0,\"waiting\":0,\"msg\":\"\",\"entries\":[]}", r);
        assertNotNull(r.snap);
        assertNull(r.snap.prompt);
        assertEquals(0, r.snap.entries.size());
    }

    @Test
    public void parsesTurnText() {
        Rec r = new Rec();
        Protocol.dispatch("{\"evt\":\"turn\",\"role\":\"assistant\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Siap!\"},{\"type\":\"tool_use\"}]}", r);
        assertEquals("assistant", r.turnRole);
        assertEquals("Siap!", r.turnText);
    }

    @Test
    public void parsesTimeSync() {
        Rec r = new Rec();
        Protocol.dispatch("{ \"time\": [1775731234, -25200] }", r);
        assertEquals(1775731234L, r.epoch);
        assertEquals(-25200, r.offset);
    }

    @Test
    public void parsesCommands() {
        Rec r = new Rec();
        Protocol.dispatch("{\"cmd\":\"owner\",\"name\":\"Zack\"}", r);
        assertEquals("owner", r.cmd);
        assertEquals("Zack", r.cmdMsg.optString("name"));

        Protocol.dispatch("{\"cmd\":\"status\"}", r);
        assertEquals("status", r.cmd);
    }

    @Test
    public void badJsonIsUnknown() {
        Rec r = new Rec();
        Protocol.dispatch("not json", r);
        assertEquals("not json", r.unknown);
        assertNull(r.snap);
    }

    @Test
    public void permissionMessageMatchesReference() throws Exception {
        JSONObject a = new JSONObject(Protocol.permission("req_abc123", true));
        assertEquals("permission", a.getString("cmd"));
        assertEquals("req_abc123", a.getString("id"));
        assertEquals("once", a.getString("decision"));

        JSONObject d = new JSONObject(Protocol.permission("req_abc123", false));
        assertEquals("deny", d.getString("decision"));
    }

    @Test
    public void ackFormat() throws Exception {
        JSONObject ok = new JSONObject(Protocol.ack("owner", true, 0, null));
        assertEquals("owner", ok.getString("ack"));
        assertTrue(ok.getBoolean("ok"));
        assertEquals(0, ok.getInt("n"));
        assertFalse(ok.has("error"));

        JSONObject bad = new JSONObject(Protocol.ack("xyz", false, 0, "unsupported"));
        assertFalse(bad.getBoolean("ok"));
        assertEquals("unsupported", bad.getString("error"));
    }

    @Test
    public void statusAckFormat() throws Exception {
        Protocol.Status st = new Protocol.Status();
        st.name = "Claude-S25U";
        st.secure = true;
        st.batteryPct = 87;
        st.batteryMv = 4012;
        st.batteryMa = -120;
        st.usb = true;
        st.uptimeSec = 8412;
        st.heap = 84200;
        st.approved = 42;
        st.denied = 3;
        JSONObject o = new JSONObject(Protocol.statusAck(st));
        assertEquals("status", o.getString("ack"));
        assertTrue(o.getBoolean("ok"));
        JSONObject data = o.getJSONObject("data");
        assertEquals("Claude-S25U", data.getString("name"));
        assertTrue(data.getBoolean("sec"));
        assertEquals(87, data.getJSONObject("bat").getInt("pct"));
        assertEquals(4012, data.getJSONObject("bat").getInt("mV"));
        assertEquals(-120, data.getJSONObject("bat").getInt("mA"));
        assertTrue(data.getJSONObject("bat").getBoolean("usb"));
        assertEquals(8412, data.getJSONObject("sys").getLong("up"));
        assertEquals(42, data.getJSONObject("stats").getInt("appr"));
        assertEquals(3, data.getJSONObject("stats").getInt("deny"));
    }

    @Test
    public void statusAckOmitsSecWhenNotBonded() throws Exception {
        Protocol.Status st = new Protocol.Status();
        st.name = "Buddy";
        JSONObject data = new JSONObject(Protocol.statusAck(st)).getJSONObject("data");
        assertFalse(data.has("sec"));
        assertFalse(data.has("bat"));
    }

    @Test
    public void folderPushStepsRecognised() {
        assertTrue(Protocol.isFolderPushStep("char_begin"));
        assertTrue(Protocol.isFolderPushStep("chunk"));
        assertTrue(Protocol.isFolderPushStep("char_end"));
        assertFalse(Protocol.isFolderPushStep("status"));
    }

    // ------------------------------------------------------------ LineFramer

    @Test
    public void framerJoinsFragmentsAcrossWrites() {
        LineFramer f = new LineFramer();
        byte[] all = (SNAPSHOT + "\n{\"cmd\":\"status\"}\n").getBytes(StandardCharsets.UTF_8);
        List<String> got = new ArrayList<>();
        for (int i = 0; i < all.length; i += 20) {
            int n = Math.min(20, all.length - i);
            byte[] part = new byte[n];
            System.arraycopy(all, i, part, 0, n);
            got.addAll(f.feed(part));
        }
        assertEquals(2, got.size());
        assertEquals(SNAPSHOT, got.get(0));
        assertEquals("{\"cmd\":\"status\"}", got.get(1));
        assertEquals(0, f.pendingBytes());
    }

    @Test
    public void framerKeepsMultibyteCharsSplitAcrossChunks() {
        LineFramer f = new LineFramer();
        String line = "{\"msg\":\"sedang menulis fail — selesai ✓\"}";
        byte[] all = (line + "\n").getBytes(StandardCharsets.UTF_8);
        List<String> got = new ArrayList<>();
        for (byte b : all) got.addAll(f.feed(new byte[]{b})); // satu bait setiap tulisan
        assertEquals(1, got.size());
        assertEquals(line, got.get(0));
    }

    @Test
    public void framerHandlesCrLfAndBlankLines() {
        LineFramer f = new LineFramer();
        List<String> got = f.feed("{\"a\":1}\r\n\n\n{\"b\":2}\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(2, got.size());
        assertEquals("{\"a\":1}", got.get(0));
        assertEquals("{\"b\":2}", got.get(1));
    }

    @Test
    public void framerDropsOversizedLine() {
        LineFramer f = new LineFramer();
        byte[] big = new byte[LineFramer.MAX_LINE_BYTES + 10];
        java.util.Arrays.fill(big, (byte) 'x');
        assertTrue(f.feed(big).isEmpty());
        List<String> got = f.feed("\n{\"ok\":1}\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(1, got.size());
        assertEquals("{\"ok\":1}", got.get(0));
    }

    @Test
    public void chunkSplitsAndAddsNewline() {
        String json = Protocol.permission("req_abc123", true);
        List<byte[]> parts = LineFramer.chunk(json, 20);
        int total = 0;
        StringBuilder sb = new StringBuilder();
        for (byte[] p : parts) {
            assertTrue(p.length <= 20);
            total += p.length;
            sb.append(new String(p, StandardCharsets.UTF_8));
        }
        assertEquals(json.getBytes(StandardCharsets.UTF_8).length + 1, total);
        assertEquals(json + "\n", sb.toString());

        // Aliran keluar boleh dihurai semula oleh pembingkai (ujian pergi-balik)
        LineFramer f = new LineFramer();
        List<String> back = new ArrayList<>();
        for (byte[] p : parts) back.addAll(f.feed(p));
        assertEquals(1, back.size());
        assertEquals(json, back.get(0));
    }
}
