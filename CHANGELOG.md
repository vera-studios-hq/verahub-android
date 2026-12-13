# Changelog

Each version was built against the publisher API specification in `spec/publisher.json` at its
tag; its release notes link it. The VeraHub SDKs share major and minor versions: the Swift SDK
([`verahub-ios`](https://github.com/vera-studios-hq/verahub-ios)) at the same minor version has
the same features.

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
