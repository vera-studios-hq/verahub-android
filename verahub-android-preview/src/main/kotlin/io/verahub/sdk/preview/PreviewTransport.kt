package io.verahub.sdk.preview

import io.verahub.sdk.RevealUnavailableReason
import io.verahub.sdk.internal.HttpRequest
import io.verahub.sdk.internal.HttpResponse
import io.verahub.sdk.internal.Transport
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.time.Duration
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Answers the client's requests as the publisher API would, from the fixtures, and keeps what the
 * user reveals in memory.
 */
internal class PreviewTransport(
  private val reveal: VeraHubPreviewServer.RevealBehaviour,
  private val report: VeraHubPreviewServer.CodeReportBehaviour,
  private val latency: Duration,
  /** The client's time, which reports and their 24-hour window go by. */
  private val clock: () -> Instant,
) : Transport {
  private val lock = Any()
  private val now = clock()

  /**
   * When a coupon with a waiting period gives a new code: a month after the preview started, so it
   * is always ahead, as a deployment shows it only while the user waits.
   */
  private val nextRevealAt = format.format(now.plusSeconds(30L * 24 * 3600))

  /**
   * When a sample coupon ends and a sample code expires: a year after the preview started, so the
   * sample never shows an ended coupon or an expired code that says it is not expired. The sample's
   * expired code stays as it is.
   */
  private val later = format.format(now.plusSeconds(365L * 24 * 3600))

  /** The user's coupon codes, newest first, as the coupon-code list carries them. */
  private val couponCodes: MutableList<JsonObject> =
    fixture("responses/listCouponCodes.200")["items"]!!
      .jsonArray
      .map { code ->
        val held = code.jsonObject
        heldAtStart(
          withPreviewCode(
            held.with(
              "coupon" to shifted(held["coupon"]!!.jsonObject),
              "expiresAt" to
                held["expiresAt"]?.let { if (held.isExpired) it else JsonPrimitive(later) },
            ),
          ),
          now,
        )
      }
      .toMutableList()
  private val views = mutableListOf<VeraHubPreviewServer.SentView>()

  val sentViews: List<VeraHubPreviewServer.SentView>
    get() = synchronized(lock) { views.toList() }

  override suspend fun send(request: HttpRequest): HttpResponse {
    if (latency.isPositive()) delay(latency.inWholeMilliseconds)
    val uri = URI(request.url)
    val path = uri.path.split("/").filter { it.isNotEmpty() }.drop(2)
    val query =
      uri.rawQuery?.split("&")?.map { pair ->
        val parts = pair.split("=", limit = 2)
        decode(parts[0]) to decode(parts.getOrElse(1) { "" })
      } ?: emptyList()
    val body =
      request.body?.let {
        runCatching { Json.parseToJsonElement(it.toString(Charsets.UTF_8)) as? JsonObject }
          .getOrNull()
      }
    val (status, answer) =
    // Every request with a user token states the kinds the app shows; the API refuses one that
    // does not.
    if (request.headers["VeraHub-Benefit-Kinds"].isNullOrBlank()) problem("request-invalid")
      else
        synchronized(lock) {
          reopenCodeReports()
          route(request.method, path, query, body)
        }
    val headers =
      mutableMapOf(
        "Content-Type" to if (status < 400) "application/json" else "application/problem+json",
        "X-Request-Id" to "preview-${UUID.randomUUID().toString().take(8)}",
      )
    if (status == 429 && reveal is VeraHubPreviewServer.RevealBehaviour.RateLimited) {
      // As a deployment sends it: whole seconds, at least 1; at most the day the client takes.
      val seconds = reveal.retryAfter.inWholeMilliseconds / 1000.0
      headers["Retry-After"] = ceil(seconds.coerceIn(1.0, 86_400.0)).toLong().toString()
    }
    return HttpResponse(status, headers, answer?.toString()?.toByteArray() ?: ByteArray(0))
  }

  /** The answer to `method /v1/me/<path>`; called with the lock held. */
  private fun route(
    method: String,
    path: List<String>,
    query: List<Pair<String, String>>,
    body: JsonObject?,
  ): Pair<Int, JsonObject?> {
    // `offers/<offerId>` and `coupon-codes/<couponCodeId>` match as `offers/*` and so on.
    val id = path.getOrElse(1) { "" }
    val route =
      "$method " +
        (if (path.size > 1) listOf(path[0], "*") + path.drop(2) else path).joinToString("/")
    return when (route) {
      "GET offers" -> {
        val list = fixture("responses/listOffers.200")
        var items = sampleOffers().map { offerNow(it) }
        val category = query.firstOrNull { it.first == "category" }?.second
        if (category != null) {
          items = items.filter { offer ->
            offer["categories"]!!.jsonArray.any {
              it.jsonObject["key"]?.jsonPrimitive?.content == category
            }
          }
        }
        // A list's later pages keep the feed load of its first, as the API's do.
        val feedId = SamplePages.list(query) ?: UUID.randomUUID().toString()
        val page =
          SamplePages.page(items, feedId, { it["id"]?.jsonPrimitive?.content }, query)
            ?: return problem("cursor-invalid")
        200 to
          list.with(
            "items" to JsonArray(page.first),
            "feedId" to JsonPrimitive(feedId),
            "nextCursor" to page.second?.let { JsonPrimitive(it) },
          )
      }
      "GET offers/*" -> {
        val offer =
          sampleOffers().firstOrNull { it["id"]?.jsonPrimitive?.content == id }
            ?: return problem("offer-not-found")
        200 to
          offerNow(offer).with("couponCodes" to JsonArray(couponCodes.filter { it.offerId == id }))
      }
      "GET categories" -> 200 to fixture("responses/listCategories.200")
      "GET coupon-codes" -> {
        val page =
          SamplePages.page(
            couponCodes.toList(),
            "coupon-codes",
            { it["id"]?.jsonPrimitive?.content },
            query,
          ) ?: return problem("cursor-invalid")
        200 to
          JsonObject(
            buildMap {
              put("items", JsonArray(page.first))
              page.second?.let { put("nextCursor", JsonPrimitive(it)) }
            },
          )
      }
      "GET coupon-codes/*" ->
        couponCodes.firstOrNull { it["id"]?.jsonPrimitive?.content == id }?.let { 200 to it }
          ?: problem("coupon-code-not-found")
      "POST coupon-codes" -> {
        val couponId =
          (body?.get("couponId") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return problem("request-invalid")
        revealCoupon(couponId)
      }
      "POST coupon-codes/*/reports" -> {
        // The client sends only a comment VeraHub takes.
        reportCouponCode(id, (body?.get("comment") as? JsonPrimitive)?.content)
      }
      "PUT consent" -> {
        val analytics = (body?.get("analytics") as? JsonPrimitive)?.booleanOrNull
        val personalisation = (body?.get("personalisation") as? JsonPrimitive)?.booleanOrNull
        if (analytics == null || personalisation == null) return problem("request-invalid")
        200 to
          JsonObject(
            mapOf(
              "analytics" to JsonPrimitive(analytics),
              "personalisation" to JsonPrimitive(personalisation),
              "updatedAt" to JsonPrimitive(format.format(Instant.now())),
            ),
          )
      }
      "POST events" -> {
        for (event in
          (body?.get("events") as? JsonArray ?: JsonArray(emptyList())).mapNotNull {
            it as? JsonObject
          }) {
          if (event["name"]?.jsonPrimitive?.content != "offerViewed") continue
          val properties = event["properties"] as? JsonObject ?: continue
          val offerId = properties["offerId"]?.jsonPrimitive?.content ?: continue
          val feedId = properties["feedId"]?.jsonPrimitive?.content ?: continue
          val occurredAt =
            event["occurredAt"]?.jsonPrimitive?.content?.let {
              runCatching { Instant.parse(it) }.getOrNull()
            } ?: Instant.now()
          views += VeraHubPreviewServer.SentView(offerId, feedId, occurredAt)
        }
        204 to null
      }
      else ->
        404 to
          JsonObject(
            mapOf(
              "type" to JsonPrimitive("about:blank"),
              "title" to JsonPrimitive("Not Found"),
              "status" to JsonPrimitive(404),
            ),
          )
    }
  }

  private fun revealCoupon(couponId: String): Pair<Int, JsonObject?> {
    val (offer, coupon) =
      sampleOffers().firstNotNullOfOrNull { offer ->
        offer["coupons"]!!
          .jsonArray
          .map { it.jsonObject }
          .firstOrNull { it["id"]?.jsonPrimitive?.content == couponId }
          ?.let { offer to it }
      } ?: return problem("coupon-not-found")
    // The reveal limit counts before anything else, as on a deployment.
    if (reveal is VeraHubPreviewServer.RevealBehaviour.RateLimited) return problem("rate-limited")
    // As the API answers: the code the user holds of the coupon, whatever has happened to the
    // coupon since, unless a reveal gives them a new one, as for the sample's expired code.
    val held = couponCodes.firstOrNull { it["coupon"]!!.jsonObject["id"] == coupon["id"] }
    if (held != null && !held["coupon"]!!.jsonObject["revealsNewCode"]!!.jsonPrimitive.boolean) {
      return 200 to held
    }
    when (reveal) {
      is VeraHubPreviewServer.RevealBehaviour.Unavailable ->
        return when (reveal.reason) {
          RevealUnavailableReason.SoldOut -> problem("sold-out")
          RevealUnavailableReason.QuotaReached -> problem("quota-reached")
          RevealUnavailableReason.NotAvailable -> problem("not-available")
          // A conflict this SDK version does not know, as a later API version could answer.
          else -> 409 to unknownConflict
        }
      is VeraHubPreviewServer.RevealBehaviour.RateLimited,
      VeraHubPreviewServer.RevealBehaviour.Succeed -> {}
    }
    // A new code is the user's for good, except of a coupon that gives another one after a waiting
    // period: the one the sample's reveal is of, and one that gave the user a code before.
    val sample = fixture("responses/revealCoupon.201")["coupon"]!!.jsonObject
    val waits = JsonPrimitive(nextRevealAt).takeIf { sample["id"] == coupon["id"] || held != null }
    val source =
      shifted(
        coupon.with(
          "clickOut" to null,
          "nextRevealAt" to waits,
          "revealsNewCode" to JsonPrimitive(false),
        ),
      )
    val code =
      withPreviewCode(
        JsonObject(
          mapOf(
            "id" to JsonPrimitive(UUID.randomUUID().toString()),
            "code" to JsonPrimitive(""),
            "revealedAt" to JsonPrimitive(format.format(Instant.now())),
            "expiresAt" to JsonPrimitive(later),
            "expired" to JsonPrimitive(false),
            "clickOut" to coupon["clickOut"]!!,
            "coupon" to source,
            "offer" to
              JsonObject(
                mapOf(
                  "id" to offer["id"]!!,
                  "listed" to JsonPrimitive(true),
                  "brand" to offer["brand"]!!,
                ),
              ),
            "codeReport" to JsonObject(mapOf("allowed" to JsonPrimitive(true))),
          ),
        ),
      )
    val revealed =
      if (report == VeraHubPreviewServer.CodeReportBehaviour.NotAllowed) {
        code.with("codeReport" to notAllowed)
      } else {
        code
      }
    // Every code of a coupon says the same about the coupon.
    couponCodes.replaceAll {
      if (it["coupon"]!!.jsonObject["id"] == coupon["id"]) it.with("coupon" to source) else it
    }
    couponCodes.add(0, revealed)
    return 201 to revealed
  }

  /**
   * A code report as a deployment answers it: once per coupon code in 24 hours, not for an expired
   * one; the coupon code's `codeReport` then says when it can be reported again.
   */
  private fun reportCouponCode(id: String, comment: String?): Pair<Int, JsonObject?> {
    val index = couponCodes.indexOfFirst { it["id"]?.jsonPrimitive?.content == id }
    if (index < 0) return problem("coupon-code-not-found")
    val couponCode = couponCodes[index]
    if (couponCode.isExpired) {
      return problem("coupon-code-expired")
    }
    val refusal = (report as? VeraHubPreviewServer.CodeReportBehaviour.RefusedAtReport)?.refusal
    // A refusal this SDK version does not know, as a later API version could answer.
    if (
      report == VeraHubPreviewServer.CodeReportBehaviour.NotAllowed ||
        refusal == VeraHubPreviewServer.CodeReportBehaviour.Refusal.NotAllowed
    ) {
      return 409 to unknownConflict
    }
    // The code expired after the screen loaded it, so it now shows as expired.
    if (refusal == VeraHubPreviewServer.CodeReportBehaviour.Refusal.Expired) {
      couponCodes[index] = expired(couponCode, clock())
      return problem("coupon-code-expired")
    }
    val now = clock()
    val blocked =
      (couponCode["codeReport"] as? JsonObject)?.get("nextReportAt")?.jsonPrimitive?.content
    if (blocked != null && Instant.parse(blocked).isAfter(now)) {
      return 409 to
        fixture("problems/already-reported").with("nextReportAt" to JsonPrimitive(blocked))
    }
    val nextReportAt = JsonPrimitive(format.format(now.plusSeconds(24L * 3600)))
    couponCodes[index] =
      couponCode.with(
        "codeReport" to
          JsonObject(mapOf("allowed" to JsonPrimitive(false), "nextReportAt" to nextReportAt)),
      )
    // Stored trimmed, and an empty or blank comment as none.
    val stored = comment?.trim()?.takeIf { it.isNotEmpty() }
    return 201 to
      JsonObject(
        mapOf(
          "id" to JsonPrimitive(UUID.randomUUID().toString()),
          "couponCodeId" to JsonPrimitive(id),
          "createdAt" to JsonPrimitive(format.format(now)),
          "nextReportAt" to nextReportAt,
        ) + listOfNotNull(stored?.let { "comment" to JsonPrimitive(it) }),
      )
  }

  /**
   * Turns each coupon code whose report window has passed reportable again, as a deployment shows
   * it; called with the lock held.
   */
  private fun reopenCodeReports() {
    val now = clock()
    for (index in couponCodes.indices) {
      val until =
        (couponCodes[index]["codeReport"] as? JsonObject)
          ?.get("nextReportAt")
          ?.jsonPrimitive
          ?.content ?: continue
      if (!Instant.parse(until).isAfter(now)) {
        couponCodes[index] =
          couponCodes[index].with(
            "codeReport" to JsonObject(mapOf("allowed" to JsonPrimitive(true))),
          )
      }
    }
  }

  /**
   * A code the user holds when the preview starts, as the preview's
   * [VeraHubPreviewServer.CodeReportBehaviour] shows it: not allowed to report, or expired at [at],
   * as a deployment shows an expired code.
   */
  private fun heldAtStart(couponCode: JsonObject, at: Instant): JsonObject =
    when (report) {
      VeraHubPreviewServer.CodeReportBehaviour.Succeed,
      is VeraHubPreviewServer.CodeReportBehaviour.RefusedAtReport -> couponCode
      VeraHubPreviewServer.CodeReportBehaviour.NotAllowed ->
        couponCode.with("codeReport" to notAllowed)
      VeraHubPreviewServer.CodeReportBehaviour.Expired ->
        if (couponCode.isExpired) couponCode else expired(couponCode, at)
    }

  /** [couponCode] expired at [at], as a deployment shows an expired code: it cannot be reported. */
  private fun expired(couponCode: JsonObject, at: Instant): JsonObject =
    couponCode.with(
      "expiresAt" to JsonPrimitive(format.format(at)),
      "expired" to JsonPrimitive(true),
      "codeReport" to notAllowed,
    )

  /**
   * [offer] as it stands for the user: a coupon they hold a code of says what the code's coupon
   * says about a new one, and one they hold none of gives them their first.
   */
  private fun offerNow(offer: JsonObject): JsonObject =
    offer.with(
      "coupons" to
        JsonArray(
          offer["coupons"]!!.jsonArray.map { entry ->
            val coupon = entry.jsonObject
            val held =
              couponCodes.map { it["coupon"]!!.jsonObject }.firstOrNull { it["id"] == coupon["id"] }
            shifted(
              coupon.with(
                "nextRevealAt" to held?.get("nextRevealAt"),
                "revealsNewCode" to (held?.get("revealsNewCode") ?: JsonPrimitive(true)),
              ),
            )
          },
        ),
    )

  /** [coupon] with its waiting period, if it has one, ending at [nextRevealAt]. */
  private fun shifted(coupon: JsonObject): JsonObject =
    coupon.with(
      "nextRevealAt" to coupon["nextRevealAt"]?.let { JsonPrimitive(nextRevealAt) },
      "endsAt" to coupon["endsAt"]?.let { JsonPrimitive(later) },
    )

  private companion object {
    val format: DateTimeFormatter =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .withZone(ZoneOffset.UTC)

    /** A coupon code's offer id. */
    val JsonObject.offerId: String?
      get() = this["offer"]!!.jsonObject["id"]?.jsonPrimitive?.content

    val JsonObject.isExpired: Boolean
      get() = this["expired"]?.jsonPrimitive?.booleanOrNull == true

    /** The offers of the sample's list, which every other route of the preview answers from too. */
    fun sampleOffers(): List<JsonObject> =
      fixture("responses/listOffers.200")["items"]!!.jsonArray.map { it.jsonObject }

    fun fixture(name: String): JsonObject =
      Json.parseToJsonElement(fixtures.getValue(name)).jsonObject

    /** A coupon code's `codeReport` when it cannot be reported, with no time to try again. */
    val notAllowed = JsonObject(mapOf("allowed" to JsonPrimitive(false)))

    /** A refusal of a reveal or a report with a code no SDK version knows yet. */
    val unknownConflict =
      JsonObject(
        mapOf(
          "type" to JsonPrimitive("/problems/preview-conflict"),
          "code" to JsonPrimitive("preview-conflict"),
          "title" to JsonPrimitive("Conflict"),
          "status" to JsonPrimitive(409),
          "detail" to
            JsonPrimitive("The preview answers a refusal this SDK version does not know."),
        ),
      )

    fun problem(code: String): Pair<Int, JsonObject> {
      val problem = fixture("problems/$code")
      return problem["status"]!!.jsonPrimitive.intOrNull!! to problem
    }

    fun JsonObject.with(vararg changes: Pair<String, JsonElement?>): JsonObject =
      JsonObject(
        toMutableMap().apply {
          for ((key, value) in changes) if (value == null) remove(key) else put(key, value)
        },
      )

    /** [couponCode] with its code replaced by a visibly fake one. */
    fun withPreviewCode(couponCode: JsonObject): JsonObject {
      val letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
      val code = "PREVIEW-" + (1..4).map { letters.random() }.joinToString("")
      return couponCode.with("code" to JsonPrimitive(code))
    }

    fun decode(text: String): String = java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
  }
}
