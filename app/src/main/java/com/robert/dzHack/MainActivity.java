package com.robert.dzHack;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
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

    private static final String PREFS_NAME = "dzHack_prefs";
    private static final String KEY_ARL = "arl_token";
    private static final String KEY_LANG = "app_lang";
    private static final String LANG_DE = "de";
    private static final String LANG_EN = "en";

    private static final String PRESET_ARL_1 =
        "931e86acbc0c8ffbde97ad26a8a5b9800223ac1d907bd9e61e0f84eefcea16a1d7534bc3cb3e53143341a579463c77bac7204acd0a52235421145f9099a42c9d4a40919d40189aee8dfbffb41995bf1af0223e98d8383de1c2467db75668993a";

    private static final String PRESET_ARL_2 =
        "c6ad52d25c78e2d9d4e7fb484adb75f1be3c1b847628274e40de75fcf4cc3741d9c174b09f4d690880e554debb4cb658e3b9f9bca70cb201db01e651c2f8e2fe95d4014603e8499d4cdfc65b3e7a7267e0ffe3523ac3233a9fb2f7e4f21e7351";

    private LinearLayout viewDownload;
    private LinearLayout viewSettings;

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
    private Button btnCopyLog;
    private Button btnClearLog;
    private LinearLayout layoutSearchResults;
    private ProgressBar progressBar;
    private TextView tvLog;

    private TextView tvSettingsTitle;
    private TextView tvArlLabel;
    private Button btnPresetArl1;
    private Button btnPresetArl2;
    private EditText etSettingsArl;
    private Button btnSaveArl;
    private TextView tvLangLabel;
    private RadioGroup rgLanguage;
    private RadioButton rbLangDe;
    private RadioButton rbLangEn;

    private ImageButton btnNavDownload;
    private ImageButton btnNavSettings;

    private String currentLang = LANG_DE;
    private String savedArl = "";
    private volatile boolean cancelRequested = false;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final DeezerClient deezerClient = new DeezerClient();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        loadPreferences();
        applyLanguageTexts();
        updateArlStatusLabel();
        updateInputModeUi();
        updateDownloadMenuUi();
        setupListeners();
        showTab(true);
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
        layoutSearchResults = findViewById(R.id.layoutSearchResults);
        progressBar = findViewById(R.id.progressBar);
        tvLog = findViewById(R.id.tvLog);

        tvSettingsTitle = findViewById(R.id.tvSettingsTitle);
        tvArlLabel = findViewById(R.id.tvArlLabel);
        btnPresetArl1 = findViewById(R.id.btnPresetArl1);
        btnPresetArl2 = findViewById(R.id.btnPresetArl2);
        etSettingsArl = findViewById(R.id.etSettingsArl);
        btnSaveArl = findViewById(R.id.btnSaveArl);
        tvLangLabel = findViewById(R.id.tvLangLabel);
        rgLanguage = findViewById(R.id.rgLanguage);
        rbLangDe = findViewById(R.id.rbLangDe);
        rbLangEn = findViewById(R.id.rbLangEn);

        btnNavDownload = findViewById(R.id.btnNavDownload);
        btnNavSettings = findViewById(R.id.btnNavSettings);
    }

    private void updateDownloadMenuUi() {
        layoutDownloadCollapsible.setVisibility(downloadMenuCollapsed ? View.GONE : View.VISIBLE);
        btnToggleDownloadMenu.setText(downloadMenuCollapsed
            ? tr("Ausklappen", "Expand")
            : tr("Einklappen", "Collapse"));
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
            || trimmed.matches("^[a-z0-9.-]+\\.[a-z]{2,}/.*$");
    }

    private void updateInputModeUi() {
        String current = etUrl.getText() != null ? etUrl.getText().toString().trim() : "";
        boolean isSearchMode = !current.isEmpty() && !looksLikeLink(current);

        layoutSearchFilters.setVisibility(isSearchMode ? View.VISIBLE : View.GONE);
        if (!isSearchMode) {
            layoutSearchResults.setVisibility(View.GONE);
            layoutSearchResults.removeAllViews();
        }
        btnStart.setText(isSearchMode
            ? tr("Suchen", "Search")
            : tr("Herunterladen", "Download"));
    }

    private void loadPreferences() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        String lang = prefs.getString(KEY_LANG, LANG_DE);
        currentLang = LANG_EN.equals(lang) ? LANG_EN : LANG_DE;

        String rawStoredArl = prefs.getString(KEY_ARL, "");
        if (rawStoredArl == null || rawStoredArl.trim().isEmpty()) {
            savedArl = PRESET_ARL_1;
            prefs.edit().putString(KEY_ARL, savedArl).apply();
        } else {
            savedArl = rawStoredArl.trim();
        }
        etSettingsArl.setText(savedArl);

        if (LANG_EN.equals(currentLang)) {
            rbLangEn.setChecked(true);
        } else {
            rbLangDe.setChecked(true);
        }
    }

    private void saveArlToPrefs(String cleanedArl) {
        savedArl = cleanedArl != null ? cleanedArl.trim() : "";
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_ARL, savedArl).apply();
        updateArlStatusLabel();
    }

    private void applyPresetArl(int presetIndex, String presetValue) {
        String cleaned = normalizeAndValidateArl(presetValue, true);
        etSettingsArl.setText(cleaned);
        saveArlToPrefs(cleaned);
        Toast.makeText(
            this,
            tr("ARL " + presetIndex + " ausgewählt und gespeichert", "ARL " + presetIndex + " selected and saved"),
            Toast.LENGTH_SHORT
        ).show();
    }

    private void saveLanguageToPrefs(String lang) {
        currentLang = LANG_EN.equals(lang) ? LANG_EN : LANG_DE;
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_LANG, currentLang).apply();
        applyLanguageTexts();
        updateArlStatusLabel();
        updateInputModeUi();
        updateDownloadMenuUi();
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
        btnCopyLog.setText(tr("Log kopieren", "Copy Log"));
        btnClearLog.setText(tr("Log löschen", "Clear Log"));

        tvSettingsTitle.setText(tr("Einstellungen", "Settings"));
        tvArlLabel.setText(tr("ARL-Token", "ARL Token"));
        btnPresetArl1.setText(tr("ARL 1 nutzen", "Use ARL 1"));
        btnPresetArl2.setText(tr("ARL 2 nutzen", "Use ARL 2"));
        etSettingsArl.setHint(tr(
            "ARL hier eingeben oder eigenen Token nutzen...",
            "Enter ARL here or use your own token..."
        ));
        btnSaveArl.setText(tr("ARL speichern", "Save ARL"));
        tvLangLabel.setText(tr("Sprache", "Language"));
        rbLangDe.setText(tr("Deutsch", "German"));
        rbLangEn.setText(tr("Englisch", "English"));

        btnNavDownload.setContentDescription(tr("Download", "Download"));
        btnNavSettings.setContentDescription(tr("Einstellungen", "Settings"));
    }

    private void updateArlStatusLabel() {
        if (savedArl == null || savedArl.isEmpty()) {
            tvArlStatus.setText(tr("ARL: Nicht gesetzt", "ARL: Not set"));
        } else {
            String sourceTag;
            if (savedArl.equals(PRESET_ARL_1)) {
                sourceTag = "[ARL 1]";
            } else if (savedArl.equals(PRESET_ARL_2)) {
                sourceTag = "[ARL 2]";
            } else {
                sourceTag = tr("[Eigener]", "[Custom]");
            }

            String preview = savedArl.length() > 12
                ? savedArl.substring(0, 6) + "..." + savedArl.substring(savedArl.length() - 6)
                : savedArl;
            tvArlStatus.setText(tr(
                "ARL: Aktiv " + sourceTag + " (" + preview + ", " + savedArl.length() + ")",
                "ARL: Active " + sourceTag + " (" + preview + ", " + savedArl.length() + ")"
            ));
        }
    }

    private void setupListeners() {
        btnNavDownload.setOnClickListener(v -> showTab(true));
        btnNavSettings.setOnClickListener(v -> showTab(false));

        btnToggleDownloadMenu.setOnClickListener(v -> {
            downloadMenuCollapsed = !downloadMenuCollapsed;
            updateDownloadMenuUi();
        });

        btnPaste.setOnClickListener(v -> pasteFromClipboard());

        etUrl.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateInputModeUi();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        btnPresetArl1.setOnClickListener(v -> applyPresetArl(1, PRESET_ARL_1));
        btnPresetArl2.setOnClickListener(v -> applyPresetArl(2, PRESET_ARL_2));

        btnSaveArl.setOnClickListener(v -> {
            String cleaned = normalizeAndValidateArl(etSettingsArl.getText().toString(), true);
            etSettingsArl.setText(cleaned);
            saveArlToPrefs(cleaned);
            Toast.makeText(this, tr("ARL gespeichert", "ARL saved"), Toast.LENGTH_SHORT).show();
        });

        rgLanguage.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.rbLangEn) {
                saveLanguageToPrefs(LANG_EN);
                Toast.makeText(this, "Language set to English", Toast.LENGTH_SHORT).show();
            } else if (checkedId == R.id.rbLangDe) {
                saveLanguageToPrefs(LANG_DE);
                Toast.makeText(this, "Sprache auf Deutsch gestellt", Toast.LENGTH_SHORT).show();
            }
        });

        btnStart.setOnClickListener(v -> {
            String current = etUrl.getText().toString().trim();
            if (!current.isEmpty() && !looksLikeLink(current)) {
                startSearchFlow(current);
            } else {
                startDownloadFlowForUrl(current, false);
            }
        });

        btnCancel.setOnClickListener(v -> {
            cancelRequested = true;
            btnCancel.setEnabled(false);
            appendLog(tr("[Abbruch] Abbruch angefordert...", "[Cancel] Cancellation requested..."));
        });

        btnCopyLog.setOnClickListener(v -> copyLogToClipboard());
        btnClearLog.setOnClickListener(v -> clearLog());
    }

    private void pasteFromClipboard() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || !clipboard.hasPrimaryClip()) {
            Toast.makeText(this, tr("Zwischenablage leer", "Clipboard empty"), Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null) {
            Toast.makeText(this, tr("Kein Text in Zwischenablage", "No text in clipboard"), Toast.LENGTH_SHORT).show();
            return;
        }
        String text = clip.getItemAt(0).getText().toString().trim();
        etUrl.setText(text);
        etUrl.setSelection(etUrl.getText().length());
        updateInputModeUi();
        Toast.makeText(this, tr("Eingefügt", "Pasted"), Toast.LENGTH_SHORT).show();
    }

    private void showTab(boolean downloadTab) {
        viewDownload.setVisibility(downloadTab ? View.VISIBLE : View.GONE);
        viewSettings.setVisibility(downloadTab ? View.GONE : View.VISIBLE);

        if (downloadTab) {
            btnNavDownload.setBackgroundResource(R.drawable.bg_nav_active);
            btnNavDownload.setColorFilter(Color.parseColor("#0B0F17"));

            btnNavSettings.setBackgroundResource(R.drawable.bg_nav_inactive);
            btnNavSettings.setColorFilter(Color.parseColor("#94A3B8"));
        } else {
            btnNavSettings.setBackgroundResource(R.drawable.bg_nav_active);
            btnNavSettings.setColorFilter(Color.parseColor("#0B0F17"));

            btnNavDownload.setBackgroundResource(R.drawable.bg_nav_inactive);
            btnNavDownload.setColorFilter(Color.parseColor("#94A3B8"));
        }
    }

    private String getLocalizedTypeLabel(String type) {
        if ("album".equals(type)) {
            return tr("Album", "Album");
        }
        if ("playlist".equals(type)) {
            return tr("Playlist", "Playlist");
        }
        return tr("Lied", "Song");
    }

    private void collapseSearchResults() {
        layoutSearchResults.setVisibility(View.GONE);
        layoutSearchResults.removeAllViews();
    }

    private void renderSearchResults(List<DeezerSearchHelper.SearchResult> results) {
        layoutSearchResults.removeAllViews();

        if (results == null || results.isEmpty()) {
            layoutSearchResults.setVisibility(View.VISIBLE);
            TextView emptyTv = new TextView(this);
            emptyTv.setText(tr("Keine Treffer gefunden.", "No results found."));
            emptyTv.setTextColor(Color.parseColor("#CBD5E1"));
            emptyTv.setPadding(6, 6, 6, 6);
            layoutSearchResults.addView(emptyTv);
            return;
        }

        layoutSearchResults.setVisibility(View.VISIBLE);
        int limit = Math.min(5, results.size());

        for (int i = 0; i < limit; i++) {
            final DeezerSearchHelper.SearchResult item = results.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(6, 6, 6, 6);

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textCol.setLayoutParams(textParams);

            TextView tvTitle = new TextView(this);
            tvTitle.setText("[" + getLocalizedTypeLabel(item.type) + "] " + item.title);
            tvTitle.setTextColor(Color.parseColor("#F0F6FC"));
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvTitle.setSingleLine(true);

            TextView tvSub = new TextView(this);
            tvSub.setText(item.subtitle);
            tvSub.setTextColor(Color.parseColor("#8B9BB4"));
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tvSub.setSingleLine(true);

            textCol.addView(tvTitle);
            textCol.addView(tvSub);

            Button btnDl = new Button(this);
            btnDl.setText(tr("Herunterladen", "Download"));
            btnDl.setTextColor(Color.parseColor("#FFFFFF"));
            btnDl.setBackgroundResource(R.drawable.bg_btn_primary);
            btnDl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            btnDl.setPadding(24, 8, 24, 8);
            btnDl.setOnClickListener(v -> {
                collapseSearchResults();
                startDownloadFlowForUrl(item.url, true);
            });

            row.addView(textCol);
            row.addView(btnDl);
            layoutSearchResults.addView(row);
        }
    }

    private void startSearchFlow(String query) {
        boolean wantTrack = cbSearchTrack.isChecked();
        boolean wantAlbum = cbSearchAlbum.isChecked();
        boolean wantPlaylist = cbSearchPlaylist.isChecked();

        appendLog("========================================");
        appendLog(tr("[Suche] Suche nach: '", "[Search] Searching for: '") + query + "'");

        btnStart.setEnabled(false);
        layoutSearchResults.setVisibility(View.VISIBLE);
        layoutSearchResults.removeAllViews();
        TextView loadingTv = new TextView(this);
        loadingTv.setText(tr("Suche läuft...", "Searching..."));
        loadingTv.setTextColor(Color.parseColor("#38BDF8"));
        loadingTv.setPadding(6, 6, 6, 6);
        layoutSearchResults.addView(loadingTv);

        executor.execute(() -> {
            try {
                List<DeezerSearchHelper.SearchResult> found = DeezerSearchHelper.search(
                    query,
                    wantTrack,
                    wantAlbum,
                    wantPlaylist
                );
                runOnUiThread(() -> {
                    appendLog(tr(
                        "[Suche] Treffer gefunden: " + found.size() + " (max. 5)",
                        "[Search] Results found: " + found.size() + " (up to 5)"
                    ));
                    renderSearchResults(found);
                    btnStart.setEnabled(true);
                });
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    appendLog(tr("[Suche-Fehler] ", "[Search Error] ") + ex.getMessage());
                    layoutSearchResults.removeAllViews();
                    TextView errTv = new TextView(this);
                    errTv.setText(tr("Suchfehler: ", "Search error: ") + ex.getMessage());
                    errTv.setTextColor(Color.parseColor("#FDA4AF"));
                    errTv.setPadding(6, 6, 6, 6);
                    layoutSearchResults.addView(errTv);
                    btnStart.setEnabled(true);
                });
            }
        });
    }

    private void copyLogToClipboard() {
        String logText = tvLog.getText() != null ? tvLog.getText().toString() : "";
        if (logText.isEmpty()) {
            Toast.makeText(this, tr("Log ist leer", "Log is empty"), Toast.LENGTH_SHORT).show();
            return;
        }

        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText("dzHack Log", logText);
            clipboard.setPrimaryClip(clip);
            Toast.makeText(this, tr("Log kopiert", "Log copied"), Toast.LENGTH_SHORT).show();
        }
    }

    private void clearLog() {
        tvLog.setText("");
        progressBar.setProgress(0);
        appendLog(tr("[Log] Gelöscht.", "[Log] Cleared."));
    }

    private String normalizeAndValidateArl(String rawArl, boolean persistIfValid) {
        if (rawArl == null) {
            return "";
        }
        String cleaned = rawArl.replaceAll("[\\r\\n\\t\\s]+", "").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (persistIfValid) {
            saveArlToPrefs(cleaned);
        }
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
        File rootDir = new File(basePublicMusicDir, "jDeemix");
        File targetDir = (subFolderName != null && !subFolderName.isEmpty())
            ? new File(rootDir, subFolderName)
            : rootDir;

        if (!targetDir.exists() && !targetDir.mkdirs()) {
            runOnUiThread(() -> appendLog(tr(
                "[Download-Warnung] Konnte Zielordner nicht anlegen: " + targetDir.getAbsolutePath(),
                "[Download-Warning] Could not create target folder: " + targetDir.getAbsolutePath()
            )));
        }
        return targetDir;
    }

    private void startDownloadFlowForUrl(String rawUrl, boolean fromSearchResult) {
        if (fromSearchResult) {
            collapseSearchResults();
        }

        appendLog("========================================");
        appendLog(tr("[Flow] Download-Flow gestartet.", "[Flow] Download flow started."));
        appendLog("[Input] URL=" + rawUrl);

        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            appendLog(tr("[Flow] Abbruch: Kein Link eingegeben.", "[Flow] Aborted: No link entered."));
            return;
        }

        cancelRequested = false;
        String arl = normalizeAndValidateArl(savedArl, false);

        btnStart.setEnabled(false);
        btnCancel.setEnabled(true);
        progressBar.setProgress(0);

        executor.execute(() -> {
            try {
                if (cancelRequested) {
                    throw new InterruptedException("Abbruch durch Nutzer");
                }

                String resolvedUrl = ShortLinkResolver.resolve(
                    rawUrl.trim(),
                    msg -> runOnUiThread(() -> appendLog(msg))
                );

                if (cancelRequested) {
                    throw new InterruptedException("Abbruch durch Nutzer");
                }

                runOnUiThread(() -> appendLog(tr("[Input] Aufgelöste URL=", "[Input] Resolved URL=") + resolvedUrl));

                LinkParser.ParsedLink parsed = LinkParser.parse(resolvedUrl);
                runOnUiThread(() -> appendLog("[Parser] type=" + parsed.type + " | id=" + parsed.id));

                if (parsed.type == null || parsed.id == null) {
                    runOnUiThread(() -> {
                        appendLog(tr("[Flow] Abbruch: Link nicht erkannt: ", "[Flow] Aborted: Link not recognized: ") + resolvedUrl);
                        btnStart.setEnabled(true);
                        btnCancel.setEnabled(false);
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
                        appendLog(tr(
                            "[Flow] Typ '" + parsed.type + "' wird nicht unterstützt.",
                            "[Flow] Type '" + parsed.type + "' is not supported."
                        ));
                        btnStart.setEnabled(true);
                        btnCancel.setEnabled(false);
                    });
                    return;
                }

                runOnUiThread(() -> appendLog(tr("[Download] Zielverzeichnis=", "[Download] Target directory=") + targetDir.getAbsolutePath()));

                if (trackIds.isEmpty()) {
                    runOnUiThread(() -> {
                        appendLog(tr(
                            "[Flow] Keine Tracks in " + parsed.type + " gefunden.",
                            "[Flow] No tracks found in " + parsed.type + "."
                        ));
                        btnStart.setEnabled(true);
                        btnCancel.setEnabled(false);
                    });
                    return;
                }

                int totalTracks = trackIds.size();
                int mediaFormat = 3;
                Map<String, byte[]> coverCache = new HashMap<>();

                for (int i = 0; i < totalTracks; i++) {
                    if (cancelRequested) {
                        final int stoppedAt = i;
                        runOnUiThread(() -> appendLog(tr(
                            "[Abbruch] Download gestoppt nach " + trackIndexCount(stoppedAt) + " Track(s).",
                            "[Cancel] Download stopped after " + trackIndexCount(stoppedAt) + " track(s)."
                        )));
                        break;
                    }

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

                        if (cancelRequested) {
                            break;
                        }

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

                        if (cancelRequested) {
                            break;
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
                        runOnUiThread(() -> appendLog(tr(
                            "[ID3] Tags" + (finalCoverBytes != null ? " + Cover" : "") + " geschrieben für: " + savedFile.getName(),
                            "[ID3] Tags" + (finalCoverBytes != null ? " + Cover" : "") + " written for: " + savedFile.getName()
                        )));
                    } catch (Exception trackEx) {
                        if (cancelRequested) {
                            break;
                        }
                        runOnUiThread(() -> appendLog(tr(
                            "[Batch-Warnung] Track " + currentTrackId + " übersprungen: " + trackEx.getMessage(),
                            "[Batch-Warning] Track " + currentTrackId + " skipped: " + trackEx.getMessage()
                        )));
                    }
                }

                final boolean wasCancelled = cancelRequested;
                runOnUiThread(() -> {
                    if (!wasCancelled) {
                        progressBar.setProgress(100);
                        appendLog(tr(
                            "[Flow] Fertig! (" + totalTracks + " Track(s) verarbeitet)",
                            "[Flow] Done! (" + totalTracks + " track(s) processed)"
                        ));
                    }
                    btnStart.setEnabled(true);
                    btnCancel.setEnabled(false);
                    cancelRequested = false;
                });
            } catch (InterruptedException intEx) {
                runOnUiThread(() -> {
                    appendLog(tr("[Abbruch] Vorgang abgebrochen.", "[Cancel] Operation cancelled."));
                    btnStart.setEnabled(true);
                    btnCancel.setEnabled(false);
                    cancelRequested = false;
                });
            } catch (Exception ex) {
                String details = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                runOnUiThread(() -> {
                    appendLog(tr("[Fehler] ", "[Error] ") + details);
                    appendLog(tr("[Flow] Abgebrochen mit Fehler.", "[Flow] Aborted with error."));
                    btnStart.setEnabled(true);
                    btnCancel.setEnabled(false);
                    cancelRequested = false;
                });
            }
        });
    }

    private int trackIndexCount(int index) {
        return Math.max(0, index);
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
        cancelRequested = true;
        executor.shutdownNow();
    }
}
