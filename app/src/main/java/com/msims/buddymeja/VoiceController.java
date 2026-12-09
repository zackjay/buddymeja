package com.msims.buddymeja;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Suara Jarvis: kata panggilan "Hai Jarvis" (Vosk, luar talian, dalam telefon),
 * pengecaman ucapan Bahasa Melayu (SpeechRecognizer), jawapan Claude API, dan
 * suara robot (TextToSpeech). Semua kaedah awam dipanggil pada thread utama.
 *
 * Mendengar hanya semasa paparan Jarvis terbuka (resume → pause).
 */
public final class VoiceController implements PcLink.Listener {

    public enum State { OFF, LOADING, READY, WAKE, LISTEN, THINK, SPEAK }

    public interface Ui {
        void onVoiceState(State s);

        void onHeard(String text, boolean partial);

        void onReply(String text);

        void onVoiceDecision(boolean approve);

        void onVoiceNotice(String text);
    }

    private static final int MAX_FOLLOW_UPS = 8;
    private static final int MAX_HISTORY = 16;
    private static final long HISTORY_TTL_MS = 10 * 60_000L;
    private static final String GOOGLE_APP = "com.google.android.googlequicksearchbox";
    private static final String GOOGLE_TTS = "com.google.android.tts";

    private final Activity act;
    private final Ui ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();

    // Kata panggilan (Vosk)
    private Model model;
    private boolean modelLoading;
    private Recognizer wakeRecognizer;
    private SpeechService wakeService;
    private int wakeRetries;

    // Pengecaman ucapan
    private SpeechRecognizer stt;
    private boolean useDefaultLang;
    private int busyRetries;

    // Suara
    private TextToSpeech tts;
    private boolean ttsReady;
    private int utterance;
    private String currentUtterance = "";

    private State state = State.OFF;
    private boolean resumed;
    private boolean followAfterSpeak;
    private int followUps;
    private int requestSeq;
    private final List<JSONObject> history = new ArrayList<>();
    private long lastTurnAt;

    // Mod PC (Jarvis Hub)
    private final ArrayDeque<String> speechQueue = new ArrayDeque<>();
    private boolean heardPartial;
    private final Runnable pcTimeout = () -> {
        if (state == State.THINK) say("PC masih berfikir. Saya beritahu bila ada jawapan.", false);
    };

    public VoiceController(Activity act, Ui ui) {
        this.act = act;
        this.ui = ui;
    }

    public State state() {
        return state;
    }

    /** Sedang dalam perbualan (mendengar / berfikir / bercakap). */
    public boolean busy() {
        return state == State.LISTEN || state == State.THINK || state == State.SPEAK;
    }

    private void setState(State s) {
        if (state != s) {
            state = s;
            ui.onVoiceState(s);
        }
    }

