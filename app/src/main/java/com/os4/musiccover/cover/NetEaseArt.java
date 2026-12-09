package com.os4.musiccover.cover;

import android.app.Application;
import android.app.Instrumentation;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.os.Bundle;

import com.os4.musiccover.Xp;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;

/**
 * Publishes NetEase Cloud Music's original artwork URL on its MediaSession metadata.
 *
 * Hooks MusicInfo.getAlbumCoverUrl() via Application.getClassLoader() after Tinker replaces
 * the initial ClassLoader, and writes the URL into MediaSession.setMetadata() under KEY_ART_URI.
 */
public final class NetEaseArt {
    public static final String PKG = "com.netease.cloudmusic";
    // Private key so SystemUI's media card keeps using the session bitmap instead of fetching
    // NetEase's cleartext http:// URL.
    public static final String KEY_ART_URI = "com.os4.musiccover.ART_URI";
    private static final String TAG = "MCNcm: ";
    private static final int CACHE_MAX = 256;

    private static final LinkedHashMap<String, String> BY_ID = lru();
    private static final LinkedHashMap<String, String> BY_TITLE = lru();

    private static final AtomicBoolean sMusicInfoHooked = new AtomicBoolean(false);
    private static volatile Method sFilterId;
    private static volatile Method sRawId;
    private static volatile Method sMusicName;
    private static volatile String sLastLoggedUrl;
    private static volatile int sLoggedErrors;

    private NetEaseArt() {
    }

