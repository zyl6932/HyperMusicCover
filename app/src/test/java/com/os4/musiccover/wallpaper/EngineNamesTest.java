package com.os4.musiccover.wallpaper;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for architecture- and version-partitioned MiWallpaper frame-request resolution,
 * pending-surface flag binding across Phone/Pad (7.0.7–7.2.2) and Fold/Flip (8.0.7–8.2.9.1), and
 * 7.2.2+ unlock-hide method matching.
 */
public class EngineNamesTest {

    @SuppressWarnings("unused")
    private static class SingleDisplay722Base {
        static class ImageEngineImpl {
            boolean b;
            public void V(boolean keepAlive) {}
            public void T(boolean other) {}
            public boolean U(boolean nonVoid) { return nonVoid; }
        }
        static class KeyguardImageEngineImpl extends ImageEngineImpl {
            boolean b; // subclass shadowing must not capture ImageEngineImpl.b
            public void T(boolean subclassCollision) {}
        }
    }

    @SuppressWarnings("unused")
    private static class SingleDisplay715To7191Base {
        static class ImageEngineImpl {
            public void U(boolean keepAlive) {}
            public void T(boolean other) {}
            public void V(boolean other) {}
        }
        static class KeyguardImageEngineImpl extends ImageEngineImpl {}
    }

    @SuppressWarnings("unused")
    private static class RendererCallbackFixture {
        interface CallBack {
            void onRefresh(boolean keepAlive);
        }
        static class ImageWallpaperRenderer {}
        static class AnimImageWallpaperRenderer extends ImageWallpaperRenderer {
            CallBack mCallback;
        }
        static class KeyguardAnimImageWallpaperRenderer extends AnimImageWallpaperRenderer {}
        static class DesktopAnimImageWallpaperRenderer extends AnimImageWallpaperRenderer {}

        abstract static class ImageEngineImpl {
            ImageWallpaperRenderer i;
            Boolean lastKeepAlive;
            int refreshCalls;
            int factoryCalls;

            abstract ImageWallpaperRenderer Q();

            // Simulate a future R8 rename (W) that is not in any static table.
            public final void W(boolean keepAlive) {
                refreshCalls++;
                lastKeepAlive = keepAlive;
            }
        }

        static class KeyguardImageEngineImpl extends ImageEngineImpl {
            final KeyguardAnimImageWallpaperRenderer B = new KeyguardAnimImageWallpaperRenderer();

            KeyguardImageEngineImpl() {
                B.mCallback = keepAlive -> W(keepAlive);
                this.i = B;
            }

            @Override
            ImageWallpaperRenderer Q() {
                factoryCalls++;
                return B;
            }
        }

        static class DesktopImageEngineImpl extends ImageEngineImpl {
            final DesktopAnimImageWallpaperRenderer H = new DesktopAnimImageWallpaperRenderer();

            DesktopImageEngineImpl() {
                H.mCallback = keepAlive -> W(keepAlive);
                this.i = H;
            }

            @Override
            ImageWallpaperRenderer Q() {
                factoryCalls++;
                return H;
            }
        }
    }

    @SuppressWarnings("unused")
    private static class MultiDisplay808Base {
        interface CallBack {
            void onRefresh(boolean keepAlive);
        }
        static class ImageWallpaperRenderer {}
        static class AnimImageWallpaperRenderer extends ImageWallpaperRenderer {
            CallBack mCallback;
        }
        static class MultiDisplayEngineService {
            int b;     // which - must never be treated as pendingFlag
            boolean j; // real pendingSurface flag
        }
        static class ImageEngineImpl extends MultiDisplayEngineService {
            ImageWallpaperRenderer t;
            boolean w; // waitForRedrawCompleted - must not be treated as pendingFlag
            Boolean lastKeepAlive;
            int factoryCalls;

            ImageWallpaperRenderer X() {
                factoryCalls++;
                throw new AssertionError("Fold/Flip renderer factory X() must never be called");
            }
            public void V(boolean surfaceWorkMustNotBeCalled) {}
            public void Z(boolean keepAlive) {
                lastKeepAlive = keepAlive;
            }
        }
        static class KeyguardImageEngineImpl extends ImageEngineImpl {
            boolean j; // subclass shadowing must not capture MultiDisplayEngineService.j

            KeyguardImageEngineImpl() {
                AnimImageWallpaperRenderer r = new AnimImageWallpaperRenderer();
                r.mCallback = this::Z;
                this.t = r;
            }
        }
    }

