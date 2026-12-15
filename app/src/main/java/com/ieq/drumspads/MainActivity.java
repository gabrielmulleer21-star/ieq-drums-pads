package com.ieq.drumspads;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int BACKUP_SAVE_REQUEST = 1002;
    private static final String ASSET_BASE = "https://appassets.androidplatform.net/assets/";
    private ValueCallback<Uri[]> filePathCallback;
    private String pendingBackupJson = null;

    public class AndroidMediaBridge {
        @JavascriptInterface
        public String getMediaCatalog() {
            JSONObject result = new JSONObject();
            try {
                result.put("drums", scanCategory("www/MIDIA/DRUMS"));
                result.put("pads", scanCategory("www/MIDIA/PADS"));
            } catch (Exception ignored) {}
            return result.toString();
        }

        @JavascriptInterface
        public void saveBackupFile(String filename, String jsonContent) {
            pendingBackupJson = jsonContent;
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, filename);
            startActivityForResult(intent, BACKUP_SAVE_REQUEST);
        }

        private JSONArray scanCategory(String basePath) {
            JSONArray foldersArr = new JSONArray();
            try {
                AssetManager am = getAssets();
                String[] subfolders = am.list(basePath);
                if (subfolders == null) return foldersArr;
                for (String folder : subfolders) {
                    String[] files = am.list(basePath + "/" + folder);
                    if (files == null) continue;
                    JSONArray audioFiles = new JSONArray();
                    for (String f : files) {
                        String lower = f.toLowerCase();
                        if (lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".m4a") || lower.endsWith(".aac")) {
                            audioFiles.put(f);
                        }
                    }
                    if (audioFiles.length() > 0) {
                        JSONObject obj = new JSONObject();
                        obj.put("folder", folder);
                        obj.put("files", audioFiles);
                        foldersArr.put(obj);
                    }
                }
            } catch (Exception ignored) {}
            return foldersArr;
        }
    }

    private String guessMime(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".m4a") || lower.endsWith(".aac")) return "audio/mp4";
        if (lower.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        WebView webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.addJavascriptInterface(new AndroidMediaBridge(), "AndroidMedia");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ASSET_BASE)) {
                    String assetPath = Uri.decode(url.substring(ASSET_BASE.length()));
                    int q = assetPath.indexOf('?');
                    if (q != -1) assetPath = assetPath.substring(0, q);
                    try {
                        InputStream is = getAssets().open(assetPath);
                        return new WebResourceResponse(guessMime(assetPath), "UTF-8", is);
                    } catch (Exception ignored) {}
                }
                return super.shouldInterceptRequest(view, request);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(Intent.createChooser(intent, "Selecionar Arquivos"), FILE_CHOOSER_REQUEST);
                return true;
            }
        });

        webView.loadUrl(ASSET_BASE + "www/index.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER_REQUEST && filePathCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        } else if (requestCode == BACKUP_SAVE_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingBackupJson != null) {
                try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                    if (os != null) {
                        os.write(pendingBackupJson.getBytes(StandardCharsets.UTF_8));
                    }
                } catch (Exception ignored) {}
            }
            pendingBackupJson = null;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        );
    }
}
