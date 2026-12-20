package io.verahub.sdk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An unreadable answer is named by what could not be read, never by a value from it: the log and
 * the error stay free of codes and comments however the answer is malformed.
 */
class UnreadableAnswerTest : ApiTest() {
  private val couponCodeId = "019a8f2e-7c41-7d30-9b5e-3f0c2a6d8e14"
  private val reportsPath = "/v1/me/coupon-codes/$couponCodeId/reports"

  private class Case(
    val description: String,
    val path: String,
    val body: String,
    /** What the log and the error name instead. */
    val reason: String,
    val call: suspend (VeraHubClient) -> Any?,
  )

  private fun reveal(body: String, description: String, reason: String) =
    Case(description, "/v1/me/coupon-codes", body, reason) { it.reveal("c-1") }

  private fun report(body: String, description: String, reason: String) =
    Case(description, reportsPath, body, reason) {
      it.reportCouponCode(couponCodeId, comment = "a note")
    }

  private val revealed = fixture("responses/revealCoupon.201")
  private val reported = fixture("responses/reportCouponCode.201")

  private val cases =
    listOf(
      reveal(
        revealed.replace("\"ALPEN-7K4Q-92XD\",", "\"$MARKER\"x,"),
        "a syntax error right after a code",
        "it is not JSON",
      ),
      reveal(
        revealed.replace("\"ALPEN-7K4Q-92XD\",", "$MARKER,"),
        "a code that is not a JSON string",
        "code is not a string",
      ),
      reveal(
        revealed.replace(
          "\"2027-03-31T21:59:59.000Z\",\n  \"expired\"",
          "\"$MARKER\",\n  \"expired\"",
        ),
        "a code in a date field",
        "expiresAt is not an RFC 3339 date-time",
      ),
      report(
        reported.replace(
          "\"The shop says the code is not valid.\"",
          "\"my $MARKER note\"x",
        ),
        "a syntax error right after a comment",
        "it is not JSON",
      ),
      report(
        reported.replace("\"2026-12-07T18:05:00.000Z\"", "\"my $MARKER note\""),
        "a comment in a date field",
        "createdAt is not an RFC 3339 date-time",
      ),
      report(
        reported.replace("\"019a9a41-5b20-7c83-8e1f-2d4b6c8a0f35\"", "[\"my $MARKER note\"]"),
        "a comment in a field of another type",
        "id is not a string",
      ),
      report(
        reported.replace(
          "\"The shop says the code is not valid.\"",
          "{\"text\": \"my $MARKER note\"}",
        ),
        "a comment field of another type",
        "comment is not a string",
      ),
      report(
        "[\"my $MARKER note\"]",
        "an answer that is not an object",
        "the answer is not an object",
      ),
      report(
        reported
          .replace("\"The shop says the code is not valid.\"", "\"my $MARKER note\"")
          .replace("\"id\": \"019a9a41-5b20-7c83-8e1f-2d4b6c8a0f35\",", ""),
        "a missing field beside a comment",
        "id is missing",
      ),
      reveal(
        revealed
          .replace("\"width\": 512", "\"width\": 123456789012345678901234567890")
          .replace("\"ALPEN-7K4Q-92XD\"", "\"$MARKER\""),
        "a number too large beside a code",
        "width is not an integer",
      ),
      report("{\"comment\": x$MARKER}", "an unquoted comment", "id is missing"),
    )

  @Test
  fun anUnreadableAnswerKeepsItsValuesOutOfTheLogAndTheError() = runClientTest {
    for (case in cases) {
      val api = FakeApi()
      api.on("POST", case.path, Answer(201, case.body))
      val log = LogLines()
      val client = makeClient(api, log = log)

      val error = veraHubException { case.call(client) }

      assertEquals(VeraHubException.Kind.UNEXPECTED, error.kind, case.description)
      val lines = log.lines.filter { "cannot read the answer" in it }
      assertEquals(1, lines.size, "${case.description}: ${log.lines}")
      assertTrue(
        lines[0].endsWith(": cannot read the answer: ${case.reason}"),
        "${case.description}: $lines",
      )
      assertTrue(error.message.endsWith(": ${case.reason}."), "${case.description}: $error")
      val texts = log.lines + error.toString() + error.message
      assertEquals(emptyList(), texts.filter { MARKER in it }, case.description)
    }
  }

  @Test
  fun aSkippedListItemKeepsItsValuesOutOfTheLog() = runClientTest {
    val list =
      lastPage("responses/listCouponCodes.200")
        .replace("\"revealedAt\":\"2026-11-23T09:30:00.000Z\"", "\"revealedAt\":\"$MARKER\"")
    val api = FakeApi()
    api.on("GET", "/v1/me/coupon-codes", Answer.okJson(list))
    val log = LogLines()
    val client = makeClient(api, log = log)

    val codes = client.couponCodes().loadNext()

    assertEquals(emptyList(), codes)
    assertEquals(
      listOf(
        "Skipped an item of the coupon codes this SDK version cannot read: revealedAt is not an RFC 3339 date-time",
      ),
      log.lines.filter { "Skipped an item" in it },
    )
    assertEquals(emptyList(), log.lines.filter { MARKER in it })
  }

  private companion object {
    // Short enough to show up whole in a parser's text around an error.
    const val MARKER = "SECRET"
  }
}
