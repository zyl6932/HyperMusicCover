package com.os4.musiccover.cover;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Http;
import com.os4.musiccover.Xp;
import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks up a high-resolution static album cover online (Apple Music and NetEase Cloud Music)
 * when the playing app only publishes a low-resolution thumbnail bitmap.
 *
 * Source order follows the playing app:
 * - NetEase players (com.netease.cloudmusic, MeiloX, etc.) try NetEase first, then Apple Music.
 * - Apple Music and all other players try Apple Music first, then NetEase.
 *
 * Worker thread only. Everything here blocks.
 */
public final class HdArt {

    private HdArt() {
    }

    static final String TAG = "MCHdArt";
    private static final String UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36";
    private static final String[] STOREFRONTS = {"cn", "us"};
    private static final int MAX_CANDIDATES = 5;
    private static final long DURATION_SLACK_MS = 3500L;
    private static final String NCM_SEARCH =
            "https://music.163.com/api/search/get?s=%s&type=1&limit=10";
    private static final String NCM_ALBUM_SEARCH =
            "https://music.163.com/api/search/get?s=%s&type=10&limit=10";
    private static final String NCM_ALBUM = "https://music.163.com/api/album/%s";
    private static final Pattern ALBUM_URL = Pattern.compile("/album/(?:[^/?]+/)?(\\d+)\\?i=(\\d+)");
    private static final Pattern ALBUM_PAGE_URL = Pattern.compile("/album/(?:[^/?]+/)?(\\d+)(?:[/?#]|$)");

    private static volatile java.util.concurrent.ExecutorService sPool;

    private static java.util.concurrent.ExecutorService pool() {
        java.util.concurrent.ExecutorService p = sPool;
        if (p == null) {
            synchronized (HdArt.class) {
                p = sPool;
                if (p == null) {
                    p = Gen.executor("MCHdArtNet", MAX_CANDIDATES, Thread.NORM_PRIORITY, true);
                    sPool = p;
                }
            }
        }
        return p;
    }

    static final class Found {
        final String source;
        final String url;
        final Bitmap bitmap;

        Found(String source, String url, Bitmap bitmap) {
            this.source = source;
            this.url = url;
            this.bitmap = bitmap;
        }
    }

    static final class Transient extends Exception {
        Transient(String why) {
            super(why);
        }
    }

    static boolean isNetEasePkg(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        return p.contains("netease") || p.contains("cloudmusic") || p.contains("meilox");
    }

    /**
     * Finds and downloads an HD cover larger than `minLongSide`. Returns null on a clean miss;
     * throws Transient if all attempted networks failed.
     */
    static Found fetch(String pkg, String title, String artist, String album,
                       long durationMs, int targetSide, int minLongSide) throws Transient {
        boolean ncmFirst = isNetEasePkg(pkg);
        Transient lastErr = null;
        for (int pass = 0; pass < 2; pass++) {
            boolean useNcm = ncmFirst ? (pass == 0) : (pass == 1);
            try {
                String url = useNcm
                        ? findNetEaseUrl(title, artist, album, durationMs, targetSide)
                        : findAppleUrl(title, artist, album, durationMs, targetSide);
                if (url == null) continue;
                Bitmap b = downloadBitmap(url, targetSide);
                if (b == null) continue;
                int gotLong = Math.max(b.getWidth(), b.getHeight());
                if (gotLong <= minLongSide || gotLong < 800) {
                    Xp.log("[" + TAG + "] " + (useNcm ? "ncm" : "apple") + " returned "
                            + b.getWidth() + "x" + b.getHeight() + " (not larger than "
                            + minLongSide + "), skipping");
                    b.recycle();
                    continue;
                }
                return new Found(useNcm ? "ncm" : "apple", url, b);
            } catch (Transient t) {
                lastErr = t;
            }
        }
        if (lastErr != null) throw lastErr;
        return null;
    }

    // ================================================================ Apple Music

