# Changelog

Each version was built against the publisher API specification in `spec/publisher.json` at its
tag; its release notes link it. The VeraHub SDKs share major and minor versions: the Swift SDK
([`verahub-ios`](https://github.com/vera-studios-hq/verahub-ios)) and the TypeScript SDK
([`verahub-js`](https://github.com/vera-studios-hq/verahub-js)) at the same minor version have the
same features.

## 0.4.0

Your app can tell whether a user gets another code of a coupon, and the preview shows more of the
states your screens need. Code written for 0.3 compiles unchanged; only a test on the
preview's sample data may need adjusting, as its entry says.

- A `Coupon`, and the `coupon` of a `CouponCode`, carry `revealsNewCode`: whether a reveal gives the
  user a new code now. A code they keep for good and a code whose waiting period is over looked the
  same before; now your app can offer a new code only when there is one. The README shows what to
  show in each case.
- An offer's detail keeps a coupon the user holds an unexpired code of, also when it is sold out or
  not available to your app right now. So whoever took a coupon's last code still finds the offer,
  the coupon, and their code. `isListed` on a coupon code's offer says whether that detail opens, no
  longer that a coupon of the offer can still be had. This comes from VeraHub and reaches apps with
  0.3 too.
- A report's comment is sent as VeraHub takes it: line breaks as line feeds, any other control
  character as a space, and the first 500 Unicode code points. Such a comment threw `UNEXPECTED`
  before, also in the preview. Your own cleaning still works, and you can drop it.
- The preview has more sample data: four offers across categories, one without a subline and a wide
  logo, category counts that match them, a coupon whose new code comes with a `nextRevealAt`, and an
  expired coupon code whose coupon gives a new one. Every sample offer opens, and every sample
  coupon can be revealed. The first offer and its coupons are as before; a test that counts the
  sample's offers or coupon codes, or expects every code the user holds to be current, needs
  adjusting.
- The preview's images load: each is a placeholder in the size VeraHub serves, as a data URL. The
  URLs of before did not resolve. Coil loads data URLs from 3.1, Glide too.
- The preview can show a code that cannot be reported, an expired code, and a refused report:
  `VeraHubPreviewServer` takes `report`, a `CodeReportBehaviour`. `NotAllowed` shows the user's
  codes as ones that cannot be reported, `Expired` shows the codes the user holds at the start
  expired, and `RefusedAtReport(Refusal.NotAllowed)` or `RefusedAtReport(Refusal.Expired)` keeps
  the codes reportable and answers a report with that result. Without the option, the preview
  answers as before.
- When your token callback fails during one of the client's own sends, the log names the type of its
  error only, no longer its text, which could hold the `userId` or a token. Your own calls still
  throw it unchanged.
- A consent or offer views send that VeraHub refused is logged with the answer's status, problem
  code, and request id, as in the Swift and TypeScript SDKs.

## 0.3.1

- An answer from VeraHub that this SDK version cannot read is named in the log and in the
  exception's message by the field that could not be read, and no longer with the value of a date
  that could not be read, which could be part of a coupon code or a report's comment.
- An answer that is not JSON is named "it is not JSON" in the exception's message and the log, as
  in the Swift and TypeScript SDKs, instead of "not JSON".

## 0.3.0

Users can report a coupon code that did not work at the brand's shop. Code written for 0.2.0
compiles and behaves as before.

- `reportCouponCode(couponCode, comment)` reports a coupon code, with the user's comment if they
  wrote one, and `reportCouponCode(couponCodeId, comment)` by its id. It returns a
  `CodeReportResult`: `Reported` with the report; `AlreadyReported` with `nextReportAt` for a code
  reported in the last 24 hours, which stores nothing and is meant for a thank-you or "already
  reported today", not an error message; `Expired` for an expired code; or `NotAllowed` for a
  refusal this version does not know. A code the user does not hold throws
  `COUPON_CODE_NOT_FOUND`. A comment holds up to 500 Unicode code points, with the line feed as
  its only control character; VeraHub refuses others, which throws `UNEXPECTED`.
- A `CouponCode` carries `codeReport`: whether it can be reported now (`isAllowed`) and, after a
  report, when it can be reported again (`nextReportAt`).
- The preview answers reports as a deployment does: once, then `AlreadyReported` for 24 hours,
  and a comment VeraHub would refuse throws `UNEXPECTED`.

## 0.2.0

The first release of the VeraHub SDK for Android, on Maven Central: `io.verahub:verahub-android`
and the sample-data client `io.verahub:verahub-android-preview`, for Android 8.0 (API 26) or
later, Kotlin 1.9 or later, and the Android Gradle plugin 8.7 or later; the README shows how to
add it.

- `VeraHubClient` for one end user, with the benefit kinds your screens show
  (`setOf(BenefitKind.COUPON)`), stated without a default: offers by feed load and category,
  categories, the offer detail (also by id with its list's `feedId`), a coupon's reveal with its
  result, and the user's coupon codes, each list paged by the SDK.
- The user token from your `suspend` callback, refreshed once when it expires; every request names
  the user, so a token of another user is refused.
- Offer views from `offerBecameVisible` and `offerBecameHidden`, with analytics consent, sent in
  batches and at once when the app's UI is hidden.
- `VeraHubException` with a `kind` and the wait VeraHub asked for (`retryAfter`).
- `VeraHubPreviewServer` in `verahub-android-preview`: a client on sample data, with no network
  and no backend.
