package com.robert.dzhack;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Environment;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final String PREFS_NAME = "dzHackPrefs";
    private static final String KEY_ARL = "saved_arl";
    private static final String KEY_SERVER_URL = "saved_server_url";
    private static final String DEFAULT_SERVER_URL = "https://dzserver.onrender.com";

    private EditText editUrl;
    private EditText editArl;
    private EditText editServerUrl;
    private Button btnDownload;
    private TextView textLog;
    private ScrollView scrollLog;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        editUrl = findViewById(R.id.editUrl);
        editArl = findViewById(R.id.editArl);
        editServerUrl = findViewById(R.id.editServerUrl);
        btnDownload = findViewById(R.id.btnDownload);
        textLog = findViewById(R.id.textLog);
        scrollLog = findViewById(R.id.scrollLog);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        editArl.setText(prefs.getString(KEY_ARL, ""));
        editServerUrl.setText(prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL));

        btnDownload.setOnClickListener(v -> {
            String url = editUrl.getText().toString().trim();
            String arl = editArl.getText().toString().trim();
            String serverUrl = normalizeBaseUrl(editServerUrl.getText().toString().trim());

            if (url.isEmpty()) {
                Toast.makeText(this, "Bitte Deezer-Link eingeben", Toast.LENGTH_SHORT).show();
                return;
            }

            editServerUrl.setText(serverUrl);
            prefs.edit()
                    .putString(KEY_ARL, arl)
                    .putString(KEY_SERVER_URL, serverUrl)
                    .apply();

            sendDownloadRequest(url, arl, serverUrl);
        });
    }

    private String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isEmpty()) {
            return DEFAULT_SERVER_URL;
        }
        String clean = raw.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    private File getLocalMusicDir() {
        File publicMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        File target = new File(publicMusic, "dzHack");
        if (target.exists() || target.mkdirs()) {
            return target;
        }
        File fallback = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "dzHack");
        fallback.mkdirs();
        return fallback;
    }

    private void sendDownloadRequest(String deezerUrl, String arl, String baseUrl) {
        btnDownload.setEnabled(false);
        textLog.setText("");
        appendLog("[APP] Sende Auftrag an " + baseUrl + "/download ...");

        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL endpoint = new URL(baseUrl + "/download");
                conn = (HttpURLConnection) endpoint.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(60000);
                conn.setReadTimeout(300000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

                JSONObject payload = new JSONObject();
                payload.put("url", deezerUrl);
                payload.put("bitrate", "1");
                if (!arl.isEmpty()) {
                    payload.put("arl", arl);
                }

                byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                    os.flush();
                }

                int code = conn.getResponseCode();
                InputStream stream = (code >= 200 && code < 300)
                        ? conn.getInputStream()
                        : conn.getErrorStream();

                StringBuilder responseText = new StringBuilder();
                if (stream != null) {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            responseText.append(line).append("\n");
                        }
                    }
                }

                String rawResponse = responseText.toString().trim();
                appendLog("[HTTP " + code + "]");
                appendLog(rawResponse);

                if (code >= 200 && code < 300 && !rawResponse.isEmpty()) {
                    JSONObject json = new JSONObject(rawResponse);
                    JSONArray files = json.optJSONArray("files");
                    if (files != null && files.length() > 0) {
                        File saveRoot = getLocalMusicDir();
                        for (int i = 0; i < files.length(); i++) {
                            JSONObject item = files.optJSONObject(i);
                            if (item == null) continue;
                            String relName = item.optString("name", "");
                            if (!relName.isEmpty()) {
                                downloadFileToDevice(baseUrl, relName, saveRoot);
                            }
                        }
                    }
                }

            } catch (Exception e) {
                appendLog("[FEHLER] Server nicht erreichbar oder Anfrage fehlgeschlagen:");
                appendLog(e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
                runOnUiThread(() -> btnDownload.setEnabled(true));
            }
        });
    }

    private void downloadFileToDevice(String baseUrl, String relName, File saveRoot) {
        HttpURLConnection fileConn = null;
        try {
            String encodedName = URLEncoder.encode(relName, StandardCharsets.UTF_8.name());
            URL fileUrl = new URL(baseUrl + "/file?name=" + encodedName);
            fileConn = (HttpURLConnection) fileUrl.openConnection();
            fileConn.setRequestMethod("GET");
            fileConn.setConnectTimeout(60000);
            fileConn.setReadTimeout(300000);

            int code = fileConn.getResponseCode();
            if (code != 200) {
                appendLog("[FILE-ERR] " + relName + " -> HTTP " + code);
                return;
            }

            File outFile = new File(saveRoot, relName);
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            try (InputStream in = fileConn.getInputStream();
                 FileOutputStream out = new FileOutputStream(outFile)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            }

            appendLog("[SAVED] " + outFile.getAbsolutePath());
        } catch (Exception e) {
            appendLog("[FILE-ERR] " + relName + ": " + e.getMessage());
        } finally {
            if (fileConn != null) {
                fileConn.disconnect();
            }
        }
    }

    private void appendLog(String line) {
        runOnUiThread(() -> {
            textLog.append(line + "\n");
            scrollLog.post(() -> scrollLog.fullScroll(ScrollView.FOCUS_DOWN));
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
