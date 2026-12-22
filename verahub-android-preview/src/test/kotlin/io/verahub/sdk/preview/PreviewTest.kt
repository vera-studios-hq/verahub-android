@file:OptIn(InternalVeraHubApi::class, ExperimentalCoroutinesApi::class)

package io.verahub.sdk.preview

import io.verahub.sdk.BenefitKind
import io.verahub.sdk.CodeReportResult
import io.verahub.sdk.Consent
import io.verahub.sdk.InternalVeraHubApi
import io.verahub.sdk.RevealResult
import io.verahub.sdk.RevealUnavailableReason
import io.verahub.sdk.VeraHubException
import io.verahub.sdk.internal.SdkClock
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** The virtual time of the test, as the client sees it; each wait is recorded. */
class TestClock(private val scope: TestScope, private val start: Instant = Instant.now()) :
  SdkClock {
  val waits = mutableListOf<Double>()

  override fun now(): Instant = start.plusMillis(scope.testScheduler.currentTime)

  override suspend fun sleep(seconds: Double) {
    waits += seconds
    delay((seconds * 1000).toLong())
  }
}

class PreviewTest {
  private fun TestScope.preview(
    reveal: VeraHubPreviewServer.RevealBehaviour = VeraHubPreviewServer.RevealBehaviour.Succeed,
    clock: TestClock = TestClock(this),
    report: VeraHubPreviewServer.CodeReportBehaviour =
      VeraHubPreviewServer.CodeReportBehaviour.Succeed,
  ): VeraHubPreviewServer =
    VeraHubPreviewServer(
      setOf(BenefitKind.COUPON),
      "preview-user",
      Consent(analytics = true, personalisation = false),
      reveal,
      Duration.ZERO,
      report,
      clock,
      StandardTestDispatcher(testScheduler),
    )

  /** [body] with a preview, signed out at the end, so its periodic send ends with the test. */
  private fun previewTest(
    reveal: VeraHubPreviewServer.RevealBehaviour = VeraHubPreviewServer.RevealBehaviour.Succeed,
    report: VeraHubPreviewServer.CodeReportBehaviour =
      VeraHubPreviewServer.CodeReportBehaviour.Succeed,
    body: suspend TestScope.(VeraHubPreviewServer, TestClock) -> Unit,
  ) = runTest {
    val clock = TestClock(this)
    val preview = preview(reveal, clock, report)
    try {
      body(preview, clock)
    } finally {
      preview.client.signOut()
    }
  }

  @Test
  fun showsTheSampleOffersAndCategoriesWithoutABackend() = previewTest { preview, _ ->
    val client = preview.client
    val offers = client.offers().loadNext()
    assertEquals(
      listOf("Alpenwerk", "Kaffeestube Nord", "Grünhof", "Fadenlauf"),
      offers.map { it.brand.name },
    )
    val categories = client.categories()
    assertEquals("fashion", categories.first().key)
    for (category in categories) {
      val filtered = client.offers(category = category.key).loadNext()
      val expected = offers.filter { offer -> offer.categories.any { it.key == category.key } }
      assertEquals(expected.map { it.id }, filtered.map { it.id })
      assertEquals(category.offerCount, filtered.size)
    }
    assertEquals(2, client.offerDetail(offers[0]).offer.coupons.size)
  }

  @Test
  fun everySampleOfferOpensAndEverySampleCouponReveals() = previewTest { preview, _ ->
    val client = preview.client
    for (offer in client.offers().loadNext()) {
      assertEquals(offer, client.offerDetail(offer).offer)
      for (coupon in offer.coupons) {
        val couponCode = assertIs<RevealResult.Revealed>(client.reveal(coupon)).couponCode
        assertEquals(coupon.id, couponCode.coupon.id)
        assertEquals(offer.id, couponCode.offer.id)
        assertTrue(couponCode in client.offerDetail(offer).couponCodes)
      }
    }
  }

  @Test
  fun theSampleOffersArePaged() = previewTest { preview, _ ->
    val list = preview.client.offers(pageSize = 3)
    assertEquals(3, list.loadNext().size)
    assertFalse(list.isComplete)
    assertEquals(1, list.loadNext().size)
    assertTrue(list.isComplete)
  }