    private static String findAppleUrl(String title, String artist, String album,
                                       long durationMs, int targetSide) throws Transient {
        boolean hasAlbum = !MotionArt.norm(AlbumMatch.stripSingleEp(album)).isEmpty();
        boolean anyAnswer = false;
        for (String cc : STOREFRONTS) {
            if (hasAlbum) {
                String albTerm = (AlbumMatch.stripSingleEp(album) + " "
                        + MotionArt.firstArtist(artist)).trim();
                String albSearch = getText("https://music.apple.com/" + cc + "/search?term="
                        + enc(albTerm), "apple album search " + cc);
                if (albSearch != null) {
                    anyAnswer = true;
                    String direct = findAppleDirectAlbumArt(albSearch, album, artist, targetSide);
                    if (direct != null) return direct;
                }
            }

            String term = hasAlbum
                    ? (title + " " + AlbumMatch.stripSingleEp(album) + " "
                            + MotionArt.firstArtist(artist)).trim()
                    : (title + " " + MotionArt.firstArtist(artist)).trim();
            if (term.isEmpty()) continue;
            String page = getText("https://music.apple.com/" + cc + "/search?term=" + enc(term),
                    "apple search " + cc);
            if (page == null) continue;
            anyAnswer = true;
            List<AppleSong> songs = parseAppleSongs(page, title, artist);
            if (songs.isEmpty() && hasAlbum) {
                String plainTerm = (title + " " + MotionArt.firstArtist(artist)).trim();
                String plainPage = getText("https://music.apple.com/" + cc + "/search?term="
                        + enc(plainTerm), "apple search plain " + cc);
                if (plainPage != null) songs = parseAppleSongs(plainPage, title, artist);
            }
            if (songs.isEmpty()) continue;

            // Fast path: when no album name is given and duration is unknown, use the top match.
            if (!hasAlbum && durationMs <= 0) {
                String direct = expandAppleTemplate(songs.get(0).artTemplate, targetSide);
                if (direct != null) return direct;
            }

            List<java.util.concurrent.Future<String>> pages = new ArrayList<>();
            int count = Math.min(songs.size(), MAX_CANDIDATES);
            for (int k = 0; k < count; k++) {
                final String url = "https://music.apple.com/" + cc + "/album/" + songs.get(k).albumId;
                final String what = "apple album " + songs.get(k).albumId;
                pages.add(pool().submit(() -> getText(url, what)));
            }
            for (int k = 0; k < count; k++) {
                AppleSong s = songs.get(k);
                String albumPage;
                try {
                    albumPage = pages.get(k).get();
                } catch (Throwable t) {
                    albumPage = null;
                }
                if (albumPage == null) continue;
                JSONArray sections = appleSections(albumPage);
                if (sections == null) continue;
                long storeMs = appleDurationOf(sections, s.songId);
                if (durationMs > 0 && storeMs > 0
                        && Math.abs(storeMs - durationMs) > DURATION_SLACK_MS) {
                    continue;
                }
                JSONObject header = appleHeader(sections);
                String albumTitle = header == null ? "" : header.optString("title", "");
                if (!AlbumMatch.matches(albumTitle, album)) continue;
                String artUrl = expandAppleTemplate(appleArtworkTemplate(header), targetSide);
                if (artUrl == null) artUrl = expandAppleTemplate(s.artTemplate, targetSide);
                if (artUrl != null) return artUrl;
            }
        }
        if (!anyAnswer) throw new Transient("apple storefronts did not answer");
        return null;
    }

    /** Direct album-item match on Apple Music's search page: exact edition + artist. */
    private static String findAppleDirectAlbumArt(String page, String album, String artist,
                                                  int targetSide) {
        JSONArray sections = appleSections(page);
        if (sections == null) return null;
        String who = MotionArt.norm(MotionArt.firstArtist(artist));
        for (int i = 0; i < sections.length(); i++) {
            JSONObject sec = sections.optJSONObject(i);
            if (sec == null) continue;
            JSONArray items = sec.optJSONArray("items");
            if (items == null) continue;
            for (int k = 0; k < items.length(); k++) {
                JSONObject it = items.optJSONObject(k);
                if (it == null) continue;
                JSONObject cd = it.optJSONObject("contentDescriptor");
                if (cd == null || !"album".equals(cd.optString("kind"))) continue;
                if (!AlbumMatch.matches(it.optString("title", ""), album)) continue;
                String by = appleSubtitleArtist(it);
                if (!who.isEmpty() && !by.isEmpty() && !MotionArt.norm(by).contains(who)
                        && !who.contains(MotionArt.norm(by))) {
                    continue;
                }
                if (!ALBUM_PAGE_URL.matcher(cd.optString("url", "")).find()) continue;
                String artUrl = expandAppleTemplate(appleArtworkTemplate(it), targetSide);
                if (artUrl != null) return artUrl;
            }
        }
        return null;
    }

