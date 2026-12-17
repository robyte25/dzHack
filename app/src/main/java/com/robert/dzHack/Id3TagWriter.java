package com.robert.dzHack;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public class Id3TagWriter {

    public static void writeBasicTags(File mp3File, String title, String artist, String album) throws Exception {
        writeTags(mp3File, title, artist, album, null, "image/jpeg");
    }

    public static void writeTags(
        File mp3File,
        String title,
        String artist,
        String album,
        byte[] coverBytes,
        String mimeType
    ) throws Exception {
        byte[] rawBytes = readAllBytes(mp3File);
        int audioStartOffset = findAudioStartOffset(rawBytes);

        ByteArrayOutputStream tagBody = new ByteArrayOutputStream();
        if (title != null && !title.isEmpty()) {
            tagBody.write(buildTextFrame("TIT2", title));
        }
        if (artist != null && !artist.isEmpty()) {
            tagBody.write(buildTextFrame("TPE1", artist));
        }
        if (album != null && !album.isEmpty()) {
            tagBody.write(buildTextFrame("TALB", album));
        }
        if (coverBytes != null && coverBytes.length > 0) {
            tagBody.write(buildApicFrame(coverBytes, mimeType));
        }

        byte[] framesBytes = tagBody.toByteArray();
        if (framesBytes.length == 0) {
            return;
        }

        byte[] id3Header = buildId3v23Header(framesBytes.length);

        try (FileOutputStream out = new FileOutputStream(mp3File, false)) {
            out.write(id3Header);
            out.write(framesBytes);
            out.write(rawBytes, audioStartOffset, rawBytes.length - audioStartOffset);
            out.flush();
        }
    }

    private static byte[] buildTextFrame(String frameId, String value) throws Exception {
        byte[] utf16LeBytes = value.getBytes(StandardCharsets.UTF_16LE);

        ByteArrayOutputStream textWithBom = new ByteArrayOutputStream(2 + utf16LeBytes.length);
        textWithBom.write(0xFF);
        textWithBom.write(0xFE);
        textWithBom.write(utf16LeBytes);

        byte[] encodedPayload = textWithBom.toByteArray();
        int payloadLength = 1 + encodedPayload.length;

        ByteArrayOutputStream frame = new ByteArrayOutputStream(10 + payloadLength);
        frame.write(frameId.getBytes(StandardCharsets.US_ASCII));
        frame.write(intToBigEndianBytes(payloadLength));
        frame.write(0x00);
        frame.write(0x00);
        frame.write(0x01);
        frame.write(encodedPayload);
        return frame.toByteArray();
    }

    private static byte[] buildApicFrame(byte[] imageData, String mimeType) throws Exception {
        String safeMime = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "image/jpeg";
        byte[] mimeBytes = safeMime.getBytes(StandardCharsets.ISO_8859_1);

        // APIC-Aufbau (ID3v2.3):
        // [1 Byte Text encoding: 0x00 = ISO-8859-1]
        // [MIME type + 0x00]
        // [1 Byte Picture type: 0x03 = Cover (front)]
        // [Description + 0x00 (leer für 0x00 encoding)]
        // [Bilddaten]
        ByteArrayOutputStream payload = new ByteArrayOutputStream(mimeBytes.length + imageData.length + 8);
        payload.write(0x00);
        payload.write(mimeBytes);
        payload.write(0x00);
        payload.write(0x03);
        payload.write(0x00);
        payload.write(imageData);

        byte[] payloadBytes = payload.toByteArray();

        ByteArrayOutputStream frame = new ByteArrayOutputStream(10 + payloadBytes.length);
        frame.write("APIC".getBytes(StandardCharsets.US_ASCII));
        frame.write(intToBigEndianBytes(payloadBytes.length));
        frame.write(0x00);
        frame.write(0x00);
        frame.write(payloadBytes);
        return frame.toByteArray();
    }

    private static byte[] buildId3v23Header(int tagSize) {
        byte[] header = new byte[10];
        header[0] = 'I';
        header[1] = 'D';
        header[2] = '3';
        header[3] = 0x03;
        header[4] = 0x00;
        header[5] = 0x00;

        byte[] synchsafe = toSynchsafeInt(tagSize);
        System.arraycopy(synchsafe, 0, header, 6, 4);
        return header;
    }

    private static byte[] toSynchsafeInt(int value) {
        return new byte[]{
            (byte) ((value >> 21) & 0x7F),
            (byte) ((value >> 14) & 0x7F),
            (byte) ((value >> 7) & 0x7F),
            (byte) (value & 0x7F)
        };
    }

    private static int fromSynchsafeInt(byte b0, byte b1, byte b2, byte b3) {
        return ((b0 & 0x7F) << 21)
             | ((b1 & 0x7F) << 14)
             | ((b2 & 0x7F) << 7)
             | (b3 & 0x7F);
    }

    private static byte[] intToBigEndianBytes(int value) {
        return new byte[]{
            (byte) ((value >>> 24) & 0xFF),
            (byte) ((value >>> 16) & 0xFF),
            (byte) ((value >>> 8) & 0xFF),
            (byte) (value & 0xFF)
        };
    }

    private static int findAudioStartOffset(byte[] data) {
        if (data.length >= 10
                && data[0] == 'I'
                && data[1] == 'D'
                && data[2] == '3') {
            int existingTagSize = fromSynchsafeInt(data[6], data[7], data[8], data[9]);
            int totalExistingHeader = 10 + existingTagSize;
            if (totalExistingHeader > 0 && totalExistingHeader < data.length) {
                return totalExistingHeader;
            }
        }
        return 0;
    }

    private static byte[] readAllBytes(File file) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream((int) file.length());
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] temp = new byte[8192];
            int read;
            while ((read = in.read(temp)) != -1) {
                buffer.write(temp, 0, read);
            }
        }
        return buffer.toByteArray();
    }
}