  @Test
  fun aNewCodeCanHaveAWaitingPeriod() = previewTest { preview, clock ->
    val client = preview.client
    val offer = client.offers().loadNext()[1]
    assertNull(offer.coupons[0].nextRevealAt)

    val first = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[0]))
    assertTrue(first.created)
    val nextRevealAt = assertNotNull(first.couponCode.coupon.nextRevealAt)
    assertTrue(nextRevealAt > clock.now())
    assertEquals(nextRevealAt, client.offerDetail(offer).offer.coupons[0].nextRevealAt)
    assertEquals(
      RevealResult.Revealed(first.couponCode, created = false),
      client.reveal(offer.coupons[0]),
    )
  }

  @Test
  fun theSampleHasAnExpiredCodeWhoseCouponGivesANewOneOnce() = previewTest { preview, _ ->
    val client = preview.client
    val expired = client.couponCodes().loadNext()[1]
    assertTrue(expired.isExpired)
    assertTrue(assertNotNull(expired.expiresAt) < Instant.now())
    assertEquals(false, expired.codeReport?.isAllowed)
    assertEquals(CodeReportResult.Expired, client.reportCouponCode(expired))
    assertNull(expired.coupon.nextRevealAt)
    assertTrue(expired.coupon.revealsNewCode)

    val next = assertIs<RevealResult.Revealed>(client.reveal(expired.coupon.id))
    assertTrue(next.created)
    assertFalse(next.couponCode.isExpired)
    assertFalse(next.couponCode.coupon.revealsNewCode)
    assertTrue(assertNotNull(next.couponCode.coupon.nextRevealAt) > Instant.now())
    val detail = client.offerDetail(expired.offer.id)
    assertEquals(listOf(next.couponCode.id, expired.id), detail.couponCodes.map { it.id })
    assertEquals(next.couponCode.coupon, detail.couponCodes[1].coupon)
    assertEquals(next.couponCode.coupon.nextRevealAt, detail.offer.coupons[0].nextRevealAt)
    assertFalse(detail.offer.coupons[0].revealsNewCode)
    assertEquals(
      RevealResult.Revealed(next.couponCode, created = false),
      client.reveal(expired.coupon.id),
    )
  }

  @Test
  fun theSampleSaysBeforeARevealWhetherItGivesANewCode() = previewTest { preview, _ ->
    val client = preview.client
    val coupons = client.offers().loadNext().flatMap { it.coupons }
    // Held with a waiting period; not held; not held; held and expired, with a new one ready; not
    // held.
    assertEquals(listOf(false, true, true, true, true), coupons.map { it.revealsNewCode })
    assertEquals(
      listOf(true, false, false, false, false),
      coupons.map { it.nextRevealAt != null },
    )
    for (coupon in coupons) {
      val result = assertIs<RevealResult.Revealed>(client.reveal(coupon))
      assertEquals(coupon.revealsNewCode, result.created)
    }
    // Now each is held: for good, or until its waiting period ends.
    val held = client.offers().loadNext().flatMap { it.coupons }
    assertTrue(held.none { it.revealsNewCode })
    assertEquals(listOf(true, false, true, true, false), held.map { it.nextRevealAt != null })
  }

  @Test
  fun codesAreVisiblyFake() = previewTest { preview, _ ->
    val couponCodes = preview.client.couponCodes().loadNext()
    assertEquals(2, couponCodes.size)
    assertTrue(couponCodes.all { it.code.startsWith("PREVIEW-") })
  }

  @Test
  fun revealGivesANewCodeOnceAndThenTheSameCode() = previewTest { preview, _ ->
    val client = preview.client
    val offer = client.offers().loadNext().first()
    val notHeld = offer.coupons[1]

    val first = client.reveal(notHeld)
    assertIs<RevealResult.Revealed>(first)
    assertTrue(first.created)
    val couponCode = first.couponCode
    assertTrue(couponCode.code.startsWith("PREVIEW-"))
    assertEquals(notHeld.id, couponCode.coupon.id)
    assertEquals(notHeld.clickOut, couponCode.clickOut)
    // A code that is the user's for good: no new one comes, before the reveal or after it.
    assertNull(couponCode.coupon.nextRevealAt)
    assertNull(client.offerDetail(offer).offer.coupons[1].nextRevealAt)
    assertEquals(RevealResult.Revealed(couponCode, created = false), client.reveal(notHeld))
    val held = client.couponCodes().loadNext()
    assertEquals(couponCode, held.first())
    assertEquals("10 % auf alles", held.first().coupon.title)
    assertEquals(couponCode, client.couponCode(couponCode.id))
    assertEquals(2, client.offerDetail(offer).couponCodes.size)
  }

  // `VeraHubPreviewServer(kinds)` and one with every argument, as 0.3.0 and 0.3.1 compiled them.
  @Test
  fun codeCompiledAgainst03CreatesAPreview() {
    val marker = Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")
    val server = VeraHubPreviewServer::class.java
    val parameters =
      arrayOf(
        Set::class.java,
        String::class.java,
        Consent::class.java,
        VeraHubPreviewServer.RevealBehaviour::class.java,
        Long::class.java,
      )
    val kinds = setOf(BenefitKind.COUPON)
    val withDefaults =
      server
        .getConstructor(*parameters, Int::class.java, marker)
        .newInstance(kinds, null, null, null, 0L, 0b11110, null)
    assertEquals("preview-user", withDefaults.client.userId)
    withDefaults.client.signOut()

    val consent = Consent(analytics = false, personalisation = false)
    val succeed = VeraHubPreviewServer.RevealBehaviour.Succeed
    val withAll =
      server
        .getConstructor(*parameters, marker)
        .newInstance(kinds, "user-1", consent, succeed, 0L, null)
    assertEquals("user-1", withAll.client.userId)
    withAll.client.signOut()
  }

  @Test
  fun everyImageLoadsWithoutANetworkInTheSizeItStates() = previewTest { preview, _ ->
    val offers = preview.client.offers().loadNext()
    val brands =
      offers.map { it.brand } + preview.client.couponCodes().loadNext().map { it.offer.brand }
    val images =
      offers.flatMap { listOf(it.images.wide, it.images.square, it.images.tall) } +
        brands.flatMap { listOfNotNull(it.logo, it.logoWide) }
    assertTrue(images.size > 20)
    for (image in images) {
      val prefix = "data:image/png;base64,"
      assertTrue(image.url.startsWith(prefix))
      // A PNG's header: its signature, then the width and height at bytes 16 and 20.
      val png = ByteBuffer.wrap(Base64.getDecoder().decode(image.url.removePrefix(prefix)))
      assertEquals(0x89504E47.toInt(), png.getInt(0))
      assertEquals(listOf(image.width, image.height), listOf(png.getInt(16), png.getInt(20)))
    }
  }

  @Test
  fun aCodeCanBeReportedOnceADayAsOnADeployment() = previewTest { preview, _ ->
    val client = preview.client
    val held = client.couponCodes().loadNext().first()
    assertEquals(true, held.codeReport?.isAllowed)

    val result = client.reportCouponCode(held, "  Not valid at checkout. ")
    val report = assertIs<CodeReportResult.Reported>(result).report
    assertEquals(held.id, report.couponCodeId)
    assertEquals("Not valid at checkout.", report.comment)
    assertEquals(report.createdAt.plusSeconds(24L * 3600), report.nextReportAt)

    val after = client.couponCode(held.id)
    assertEquals(false, after.codeReport?.isAllowed)
    assertEquals(report.nextReportAt, after.codeReport?.nextReportAt)
    assertEquals(
      CodeReportResult.AlreadyReported(report.nextReportAt),
      client.reportCouponCode(held),
    )
    // A new code can be reported too.
    val offer = client.offers().loadNext().first()
    val revealed = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[1])).couponCode
    assertEquals(true, revealed.codeReport?.isAllowed)
    assertIs<CodeReportResult.Reported>(client.reportCouponCode(revealed.id))
    try {
      client.reportCouponCode("nope")
      fail("Expected COUPON_CODE_NOT_FOUND")
    } catch (e: VeraHubException) {
      assertEquals(VeraHubException.Kind.COUPON_CODE_NOT_FOUND, e.kind)
    }
  }

  @Test
  fun aReportedCodeCanBeReportedAgainAfterADay() = previewTest { preview, clock ->
    val client = preview.client
    val held = client.couponCodes().loadNext().first()
    val first = assertIs<CodeReportResult.Reported>(client.reportCouponCode(held)).report

    clock.sleep(24.0 * 3600)

    val after = client.couponCode(held.id)
    assertEquals(true, after.codeReport?.isAllowed)
    assertNull(after.codeReport?.nextReportAt)
    val second = assertIs<CodeReportResult.Reported>(client.reportCouponCode(held)).report
    assertTrue(second.nextReportAt > first.nextReportAt)
  }

  @Test
  fun aReportCanBeRefusedForAReasonTheSdkDoesNotKnow() =
    previewTest(
      report =
        VeraHubPreviewServer.CodeReportBehaviour.RefusedAtReport(
          VeraHubPreviewServer.CodeReportBehaviour.Refusal.NotAllowed,
        ),
    ) { preview, _ ->
      val client = preview.client
      val held = client.couponCodes().loadNext().first()
      assertEquals(true, held.codeReport?.isAllowed)
      assertNull(held.codeReport?.nextReportAt)
      val offer = client.offers().loadNext().first()
      val fresh = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[1])).couponCode
      assertEquals(true, fresh.codeReport?.isAllowed)

      assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(held, "Not valid."))
      assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(fresh))

      // Nothing was stored, so the code still says it can be reported.
      assertEquals(true, client.couponCode(held.id).codeReport?.isAllowed)
      assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(held))
    }

  @Test
  fun aReportCanFindTheCodeExpiredSinceTheScreenLoadedIt() =
    previewTest(
      report =
        VeraHubPreviewServer.CodeReportBehaviour.RefusedAtReport(
          VeraHubPreviewServer.CodeReportBehaviour.Refusal.Expired,
        ),
    ) { preview, clock ->
      val client = preview.client
      val held = client.couponCodes().loadNext().first()
      assertEquals(false, held.isExpired)
      assertEquals(true, held.codeReport?.isAllowed)
      val offer = client.offers().loadNext().first()
      val fresh = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[1])).couponCode
      assertEquals(false, fresh.isExpired)

      assertEquals(CodeReportResult.Expired, client.reportCouponCode(held))

      // The reported code now shows as expired; the other stays current until it is reported.
      val after = client.couponCode(held.id)
      assertTrue(after.isExpired)
      assertTrue(assertNotNull(after.expiresAt) <= clock.now())
      assertEquals(false, after.codeReport?.isAllowed)
      assertNull(after.codeReport?.nextReportAt)
      assertEquals(false, client.couponCode(fresh.id).isExpired)
      assertEquals(CodeReportResult.Expired, client.reportCouponCode(held))
      assertEquals(CodeReportResult.Expired, client.reportCouponCode(fresh))
      // As on a deployment, the held code answers a reveal of its coupon, expired or not.
      assertEquals(RevealResult.Revealed(after, created = false), client.reveal(offer.coupons[0]))
    }

  @Test
  fun codeWrittenForThePreviousPreviewStillCompiles() = runTest {
    // The public constructor's parameters by position, as 0.3 apps may pass them, with the
    // report behaviour after them.
    val kinds = setOf(BenefitKind.COUPON)
    val consent = Consent(analytics = false, personalisation = false)
    val previews =
      listOf(
        VeraHubPreviewServer(
          kinds,
          "preview-user",
          consent,
          VeraHubPreviewServer.RevealBehaviour.Succeed,
          Duration.ZERO,
        ),
        VeraHubPreviewServer(
          kinds,
          "preview-user",
          consent,
          VeraHubPreviewServer.RevealBehaviour.Succeed,
          Duration.ZERO,
          VeraHubPreviewServer.CodeReportBehaviour.NotAllowed,
        ),
      )
    try {
      assertEquals(
        listOf(true, false),
        previews.map { it.client.couponCodes().loadNext().first().codeReport?.isAllowed },
      )
    } finally {
      previews.forEach { it.client.signOut() }
    }
  }

  @Test
  fun codesCanBeShownAsNotAllowedToReport() =
    previewTest(report = VeraHubPreviewServer.CodeReportBehaviour.NotAllowed) { preview, _ ->
      val client = preview.client
      val held = client.couponCodes().loadNext().first()
      assertEquals(false, held.codeReport?.isAllowed)
      assertNull(held.codeReport?.nextReportAt)
      assertEquals(false, held.isExpired)
      val offer = client.offers().loadNext().first()
      val fresh = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[1])).couponCode
      assertEquals(false, fresh.codeReport?.isAllowed)
      assertNull(fresh.codeReport?.nextReportAt)

      assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(held))
      assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(fresh))
    }

  @Test
  fun codesCanBeShownExpired() =
    previewTest(report = VeraHubPreviewServer.CodeReportBehaviour.Expired) { preview, clock ->
      val client = preview.client
      val (held, expiredBefore) = client.couponCodes().loadNext()
      // The sample's expired code keeps its own date.
      assertEquals(Instant.parse("2026-11-15T22:59:59.000Z"), expiredBefore.expiresAt)
      assertTrue(held.isExpired)
      assertTrue(assertNotNull(held.expiresAt) <= clock.now())
      assertEquals(false, held.codeReport?.isAllowed)
      assertNull(held.codeReport?.nextReportAt)
      val offer = client.offers().loadNext().first()
      // A deployment never gives an expired code, so a new one is current and can be reported.
      val fresh = assertIs<RevealResult.Revealed>(client.reveal(offer.coupons[1])).couponCode
      assertEquals(false, fresh.isExpired)
      assertEquals(true, fresh.codeReport?.isAllowed)

      assertEquals(CodeReportResult.Expired, client.reportCouponCode(held))
      assertIs<CodeReportResult.Reported>(client.reportCouponCode(fresh))
      // As on a deployment, a held code answers a reveal of its coupon, expired or not.
      assertEquals(RevealResult.Revealed(held, created = false), client.reveal(offer.coupons[0]))
    }

  @Test
  fun aHeldCouponWhoseWaitRunsAnswersTheHeldCode() = previewTest { preview, clock ->
    val client = preview.client
    val offer = client.offers().loadNext().first()
    val held = client.couponCodes().loadNext().first()
    // The sample: the first coupon is held, and a new code comes when its waiting period ends.
    assertEquals(offer.coupons[0].id, held.coupon.id)
    val nextRevealAt = assertNotNull(client.offerDetail(offer).offer.coupons[0].nextRevealAt)
    assertTrue(nextRevealAt > clock.now())
    assertEquals(nextRevealAt, held.coupon.nextRevealAt)

    assertEquals(RevealResult.Revealed(held, created = false), client.reveal(offer.coupons[0]))
    assertEquals(2, client.couponCodes().loadNext().size)
  }

  @Test
  fun theSampleListsArePagedByTheChosenPageSize() = previewTest { preview, _ ->
    val client = preview.client
    val offer = client.offers(pageSize = 1).loadNext().first()
    client.reveal(offer.coupons[1])

    val couponCodes = client.couponCodes(pageSize = 1)
    val first = couponCodes.loadNext()
    assertEquals(false, couponCodes.isComplete)
    val second = couponCodes.loadNext()
    assertEquals(false, couponCodes.isComplete)
    val third = couponCodes.loadNext()

    assertEquals(1, first.size)
    assertEquals(1, second.size)
    assertEquals(1, third.size)
    assertTrue(couponCodes.isComplete)
    assertEquals(offer.coupons[1].id, first[0].coupon.id)
    assertEquals(offer.coupons[0].id, second[0].coupon.id)
    assertEquals(3, client.couponCodes().loadNext().size)
  }

  @Test
  fun unknownIdsAreNotFound() = previewTest { preview, _ ->
    val client = preview.client
    assertEquals(
      VeraHubException.Kind.COUPON_NOT_FOUND,
      runCatching { client.reveal("nope") }.exceptionOrNull().let { it as VeraHubException }.kind,
    )
    assertEquals(
      VeraHubException.Kind.COUPON_CODE_NOT_FOUND,
      runCatching { client.couponCode("nope") }
        .exceptionOrNull()
        .let { it as VeraHubException }
        .kind,
    )
  }

  @Test
  fun revealCanAnswerUnavailableAndStillGivesAHeldCode() =
    previewTest(
      VeraHubPreviewServer.RevealBehaviour.Unavailable(RevealUnavailableReason.SoldOut),
    ) { preview, _ ->
      val offer = preview.client.offers().loadNext().first()
      assertEquals(
        RevealResult.Unavailable(RevealUnavailableReason.SoldOut),
        preview.client.reveal(offer.coupons[1]),
      )
      // As on a deployment, the user who holds a code of a sold-out coupon gets that code.
      val held = preview.client.couponCodes().loadNext().first()
      assertEquals(
        RevealResult.Revealed(held, created = false),
        preview.client.reveal(offer.coupons[0]),
      )
    }

  @Test
  fun revealCanAnswerAReasonTheSdkDoesNotKnow() =
    previewTest(VeraHubPreviewServer.RevealBehaviour.Unavailable(RevealUnavailableReason.Other)) {
      preview,
      _ ->
      val offer = preview.client.offers().loadNext().first()
      assertEquals(
        RevealResult.Unavailable(RevealUnavailableReason.Other),
        preview.client.reveal(offer.coupons[1]),
      )
    }

  @Test
  fun theSampleCouponsAndCodesStayCurrentWhenThePreviewRunsLater() = runTest {
    val clock = TestClock(this, Instant.parse("2028-01-15T10:00:00Z"))
    val preview = preview(clock = clock)
    val now = clock.now()
    val offer = preview.client.offers().loadNext().first()
    assertTrue(offer.coupons.mapNotNull { it.endsAt }.all { it > now })
    val held = preview.client.couponCodes().loadNext().first()
    assertTrue(held.expiresAt!! > now)
    assertTrue(held.coupon.endsAt!! > now)
    assertTrue(!held.isExpired)
    val revealed = preview.client.reveal(offer.coupons[1]).couponCode!!
    assertTrue(revealed.expiresAt!! > now)
    preview.client.signOut()
  }

  @Test
  fun revealCanBeRateLimited() =
    previewTest(VeraHubPreviewServer.RevealBehaviour.RateLimited(42.seconds)) { preview, _ ->
      val offer = preview.client.offers().loadNext().first()
      val error = rateLimited { preview.client.reveal(offer.coupons[1]) }
      assertEquals(429, error.status)
      assertEquals("rate-limited", error.problemCode)
      assertEquals(42.seconds, error.retryAfter)
      assertEquals(2, preview.client.couponCodes().loadNext().size)
    }

  @Test
  fun aShortRateLimitIsWaitedOutBeforeTheRevealThrows() =
    previewTest(VeraHubPreviewServer.RevealBehaviour.RateLimited(2500.milliseconds)) {
      preview,
      clock ->
      val offer = preview.client.offers().loadNext().first()
      assertEquals(3.seconds, rateLimited { preview.client.reveal(offer.coupons[1]) }.retryAfter)
      assertEquals(2, clock.waits.count { it == 3.0 })
    }

  @Test
  fun anOutOfRangeRetryAfterIsKeptInTheApisRange() = runTest {
    for ((retryAfter, expected) in
      listOf(
        Duration.ZERO to 1.seconds,
        (-5).seconds to 1.seconds,
        Duration.INFINITE to 1.days,
        400.days to 1.days,
      )) {
      val preview = preview(VeraHubPreviewServer.RevealBehaviour.RateLimited(retryAfter))
      val offer = preview.client.offers().loadNext().first()
      assertEquals(
        expected,
        rateLimited { preview.client.reveal(offer.coupons[1]) }.retryAfter,
        "$retryAfter",
      )
      preview.client.signOut()
    }
  }

  @Test
  fun anUnknownOfferIsNotFound() = previewTest { preview, _ ->
    try {
      preview.client.offerDetail("nope")
      fail("Expected OFFER_NOT_FOUND")
    } catch (e: VeraHubException) {
      assertEquals(VeraHubException.Kind.OFFER_NOT_FOUND, e.kind)
    }
  }

  @Test
  fun recordsTheViewsTheClientSends() = previewTest { preview, _ ->
    val offer = preview.client.offers().loadNext().first()
    preview.client.offerBecameVisible(offer)
    testScheduler.advanceTimeBy(7_000)
    testScheduler.runCurrent()
    assertEquals(listOf(offer.id), preview.sentViews.map { it.offerId })
  }

  @Test
  fun thePublicConstructorNeedsNoAndroid() {
    val preview = VeraHubPreviewServer(setOf(BenefitKind.COUPON))
    assertEquals("preview-user", preview.client.userId)
    preview.client.signOut()
  }

  private suspend fun rateLimited(body: suspend () -> Any?): VeraHubException {
    try {
      val result = body()
      fail("Expected RATE_LIMITED, got $result")
    } catch (e: VeraHubException) {
      assertEquals(VeraHubException.Kind.RATE_LIMITED, e.kind)
      return e
    }
  }
}