    private static final class AppleSong {
        final String songId;
        final String albumId;
        final String artTemplate;

        AppleSong(String songId, String albumId, String artTemplate) {
            this.songId = songId;
            this.albumId = albumId;
            this.artTemplate = artTemplate;
        }
    }

    private static List<AppleSong> parseAppleSongs(String page, String title, String artist) {
        List<AppleSong> out = new ArrayList<>();
        JSONArray sections = appleSections(page);
        if (sections == null) return out;
        String want = MotionArt.norm(stripFeat(title));
        String who = MotionArt.norm(MotionArt.firstArtist(artist));
        for (int i = 0; i < sections.length(); i++) {
            JSONObject sec = sections.optJSONObject(i);
            if (sec == null) continue;
            JSONArray items = sec.optJSONArray("items");
            if (items == null) continue;
            for (int k = 0; k < items.length(); k++) {
                JSONObject it = items.optJSONObject(k);
                if (it == null) continue;
                JSONObject cd = it.optJSONObject("contentDescriptor");
                if (cd == null || !"song".equals(cd.optString("kind"))) continue;
                if (!want.equals(MotionArt.norm(stripFeat(it.optString("title", ""))))) continue;
                String by = appleSubtitleArtist(it);
                if (!who.isEmpty() && !by.isEmpty() && !MotionArt.norm(by).contains(who)
                        && !who.contains(MotionArt.norm(by))) {
                    continue;
                }
                Matcher m = ALBUM_URL.matcher(cd.optString("url", ""));
                if (!m.find()) continue;
                String songId = m.group(2);
                boolean dup = false;
                for (AppleSong o : out) dup |= o.songId.equals(songId);
                if (!dup) {
                    out.add(new AppleSong(songId, m.group(1), appleArtworkTemplate(it)));
                }
            }
        }
        return out;
    }

    private static String appleSubtitleArtist(JSONObject it) {
        JSONArray links = it.optJSONArray("subtitleLinks");
        if (links != null && links.length() > 0) {
            JSONObject l = links.optJSONObject(0);
            if (l != null) return l.optString("title", "");
        }
        String sub = it.optString("subtitle", "");
        int dot = sub.indexOf('·');
        return dot >= 0 ? sub.substring(dot + 1).trim() : "";
    }

    private static JSONArray appleSections(String page) {
        int a = page.indexOf("id=\"serialized-server-data\">");
        if (a < 0) return null;
        a = page.indexOf('>', a) + 1;
        int b = page.indexOf("</script>", a);
        if (b < 0) return null;
        try {
            JSONObject root = new JSONObject(page.substring(a, b));
            return root.getJSONArray("data").getJSONObject(0).getJSONObject("data")
                    .getJSONArray("sections");
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject appleHeader(JSONArray sections) {
        for (int i = 0; i < sections.length(); i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s != null && s.optString("id").startsWith("album-detail-header")) {
                JSONArray items = s.optJSONArray("items");
                return items == null ? null : items.optJSONObject(0);
            }
        }
        return null;
    }

    private static String appleArtworkTemplate(JSONObject obj) {
        if (obj == null) return null;
        JSONObject art = obj.optJSONObject("artwork");
        if (art == null) return null;
        JSONObject dict = art.optJSONObject("dictionary");
        if (dict != null) {
            String u = dict.optString("url", null);
            if (u != null && !u.isEmpty()) return u;
        }
        String u = art.optString("template", null);
        if (u != null && !u.isEmpty()) return u;
        return art.optString("url", null);
    }

    private static String expandAppleTemplate(String tpl, int size) {
        if (tpl == null || tpl.isEmpty()) return null;
        String u = tpl
                .replace("{w}", String.valueOf(size))
                .replace("{h}", String.valueOf(size))
                .replace("{c}", "bb")
                .replace("{f}", "jpg");
        if (u.startsWith("http://")) u = "https://" + u.substring("http://".length());
        return u.startsWith("https://") ? u : null;
    }

    private static long appleDurationOf(JSONArray sections, String songId) {
        for (int i = 0; i < sections.length(); i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s == null || !s.optString("id").startsWith("track-list")) continue;
            JSONArray items = s.optJSONArray("items");
            if (items == null) continue;
            for (int k = 0; k < items.length(); k++) {
                JSONObject it = items.optJSONObject(k);
                JSONObject cd = it == null ? null : it.optJSONObject("contentDescriptor");
                JSONObject ids = cd == null ? null : cd.optJSONObject("identifiers");
                if (ids != null && songId.equals(ids.optString("storeAdamID"))) {
                    return it.optLong("duration", 0L);
                }
            }
        }
        return 0L;
    }

