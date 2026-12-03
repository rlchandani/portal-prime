/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.SlideshowPresentationPolicy.Bounds
import org.junit.Assert.*
import org.junit.Test

class SlideshowPresentationPolicyTest {
  @Test fun paperReservationsConvertWindowClockAndLocalCalendarToOneRootOrigin() {
    assertEquals(listOf(Bounds(20, 40, 200, 160), Bounds(600, 500, 900, 700)),
        SlideshowPresentationPolicy.paperOcclusions(30, 100,
            listOf(Bounds(50, 140, 230, 260)), listOf(Bounds(600, 500, 900, 700))))
  }

  @Test fun galleryMatteKeepsWholePhotoColorsWithoutAFullWidthClockScrim() {
    assertFalse(SlideshowPresentationPolicy.needsPhotoScrim(ScreensaverConfig.MODE_GALLERY_PRINT))
    assertFalse(SlideshowPresentationPolicy.needsPhotoScrim(ScreensaverConfig.MODE_GALLERY_SPREAD))
  }

  @Test fun framedCornerClockOnDarkRoomMatteKeepsWholePhotoColors() {
    assertFalse(SlideshowPresentationPolicy.framedOverlaysNeedScrim(
        2160, 1440, 1.125f, listOf(Bounds(32, 1190, 355, 1370))))
  }

