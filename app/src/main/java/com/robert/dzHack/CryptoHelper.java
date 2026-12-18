package com.robert.dzHack;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class CryptoHelper {

    private static final String BLOWFISH_SECRET = "g4el58wc0zvf9na1";
    private static final byte[] BLOWFISH_IV = new byte[]{
        0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07
    };
    private static final String STREAM_PATH_AES_KEY = "jo6aey6haid2Teih";

    public interface ByteProgressCallback {
        void onBytes(int bytesRead) throws Exception;
    }

    public static String md5Hex(String text) throws Exception {
        return md5HexBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String md5HexBytes(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static byte[] generateBlowfishKey(String trackId) throws Exception {
        String idMd5 = md5Hex(trackId);
        byte[] key = new byte[16];
        for (int i = 0; i < 16; i++) {
            int xorVal = idMd5.charAt(i) ^ idMd5.charAt(i + 16) ^ BLOWFISH_SECRET.charAt(i);
            key[i] = (byte) xorVal;
        }
        return key;
    }

    public static byte[] decryptBlowfishChunk(byte[] key, byte[] data) throws Exception {
        SecretKeySpec keySpec = new SecretKeySpec(key, "Blowfish");
        IvParameterSpec ivSpec = new IvParameterSpec(BLOWFISH_IV);
        Cipher cipher = Cipher.getInstance("Blowfish/CBC/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
        return cipher.doFinal(data);
    }

    public static boolean decryptDeezerStream(
        String trackId,
        InputStream in,
        OutputStream out,
        ByteProgressCallback callback
    ) throws Exception {
        byte[] key = generateBlowfishKey(trackId);
        byte[] chunk = new byte[2048];
        long chunkIndex = 0L;

        while (true) {
            int totalRead = 0;
            while (totalRead < chunk.length) {
                int r = in.read(chunk, totalRead, chunk.length - totalRead);
                if (r == -1) {
                    break;
                }
                totalRead += r;
            }

            if (totalRead == 0) {
                break;
            }

            if (totalRead == 2048 && (chunkIndex % 3L == 0L)) {
                byte[] decrypted = decryptBlowfishChunk(key, chunk);
                out.write(decrypted, 0, decrypted.length);
            } else {
                out.write(chunk, 0, totalRead);
            }

            chunkIndex++;
            if (callback != null) {
                callback.onBytes(totalRead);
            }
        }

        out.flush();
        return chunkIndex > 0L;
    }

    public static String aesEcbEncryptHex(byte[] plainBytes) throws Exception {
        int padLen = 16 - (plainBytes.length % 16);
        byte[] padded = new byte[plainBytes.length + padLen];
        System.arraycopy(plainBytes, 0, padded, 0, plainBytes.length);
        for (int i = plainBytes.length; i < padded.length; i++) {
            padded[i] = (byte) '.';
        }

        SecretKeySpec keySpec = new SecretKeySpec(
            STREAM_PATH_AES_KEY.getBytes(StandardCharsets.UTF_8),
            "AES"
        );
        Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keySpec);
        byte[] encrypted = cipher.doFinal(padded);

        StringBuilder hex = new StringBuilder(encrypted.length * 2);
        for (byte b : encrypted) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
