package com.ail.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final int FILE_REQ = 7;
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);

        web.addJavascriptInterface(new Bridge(), "AilNative");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("file".equals(u.getScheme())) return false;
                // لا نحمّل مواقع خارجية داخل الواجهة (الجسر متاح للصفحة المحلية فقط)
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "اختر ملفاً"), FILE_REQ);
                } catch (Exception e) {
                    fileCallback = null;
                    cb.onReceiveValue(null);
                }
                return true;
            }

            @Override
            public boolean onJsAlert(WebView v, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("حسناً", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("نعم", (d, w) -> result.confirm())
                        .setNegativeButton("لا", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }
        });

        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == FILE_REQ) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public void onBackPressed() {
        // يغلق القائمة أو الإعدادات إن كانت مفتوحة، وإلا يخرج من التطبيق
        web.evaluateJavascript(
                "(function(){var s=document.getElementById('settings');"
                        + "if(s&&!s.hidden){s.hidden=true;return 1}"
                        + "if(document.body.classList.contains('open')){document.body.classList.remove('open');return 1}"
                        + "return 0})()",
                v -> { if (!"1".equals(v)) finish(); });
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0 Mobile Safari/537.36 AilApp/1.0";
    private static final int MAX_BYTES = 1500000;

    /** جسر بسيط: طلبات HTTP من الجهاز مباشرة (بدون قيود CORS) + المشاركة. */
    private class Bridge {
        @JavascriptInterface
        public void post(final String id, final String url, final String key, final String body) {
            run(id, "POST", url, key, body);
        }

        @JavascriptInterface
        public void get(final String id, final String url) {
            run(id, "GET", url, null, null);
        }

        @JavascriptInterface
        public void share(final String title, final String text) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, title);
                i.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(i, title));
            });
        }

        private void run(final String id, final String method, final String url,
                         final String key, final String body) {
            new Thread(() -> {
                int status = 0;
                String out;
                try {
                    String cur = url;
                    out = "";
                    for (int hop = 0; hop < 6; hop++) {
                        if (cur == null || !(cur.startsWith("https://") || cur.startsWith("http://"))) {
                            throw new IllegalArgumentException("عنوان غير صالح");
                        }
                        HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
                        c.setRequestMethod(method);
                        c.setInstanceFollowRedirects(false);
                        c.setConnectTimeout(30000);
                        c.setReadTimeout("POST".equals(method) ? 120000 : 30000);
                        c.setRequestProperty("User-Agent", UA);
                        c.setRequestProperty("Accept-Language", "ar,en;q=0.8");
                        if ("POST".equals(method)) {
                            c.setDoOutput(true);
                            c.setRequestProperty("Content-Type", "application/json");
                            if (key != null && !key.isEmpty()) {
                                c.setRequestProperty("Authorization", "Bearer " + key);
                            }
                            try (OutputStream os = c.getOutputStream()) {
                                os.write(body.getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        status = c.getResponseCode();
                        if ("GET".equals(method) && status >= 300 && status < 400) {
                            String loc = c.getHeaderField("Location");
                            c.disconnect();
                            if (loc != null) {
                                cur = new URL(new URL(cur), loc).toString();
                                continue;
                            }
                        }
                        InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                        out = readAll(in, c.getContentType());
                        break;
                    }
                } catch (Exception e) {
                    status = 0;
                    out = String.valueOf(e.getMessage());
                }
                final String js = "window.__ailResult(" + JSONObject.quote(id) + "," + status + ","
                        + JSONObject.quote(out) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }
    }

    private static String readAll(InputStream in, String contentType) throws Exception {
        if (in == null) return "";
        try (InputStream is = in; ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && bo.size() < MAX_BYTES) bo.write(buf, 0, n);
            return decode(bo.toByteArray(), contentType);
        }
    }

    private static String decode(byte[] b, String contentType) {
        String cs = null;
        if (contentType != null) {
            Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
            if (m.find()) cs = m.group(1);
        }
        if (cs == null) {
            String head = new String(b, 0, Math.min(b.length, 2000), StandardCharsets.ISO_8859_1);
            Matcher m = Pattern.compile("charset=[\"']?([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(head);
            if (m.find()) cs = m.group(1);
        }
        try {
            return new String(b, cs != null ? Charset.forName(cs) : StandardCharsets.UTF_8);
        } catch (Exception e) {
            return new String(b, StandardCharsets.UTF_8);
        }
    }
}