  @Test fun framedCenteredClockAndWideMusicCardKeepReadabilityProtection() {
    assertTrue(SlideshowPresentationPolicy.needsPhotoScrim("framed"))
    listOf(Bounds(700, 600, 1460, 900), Bounds(1450, 1150, 2100, 1400),
        Bounds(350, 1200, 430, 1350)).forEach { area ->
      assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(
          2160, 1440, 1.125f, listOf(area)))
    }
  }

  @Test fun framedUnknownInvalidAndExcessiveGeometryKeepsReadabilityProtection() {
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(2160, 1440, 1.125f, null))
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(0, 1440, 1.125f, emptyList()))
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(2160, 1440, Float.NaN, emptyList()))
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(
        2160, 1440, 1.125f, listOf(Bounds(50, 50, 40, 60))))
    val oversized = object : AbstractList<Bounds>() {
      override val size = Int.MAX_VALUE
      override fun get(index: Int): Bounds = error("oversized geometry must not be traversed")
    }
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(2160, 1440, 1.125f, oversized))
  }

  @Test fun framedMotionOverflowBeyondItsFixedMatteRetainsProtection() {
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(
        10000, 6000, 1.125f, listOf(Bounds(1850, 2000, 1900, 2100))))
  }

  @Test fun framedCssPixelRoundingCannotExposeAnOverlayAtTheMatteEdge() {
    assertTrue(SlideshowPresentationPolicy.framedOverlaysNeedScrim(
        1006, 1000, 1.125f, listOf(Bounds(130, 400, 138, 450))))
  }

  @Test fun photosBehindClockTextStillGetLegibilityProtection() {
    listOf(ScreensaverConfig.MODE_SMART, ScreensaverConfig.MODE_WHOLE,
        "filmstrip", "classic", "unknown-future-style").forEach { mode ->
      assertTrue("Keep existing overlay readability for $mode",
          SlideshowPresentationPolicy.needsPhotoScrim(mode))
    }
  }

  // Owner review 2026-12-01: no outer matte; a spread with nothing reserved runs the full height.
  @Test fun gallerySpreadUsesMatchingPortraitTilesAtFullHeightWithOnlyTheGap() {
    val plans = SlideshowPresentationPolicy.gallerySpread(
        listOf(800 to 1200, 1000 to 1600), 1280, 800)
    assertEquals(listOf(Bounds(0, 0, 632, 800), Bounds(648, 0, 1280, 800)),
        plans.map { it.area })
    assertWhole(plans[0], 800, 1200)
    assertWhole(plans[1], 1000, 1600)
  }

  @Test fun gallerySpreadSingleLandscapeUsesTheWholeScreen() {
    val plan = SlideshowPresentationPolicy.gallerySpread(listOf(1200 to 800), 1280, 800).single()
    assertEquals(Bounds(0, 0, 1280, 800), plan.area)
    assertWhole(plan, 1200, 800)
  }

  @Test fun gallerySpreadReservesClockAndCalendarTogetherWithoutFaceMetadataOrCropping() {
    val plans = SlideshowPresentationPolicy.gallerySpread(
        listOf(800 to 1200, 1000 to 1600), 1280, 800,
        occupied = listOf(Bounds(0, 0, 1280, 180), Bounds(1000, 0, 1280, 800)))
    assertEquals(listOf(Bounds(0, 180, 492, 800), Bounds(508, 180, 1000, 800)),
        plans.map { it.area })
    assertWhole(plans[0], 800, 1200)
    assertWhole(plans[1], 1000, 1600)
  }

  @Test fun gallerySpreadTinyOddAndHugeViewportsKeepBothTilesBoundedAndMatching() {
    listOf(1 to 1, 2 to 3, 3 to 2, 1279 to 799, Int.MAX_VALUE to Int.MAX_VALUE)
        .forEach { (w, h) ->
          val plans = SlideshowPresentationPolicy.gallerySpread(listOf(800 to 1200, 800 to 1200), w, h)
          assertEquals(2, plans.size)
          assertEquals(plans[0].area.width, plans[1].area.width)
          assertEquals(plans[0].area.height, plans[1].area.height)
          plans.forEach { plan ->
            assertTrue(plan.area.left >= 0 && plan.area.top >= 0)
            assertTrue(plan.area.right <= w && plan.area.bottom <= h)
            assertTrue(plan.area.width >= 0 && plan.area.height >= 0)
            if (plan.area.width > 0 && plan.area.height > 0) assertWhole(plan, 800, 1200)
          }
        }
  }

  @Test fun gallerySpreadExcessiveOrImpossibleOverlaysKeepBothWholePhotos() {
    val sizes = listOf(800 to 1200, 1000 to 1600)
    val baseline = SlideshowPresentationPolicy.gallerySpread(sizes, 1280, 800)
    val excessive = object : AbstractList<Bounds>() {
      override val size = Int.MAX_VALUE
      override fun get(index: Int): Bounds = error("oversized metadata must not be traversed")
    }
    assertEquals(baseline, SlideshowPresentationPolicy.gallerySpread(sizes, 1280, 800, excessive))
    assertEquals(baseline, SlideshowPresentationPolicy.gallerySpread(sizes, 1280, 800,
        listOf(Bounds(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))))
  }

  @Test fun gallerySpreadBoundsItsInputAndRejectsInvalidDimensionsWithoutNegativeTiles() {
    val sizes = object : AbstractList<Pair<Int, Int>>() {
      override val size = Int.MAX_VALUE
      override fun get(index: Int): Pair<Int, Int> {
        check(index < 2) { "only two supplied image dimensions may be read" }
        return 800 to 1200
      }
    }
    assertEquals(2, SlideshowPresentationPolicy.gallerySpread(sizes, 1280, 800).size)
    assertTrue(SlideshowPresentationPolicy.gallerySpread(emptyList(), 1280, 800).isEmpty())
    assertEquals(Bounds(0, 0, 0, 0),
        SlideshowPresentationPolicy.gallerySpread(listOf(0 to 1200), 1280, 800).single().area)
    assertEquals(Bounds(0, 0, 0, 0),
        SlideshowPresentationPolicy.gallerySpread(listOf(800 to 1200), -1, 800).single().area)
  }

  @Test fun galleryPrintShowsAWholeStaticPhotoAtFullHeightWithoutChangingAspect() {
    val plan = SlideshowPresentationPolicy.galleryPrint(1200, 800, 1000, 600)
    assertEquals(Bounds(0, 0, 1000, 600), plan.area)
    assertEquals(.75f, plan.path.start.scale, .00001f)
    assertEquals(50f, plan.path.start.x, .001f)
    assertEquals(0f, plan.path.start.y, .001f)
    assertWhole(plan, 1200, 800)
  }

  @Test fun tinyBoundsKeepAtLeastOnePixelInsteadOfCreatingNegativeLayoutSizes() {
    listOf(1 to 1, 2 to 3, 3 to 2, 12 to 8).forEach { (w, h) ->
      val plan = SlideshowPresentationPolicy.galleryPrint(4000, 3000, w, h)
      assertTrue(plan.area.width > 0 && plan.area.height > 0)
      assertTrue(plan.area.left >= 0 && plan.area.top >= 0)
      assertTrue(plan.area.right <= w && plan.area.bottom <= h)
      assertWhole(plan, 4000, 3000)
    }
    assertEquals(Bounds(0, 0, 1, 1),
        SlideshowPresentationPolicy.galleryPrint(100, 100, 1, 1).area)
  }

  @Test fun hugeBoundsDoNotOverflowAreaOrScale() {
    val plan = SlideshowPresentationPolicy.galleryPrint(
        Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
    assertEquals(Bounds(0, 0, Int.MAX_VALUE, Int.MAX_VALUE), plan.area)
    assertWhole(plan, Int.MAX_VALUE, Int.MAX_VALUE)
    assertEquals(Bounds(0, 0, 4000, 3000),
        SlideshowPresentationPolicy.galleryPrint(6000, 4000, 4000, 3000).area)
  }

  @Test fun portraitPanoramaAndExtremeAspectRatiosRemainEntirelyVisible() {
    listOf(1000 to 2000, 4000 to 500, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1)
        .forEach { (w, h) ->
          assertWhole(SlideshowPresentationPolicy.galleryPrint(w, h, 1280, 800), w, h)
        }
  }

  @Test fun invalidDimensionsReturnAnEmptyStaticPlan() {
    listOf(
        intArrayOf(0, 100, 100, 100), intArrayOf(100, -1, 100, 100),
        intArrayOf(100, 100, 0, 100), intArrayOf(100, 100, 100, Int.MIN_VALUE)
    ).forEach { d ->
      val plan = SlideshowPresentationPolicy.galleryPrint(d[0], d[1], d[2], d[3])
      assertEquals(Bounds(0, 0, 0, 0), plan.area)
      assertEquals(SlideshowGeometry.Transform(0f, 0f, 0f), plan.path.start)
      assertEquals(plan.path.start, plan.path.end)
    }
  }

  // Only a manually framed print keeps a matte now; malformed density still cannot unbound it.
  @Test fun malformedDensityCannotCreateAnUnboundedOrMissingManualMatte() {
    val framing = SlideshowAdjustment(1f, .5f, .5f)
    listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f).forEach { density ->
      assertEquals(Bounds(56, 56, 3944, 2944),
          SlideshowPresentationPolicy.galleryPrint(6000, 4000, 4000, 3000, density, adjustment = framing).area)
      assertEquals(Bounds(0, 0, 4000, 3000),
          SlideshowPresentationPolicy.galleryPrint(6000, 4000, 4000, 3000, density).area)
    }
    assertEquals(Bounds(224, 224, 9776, 9776), SlideshowPresentationPolicy.galleryPrint(
        10000, 10000, 10000, 10000, Float.MAX_VALUE, adjustment = framing).area)
  }

  @Test fun measuredOverlayReservesSpaceEvenWhenThePhotoHasNoFaceMetadata() {
    val plan = SlideshowPresentationPolicy.galleryPrint(1200, 800, 1000, 600,
        occupied = listOf(Bounds(0, 0, 1000, 200)))
    assertEquals(Bounds(0, 200, 1000, 600), plan.area)
    assertWhole(plan, 1200, 800)
  }

  @Test fun reservationChoosesUsefulPhotoSizeRatherThanOnlyRectangleArea() {
    val overlays = listOf(Bounds(400, 0, 600, 600))
    val portrait = SlideshowPresentationPolicy.galleryPrint(1000, 2000, 1000, 800,
        occupied = overlays)
    val panorama = SlideshowPresentationPolicy.galleryPrint(4000, 500, 1000, 800,
        occupied = overlays)
    assertEquals(Bounds(0, 0, 400, 800), portrait.area)
    assertEquals(Bounds(0, 600, 1000, 800), panorama.area)
    assertWhole(portrait, 1000, 2000)
    assertWhole(panorama, 4000, 500)
  }

  @Test fun savedManualZoomAndFocusWinWithoutRewritingTheAdjustment() {
    val adjustment = SlideshowAdjustment(2f, .2f, .8f)
    val plan = SlideshowPresentationPolicy.galleryPrint(800, 1200, 600, 400,
        occupied = listOf(Bounds(0, 0, 600, 300)), adjustment = adjustment)
    assertEquals(Bounds(16, 16, 584, 384), plan.area)
    assertEquals(.6133333f, plan.path.start.scale, .00001f)
    assertEquals(38.6667f, plan.path.start.x, .001f)
    assertEquals(-368f, plan.path.start.y, .001f)
    assertEquals(plan.path.start, plan.path.end)
    assertEquals(SlideshowAdjustment(2f, .2f, .8f), adjustment)
  }

  @Test fun coveredOrExcessiveOverlayMetadataFallsBackWithoutTraversingAnUnboundedList() {
    val covered = SlideshowPresentationPolicy.galleryPrint(1200, 800, 1000, 600,
        occupied = listOf(Bounds(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)))
    assertEquals(Bounds(0, 0, 1000, 600), covered.area)
    assertWhole(covered, 1200, 800)
    val excessive = object : AbstractList<Bounds>() {
      override val size = Int.MAX_VALUE
      override fun get(index: Int): Bounds = error("oversized metadata must not be traversed")
    }
    val bounded = SlideshowPresentationPolicy.galleryPrint(1200, 800, 1000, 600,
        occupied = excessive)
    assertEquals(Bounds(0, 0, 1000, 600), bounded.area)
    assertWhole(bounded, 1200, 800)
  }

  @Test fun overlappingAndOffscreenOverlaysLeaveAValidUnobstructedPrintWhenSpaceExists() {
    val plan = SlideshowPresentationPolicy.galleryPrint(1200, 800, 1000, 600,
        occupied = listOf(Bounds(-100, -100, 250, 600), Bounds(750, 0, 1100, 600),
            Bounds(750, 0, 1100, 600), Bounds(400, 700, 600, 800), Bounds(300, 300, 200, 200)))
    assertEquals(Bounds(250, 0, 750, 600), plan.area)
    assertWhole(plan, 1200, 800)
  }

  // ---- Owner review 2026-12-01: Gallery print / spread use the full height like Whole photo ----
  private val portalClock = listOf(Bounds(22, 1188, 330, 1388))

  @Test fun galleryPrintStandsTheFullHeightOfThePortalWhenItClearsTheClock() {
    val plan = SlideshowPresentationPolicy.galleryPrint(1200, 1600, 2160, 1440, 1.125f, portalClock)
    assertEquals(Bounds(0, 0, 2160, 1440), plan.area)
    assertWhole(plan, 1200, 1600)
    assertTrue(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600), listOf(plan.area), portalClock))
  }

  @Test fun galleryPrintThatWouldCoverTheClockFillsTheSpaceBesideItEdgeToEdge() {
    val plan = SlideshowPresentationPolicy.galleryPrint(1600, 1200, 2160, 1440, 1.125f, portalClock)
    assertEquals(Bounds(330, 0, 2160, 1440), plan.area)
    assertWhole(plan, 1600, 1200)
  }

  @Test fun gallerySpreadSinglePortraitStandsTheFullHeight() {
    val plan = SlideshowPresentationPolicy.gallerySpread(listOf(1200 to 1600), 2160, 1440, portalClock).single()
    assertEquals(Bounds(0, 0, 2160, 1440), plan.area)
    assertWhole(plan, 1200, 1600)
  }

  @Test fun gallerySpreadPairTooWideToPassTheClockFillsTheFreeAreaWithOnlyTheGap() {
    val plans = SlideshowPresentationPolicy.gallerySpread(
        listOf(1200 to 1600, 1200 to 1600), 2160, 1440, portalClock)
    assertEquals(listOf(Bounds(330, 0, 1231, 1440), Bounds(1259, 0, 2160, 1440)), plans.map { it.area })
    plans.forEach { assertWhole(it, 1200, 1600) }
  }

  @Test fun clearAtFullHeightRejectsCoveredMismatchedEmptyOrExcessiveInput() {
    val screen = Bounds(0, 0, 2160, 1440)
    assertTrue(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600), listOf(screen), portalClock))
    assertFalse(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1600 to 1200), listOf(screen), portalClock))
    // Touching edges is clear: the photo [540, 1620) and a reservation starting at 1620 meet only.
    assertTrue(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600), listOf(screen),
        listOf(Bounds(1620, 0, 2160, 1440))))
    assertFalse(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600, 1200 to 1600), listOf(screen), emptyList()))
    assertFalse(SlideshowPresentationPolicy.clearAtFullHeight(listOf(0 to 1600), listOf(screen), emptyList()))
    assertFalse(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600), listOf(Bounds(0, 0, 0, 0)), emptyList()))
    val excessive = object : AbstractList<Bounds>() {
      override val size = Int.MAX_VALUE
      override fun get(index: Int): Bounds = error("oversized metadata must not be traversed")
    }
    assertFalse(SlideshowPresentationPolicy.clearAtFullHeight(listOf(1200 to 1600), listOf(screen), excessive))
  }

  private fun assertWhole(plan: SlideshowPresentationPolicy.Plan, iw: Int, ih: Int) {
    val t = plan.path.start
    assertTrue(plan.path.whole)
    assertEquals(t, plan.path.end)
    assertTrue(t.scale.isFinite() && t.scale > 0f && t.x.isFinite() && t.y.isFinite())
    val tolerance = maxOf(.02, maxOf(plan.area.width, plan.area.height) * 1e-6)
    assertTrue(t.x >= -tolerance && t.y >= -tolerance)
    assertTrue(t.x.toDouble() + iw.toDouble() * t.scale <= plan.area.width + tolerance)
    assertTrue(t.y.toDouble() + ih.toDouble() * t.scale <= plan.area.height + tolerance)
  }
}