    @SuppressWarnings("unused")
    private static class MultiDisplay829Base {
        interface CallBack {
            void onRefresh(boolean keepAlive);
        }
        static class ImageWallpaperRenderer {}
        static class AnimImageWallpaperRenderer extends ImageWallpaperRenderer {
            CallBack mCallback;
        }
        static class MultiDisplayEngineService {
            int b;     // which
            boolean j; // real pendingSurface flag
        }
        static class ImageEngineImpl extends MultiDisplayEngineService {
            ImageWallpaperRenderer s;
            boolean w; // mSurfaceReady on 8.2.9+ - must never be corrupted!
            Boolean lastKeepAlive;
            int calls;

            ImageWallpaperRenderer Z() {
                throw new AssertionError("8.2.9+ renderer factory Z() must never be called");
            }
            public void X(boolean drawFrameMustNotBeCalled) {}
            public void b0(boolean keepAlive) {
                calls++;
                lastKeepAlive = keepAlive;
            }
        }
        static class KeyguardImageEngineImpl extends ImageEngineImpl {
            KeyguardImageEngineImpl() {
                AnimImageWallpaperRenderer r = new AnimImageWallpaperRenderer();
                r.mCallback = this::b0;
                this.s = r;
            }
        }
    }

    @SuppressWarnings("unused")
    private static class UnlockHideFixture {
        static class UnlockAnimResult {}
        static class KeyguardVideoEngineImpl {
            public UnlockAnimResult g(boolean anim, int mode, long duration) { return null; }
            public void hideKeyguardWallpaper(boolean anim, int mode) {}
            public UnlockAnimResult wrongArity(boolean anim, int mode) { return null; }
            public static UnlockAnimResult staticMethod(boolean a, int b, long c) { return null; }
        }
    }