    private static LinkedHashMap<String, String> lru() {
        return new LinkedHashMap<String, String>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > CACHE_MAX;
            }
        };
    }

    public static void handle(ClassLoader cl) {
        sMusicInfoHooked.set(false);
        hookSetMetadata();

        Application app = currentApplication();
        if (app != null) {
            hookMusicInfo(app.getClassLoader());
            return;
        }

        // Wait until Application.onCreate finishes so Tinker has already swapped the ClassLoader.
        try {
            Method callOnCreate = Instrumentation.class.getDeclaredMethod(
                    "callApplicationOnCreate", Application.class);
            Xp.hook("ncm.art.app_create", callOnCreate, (XposedInterface.Hooker) chain -> {
                Object out = chain.proceed();
                List<Object> args = chain.getArgs();
                if (args != null && !args.isEmpty() && args.get(0) instanceof Application) {
                    hookMusicInfo(((Application) args.get(0)).getClassLoader());
                }
                return out;
            });
        } catch (Throwable t) {
            Xp.w(TAG + "callApplicationOnCreate hook failed, falling back to initial loader: " + t);
            hookMusicInfo(cl);
        }
    }

    private static void hookSetMetadata() {
        try {
            Method setMetadata = MediaSession.class.getDeclaredMethod(
                    "setMetadata", MediaMetadata.class);
            Xp.hook("ncm.art.set_metadata", setMetadata, (XposedInterface.Hooker) chain -> {
                try {
                    attachUri(chain.getArgs());
                } catch (Throwable t) {
                    if (sLoggedErrors < 3) {
                        sLoggedErrors++;
                        Xp.w(TAG + "attachUri failed: " + t);
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Xp.w(TAG + "MediaSession.setMetadata hook failed: " + t);
        }
    }

    private static void hookMusicInfo(ClassLoader cl) {
        if (cl == null || !sMusicInfoHooked.compareAndSet(false, true)) return;
        Class<?> infoCls;
        Method coverUrl;
        try {
            infoCls = cl.loadClass(String.join(".", PKG, "meta", "MusicInfo"));
            coverUrl = infoCls.getMethod("getAlbumCoverUrl");
            coverUrl.setAccessible(true);
        } catch (Throwable t) {
            sMusicInfoHooked.set(false);
            Xp.log(TAG + "MusicInfo.getAlbumCoverUrl lookup failed: " + t);
            return;
        }
        sFilterId = optionalMethod(infoCls, "getFilterMusicId");
        sRawId = optionalMethod(infoCls, "getId");
        sMusicName = optionalMethod(infoCls, "getMusicName");

        try {
            Xp.hook("ncm.art.cover_url", coverUrl, (XposedInterface.Hooker) chain -> {
                Object out = chain.proceed();
                if (out instanceof String) {
                    try {
                        record(chain.getThisObject(), (String) out);
                    } catch (Throwable ignored) {
                    }
                }
                return out;
            });
            Xp.log(TAG + "MusicInfo.getAlbumCoverUrl hooked via " + cl.getClass().getSimpleName());
        } catch (Throwable t) {
            sMusicInfoHooked.set(false);
            Xp.w(TAG + "MusicInfo.getAlbumCoverUrl hook failed: " + t);
        }
    }

    private static Application currentApplication() {
        try {
            Class<?> at = Class.forName(
                    String.join(".", "android", "app", "ActivityThread"));
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Application ? (Application) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void record(Object music, String rawUrl) {
        if (music == null) return;
        String url = cleanCoverUrl(rawUrl);
        if (url == null) return;
        String filterId = invokeId(sFilterId, music);
        String rawId = invokeId(sRawId, music);
        String name = invokeString(sMusicName, music);
        remember(filterId, rawId, name, url);
    }

    private static void remember(String filterId, String rawId, String musicName, String url) {
        if (url == null || url.isEmpty()) return;
        synchronized (BY_ID) {
            if (filterId != null) BY_ID.put(filterId, url);
            if (rawId != null) BY_ID.put(rawId, url);
            if (musicName != null && !musicName.isEmpty()) BY_TITLE.put(musicName, url);
        }
    }

    // When a valid MEDIA_ID is present, only match by ID so different songs sharing a title never
    // receive each other's cover. Title lookup is used only when no valid ID is provided.
    private static String lookup(String mediaId, String title) {
        String id = validId(mediaId);
        synchronized (BY_ID) {
            if (id != null) return BY_ID.get(id);
            if (title != null && !title.isEmpty()) {
                String exact = BY_TITLE.get(title);
                if (exact != null) return exact;
                // NetEase appends translated titles as "Title (译名)" in METADATA_KEY_TITLE.
                String bestUrl = null;
                int bestLen = -1;
                for (Map.Entry<String, String> e : BY_TITLE.entrySet()) {
                    String base = e.getKey();
                    if (base.length() >= bestLen && title.startsWith(base)
                            && isTranslatedSuffix(title, base.length())) {
                        bestLen = base.length();
                        bestUrl = e.getValue();
                    }
                }
                return bestUrl;
            }
            return null;
        }
    }

    private static String validId(String id) {
        if (id == null) return null;
        String s = id.trim();
        if (s.isEmpty() || "0".equals(s) || "-1".equals(s)) return null;
        return s;
    }

    private static boolean isTranslatedSuffix(String title, int baseLen) {
        int i = baseLen;
        while (i < title.length() && title.charAt(i) == ' ') i++;
        if (i >= title.length()) return false;
        char c = title.charAt(i);
        return c == '(' || c == '\uFF08';
    }

    private static void attachUri(List<Object> args) {
        if (args == null || args.isEmpty() || !(args.get(0) instanceof MediaMetadata)) {
            return;
        }
        MediaMetadata md = (MediaMetadata) args.get(0);
        // Write into mBundle in place to avoid copying the session bitmap through Builder.
        Bundle bundle = (Bundle) Xp.getObjectField(md, "mBundle");
        if (bundle == null) return;

        String mediaId = md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        String title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
        String url = lookup(mediaId, title);
        if (url == null) {
            bundle.remove(KEY_ART_URI);
            return;
        }
        bundle.putString(KEY_ART_URI, url);
        if (!url.equals(sLastLoggedUrl)) {
            sLastLoggedUrl = url;
            Xp.log(TAG + "attached artwork URI for \"" + title + "\"");
        }
    }

    // Strip NetEase CDN's param= resize query so ArtUri fetches a larger image.
    private static String cleanCoverUrl(String raw) {
        if (raw == null) return null;
        String u = raw.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null;
        int q = u.indexOf('?');
        if (q >= 0 && u.contains("music.126.net")) {
            String base = u.substring(0, q);
            String query = u.substring(q + 1);
            String[] parts = query.split("&");
            StringBuilder kept = new StringBuilder();
            for (String p : parts) {
                if (p.isEmpty() || p.startsWith("param=")) continue;
                if (kept.length() > 0) kept.append('&');
                kept.append(p);
            }
            return kept.length() == 0 ? base : base + "?" + kept;
        }
        return u;
    }

    private static Method optionalMethod(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String invokeId(Method m, Object target) {
        if (m == null) return null;
        try {
            Object v = m.invoke(target);
            if (v instanceof Number) {
                long id = ((Number) v).longValue();
                return id > 0L ? Long.toString(id) : null;
            }
            return v instanceof String ? validId((String) v) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String invokeString(Method m, Object target) {
        if (m == null) return null;
        try {
            Object v = m.invoke(target);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
