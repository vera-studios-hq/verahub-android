package io.verahub.sdk

import java.time.Instant

/**
 * What reporting a coupon code gave, from [VeraHubClient.reportCouponCode].
 *
 * Thank the user for [Reported] and [AlreadyReported] alike, or say for the latter that the code
 * was reported today; neither is an error.
 *
 * While the SDK's version is `0.x`, a minor version can add a subtype here; whether it stays closed
 * is decided before `1.0`.
 */
public sealed class CodeReportResult {
  /** The stored report, unless the code was not reported now. */
  public abstract val report: CodeReport?

  /** VeraHub stored the report. */
  public data class Reported(override val report: CodeReport) : CodeReportResult()

  /**
   * The code was reported within the last 24 hours, by this or another device of the user; nothing
   * was stored now. It can be reported again at [nextReportAt]. A retry after a lost answer also
   * gives it, for the report the lost answer stored, so thank the user alike.
   */
  public data class AlreadyReported(public val nextReportAt: Instant) : CodeReportResult() {
    override val report: CodeReport?
      get() = null
  }

  /**
   * The code has expired, so it cannot be reported. Hide the report for expired codes
   * ([CouponCode.isExpired]).
   */
  public data object Expired : CodeReportResult() {
    override val report: CodeReport?
      get() = null
  }

  /**
   * VeraHub refused the report for a reason this SDK version does not know, as
   * [CodeReportState.isAllowed] can be `false` for; nothing was stored. Disable the report. It
   * catches every such refusal, and a later version can tell a specific one apart.
   */
  public data object NotAllowed : CodeReportResult() {
    override val report: CodeReport?
      get() = null
  }
}
