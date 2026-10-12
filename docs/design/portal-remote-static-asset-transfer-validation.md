# Remote web-asset transfer — issue 50

Family Area only. Original, unreset clock: 2026-10-12T14:28:41Z–14:58:41Z.
Living Area and the phone remain frozen; parked issues stay closed. No GitHub operation.

The existing server retains bundled bytes in memory but returns the complete identity
representation on every remote web-asset request. The baseline used six public requests,
no credential, no UI action or setting edit. JS/core/CSS total 199,126 response-body bytes;
gzip requests also transferred 199,126 bytes, without an ETag or Content-Encoding.

The candidate adds per-asset, once-only lazy gzip and identity/gzip SHA-256 validators.
Its exact three-path allowlist, GET guard, authorization placement, raw asset bytes and
UI remain preserved. Vary, no-cache and nosniff accompany all relevant replies.
A matching conditional GET has no response body; its Content-Length describes the
selected 200 representation. Unsupported encoding preferences return a bodyless 406.

Protocol rationale: [RFC 9110 Accept-Encoding](https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.3),
[ETags for encoded representations](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.8.3.3),
[If-None-Match](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2), and
[304 Content-Length](https://www.rfc-editor.org/rfc/rfc9110.html#section-8.6).

Focused baseline: 22 tests, 17 failures, 5 unchanged-behavior controls passing.
Final gate: 1,974 JVM tests / 228 suites, zero failures/errors/skips; 138 browser tests;
debug and signed optimized benchmark assembly completed. Independent code review CLEAR.
Final source 678856ad3c42d8473dddc22c8015852566118a055b6342774bf7c38ae8fd6b1b /872 files.

Status: PARKED, not deployed. Local profile admission stopped before any device operation
with input_changed. The exact mismatch was the current FleetHttpServer source being
compared to the accepted source hash without an accepted-native snapshot mapping.
Main added the missing mapping and two regressions, preserving all strict candidate
and accepted-source checks. All240 offline tests passed (zero failures/errors/skips).
The recorder then intentionally refused to replace the immutable238-test record:
offline_result_changed. The original record and new passing log are both preserved.

The latest safe native start (14:50:41Z) passed; no deadline was reset. No second
admission, profile map, native trial, installation, setting edit or monitor ran.
Only the six earlier public baseline asset GETs reached Family Area. Native transfer
savings, actual browser caching, website loading, frame rate and phone performance
remain unproven. Parked work is not automatically reopened.

The code and validation are committed on the candidate branch; accepted48 source
and ordinary local APK are restored for future work. Family Area still runs its
accepted48 APK. Living Area and the phone were untouched. The original-clock closure
and candidate commit are recorded in issue-ledger.json and the global status log.

Independent review CLEAR covered the four application files. Main's later helper
correction changes only frozen-source lookup and offline regressions; no application
file changed after the successful full Android/browser build. The helper correction
has unit evidence but is not an admitted deployment driver.

