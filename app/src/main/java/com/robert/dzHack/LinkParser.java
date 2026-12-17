package com.robert.dzHack;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LinkParser {

    public static class ParsedLink {
        public final String url;
        public final String type;
        public final String id;

        public ParsedLink(String url, String type, String id) {
            this.url = url;
            this.type = type;
            this.id = id;
        }
    }

    public static ParsedLink parse(String rawUrl) {
        if (rawUrl == null) {
            return new ParsedLink("", null, null);
        }

        String link = rawUrl.trim();
        int qIdx = link.indexOf('?');
        if (qIdx != -1) link = link.substring(0, qIdx);

        int ampIdx = link.indexOf('&');
        if (ampIdx != -1) link = link.substring(0, ampIdx);

        if (link.endsWith("/")) {
            link = link.substring(0, link.length() - 1);
        }

        if (!link.contains("deezer")) {
            return new ParsedLink(link, null, null);
        }

        String[][] rules = {
            {"track", "/track/([^/]+)"},
            {"playlist", "/playlist/(\\d+)"},
            {"album", "/album/([^/]+)"},
            {"artist_top", "/artist/(\\d+)/top_track"},
            {"artist_discography", "/artist/(\\d+)/discography"},
            {"artist", "/artist/(\\d+)"}
        };

        for (String[] rule : rules) {
            Matcher matcher = Pattern.compile(rule[1]).matcher(link);
            if (matcher.find()) {
                return new ParsedLink(link, rule[0], matcher.group(1));
            }
        }

        return new ParsedLink(link, null, null);
    }
}
