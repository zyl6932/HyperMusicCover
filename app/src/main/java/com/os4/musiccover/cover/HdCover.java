package com.os4.musiccover.cover;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;
import com.os4.musiccover.lyrics.TrackIdentity;
import com.os4.musiccover.lyrics.TrackName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * High-resolution static cover enhancement and disk cache.
 *
 * When a music app only provides a small thumbnail bitmap (commonly 300-512px due to Binder
 * limits), CoverPush still shows it immediately for zero latency, and then notifies HdCover.
 * HdCover checks its album-keyed disk cache and, on a miss, asks HdArt (Apple Music / NetEase)
 * for a full-resolution cover, saves it to disk, puts it into the 2-slot memory cache, and
 * triggers CoverPush.pushArtAsync(true, false) to seamlessly replace the blurry cover.
 */
public final class HdCover {

    private HdCover() {
    }

    private static final String TAG = "[MCHdCover] ";
    private static final String DIR = "hdcover";
    private static final String INDEX = "index_v2.txt";
    private static final long CACHE_BYTES = 200L * 1024 * 1024;
    private static final long NONE_TTL_MS = 7L * 24 * 3600 * 1000;
    private static final long FAIL_TTL_MS = 30L * 60 * 1000;
    private static final long SETTLE_MS = 400L;

