package io.verahub.sdk

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * The log never contains the `userId`, and names a failed background send as every VeraHub SDK
 * does.
 */
class LogTest : ApiTest() {
  /** A `user-mismatch` whose server-written text quotes the `userId`. */
  private val mismatch =
    Answer(
      403,
      fixtureObject("problems/user-mismatch")
        .with("detail" to JsonPrimitive("The token belongs to another user than $USER_ID."))
        .toString(),
    )

  @Test
  fun aConsentRefusedForAnotherUserIsLoggedWithoutTheUserId() = runClientTest {
    val api = FakeApi()
    api.on("PUT", "/v1/me/consent", mismatch)
    val log = LogLines()
    makeClient(api, userId = USER_ID, log = log)
    settle()

    assertTrue(
      "Sending the consent failed; it is sent again later: HTTP 403 user-mismatch [request req-1]" in
        log.lines,
      "${log.lines}",
    )
    assertEquals(emptyList(), log.lines.filter { USER_ID in it })
  }

  @Test
  fun viewsRefusedForAnotherUserAreLoggedWithoutTheUserId() = runClientTest {
    val api = FakeApi()
    api.on("POST", "/v1/me/events", mismatch)
    api.on("GET", "/v1/me/categories", mismatch)
    val log = LogLines()
    val harness = ViewHarness(this, api = api, userId = USER_ID, log = log)

    val offer = harness.feed()[0]
    val error = veraHubException { harness.client.categories() }
    assertEquals(VeraHubException.Kind.USER_MISMATCH, error.kind)
    harness.client.offerBecameVisible(offer)
    harness.pass(6.0)

    assertTrue(
      "Sending 1 offer views failed: HTTP 403 user-mismatch [request req-4]" in log.lines,
      "${log.lines}",
    )
    assertEquals(emptyList(), log.lines.filter { USER_ID in it })
  }

  @Test
  fun anExceptionOfTheTokenCallbackIsLoggedByItsTypeOnly() = runClientTest {
    val log = LogLines()
    makeClient(
      FakeApi(),
      userId = USER_ID,
      log = log,
      tokenCallback = { throw IOException("https://backend.invalid/token?user=$it") },
    )
    settle()

    assertEquals(
      listOf(
        "Sending the consent failed; it is sent again later: the token callback threw java.io.IOException",
      ),
      log.lines,
    )
  }

  private companion object {
    const val USER_ID = "user-48151623"
  }
}
