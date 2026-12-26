package ua.dub.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.WindowManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    static class Line {
        double start;
        String text;
        Line(double s, String t) { start = s; text = t; }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private EditText input;
    private TextView status, subtitle;
    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady, paused, visible = true;
    private volatile int job = 0;
    private List<Line> lines = new ArrayList<>();
    private int next = 0;
    private double lastTime = 0;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        input = new EditText(this);
        input.setHint("Вставте посилання на YouTube");
        input.setSingleLine(true);
        Button go = new Button(this);
        go.setText("Озвучити українською");
        status = new TextView(this);
        subtitle = new TextView(this);
        subtitle.setTextSize(18);
        subtitle.setPadding(20, 20, 20, 20);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient());

        root.addView(input);
        root.addView(go);
        root.addView(status);
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(subtitle);
        setContentView(root);

        tts = new TextToSpeech(this, code -> {
            if (code == TextToSpeech.SUCCESS) {
                ttsReady = tts.setLanguage(new Locale("uk", "UA")) >= TextToSpeech.LANG_AVAILABLE;
                tts.setSpeechRate(1.15f);
            }
            if (!ttsReady) say("Немає українського голосу. Налаштування Android → Синтез мовлення → завантажте українську.");
        });

        go.setOnClickListener(v -> start(input.getText().toString()));
        ui.post(tick);
        handleShare(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShare(intent);
    }

    private void handleShare(Intent intent) {
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (Intent.ACTION_SEND.equals(intent.getAction()) && text != null) {
            input.setText(text);
            start(text);
        }
    }

    private void say(String message) {
        ui.post(() -> status.setText(message));
    }

    private void start(String link) {
        Matcher m = Pattern.compile("(?:youtu\\.be/|[?&]v=|/shorts/|/live/)([A-Za-z0-9_-]{11})").matcher(link);
        if (!m.find()) {
            say("Не бачу посилання на відео YouTube");
            return;
        }
        String id = m.group(1);
        int myJob = ++job;
        lines = new ArrayList<>();
        next = 0;
        tts.stop();
        web.loadUrl("about:blank");
        subtitle.setText("");
        say("Отримую субтитри...");
        new Thread(() -> prepare(id, myJob)).start();
    }

    private void prepare(String id, int myJob) {
        try {
            JSONObject client = new JSONObject().put("clientName", "ANDROID").put("clientVersion", "20.10.38");
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("videoId", id);
            JSONObject player = new JSONObject(http("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString()));
            JSONObject captions = player.optJSONObject("captions");
            if (captions == null) throw new Exception("YouTube не віддав субтитри для цього відео");
            JSONArray tracks = captions.getJSONObject("playerCaptionsTracklistRenderer").getJSONArray("captionTracks");

            JSONObject track = tracks.getJSONObject(0);
            int best = -1;
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.getJSONObject(i);
                if (!t.optString("languageCode").startsWith("en")) continue;
                int score = "asr".equals(t.optString("kind")) ? 0 : 1;
                if (score > best) {
                    best = score;
                    track = t;
                }
            }
            String code = track.getString("languageCode").split("-")[0];
            String source = TranslateLanguage.fromLanguageTag(code);
            if (source == null) throw new Exception("Мова субтитрів не підтримується: " + code);

            String xml = http(track.getString("baseUrl").replace("&fmt=srv3", ""), null);
            List<Line> sentences = parse(xml);
            if (sentences.isEmpty()) throw new Exception("Субтитри порожні");

            if (!source.equals(TranslateLanguage.UKRAINIAN)) {
                Translator translator = Translation.getClient(new TranslatorOptions.Builder()
                        .setSourceLanguage(source)
                        .setTargetLanguage(TranslateLanguage.UKRAINIAN)
                        .build());
                try {
                    say("Завантажую модель перекладу (лише перший раз)...");
                    Tasks.await(translator.downloadModelIfNeeded());
                    for (int i = 0; i < sentences.size(); i++) {
                        if (myJob != job) return;
                        Line line = sentences.get(i);
                        String clean = Cleaner.clean(line.text, code.equals("en"));
                        line.text = clean.isEmpty() ? ""
                                : Cleaner.clean(Tasks.await(translator.translate(clean)), false);
                        if (i % 10 == 0) say("Перекладаю: " + i + " з " + sentences.size());
                    }
                } finally {
                    translator.close();
                }
            }
            sentences.removeIf(line -> line.text.isEmpty());
            ui.post(() -> {
                if (myJob != job) return;
                lines = sentences;
                next = 0;
                lastTime = 0;
                paused = false;
                status.setText("Готово. Якщо відео не стартувало, натисніть ▶");
                web.loadUrl("https://m.youtube.com/watch?v=" + id);
            });
        } catch (Exception e) {
            if (myJob == job) say("Помилка: " + e.getMessage());
        }
    }

    /** Склеює короткі рядки субтитрів у речення, щоб переклад був зрозумілішим. */
    private List<Line> parse(String xml) {
        List<Line> result = new ArrayList<>();
        Matcher m = Pattern.compile("<text start=\"([0-9.]+)\"[^>]*>(.*?)</text>", Pattern.DOTALL).matcher(xml);
        StringBuilder sentence = new StringBuilder();
        double start = 0;
        while (m.find()) {
            double time = Double.parseDouble(m.group(1));
            String text = unescape(unescape(m.group(2))).replaceAll("<[^>]+>", "").replace('\n', ' ').trim();
            if (text.isEmpty()) continue;
            if (sentence.length() == 0) start = time;
            sentence.append(text).append(' ');
            if (text.matches(".*[.?!]$") || sentence.length() > 180) {
                result.add(new Line(start, sentence.toString().trim()));
                sentence.setLength(0);
            }
        }
        if (sentence.length() > 0) result.add(new Line(start, sentence.toString().trim()));
        return result;
    }

    private String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&");
    }

    private String http(String address, String json) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept-Language", "en-US");
        if (json != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) {
                out.write(json.getBytes("UTF-8"));
            }
        }
        if (c.getResponseCode() != 200) throw new Exception("YouTube відповів кодом " + c.getResponseCode());
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
            return buffer.toString("UTF-8");
        }
    }

    /** Кожні 300 мс дивиться, де зараз відео, і озвучує потрібне речення. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (visible && !lines.isEmpty()) {
                int myJob = job;
                web.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');"
                        + "if(!v||document.querySelector('.ad-showing'))return -1;"
                        + "v.muted=true;return v.currentTime;})()",
                        value -> {
                            if (myJob == job && visible) onTime(value);
                        });
            }
            ui.postDelayed(this, 300);
        }
    };

    private void onTime(String value) {
        double time;
        try {
            time = Double.parseDouble(value);
        } catch (Exception e) {
            return;
        }
        if (time < 0 || !ttsReady) return;

        // Перемотали відео: шукаємо нове місце
        if (time < lastTime - 2 || time > lastTime + 5) {
            tts.stop();
            next = 0;
            while (next < lines.size() && lines.get(next).start < time) next++;
        }
        lastTime = time;

        boolean due = next < lines.size() && lines.get(next).start <= time;
        if (tts.isSpeaking()) {
            // Український голос не встигає: ставимо відео на паузу
            if (due && !paused) {
                video("pause");
                paused = true;
            }
            return;
        }
        if (due) {
            String text = lines.get(next).text;
            subtitle.setText(text);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "line" + next);
            next++;
        }
        if (paused) {
            video("play");
            paused = false;
        }
    }

    private void video(String action) {
        web.evaluateJavascript("var v=document.querySelector('video'); if(v) v." + action + "();", null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
        tts.stop();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        web.onResume();
    }

    @Override
    protected void onDestroy() {
        job++;
        ui.removeCallbacks(tick);
        tts.shutdown();
        web.destroy();
        super.onDestroy();
    }
}
