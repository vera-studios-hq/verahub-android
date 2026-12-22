package io.verahub.sdk.preview

import io.verahub.sdk.BenefitKind
import io.verahub.sdk.Consent
import io.verahub.sdk.InternalVeraHubApi
import io.verahub.sdk.RevealUnavailableReason
import io.verahub.sdk.VeraHubClient
import io.verahub.sdk.internal.SdkClock
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher

/**
 * A stand-in for VeraHub whose [client] answers from sample data, with no network and no backend:
 * to build and preview screens before your backend issues tokens. It records what the client sends
 * it ([sentViews]).
 *
 * The sample data are the publisher spec's examples, the fixtures every VeraHub SDK is tested
 * against, with placeholder images as data URLs. Codes start with `PREVIEW-` and work in no shop.
 * Use it in debug builds, Compose previews, and tests only (`debugImplementation`); a release build
 * should not contain it.
 *
 * ```kotlin
 * @Preview
 * @Composable
 * fun OfferListPreview() {
 *   val preview = remember { VeraHubPreviewServer(setOf(BenefitKind.COUPON)) }
 *   OfferList(client = preview.client)
 * }
 * ```
 */
public class VeraHubPreviewServer
@InternalVeraHubApi
public constructor(
  benefitKinds: Set<BenefitKind>,
  userId: String,
  consent: Consent,
  reveal: RevealBehaviour,
  latency: Duration,
  report: CodeReportBehaviour,
  clock: SdkClock?,
  dispatcher: CoroutineDispatcher?,
) {
  /** What a reveal answers in the preview. */
  public sealed class RevealBehaviour {
    /**
     * A coupon whose `revealsNewCode` is true gives the user a new code:
     * [io.verahub.sdk.RevealResult.Revealed] with `created` true. Any other answers, as a
     * deployment does, the code the user holds, with `created` false, such as the first sample
     * offer's first coupon, whose waiting period runs.
     */
    public object Succeed : RevealBehaviour()

    /**
     * Every reveal that would give a new code is refused for this [reason], as when the coupon ran
     * out after your screen loaded it; any other answers the code the user holds.
     * [RevealUnavailableReason.Other] answers a refusal this SDK version does not know.
     */
    public class Unavailable(public val reason: RevealUnavailableReason) : RevealBehaviour()

    /**
     * Every reveal is refused as one over the user's reveal limit: it throws a
     * [io.verahub.sdk.VeraHubException] of the kind
     * [io.verahub.sdk.VeraHubException.Kind.RATE_LIMITED] whose `retryAfter` is this long, rounded
     * up to whole seconds as VeraHub sends it and kept between 1 second and a day.
     *
     * A deployment's reveal wait can be up to 60 seconds. Choose more than 10 seconds to see the
     * state your users reach: the call throws at once. The client waits out 10 seconds or less
     * itself and tries again, so with such a wait the call takes about twice it and then throws,
     * where a deployment usually answers after the wait.
     */
    public class RateLimited(public val retryAfter: Duration) : RevealBehaviour()
  }

  /**
   * What the user's coupon codes say about reporting them, and what a report answers, in the
   * preview.
   */
  public sealed class CodeReportBehaviour {
    /**
     * As on a deployment: a code can be reported once, then answers
     * [io.verahub.sdk.CodeReportResult.AlreadyReported] for 24 hours, with its
     * [io.verahub.sdk.CouponCode.codeReport] showing when it can be reported again.
     */
    public object Succeed : CodeReportBehaviour()

    /**
     * The user's codes cannot be reported, for a reason this SDK version does not know: their
     * [io.verahub.sdk.CouponCode.codeReport] is not allowed and has no `nextReportAt`, also for a
     * code a reveal gives. A report of a code that has not expired answers
     * [io.verahub.sdk.CodeReportResult.NotAllowed].
     */
    public object NotAllowed : CodeReportBehaviour()

    /**
     * The codes the user holds when the preview starts have expired:
     * [io.verahub.sdk.CouponCode.isExpired] is true, and a report answers
     * [io.verahub.sdk.CodeReportResult.Expired]. A code a reveal gives is new, as on a deployment,
     * which never gives an expired one.
     */
    public object Expired : CodeReportBehaviour()

    /**
     * The codes that have not expired say they can be reported, but a report is refused with this
     * [refusal], as when a code expires, or VeraHub stops allowing its report, after your screen
     * loaded it. An app that disables or hides its report button for [NotAllowed] and [Expired]
     * never sends a report there; this behaviour shows how it handles the result.
     *
     * [Refusal.Expired] expires only the code reported: it then shows as expired, the others stay
     * current until they are reported. [Refusal.NotAllowed] stores nothing and leaves the code as
     * it was.
     */
    public class RefusedAtReport(public val refusal: Refusal) : CodeReportBehaviour()

    /** The result a report is refused with in [RefusedAtReport]. */
    public sealed class Refusal {
      /** [io.verahub.sdk.CodeReportResult.NotAllowed]: a reason this SDK version does not know. */
      public data object NotAllowed : Refusal()

      /** [io.verahub.sdk.CodeReportResult.Expired]. */
      public data object Expired : Refusal()
    }
  }

  /** An offer view the client sent, as VeraHub would have received it. */
  public data class SentView(
    public val offerId: String,
    public val feedId: String,
    public val occurredAt: Instant,
  )

  private val transport =
    PreviewTransport(reveal, report, latency) { clock?.now() ?: Instant.now() }

  /** The client to pass to your screens. */
  public val client: VeraHubClient =
    VeraHubClient(
      userId = userId,
      benefitKinds = benefitKinds,
      consent = consent,
      token = { "preview-token" },
      transport = transport,
      clock = clock,
      dispatcher = dispatcher,
    )

  /**
   * Creates a preview client.
   *
   * @param benefitKinds The benefit kinds your screens show, as for [VeraHubClient].
   * @param userId The end user the client acts for.
   * @param consent The consent the user has given.
   * @param reveal What a reveal answers.
   * @param latency How long each answer takes, to show your loading states.
   * @param report What the user's codes say about reporting them, and what a report answers.
   */
  @OptIn(InternalVeraHubApi::class)
  public constructor(
    benefitKinds: Set<BenefitKind>,
    userId: String = "preview-user",
    consent: Consent = Consent(analytics = true, personalisation = true),
    reveal: RevealBehaviour = RevealBehaviour.Succeed,
    latency: Duration = 300.milliseconds,
    report: CodeReportBehaviour = CodeReportBehaviour.Succeed,
  ) : this(benefitKinds, userId, consent, reveal, latency, report, null, null)

  /** The constructor of 0.3, which code compiled against it calls. */
  @OptIn(InternalVeraHubApi::class)
  @Deprecated("Kept for code compiled against 0.3.", level = DeprecationLevel.HIDDEN)
  public constructor(
    benefitKinds: Set<BenefitKind>,
    userId: String = "preview-user",
    consent: Consent = Consent(analytics = true, personalisation = true),
    reveal: RevealBehaviour = RevealBehaviour.Succeed,
    latency: Duration = 300.milliseconds,
  ) : this(benefitKinds, userId, consent, reveal, latency, CodeReportBehaviour.Succeed, null, null)

  /**
   * The offer views the client has sent so far: offers your app reported visible for a second.
   *
   * A view appears only after the one-second timer and the client's next send, up to about six
   * seconds after the offer became visible.
   */
  public val sentViews: List<SentView>
    get() = transport.sentViews
}
