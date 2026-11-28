package com.os4.musiccover.card;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Pure-JVM tests for deferred tap-vs-drag disambiguation on lockscreen media-card overlays.
 */
public class CardTapDisambiguatorTest {

    @Test
    public void quickStationaryTapConsumesAction() {
        CardTapDisambiguator dis = new CardTapDisambiguator();
        dis.onDown(CardTapDisambiguator.Target.ART, 100f, 200f, 1000L);
        dis.onMove(105f, 204f, 1, 24f);
        assertEquals(CardTapDisambiguator.Target.ART, dis.armedTarget());

        CardTapDisambiguator.Result res = dis.onUp(105f, 204f, 24f, true, 1180L, 400L);
        assertEquals(CardTapDisambiguator.Outcome.CONSUME_ACTION, res.outcome);
        assertEquals(CardTapDisambiguator.Target.ART, res.target);
        assertEquals(CardTapDisambiguator.Target.NONE, dis.armedTarget());
    }

    @Test
    public void horizontalDragPastSlopDisarmsAndPassesThrough() {
        CardTapDisambiguator dis = new CardTapDisambiguator();
        dis.onDown(CardTapDisambiguator.Target.TITLE, 300f, 400f, 1000L);
        dis.onMove(335f, 402f, 1, 24f);
        assertEquals(CardTapDisambiguator.Target.NONE, dis.armedTarget());

        CardTapDisambiguator.Result res = dis.onUp(335f, 402f, 24f, true, 1120L, 400L);
        assertEquals(CardTapDisambiguator.Outcome.PASS, res.outcome);
    }

    @Test
    public void fastDownToUpPastSlopWithoutMovePassesThrough() {
        CardTapDisambiguator dis = new CardTapDisambiguator();
        dis.onDown(CardTapDisambiguator.Target.ART, 100f, 200f, 1000L);
        // Batched fast flick: UP jumps past slop while still inside wide artwork bounds.
        CardTapDisambiguator.Result res = dis.onUp(160f, 202f, 24f, true, 1040L, 400L);
        assertEquals(CardTapDisambiguator.Outcome.PASS, res.outcome);
    }

    @Test
    public void slowStationaryReleaseOnHiddenPageSlotCancelsNativeOnly() {
        CardTapDisambiguator dis = new CardTapDisambiguator();
        dis.onDown(CardTapDisambiguator.Target.PAGE, 900f, 500f, 1000L);
        dis.onMove(902f, 501f, 1, 24f);

        CardTapDisambiguator.Result res = dis.onUp(902f, 501f, 24f, true, 1650L, 400L);
        assertEquals(CardTapDisambiguator.Outcome.CANCEL_NATIVE_ONLY, res.outcome);
        assertEquals(CardTapDisambiguator.Target.PAGE, res.target);
    }

    @Test
    public void multiTouchOrExternalDisarmCancelsPendingTap() {
        CardTapDisambiguator dis = new CardTapDisambiguator();
        dis.onDown(CardTapDisambiguator.Target.PAGE, 900f, 500f, 1000L);
        dis.onPointerDown();
        assertEquals(CardTapDisambiguator.Target.NONE, dis.armedTarget());

        dis.onDown(CardTapDisambiguator.Target.ART, 100f, 200f, 2000L);
        dis.disarm();
        assertEquals(CardTapDisambiguator.Target.NONE, dis.armedTarget());
    }
}
