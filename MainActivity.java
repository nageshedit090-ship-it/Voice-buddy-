package com.voicebuddy.app;

import android.Manifest;
import android.app.Activity;
import ai.picovoice.porcupine.Porcupine;
import ai.picovoice.porcupine.PorcupineManager;
import android.app.SearchManager;
import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.provider.MediaStore;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final String MODEL = "claude-sonnet-5-5";
    private static final String SYSTEM_PROMPT =
        "You are Buddy, a friendly voice assistant on the user's phone. "
        + "Reply in the same language the user spoke: Marathi, Hindi or English. "
        + "Write Marathi and Hindi in Devanagari script. "
        + "Your reply is read aloud, so keep it short (one to three sentences) "
        + "and use plain text only: no markdown, no lists, no emojis.";

    private WebView web;
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SharedPreferences prefs;
    private PorcupineManager porcupine;
    private boolean wakeActive = false;
    private boolean handsFree = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("buddy", MODE_PRIVATE);

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0E3B43"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }

        tts = new TextToSpeech(this, status -> {
            ttsReady = (status == TextToSpeech.SUCCESS);
            if (ttsReady) {
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onDone(String id) { js("onSpeakDone()"); }
                    @Override public void onError(String id) { js("onSpeakDone()"); }
                });
            }
        });
    }

    @Override
    protected void onPause() {
        stopWake();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) js("if (window.onResumed) onResumed()");
    }

    @Override
    protected void onDestroy() {
        stopWake();
        if (porcupine != null) {
            try { porcupine.delete(); } catch (Exception e) { /* ignore */ }
            porcupine = null;
        }
        if (recognizer != null) recognizer.destroy();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        super.onDestroy();
    }

    private void js(final String script) {
        runOnUiThread(() -> web.evaluateJavascript(script, null));
    }

    private static String tag(String lang) {
        if ("hi".equals(lang)) return "hi-IN";
        if ("mr".equals(lang)) return "mr-IN";
        return "en-IN";
    }

    private static Locale locale(String lang) {
        if ("hi".equals(lang)) return new Locale("hi", "IN");
        if ("mr".equals(lang)) return new Locale("mr", "IN");
        return new Locale("en", "IN");
    }

    private boolean assetExists(String name) {
        try {
            getAssets().open(name).close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void startWake() {
        if (!handsFree || wakeActive) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        String key = prefs.getString("pvkey", "");
        if (key.isEmpty()) {
            js("onWakeError(" + JSONObject.quote("Add your Picovoice key in Settings first.") + ")");
            return;
        }
        try {
            if (porcupine == null) {
                PorcupineManager.Builder b = new PorcupineManager.Builder().setAccessKey(key);
                if (assetExists("buddy.ppn")) b.setKeywordPath("buddy.ppn");
                else b.setKeyword(Porcupine.BuiltInKeyword.JARVIS);
                porcupine = b.build(getApplicationContext(), keywordIndex -> runOnUiThread(() -> {
                    if (!wakeActive) return;
                    stopWake();
                    try {
                        new ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 150);
                    } catch (Exception e) { /* no beep */ }
                    js("onWake()");
                }));
            }
            porcupine.start();
            wakeActive = true;
        } catch (Exception e) {
            if (porcupine != null) {
                try { porcupine.delete(); } catch (Exception ex) { /* ignore */ }
                porcupine = null;
            }
            wakeActive = false;
            js("onWakeError(" + JSONObject.quote("Wake word failed: " + e.getMessage()) + ")");
        }
    }

    private void stopWake() {
        if (porcupine != null && wakeActive) {
            try { porcupine.stop(); } catch (Exception e) { /* ignore */ }
        }
        wakeActive = false;
    }

    private static String waNumber(String raw) {
        String d = raw.replaceAll("[^0-9]", "");
        if (d.startsWith("00")) d = d.substring(2);
        else if (d.startsWith("0")) d = d.substring(1);
        if (d.length() == 10) d = "91" + d;
        return d;
    }

    private void playQuery(String q, boolean youtubeOnly) {
        if (!youtubeOnly) {
            try {
                Intent m = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .putExtra(SearchManager.QUERY, q)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(m);
                return;
            } catch (Exception e) {
                // fall back to YouTube below
            }
        }
        try {
            Intent y = new Intent(Intent.ACTION_SEARCH)
                .setPackage("com.google.android.youtube")
                .putExtra("query", q)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(y);
        } catch (Exception e) {
            Intent v = new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
        }
    }

    private static String fail(String err) {
        return "{\"ok\":false,\"err\":\"" + err + "\"}";
    }

    private static String norm(String x) {
        return x.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]", "");
    }

    private String[] findApp(String spoken) {
        String q = norm(spoken);
        if (q.isEmpty()) return null;
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        String bestPkg = null, bestLabel = null;
        int best = 0;
        for (ResolveInfo ri : apps) {
            String label = ri.loadLabel(pm).toString();
            String n = norm(label);
            int score = 0;
            if (n.equals(q)) score = 3;
            else if (n.startsWith(q) || (q.startsWith(n) && n.length() >= 3)) score = 2;
            else if (q.length() >= 3 && n.contains(q)) score = 1;
            if (score > best) {
                best = score;
                bestPkg = ri.activityInfo.packageName;
                bestLabel = label;
            }
        }
        return bestPkg == null ? null : new String[]{bestPkg, bestLabel};
    }

    private String[] findContact(String name) {
        ArrayList<String> tries = new ArrayList<>();
        tries.add(name);
        String[] suffixes = {"\u0932\u093e", "\u0928\u093e", "\u0915\u094b"}; // ला, ना, को
        for (String suf : suffixes) {
            if (name.endsWith(suf) && name.length() > suf.length() + 1) {
                tries.add(name.substring(0, name.length() - suf.length()));
            }
        }
        for (String t : tries) {
            Cursor c = null;
            try {
                c = getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                 ContactsContract.CommonDataKinds.Phone.NUMBER},
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
                    new String[]{"%" + t + "%"}, null);
                if (c != null && c.moveToFirst()) return new String[]{c.getString(0), c.getString(1)};
            } catch (Exception e) {
                // ignore and try next
            } finally {
                if (c != null) c.close();
            }
        }
        return null;
    }

    private boolean torch(boolean on) {
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Boolean flash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash) && facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cm.setTorchMode(id, on);
                    return true;
                }
            }
        } catch (Exception e) {
            // fall through
        }
        return false;
    }

    private class Bridge {

        @JavascriptInterface
        public boolean hasKey() {
            return !prefs.getString("key", "").isEmpty();
        }

        @JavascriptInterface
        public void saveKey(String key) {
            prefs.edit().putString("key", key == null ? "" : key.trim()).apply();
        }

        @JavascriptInterface
        public void startListening(final String lang, final boolean offline) {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
                    js("onListenError(9)");
                    return;
                }
                if (!SpeechRecognizer.isRecognitionAvailable(MainActivity.this)) {
                    js("onListenError(-1)");
                    return;
                }
                if (recognizer == null) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                    recognizer.setRecognitionListener(new Listener());
                }
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag(lang));
                i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline);
                recognizer.startListening(i);
            });
        }

        @JavascriptInterface
        public void stopListening() {
            runOnUiThread(() -> { if (recognizer != null) recognizer.stopListening(); });
        }

        @JavascriptInterface
        public void stopSpeaking() {
            runOnUiThread(() -> { if (tts != null) tts.stop(); });
            js("onSpeakDone()");
        }

        @JavascriptInterface
        public void speak(final String text, final String lang) {
            runOnUiThread(() -> {
                if (!ttsReady) { js("onSpeakDone()"); return; }
                int r = tts.setLanguage(locale(lang));
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    js("onNote(" + JSONObject.quote("This phone has no voice for that language. Install it in Settings > Text-to-speech output.") + ")");
                    tts.setLanguage(locale("hi"));
                }
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "buddy");
            });
        }

        @JavascriptInterface
        public boolean hasWakeKey() {
            return !prefs.getString("pvkey", "").isEmpty();
        }

        @JavascriptInterface
        public void saveWakeKey(String key) {
            prefs.edit().putString("pvkey", key == null ? "" : key.trim()).apply();
            runOnUiThread(() -> {
                stopWake();
                if (porcupine != null) {
                    try { porcupine.delete(); } catch (Exception e) { /* ignore */ }
                    porcupine = null;
                }
            });
        }

        @JavascriptInterface
        public String wakeWord() {
            return assetExists("buddy.ppn") ? "Hey Buddy" : "Jarvis";
        }

        @JavascriptInterface
        public void setHandsFree(final boolean on) {
            runOnUiThread(() -> {
                handsFree = on;
                web.setKeepScreenOn(on);
                if (!on) stopWake();
            });
        }

        @JavascriptInterface
        public void startWake() {
            runOnUiThread(MainActivity.this::startWake);
        }

        @JavascriptInterface
        public void stopWake() {
            runOnUiThread(MainActivity.this::stopWake);
        }

        @JavascriptInterface
        public String act(String json) {
            JSONObject out = new JSONObject();
            try {
                JSONObject a = new JSONObject(json);
                String type = a.getString("type");
                if ("open".equals(type)) {
                    String[] app = findApp(a.getString("name"));
                    if (app == null) return fail("noapp");
                    final Intent launch = getPackageManager().getLaunchIntentForPackage(app[0]);
                    if (launch == null) return fail("noapp");
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> startActivity(launch));
                    out.put("ok", true).put("label", app[1]);
                } else if ("alarm".equals(type)) {
                    final Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("h"))
                        .putExtra(AlarmClock.EXTRA_MINUTES, a.getInt("m"))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "Voice Buddy")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> {
                        try { startActivity(i); } catch (Exception e) { /* no clock app */ }
                    });
                    out.put("ok", true);
                } else if ("call".equals(type)) {
                    String number = a.optString("number", "");
                    String label = number;
                    if (number.isEmpty()) {
                        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                            runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 2));
                            return fail("perm");
                        }
                        String[] c = findContact(a.getString("name"));
                        if (c == null) return fail("nocontact");
                        label = c[0];
                        number = c[1];
                    }
                    final Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> startActivity(i));
                    out.put("ok", true).put("label", label);
                } else if ("wa".equals(type)) {
                    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                        runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 2));
                        return fail("perm");
                    }
                    String[] c = findContact(a.getString("name"));
                    if (c == null) return fail("nocontact");
                    String num = waNumber(c[1]);
                    final Intent i = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://wa.me/" + num + "?text=" + Uri.encode(a.getString("text"))))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    runOnUiThread(() -> startActivity(i));
                    out.put("ok", true).put("label", c[0]);
                } else if ("play".equals(type)) {
                    final String q = a.getString("query");
                    final boolean yt = a.optBoolean("youtube", false);
                    runOnUiThread(() -> playQuery(q, yt));
                    out.put("ok", true).put("label", q);
                } else if ("torch".equals(type)) {
                    if (!torch(a.getBoolean("on"))) return fail("fail");
                    out.put("ok", true);
                } else {
                    return fail("fail");
                }
                return out.toString();
            } catch (Exception e) {
                return fail("fail");
            }
        }

        @JavascriptInterface
        public void ask(final String messagesJson) {
            new Thread(() -> {
                String key = prefs.getString("key", "");
                if (key.isEmpty()) {
                    js("onAskError(" + JSONObject.quote("Add your API key in settings first.") + ")");
                    return;
                }
                HttpURLConnection c = null;
                try {
                    JSONObject body = new JSONObject();
                    body.put("model", MODEL);
                    body.put("max_tokens", 600);
                    body.put("system", SYSTEM_PROMPT);
                    body.put("messages", new JSONArray(messagesJson));

                    c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(60000);
                    c.setDoOutput(true);
                    c.setRequestProperty("content-type", "application/json");
                    c.setRequestProperty("x-api-key", key);
                    c.setRequestProperty("anthropic-version", "2023-06-01");
                    OutputStream os = c.getOutputStream();
                    os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    os.close();

                    int code = c.getResponseCode();
                    InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
                    BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    JSONObject res = new JSONObject(sb.toString());
                    if (code >= 400) {
                        String msg = res.optJSONObject("error") != null
                            ? res.getJSONObject("error").optString("message", "Request failed")
                            : "Request failed";
                        js("onAskError(" + JSONObject.quote(msg) + ")");
                        return;
                    }
                    JSONArray content = res.getJSONArray("content");
                    StringBuilder text = new StringBuilder();
                    for (int i = 0; i < content.length(); i++) {
                        JSONObject b = content.getJSONObject(i);
                        if ("text".equals(b.optString("type"))) text.append(b.getString("text"));
                    }
                    js("onReply(" + JSONObject.quote(text.toString()) + ")");
                } catch (Exception e) {
                    js("onAskError(" + JSONObject.quote("No connection. Check your internet and try again.") + ")");
                } finally {
                    if (c != null) c.disconnect();
                }
            }).start();
        }
    }

    private class Listener implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle params) { js("onState('listening')"); }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float rmsdB) { }
        @Override public void onBufferReceived(byte[] buffer) { }
        @Override public void onEndOfSpeech() { js("onState('thinking')"); }
        @Override public void onError(int error) { js("onListenError(" + error + ")"); }
        @Override public void onEvent(int eventType, Bundle params) { }

        @Override
        public void onPartialResults(Bundle partial) {
            ArrayList<String> r = partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty()) js("onPartial(" + JSONObject.quote(r.get(0)) + ")");
        }

        @Override
        public void onResults(Bundle results) {
            ArrayList<String> r = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty()) js("onHeard(" + JSONObject.quote(r.get(0)) + ")");
            else js("onListenError(7)");
        }
    }
}
