# VeraHub SDK for Android

The Kotlin SDK for Android apps that show VeraHub offers. The Swift SDK for iOS is
[`verahub-ios`](https://github.com/vera-studios-hq/verahub-ios).

> **Preview.** Versions `0.x` follow the publisher API while it is being built, and can change
> between minor versions. Routes not built yet answer `501`.

Android 8.0 (API 26) or later, Kotlin 1.9 or later, Android Gradle plugin 8.7 or later. It depends
only on the Kotlin standard library, kotlinx.coroutines, and kotlinx.serialization, and writes
nothing to disk.

## Add the dependency

The artifacts `io.verahub:verahub-android` and `io.verahub:verahub-android-preview` are on Maven
Central, signed, with sources. A new Android project already has `mavenCentral()` among its
repositories; add the SDK to your app:

```kotlin
// app/build.gradle.kts
dependencies {
  implementation("io.verahub:verahub-android:0.4.0")
  debugImplementation("io.verahub:verahub-android-preview:0.4.0")
}
```

Version 0.1.0 was never published for Android: the first on Maven Central is 0.2.0.

`verahub-android-preview` is sample data for building screens without a backend; keep it out of
the app you release. The SDK's types are in the package `io.verahub.sdk`, the preview's in
`io.verahub.sdk.preview`.

## Build a screen on sample data

`VeraHubPreviewServer` stands in for VeraHub: its `client` answers from sample offers,
categories, and coupon codes, with no network and no token. Its codes start with `PREVIEW-` and
work in no shop, and its images are placeholders in the sizes VeraHub serves, as data URLs, which
Coil (from 3.1) and Glide load.

```kotlin
@Composable
fun OfferList(client: VeraHubClient) {
  var offers by remember { mutableStateOf(emptyList<Offer>()) }
  LaunchedEffect(client) { offers = client.offers().loadNext() }
  LazyColumn {
    items(offers, key = { it.id }) { offer ->
      Column {
        Text(offer.brand.name, style = MaterialTheme.typography.titleMedium)
        Text(offer.valueText)
        Text(offer.title)
      }
      DisposableEffect(offer) {
        client.offerBecameVisible(offer)
        onDispose { client.offerBecameHidden(offer) }
      }
    }
  }
}

@Preview
@Composable
fun OfferListPreview() {
  val preview = remember { VeraHubPreviewServer(setOf(BenefitKind.COUPON)) }
  OfferList(preview.client)
}
```

The `DisposableEffect` stands in for your own visibility detection here: report an offer visible
when at least half of it is on screen, and hidden when less than half is.

Reveals answer as on a deployment. The sample user holds a code of the first offer's first coupon,
and a new code for it comes later (its `nextRevealAt`): revealing it answers `RevealResult.Revealed`
with the held code and `created = false`. Its second coupon gives a new code, `created = true`,
which is the user's for good: revealing it again answers that code with `created = false`. The
second offer's coupon gives a new code that has a `nextRevealAt` itself, and the user holds an
expired code of the third's, whose waiting period is over: it gives a new one. A report of a code
answers as on a deployment too: once, and then `CodeReportResult.AlreadyReported` for 24 hours, with
the code's `codeReport` showing it. To see your other states, pass options:

```kotlin
val kinds = setOf(BenefitKind.COUPON)
VeraHubPreviewServer(
  kinds,
  reveal = VeraHubPreviewServer.RevealBehaviour.Unavailable(RevealUnavailableReason.SoldOut),
)
VeraHubPreviewServer(kinds, reveal = VeraHubPreviewServer.RevealBehaviour.RateLimited(30.seconds))
```

(`seconds` is `kotlin.time.Duration.Companion.seconds`): the first answers every reveal that would
give a new code as unavailable, as when the coupon ran out after your screen loaded it, the second
refuses every reveal as too many in a short time ([Errors](#errors)). `latency` sets how long each
answer takes, and `sentViews` lists the offer views the client has sent.

For reports, two behaviours show a state your report button reads before any report:
`report = CodeReportBehaviour.NotAllowed` shows the user's codes, also ones revealed later, as ones
that cannot be reported (`codeReport?.isAllowed` is `false`, with no `nextReportAt`), and
`CodeReportBehaviour.Expired` shows the codes the user holds at the start expired, while a code
revealed afterwards is current; a report of one answers `CodeReportResult.NotAllowed` or
`CodeReportResult.Expired`. A button you disable or hide for these never sends that report, so
`CodeReportBehaviour.RefusedAtReport(Refusal.NotAllowed)` and `RefusedAtReport(Refusal.Expired)`
keep the codes reportable and answer a report with that result instead, as when VeraHub refuses a
code after your screen loaded it; after `Refusal.Expired`, the reported code shows as expired. The
sample's own expired code stays expired under every option: it cannot be reported, and a report of
it answers `CodeReportResult.Expired` (`CodeReportBehaviour` and `Refusal` are nested in
`VeraHubPreviewServer`).

## Create the client for a signed-in user

Your app never holds a VeraHub API key. Your backend asks VeraHub for a user token with its key
(`POST /v1/user-tokens`) and passes the `token` of VeraHub's answer to your app. The client asks
for it through a `suspend` callback that gets the `userId` and returns that token as a `String`.

```kotlin
val client = VeraHubClient(
  context,
  VeraHubEnvironment.sandbox,
  user.id,
  setOf(BenefitKind.COUPON),
  Consent(analytics = user.allowsAnalytics, personalisation = user.allowsPersonalisation),
) { userId ->
  myBackend.verahubToken(userId)
}
```

- The benefit kinds state the kinds of benefit your screens show; today that is
  `BenefitKind.COUPON`. There is no default: offers, their counts, and their details are computed
  from the kinds you state, so a kind a later SDK version adds reaches your app only once you
  state it and show it.
- The client keeps the application context: it names your app's version to VeraHub and sends
  queued offer views when the app goes to the background.
- Create one client per signed-in user and keep it. When the user signs out or another user signs
  in, call `client.signOut()` and create a new client.
- The client asks your callback for a token when it starts (it sends the consent then), when
  VeraHub says the token expired, and again, with growing pauses for its own background sends,
  after VeraHub refused a token or the callback failed. Every request names the `userId`, and
  VeraHub refuses a token of another user, so one user never sees another's codes. The callback
  runs on a background dispatcher of the client.
- An exception your callback throws is rethrown by the call that needed the token. A cancellation
  it throws itself, such as its own `withTimeout`, fails the call as `UNEXPECTED`, so the call does
  not end as cancelled. A value that cannot be a token, empty or with characters a token cannot
  have (a trailing newline from a plain-text answer, say), is never sent: the call fails as
  `MISCONFIGURED` without the value in the exception or the log. In both cases the next call asks
  the callback again, and the client's background sends pause as after any callback failure.
- Pass consent changes with `client.updateConsent(consent)`. Without analytics consent, no offer
  view leaves the device; a send under way stops at its next attempt when the consent is withdrawn
  or the user signs out.
- Use `VeraHubEnvironment.sandbox` while you build and test, `VeraHubEnvironment.production` in
  the app you release; the tokens must come from the same environment.

## Offers, categories, and the detail

The calls are `suspend` functions and safe to call from the main thread:

```kotlin
val feed = client.offers(category = "sports-outdoors")    // a new feed load
val firstPage = feed.loadNext()
if (!feed.isComplete) feed.loadNext()                     // the SDK keeps the cursor

val categories = client.categories()                      // List<CategorySummary>
val detail = client.offerDetail(offer)                    // or offerDetail(offerId) for a deep link

val carousel = client.offers(pageSize = 10)               // up to 10 per page instead of 50
```

When a navigation route or a `SavedStateHandle` carries only plain values to the detail screen,
keep the offer's `feedId` with its id and pass both, so the open and its click-outs are traced to
the list:

```kotlin
val detail = client.offerDetail(route.offerId, route.feedId)
```

`feedId` is opaque: store it as it is and do not parse it. VeraHub ignores one more than 24 hours
old; the detail still loads. It is `null` for an offer not taken from a list, and
`offerDetail(offerId)` without it is for an offer opened from elsewhere, such as a deep link or a
coupon code.

A `CategorySummary` has a `key` (what `offers(category = …)` takes), a German `name`, and an
`offerCount`; hide a category with 0.

`offers` and `couponCodes` take a `pageSize` of 1 to 100; without one, a page holds up to 50. A
smaller size counts as 1, a larger one as 100, and every page of a list asks for its first page's
size.

Report each offer of a list with `offerBecameVisible` and `offerBecameHidden`. An offer visible
for one second counts as one view, once per feed load; the SDK keeps the timer, sends the views in
batches, and drops them when the user has not given analytics consent. When VeraHub or the
connection fails, it sends again after pauses growing from 5 seconds to 5 minutes; when VeraHub
refuses the consent or the views for good, it stops sending until the consent changes.

## Coupons and coupon codes

An offer carries its `coupons`. A coupon has a `title`, a `valueText`, its `conditions`, an
`endsAt`, a `clickOut`, whether a reveal gives the user a new code now (`revealsNewCode`), and,
while they wait for one, `nextRevealAt`. The user gets a code of a coupon by revealing it; a
`CouponCode` is what one reveal gave them: the `code`, when it was revealed and when it expires, its
`clickOut`, the `coupon` it came from, and the `offer` (its brand, and whether its detail still
opens).

`revealsNewCode` decides what to show at a coupon, also at the `coupon` of a code the user holds:

| `revealsNewCode` | `nextRevealAt` | Show                                                                                |
| ---------------- | -------------- | ----------------------------------------------------------------------------------- |
| `true`           | `null`         | a button that reveals it: the user's first code, or another one                     |
| `false`          | a date         | the code they hold, and when a new one comes                                        |
| `false`          | `null`         | the code they hold, without a button: it is theirs for good, or no new code is left |

It is as of when you loaded the offer or code: load it again once `nextRevealAt` has passed.

Read a code to show it, and reveal only when the user asks for one. The offer's detail carries the
user's codes from that offer, newest first; `couponCodes()` lists all of them, expired ones
included, and `couponCode(couponCodeId)` reads one:

```kotlin
val detail = client.offerDetail(offer)
val coupon = detail.offer.coupons.first()
val held = detail.couponCodes.firstOrNull { it.coupon.id == coupon.id } // show it, if there is one

when (val result = client.reveal(coupon)) {               // when the user taps "Get code"
  is RevealResult.Revealed -> show(result.couponCode.code, result.couponCode.clickOut)
  is RevealResult.Unavailable -> showUnavailable(result.reason) // SoldOut, QuotaReached, …
}

val couponCodes = client.couponCodes()                    // the user's codes, newest first
val firstCodes = couponCodes.loadNext()                   // List<CouponCode>
val one = client.couponCode(storedId)
```

A reveal of a coupon the user holds a code of returns that code, `created = false`: a code they keep
for good, or their latest while they wait for a new one (`couponCode.coupon.nextRevealAt`). So a
repeated tap or a retry never gives a second code. Once the waiting period is over, though, a reveal
gives a new code if the coupon has one: that is why a screen that only shows a code reads it
instead. `reveal(couponId)` reveals by id, such as a coupon code's `coupon.id` when its
`revealsNewCode` is `true`.

Every coupon and coupon code carries a click-out. Open its `url` unaltered in the system browser
or a Custom Tab, never in a `WebView`. Do not store it: use the one that comes with the offer or
code each time you load it.

### Report a code that did not work

When a code fails at the brand's shop, the user can report it from your app; someone at VeraHub
follows it up, and the app gets no follow-up status. Offer a button at the code with an optional
comment, and thank the user:

```kotlin
// The button: disabled while reporting is not allowed, hidden for an expired code.
val canReport = couponCode.codeReport?.isAllowed ?: true
val showButton = !couponCode.isExpired

when (client.reportCouponCode(couponCode, comment)) {
  is CodeReportResult.Reported -> showThanks()
  is CodeReportResult.AlreadyReported -> showThanks(reportedToday = true) // a result, not an error
  CodeReportResult.Expired -> hideReportButton()
  CodeReportResult.NotAllowed -> disableReportButton() // a refusal this SDK version does not know
}
```

A code can be reported once in 24 hours; within them a report answers `AlreadyReported` with
`nextReportAt`, and stores nothing. The SDK retries a report whose answer was lost, so a first
report can also answer `AlreadyReported`: thank the user either way. `NotAllowed` is VeraHub
refusing the report for a reason this SDK version does not know; nothing was stored. `codeReport`
says whether a report is allowed now and, after one, `nextReportAt`; read it again with the code
after a report. It is `null` only when VeraHub's answer did not carry it.

Pass the comment as the user typed it. VeraHub takes up to 500 Unicode code points
(`comment.codePointCount(0, comment.length)`), and the SDK sends the first 500: limit your text
field, so the user sees where the comment ends. The SDK sends line breaks as line feeds and any
other control character, such as a tab, as a space. VeraHub stores the comment trimmed, and a blank
one as none. `reportCouponCode(couponCodeId, comment)` reports by id; an id the user holds no code
with throws `COUPON_CODE_NOT_FOUND`.

## Errors

Calls throw `VeraHubException`; branch on its `kind` (`VeraHubException.Kind.NO_CONNECTION`, …),
which can gain new kinds in a minor version, so keep an `else` branch:

| Kind                    | What happened                                                         |
| ----------------------- | --------------------------------------------------------------------- |
| `NO_CONNECTION`         | The device is offline.                                                |
| `SERVICE_UNAVAILABLE`   | VeraHub cannot answer now, also after retrying; see `retryAfter`.     |
| `RATE_LIMITED`          | Too many requests in a short time; try again after `retryAfter`.      |
| `SIGNED_OUT`            | The client was signed out; create a new one.                          |
| `USER_DELETED`          | Your backend deleted the user at VeraHub; call `signOut()`.           |
| `USER_MISMATCH`         | The token callback returned a token of another user; nothing shown.   |
| `OFFER_NOT_FOUND`       | The offer is no longer listed; reload.                                |
| `COUPON_NOT_FOUND`      | No coupon has the id a reveal named; reload the offer.                |
| `COUPON_CODE_NOT_FOUND` | The user holds no coupon code with this id.                           |
| `LIST_EXPIRED`          | VeraHub can no longer continue the list; start a new one.             |
| `SDK_UNSUPPORTED`       | This SDK version is no longer served; update it.                      |
| `MISCONFIGURED`         | An invalid `userId`, no benefit kinds, or an unusable token.          |
| `UNEXPECTED`            | An answer this SDK version does not understand; quote the request id. |

After `NO_CONNECTION`, `SERVICE_UNAVAILABLE`, and `RATE_LIMITED`, the user can try again; the SDK
has already retried what can pass by itself. `MISCONFIGURED`, `USER_MISMATCH`, and `UNEXPECTED` are
for you to look into: show users a general text, as for a kind you do not know.

An exception's `message` is for developers; show users your own words. An exception your token
callback throws is rethrown unchanged, except a cancellation of its own (`UNEXPECTED`). A reveal
that gives no code is a result, not an exception, and so is a report that VeraHub did not store.

A client whose user was deleted answers `USER_DELETED` until its token expires, within 60 minutes.
The next token your backend issues for that `userId`, to this client or a new one, starts a new
user at VeraHub without coupon codes.

The SDK waits out a `Retry-After` of up to 10 seconds itself. A longer one fails the call at once,
and the exception's `retryAfter`, a `Duration`, says how long to wait. After many reveals in a
short time the kind is `RATE_LIMITED` and the wait can be up to a minute, so tell the user when
they can try again.

To see what the SDK does, pass `logLevel = VeraHubLogLevel.INFO` (or `DEBUG`) and filter Logcat
for the tag `VeraHub`. Logs never contain a token, a code, a report's comment, or the `userId`; they
name each request by its path, offer and coupon code ids included, so keep logging off in the app
you release.

## Versions

The SDK uses semantic versioning, and its releases are tagged `x.y.z`. The VeraHub SDKs share
major and minor versions: the Swift and TypeScript SDKs at the same minor version have the same
features, while patch versions are each SDK's own. Each release was built against the publisher API
specification in [`spec/publisher.json`](spec/publisher.json) at its tag, which its release notes
link.

## Licence

MIT, see [LICENSE](LICENSE).
