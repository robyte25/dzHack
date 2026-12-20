package com.robert.dzHack;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import androidx.annotation.Nullable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShareReceiverActivity extends Activity {

    private static final String PREFS_NAME = "dzHack_prefs";
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String sharedUrl = extractUrlFromIntent(getIntent());
        if (sharedUrl != null && !sharedUrl.isEmpty()) {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String arl = prefs.getString("arl_token", "");
            String lang = prefs.getString("app_lang", "de");
            String treeUri = prefs.getString("download_tree_uri", "");

            Intent serviceIntent = new Intent(this, DownloadForegroundService.class);
            serviceIntent.setAction(DownloadForegroundService.ACTION_ENQUEUE);
            serviceIntent.putExtra(DownloadForegroundService.EXTRA_URL, sharedUrl);
            serviceIntent.putExtra(DownloadForegroundService.EXTRA_ARL, arl);
            serviceIntent.putExtra(DownloadForegroundService.EXTRA_LANG, lang);
            serviceIntent.putExtra(DownloadForegroundService.EXTRA_TREE_URI, treeUri);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }

            String msg = "en".equals(lang)
                ? "Added to dzHack queue"
                : "Zur dzHack-Warteschlange hinzugefügt";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "Kein Link gefunden", Toast.LENGTH_SHORT).show();
        }

        finish();
        overridePendingTransition(0, 0);
    }

    @Nullable
    private String extractUrlFromIntent(@Nullable Intent intent) {
        if (intent == null) {
            return null;
        }
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null || text.trim().isEmpty()) {
            text = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        }
        if (text == null) {
            return null;
        }
        Matcher m = URL_PATTERN.matcher(text.trim());
        if (m.find()) {
            String url = m.group();
            return url.replaceAll("[)>\\],.]+$", "");
        }
        String trimmed = text.trim();
        return trimmed.startsWith("spotify:") ? trimmed : null;
    }
}
