package com.os4.musiccover.cover;
import com.os4.musiccover.Http;
import com.os4.musiccover.Main;
import com.os4.musiccover.Xp;
import com.os4.musiccover.Gen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * The picture behind a session's artwork URI - the art a player publishes instead of, or before,
 * putting the bitmap into its metadata.
 *
 * Two measured things made this worth having (2026-10-08, MeiloX, com.neoruaa.meilox):
 *
 * SystemUI cannot read a cleartext URL at all. MeiloX publishes http://p1|p2.music.126.net/...
 * and every read of it failed - "Cleartext HTTP traffic to p2.music.126.net not permitted" -
 * 207 attempts in one day's log, not one of them arriving, which also took the whole
 * press-prediction prefetch down with it. The same path over https serves the same picture (200,
 * 776KB for the full one; NetEase's own ?param= takes it to 142KB), so the scheme is rewritten
 * here rather than asking a player to change it.
 *
 * And what we fell back to was worse than no picture. With no bitmap in the session the cover
 * went to the media card's thumbnail, which in that moment is often the card's own empty art:
 * all four pushes taken from a 192x192 thumbnail that day composed to a pure black tint
 * (#ff000000, against real colours on the other thirty-nine), and a later track that read the
 * same stub was dismissed as "same artwork as the last track" and never pushed at all.
 *
 * So: one GET, decoded no larger than the compose ever needs, cached by URL, and asked for in
 * the background so that no caller has to wait on it. AlbumArt.albumArt() takes the copy when - and
 * only when - the session has no bitmap of its own, which keeps the rule that a player that does
 * hand over a bitmap never has anything here touch it.
 */
public final class ArtUri {

    private ArtUri() {
    }

    private static final String TAG = "[MCArt] ";
    private static final String DISK_DIR = "arturi";
    private static final long DISK_BYTES = 128L * 1024 * 1024;
    private static final long MAX_DISK_FILE_BYTES = 16L * 1024 * 1024;
    private static final long DEAD_MIN_MS = 5_000L;
    private static final long DEAD_MAX_MS = 60_000L;
    private static final Object DISK_LOCK = new Object();

    interface Ready {
        void onReady(Bitmap art);
    }

    /**
     * The widest side a cover is ever needed at. The compose scales to the screen (1220 here) and
     * NetEase serves 1200 when asked, so this bounds a hostile or unusual original without ever
     * touching what a player actually hands over.
     */
    private static final int MAX = 1400;

    /**
     * How long the card thumbnail stays out of the way while a URI is being read.
     *
     * The retry chain is fourteen tries 120ms apart, so six of them is ~700ms: enough for a cold
     * fetch (164ms for the same job on this device) and short enough that the chain still has
     * tries left when the read fails and the card has to answer instead.
     */
    private static final long WAIT_MS = 700L;

    /** Decoded artwork by the URL it came from. Two entries: what is playing, and what just was. */
    private static final java.util.LinkedHashMap<String, Bitmap> CACHE =
            new java.util.LinkedHashMap<String, Bitmap>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> eldest) {
                    // Evicted, not recycled: Prefetch may hold the same instance, and its eviction
                    // does not recycle either. The collector takes it when both have let go.
                    return size() > 2;
                }
            };

    /** When each URL was asked for, so waiting() has something to measure. Bounded below. */
    private static final java.util.LinkedHashMap<String, Long> ASKED =
            new java.util.LinkedHashMap<>();

    /** URLs a read is in flight for. Cleared when it lands or fails, so nothing is asked twice. */
    private static final java.util.HashSet<String> INFLIGHT = new java.util.HashSet<>();

    /** Optional callbacks run on the worker once an in-flight read succeeds. */
    private static final java.util.HashMap<String, java.util.ArrayList<Ready>> WAITERS =
            new java.util.HashMap<>();

    /**
     * Failed URLs, with {retryAtMs, delayMs} per URL. Consecutive failures back off from
     * DEAD_MIN_MS to DEAD_MAX_MS; a success clears the entry.
     */
    private static final java.util.LinkedHashMap<String, long[]> DEAD =
            new java.util.LinkedHashMap<>();

    private static Handler sWork;

    private static synchronized Handler work() {
        if (sWork == null) {
            HandlerThread t = Gen.handlerThread("mc-art", Process.THREAD_PRIORITY_BACKGROUND);
            sWork = new Handler(t.getLooper()) {
                @Override
                public void dispatchMessage(android.os.Message msg) {
                    if (Gen.live()) super.dispatchMessage(msg);
                }
            };
        }
        return sWork;
    }

    /**
     * The URL to actually ask for: the one the player published, with the scheme forced to https
     * and - for NetEase's CDN, which has no other way to say it - the size put in the query. Null
     * for anything this does not read, which includes content:// and file:// artwork: those have
     * their own reader in Prefetch and never needed a scheme fixing.
     */
    static String readable(String uri) {
        String u = httpsOnly(uri);
        if (u == null) return null;
        if (u.contains("music.126.net") && u.indexOf('?') < 0) u += "?param=" + MAX + "y" + MAX;
        return u;
    }

    /** The player's own URL with the scheme changed, and nothing else. Null if it is not a URL. */
    private static String httpsOnly(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        if (uri.startsWith("http://")) return "https://" + uri.substring("http://".length());
        return uri.startsWith("https://") ? uri : null;
    }

    /**
     * The picture, now. Runs on the caller's thread - only Prefetch's worker and mc-art call it -
     * and answers null rather than throwing, like every other read in this module.
     */
    static Bitmap fetch(String uri) {
        String url = readable(uri);
        if (url == null) return null;
        long t0 = SystemClock.uptimeMillis();
        File disk = diskFile(url);
        long[] meta = new long[2];
        byte[] cached = readDisk(disk, meta);
        if (cached != null) {
            Bitmap b = decode(cached);
            if (b != null) {
                synchronized (DISK_LOCK) {
                    disk.setLastModified(System.currentTimeMillis());
                }
                Xp.log(TAG + b.getWidth() + "x" + b.getHeight() + " in "
                        + (SystemClock.uptimeMillis() - t0) + "ms (disk) from " + url);
                return b;
            }
            synchronized (DISK_LOCK) {
                if (disk.length() == meta[0] && disk.lastModified() == meta[1]) {
                    disk.delete();
                }
            }
        }
        String plain = httpsOnly(uri);
        Http.Raw reply = Http.request(url, "MCArt", null);
        byte[] body = reply == null ? null : reply.body;
        Bitmap b = decode(body);
        if (b == null && !url.equals(plain) && reply != null && reply.code > 0) {
            // Only the size this added was a guess about somebody else's server, and a path that
            // does not take it answers 404 rather than the picture. Asking again without it is
            // worth one request; asking again over the scheme is not, because that one the
            // platform refuses before it leaves the phone.
            reply = Http.request(plain, "MCArt", null);
            body = reply == null ? null : reply.body;
            b = decode(body);
        }
        if (b == null) {
            Xp.log(TAG + "nothing readable at " + uri);
            return null;
        }
        writeDisk(disk, body);
        Xp.log(TAG + b.getWidth() + "x" + b.getHeight() + " in "
                + (SystemClock.uptimeMillis() - t0) + "ms from " + url);
        return b;
    }

    /** Decodes no larger than MAX on the long side: the full 1.6MB original is 16MB of pixels. */
    private static Bitmap decode(byte[] jpg) {
        if (jpg == null || jpg.length == 0) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpg, 0, jpg.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int scale = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (scale * 2) >= MAX) scale *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = scale;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(jpg, 0, jpg.length, o);
        } catch (Throwable t) {
            Xp.log(TAG + "could not decode " + jpg.length + " bytes: " + t);
            return null;
        }
    }

    private static File diskFile(String url) {
        Context ctx = Main.sAppCtx;
        if (ctx == null) return null;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2 + 4);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            hex.append(".img");
            return new File(new File(ctx.getCacheDir(), DISK_DIR), hex.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readDisk(File f, long[] meta) {
        if (f == null) return null;
        synchronized (DISK_LOCK) {
            try {
                if (!f.isFile()) return null;
                long len = f.length();
                if (len <= 0 || len > MAX_DISK_FILE_BYTES) return null;
                meta[0] = len;
                meta[1] = f.lastModified();
                byte[] buf = new byte[(int) len];
                try (FileInputStream in = new FileInputStream(f)) {
                    int off = 0;
                    while (off < buf.length) {
                        int n = in.read(buf, off, buf.length - off);
                        if (n < 0) return null;
                        off += n;
                    }
                }
                return buf;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static void writeDisk(File f, byte[] body) {
        if (!Gen.live() || f == null || body == null || body.length == 0
                || body.length > MAX_DISK_FILE_BYTES) {
            return;
        }
        File dir = f.getParentFile();
        if (dir == null) return;
        synchronized (DISK_LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, f.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(body);
            } catch (Throwable ignored) {
                tmp.delete();
                return;
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return;
            }
            trimDisk(dir, f);
        }
    }

    private static void trimDisk(File dir, File keep) {
        File[] all = dir.listFiles();
        if (all == null) return;
        java.util.ArrayList<File> imgs = new java.util.ArrayList<>(all.length);
        long total = 0;
        for (File f : all) {
            String name = f.getName();
            if (name.endsWith(".tmp")) {
                f.delete();
            } else if (name.endsWith(".img")) {
                imgs.add(f);
                total += f.length();
            }
        }
        if (total <= DISK_BYTES) return;
        // Snapshot mtimes before sorting so TimSort sees a stable comparator.
        int n = imgs.size();
        final long[] mtimes = new long[n];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            mtimes[i] = imgs.get(i).lastModified();
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Long.compare(mtimes[a], mtimes[b]));
        for (int idx : order) {
            if (total <= DISK_BYTES) break;
            File f = imgs.get(idx);
            if (f.equals(keep)) continue;
            total -= f.length();
            f.delete();
        }
    }

    /**
     * What is already in hand for this URI, or null. No I/O on any path, so this is safe to call
     * from the main thread - which AlbumArt.albumArt() is.
     */
    static Bitmap peek(String uri) {
        String url = readable(uri);
        if (url == null) return null;
        synchronized (CACHE) {
            Bitmap b = CACHE.get(url);
            if (b != null && !b.isRecycled()) return b;
        }
        // The queue prefetch reads the same URLs for the tracks either side of a press, and on a
        // player that publishes a queue the one playing is among them - same URL, same picture,
        // already downloaded. Its copy is taken as it is: that skips the wait and the request.
        Bitmap pre = Prefetch.cached(uri);
        if (pre != null) {
            synchronized (CACHE) {
                CACHE.put(url, pre);
            }
        }
        return pre;
    }

    /**
     * Asks for it in the background. Called from any thread - including the main one - and does
     * nothing at all for a URL that has arrived, is being read, or has already failed.
     */
    static void warm(final String uri) {
        warm(uri, null);
    }

    /** Same as warm(uri), passing the decoded bitmap to onReady on the worker once available. */
    static void warm(final String uri, final Ready onReady) {
        final String url = readable(uri);
        if (url == null) return;
        final Bitmap hit = peek(uri);
        if (hit != null) {
            if (onReady != null) work().post(() -> notifyReady(onReady, hit));
            return;
        }
        long now = SystemClock.uptimeMillis();
        synchronized (CACHE) {
            final Bitmap cached = CACHE.get(url);
            if (cached != null && !cached.isRecycled()) {
                if (onReady != null) work().post(() -> notifyReady(onReady, cached));
                return;
            }
            if (isDead(url, now)) return;
            if (onReady != null) {
                java.util.ArrayList<Ready> list = WAITERS.get(url);
                if (list == null) {
                    list = new java.util.ArrayList<>(2);
                    WAITERS.put(url, list);
                }
                if (list.size() < 4) list.add(onReady);
            }
            if (INFLIGHT.contains(url)) return;
            INFLIGHT.add(url);
            ASKED.remove(url);
            ASKED.put(url, now);
            trim(ASKED);
        }
        work().post(new Runnable() {
            @Override
            public void run() {
                Bitmap b;
                try {
                    b = fetch(uri);
                } catch (Throwable t) {
                    Xp.w(TAG + "fetch failed for " + uri + ": " + t);
                    b = null;
                }
                java.util.ArrayList<Ready> waiters;
                long doneAt = SystemClock.uptimeMillis();
                synchronized (CACHE) {
                    INFLIGHT.remove(url);
                    waiters = WAITERS.remove(url);
                    if (b != null) {
                        DEAD.remove(url);
                        CACHE.put(url, b);
                    } else {
                        long[] prev = DEAD.get(url);
                        long delay = prev == null ? DEAD_MIN_MS
                                : Math.min(prev[1] * 2, DEAD_MAX_MS);
                        DEAD.remove(url);
                        DEAD.put(url, new long[]{doneAt + delay, delay});
                        trim(DEAD);
                    }
                }
                if (b != null && waiters != null) {
                    for (int i = 0; i < waiters.size(); i++) {
                        notifyReady(waiters.get(i), b);
                    }
                }
            }
        });
    }

    private static void notifyReady(Ready r, Bitmap b) {
        try {
            r.onReady(b);
        } catch (Throwable t) {
            Xp.w(TAG + "art ready callback failed: " + t);
        }
    }

    private static boolean isDead(String url, long now) {
        long[] entry = DEAD.get(url);
        // Expired entries stay so the next failure keeps backing off from the previous delay.
        return entry != null && now < entry[0];
    }

    /**
     * Whether the cover should keep waiting for this URI: asked for, not answered yet, and inside
     * the window above. False in the three cases that mean "fall back" - it has arrived (peek
     * finds it), it failed, or the window is out with the read still going.
     */
    static boolean waiting(String uri) {
        String url = readable(uri);
        if (url == null) return false;
        long now = SystemClock.uptimeMillis();
        synchronized (CACHE) {
            if (CACHE.containsKey(url) || isDead(url, now)) return false;
            Long asked = ASKED.get(url);
            return asked != null && now - asked < WAIT_MS;
        }
    }

    /** URL-keyed bookkeeping maps see many entries in a long session, so both are bounded. */
    private static void trim(java.util.LinkedHashMap<String, ?> m) {
        while (m.size() > 4) {
            java.util.Iterator<String> it = m.keySet().iterator();
            if (!it.hasNext()) return;
            it.next();
            it.remove();
        }
    }
}
