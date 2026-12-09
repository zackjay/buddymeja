package com.msims.buddymeja;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Paparan meja Jarvis: watak, status sesi Claude, butang Lulus/Tolak, dan perbualan suara. */
@SuppressLint("MissingPermission")
public class MainActivity extends Activity implements BuddyState.Listener, VoiceController.Ui {

    private static final int C_BG = 0xFF0B0F14;
    private static final int C_CARD = 0xFF151B23;
    private static final int C_TEXT = 0xFFE6EDF3;
    private static final int C_MUTED = 0xFF8B98A5;
    private static final int C_GREEN = 0xFF22C55E;
    private static final int C_RED = 0xFFEF4444;
    private static final int C_AMBER = 0xFFF59E0B;
    private static final int C_BLUE = 0xFF3B82F6;
    private static final int C_GREY = 0xFF64748B;

    private static final long DIM_AFTER_MS = 90_000;
    private static final int REQ_PERMS = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();

    private LinearLayout content;
    private View statusDot;
    private TextView statusText, noticeText, footer;
    private FaceView face;
    private TextView statTotal, statRunning, statWaiting, statTokens;
    private TextView msgText, entriesText, turnText;
    private LinearLayout promptCard;
    private TextView promptTool, promptHint;
    private LinearLayout convoCard;
    private LinearLayout pcCard;
    private TextView pcTitle;
    private TextView pcLog;
    private TextView pcAsk;
    private LinearLayout pcButtons;
    private TextView heardText, replyText;
    private TextView liveCaption;
    private LinearLayout faceBox;
    private boolean captionIsSpeech;
    private final Runnable captionHider = () -> {
        if (this.liveCaption != null && (this.voice == null || !this.voice.busy())) {
            liveCaption.setVisibility(View.GONE);
            captionIsSpeech = false;
        }
    };

    private VoiceController voice;
    private VoiceController.State vstate = VoiceController.State.OFF;
    private long convoAt;
    private String voiceNotice = "";

    private long lastInteraction = System.currentTimeMillis();
    private long lastShift;
    private boolean dimmed;
    private String shownPromptId = "";