    /** Two-entry in-memory cache so AlbumArt.albumArt() never does disk I/O. */
    private static final LinkedHashMap<String, Bitmap> MEM =
            new LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > 2;
                }
            };

    private static HandlerThread sThread;
    private static Handler sWork;

    private static volatile int sGen;
    private static String sWantKey = "";
    private static String sLast = "nothing yet";

    private static synchronized Handler work() {
        if (sWork == null) {
            sThread = Gen.handlerThread("MCHdCover");
            sWork = new Handler(sThread.getLooper());
        }
        return sWork;
    }

    /** Computes the album/song cache key for a session's metadata. */
    private static String keyOf(String pkg, MediaMetadata md) {
        if (md == null) return null;
        TrackIdentity id = TrackIdentity.of(pkg, md);
        String t = id.song();
        String a = id.singer();
        if (t != null) t = TrackName.untranslated(t);
        if (a != null) a = TrackName.unaliased(a);
        if (t == null || t.trim().isEmpty()) return null;
        String album = md.getString(MediaMetadata.METADATA_KEY_ALBUM);
        return cacheKey(t, a, album);
    }

    private static String cacheKey(String title, String artist, String album) {
        String a = MotionArt.norm(MotionArt.firstArtist(artist));
        String al = MotionArt.norm(album);
        return al.isEmpty() ? "s:" + a + "|" + MotionArt.norm(title) : "a:" + a + "|" + al;
    }

    /** Main-thread safe memory lookup. Never touches disk or network. */
    static Bitmap peek(String pkg, MediaMetadata md) {
        if (!Settings.HD_COVER.on()) return null;
        String key = keyOf(pkg, md);
        if (key == null) return null;
        synchronized (MEM) {
            Bitmap b = MEM.get(key);
            return (b != null && !b.isRecycled()) ? b : null;
        }
    }

    /** Called by CoverPush whenever a cover is pushed up. Any thread. */
    public static void onCover(final Bitmap currentArt) {
        if (!Settings.HD_COVER.on() || currentArt == null) return;
        final int curLong = Math.max(currentArt.getWidth(), currentArt.getHeight());
        if (curLong >= ArtUri.hdThreshold()) return;

        final Context ctx = Main.sAppCtx;
        MediaController c = Main.watched();
        MediaMetadata md = c == null ? null : c.getMetadata();
        if (ctx == null || md == null) return;

        final String pkg = c.getPackageName();
        TrackIdentity id = TrackIdentity.of(pkg, md);
        String t = id.song();
        String a = id.singer();
        if (t != null) t = TrackName.untranslated(t);
        if (a != null) a = TrackName.unaliased(a);
        if (t == null || t.trim().isEmpty()) return;

        final String title = t;
        final String artist = a;
        final String album = md.getString(MediaMetadata.METADATA_KEY_ALBUM);
        final long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);

        Main.main().post(() -> track(ctx, pkg, title, artist, album, dur, curLong));
    }

    /** Called when cover mode leaves. Any thread. */
    static void onCoverOff() {
        Main.main().post(() -> {
            sGen++;
            sWantKey = "";
        });
    }

    /** Re-runs HD lookup for the cover currently on screen (e.g. when toggled on). Main thread. */
    public static void retry() {
        if (!Settings.HD_COVER.on() || !Main.sCoverMode) return;
        sWantKey = "";
        CoverPush.pushArtAsync(true, false);
    }

    public static void retire() {
        sGen++;
        sWantKey = "";
        synchronized (MEM) {
            MEM.clear();
        }
    }

    private static void track(Context ctx, String pkg, String title, String artist,
                              String album, long dur, int curLong) {
        if (!Settings.HD_COVER.on() || !Main.sCoverMode) return;
        if (Settings.COVER_STYLE.get().mode == CoverCardStyle.KEEP) return;

        final String key = cacheKey(title, artist, album);
        // Already upgraded in memory and sharper than what's showing.
        synchronized (MEM) {
            Bitmap b = MEM.get(key);
            if (b != null && !b.isRecycled() && Math.max(b.getWidth(), b.getHeight()) > curLong) {
                return;
            }
        }
        if (key.equals(sWantKey)) return;
        sWantKey = key;
        final int gen = ++sGen;

        Main.main().postDelayed(() -> {
            if (gen != sGen || !Main.sCoverMode || !Settings.HD_COVER.on()) return;
            work().post(() -> {
                if (gen != sGen) return;
                Bitmap hd = resolve(ctx, key, pkg, title, artist, album, dur, curLong);
                if (hd == null) return;
                synchronized (MEM) {
                    MEM.put(key, hd);
                }
                Main.main().post(() -> {
                    if (gen != sGen || !Main.sCoverMode || !Settings.HD_COVER.on()) return;
                    Xp.log(TAG + "upgrading cover to " + hd.getWidth() + "x" + hd.getHeight()
                            + " for " + key);
                    CoverPush.pushArtAsync(true, false);
                });
            });
        }, SETTLE_MS);
    }

    // ================================================================ cache & lookup

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), DIR);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    private static Bitmap resolve(Context ctx, String key, String pkg, String title,
                                  String artist, String album, long dur, int curLong) {
        String[] e = entry(ctx, key);
        long now = System.currentTimeMillis();
        if (e != null) {
            long at = parseLong(e[2]);
            if (e[1].startsWith("f:")) {
                File f = new File(dir(ctx), e[1].substring(2));
                if (f.isFile()) {
                    Bitmap cached = decodeFile(f, ArtUri.maxSide());
                    if (cached != null && Math.max(cached.getWidth(), cached.getHeight()) > curLong) {
                        f.setLastModified(now);
                        sLast = "cached " + cached.getWidth() + "x" + cached.getHeight() + " for " + key;
                        return cached;
                    }
                }
            } else if ("none".equals(e[1]) && now - at < NONE_TTL_MS) {
                sLast = "no hd cover (asked " + ((now - at) / 3600000) + "h ago) " + key;
                return null;
            } else if ("fail".equals(e[1]) && now - at < FAIL_TTL_MS) {
                sLast = "failed recently, waiting " + key;
                return null;
            }
        }

        long t0 = android.os.SystemClock.uptimeMillis();
        int target = ArtUri.maxSide();
        try {
            HdArt.Found found = HdArt.fetch(pkg, title, artist, album, dur, target, curLong);
            if (found == null || found.bitmap == null) {
                put(ctx, key, "none");
                sLast = "no hd cover for " + key + " ("
                        + (android.os.SystemClock.uptimeMillis() - t0) + "ms)";
                Xp.log(TAG + sLast);
                return null;
            }
            String name = Integer.toHexString(key.hashCode()) + "_" + Math.abs(key.length()) + ".jpg";
            File out = new File(dir(ctx), name);
            if (saveJpeg(found.bitmap, out)) {
                trim(ctx);
                put(ctx, key, "f:" + name);
            }
            sLast = "found " + found.source + " " + found.bitmap.getWidth() + "x"
                    + found.bitmap.getHeight() + " in "
                    + (android.os.SystemClock.uptimeMillis() - t0) + "ms for " + key;
            Xp.log(TAG + sLast);
            return found.bitmap;
        } catch (HdArt.Transient t) {
            put(ctx, key, "fail");
            sLast = "network failed for " + key + ": " + t.getMessage();
            Xp.log(TAG + sLast);
            return null;
        } catch (Throwable t) {
            put(ctx, key, "fail");
            sLast = "lookup failed for " + key + ": " + t;
            Xp.w(TAG + sLast);
            return null;
        }
    }

    private static Bitmap decodeFile(File f, int max) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int scale = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (scale * 2) >= max) scale *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = scale;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean saveJpeg(Bitmap b, File dst) {
        File tmp = new File(dst.getPath() + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, 92, os)) return false;
            return tmp.renameTo(dst);
        } catch (Throwable t) {
            Xp.w(TAG + "save cache failed: " + t);
            return false;
        } finally {
            tmp.delete();
        }
    }

    private static synchronized String[] entry(Context ctx, String key) {
        for (String line : readIndex(ctx)) {
            String[] p = line.split("\t");
            if (p.length == 3 && p[0].equals(key)) return p;
        }
        return null;
    }

    private static synchronized void put(Context ctx, String key, String state) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String line : readIndex(ctx)) {
            if (!line.startsWith(key + "\t")) lines.add(line);
        }
        lines.add(key + "\t" + state + "\t" + System.currentTimeMillis());
        while (lines.size() > 2000) lines.remove(0);
        try {
            File tmp = new File(dir(ctx), INDEX + ".tmp");
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(String.join("\n", lines).getBytes("UTF-8"));
            }
            tmp.renameTo(new File(dir(ctx), INDEX));
        } catch (Throwable t) {
            Xp.w(TAG + "index write: " + t);
        }
    }

    private static java.util.List<String> readIndex(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        File f = new File(dir(ctx), INDEX);
        if (!f.isFile()) return out;
        try {
            for (String l : new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8")
                    .split("\n")) {
                if (!l.isEmpty()) out.add(l);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void trim(Context ctx) {
        File[] files = dir(ctx).listFiles((d, n) -> n.endsWith(".jpg"));
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= CACHE_BYTES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= CACHE_BYTES) break;
            total -= f.length();
            f.delete();
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static String describe() {
        return "enabled=" + Settings.HD_COVER.on() + " want=" + sWantKey + " last=" + sLast;
    }
}