    @Test
    public void singleDisplay722PrefersVWithTeardownDeferralAndSkipsNonVoid() {
        List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                SingleDisplay722Base.KeyguardImageEngineImpl.class, false, 500722000L);
        assertEquals(2, list.size());
        assertEquals("V", list.get(0).name);
        assertTrue(list.get(0).defersTeardown);
        assertFalse(list.get(0).takesInt);
        assertEquals(SingleDisplay722Base.ImageEngineImpl.class,
                list.get(0).method.getDeclaringClass());
        // T(Z) is declared on ImageEngineImpl (not the subclass overload); U(Z) is boolean -> skipped.
        assertEquals("T", list.get(1).name);
        assertEquals(SingleDisplay722Base.ImageEngineImpl.class,
                list.get(1).method.getDeclaringClass());
    }

    @Test
    public void singleDisplay715To7191PrefersUBeforeTAndV() {
        for (long vc : new long[]{500715000L, 500716000L, 500719000L, 500719100L}) {
            List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                    SingleDisplay715To7191Base.KeyguardImageEngineImpl.class, false, vc);
            assertEquals(3, list.size());
            assertEquals("U", list.get(0).name);
            assertEquals("T", list.get(1).name);
            assertEquals("V", list.get(2).name);
        }
    }

    @Test
    public void singleDisplay710PrefersTBeforeUAndV() {
        List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                SingleDisplay715To7191Base.KeyguardImageEngineImpl.class, false, 500710000L);
        assertEquals(3, list.size());
        assertEquals("T", list.get(0).name);
        assertEquals("U", list.get(1).name);
        assertEquals("V", list.get(2).name);
        assertTrue(list.get(0).defersTeardown);
    }

    @Test
    public void rendererCallbackSurvivesFutureR8ShiftWithoutCallingGetterFactory() {
        List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                RendererCallbackFixture.KeyguardImageEngineImpl.class, false, 500730000L);
        assertEquals(1, list.size());
        EngineNames.FrameRequestCandidate cb = list.get(0);
        assertTrue(cb.viaRendererCallback);
        assertEquals("renderer.mCallback.onRefresh(Z)", cb.signature());

        RendererCallbackFixture.KeyguardImageEngineImpl kg =
                new RendererCallbackFixture.KeyguardImageEngineImpl();
        assertTrue(cb.invoke(kg, true));
        assertEquals(1, kg.refreshCalls);
        assertEquals(Boolean.TRUE, kg.lastKeepAlive);
        assertEquals(0, kg.factoryCalls);

        // Same cached candidate works polymorphically on DesktopImageEngineImpl as well.
        RendererCallbackFixture.DesktopImageEngineImpl dk =
                new RendererCallbackFixture.DesktopImageEngineImpl();
        assertTrue(cb.invoke(dk, false));
        assertEquals(1, dk.refreshCalls);
        assertEquals(Boolean.FALSE, dk.lastKeepAlive);
        assertEquals(0, dk.factoryCalls);

        // Null renderer field or null callback returns false (never invokes Q()) so caller fails over.
        kg.i = null;
        assertFalse(cb.invoke(kg, true));
        assertEquals(0, kg.factoryCalls);

        kg.i = kg.B;
        kg.B.mCallback = null;
        assertFalse(cb.invoke(kg, true));
    }

    @Test
    public void multiDisplay808UsesCallbackThenZWithTeardownDeferralAndExcludesV() {
        List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                MultiDisplay808Base.KeyguardImageEngineImpl.class, true, 500808000L);
        assertEquals(2, list.size());
        assertTrue(list.get(0).viaRendererCallback);
        assertTrue(list.get(0).defersTeardown);
        assertEquals("Z", list.get(1).name);
        assertTrue(list.get(1).defersTeardown);
        assertFalse(list.get(1).takesInt);

        MultiDisplay808Base.KeyguardImageEngineImpl eng =
                new MultiDisplay808Base.KeyguardImageEngineImpl();
        assertTrue(list.get(0).invoke(eng, true));
        assertEquals(Boolean.TRUE, eng.lastKeepAlive);
        assertEquals(0, eng.factoryCalls);
    }

    @Test
    public void multiDisplay829UsesCallbackThenB0AndExcludesXAndFactoryZ() {
        List<EngineNames.FrameRequestCandidate> list = EngineNames.resolveFrameRequests(
                MultiDisplay829Base.KeyguardImageEngineImpl.class, true, 500829100L);
        assertEquals(2, list.size());
        assertTrue(list.get(0).viaRendererCallback);
        assertTrue(list.get(0).defersTeardown);
        assertEquals("b0", list.get(1).name);
        assertTrue(list.get(1).defersTeardown);

        MultiDisplay829Base.KeyguardImageEngineImpl eng =
                new MultiDisplay829Base.KeyguardImageEngineImpl();
        assertTrue(list.get(0).invoke(eng, true));
        assertEquals(1, eng.calls);
        assertEquals(Boolean.TRUE, eng.lastKeepAlive);

        // Cold-start fallback before renderer field s is populated invokes b0(Z), never Z() or X(Z).
        eng.s = null;
        assertFalse(list.get(0).invoke(eng, false));
        assertTrue(list.get(1).invoke(eng, false));
        assertEquals(2, eng.calls);
        assertEquals(Boolean.FALSE, eng.lastKeepAlive);
    }

    @Test
    public void pendingFlagBindsToOwningBaseClassAcrossPhoneAndFoldFlip() throws Exception {
        Field single = EngineNames.resolvePendingFlagField(
                SingleDisplay722Base.KeyguardImageEngineImpl.class, false);
        assertNotNull(single);
        assertEquals("b", single.getName());
        assertEquals(SingleDisplay722Base.ImageEngineImpl.class, single.getDeclaringClass());

        Field md808 = EngineNames.resolvePendingFlagField(
                MultiDisplay808Base.KeyguardImageEngineImpl.class, true);
        assertNotNull(md808);
        assertEquals("j", md808.getName());
        assertEquals(MultiDisplay808Base.MultiDisplayEngineService.class, md808.getDeclaringClass());

        Field md829 = EngineNames.resolvePendingFlagField(
                MultiDisplay829Base.KeyguardImageEngineImpl.class, true);
        assertNotNull(md829);
        assertEquals("j", md829.getName());
        assertEquals(MultiDisplay829Base.MultiDisplayEngineService.class, md829.getDeclaringClass());
        // Verify writing md829 sets MultiDisplayEngineService.j and leaves ImageEngineImpl.w untouched.
        MultiDisplay829Base.KeyguardImageEngineImpl eng =
                new MultiDisplay829Base.KeyguardImageEngineImpl();
        md829.setBoolean(eng, true);
        assertTrue(((MultiDisplay829Base.MultiDisplayEngineService) eng).j);
        assertFalse(eng.w);
    }

    @Test
    public void unlockHideKeyguardMatches722SignatureByTypesOnly() throws Exception {
        Method g = UnlockHideFixture.KeyguardVideoEngineImpl.class
                .getDeclaredMethod("g", boolean.class, int.class, long.class);
        Method legacy = UnlockHideFixture.KeyguardVideoEngineImpl.class
                .getDeclaredMethod("hideKeyguardWallpaper", boolean.class, int.class);
        Method wrongArity = UnlockHideFixture.KeyguardVideoEngineImpl.class
                .getDeclaredMethod("wrongArity", boolean.class, int.class);
        Method staticMethod = UnlockHideFixture.KeyguardVideoEngineImpl.class
                .getDeclaredMethod("staticMethod", boolean.class, int.class, long.class);
        assertTrue(EngineNames.isUnlockHideKeyguard(g));
        assertFalse(EngineNames.isUnlockHideKeyguard(legacy));
        assertFalse(EngineNames.isUnlockHideKeyguard(wrongArity));
        assertFalse(EngineNames.isUnlockHideKeyguard(staticMethod));
    }
}
