package com.robert.dzHack;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity implements DownloadForegroundService.Listener {

    private static final String PREFS_NAME = "dzHack_prefs";
    private static final String KEY_ARL = "arl_token";
    private static final String KEY_LANG = "app_lang";
    private static final String KEY_TREE_URI = "download_tree_uri";
    private static final String KEY_STORAGE_LABEL = "download_storage_label";
    private static final String KEY_MAX_CONCURRENT = "max_concurrent_downloads";
    private static final String KEY_SEARCH_LIMIT = "search_result_limit";
    private static final String DEFAULT_SUBDIR = "dzHack";
    private static final int DEFAULT_MAX_CONCURRENT = 2;
    private static final int DEFAULT_SEARCH_LIMIT = 5;
    private static final String LANG_DE = "de";
    private static final String LANG_EN = "en";
    private static final int REQ_PICK_DOWNLOAD_FOLDER = 4091;
    private static final int REQ_POST_NOTIFICATIONS = 4092;
    private static final int REQ_BATTERY_OPT = 4093;

    private static final String PRESET_ARL_1 =
        "931e86acbc0c8ffbde97ad26a8a5b9800223ac1d907bd9e61e0f84eefcea16a1d7534bc3cb3e53143341a579463c77bac7204acd0a52235421145f9099a42c9d4a40919d40189aee8dfbffb41995bf1af0223e98d8383de1c2467db75668993a";

    private static final String PRESET_ARL_2 =
        "c6ad52d25c78e2d9d4e7fb484adb75f1be3c1b847628274e40de75fcf4cc3741d9c174b09f4d690880e554debb4cb658e3b9f9bca70cb201db01e651c2f8e2fe95d4014603e8499d4cdfc65b3e7a7267e0ffe3523ac3233a9fb2f7e4f21e7351";

    private View viewDownload;
    private View viewSettings;

    private LinearLayout layoutDownloadCollapsible;
    private Button btnToggleDownloadMenu;
    private boolean downloadMenuCollapsed = false;

    private TextView tvDownloadTitle;
    private TextView tvArlStatus;
    private EditText etUrl;
    private Button btnPaste;
    private LinearLayout layoutSearchFilters;
    private CheckBox cbSearchTrack;
    private CheckBox cbSearchAlbum;
    private CheckBox cbSearchPlaylist;
    private Button btnStart;
    private Button btnCancel;
    private ImageButton btnCopyLog;
    private ImageButton btnClearLog;
    private ImageButton btnToggleLog;
    private boolean logMinimized = true;

    private ScrollView scrollSearchResults;
    private LinearLayout layoutSearchResults;
    private ProgressBar progressBar;
    private LinearLayout cardCompactStatus;
    private TextView tvCompactTitle;
    private TextView tvCompactProgress;
    private TextView tvCompactEta;
    private ScrollView scrollLog;
    private TextView tvLog;

    private TextView tvSettingsTitle;
    private TextView tvArlLabel;
    private Button btnPresetArl1;
    private Button btnPresetArl2;
    private EditText etSettingsArl;
    private Button btnSaveArl;
    private TextView tvConcurrentLabel;
    private EditText etMaxConcurrent;
    private Button btnSaveConcurrent;
    private TextView tvSearchLimitLabel;
    private EditText etSearchLimit;
    private Button btnSaveSearchLimit;
    private TextView tvStorageLabel;
    private TextView tvStoragePath;
    private Button btnPickFolder;
    private Button btnIgnoreBattery;
    private Button btnRequestNotifications;
    private TextView tvLangLabel;
    private RadioGroup rgLanguage;
    private RadioButton rbLangDe;
    private RadioButton rbLangEn;

    private ImageButton btnNavDownload;
    private ImageButton btnNavSettings;

    private String currentLang = LANG_DE;
    private String savedArl = "";
    private String savedTreeUri = "";
    private String savedStorageLabel = "Music/" + DEFAULT_SUBDIR;
    private int maxConcurrentDownloads = DEFAULT_MAX_CONCURRENT;
    private int searchResultLimit = DEFAULT_SEARCH_LIMIT;

    private final ExecutorService searchExecutor = Executors.newSingleThreadExecutor();
    private DownloadForegroundService downloadService;
    private boolean bound = false;

    private final ServiceConnection serviceConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            DownloadForegroundService.LocalBinder binder = (DownloadForegroundService.LocalBinder) service;
            downloadService = binder.getService();
            downloadService.setListener(MainActivity.this);
            bound = true;
            btnCancel.setEnabled(downloadService.isRunning());
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            downloadService = null;
            bound = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        loadPreferences();
        applyLanguageTexts();
        updateArlStatusLabel();
        updateStoragePathLabel();
        updatePermissionButtonsVisibility();
        updateInputModeUi();
        updateDownloadMenuUi();
        updateLogVisibilityUi();
        setupListeners();
        showTab(true);
        bindDownloadService();
    }

    private void bindDownloadService() {
        Intent i = new Intent(this, DownloadForegroundService.class);
        bindService(i, serviceConn, Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionButtonsVisibility();
        if (bound && downloadService != null) {
            downloadService.setListener(this);
            btnCancel.setEnabled(downloadService.isRunning());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveNumericSettingsFromInputs(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveNumericSettingsFromInputs(false);
    }

    private boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isBatteryOptimizationIgnored() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void updatePermissionButtonsVisibility() {
        if (btnIgnoreBattery != null) {
            btnIgnoreBattery.setVisibility(isBatteryOptimizationIgnored() ? View.GONE : View.VISIBLE);
        }
        if (btnRequestNotifications != null) {
            btnRequestNotifications.setVisibility(hasNotificationPermission() ? View.GONE : View.VISIBLE);
        }
    }

    private void requestDisableBatteryOptimization() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || isBatteryOptimizationIgnored()) {
            updatePermissionButtonsVisibility();
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_BATTERY_OPT);
        } catch (Exception ex) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (hasNotificationPermission()) {
            updatePermissionButtonsVisibility();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(
                this,
                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                REQ_POST_NOTIFICATIONS
            );
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            updatePermissionButtonsVisibility();
        }
    }

    public void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        );
        try {
            startActivityForResult(intent, REQ_PICK_DOWNLOAD_FOLDER);
        } catch (Exception ex) {
            appendLog(tr("[Ordner] Fehler: " + ex.getMessage(), "[Folder] Error: " + ex.getMessage()));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_BATTERY_OPT) {
            updatePermissionButtonsVisibility();
            return;
        }
        if (requestCode == REQ_PICK_DOWNLOAD_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri treeUri = data.getData();
            int takeFlags = data.getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (takeFlags == 0) {
                takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            }
            try {
                getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
            } catch (Exception ignored) {
            }
            DocumentFile picked = DocumentFile.fromTreeUri(this, treeUri);
            String folderName = (picked != null && picked.getName() != null && !picked.getName().isEmpty())
                ? picked.getName()
                : treeUri.toString();

            savedTreeUri = treeUri.toString();
            savedStorageLabel = folderName;
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_TREE_URI, savedTreeUri)
                .putString(KEY_STORAGE_LABEL, savedStorageLabel)
                .apply();
            updateStoragePathLabel();
            Toast.makeText(this, tr("Speicherort gespeichert: ", "Storage saved: ") + folderName, Toast.LENGTH_SHORT).show();
        }
    }

    private void handleDownloadRequest(String rawUrl, @Nullable String hintType, boolean fromSearch) {
        if (fromSearch) {
            collapseSearchResults();
        }
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            appendLog(tr("[Flow] Kein Link eingegeben.", "[Flow] No link entered."));
            return;
        }
        String trimmed = rawUrl.trim();
        boolean isCollectionHint = "album".equalsIgnoreCase(hintType) || "playlist".equalsIgnoreCase(hintType);
        boolean looksLikeCollectionUrl = trimmed.contains("/album/") || trimmed.contains("/playlist/")
            || trimmed.contains("/albums/") || trimmed.contains("/playlists/") || trimmed.contains("/user-playlists/");

        if (isCollectionHint || looksLikeCollectionUrl) {
            openCollectionPreviewDialog(trimmed, hintType);
            return;
        }
        enqueueDownload(trimmed, null, fromSearch);
    }

    private void openCollectionPreviewDialog(String rawUrl, @Nullable String hintType) {
        btnStart.setEnabled(false);
        appendLog(tr("[Vorschau] Lade Trackliste...", "[Preview] Loading tracklist..."));

        ExternalMusicResolver.LogCallback extLog = msg -> runOnUiThread(() -> appendLog(msg));
        ShortLinkResolver.LogCallback shortLog = msg -> runOnUiThread(() -> appendLog(msg));
        DeezerClient.LogCallback dzLog = msg -> runOnUiThread(() -> appendLog(msg));

        searchExecutor.execute(() -> {
            final List<PreviewTrack> items = new ArrayList<>();
            final String[] bundleTitle = new String[]{rawUrl};
            try {
                if (ExternalMusicResolver.isSupportedExternalLink(rawUrl)) {
                    ExternalMusicResolver.ResolvedBundle bundle =
                        ExternalMusicResolver.resolve(getApplicationContext(), rawUrl, extLog);
                    if (bundle.title != null && !bundle.title.isEmpty()) {
                        bundleTitle[0] = bundle.title;
                    }
                    for (int i = 0; i < bundle.tracks.size(); i++) {
                        ExternalMusicResolver.ResolvedTrack t = bundle.tracks.get(i);
                        items.add(new PreviewTrack(i + 1, t.title, t.artist, null));
                    }
                } else {
                    String resolvedUrl = ShortLinkResolver.resolve(rawUrl, shortLog);
                    LinkParser.ParsedLink parsed = LinkParser.parse(resolvedUrl);
                    DeezerClient client = new DeezerClient();
                    String arl = savedArl.replaceAll("[\\r\\n\\t\\s]+", "").trim();
                    if (!arl.isEmpty()) {
                        client.initGwSession(arl, dzLog);
                    }
                    if ("album".equals(parsed.type) || "album".equalsIgnoreCase(hintType)) {
                        DeezerClient.CollectionBatch album = client.fetchAlbumBatch(parsed.id, arl, dzLog);
                        if (album.title != null && !album.title.isEmpty()) {
                            bundleTitle[0] = album.title;
                        }
                        for (int i = 0; i < album.trackIds.size(); i++) {
                            String id = album.trackIds.get(i);
                            items.add(new PreviewTrack(i + 1, "Track ID " + id, "", id));
                        }
                    } else if ("playlist".equals(parsed.type) || "playlist".equalsIgnoreCase(hintType)) {
                        DeezerClient.CollectionBatch pl = client.fetchPlaylistBatch(parsed.id, arl, dzLog);
                        if (pl.title != null && !pl.title.isEmpty()) {
                            bundleTitle[0] = pl.title;
                        }
                        for (int i = 0; i < pl.trackIds.size(); i++) {
                            String id = pl.trackIds.get(i);
                            items.add(new PreviewTrack(i + 1, "Track ID " + id, "", id));
                        }
                    }
                }
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    btnStart.setEnabled(true);
                    appendLog(tr("[Vorschau-Fehler] ", "[Preview Error] ") + ex.getMessage());
                    enqueueDownload(rawUrl, null, true);
                });
                return;
            }

            runOnUiThread(() -> {
                btnStart.setEnabled(true);
                if (items.isEmpty()) {
                    enqueueDownload(rawUrl, null, true);
                    return;
                }
                showPreviewCheckboxDialog(rawUrl, bundleTitle[0], items);
            });
        });
    }

    private void showPreviewCheckboxDialog(String rawUrl, String title, List<PreviewTrack> items) {
        ScrollView sv = new ScrollView(this);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(24, 16, 24, 16);
        sv.addView(container);

        final List<CheckBox> boxes = new ArrayList<>();
        CheckBox cbSelectAll = new CheckBox(this);
        cbSelectAll.setText(tr("Alle auswählen / abwählen", "Select / deselect all"));
        cbSelectAll.setChecked(true);
        cbSelectAll.setTextColor(Color.parseColor("#2DD4BF"));
        container.addView(cbSelectAll);

        for (PreviewTrack pt : items) {
            CheckBox cb = new CheckBox(this);
            String label = pt.index + ". " + (pt.artist.isEmpty() ? pt.title : (pt.artist + " - " + pt.title));
            cb.setText(label);
            cb.setChecked(true);
            cb.setTextColor(Color.parseColor("#F0F6FC"));
            boxes.add(cb);
            container.addView(cb);
        }

        cbSelectAll.setOnCheckedChangeListener((buttonView, isChecked) -> {
            for (CheckBox cb : boxes) {
                cb.setChecked(isChecked);
            }
        });

        new AlertDialog.Builder(this)
            .setTitle(title + " (" + items.size() + ")")
            .setView(sv)
            .setPositiveButton(tr("Ausgewählte laden", "Download selected"), (dialog, which) -> {
                JSONArray selected = new JSONArray();
                int checkedCount = 0;
                for (int i = 0; i < items.size(); i++) {
                    if (boxes.get(i).isChecked()) {
                        checkedCount++;
                        PreviewTrack pt = items.get(i);
                        JSONObject obj = new JSONObject();
                        try {
                            obj.put("index", pt.index);
                            obj.put("title", pt.title);
                            obj.put("artist", pt.artist);
                            if (pt.trackId != null) {
                                obj.put("id", pt.trackId);
                            }
                        } catch (Exception ignored) {
                        }
                        selected.put(obj);
                    }
                }
                if (checkedCount == 0) {
                    Toast.makeText(this, tr("Kein Track ausgewählt.", "No tracks selected."), Toast.LENGTH_SHORT).show();
                    return;
                }
                enqueueDownload(rawUrl, selected.toString(), true);
            })
            .setNegativeButton(tr("Abbrechen", "Cancel"), null)
            .show();
    }

    private void enqueueDownload(String rawUrl, @Nullable String selectedTracksJson, boolean fromSearch) {
        if (fromSearch) {
            collapseSearchResults();
        }
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            appendLog(tr("[Flow] Kein Link eingegeben.", "[Flow] No link entered."));
            return;
        }
        String cleanedArl = savedArl.replaceAll("[\\r\\n\\t\\s]+", "").trim();

        Intent serviceIntent = new Intent(this, DownloadForegroundService.class);
        serviceIntent.setAction(DownloadForegroundService.ACTION_ENQUEUE);
        serviceIntent.putExtra(DownloadForegroundService.EXTRA_URL, rawUrl.trim());
        serviceIntent.putExtra(DownloadForegroundService.EXTRA_ARL, cleanedArl);
        serviceIntent.putExtra(DownloadForegroundService.EXTRA_LANG, currentLang);
        serviceIntent.putExtra(DownloadForegroundService.EXTRA_TREE_URI, savedTreeUri);
        serviceIntent.putExtra(DownloadForegroundService.EXTRA_MAX_CONCURRENT, maxConcurrentDownloads);
        if (selectedTracksJson != null) {
            serviceIntent.putExtra(DownloadForegroundService.EXTRA_SELECTED_TRACKS_JSON, selectedTracksJson);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
        btnCancel.setEnabled(true);
    }

    private void cancelQueue() {
        btnCancel.setEnabled(false);
        if (bound && downloadService != null) {
            downloadService.cancelAllAndStop();
        } else {
            Intent i = new Intent(this, DownloadForegroundService.class);
            i.setAction(DownloadForegroundService.ACTION_CANCEL);
            startService(i);
        }
    }

    @Override
    public void onLog(String message) {
        runOnUiThread(() -> appendLog(message));
    }

    @Override
    public void onStatus(String title, int percent, String eta, boolean running) {
        runOnUiThread(() -> {
            progressBar.setProgress(Math.max(0, Math.min(100, percent)));
            updateCompactStatus(title, percent, eta);
            btnCancel.setEnabled(running || (bound && downloadService != null && downloadService.isRunning()));
        });
    }

    @Override
    public void onQueueChanged(int pendingCount) {
        runOnUiThread(() -> btnCancel.setEnabled(pendingCount > 0 || (bound && downloadService != null && downloadService.isRunning())));
    }

    private void bindViews() {
        viewDownload = findViewById(R.id.viewDownload);
        viewSettings = findViewById(R.id.viewSettings);
        layoutDownloadCollapsible = findViewById(R.id.layoutDownloadCollapsible);
        btnToggleDownloadMenu = findViewById(R.id.btnToggleDownloadMenu);
        tvDownloadTitle = findViewById(R.id.tvDownloadTitle);
        tvArlStatus = findViewById(R.id.tvArlStatus);
        etUrl = findViewById(R.id.etUrl);
        btnPaste = findViewById(R.id.btnPaste);
        layoutSearchFilters = findViewById(R.id.layoutSearchFilters);
        cbSearchTrack = findViewById(R.id.cbSearchTrack);
        cbSearchAlbum = findViewById(R.id.cbSearchAlbum);
        cbSearchPlaylist = findViewById(R.id.cbSearchPlaylist);
        btnStart = findViewById(R.id.btnStart);
        btnCancel = findViewById(R.id.btnCancel);
        btnCopyLog = findViewById(R.id.btnCopyLog);
        btnClearLog = findViewById(R.id.btnClearLog);
        btnToggleLog = findViewById(R.id.btnToggleLog);
        scrollSearchResults = findViewById(R.id.scrollSearchResults);
        layoutSearchResults = findViewById(R.id.layoutSearchResults);
        progressBar = findViewById(R.id.progressBar);
        cardCompactStatus = findViewById(R.id.cardCompactStatus);
        tvCompactTitle = findViewById(R.id.tvCompactTitle);
        tvCompactProgress = findViewById(R.id.tvCompactProgress);
        tvCompactEta = findViewById(R.id.tvCompactEta);
        scrollLog = findViewById(R.id.scrollLog);
        tvLog = findViewById(R.id.tvLog);
        tvSettingsTitle = findViewById(R.id.tvSettingsTitle);
        tvArlLabel = findViewById(R.id.tvArlLabel);
        btnPresetArl1 = findViewById(R.id.btnPresetArl1);
        btnPresetArl2 = findViewById(R.id.btnPresetArl2);
        etSettingsArl = findViewById(R.id.etSettingsArl);
        btnSaveArl = findViewById(R.id.btnSaveArl);
        tvConcurrentLabel = findViewById(R.id.tvConcurrentLabel);
        etMaxConcurrent = findViewById(R.id.etMaxConcurrent);
        btnSaveConcurrent = findViewById(R.id.btnSaveConcurrent);
        tvSearchLimitLabel = findViewById(R.id.tvSearchLimitLabel);
        etSearchLimit = findViewById(R.id.etSearchLimit);
        btnSaveSearchLimit = findViewById(R.id.btnSaveSearchLimit);
        tvStorageLabel = findViewById(R.id.tvStorageLabel);
        tvStoragePath = findViewById(R.id.tvStoragePath);
        btnPickFolder = findViewById(R.id.btnPickFolder);
        btnIgnoreBattery = findViewById(R.id.btnIgnoreBattery);
        btnRequestNotifications = findViewById(R.id.btnRequestNotifications);
        tvLangLabel = findViewById(R.id.tvLangLabel);
        rgLanguage = findViewById(R.id.rgLanguage);
        rbLangDe = findViewById(R.id.rbLangDe);
        rbLangEn = findViewById(R.id.rbLangEn);
        btnNavDownload = findViewById(R.id.btnNavDownload);
        btnNavSettings = findViewById(R.id.btnNavSettings);
    }

    private void updateDownloadMenuUi() {
        layoutDownloadCollapsible.setVisibility(downloadMenuCollapsed ? View.GONE : View.VISIBLE);
        btnToggleDownloadMenu.setText(downloadMenuCollapsed ? tr("Ausklappen", "Expand") : tr("Einklappen", "Collapse"));
    }

    private void updateLogVisibilityUi() {
        boolean terminalActive = !logMinimized;
        scrollLog.setVisibility(terminalActive ? View.VISIBLE : View.GONE);
        cardCompactStatus.setVisibility(terminalActive ? View.GONE : View.VISIBLE);

        btnCopyLog.setVisibility(terminalActive ? View.VISIBLE : View.GONE);
        btnClearLog.setVisibility(terminalActive ? View.VISIBLE : View.GONE);

        btnToggleLog.setBackgroundResource(
            terminalActive ? R.drawable.bg_fab_terminal_active : R.drawable.bg_fab_terminal_stats
        );
        btnToggleLog.setColorFilter(Color.parseColor(terminalActive ? "#FFFFFF" : "#CBD5E1"));
    }

    private boolean looksLikeLink(String input) {
        if (input == null) {
            return false;
        }
        String trimmed = input.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return true;
        }
        return trimmed.startsWith("http://")
            || trimmed.startsWith("https://")
            || trimmed.contains("deezer.com/")
            || trimmed.contains("link.deezer.com/")
            || trimmed.contains("open.spotify.com/")
            || trimmed.contains("spotify.com/")
            || trimmed.contains("music.apple.com/")
            || trimmed.contains("music.amazon.")
            || trimmed.startsWith("spotify:")
            || trimmed.matches("^[a-z0-9.-]+\\.[a-z]{2,}/.*$");
    }

    private void updateInputModeUi() {
        String current = etUrl.getText() != null ? etUrl.getText().toString().trim() : "";
        boolean isSearchMode = !current.isEmpty() && !looksLikeLink(current);
        layoutSearchFilters.setVisibility(isSearchMode ? View.VISIBLE : View.GONE);
        if (!isSearchMode) {
            collapseSearchResults();
        }
        btnStart.setText(isSearchMode ? tr("Suchen", "Search") : tr("Herunterladen", "Download"));
    }

    private void loadPreferences() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        currentLang = LANG_EN.equals(prefs.getString(KEY_LANG, LANG_DE)) ? LANG_EN : LANG_DE;
        savedArl = prefs.getString(KEY_ARL, PRESET_ARL_1).trim();
        if (savedArl.isEmpty()) {
            savedArl = PRESET_ARL_1;
        }
        etSettingsArl.setText(savedArl);
        savedTreeUri = prefs.getString(KEY_TREE_URI, "");
        savedStorageLabel = prefs.getString(KEY_STORAGE_LABEL, "Music/" + DEFAULT_SUBDIR);

        maxConcurrentDownloads = clamp(prefs.getInt(KEY_MAX_CONCURRENT, DEFAULT_MAX_CONCURRENT), 1, 6);
        if (etMaxConcurrent != null) {
            etMaxConcurrent.setText(String.valueOf(maxConcurrentDownloads));
        }

        searchResultLimit = Math.max(1, prefs.getInt(KEY_SEARCH_LIMIT, DEFAULT_SEARCH_LIMIT));
        if (etSearchLimit != null) {
            etSearchLimit.setText(String.valueOf(searchResultLimit));
        }

        if (LANG_EN.equals(currentLang)) {
            rbLangEn.setChecked(true);
        } else {
            rbLangDe.setChecked(true);
        }
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private void saveNumericSettingsFromInputs(boolean showToast) {
        SharedPreferences.Editor editor = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit();
        boolean changed = false;

        if (etMaxConcurrent != null) {
            String raw = etMaxConcurrent.getText().toString().trim();
            if (!raw.isEmpty()) {
                try {
                    int parsed = clamp(Integer.parseInt(raw), 1, 6);
                    etMaxConcurrent.setText(String.valueOf(parsed));
                    if (parsed != maxConcurrentDownloads) {
                        maxConcurrentDownloads = parsed;
                        changed = true;
                    }
                    editor.putInt(KEY_MAX_CONCURRENT, maxConcurrentDownloads);
                } catch (Exception ignored) {
                }
            }
        }

        if (etSearchLimit != null) {
            String raw = etSearchLimit.getText().toString().trim();
            if (!raw.isEmpty()) {
                try {
                    int parsed = Math.max(1, Integer.parseInt(raw));
                    etSearchLimit.setText(String.valueOf(parsed));
                    if (parsed != searchResultLimit) {
                        searchResultLimit = parsed;
                        changed = true;
                    }
                    editor.putInt(KEY_SEARCH_LIMIT, searchResultLimit);
                } catch (Exception ignored) {
                }
            }
        }

        editor.apply();
        if (showToast && changed) {
            Toast.makeText(
                this,
                tr("Gespeichert: ", "Saved: ") + maxConcurrentDownloads + " / " + searchResultLimit,
                Toast.LENGTH_SHORT
            ).show();
        }
    }

    private void updateStoragePathLabel() {
        if (tvStoragePath == null) {
            return;
        }
        if (savedTreeUri != null && !savedTreeUri.isEmpty()) {
            tvStoragePath.setText(tr("Ordner: ", "Folder: ") + savedStorageLabel);
        } else {
            tvStoragePath.setText(tr("Standard: Music/dzHack", "Default: Music/dzHack"));
        }
    }

    private void saveArlToPrefs(String cleanedArl) {
        savedArl = cleanedArl != null ? cleanedArl.replaceAll("[\\r\\n\\t\\s]+", "").trim() : "";
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(KEY_ARL, savedArl).apply();
        updateArlStatusLabel();
    }

    private void saveLanguageToPrefs(String lang) {
        currentLang = LANG_EN.equals(lang) ? LANG_EN : LANG_DE;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(KEY_LANG, currentLang).apply();
        applyLanguageTexts();
        updateArlStatusLabel();
        updateStoragePathLabel();
        updatePermissionButtonsVisibility();
        updateInputModeUi();
        updateDownloadMenuUi();
        updateLogVisibilityUi();
    }

    private boolean isEn() {
        return LANG_EN.equals(currentLang);
    }

    private String tr(String de, String en) {
        return isEn() ? en : de;
    }

    private void applyLanguageTexts() {
        tvDownloadTitle.setText(tr("Download", "Download"));
        etUrl.setHint(tr("Link oder Suchbegriff...", "Link or search query..."));
        btnPaste.setText(tr("Einfügen", "Paste"));
        cbSearchTrack.setText(tr("Lied", "Song"));
        cbSearchAlbum.setText(tr("Album", "Album"));
        cbSearchPlaylist.setText(tr("Playlist", "Playlist"));
        btnCancel.setText(tr("Abbrechen", "Cancel"));
        tvSettingsTitle.setText(tr("Einstellungen", "Settings"));
        tvArlLabel.setText(tr("ARL-Token", "ARL Token"));
        btnPresetArl1.setText(tr("ARL 1 nutzen", "Use ARL 1"));
        btnPresetArl2.setText(tr("ARL 2 nutzen", "Use ARL 2"));
        btnSaveArl.setText(tr("ARL speichern", "Save ARL"));
        if (tvConcurrentLabel != null) {
            tvConcurrentLabel.setText(tr("Gleichzeitige Downloads (1–6)", "Concurrent Downloads (1–6)"));
        }
        if (btnSaveConcurrent != null) {
            btnSaveConcurrent.setText(tr("Speichern", "Save"));
        }
        if (tvSearchLimitLabel != null) {
            tvSearchLimitLabel.setText(tr("Max. Suchvorschläge (Standard: 5)", "Max Search Suggestions (Default: 5)"));
        }
        if (btnSaveSearchLimit != null) {
            btnSaveSearchLimit.setText(tr("Speichern", "Save"));
        }
        if (tvStorageLabel != null) {
            tvStorageLabel.setText(tr("Speicherort", "Storage Location"));
        }
        if (btnPickFolder != null) {
            btnPickFolder.setText(tr("Speicherort ändern", "Change Storage Location"));
        }
        if (btnIgnoreBattery != null) {
            btnIgnoreBattery.setText(tr("Akkuoptimierung beenden", "Disable Battery Optimization"));
        }
        if (btnRequestNotifications != null) {
            btnRequestNotifications.setText(tr("Benachrichtigungen zulassen", "Allow Notifications"));
        }
        tvLangLabel.setText(tr("Sprache", "Language"));
        rbLangDe.setText(tr("Deutsch", "German"));
        rbLangEn.setText(tr("Englisch", "English"));
    }

    private void updateArlStatusLabel() {
        String sourceTag = savedArl.equals(PRESET_ARL_1) ? "[ARL 1]"
            : (savedArl.equals(PRESET_ARL_2) ? "[ARL 2]" : tr("[Eigener]", "[Custom]"));
        String preview = savedArl.length() > 12
            ? savedArl.substring(0, 6) + "..." + savedArl.substring(savedArl.length() - 6)
            : savedArl;
        tvArlStatus.setText(tr("ARL: Aktiv " + sourceTag + " (" + preview + ")", "ARL: Active " + sourceTag + " (" + preview + ")"));
    }

    private void setupListeners() {
        btnNavDownload.setOnClickListener(v -> showTab(true));
        btnNavSettings.setOnClickListener(v -> showTab(false));
        btnToggleDownloadMenu.setOnClickListener(v -> {
            downloadMenuCollapsed = !downloadMenuCollapsed;
            updateDownloadMenuUi();
        });
        btnToggleLog.setOnClickListener(v -> {
            logMinimized = !logMinimized;
            updateLogVisibilityUi();
        });
        btnPaste.setOnClickListener(v -> pasteFromClipboard());
        etUrl.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateInputModeUi(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        btnPresetArl1.setOnClickListener(v -> {
            etSettingsArl.setText(PRESET_ARL_1);
            saveArlToPrefs(PRESET_ARL_1);
        });
        btnPresetArl2.setOnClickListener(v -> {
            etSettingsArl.setText(PRESET_ARL_2);
            saveArlToPrefs(PRESET_ARL_2);
        });
        btnSaveArl.setOnClickListener(v -> {
            saveArlToPrefs(etSettingsArl.getText().toString());
            Toast.makeText(this, tr("ARL gespeichert", "ARL saved"), Toast.LENGTH_SHORT).show();
        });
        if (btnSaveConcurrent != null && etMaxConcurrent != null) {
            btnSaveConcurrent.setOnClickListener(v -> {
                saveNumericSettingsFromInputs(false);
                Toast.makeText(this, tr("Gespeichert: ", "Saved: ") + maxConcurrentDownloads, Toast.LENGTH_SHORT).show();
            });
        }
        if (btnSaveSearchLimit != null && etSearchLimit != null) {
            btnSaveSearchLimit.setOnClickListener(v -> {
                saveNumericSettingsFromInputs(false);
                Toast.makeText(this, tr("Gespeichert: ", "Saved: ") + searchResultLimit, Toast.LENGTH_SHORT).show();
            });
        }
        if (btnPickFolder != null) {
            btnPickFolder.setOnClickListener(v -> openFolderPicker());
        }
        if (btnIgnoreBattery != null) {
            btnIgnoreBattery.setOnClickListener(v -> requestDisableBatteryOptimization());
        }
        if (btnRequestNotifications != null) {
            btnRequestNotifications.setOnClickListener(v -> requestNotificationPermissionIfNeeded());
        }
        rgLanguage.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.rbLangEn) {
                saveLanguageToPrefs(LANG_EN);
            } else if (checkedId == R.id.rbLangDe) {
                saveLanguageToPrefs(LANG_DE);
            }
        });
        btnStart.setOnClickListener(v -> {
            String current = etUrl.getText().toString().trim();
            if (!current.isEmpty() && !looksLikeLink(current)) {
                startSearchFlow(current);
            } else {
                handleDownloadRequest(current, null, false);
            }
        });
        btnCancel.setOnClickListener(v -> cancelQueue());
        btnCopyLog.setOnClickListener(v -> copyLogToClipboard());
        btnClearLog.setOnClickListener(v -> clearLog());
    }

    private void pasteFromClipboard() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null && clipboard.hasPrimaryClip() && clipboard.getPrimaryClip().getItemCount() > 0) {
            CharSequence text = clipboard.getPrimaryClip().getItemAt(0).getText();
            if (text != null) {
                etUrl.setText(text.toString().trim());
                updateInputModeUi();
            }
        }
    }

    private void showTab(boolean downloadTab) {
        if (downloadTab && viewSettings != null && viewSettings.getVisibility() == View.VISIBLE) {
            saveNumericSettingsFromInputs(false);
        }
        viewDownload.setVisibility(downloadTab ? View.VISIBLE : View.GONE);
        viewSettings.setVisibility(downloadTab ? View.GONE : View.VISIBLE);
        btnNavDownload.setBackgroundResource(downloadTab ? R.drawable.bg_nav_active : R.drawable.bg_nav_inactive);
        btnNavDownload.setColorFilter(Color.parseColor(downloadTab ? "#0B0F17" : "#94A3B8"));
        btnNavSettings.setBackgroundResource(!downloadTab ? R.drawable.bg_nav_active : R.drawable.bg_nav_inactive);
        btnNavSettings.setColorFilter(Color.parseColor(!downloadTab ? "#0B0F17" : "#94A3B8"));
    }

    private void collapseSearchResults() {
        layoutSearchResults.removeAllViews();
        scrollSearchResults.setVisibility(View.GONE);
    }

    private void renderSearchResults(List<DeezerSearchHelper.SearchResult> results) {
        layoutSearchResults.removeAllViews();
        scrollSearchResults.setVisibility(View.VISIBLE);
        if (results == null || results.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(tr("Keine Treffer gefunden.", "No results found."));
            empty.setTextColor(Color.parseColor("#CBD5E1"));
            layoutSearchResults.addView(empty);
            return;
        }
        int limit = Math.min(Math.max(1, searchResultLimit), results.size());
        for (int i = 0; i < limit; i++) {
            final DeezerSearchHelper.SearchResult item = results.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(6, 6, 6, 6);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvTitle = new TextView(this);
            tvTitle.setText("[" + item.type + "] " + item.title);
            tvTitle.setTextColor(Color.parseColor("#F0F6FC"));
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvTitle.setSingleLine(true);

            TextView tvSub = new TextView(this);
            tvSub.setText(item.subtitle);
            tvSub.setTextColor(Color.parseColor("#8B9BB4"));
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tvSub.setSingleLine(true);

            col.addView(tvTitle);
            col.addView(tvSub);

            Button btnDl = new Button(this);
            btnDl.setText(tr("Herunterladen", "Download"));
            btnDl.setTextColor(Color.parseColor("#FFFFFF"));
            btnDl.setBackgroundResource(R.drawable.bg_btn_primary);
            btnDl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            btnDl.setPadding(24, 8, 24, 8);
            btnDl.setOnClickListener(v -> handleDownloadRequest(item.url, item.type, true));

            row.addView(col);
            row.addView(btnDl);
            layoutSearchResults.addView(row);
        }
    }

    @SuppressWarnings("unchecked")
    private List<DeezerSearchHelper.SearchResult> searchWithLimit(
        String query,
        boolean wantTrack,
        boolean wantAlbum,
        boolean wantPlaylist,
        int limit
    ) throws Exception {
        try {
            Method m = DeezerSearchHelper.class.getMethod(
                "search",
                String.class,
                boolean.class,
                boolean.class,
                boolean.class,
                int.class
            );
            Object out = m.invoke(null, query, wantTrack, wantAlbum, wantPlaylist, limit);
            if (out instanceof List) {
                return (List<DeezerSearchHelper.SearchResult>) out;
            }
        } catch (NoSuchMethodException ignored) {
        }
        return DeezerSearchHelper.search(query, wantTrack, wantAlbum, wantPlaylist);
    }

    private void startSearchFlow(String query) {
        boolean wantTrack = cbSearchTrack.isChecked();
        boolean wantAlbum = cbSearchAlbum.isChecked();
        boolean wantPlaylist = cbSearchPlaylist.isChecked();
        final int requestedLimit = Math.max(1, searchResultLimit);
        btnStart.setEnabled(false);
        searchExecutor.execute(() -> {
            try {
                List<DeezerSearchHelper.SearchResult> found =
                    searchWithLimit(query, wantTrack, wantAlbum, wantPlaylist, requestedLimit);
                runOnUiThread(() -> {
                    renderSearchResults(found);
                    btnStart.setEnabled(true);
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    appendLog(tr("[Suche-Fehler] ", "[Search Error] ") + ex.getMessage());
                    btnStart.setEnabled(true);
                });
            }
        });
    }

    private void copyLogToClipboard() {
        ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb != null) {
            cb.setPrimaryClip(ClipData.newPlainText("dzHack Log", tvLog.getText().toString()));
            Toast.makeText(this, tr("Log kopiert", "Log copied"), Toast.LENGTH_SHORT).show();
        }
    }

    private void clearLog() {
        tvLog.setText("");
        progressBar.setProgress(0);
        updateCompactStatus(tr("Bereit", "Ready"), 0, "--");
    }

    private void updateCompactStatus(String title, int percent, String eta) {
        tvCompactTitle.setText(title);
        tvCompactProgress.setText(tr("Fortschritt: ", "Progress: ") + Math.max(0, Math.min(100, percent)) + "%");
        tvCompactEta.setText(tr("Restzeit: ", "ETA: ") + eta);
    }

    private void appendLog(String text) {
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(new Date());
        tvLog.append("[" + ts + "] " + text + "\n");
        scrollLog.post(() -> scrollLog.fullScroll(ScrollView.FOCUS_DOWN));
    }

    private static final class PreviewTrack {
        final int index;
        final String title;
        final String artist;
        @Nullable final String trackId;

        PreviewTrack(int index, String title, String artist, @Nullable String trackId) {
            this.index = index;
            this.title = title != null ? title : "";
            this.artist = artist != null ? artist : "";
            this.trackId = trackId;
        }
    }

    @Override
    protected void onDestroy() {
        saveNumericSettingsFromInputs(false);
        super.onDestroy();
        if (bound) {
            if (downloadService != null) {
                downloadService.setListener(null);
            }
            unbindService(serviceConn);
            bound = false;
        }
        searchExecutor.shutdownNow();
    }
}
