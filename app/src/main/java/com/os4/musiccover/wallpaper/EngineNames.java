package com.os4.musiccover.wallpaper;

import com.os4.musiccover.Xp;
import android.graphics.Bitmap;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * The OEM's wallpaper engine, read by SHAPE instead of by name.
 *
 * Every member this module reaches into on the wallpaper engine is R8-obfuscated, and the names
 * move between builds across both MiWallpaper lines (Phone/Pad 7.x and merged Fold/Flip 8.x):
 * <ul>
 *   <li>Phone/Pad ({@code ImageEngineImpl extends Object}): frame request moved
 *       {@code U(Z)} (7.0.7) -> {@code T(Z)} (7.1.0) -> {@code U(Z)} (7.1.5–7.1.9.1) ->
 *       {@code V(Z)} (7.2.2); pending-surface flag is {@code ImageEngineImpl.b}.</li>
 *   <li>Fold/Flip ({@code ImageEngineImpl extends MultiDisplayEngineService}): renderer field moved
 *       {@code t} (8.0.7/8.0.8) -> {@code s} (8.2.9/8.2.9.1), frame request moved
 *       {@code Z(Z)} (8.0.7/8.0.8) -> {@code b0(Z)} (8.2.9/8.2.9.1) while {@code Z()} became the
 *       0-arg renderer factory; pending-surface flag is {@code MultiDisplayEngineService.j}
 *       (whereas {@code MultiDisplayEngineService.b} is {@code int which}, and
 *       {@code ImageEngineImpl.w} is {@code waitForRedrawCompleted} on 8.0.x and
 *       {@code mSurfaceReady} on 8.2.9+).</li>
 * </ul>
 *
 * Across all 11 verified builds (7.0.7–7.2.2 and 8.0.7–8.2.9.1), the engine's renderer field has
 * unique type {@code ImageWallpaperRenderer} and holds an {@code AnimImageWallpaperRenderer} whose
 * unobfuscated {@code mCallback.onRefresh(boolean)} invokes the exact build's frame-request method
 * with teardown deferral ({@code true} defers {@code finishRendering()} by 1000ms). Reading only
 * the renderer field (never calling the 0-arg renderer method, which is a factory on Fold/Flip)
 * makes frame requests immune to future R8 shifts on both lines, with architecture/version-keyed
 * direct methods kept as cold-start fallbacks.
 *
 * Nothing here throws. A member that cannot be resolved is left null and named in {@link #report},
 * because the phone this has to be ported on is usually not the one in front of us, and what
 * matters then is that one unresolved name does not take the rest down with it.
 */
public final class EngineNames {

    private EngineNames() {
    }

    private static final String TAG = "[MCWall] ";

    /** The engine class these names were read off; null until an engine has been seen. */
    private static volatile Class<?> resolvedFor;

    /** ImageEngineImpl's renderer field - `i` (7.x), `t` (8.0.x), `s` (8.2.9+). */
    static volatile String rendererField;
    /** No-arg method returning the renderer - `O/P/Q()` (7.x) or factory `X/Z()` (8.x). Reported only. */
    static volatile String rendererGetter;
    /** The (Bitmap)V hand-off - `W/X/Y/Z` (7.x), `a0/c0` (8.x). Reported only. */
    static volatile String bitmapSetter;
    /**
     * The "surface needs creating" flag the preRender step reads - {@code ImageEngineImpl.b} on
     * single-display builds (7.0.7–7.2.2) and {@code MultiDisplayEngineService.j} on multi-display
     * Fold/Flip builds (8.0.7–8.2.9.1). Bound to its exact declaring {@link Field} so a subclass
     * field with the same name can never shadow it, and only kept if its type is {@code boolean}.
     */
    static volatile String pendingFlag;
    static volatile Field pendingFlagField;
    /** True when the engine sits on MultiDisplayEngineService, i.e. the Fold/Flip multi-screen build. */
    static volatile boolean multiDisplay;

    public static boolean isMultiDisplay() {
        return multiDisplay;
    }

    /** One candidate preRender/frame-request invoker resolved on the engine class hierarchy. */
    public static final class FrameRequestCandidate {
        public final String name;
        /** Direct engine method (ImageEngineImpl.<X>(Z)/(ZI)), or null for renderer-callback dispatch. */
        public final Method method;
        public final boolean takesInt;
        public final boolean defersTeardown;
        public final boolean viaRendererCallback;
        private final Field rendererField;
        private volatile Field cachedCallbackField;
        private volatile Method cachedOnRefresh;

        public FrameRequestCandidate(String name, Method method, boolean takesInt,
                                     boolean defersTeardown) {
            this.name = name;
            this.method = method;
            this.takesInt = takesInt;
            this.defersTeardown = defersTeardown;
            this.viaRendererCallback = false;
            this.rendererField = null;
        }

        private FrameRequestCandidate(Field rendererField, boolean defersTeardown) {
            this.name = "renderer.mCallback.onRefresh";
            this.method = null;
            this.takesInt = false;
            this.defersTeardown = defersTeardown;
            this.viaRendererCallback = true;
            this.rendererField = rendererField;
        }

        public String signature() {
            return name + (takesInt ? "(ZI)" : "(Z)");
        }

        /**
         * Requests one wallpaper frame on {@code eng}. Returns false if the target cannot be
         * reached (e.g., renderer or callback is not attached yet), allowing caller failover.
         */
        public boolean invoke(Object eng, boolean keepAlive) {
            if (eng == null) return false;
            if (!viaRendererCallback) {
                try {
                    if (takesInt) {
                        method.invoke(eng, Boolean.FALSE, Integer.valueOf(0));
                    } else {
                        boolean arg = defersTeardown && keepAlive;
                        method.invoke(eng, Boolean.valueOf(arg));
                    }
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }
            try {
                // Pure field read only: never invoke the 0-arg renderer method, which is a
                // createRenderer() factory on Fold/Flip MultiDisplay builds (X() / Z()).
                Object renderer = rendererField != null ? rendererField.get(eng) : null;
                if (renderer == null) return false;

                Field cbField = cachedCallbackField;
                if (cbField == null || !cbField.getDeclaringClass().isInstance(renderer)) {
                    cbField = findInstanceFieldNamed(renderer.getClass(), "mCallback");
                    if (cbField == null) return false;
                    cachedCallbackField = cbField;
                }
                Object cb = cbField.get(renderer);
                if (cb == null) return false;

                Method refresh = cachedOnRefresh;
                if (refresh == null || !refresh.getDeclaringClass().isInstance(cb)) {
                    refresh = findOnRefreshMethod(cbField.getType());
                    if (refresh == null) refresh = findOnRefreshMethod(cb.getClass());
                    if (refresh == null) return false;
                    cachedOnRefresh = refresh;
                }
                boolean arg = defersTeardown && keepAlive;
                refresh.invoke(cb, Boolean.valueOf(arg));
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    /** MiWallpaper 7.1.5–7.1.9.1 single-display builds use U(Z) (7.0.7 also uses U(Z), 7.1.0 uses T(Z)). */
    static final long SINGLE_DISPLAY_U_MIN_VERSION = 500715000L;
    /** MiWallpaper 7.2.2+ single-display builds shifted the frame request to V(Z). */
    static final long SINGLE_DISPLAY_V_MIN_VERSION = 500722000L;
    /** MiWallpaper 8.2.9+ merged Fold/Flip builds shifted the multi-display frame request Z(Z) -> b0(Z). */
    static final long MULTI_DISPLAY_B0_MIN_VERSION = 500829000L;

    private static volatile String reportText = "no engine seen yet";

    /**
     * Reads the names off an engine instance, once per engine class.
     *
     * Called from the engine's constructor hook, which is the first moment an instance exists.
     */
    public static synchronized void resolve(Object eng) {
        if (eng == null) return;
        Class<?> c = eng.getClass();
        Class<?> key = frameRequestDeclaringClass(c);
        if (key == resolvedFor) return;
        StringBuilder r = new StringBuilder();
        try {
            resolveInto(c, r);
        } catch (Throwable t) {
            r.append("\n  resolve failed: ").append(t);
        }
        resolvedFor = key;
        reportText = r.toString();
        for (String line : reportText.split("\n")) Xp.log(TAG + line);
    }

    private static void resolveInto(Class<?> c, StringBuilder r) {
        r.append("engine names for ").append(c.getName());

        boolean md = false;
        StringBuilder chain = new StringBuilder();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            if (chain.length() > 0) chain.append(" -> ");
            chain.append(k.getSimpleName());
            if (k.getName().endsWith("MultiDisplayEngineService")) md = true;
        }
        multiDisplay = md;
        r.append("\n  hierarchy: ").append(chain);
        r.append("\n  multiDisplay: ").append(md);

        // By signature. Both are unique in both builds, so no table and no build check.
        rendererField = fieldOfType(c, "ImageWallpaperRenderer", r, "renderer field");
        rendererGetter = methodNamed(c, "renderer getter", r, new MethodTest() {
            @Override
            public boolean ok(Method m) {
                return m.getParameterTypes().length == 0
                        && m.getReturnType().getSimpleName().equals("ImageWallpaperRenderer");
            }
        });
        bitmapSetter = methodNamed(c, "bitmap setter", r, new MethodTest() {
            @Override
            public boolean ok(Method m) {
                Class<?>[] p = m.getParameterTypes();
                return p.length == 1 && p[0] == Bitmap.class && m.getReturnType() == void.class;
            }
        });

        // Not separable by signature: several booleans exist. Keyed off the architecture and bound
        // strictly to the owning base class so subclass fields cannot shadow it:
        //   single-display (7.0.7–7.2.2): ImageEngineImpl.b
        //   multi-display Fold/Flip (8.0.7–8.2.9.1): MultiDisplayEngineService.j
        Field pf = resolvePendingFlagField(c, md);
        pendingFlagField = pf;
        pendingFlag = pf != null ? pf.getName() : null;
        if (pf != null) {
            r.append("\n  pending-surface flag: ").append(pf.getName())
                    .append(" (on ").append(pf.getDeclaringClass().getSimpleName()).append(')');
        } else {
            r.append("\n  pending-surface flag: '").append(md ? "j" : "b").append("' NOT FOUND on ")
                    .append(md ? "MultiDisplayEngineService" : "ImageEngineImpl");
        }

        r.append("\n  boolean fields (candidates if the flag above is wrong): ")
                .append(booleanFields(c));
        r.append("\n  (Z)V methods (candidates for the frame request): ").append(oneBoolMethods(c));
    }

    /**
     * Resolves the exact pending-surface {@code boolean} {@link Field} bound to its owning base
     * class: {@code MultiDisplayEngineService.j} on Fold/Flip multi-display builds (8.0.7–8.2.9.1)
     * and {@code ImageEngineImpl.b} on Phone/Pad single-display builds (7.0.7–7.2.2).
     */
    public static Field resolvePendingFlagField(Class<?> engineClass, boolean isMultiDisplay) {
        if (engineClass == null) return null;
        Class<?> owner = isMultiDisplay
                ? findClassInHierarchy(engineClass, "MultiDisplayEngineService")
                : frameRequestDeclaringClass(engineClass);
        if (owner == null) return null;
        String name = isMultiDisplay ? "j" : "b";
        for (Field f : owner.getDeclaredFields()) {
            if (!name.equals(f.getName()) || Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() != boolean.class) return null;
            f.setAccessible(true);
            return f;
        }
        return null;
    }

    /**
     * Resolves frame-request candidates for the image engine base class across both MiWallpaper
     * lines (Phone/Pad 7.x and merged Fold/Flip 8.x):
     * <ol>
     *   <li>Primary on both lines: the unobfuscated
     *       {@code AnimImageWallpaperRenderer.mCallback.onRefresh(boolean)} bridge reached purely
     *       through {@code ImageEngineImpl}'s unique {@code ImageWallpaperRenderer} field
     *       ({@code i} on 7.x, {@code t} on 8.0.x, {@code s} on 8.2.9+). Across all 11 verified
     *       APKs (7.0.7–7.2.2 and 8.0.7–8.2.9.1), its OEM implementation is a direct thunk to the
     *       build's frame-request method ({@code T/U/V(Z)} or {@code Z/b0(Z)}) whose
     *       {@code #postRender} defers EGL teardown by 1000ms when {@code keepAlive == true}.</li>
     *   <li>Cold-start fallback (when the renderer field is still null before first surface attach):
     *       architecture- and version-ordered direct methods ({@code b0/Z(Z)} on multi-display so
     *       {@code V(Z)} / {@code X(Z)} GL-thread draw methods are never invoked; {@code V/U/T(Z)}
     *       and {@code T(ZI)} on single-display).</li>
     * </ol>
     */
    public static java.util.List<FrameRequestCandidate> resolveFrameRequests(
            Class<?> engineClass, boolean isMultiDisplay, long miWallpaperVersionCode) {
        java.util.List<FrameRequestCandidate> out = new java.util.ArrayList<>();
        if (engineClass == null) return out;
        Class<?> declaring = frameRequestDeclaringClass(engineClass);
        Field rf = findUniqueFieldOfType(declaring, "ImageWallpaperRenderer");
        if (rf != null) {
            out.add(new FrameRequestCandidate(rf, true));
        }
        Object[][] specs;
        if (isMultiDisplay) {
            // 8.2.9+ merged Fold/Flip: b0(Z) posts drawFrame X(Z); 8.0.7/8.0.8: Z(Z) posts V(Z).
            // Never include V(Z) or X(Z) (GL-thread drawFrame implementations).
            if (miWallpaperVersionCode >= MULTI_DISPLAY_B0_MIN_VERSION) {
                specs = new Object[][]{
                        {"b0", Boolean.FALSE, Boolean.TRUE},
                        {"Z", Boolean.FALSE, Boolean.TRUE},
                };
            } else {
                specs = new Object[][]{
                        {"Z", Boolean.FALSE, Boolean.TRUE},
                        {"b0", Boolean.FALSE, Boolean.TRUE},
                };
            }
        } else if (miWallpaperVersionCode >= SINGLE_DISPLAY_V_MIN_VERSION) {
            // 7.2.2+ single-display fallback: V(Z) posts drawFrame N(Z).
            specs = new Object[][]{
                    {"V", Boolean.FALSE, Boolean.TRUE},
                    {"U", Boolean.FALSE, Boolean.TRUE},
                    {"T", Boolean.FALSE, Boolean.TRUE},
                    {"T", Boolean.TRUE, Boolean.FALSE},
            };
        } else if (miWallpaperVersionCode >= SINGLE_DISPLAY_U_MIN_VERSION) {
            // 7.1.5–7.1.9.1 single-display fallback: U(Z) posts drawFrame M(Z).
            specs = new Object[][]{
                    {"U", Boolean.FALSE, Boolean.TRUE},
                    {"T", Boolean.FALSE, Boolean.TRUE},
                    {"V", Boolean.FALSE, Boolean.TRUE},
                    {"T", Boolean.TRUE, Boolean.FALSE},
            };
        } else {
            // 7.0.7 (U(Z)) / 7.1.0 (T(Z)) / unknown versionCode fallback.
            specs = new Object[][]{
                    {"T", Boolean.FALSE, Boolean.TRUE},
                    {"U", Boolean.FALSE, Boolean.TRUE},
                    {"V", Boolean.FALSE, Boolean.TRUE},
                    {"T", Boolean.TRUE, Boolean.FALSE},
            };
        }
        for (Object[] spec : specs) {
            String name = (String) spec[0];
            boolean takesInt = (Boolean) spec[1];
            boolean defersTeardown = (Boolean) spec[2];
            Method found = findExactVoidMethod(declaring, name, takesInt);
            if (found != null) {
                out.add(new FrameRequestCandidate(name, found, takesInt, defersTeardown));
            }
        }
        return out;
    }

    /**
     * Matches MiWallpaper 7.2.2+'s {@code EngineService.g(boolean, int, long) -> UnlockAnimResult}
     * keyguard-hide method by parameter and return types rather than its R8 name.
     *
     * <p>In 7.2.2 {@code WallpaperServiceController} switched from calling
     * {@code hideKeyguardWallpaper(boolean, int)} to this overload. Keyguard video/image engines
     * override it directly without calling {@code hideKeyguardWallpaper(boolean, int)}.
     */
    public static boolean isUnlockHideKeyguard(Method m) {
        if (m == null) return false;
        int mod = m.getModifiers();
        if (Modifier.isAbstract(mod) || Modifier.isStatic(mod) || Modifier.isNative(mod)) {
            return false;
        }
        Class<?>[] p = m.getParameterTypes();
        if (p.length != 3 || p[0] != boolean.class || p[1] != int.class || p[2] != long.class) {
            return false;
        }
        return "UnlockAnimResult".equals(m.getReturnType().getSimpleName());
    }

    public static Class<?> frameRequestDeclaringClass(Class<?> engineClass) {
        Class<?> found = findClassInHierarchy(engineClass, "ImageEngineImpl");
        if (found != null) return found;
        Class<?> sup = engineClass.getSuperclass();
        return (sup != null && sup != Object.class) ? sup : engineClass;
    }

    private static Class<?> findClassInHierarchy(Class<?> cls, String simpleName) {
        for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
            if (simpleName.equals(k.getSimpleName())) return k;
        }
        return null;
    }

    private static Field findUniqueFieldOfType(Class<?> declaring, String typeSimpleName) {
        Field found = null;
        for (Field f : declaring.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (!typeSimpleName.equals(f.getType().getSimpleName())) continue;
            if (found != null) return null;
            found = f;
        }
        if (found != null) found.setAccessible(true);
        return found;
    }

    private static Field findInstanceFieldNamed(Class<?> cls, String name) {
        for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && name.equals(f.getName())) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static Method findOnRefreshMethod(Class<?> cls) {
        if (cls == null) return null;
        for (Method m : cls.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            if (!"onRefresh".equals(m.getName()) || m.getReturnType() != void.class) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 1 && p[0] == boolean.class) {
                m.setAccessible(true);
                return m;
            }
        }
        for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                if (!"onRefresh".equals(m.getName()) || m.getReturnType() != void.class) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1 && p[0] == boolean.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static Method findExactVoidMethod(Class<?> declaring, String name, boolean takesInt) {
        for (Method m : declaring.getDeclaredMethods()) {
            int mod = m.getModifiers();
            if (Modifier.isStatic(mod) || Modifier.isAbstract(mod)) continue;
            if (!name.equals(m.getName()) || m.getReturnType() != void.class) continue;
            Class<?>[] p = m.getParameterTypes();
            if (!takesInt) {
                if (p.length == 1 && p[0] == boolean.class) {
                    m.setAccessible(true);
                    return m;
                }
            } else {
                if (p.length == 2 && p[0] == boolean.class && p[1] == int.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private interface MethodTest {
        boolean ok(Method m);
    }

    /** The single field of a type, by simple name so the class need not be loadable here. */
    private static String fieldOfType(Class<?> c, String typeSimpleName, StringBuilder r,
                                      String what) {
        String found = null;
        int n = 0;
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (!f.getType().getSimpleName().equals(typeSimpleName)) continue;
                n++;
                if (found == null) found = f.getName();
            }
        }
        r.append("\n  ").append(what).append(": ").append(found == null ? "NOT FOUND" : found);
        // More than one would make the pick a guess; say so rather than pretend.
        if (n > 1) r.append(" (").append(n).append(" of this type - ambiguous)");
        return found;
    }

    private static String methodNamed(Class<?> c, String what, StringBuilder r, MethodTest test) {
        String found = null;
        int n = 0;
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                if (!test.ok(m)) continue;
                // The same method is declared again on a subclass on some builds; one name is
                // one match as far as the caller is concerned.
                if (found != null && found.equals(m.getName())) continue;
                n++;
                if (found == null) found = m.getName();
            }
        }
        r.append("\n  ").append(what).append(": ").append(found == null ? "NOT FOUND" : found);
        if (n > 1) r.append(" (").append(n).append(" matches - ambiguous)");
        return found;
    }

    private static String booleanFields(Class<?> c) {
        StringBuilder sb = new StringBuilder();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() != boolean.class || Modifier.isStatic(f.getModifiers())) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(k.getSimpleName()).append('.').append(f.getName());
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private static String oneBoolMethods(Class<?> c) {
        StringBuilder sb = new StringBuilder();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || p[0] != boolean.class) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(k.getSimpleName()).append('.').append(m.getName()).append("(Z)");
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    static String report() {
        return reportText;
    }
}