    private boolean hasMic() {
        return act.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------------------------------ kitaran hayat

    public void resume() {
        resumed = true;
        PcLink.get(act).addListener(this);
        initTts();
        if (!hasMic()) {
            setState(State.OFF);
            return;
        }
        if (!busy()) idle();
    }

    public void pause() {
        resumed = false;
        PcLink.get(act).removeListener(this);
        speechQueue.clear();
        main.removeCallbacksAndMessages(null);
        stopWake();
        if (stt != null) stt.cancel();
        if (tts != null) tts.stop();
        requestSeq++; // abaikan jawapan API yang tiba selepas ini
        followUps = 0;
        setState(State.OFF);
    }

    public void destroy() {
        pause();
        if (stt != null) {
            stt.destroy();
            stt = null;
        }
        if (tts != null) {
            tts.shutdown();
            tts = null;
            ttsReady = false;
        }
        if (model != null) {
            try {
                model.close();
            } catch (RuntimeException ignored) {
            }
            model = null;
        }
        net.shutdownNow();
    }

    /** Dipanggil selepas tetapan suara diubah. */
    public void settingsChanged() {
        if (!busy() && resumed) {
            stopWake();
            idle();
        }
    }

    /** Keadaan rehat: dengar "Hai Jarvis" jika dihidupkan, atau tunggu ketikan. */
    private void idle() {
        followUps = 0;
        busyRetries = 0;
        if (!resumed || !hasMic()) {
            setState(State.OFF);
            return;
        }
        if (!Prefs.wakeWord(act)) {
            stopWake();
            setState(State.READY);
            return;
        }
        if (model == null) {
            loadModel();
            return;
        }
        setState(State.READY);
        wakeRetries = 0;
        main.removeCallbacks(startWakeTask);
        main.postDelayed(startWakeTask, 600); // beri masa mic dilepaskan oleh pengecam lain
    }

    // ------------------------------------------------------------------ "Hai Jarvis"

    private void loadModel() {
        if (modelLoading) return;
        modelLoading = true;
        setState(State.LOADING);
        StorageService.unpack(act, "model-en-us", "model",
                m -> main.post(() -> {
                    modelLoading = false;
                    model = m;
                    if (resumed && !busy()) idle();
                }),
                e -> main.post(() -> {
                    modelLoading = false;
                    ui.onVoiceNotice("Model \"Hai " + VoiceIntents.NAME + "\" gagal dimuat.");
                    setState(State.READY);
                }));
    }

    private final Runnable startWakeTask = this::startWake;

    private void startWake() {
        if (!resumed || busy() || model == null || !Prefs.wakeWord(act)) return;
        stopWake();
        try {
            wakeRecognizer = new Recognizer(model, 16000.0f, VoiceIntents.WAKE_GRAMMAR);
            wakeService = new SpeechService(wakeRecognizer, 16000.0f);
            wakeService.startListening(wakeListener);
            setState(State.WAKE);
        } catch (IOException | RuntimeException e) {
            stopWake();
            if (wakeRetries++ < 3) {
                main.postDelayed(startWakeTask, 1500L * wakeRetries);
            } else {
                ui.onVoiceNotice("Mic tidak dapat dibuka untuk \"Hai " + VoiceIntents.NAME + "\". Ketik robot untuk bercakap.");
                setState(State.READY);
            }
        }
    }

    private void stopWake() {
        main.removeCallbacks(startWakeTask);
        if (wakeService != null) {
            try {
                wakeService.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                wakeService.shutdown();
            } catch (RuntimeException ignored) {
            }
            wakeService = null;
        }
        if (wakeRecognizer != null) {
            try {
                wakeRecognizer.close();
            } catch (RuntimeException ignored) {
            }
            wakeRecognizer = null;
        }
    }

    private final org.vosk.android.RecognitionListener wakeListener = new org.vosk.android.RecognitionListener() {
        @Override
        public void onPartialResult(String hypothesis) {
            check(hypothesis);
        }

        @Override
        public void onResult(String hypothesis) {
            check(hypothesis);
        }

        @Override
        public void onFinalResult(String hypothesis) {
            check(hypothesis);
        }

        @Override
        public void onError(Exception exception) {
            main.post(() -> {
                if (state == State.WAKE) {
                    stopWake();
                    setState(State.READY);
                    main.postDelayed(startWakeTask, 2000);
                }
            });
        }

        @Override
        public void onTimeout() {
            main.post(() -> {
                if (state == State.WAKE) startWake();
            });
        }

        private void check(String h) {
            if (h != null && VoiceIntents.isWake(h)) {
                main.post(() -> {
                    if (state == State.WAKE) onWake();
                });
            }
        }
    };

    private void onWake() {
        stopWake();
        followUps = 0;
        beep();
        listenSoon(250);
    }

    /** Butang mic / ketik robot: terus mendengar tanpa kata panggilan. */
    public void talkNow() {
        if (!hasMic()) {
            ui.onVoiceNotice("Benarkan mikrofon untuk bercakap dengan " + VoiceIntents.NAME + ".");
            return;
        }
        if (tts != null) tts.stop();
        if (stt != null) stt.cancel();
        requestSeq++;
        stopWake();
        followUps = 0;
        beep();
        listenSoon(250);
    }

    /** Umumkan permintaan kebenaran baharu, kemudian dengar "lulus"/"tolak". */
    public void announce(Protocol.Prompt p) {
        if (!resumed || p == null || !Prefs.announcePrompts(act) || busy()) return;
        stopWake();
        followUps = 0;
        String tool = p.tool.isEmpty() ? "satu alat" : p.tool;
        say("Claude minta kebenaran untuk " + tool + ". Lulus atau tolak?", true);
    }

    private void beep() {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 60);
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150);
            main.postDelayed(tg::release, 400);
        } catch (RuntimeException ignored) {
        }
    }

    // ------------------------------------------------------------------ mendengar

    private void listenSoon(long delayMs) {
        heardPartial = false;
        setState(State.LISTEN);
        main.postDelayed(this::startListening, delayMs);
    }

    private ComponentName googleRecognizer() {
        List<ResolveInfo> list = act.getPackageManager()
                .queryIntentServices(new Intent(RecognitionService.SERVICE_INTERFACE), 0);
        for (ResolveInfo ri : list) {
            if (ri.serviceInfo != null && GOOGLE_APP.equals(ri.serviceInfo.packageName)) {
                return new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name);
            }
        }
        return null;
    }

    private void startListening() {
        if (!resumed || state != State.LISTEN) return;
        if (stt == null) {
            if (!SpeechRecognizer.isRecognitionAvailable(act)) {
                say("Pengecaman suara tidak tersedia di telefon ini.", false);
                return;
            }
            ComponentName g = googleRecognizer();
            stt = g != null ? SpeechRecognizer.createSpeechRecognizer(act, g)
                    : SpeechRecognizer.createSpeechRecognizer(act);
            stt.setRecognitionListener(sttListener);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        if (!useDefaultLang) {
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ms-MY");
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ms-MY");
        }
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.getPackageName());
        try {
            stt.startListening(i);
        } catch (RuntimeException e) {
            say("Maaf, mikrofon sedang digunakan.", false);
        }
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (r == null || r.isEmpty() || r.get(0) == null) ? "" : r.get(0).trim();
    }

    private final android.speech.RecognitionListener sttListener = new android.speech.RecognitionListener() {
        @Override
        public void onReadyForSpeech(Bundle params) {
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            String t = first(partialResults);
            if (!t.isEmpty() && state == State.LISTEN) {
                heardPartial = true;
                ui.onHeard(t, true);
            }
        }

        @Override
        public void onResults(Bundle results) {
            if (state != State.LISTEN) return;
            String t = first(results);
            if (t.isEmpty()) endConversation();
            else handleUtterance(t);
        }

        @Override
        public void onError(int error) {
            if (state != State.LISTEN) return;
            sttError(error);
        }
    };

    private void sttError(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                endConversation(); // senyap = tamat perbualan
                break;
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                if (!useDefaultLang) {
                    useDefaultLang = true;
                    ui.onVoiceNotice("Bahasa Melayu tiada dalam enjin pengecaman; guna bahasa lalai telefon.");
                    main.postDelayed(this::startListening, 200);
                } else {
                    say("Maaf, pengecaman suara tidak tersedia.", false);
                }
                break;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                if (busyRetries++ < 3) {
                    stt.cancel();
                    main.postDelayed(this::startListening, 500);
                } else {
                    say("Pengecam suara sedang sibuk. Cuba lagi.", false);
                }
                break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                say("Saya perlukan kebenaran mikrofon.", false);
                break;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
                say("Tiada sambungan internet untuk mengecam suara.", false);
                break;
            default:
                endConversation();
        }
    }

    private void endConversation() {
        if (stt != null) stt.cancel();
        followUps = 0;
        idle();
    }

    // ------------------------------------------------------------------ memahami

    private void handleUtterance(String text) {
        ui.onHeard(text, false);
        busyRetries = 0;
        Protocol.Prompt p = BuddyState.prompt;
        boolean pcAsk = PcLink.pendingQid != null;
        switch (VoiceIntents.classify(text, p != null || pcAsk)) {
            case APPROVE:
                if (pcAsk) PcLink.get(act).decide(null, true);
                else ui.onVoiceDecision(true);
                say("Baik, diluluskan.", !speechQueue.isEmpty());
                return;
            case DENY:
                if (pcAsk) PcLink.get(act).decide(null, false);
                else ui.onVoiceDecision(false);
                say("Baik, ditolak.", false);
                return;
            case STOP:
                endConversation();
                return;
            case END:
                say("Sama-sama! Panggil saya bila perlu.", false);
                return;
            case STATUS:
                if (pcMode()) {
                    sendToPc(text);
                    return;
                }
                say(VoiceIntents.statusSentence(BuddyState.snapshot, BuddyState.prompt,
                        BuddyState.connected && !BuddyState.isStale()), true);
                return;
            default:
                if (VoiceIntents.stripWake(VoiceIntents.normalize(text)).isEmpty()) {
                    say("Ya?", true); // hanya "Hai Jarvis"
                    return;
                }
                if (pcMode()) sendToPc(text);
                else askClaude(text);
        }
    }

    // ------------------------------------------------------------------ mod PC

    private boolean pcMode() {
        return Prefs.pcMode(act) && PcLink.paired(act);
    }

    private void sendToPc(String text) {
        if (!PcLink.hubOnline && PcLink.reachable) {
            if (!Prefs.apiKey(act).isEmpty()) {
                ui.onVoiceNotice("PC devpx luar talian — jawapan terus daripada Claude.");
                askClaude(text);
            } else {
                say("PC devpx tidak dalam talian sekarang. Pastikan PC hidup dan Jarvis Hub berjalan.", false);
            }
            return;
        }
        PcLink.get(act).say(text);
        setState(State.THINK);
        main.removeCallbacks(pcTimeout);
        main.postDelayed(pcTimeout, 60_000);
    }

    /** Acara daripada Jarvis Hub. */
    @Override
    public void onPcEvent(JSONObject m) {
        if (!resumed) return;
        String t = m.optString("t", "");
        switch (t) {
            case "reply":
                speakFromPc(m.optString("text", ""), true);
                break;
            case "ask":
                if (Prefs.announcePrompts(act)) speakFromPc(m.optString("text", ""), true);
                break;
            case "activity":
                if (m.optBoolean("speak", false) && Prefs.pcNarrate(act) && !busy()) speakFromPc(m.optString("text", ""), false);
                break;
            case "brain_idle":
                if (state == State.THINK) {
                    main.removeCallbacks(pcTimeout);
                    endConversation();
                }
                break;
            default:
                break;
        }
    }

    private void speakFromPc(String text, boolean followUp) {
        if (text == null || text.trim().isEmpty()) return;
        switch (state) {
            case SPEAK:
                speechQueue.addLast(text);
                if (followUp) followAfterSpeak = true;
                break;
            case LISTEN:
                if (heardPartial) {
                    speechQueue.addLast(text); // Zack sedang bercakap — sebut selepas ini
                } else {
                    if (stt != null) stt.cancel();
                    say(text, followUp);
                }
                break;
            case THINK:
                main.removeCallbacks(pcTimeout);
                say(text, followUp);
                break;
            default:
                stopWake();
                followUps = 0;
                say(text, followUp);
        }
    }

    private void askClaude(String text) {
        String key = Prefs.apiKey(act);
        if (key.isEmpty()) {
            say("Saya belum ada kunci API Claude. Masukkan kunci dalam tetapan, ikon gear di atas.", false);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastTurnAt > HISTORY_TTL_MS) history.clear();
        history.add(ClaudeClient.message("user", text));
        while (history.size() > MAX_HISTORY) history.remove(0);
        while (!history.isEmpty() && !"user".equals(history.get(0).optString("role", ""))) history.remove(0);

        JSONArray msgs = new JSONArray();
        for (JSONObject m : history) msgs.put(m);
        boolean live = BuddyState.connected && !BuddyState.isStale();
        String ctx = ClaudeClient.statusContext(BuddyState.snapshot, BuddyState.prompt, live, BuddyState.lastTurn);
        String body = ClaudeClient.buildBody(Prefs.model(act),
                ClaudeClient.systemPrompt(BuddyState.owner, ctx), msgs, 400);

        final int seq = ++requestSeq;
        setState(State.THINK);
        try {
            net.execute(() -> {
                ClaudeClient.Result r = ClaudeClient.send(key, body);
                main.post(() -> {
                    if (seq != requestSeq || state != State.THINK) return;
                    lastTurnAt = System.currentTimeMillis();
                    if (r.ok()) {
                        history.add(ClaudeClient.message("assistant", r.text));
                        say(r.text, true);
                    } else {
                        if (!history.isEmpty()) history.remove(history.size() - 1);
                        say(r.error, false);
                    }
                });
            });
        } catch (RuntimeException e) {
            say("Maaf, saya tidak dapat menghubungi Claude.", false);
        }
    }

    // ------------------------------------------------------------------ bercakap

    private void initTts() {
        if (tts != null) return;
        TextToSpeech.OnInitListener onInit = status -> {
            if (status != TextToSpeech.SUCCESS || tts == null) {
                ui.onVoiceNotice("Enjin suara (TTS) tidak tersedia.");
                return;
            }
            int r = tts.setLanguage(Locale.forLanguageTag("ms-MY"));
            if (r < 0) r = tts.setLanguage(Locale.forLanguageTag("id-ID"));
            if (r < 0) {
                tts.setLanguage(Locale.getDefault());
                ui.onVoiceNotice("Suara Bahasa Melayu tiada. Pasang di Tetapan → Teks ke pertuturan (enjin Google).");
            }
            tts.setPitch(1.3f);      // suara robot kecil
            tts.setSpeechRate(1.05f);
            tts.setOnUtteranceProgressListener(progress);
            ttsReady = true;
        };
        boolean googleTts;
        try {
            act.getPackageManager().getPackageInfo(GOOGLE_TTS, 0);
            googleTts = true;
        } catch (PackageManager.NameNotFoundException e) {
            googleTts = false;
        }
        tts = googleTts ? new TextToSpeech(act.getApplicationContext(), onInit, GOOGLE_TTS)
                : new TextToSpeech(act.getApplicationContext(), onInit);
    }

    private final UtteranceProgressListener progress = new UtteranceProgressListener() {
        @Override
        public void onStart(String utteranceId) {
        }

        @Override
        public void onDone(String utteranceId) {
            main.post(() -> {
                if (utteranceId.equals(currentUtterance) && state == State.SPEAK) afterSpeak();
            });
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onError(String utteranceId) {
            onDone(utteranceId);
        }
    };

    /** Papar dan sebut jawapan; jika followUp, terus mendengar balasan. */
    public void say(String text, boolean followUp) {
        ui.onReply(text);
        followAfterSpeak = followUp;
        setState(State.SPEAK);
        String clean = VoiceIntents.forSpeech(text);
        if (tts == null || !ttsReady || clean.isEmpty()) {
            main.postDelayed(this::afterSpeak, 1500);
            return;
        }
        currentUtterance = "jarvis-" + (++utterance);
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, currentUtterance);
    }

    private void afterSpeak() {
        if (state != State.SPEAK) return;
        if (!speechQueue.isEmpty() && resumed) {
            say(speechQueue.pollFirst(), followAfterSpeak);
            return;
        }
        if (followAfterSpeak && followUps < MAX_FOLLOW_UPS && resumed && hasMic()) {
            followUps++;
            listenSoon(300);
        } else {
            endConversation();
        }
    }

    /** Sebut ayat ujian (dari tetapan). */
    public void testVoice() {
        if (busy()) return;
        stopWake();
        say("Hai! Saya " + VoiceIntents.NAME + ". Sebut Hai " + VoiceIntents.NAME + " bila perlukan saya.", false);
    }
}