    // ================================================================ NetEase Cloud Music

    private static String findNetEaseUrl(String title, String artist, String album,
                                         long durationMs, int targetSide) throws Transient {
        boolean hasAlbum = !MotionArt.norm(AlbumMatch.stripSingleEp(album)).isEmpty();
        String who = MotionArt.norm(MotionArt.firstArtist(artist));

        // Pass 1: direct album search (type=10) when player provided an album name.
        if (hasAlbum) {
            String albTerm = (AlbumMatch.stripSingleEp(album) + " "
                    + MotionArt.firstArtist(artist)).trim();
            String albSearchJson = getNcm(String.format(NCM_ALBUM_SEARCH, enc(albTerm)));
            if (albSearchJson != null) {
                try {
                    JSONObject result = new JSONObject(albSearchJson).optJSONObject("result");
                    JSONArray albums = result == null ? null : result.optJSONArray("albums");
                    if (albums != null) {
                        for (int i = 0; i < albums.length(); i++) {
                            JSONObject alb = albums.optJSONObject(i);
                            if (alb == null) continue;
                            if (!AlbumMatch.matches(alb.optString("name", ""), album)) continue;
                            if (!who.isEmpty() && !ncmAlbumArtistMatches(alb, who)) continue;
                            String pic = normalizeNcmPic(alb.optString("picUrl", null), targetSide);
                            if (pic != null) return pic;
                            long albumId = alb.optLong("id", -1L);
                            if (albumId > 0) {
                                String byId = fetchNcmAlbumPic(albumId, targetSide);
                                if (byId != null) return byId;
                            }
                        }
                    }
                } catch (Throwable t) {
                    Xp.log("[" + TAG + "] ncm album search parse failed: " + t);
                }
            }
        }

        // Pass 2: song search (type=1), strictly requiring AlbumMatch when album is known.
        String term = hasAlbum
                ? (title + " " + AlbumMatch.stripSingleEp(album) + " "
                        + MotionArt.firstArtist(artist)).trim()
                : (title + " " + MotionArt.firstArtist(artist)).trim();
        if (term.isEmpty()) return null;
        String json = getNcm(String.format(NCM_SEARCH, enc(term)));
        if (json == null) throw new Transient("ncm search failed");
        try {
            JSONArray songs = ncmSongsOf(json);
            if ((songs == null || songs.length() == 0) && hasAlbum) {
                String plain = (title + " " + MotionArt.firstArtist(artist)).trim();
                String plainJson = getNcm(String.format(NCM_SEARCH, enc(plain)));
                if (plainJson != null) songs = ncmSongsOf(plainJson);
            }
            if (songs == null || songs.length() == 0) return null;

            String want = MotionArt.norm(stripFeat(title));
            long chosenAlbumId = -1L;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject s = songs.optJSONObject(i);
                if (s == null) continue;
                String sName = s.optString("name", "");
                if (!want.equals(MotionArt.norm(stripFeat(sName)))) continue;
                if (!who.isEmpty() && !ncmArtistMatches(s.optJSONArray("artists"), who)) continue;
                long sDur = s.optLong("duration", 0L);
                if (durationMs > 0 && sDur > 0 && Math.abs(sDur - durationMs) > DURATION_SLACK_MS) {
                    continue;
                }
                JSONObject alb = s.optJSONObject("album");
                if (alb == null) continue;
                long albumId = alb.optLong("id", -1L);
                if (albumId <= 0) continue;
                if (!AlbumMatch.matches(alb.optString("name", ""), album)) continue;
                chosenAlbumId = albumId;
                break;
            }
            if (chosenAlbumId <= 0) return null;
            return fetchNcmAlbumPic(chosenAlbumId, targetSide);
        } catch (Transient t) {
            throw t;
        } catch (Throwable t) {
            Xp.log("[" + TAG + "] ncm parse failed: " + t);
            return null;
        }
    }

    private static JSONArray ncmSongsOf(String json) throws Exception {
        JSONObject result = new JSONObject(json).optJSONObject("result");
        return result == null ? null : result.optJSONArray("songs");
    }

    private static String fetchNcmAlbumPic(long albumId, int targetSide) throws Transient {
        String albJson = getNcm(String.format(NCM_ALBUM, albumId));
        if (albJson == null) throw new Transient("ncm album failed");
        try {
            JSONObject albObj = new JSONObject(albJson).optJSONObject("album");
            String picUrl = albObj == null ? null : albObj.optString("picUrl", null);
            return normalizeNcmPic(picUrl, targetSide);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String normalizeNcmPic(String picUrl, int targetSide) {
        if (picUrl == null || picUrl.isEmpty()) return null;
        if (picUrl.startsWith("http://")) {
            picUrl = "https://" + picUrl.substring("http://".length());
        }
        if (!picUrl.startsWith("https://")) return null;
        if (picUrl.contains("music.126.net") && picUrl.indexOf('?') < 0) {
            picUrl += "?param=" + targetSide + "y" + targetSide;
        }
        return picUrl;
    }

    private static boolean ncmAlbumArtistMatches(JSONObject alb, String who) {
        JSONObject a = alb.optJSONObject("artist");
        if (a != null) {
            String n = MotionArt.norm(a.optString("name", ""));
            if (!n.isEmpty() && (n.contains(who) || who.contains(n))) return true;
        }
        JSONArray artists = alb.optJSONArray("artists");
        return artists != null && artists.length() > 0 && ncmArtistMatches(artists, who);
    }

    private static boolean ncmArtistMatches(JSONArray artists, String who) {
        if (artists == null || artists.length() == 0) return true;
        for (int i = 0; i < artists.length(); i++) {
            JSONObject a = artists.optJSONObject(i);
            if (a == null) continue;
            String n = MotionArt.norm(a.optString("name", ""));
            if (!n.isEmpty() && (n.contains(who) || who.contains(n))) return true;
        }
        return false;
    }

    // ================================================================ network & helpers

    private static Bitmap downloadBitmap(String url, int targetSide) throws Transient {
        Http.Raw r = Http.request(url, TAG, null, "User-Agent", UA);
        if (r == null || r.body == null) {
            // If NetEase rejected ?param=, retry plain URL once.
            int q = url.indexOf("?param=");
            if (q > 0) {
                r = Http.request(url.substring(0, q), TAG, null, "User-Agent", UA);
            }
        }
        if (r == null || r.body == null) {
            if (r != null && r.code == 0) throw new Transient("network error downloading cover");
            return null;
        }
        return ArtUri.decodeBytes(r.body, targetSide);
    }

    private static String getText(String url, String what) {
        Http.Raw r = Http.request(url, TAG, null, "User-Agent", UA);
        if (r == null || r.body == null) {
            Xp.log("[" + TAG + "] " + what + ": HTTP " + (r == null ? 0 : r.code));
            return null;
        }
        try {
            return new String(r.body, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String getNcm(String url) {
        Http.Raw r = Http.request(url, TAG, null,
                "User-Agent", UA,
                "Referer", "https://music.163.com/");
        if (r == null || r.body == null) return null;
        try {
            return new String(r.body, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String stripFeat(String s) {
        return s == null ? "" : s.replaceAll("(?i)\\s*[(\\[（【](feat\\.?|ft\\.|with)\\s[^)\\]）】]*[)\\]）】]", "");
    }

    private static String stripEdition(String s) {
        return s == null ? "" : s.replaceAll("(?i)\\s+-\\s+(single|ep)$", "");
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            return s;
        }
    }
}