    // ------------------------------------------------------------------ kitaran

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        voice = new VoiceController(this, this);
        PcLink.get(this).start();
        buildUi();
        applyDeskMode();
        ensurePermissionsAndStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        BuddyState.addListener(this);
        lastInteraction = System.currentTimeMillis();
        undim();
        refresh();
        ui.removeCallbacks(tick);
        ui.post(tick);
        voice.resume();
    }

    @Override
    protected void onPause() {
        voice.pause();
        BuddyState.removeListener(this);
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        voice.destroy();
        super.onDestroy();
    }

    @Override
    public void onBuddyStateChanged() {
        refresh();
    }

    // ------------------------------------------------------------------ suara (VoiceController.Ui)

    @Override
    public void onVoiceState(VoiceController.State s) {
        vstate = s;
        updateCaptionForState(s);
        if (voice.busy()) {
            lastInteraction = System.currentTimeMillis();
            convoAt = lastInteraction;
            if (dimmed) undim();
        }
        refresh();
    }

    @Override
    public void onHeard(String text, boolean partial) {
        heardText.setText("Anda: " + text + (partial ? "…" : ""));
        showCaption(partial ? "🎙 " + text + "…" : "“" + text + "”", true);
        if (!partial) History.add(this, "you", text);
        convoAt = System.currentTimeMillis();
        refresh();
    }

    @Override
    public void onReply(String text) {
        replyText.setText(VoiceIntents.NAME + ": " + text);
        if (!PcLink.loggedRecently(text)) History.add(this, "jarvis", text);
        convoAt = System.currentTimeMillis();
        refresh();
    }

    @Override
    public void onVoiceDecision(boolean approve) {
        decide(approve);
    }

    @Override
    public void onVoiceNotice(String text) {
        voiceNotice = text;
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        refresh();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            lastInteraction = System.currentTimeMillis();
            if (dimmed) {
                undim();
                return true; // sentuhan pertama hanya menyalakan skrin
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            boolean hasPrompt = BuddyState.prompt != null;
            if (Prefs.deskMode(MainActivity.this)) {
                if (hasPrompt) {
                    lastInteraction = now;
                    if (dimmed) undim();
                } else if (!dimmed && now - lastInteraction > DIM_AFTER_MS) {
                    dim();
                }
                if (dimmed && now - lastShift > 60_000) shiftPixels();
            }
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ kebenaran

    private String[] neededPermissions() {
        List<String> p = new ArrayList<>(Arrays.asList(
                android.Manifest.permission.BLUETOOTH_CONNECT,
                android.Manifest.permission.BLUETOOTH_ADVERTISE,
                android.Manifest.permission.RECORD_AUDIO));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        return p.toArray(new String[0]);
    }

    private boolean hasBt() {
        return checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissionsAndStart() {
        List<String> missing = new ArrayList<>();
        for (String p : neededPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (missing.isEmpty()) {
            startBuddy();
        } else {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        if (hasBt()) {
            startBuddy();
        } else {
            BuddyState.error = "Kebenaran \"Peranti berdekatan\" diperlukan. Buka Tetapan app → Kebenaran.";
            refresh();
        }
    }

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    private void startBuddy() {
        BluetoothAdapter a = adapter();
        if (a != null && !a.isEnabled()) {
            try {
                startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            } catch (RuntimeException ignored) {
            }
        }
        Intent i = new Intent(this, BuddyService.class).setAction(BuddyService.ACTION_START);
        try {
            startForegroundService(i);
        } catch (RuntimeException e) {
            BuddyState.error = "Gagal memulakan servis: " + e.getMessage();
            refresh();
        }
    }

    private void restartBuddy() {
        Intent i = new Intent(this, BuddyService.class).setAction(BuddyService.ACTION_RESTART);
        try {
            startForegroundService(i);
        } catch (RuntimeException e) {
            BuddyState.error = "Gagal memulakan semula servis: " + e.getMessage();
            refresh();
        }
    }

    private void stopBuddy() {
        Intent i = new Intent(this, BuddyService.class).setAction(BuddyService.ACTION_STOP);
        startService(i);
    }

    // ------------------------------------------------------------------ paparan

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(C_CARD, 18));
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(dp(6), dp(6), dp(6), dp(6));
        return p;
    }

    private TextView[] stat(LinearLayout row, String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(rounded(C_CARD, 16));
        box.setPadding(dp(6), dp(10), dp(6), dp(10));
        TextView num = text(30, C_TEXT, true);
        num.setGravity(Gravity.CENTER);
        num.setText("–");
        TextView lab = text(12, C_MUTED, false);
        lab.setGravity(Gravity.CENTER);
        lab.setText(label);
        box.addView(num);
        box.addView(lab);
        row.addView(box, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return new TextView[]{num, lab};
    }

    private TextView bigButton(String label, int color) {
        TextView b = text(22, Color.WHITE, true);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(color, 20));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(C_BG);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(14), dp(14), dp(14));
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Baris status
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(rounded(C_GREY, 6));
        header.addView(statusDot, new LinearLayout.LayoutParams(dp(12), dp(12)));
        statusText = text(15, C_TEXT, false);
        statusText.setPadding(dp(10), 0, dp(10), 0);
        statusText.setMaxLines(2);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView hist = text(24, C_MUTED, false);
        hist.setText("📜");
        hist.setPadding(dp(12), dp(4), dp(4), dp(4));
        hist.setOnClickListener(v -> showHistory());
        header.addView(hist);
        TextView mic = text(24, C_MUTED, false);
        mic.setText("🎤");
        mic.setPadding(dp(12), dp(4), dp(4), dp(4));
        mic.setOnClickListener(v -> voice.talkNow());
        header.addView(mic);
        TextView gear = text(24, C_MUTED, false);
        gear.setText("⚙");
        gear.setPadding(dp(12), dp(4), dp(4), dp(4));
        gear.setOnClickListener(v -> showSettings());
        header.addView(gear);

        noticeText = text(13, C_AMBER, false);
        noticeText.setPadding(dp(4), dp(6), dp(4), 0);
        noticeText.setVisibility(View.GONE);

        // Watak + kapsyen langsung arahan Zack di atasnya
        face = new FaceView(this);
        face.setOnClickListener(v -> voice.talkNow());
        liveCaption = text(22, C_TEXT, true);
        liveCaption.setGravity(Gravity.CENTER);
        liveCaption.setMaxLines(3);
        liveCaption.setEllipsize(TextUtils.TruncateAt.START);
        GradientDrawable capBg = rounded(0xE61E1B3A, 22);
        capBg.setStroke(dp(2), 0xFF22D3EE);
        liveCaption.setBackground(capBg);
        liveCaption.setPadding(dp(18), dp(12), dp(18), dp(12));
        liveCaption.setVisibility(View.GONE);
        faceBox = new LinearLayout(this);
        faceBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.setMargins(dp(8), dp(6), dp(8), dp(2));
        faceBox.addView(liveCaption, capLp);
        faceBox.addView(face, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Kiraan
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        statTotal = stat(stats, "Sesi")[0];
        statRunning = stat(stats, "Berjalan")[0];
        statWaiting = stat(stats, "Menunggu")[0];
        statTokens = stat(stats, "Token hari ini")[0];

        // Aktiviti
        LinearLayout info = card();
        msgText = text(17, C_TEXT, true);
        msgText.setMaxLines(2);
        msgText.setEllipsize(TextUtils.TruncateAt.END);
        entriesText = text(13, C_MUTED, false);
        entriesText.setTypeface(Typeface.MONOSPACE);
        entriesText.setPadding(0, dp(6), 0, 0);
        entriesText.setMaxLines(5);
        turnText = text(14, C_MUTED, false);
        turnText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.ITALIC));
        turnText.setPadding(0, dp(8), 0, 0);
        turnText.setMaxLines(3);
        turnText.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(msgText);
        info.addView(entriesText);
        info.addView(turnText);

        // Kad kebenaran
        promptCard = card();
        GradientDrawable pb = rounded(0xFF2A2110, 20);
        pb.setStroke(dp(2), C_AMBER);
        promptCard.setBackground(pb);
        TextView pTitle = text(14, C_AMBER, true);
        pTitle.setText("CLAUDE PERLUKAN KEBENARAN");
        promptTool = text(26, C_TEXT, true);
        promptTool.setPadding(0, dp(4), 0, dp(6));
        promptHint = text(14, C_TEXT, false);
        promptHint.setTypeface(Typeface.MONOSPACE);
        promptHint.setBackground(rounded(0xFF0B0F14, 10));
        promptHint.setPadding(dp(10), dp(8), dp(10), dp(8));
        promptHint.setMaxLines(8);
        promptHint.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(12), 0, 0);
        TextView deny = bigButton("TOLAK", C_RED);
        TextView approve = bigButton("LULUS", C_GREEN);
        deny.setOnClickListener(v -> decide(false));
        approve.setOnClickListener(v -> decide(true));
        buttons.addView(deny, lp(0, dp(88), 1));
        buttons.addView(approve, lp(0, dp(88), 1));
        promptCard.addView(pTitle);
        promptCard.addView(promptTool);
        promptCard.addView(promptHint);
        promptCard.addView(buttons);
        promptCard.setVisibility(View.GONE);

        convoCard = card();
        GradientDrawable cb = rounded(0xFF161A2E, 18);
        cb.setStroke(dp(1), 0xFF3B82F6);
        convoCard.setBackground(cb);
        heardText = text(14, C_MUTED, false);
        heardText.setMaxLines(2);
        heardText.setEllipsize(TextUtils.TruncateAt.END);
        replyText = text(17, C_TEXT, false);
        replyText.setPadding(0, dp(6), 0, 0);
        replyText.setMaxLines(6);
        replyText.setEllipsize(TextUtils.TruncateAt.END);
        convoCard.addView(heardText);
        convoCard.addView(replyText);
        convoCard.setVisibility(View.GONE);

        // Kad PC devpx (Jarvis Hub)
        pcCard = card();
        GradientDrawable pcBg = rounded(0xFF1A1530, 18);
        pcBg.setStroke(dp(1), 0xFFA855F7);
        pcCard.setBackground(pcBg);
        pcTitle = text(14, C_TEXT, true);
        pcLog = text(13, C_MUTED, false);
        pcLog.setPadding(0, dp(6), 0, 0);
        pcLog.setMaxLines(6);
        pcLog.setEllipsize(TextUtils.TruncateAt.START);
        pcAsk = text(15, C_AMBER, true);
        pcAsk.setPadding(0, dp(8), 0, 0);
        pcButtons = new LinearLayout(this);
        pcButtons.setOrientation(LinearLayout.HORIZONTAL);
        pcButtons.setPadding(0, dp(8), 0, 0);
        TextView pcNo = bigButton("TOLAK", C_RED);
        TextView pcYes = bigButton("LULUS", C_GREEN);
        pcNo.setOnClickListener(v -> PcLink.get(this).decide(null, false));
        pcYes.setOnClickListener(v -> PcLink.get(this).decide(null, true));
        pcButtons.addView(pcNo, lp(0, dp(64), 1));
        pcButtons.addView(pcYes, lp(0, dp(64), 1));
        pcCard.addView(pcTitle);
        pcCard.addView(pcAsk);
        pcCard.addView(pcButtons);
        pcCard.addView(pcLog);
        pcCard.setOnClickListener(v -> showPcLog());
        pcCard.setVisibility(View.GONE);

        footer = text(12, C_MUTED, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(6), 0, 0);

        // Susun ikut orientasi
        content.addView(header);
        content.addView(noticeText);
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape) {
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.addView(faceBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            left.addView(stats);
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            ScrollView sc = new ScrollView(this);
            LinearLayout rightInner = new LinearLayout(this);
            rightInner.setOrientation(LinearLayout.VERTICAL);
            rightInner.addView(promptCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            rightInner.addView(convoCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            rightInner.addView(pcCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            rightInner.addView(info, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            sc.addView(rightInner);
            right.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            right.addView(footer);
            body.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            body.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f));
            content.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            content.addView(faceBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            content.addView(stats);
            content.addView(promptCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            content.addView(convoCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            content.addView(pcCard, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            content.addView(info, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            content.addView(footer);
        }
        setContentView(root);
    }

    private static String compact(long n) {
        if (n >= 1_000_000) return String.format(java.util.Locale.US, "%.1fj", n / 1_000_000.0);
        if (n >= 10_000) return String.format(java.util.Locale.US, "%.0fk", n / 1000.0);
        if (n >= 1000) return String.format(java.util.Locale.US, "%.1fk", n / 1000.0);
        return String.valueOf(n);
    }

    private void setDot(int color) {
        statusDot.setBackground(rounded(color, 6));
    }

    private void refresh() {
        if (content == null) return;
        boolean stale = BuddyState.isStale();

        if (!BuddyState.serviceRunning) {
            setDot(C_GREY);
            statusText.setText("Servis berhenti. Tekan ⚙ → Mula servis.");
        } else if (!BuddyState.error.isEmpty()) {
            setDot(C_RED);
            statusText.setText(BuddyState.error);
        } else if (BuddyState.connected && stale) {
            setDot(C_AMBER);
            statusText.setText("Bersambung, tetapi tiada data lebih 30 s");
        } else if (BuddyState.connected && BuddyState.subscribed) {
            setDot(C_GREEN);
            statusText.setText("Bersambung: " + BuddyState.deviceName
                    + (BuddyState.secure ? "  🔒" : ""));
        } else if (BuddyState.connected) {
            setDot(C_BLUE);
            statusText.setText("Bersambung, menunggu desktop melanggan…");
        } else if (BuddyState.advertising) {
            setDot(C_BLUE);
            statusText.setText("Menunggu app Claude desktop · " + BuddyState.advertisedName);
        } else {
            setDot(C_GREY);
            statusText.setText("Memulakan Bluetooth…");
        }

        String notice = BuddyState.notice;
        noticeText.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
        noticeText.setText(notice);

        Protocol.Snapshot s = BuddyState.snapshot;
        Protocol.Prompt p = BuddyState.prompt;

        FaceView.Mood mood;
        if (vstate == VoiceController.State.LISTEN) mood = FaceView.Mood.LISTEN;
        else if (vstate == VoiceController.State.THINK) mood = FaceView.Mood.THINK;
        else if (vstate == VoiceController.State.SPEAK) mood = FaceView.Mood.TALK;
        else if (p != null && p.id.startsWith("demo-")) mood = FaceView.Mood.ATTENTION;
        else if (System.currentTimeMillis() < BuddyState.happyUntil) mood = FaceView.Mood.HAPPY;
        else if (!BuddyState.connected || stale) mood = FaceView.Mood.OFFLINE;
        else if (p != null) mood = FaceView.Mood.ATTENTION;
        else if (System.currentTimeMillis() < BuddyState.happyUntil) mood = FaceView.Mood.HAPPY;
        else if (s != null && s.running > 0) mood = FaceView.Mood.BUSY;
        else mood = FaceView.Mood.IDLE;
        face.setMood(mood);

        if (s != null) {
            statTotal.setText(String.valueOf(s.total));
            statRunning.setText(String.valueOf(s.running));
            statWaiting.setText(String.valueOf(s.waiting));
            statTokens.setText(compact(s.tokensToday));
            msgText.setText(s.msg.isEmpty() ? (s.running > 0 ? "Sedang bekerja…" : "Sedia") : s.msg);
            StringBuilder e = new StringBuilder();
            for (int i = 0; i < Math.min(5, s.entries.size()); i++) {
                if (i > 0) e.append('\n');
                e.append(s.entries.get(i));
            }
            entriesText.setText(e.toString());
            entriesText.setVisibility(e.length() == 0 ? View.GONE : View.VISIBLE);
        } else {
            statTotal.setText("–");
            statRunning.setText("–");
            statWaiting.setText("–");
            statTokens.setText("–");
            msgText.setText(BuddyState.connected ? "Menunggu data sesi…"
                    : "Buka app Claude desktop → Developer → Open Hardware Buddy… → Connect");
            entriesText.setVisibility(View.GONE);
        }
        String turn = BuddyState.lastTurn;
        turnText.setText(turn.isEmpty() ? "" : "“" + turn.replace('\n', ' ') + "”");
        turnText.setVisibility(turn.isEmpty() ? View.GONE : View.VISIBLE);

        if (p != null) {
            promptCard.setVisibility(View.VISIBLE);
            promptTool.setText(p.tool.isEmpty() ? "Alat" : p.tool);
            promptHint.setText(p.hint.isEmpty() ? "(tiada butiran)" : p.hint);
            promptHint.setVisibility(View.VISIBLE);
            if (!p.id.equals(shownPromptId)) {
                shownPromptId = p.id;
                lastInteraction = System.currentTimeMillis();
                undim();
                voice.announce(p);
            }
        } else {
            promptCard.setVisibility(View.GONE);
            shownPromptId = "";
        }

        boolean showConvo = voice.busy() || System.currentTimeMillis() - convoAt < 30_000;
        convoCard.setVisibility(showConvo && convoAt > 0 ? View.VISIBLE : View.GONE);
        refreshPc();

        String owner = BuddyState.owner;
        footer.setText(voiceHint() + "\nLulus " + BuddyState.approved + "  ·  Tolak " + BuddyState.denied
                + (owner.isEmpty() ? "" : "  ·  " + owner));
    }

    private String voiceHint() {
        String n = VoiceIntents.NAME;
        switch (vstate) {
            case WAKE:
                return "🎙 Sebut \"Hai " + n + "\" atau ketik robot";
            case LOADING:
                return "Menyediakan pendengaran \"Hai " + n + "\"…";
            case LISTEN:
                return "🎙 Saya mendengar…";
            case THINK:
                return "Sedang berfikir…";
            case SPEAK:
                return "🔊 " + n + " bercakap (ketik robot untuk menyampuk)";
            case READY:
                return "Ketik robot atau 🎤 untuk bercakap dengan " + n;
            default:
                return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        ? "Suara tidak aktif" : "Benarkan mikrofon untuk bercakap dengan " + n;
        }
    }

    private void decide(boolean approve) {
        Protocol.Prompt p = BuddyState.prompt;
        if (p == null) return;
        if (p.id.startsWith("demo-")) {
            BuddyState.prompt = null;
            if (approve) BuddyState.happyUntil = System.currentTimeMillis() + 2500;
            Toast.makeText(this, approve ? "Demo: diluluskan" : "Demo: ditolak", Toast.LENGTH_SHORT).show();
            refresh();
            return;
        }
        BuddyService.decideFromUi(this, p.id, approve);
    }

    // ------------------------------------------------------------------ mod meja

    private void applyDeskMode() {
        boolean desk = Prefs.deskMode(this);
        if (desk) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            undim();
        }
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            if (desk) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        }
    }

    private void dim() {
        dimmed = true;
        WindowManager.LayoutParams a = getWindow().getAttributes();
        a.screenBrightness = 0.01f;
        getWindow().setAttributes(a);
        content.setAlpha(0.55f);
        face.setLowPower(true);
        shiftPixels();
    }

    private void undim() {
        if (content == null) return;
        dimmed = false;
        WindowManager.LayoutParams a = getWindow().getAttributes();
        a.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(a);
        content.setAlpha(1f);
        content.setTranslationX(0);
        content.setTranslationY(0);
        face.setLowPower(false);
    }

    /** Anjak kandungan beberapa piksel supaya OLED tidak terbakar. */
    private void shiftPixels() {
        lastShift = System.currentTimeMillis();
        content.setTranslationX(dp(rnd.nextInt(17) - 8));
        content.setTranslationY(dp(rnd.nextInt(17) - 8));
    }

    // ------------------------------------------------------------------ tetapan

    // ------------------------------------------------------------------ sejarah perbualan

    private static boolean histShowActivity = true;

    private void showHistory() {
        java.util.List<History.Entry> list = History.load(this);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        java.text.SimpleDateFormat tf = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault());
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("EEEE, d MMM yyyy", new java.util.Locale("ms", "MY"));
        String lastDay = "";
        for (History.Entry e : list) {
            boolean act = "act".equals(e.kind);
            if (act && !histShowActivity) continue;
            String day = df.format(new java.util.Date(e.ts));
            if (!day.equals(lastDay)) {
                lastDay = day;
                appendSpan(sb, (sb.length() > 0 ? "\n" : "") + "— " + day + " —\n", C_MUTED, true, 0.85f);
            }
            appendSpan(sb, tf.format(new java.util.Date(e.ts)) + "  ", C_MUTED, false, 0.8f);
            switch (e.kind) {
                case "you": appendSpan(sb, "🗣 Anda: ", 0xFF22D3EE, true, 1f); appendSpan(sb, e.text, C_TEXT, false, 1f); break;
                case "jarvis": appendSpan(sb, "🤖 Jarvis: ", C_GREEN, true, 1f); appendSpan(sb, e.text, C_TEXT, false, 1f); break;
                case "ask": appendSpan(sb, "❓ " + e.text, C_AMBER, true, 1f); break;
                case "ok": appendSpan(sb, "✔ " + e.text, C_GREEN, false, 0.95f); break;
                case "no": appendSpan(sb, "✖ " + e.text, C_RED, false, 0.95f); break;
                case "done": appendSpan(sb, "🏁 " + e.text, 0xFFA855F7, false, 0.95f); break;
                default: appendSpan(sb, "• " + e.text, C_MUTED, false, 0.85f);
            }
            sb.append("\n");
        }
        if (sb.length() == 0) sb.append("Belum ada perbualan. Sebut \"Hai Jarvis\" untuk mula.");
        TextView tv = text(15, C_TEXT, false);
        tv.setText(sb);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.15f);
        tv.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        new AlertDialog.Builder(this)
                .setTitle("Sejarah perbualan Jarvis (" + list.size() + ")")
                .setView(sv)
                .setPositiveButton("Tutup", null)
                .setNeutralButton(histShowActivity ? "Sembunyi aktiviti" : "Tunjuk aktiviti", (d, w) -> {
                    histShowActivity = !histShowActivity;
                    showHistory();
                })
                .setNegativeButton("Kosongkan", (d, w) -> new AlertDialog.Builder(this)
                        .setMessage("Padam semua sejarah perbualan dalam telefon ini?")
                        .setPositiveButton("Padam", (d2, w2) -> History.clear(this))
                        .setNegativeButton("Batal", null)
                        .show())
                .show();
    }

    private static void appendSpan(android.text.SpannableStringBuilder sb, String text, int color, boolean bold, float size) {
        int start = sb.length();
        sb.append(text);
        int end = sb.length();
        sb.setSpan(new android.text.style.ForegroundColorSpan(color), start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (size != 1f) sb.setSpan(new android.text.style.RelativeSizeSpan(size), start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // ------------------------------------------------------------------ kapsyen langsung

    private void showCaption(String text, boolean speech) {
        if (liveCaption == null) return;
        liveCaption.removeCallbacks(captionHider);
        liveCaption.setText(text);
        liveCaption.setTextColor(speech ? C_TEXT : C_MUTED);
        liveCaption.setTextSize(speech ? 22 : 17);
        captionIsSpeech = speech;
        liveCaption.setVisibility(View.VISIBLE);
    }

    private void updateCaptionForState(VoiceController.State s) {
        if (liveCaption == null) return;
        if (s == VoiceController.State.LISTEN) {
            // Mula mendengar: tunjuk petunjuk, tetapi kekalkan arahan terakhir jika masih dipaparkan
            if (!captionIsSpeech || liveCaption.getVisibility() != View.VISIBLE) showCaption("🎙 Saya mendengar… sila bercakap", false);
            else liveCaption.removeCallbacks(captionHider);
        } else if (s == VoiceController.State.THINK) {
            if (!captionIsSpeech) showCaption("…", false);
        } else if (!voice.busy()) {
            liveCaption.removeCallbacks(captionHider);
            liveCaption.postDelayed(captionHider, 12_000);
        }
    }

    // ------------------------------------------------------------------ PC devpx

    private void refreshPc() {
        if (!PcLink.paired(this)) {
            pcCard.setVisibility(View.GONE);
            return;
        }
        pcCard.setVisibility(View.VISIBLE);
        String link = !PcLink.reachable ? "menyambung…" : PcLink.hubOnline ? "dalam talian" : "PC luar talian";
        String proj = PcLink.active.isEmpty() ? "tiada projek dibuka" : PcLink.active + (PcLink.busy ? " · sedang bekerja" : " · menunggu");
        pcTitle.setText("🖥  PC devpx — " + link + "\n" + proj);
        boolean ask = PcLink.pendingQid != null;
        pcAsk.setVisibility(ask ? View.VISIBLE : View.GONE);
        pcButtons.setVisibility(ask ? View.VISIBLE : View.GONE);
        if (ask) pcAsk.setText(PcLink.pendingText);
        String log = PcLink.logText();
        String[] lines = log.isEmpty() ? new String[0] : log.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, lines.length - 5); i < lines.length; i++) sb.append(lines[i]).append('\n');
        pcLog.setText(sb.length() == 0 ? "Cuba: \"Hai Jarvis, buka projek SimHarvester\"" : sb.toString().trim());
    }

    private void showPcLog() {
        String log = PcLink.logText();
        new AlertDialog.Builder(this)
                .setTitle("Aktiviti PC devpx")
                .setMessage(log.isEmpty() ? "Belum ada aktiviti." : log)
                .setPositiveButton("Tutup", null)
                .setNeutralButton("Henti kerja Claude", (d, w) -> PcLink.get(this).stopTask())
                .show();
    }

    private void pcMenu() {
        if (!PcLink.paired(this)) {
            pairPc();
            return;
        }
        boolean mode = Prefs.pcMode(this);
        boolean nar = Prefs.pcNarrate(this);
        String[] items = {
                "Perbualan melalui PC (otak Jarvis Hub): " + (mode ? "HIDUP" : "MATI"),
                "Bacakan aktiviti Claude di PC: " + (nar ? "HIDUP" : "MATI"),
                "Lihat aktiviti PC",
                "Kosongkan ingatan perbualan Jarvis (di PC)",
                "Padankan semula (kod baharu)",
                "Putuskan padanan PC",
        };
        new AlertDialog.Builder(this)
                .setTitle("PC devpx (Jarvis Hub)")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: Prefs.setPcMode(this, !mode); break;
                        case 1: Prefs.setPcNarrate(this, !nar); break;
                        case 2: showPcLog(); break;
                        case 3: PcLink.get(this).resetBrain(); break;
                        case 4: pairPc(); break;
                        default:
                            Prefs.setPcToken(this, "");
                            PcLink.get(this).stop();
                            Toast.makeText(this, "Padanan PC diputuskan", Toast.LENGTH_SHORT).show();
                    }
                    refresh();
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void pairPc() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setHint("Kod 6 digit dari PC");
        code.setSingleLine(true);
        EditText relay = new EditText(this);
        relay.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        relay.setSingleLine(true);
        relay.setText(Prefs.pcRelay(this));
        relay.setTextSize(12);
        box.addView(code);
        box.addView(relay);
        new AlertDialog.Builder(this)
                .setTitle("Padankan dengan PC devpx")
                .setMessage("Masukkan kod padanan yang dipaparkan oleh Jarvis Hub di PC (sah 30 minit).")
                .setView(box)
                .setPositiveButton("Padankan", (d, w) -> {
                    String c = code.getText().toString().replaceAll("\\D", "");
                    String r = relay.getText().toString().trim();
                    if (c.length() != 6) {
                        Toast.makeText(this, "Kod mesti 6 digit", Toast.LENGTH_LONG).show();
                        return;
                    }
                    new Thread(() -> {
                        String msg;
                        try {
                            String token = PcLink.pair(r, c);
                            Prefs.setPcRelay(this, r);
                            Prefs.setPcToken(this, token);
                            PcLink.get(this).stop();
                            PcLink.get(this).start();
                            msg = "Dipadankan dengan PC devpx! Cuba: \"Hai Jarvis, senaraikan projek\"";
                        } catch (Exception e) {
                            msg = "Padanan gagal: " + e.getMessage();
                        }
                        final String m = msg;
                        runOnUiThread(() -> {
                            Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                            refresh();
                        });
                    }, "jarvis-pair").start();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showSettings() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (BuddyState.serviceRunning) {
            labels.add("Henti servis");
            actions.add(this::stopBuddy);
            labels.add("Mula semula servis");
            actions.add(this::restartBuddy);
        } else {
            labels.add("Mula servis");
            actions.add(this::ensurePermissionsAndStart);
        }

        labels.add("Tukar nama Bluetooth (mesti bermula \"Claude\")…");
        actions.add(this::renameBluetooth);
        if (!Prefs.originalBtName(this).isEmpty()) {
            labels.add("Pulihkan nama Bluetooth asal: " + Prefs.originalBtName(this));
            actions.add(this::restoreBluetoothName);
        }

        boolean enc = Prefs.requireEncryption(this);
        labels.add("Penyulitan pairing: " + (enc ? "HIDUP" : "MATI"));
        actions.add(() -> {
            Prefs.setRequireEncryption(this, !enc);
            Toast.makeText(this, "Penyulitan " + (!enc ? "dihidupkan" : "dimatikan")
                    + ". Servis dimulakan semula.", Toast.LENGTH_SHORT).show();
            if (BuddyState.serviceRunning) restartBuddy();
        });

        boolean desk = Prefs.deskMode(this);
        labels.add("Mod meja (skrin sentiasa hidup + malap automatik): " + (desk ? "HIDUP" : "MATI"));
        actions.add(() -> {
            Prefs.setDeskMode(this, !desk);
            applyDeskMode();
        });

        boolean wake = Prefs.wakeWord(this);
        labels.add("Kata panggilan \"Hai " + VoiceIntents.NAME + "\": " + (wake ? "HIDUP" : "MATI"));
        actions.add(() -> {
            Prefs.setWakeWord(this, !wake);
            voice.settingsChanged();
            refresh();
        });

        boolean ann = Prefs.announcePrompts(this);
        labels.add(VoiceIntents.NAME + " sebut permintaan kebenaran: " + (ann ? "HIDUP" : "MATI"));
        actions.add(() -> Prefs.setAnnouncePrompts(this, !ann));

        labels.add("📜 Sejarah perbualan");
        actions.add(this::showHistory);

        String pcState = !PcLink.paired(this) ? "belum dipadankan" : PcLink.hubOnline ? "dalam talian" : "dipadankan";
        labels.add("PC devpx (Jarvis Hub): " + pcState + "…");
        actions.add(this::pcMenu);

        String key = Prefs.apiKey(this);
        labels.add("Kunci API Claude: " + (key.isEmpty() ? "belum ditetapkan" : "…" + key.substring(Math.max(0, key.length() - 4))));
        actions.add(this::editApiKey);

        boolean fast = ClaudeClient.MODEL_FAST.equals(Prefs.model(this));
        labels.add("Model perbualan: " + (fast ? "Haiku (pantas)" : "Sonnet (lebih pintar)"));
        actions.add(() -> Prefs.setModel(this, fast ? ClaudeClient.MODEL_SMART : ClaudeClient.MODEL_FAST));

        labels.add("Uji suara " + VoiceIntents.NAME);
        actions.add(() -> voice.testVoice());

        labels.add("Tetapan suara telefon (enjin & bahasa)");
        actions.add(() -> {
            try {
                startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
            } catch (RuntimeException e) {
                Toast.makeText(this, "Buka Tetapan → Pengurusan am → Teks ke pertuturan", Toast.LENGTH_LONG).show();
            }
        });

        labels.add("Bateri tanpa had (elak servis dimatikan)");
        actions.add(this::requestBatteryExemption);

        labels.add("Demo paparan (tanpa desktop)");
        actions.add(this::showDemo);

        labels.add("Log teknikal");
        actions.add(this::showLog);

        new AlertDialog.Builder(this)
                .setTitle("Tetapan " + VoiceIntents.NAME)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void renameBluetooth() {
        BluetoothAdapter a = adapter();
        if (a == null || !hasBt()) {
            Toast.makeText(this, "Bluetooth atau kebenaran tidak tersedia", Toast.LENGTH_LONG).show();
            return;
        }
        String current = a.getName();
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setText(current != null && current.startsWith("Claude") ? current : "Claude-Jarvis");
        input.setSelectAllOnFocus(true);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Nama Bluetooth telefon")
                .setMessage("App Claude desktop hanya menyenaraikan peranti yang namanya bermula dengan "
                        + "\"Claude\". Nama ini juga dilihat oleh peranti Bluetooth lain (cth. kereta).")
                .setView(wrap)
                .setPositiveButton("Tukar", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (!name.startsWith("Claude")) {
                        Toast.makeText(this, "Nama mesti bermula dengan \"Claude\"", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (name.getBytes(StandardCharsets.UTF_8).length > 24) {
                        Toast.makeText(this, "Terlalu panjang (maks. 24 aksara)", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (Prefs.originalBtName(this).isEmpty() && current != null && !current.startsWith("Claude")) {
                        Prefs.setOriginalBtName(this, current);
                    }
                    boolean ok = false;
                    try {
                        ok = a.setName(name);
                    } catch (RuntimeException ignored) {
                    }
                    if (ok) {
                        Toast.makeText(this, "Nama ditukar kepada " + name, Toast.LENGTH_SHORT).show();
                        ui.postDelayed(this::restartBuddy, 1500);
                    } else {
                        Toast.makeText(this, "Gagal. Tukar sendiri: Tetapan → Perihal telefon → Edit nama.",
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void editApiKey() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSingleLine(true);
        input.setHint("sk-ant-…");
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(20), dp(8), dp(20), 0);
        wrap.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("Kunci API Claude")
                .setMessage("Cipta kunci di console.anthropic.com (bil API berasingan daripada langganan Claude). "
                        + "Kunci disimpan dalam telefon ini sahaja dan hanya dihantar ke api.anthropic.com.")
                .setView(wrap)
                .setPositiveButton("Simpan", (d, w) -> {
                    String k = input.getText().toString().trim();
                    if (!k.startsWith("sk-ant-")) {
                        Toast.makeText(this, "Kunci sepatutnya bermula dengan sk-ant-", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Prefs.setApiKey(this, k);
                    Toast.makeText(this, "Kunci disimpan. Cuba: \"Hai " + VoiceIntents.NAME + ", apa khabar?\"",
                            Toast.LENGTH_LONG).show();
                })
                .setNeutralButton("Padam kunci", (d, w) -> {
                    Prefs.setApiKey(this, "");
                    Toast.makeText(this, "Kunci dipadam", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void restoreBluetoothName() {
        BluetoothAdapter a = adapter();
        String orig = Prefs.originalBtName(this);
        if (a == null || orig.isEmpty() || !hasBt()) return;
        boolean ok = false;
        try {
            ok = a.setName(orig);
        } catch (RuntimeException ignored) {
        }
        if (ok) {
            Prefs.setOriginalBtName(this, "");
            Toast.makeText(this, "Nama dipulihkan: " + orig, Toast.LENGTH_SHORT).show();
            if (BuddyState.serviceRunning) ui.postDelayed(this::restartBuddy, 1500);
        } else {
            Toast.makeText(this, "Gagal memulihkan nama", Toast.LENGTH_LONG).show();
        }
    }

    @SuppressLint("BatteryLife")
    private void requestBatteryExemption() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Sudah tanpa had", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    private void showDemo() {
        Protocol.Snapshot s = new Protocol.Snapshot();
        s.total = 3;
        s.running = 1;
        s.waiting = 1;
        s.msg = "approve: Bash";
        s.entries = Arrays.asList("10:42 git push", "10:41 yarn test", "10:39 reading file...");
        s.tokensToday = 31200;
        s.prompt = new Protocol.Prompt("demo-" + System.currentTimeMillis(), "Bash", "rm -rf /tmp/foo");
        BuddyState.snapshot = s;
        BuddyState.prompt = s.prompt;
        BuddyState.lastTurn = "Ini paparan demo. Tekan LULUS atau TOLAK untuk mencuba.";
        refresh();
    }

    private void showLog() {
        TextView t = text(12, C_TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setText(BuddyState.logText());
        t.setTextIsSelectable(true);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this)
                .setTitle("Log teknikal")
                .setView(sv)
                .setPositiveButton("Tutup", null)
                .show();
    }
}
