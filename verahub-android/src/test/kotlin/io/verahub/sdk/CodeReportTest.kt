package io.verahub.sdk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CodeReportTest : ApiTest() {
  private val couponCodeId = "019a8f2e-7c41-7d30-9b5e-3f0c2a6d8e14"
  private val reportsPath = "/v1/me/coupon-codes/$couponCodeId/reports"

  @Test
  fun aReportWithACommentSendsItAndReadsTheReport() = runClientTest {
    val api = FakeApi()
    api.on("POST", reportsPath, Answer(201, fixture("responses/reportCouponCode.201")))
    val client = makeClient(api)

    val result = client.reportCouponCode(couponCodeId, "The shop says the code is not valid.")

    val report = (result as CodeReportResult.Reported).report
    assertEquals("019a9a41-5b20-7c83-8e1f-2d4b6c8a0f35", report.id)
    assertEquals(couponCodeId, report.couponCodeId)
    assertEquals("The shop says the code is not valid.", report.comment)
    assertEquals(date("2026-12-07T18:05:00.000Z"), report.createdAt)
    assertEquals(date("2026-12-08T18:05:00.000Z"), report.nextReportAt)
    val sent = api.received("POST", reportsPath).single()
    assertEquals(fixtureObject("requests/reportCouponCode"), sent.bodyJson)
    assertTrue(sent.query.isEmpty())
    client.signOut()
  }

  // The fake API refuses a body the spec does not take, so each of these is one VeraHub stores.
  @Test
  fun aCommentIsSentAsVeraHubTakesIt() = runClientTest {
    val sentFor =
      mapOf(
        "a\r\nb\rc\nd" to "a\nb\nc\nd",
        "a\tb\u0000c\u007Fd\u0085e" to "a b c d e",
        "😀".repeat(499) + "\r\nend" to "😀".repeat(499) + "\n",
        "😀".repeat(498) + "\u00A0\n" to "😀".repeat(498) + "\u00A0\n",
      )
    val api = FakeApi()
    api.on("POST", reportsPath, Answer(201, fixture("responses/reportCouponCode.201")))
    val client = makeClient(api)
    for (typed in sentFor.keys) client.reportCouponCode(couponCodeId, typed)
    assertEquals(
      sentFor.values.map { buildJsonObject { put("comment", it) } },
      api.received("POST", reportsPath).map { it.bodyJson },
    )
    client.signOut()
  }

  @Test
  fun aReportWithoutACommentSendsAnEmptyObject() = runClientTest {
    val api = FakeApi()
    val answer = fixtureObject("responses/reportCouponCode.201").with("comment" to null)
    api.on("POST", reportsPath, Answer(201, answer.toString()))
    api.on("GET", "/v1/me/coupon-codes/$couponCodeId", Answer.ok("responses/getCouponCode.200"))
    val client = makeClient(api)
    val couponCode = client.couponCode(couponCodeId)

    val result = client.reportCouponCode(couponCode)

    assertNull(result.report?.comment)
    assertEquals(listOf("{}"), api.received("POST", reportsPath).map { it.body })
    client.signOut()
  }

  @Test
  fun aCodeReportedWithinADayIsAResultWithWhenItCanBeReportedAgain() = runClientTest {
    val api = FakeApi()
    api.on("POST", reportsPath, Answer.problem("already-reported"))
    val client = makeClient(api)
    val result = client.reportCouponCode(couponCodeId)
    assertEquals(CodeReportResult.AlreadyReported(date("2026-12-08T18:05:00.000Z")), result)
    assertNull(result.report)
    client.signOut()
  }

  @Test
  fun anExpiredCodeIsAResult() = runClientTest {
    val api = FakeApi()
    api.on("POST", reportsPath, Answer.problem("coupon-code-expired"))
    val client = makeClient(api)
    assertEquals(CodeReportResult.Expired, client.reportCouponCode(couponCodeId))
    client.signOut()
  }

  @Test
  fun aCodeTheUserDoesNotHoldIsCouponCodeNotFound() = runClientTest {
    val api = FakeApi()
    api.on("POST", "/v1/me/coupon-codes/cc-1/reports", Answer.problem("coupon-code-not-found"))
    val client = makeClient(api)
    assertEquals(
      VeraHubException.Kind.COUPON_CODE_NOT_FOUND,
      veraHubException { client.reportCouponCode("cc-1") }.kind,
    )
    // An id no coupon code can have is not sent.
    for (id in listOf("", ".", "..", "a".repeat(65))) {
      assertEquals(
        VeraHubException.Kind.COUPON_CODE_NOT_FOUND,
        veraHubException { client.reportCouponCode(id) }.kind,
      )
    }
    assertEquals(1, api.received.count { it.path.endsWith("/reports") })
    client.signOut()
  }

  @Test
  fun anIdIsOneEncodedPathSegment() = runClientTest {
    val api = FakeApi()
    api.on("POST", "/v1/me/coupon-codes/a/b?c/reports", Answer.problem("coupon-code-not-found"))
    val client = makeClient(api)
    veraHubException { client.reportCouponCode("a/b?c") }
    assertEquals(
      listOf("/v1/me/coupon-codes/a%2Fb%3Fc/reports"),
      api.received.filter { it.method == "POST" }.map { it.rawPath },
    )
    client.signOut()
  }

  @Test
  fun anAlreadyReportedAnswerWithoutItsTimeIsUnexpected() = runClientTest {
    val api = FakeApi()
    val problem = fixtureObject("problems/already-reported").with("nextReportAt" to null)
    api.on("POST", reportsPath, Answer(409, problem.toString()))
    val client = makeClient(api)
    val error = veraHubException { client.reportCouponCode(couponCodeId) }
    assertEquals(VeraHubException.Kind.UNEXPECTED, error.kind)
    assertEquals("already-reported", error.problemCode)
    client.signOut()
  }

  @Test
  fun aConflictThisVersionDoesNotKnowIsNotAllowed() = runClientTest {
    val api = FakeApi()
    // A refusal code a later API version could answer, and a conflict without a readable code.
    val bodies =
      ArrayDeque(
        listOf(
          """{"type":"/problems/later","code":"later","title":"Conflict","status":409}""",
          "<html>Conflict</html>",
        ),
      )
    api.on("POST", reportsPath) { Answer(409, synchronized(bodies) { bodies.removeFirst() }) }
    val client = makeClient(api)
    repeat(2) { assertEquals(CodeReportResult.NotAllowed, client.reportCouponCode(couponCodeId)) }
    client.signOut()
  }

  @Test
  fun anotherRefusalStatusIsStillAnError() = runClientTest {
    val api = FakeApi()
    api.on("POST", reportsPath, Answer.problem("request-invalid"))
    val client = makeClient(api)
    val error = veraHubException { client.reportCouponCode(couponCodeId, "ok") }
    assertEquals(VeraHubException.Kind.UNEXPECTED, error.kind)
    assertEquals(400, error.status)
    client.signOut()
  }

  @Test
  fun aCouponCodeReadsWhetherItCanBeReported() = runClientTest {
    val api = FakeApi()
    api.on("GET", "/v1/me/coupon-codes/$couponCodeId", Answer.ok("responses/getCouponCode.200"))
    val blocked =
      fixtureObject("responses/getCouponCode.200")
        .with(
          "codeReport" to
            buildJsonObject {
              put("allowed", false)
              put("nextReportAt", "2026-12-08T18:05:00.000Z")
            },
        )
    api.on("GET", "/v1/me/coupon-codes/blocked", Answer.okJson(blocked.toString()))
    val client = makeClient(api)

    assertEquals(
      CodeReportState(isAllowed = true, nextReportAt = null),
      client.couponCode(couponCodeId).codeReport,
    )
    assertEquals(
      CodeReportState(isAllowed = false, nextReportAt = date("2026-12-08T18:05:00.000Z")),
      client.couponCode("blocked").codeReport,
    )
    client.signOut()
  }

  @Test
  fun aCouponCodeWithoutCodeReportOrWithAnUnreadableOneStillReads() = runClientTest {
    val api = FakeApi()
    val without = fixtureObject("responses/getCouponCode.200").with("codeReport" to null)
    val unreadable =
      fixtureObject("responses/getCouponCode.200").with("codeReport" to JsonPrimitive("yes"))
    api.on("GET", "/v1/me/coupon-codes/older", Answer.okJson(without.toString()))
    api.on("GET", "/v1/me/coupon-codes/odd", Answer.okJson(unreadable.toString()))
    val client = makeClient(api)
    for (id in listOf("older", "odd")) {
      val couponCode = client.couponCode(id)
      assertEquals("ALPEN-7K4Q-92XD", couponCode.code)
      assertNull(couponCode.codeReport)
    }
    client.signOut()
  }

  @Test
  fun everyFixtureWithACouponCodeCarriesItsCodeReport() = runClientTest {
    val api = FakeApi()
    api.on("GET", "/v1/me/coupon-codes", Answer.okJson(lastPage("responses/listCouponCodes.200")))
    api.on("GET", "/v1/me/offers/o-1", Answer.ok("responses/getOffer.200"))
    api.on("POST", "/v1/me/coupon-codes", Answer(201, fixture("responses/revealCoupon.201")))
    val client = makeClient(api)
    val allowed = CodeReportState(isAllowed = true, nextReportAt = null)
    // The second is expired, so it cannot be reported.
    val expired = CodeReportState(isAllowed = false, nextReportAt = null)
    assertEquals(listOf(allowed, expired), client.couponCodes().loadNext().map { it.codeReport })
    assertEquals(listOf(allowed), client.offerDetail("o-1").couponCodes.map { it.codeReport })
    assertEquals(allowed, client.reveal("c-1").couponCode?.codeReport)
    client.signOut()
  }
}
