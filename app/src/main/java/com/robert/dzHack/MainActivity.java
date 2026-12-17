package com.robert.dzHack;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Environment;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "jdemix_prefs";
    private static final String KEY_ARL = "arl_token";

    private EditText etArl;
    private EditText etUrl;
    private Button btnStart;
    private Button btnCopyLog;
    private Button btnClearLog;
    private ProgressBar progressBar;
    private TextView tvLog;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final DeezerClient deezerClient = new DeezerClient();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        etArl = findViewById(R.id.etArl);
        etUrl = findViewById(R.id.etUrl);
        btnStart = findViewById(R.id.btnStart);
        btnCopyLog = findViewById(R.id.btnCopyLog);
        btnClearLog = findViewById(R.id.btnClearLog);
        progressBar = findViewById(R.id.progressBar);
        tvLog = findViewById(R.id.tvLog);

        loadSavedArl();

        btnStart.setOnClickListener(v -> startDownloadFlow());
        btnCopyLog.setOnClickListener(v -> copyLogToClipboard());
        btnClearLog.setOnClickListener(v -> clearLog());
    }

    private void loadSavedArl() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedArl = prefs.getString(KEY_ARL, "");
        if (savedArl != null && !savedArl.trim().isEmpty()) {
            etArl.setText(savedArl.trim());
            appendLog("[Prefs] Gespeicherten ARL geladen (Länge=" + savedArl.trim().length() + ").");
        }
    }

    private void saveArlToPrefs(String cleanedArl) {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (cleanedArl != null && !cleanedArl.isEmpty()) {
            prefs.edit().putString(KEY_ARL, cleanedArl).apply();
            appendLog("[Prefs] ARL gespeichert.");
        }
    }

    private void copyLogToClipboard() {
        String logText = tvLog.getText() != null ? tvLog.getText().toString() : "";
        if (logText.isEmpty()) {
            Toast.makeText(this, "Log ist leer", Toast.LENGTH_SHORT).show();
            return;
        }

        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText("dzHack Log", logText);
            clipboard.setPrimaryClip(clip);
            Toast.makeText(this, "Log kopiert", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearLog() {
        tvLog.setText("");
        progressBar.setProgress(0);
        appendLog("[Log] Gelöscht.");
    }

    private String normalizeAndValidateArl(String rawArl) {
        if (rawArl == null) {
            appendLog("[ARL] Rohwert ist null.");
            return "";
        }

        int rawLen = rawArl.length();
        String cleaned = rawArl.replaceAll("[\\r\\n\\t\\s]+", "").trim();

        appendLog("[ARL] Raw-Länge=" + rawLen + " -> Cleaned-Länge=" + cleaned.length());

        if (cleaned.isEmpty()) {
            appendLog("[ARL] Kein ARL eingegeben (anonymer Modus).");
            return "";
        }

        if (rawLen != cleaned.length()) {
            appendLog("[ARL] Hinweis: " + (rawLen - cleaned.length()) + " Leer-/Steuerzeichen entfernt.");
        }

        if (!cleaned.matches("^[0-9a-fA-F]+$")) {
            appendLog("[ARL-Warnung] Token enthält Zeichen außerhalb von 0-9 / a-f.");
        }

        if (cleaned.length() < 100) {
            appendLog("[ARL-Warnung] Token ist mit " + cleaned.length() + " Zeichen ungewöhnlich kurz (evtl. abgeschnitten).");
        }

        saveArlToPrefs(cleaned);
        return cleaned;
    }

    private String sanitizeFolderName(String name, String fallback) {
        if (name == null || name.trim().isEmpty()) {
            return fallback;
        }
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        cleaned = cleaned.replaceAll("\\s+", " ");
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private File prepareTargetDirectory(String subFolderName) {
        File basePublicMusicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        File rootDir = new File(basePublicMusicDir, "dzHack");
        File targetDir = (subFolderName != null && !subFolderName.isEmpty())
            ? new File(rootDir, subFolderName)
            : rootDir;

        if (!targetDir.exists() && !targetDir.mkdirs()) {
            runOnUiThread(() -> appendLog("[Download-Warnung] Konnte Zielordner nicht anlegen: " + targetDir.getAbsolutePath()));
        }
        return targetDir;
    }

    private void startDownloadFlow() {
        String rawUrl = etUrl.getText().toString().trim();
        appendLog("========================================");
        appendLog("[Flow] Download-Flow gestartet.");
        appendLog("[Input] URL=" + rawUrl);

        if (rawUrl.isEmpty()) {
            appendLog("[Flow] Abbruch: Kein Link eingegeben.");
            return;
        }

        String arl = normalizeAndValidateArl(etArl.getText().toString());

        btnStart.setEnabled(false);
        progressBar.setProgress(0);

        executor.execute(() -> {
            try {
                String resolvedUrl = ShortLinkResolver.resolve(
                    rawUrl,
                    msg -> runOnUiThread(() -> appendLog(msg))
                );

                runOnUiThread(() -> appendLog("[Input] Aufgelöste URL=" + resolvedUrl));

                LinkParser.ParsedLink parsed = LinkParser.parse(resolvedUrl);
                runOnUiThread(() -> appendLog("[Parser] type=" + parsed.type + " | id=" + parsed.id));

                if (parsed.type == null || parsed.id == null) {
                    runOnUiThread(() -> {
                        appendLog("[Flow] Abbruch: Link nicht erkannt: " + resolvedUrl);
                        btnStart.setEnabled(true);
                    });
                    return;
                }

                if (arl != null && !arl.isEmpty()) {
                    deezerClient.initGwSession(arl, msg -> runOnUiThread(() -> appendLog(msg)));
                }

                List<String> trackIds;
                File targetDir;

                if ("track".equals(parsed.type)) {
                    trackIds = Collections.singletonList(parsed.id);
                    targetDir = prepareTargetDirectory(null);
                } else if ("album".equals(parsed.type)) {
                    DeezerClient.CollectionBatch album = deezerClient.fetchAlbumBatch(
                        parsed.id,
                        arl,
                        msg -> runOnUiThread(() -> appendLog(msg))
                    );
                    trackIds = album.trackIds;
                    String folderName = sanitizeFolderName(album.title, "Album_" + album.id);
                    targetDir = prepareTargetDirectory(folderName);
                } else if ("playlist".equals(parsed.type)) {
                    DeezerClient.CollectionBatch playlist = deezerClient.fetchPlaylistBatch(
                        parsed.id,
                        arl,
                        msg -> runOnUiThread(() -> appendLog(msg))
                    );
                    trackIds = playlist.trackIds;
                    String folderName = sanitizeFolderName(playlist.title, "Playlist_" + playlist.id);
                    targetDir = prepareTargetDirectory(folderName);
                } else {
                    runOnUiThread(() -> {
                        appendLog("[Flow] Typ '" + parsed.type + "' wird nicht unterstützt.");
                        btnStart.setEnabled(true);
                    });
                    return;
                }

                runOnUiThread(() -> appendLog("[Download] Zielverzeichnis=" + targetDir.getAbsolutePath()));

                if (trackIds.isEmpty()) {
                    runOnUiThread(() -> {
                        appendLog("[Flow] Keine Tracks in " + parsed.type + " gefunden.");
                        btnStart.setEnabled(true);
                    });
                    return;
                }

                int totalTracks = trackIds.size();
                int mediaFormat = 3;
                Map<String, byte[]> coverCache = new HashMap<>();

                for (int i = 0; i < totalTracks; i++) {
                    final int trackIndex = i;
                    final String currentTrackId = trackIds.get(i);

                    runOnUiThread(() -> appendLog("[Batch] Track " + (trackIndex + 1) + "/" + totalTracks + " (ID=" + currentTrackId + ")"));

                    try {
                        TrackItem item = deezerClient.fetchTrackViaGw(
                            currentTrackId,
                            arl,
                            mediaFormat,
                            msg -> runOnUiThread(() -> appendLog(msg))
                        );

                        String coverUrl = deezerClient.fetchCoverUrlForTrack(
                            currentTrackId,
                            msg -> runOnUiThread(() -> appendLog(msg))
                        );

                        byte[] coverBytes = null;
                        if (coverUrl != null && !coverUrl.isEmpty()) {
                            if (coverCache.containsKey(coverUrl)) {
                                coverBytes = coverCache.get(coverUrl);
                            } else {
                                coverBytes = deezerClient.downloadCoverBytes(
                                    coverUrl,
                                    msg -> runOnUiThread(() -> appendLog(msg))
                                );
                                if (coverBytes != null) {
                                    coverCache.put(coverUrl, coverBytes);
                                }
                            }
                        }

                        final byte[] finalCoverBytes = coverBytes;
                        runOnUiThread(() -> appendLog("[TrackItem] id=" + item.id + " | title=" + item.title + " | artist=" + item.artist + " | album=" + item.album));

                        File savedFile = StreamDownloader.downloadTrack(item, targetDir, (percent, message) ->
                            runOnUiThread(() -> {
                                int overallPercent = ((trackIndex * 100) + percent) / totalTracks;
                                progressBar.setProgress(Math.min(100, overallPercent));
                                appendLog("[DL " + overallPercent + "%] " + message);
                            })
                        );

                        Id3TagWriter.writeTags(savedFile, item.title, item.artist, item.album, finalCoverBytes, "image/jpeg");
                        runOnUiThread(() -> appendLog("[ID3] Tags" + (finalCoverBytes != null ? " + Cover" : "") + " geschrieben für: " + savedFile.getName()));
                    } catch (Exception trackEx) {
                        runOnUiThread(() -> appendLog("[Batch-Warnung] Track " + currentTrackId + " übersprungen: " + trackEx.getMessage()));
                    }
                }

                runOnUiThread(() -> {
                    progressBar.setProgress(100);
                    appendLog("[Flow] Fertig! (" + totalTracks + " Track(s) verarbeitet)");
                    btnStart.setEnabled(true);
                });
            } catch (Exception ex) {
                String details = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                runOnUiThread(() -> {
                    appendLog("[Fehler] " + details);
                    appendLog("[Flow] Abgebrochen mit Fehler.");
                    btnStart.setEnabled(true);
                });
            }
        });
    }

    private void appendLog(String text) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(new Date());
        tvLog.append("[" + ts + "] " + text + "\n");
        if (tvLog.getParent() instanceof ScrollView) {
            ScrollView sv = (ScrollView) tvLog.getParent();
            sv.post(() -> sv.fullScroll(ScrollView.FOCUS_DOWN));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
