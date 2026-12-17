package com.robert.dzHack;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;

public class StreamDownloader {

    public interface ProgressCallback {
        void onProgress(int percent, String message);
    }

    private static final int BLOCK_SIZE = 2048;
    private static final String USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/79.0.3945.130 Safari/537.36";

    public static File downloadTrack(TrackItem track, File outputDir, ProgressCallback cb) throws Exception {
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            throw new IllegalStateException("Konnte Zielordner nicht erstellen: " + outputDir.getAbsolutePath());
        }

        File outFile = new File(outputDir, track.safeFileName());
        URL url = new URL(track.streamUrl);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("HTTP-Fehler beim Stream: " + code);
        }

        long totalBytes = conn.getContentLengthLong();
        byte[] blowfishKey = track.encrypted ? CryptoHelper.generateBlowfishKey(track.id) : null;

        byte[] readBuffer = new byte[8192];
        ByteArrayOutputStream pending = new ByteArrayOutputStream(BLOCK_SIZE * 2);

        long downloadedBytes = 0;
        long blockIndex = 0;
        int lastPercent = -1;

        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(outFile)) {

            int bytesRead;
            while ((bytesRead = in.read(readBuffer)) != -1) {
                pending.write(readBuffer, 0, bytesRead);
                downloadedBytes += bytesRead;

                byte[] allPending = pending.toByteArray();
                int fullBlocks = allPending.length / BLOCK_SIZE;
                int consumedBytes = fullBlocks * BLOCK_SIZE;

                for (int b = 0; b < fullBlocks; b++) {
                    int offset = b * BLOCK_SIZE;
                    byte[] block = Arrays.copyOfRange(allPending, offset, offset + BLOCK_SIZE);

                    if (track.encrypted && (blockIndex % 3 == 0)) {
                        block = CryptoHelper.decryptBlowfishChunk(blowfishKey, block);
                    }

                    out.write(block);
                    blockIndex++;
                }

                // Restbytes (< 2048) für den nächsten Durchlauf aufbewahren
                pending.reset();
                if (consumedBytes < allPending.length) {
                    pending.write(allPending, consumedBytes, allPending.length - consumedBytes);
                }

                if (totalBytes > 0 && cb != null) {
                    int percent = (int) Math.min(100, (downloadedBytes * 100) / totalBytes);
                    if (percent != lastPercent && percent % 2 == 0) {
                        lastPercent = percent;
                        cb.onProgress(percent, "Lade: " + track.safeFileName() + " (" + percent + "%)");
                    }
                }
            }

            // Verbleibende Restbytes am Stream-Ende (< 2048 Bytes) unverschlüsselt schreiben
            byte[] remainder = pending.toByteArray();
            if (remainder.length > 0) {
                out.write(remainder);
            }

            out.flush();
        } finally {
            conn.disconnect();
        }

        return outFile;
    }
}
