package com.robert.dzHack;

public class TrackItem {
    public final String id;
    public final String title;
    public final String artist;
    public final String album;
    public final String streamUrl;
    public final boolean encrypted;

    public TrackItem(String id, String title, String artist, String album, String streamUrl, boolean encrypted) {
        this.id = id;
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.streamUrl = streamUrl;
        this.encrypted = encrypted;
    }

    public String safeFileName() {
        String raw = artist + " - " + title;
        return raw.replaceAll("[\\\\/:*?\"<>|]", "_").trim() + ".mp3";
    }
}
