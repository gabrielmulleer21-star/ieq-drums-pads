package com.ieq.drumspads;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int BACKUP_SAVE_REQUEST = 1002;
    private static final String ASSET_BASE = "https://appassets.androidplatform.net/assets/";
    private static final String REPO_RAW = "https://raw.githubusercontent.com/gabrielmulleer21-star/ieq-drums-pads/main/";
    private static final String OTA_URL = REPO_RAW + "app/src/main/assets/www/index.html";
    private static final String TREE_API = "https://api.github.com/repos/gabrielmulleer21-star/ieq-drums-pads/git/trees/main?recursive=1";

    private ValueCallback<Uri[]> filePathCallback;
    private String pendingBackupJson = null;
    private WebView webView;

    public class AndroidMediaBridge {
        @JavascriptInterface
        public String getMediaCatalog() {
            JSONObject result = new JSONObject();
            try {
                result.put("drums", scanCategory("DRUMS"));
                result.put("pads", scanCategory("PADS"));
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

        @JavascriptInterface
        public void checkOtaUpdate() {
            runOtaCheck(true);
        }

        private boolean isAudioFile(String name) {
            String lower = name.toLowerCase();
            return lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".m4a") || lower.endsWith(".aac");
        }

        private JSONArray scanCategory(String category) {
            Map<String, Set<String>> merged = new LinkedHashMap<>();

            // 1. Scan built-in APK assets
            try {
                AssetManager am = getAssets();
                String basePath = "www/MIDIA/" + category;
                String[] subfolders = am.list(basePath);
                if (subfolders != null) {
                    for (String folder : subfolders) {
                        String[] files = am.list(basePath + "/" + folder);
                        if (files == null) continue;
                        for (String f : files) {
                            if (isAudioFile(f)) {
                                merged.computeIfAbsent(folder, k -> new LinkedHashSet<>()).add(f);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}

            // 2. Merge OTA-downloaded audios stored offline in internal storage
            try {
                File otaCat = new File(getOtaMidiaRoot(), category);
                File[] otaFolders = otaCat.listFiles();
                if (otaFolders != null) {
                    for (File folderDir : otaFolders) {
                        if (!folderDir.isDirectory()) continue;
                        File[] files = folderDir.listFiles();
                        if (files == null) continue;
                        for (File f : files) {
                            if (f.isFile() && isAudioFile(f.getName())) {
                                merged.computeIfAbsent(folderDir.getName(), k -> new LinkedHashSet<>()).add(f.getName());
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}

            JSONArray foldersArr = new JSONArray();
            for (Map.Entry<String, Set<String>> entry : merged.entrySet()) {
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("folder", entry.getKey());
                    JSONArray arr = new JSONArray();
                    for (String fn : entry.getValue()) arr.put(fn);
                    obj.put("files", arr);
                    foldersArr.put(obj);
                } catch (Exception ignored) {}
            }
            return foldersArr;
        }
    }

    private File getOtaFile() {
        File dir = new File(getFilesDir(), "ota");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "index.html");
    }

    private File getOtaMidiaRoot() {
        File dir = new File(getFilesDir(), "ota/MIDIA");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(data.length);
        }
    }

    private byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private boolean assetExists(String assetPath) {
        try (InputStream is = getAssets().open(assetPath)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String encodeUrlPath(String path) {
        String[] parts = path.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append("/");
            try {
                sb.append(URLEncoder.encode(parts[i], "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                sb.append(parts[i]);
            }
        }
        return sb.toString();
    }

    private int syncRemoteMidiaFiles() {
        int downloadedCount = 0;
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(TREE_API).openConnection();
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Accept", "application/vnd.github.v3+json");
            if (conn.getResponseCode() != 200) return 0;

            String jsonText = new String(readAll(conn.getInputStream()), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(jsonText);
            JSONArray tree = root.optJSONArray("tree");
            if (tree == null) return 0;

            String prefix = "app/src/main/assets/www/MIDIA/";
            for (int i = 0; i < tree.length(); i++) {
                JSONObject item = tree.getJSONObject(i);
                if (!"blob".equals(item.optString("type"))) continue;
                String fullPath = item.optString("path");
                if (!fullPath.startsWith(prefix)) continue;

                String relMidia = fullPath.substring(prefix.length()); // e.g. DRUMS/KIT/clap.mp3
                String lower = relMidia.toLowerCase();
                if (!(lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".m4a") || lower.endsWith(".aac"))) {
                    continue;
                }

                File localFile = new File(getOtaMidiaRoot(), relMidia);
                if (localFile.exists() && localFile.length() > 0) continue;
                if (assetExists("www/MIDIA/" + relMidia)) continue;

                // Download new audio file automatically!
                try {
                    HttpURLConnection dl = (HttpURLConnection) new URL(REPO_RAW + encodeUrlPath(fullPath)).openConnection();
                    dl.setConnectTimeout(4000);
                    dl.setReadTimeout(15000);
                    if (dl.getResponseCode() == 200) {
                        if (localFile.getParentFile() != null) localFile.getParentFile().mkdirs();
                        try (InputStream in = dl.getInputStream(); FileOutputStream out = new FileOutputStream(localFile)) {
                            byte[] buf = new byte[8192];
                            int len;
                            while ((len = in.read(buf)) != -1) out.write(buf, 0, len);
                        }
                        downloadedCount++;
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return downloadedCount;
    }

    private void runOtaCheck(boolean manual) {
        new Thread(() -> {
            boolean htmlUpdated = false;
            boolean reachedNetwork = false;
            try {
                SharedPreferences prefs = getSharedPreferences("ieq_ota", MODE_PRIVATE);
                String currentHash = prefs.getString("hash", "");
                if (currentHash.isEmpty()) {
                    File ota = getOtaFile();
                    if (ota.exists()) {
                        try (InputStream fis = new FileInputStream(ota)) {
                            currentHash = sha256(readAll(fis));
                        }
                    } else {
                        try (InputStream ais = getAssets().open("www/index.html")) {
                            currentHash = sha256(readAll(ais));
                        }
                    }
                    prefs.edit().putString("hash", currentHash).apply();
                }

                HttpURLConnection conn = (HttpURLConnection) new URL(OTA_URL).openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(4500);
                conn.setUseCaches(false);
                if (conn.getResponseCode() == 200) {
                    reachedNetwork = true;
                    byte[] remoteBytes = readAll(conn.getInputStream());
                    String remoteText = new String(remoteBytes, StandardCharsets.UTF_8);
                    String remoteHash = sha256(remoteBytes);
                    if (remoteText.contains("IEQ DRUMS") && !remoteHash.equals(currentHash)) {
                        try (FileOutputStream fos = new FileOutputStream(getOtaFile())) {
                            fos.write(remoteBytes);
                        }
                        prefs.edit().putString("hash", remoteHash).apply();
                        htmlUpdated = true;
                    }
                }
            } catch (Exception ignored) {}

            int newAudios = syncRemoteMidiaFiles();
            if (newAudios > 0) {
                reachedNetwork = true;
                final int count = newAudios;
                runOnUiThread(() -> webView.evaluateJavascript("window.onOtaMediaDownloaded && window.onOtaMediaDownloaded(" + count + ");", null));
            }

            if (htmlUpdated) {
                runOnUiThread(() -> webView.evaluateJavascript("window.onOtaUpdated && window.onOtaUpdated(true);", null));
            } else if (manual && newAudios == 0) {
                if (reachedNetwork) {
                    runOnUiThread(() -> webView.evaluateJavascript("window.onOtaUpdated && window.onOtaUpdated(false);", null));
                } else {
                    runOnUiThread(() -> webView.evaluateJavascript("window.onOtaError && window.onOtaError();", null));
                }
            }
        }).start();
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

        webView = new WebView(this);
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
                        if ("www/index.html".equals(assetPath)) {
                            File ota = getOtaFile();
                            if (ota.exists() && ota.length() > 1000) {
                                return new WebResourceResponse("text/html", "UTF-8", new FileInputStream(ota));
                            }
                        } else if (assetPath.startsWith("www/MIDIA/")) {
                            String relMidia = assetPath.substring("www/MIDIA/".length());
                            File otaMedia = new File(getOtaMidiaRoot(), relMidia);
                            if (otaMedia.exists() && otaMedia.length() > 0) {
                                return new WebResourceResponse(guessMime(assetPath), "UTF-8", new FileInputStream(otaMedia));
                            }
                        }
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
        runOtaCheck(false);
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
