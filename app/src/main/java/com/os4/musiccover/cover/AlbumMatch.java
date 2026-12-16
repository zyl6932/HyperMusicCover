package com.os4.musiccover.cover;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict album-name matching that separates editions (e.g. "Speak Now" vs "Speak Now (Deluxe)"
 * vs "Speak Now (Taylor's Version)") while tolerating minor wording differences for the SAME
 * edition (e.g. "Speak Now (Deluxe)" vs "Speak Now (Deluxe Edition)" vs "Speak Now (Deluxe Package)").
 */
final class AlbumMatch {

    private AlbumMatch() {
    }

    /** Trailing "- Single" / "- EP" suffix that stores add and players often omit. */
    private static final Pattern SINGLE_EP =
            Pattern.compile("(?i)\\s*[-–—]\\s*(single|ep)\\s*$");

    /** Parenthetical / bracketed qualifier blocks. */
    private static final Pattern BRACKETS =
            Pattern.compile("[(\\[（【]([^)\\]）】]*)[)\\]）】]");

    /** Trailing dash edition qualifier like "Speak Now - Deluxe Edition". */
    private static final Pattern DASH_EDITION = Pattern.compile(
            "(?i)\\s+[-–—]\\s+((?:super\\s+)?deluxe|taylor'?s\\s+version|remaster(?:ed)?|"
                    + "live|anniversary|expanded|acoustic|instrumental|platinum|special|"
                    + "collector'?s|limited|bonus|standard|anthology|3am|til\\s+dawn|vault).*$");

    /** Filler words inside edition qualifiers that do not distinguish two editions. */
    private static final Set<String> FILLER = new HashSet<>(Arrays.asList(
            "edition", "version", "package", "ver", "ed", "album", "disc", "cd",
            "the", "with", "track", "tracks", "release", "digital", "international",
            "explicit", "clean", "standard", "audio", "music", "original"
    ));

    /**
     * Returns true when `candidateAlbum` is the same album edition as `playerAlbum`.
     * When `playerAlbum` is empty, any candidate is accepted.
     */
    static boolean matches(String candidateAlbum, String playerAlbum) {
        String pRaw = stripSingleEp(playerAlbum);
        if (MotionArt.norm(pRaw).isEmpty()) return true;
        String cRaw = stripSingleEp(candidateAlbum);
        if (MotionArt.norm(cRaw).isEmpty()) return false;

        // Fast path: exact normalized match after stripping "- Single" / "- EP".
        if (MotionArt.norm(cRaw).equals(MotionArt.norm(pRaw))) return true;

        Parsed p = parse(pRaw);
        Parsed c = parse(cRaw);
        if (p.base.isEmpty() || !p.base.equals(c.base)) return false;
        return p.tags.equals(c.tags);
    }

    static String stripSingleEp(String s) {
        return s == null ? "" : SINGLE_EP.matcher(s.trim()).replaceAll("").trim();
    }

    private static final class Parsed {
        final String base;
        final Set<String> tags;

        Parsed(String base, Set<String> tags) {
            this.base = base;
            this.tags = tags;
        }
    }

    private static Parsed parse(String raw) {
        StringBuilder qual = new StringBuilder();
        String work = raw;

        Matcher bm = BRACKETS.matcher(work);
        StringBuffer sb = new StringBuffer();
        while (bm.find()) {
            qual.append(' ').append(bm.group(1));
            bm.appendReplacement(sb, " ");
        }
        bm.appendTail(sb);
        work = sb.toString();

        Matcher dm = DASH_EDITION.matcher(work);
        if (dm.find()) {
            qual.append(' ').append(work.substring(dm.start()));
            work = work.substring(0, dm.start());
        }

        String base = MotionArt.norm(work);
        Set<String> tags = tokenizeTags(qual.toString());
        return new Parsed(base, tags);
    }

    private static Set<String> tokenizeTags(String s) {
        Set<String> out = new HashSet<>();
        if (s == null || s.trim().isEmpty()) return out;
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        // Collapse apostrophes inside words ("taylor's" -> "taylors").
        n = n.replace("'", "").replace("\u2019", "");
        String[] parts = n.split("[^\\p{L}\\p{N}]+");
        for (String p : parts) {
            if (p.isEmpty() || FILLER.contains(p)) continue;
            // Normalize "remaster" / "remastered" / "remastering" to one token.
            if (p.startsWith("remaster")) p = "remaster";
            out.add(p);
        }
        return out;
    }
}
