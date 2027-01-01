# TOFU pin for self-signed HTTPS (#371, RW-11)

**Status:** **built and merged on `main` `72d3c4f` for M1–M4** (M1 #541, M2 #542, M3 #543, M4 #544). **M5**, the
emulator and phone device pass (§7, test-plan §24 manual rows), is **pending**. #371 adds no feature level and changes
no `requires`: it adds no schema key, and `Elements.FEATURE_LEVEL` stays 8 (`FL_WIDGET_STACK`, #474).
Author: Archimedes. Christopher approved the product defaults below; Pragma's UX calls are in §8.
**Baseline:** design written on main `5db9598`; shipped state checked on main `72d3c4f`.
**Related:** [reflow-widgets.md](reflow-widgets.md) §6.5(c) and §12 RW-11 (the existing plan, which this doc makes concrete),
[ux.md](../ux.md) §17.13 (\`pin_*\`, \`tofu_changed_*\`, \`cert_paused_*\`, \`warn_cert_changed\`) and its new #371 target
subsection, [test-plan.md](../test-plan.md) §24 (target checks). Placeholders only:
\`ha.example.com\`, \`status.example.com\`, \`nas.example\`, \`ha.lan\`, \`192.0.2.10\`.

**Goal (RW-11):** let a user on a self-signed local server, for example Home Assistant at
\`https://ha.example.com:8123\` with its own certificate, trust that server explicitly by fingerprint, without a
certificate ever being accepted silently, and without weakening https to servers Android already trusts.

RW-11 is optional and does not block M2. Before it landed, a self-signed origin was an ordinary TLS failure
(\`Reply.TlsFailed\`, \`FetchWarnings.tlsFailed\`).

## 1. Approved product defaults

| # | Decision |
|---|---|
| D1 | A pin is the **SHA-256 of the whole leaf certificate** (\`SHA-256(leaf.encoded)\`), not of its public key (SPKI). Shown as 32 uppercase colon-separated hex pairs. |
| D2 | A pin is scoped to one **canonical origin** (\`Origins.canonical\`: scheme + host + port, for example \`https://ha.example.com:8123\`), and is **shared by every widget** that uses that origin. Never for \`http://\`. |
| D3 | The system trust store is tried **first**. A certificate Android trusts is accepted normally, even when a pin exists for that origin. So moving a server to a publicly trusted certificate (for example Let's Encrypt) just works, and CA-signed TLS is never weakened. |
| D4 | Only when system trust rejects the chain for an **unknown issuer / self-signed** reason **and** the leaf's dates are valid is the pin for that origin checked. An exact leaf match is accepted. |
| D5 | For that pinned-leaf case **only**, the hostname check is skipped: the user pinned this exact certificate for this exact \`host:port\`. |
| D6 | An **expired or not-yet-valid** certificate is an ordinary TLS failure. No pin is offered. |
| D7 | A server whose certificate is not trusted and has no pin waits as \`NeedsPin\`; one whose certificate differs from the pin waits as \`CertChanged\`. Neither is accepted silently. |
| D8 | If the pinned server later presents a certificate Android trusts, it is accepted (D3) and the old pin is **kept**, unused, until the user forgets it (my call, §3.4). |
| D9 | Pins are **device-local**: in \`filesDir/consent/\`, excluded from backup and device transfer, never in \`launcher.json\`, \`status.json\`, logs or any file an agent can write. |
| D10 | **Never trust-all.** Request bytes are written only after the handshake has succeeded. The check applies to every redirect hop. |

## 2. What main `5db9598` already had (before #371)

- \`fetch/FetchClient.kt\` is the only networking code. It uses raw \`java.net.Socket\` / \`SSLSocket\`, no OkHttp.
  It wraps the connected socket with \`(sslFactory ?: SSLSocketFactory.getDefault()).createSocket(...)\`, where
  \`sslFactory\` is a constructor seam used by tests; then it sets \`endpointIdentificationAlgorithm = "HTTPS"\` and calls
  \`startHandshake()\`. The request bytes are written only after that returns (\`live.getOutputStream().write(target)\`).
  Any \`SSLException\` becomes \`Reply.TlsFailed(origin)\`.
- Each hop is checked separately (approved origin, scheme, the http LAN rule), so per-hop TLS decisions fit the existing loop.
- \`config/Origins.kt\` \`Origins.canonical\` gives one spelling per origin, with the default port made explicit
  (\`https://ha.example.com\` → \`https://ha.example.com:443\`).
- \`fetch/HttpSecretAcks.kt\` is the model for the pin store: \`consent/\` directory, atomic temp + \`sync\` + rename, a
  \`version\` flow, and an unreadable file fails closed.
- \`fetch/HttpSecretPrompts.kt\` is the model for the prompt queue: asked only by the person (follow-on after \`Allow\`,
  or a row button), one sheet at a time, FIFO.
- \`SourceFetcher.Outcome.Wait(why, warning)\` makes the scheduler pause a source without backoff until
  \`RefreshScheduler.unblock()\` (a secret entered, an OK given).
- \`res/xml/data_extraction_rules.xml\` excludes \`consent/\` from cloud backup and device transfer.
- \`res/xml/network_security_config.xml\` trusts system anchors only, no user-added CAs.
- Tests use \`TestNet.kt\` / \`TestTls\`: a loopback HTTP/1.1 server that can serve TLS from a keytool-made PKCS#12,
  and a client context that trusts exactly one test certificate. MockWebServer is not used.

## 3. Trust decision

### 3.1 \`PinnedTrust\`

New \`fetch/PinnedTrust.kt\`: an \`X509TrustManager\` (wrapped by an \`SSLContext\` whose \`SSLSocketFactory\` is passed
through the existing \`sslFactory\` seam) plus a per-connection result the client reads after the handshake.
It holds the system \`X509TrustManager\` (\`TrustManagerFactory.getInstance(default).init(null as KeyStore?)\`) and reads
pins from \`CertPins\` (§4). It is built per hop with that hop's canonical origin.

For the server chain \`chain\` (leaf = \`chain[0]\`):

1. **System trust.** Call the system manager's \`checkServerTrusted\`. If it succeeds, the result is **SystemTrusted**:
   accept. The socket keeps \`endpointIdentificationAlgorithm = "HTTPS"\`, so the hostname check still runs. A pin for
   this origin, if any, is not consulted and not changed.
2. **Classify a failure.** Only a failure whose cause is an unknown issuer or a self-signed certificate
   (`CertPathValidatorException` with reason `TRUST_ANCHOR_NOT_FOUND`, or the platform's equivalent
   "Trust anchor for certification path not found") goes on. Any other failure (bad signature, wrong key usage,
   unsupported algorithm, a malformed chain) is an ordinary TLS failure.
   - **Conscrypt (M2 review note):** Conscrypt, Android's TLS provider, reports a leaf whose issuer name is in the
     trust store but whose signature doesn't verify as "Trust anchor for certification path not found", the same
     message as an unknown issuer. So `PinnedTrust` also treats the failure as an ordinary TLS failure, never as a
     pin candidate, when any certificate in the chain names an issuer that is the subject of an accepted issuer.
   - **Signatures:** an unknown-issuer failure doesn't prove the chain's signatures are good, so each certificate
     must verify against the next one (and a self-signed last certificate against its own key). Otherwise it is an
     ordinary TLS failure.
   - **Limit (M3 review note):** a leaf issued by a CA that isn't in the chain can't be signature-checked, because the
     issuer's key isn't there. A forged leaf sent without its issuing CA's certificate therefore reaches the pin
     decision: with no pin it waits as `NeedsPin`, and it never matches a pin stored for the genuine leaf (its digest
     differs). It also can't complete a handshake without the matching private key.
3. **Dates.** \`leaf.checkValidity()\` must pass. Expired or not-yet-valid → ordinary TLS failure, and **no pin is
   offered** (no fingerprint is captured).
4. **Pin.** Compute \`fp = SHA-256(leaf.encoded)\`.
   - Pin exists and equals \`fp\`: **PinnedMatch**. Accept. The hostname check is skipped for this connection only (D5).
   - No pin for this origin: **NeedsPin(origin, fp)**. Reject the handshake, keeping \`fp\` for the prompt.
   - Pin exists and differs: **CertChanged(origin, fp)**. Reject the handshake, keeping \`fp\` (the new fingerprint).
5. If \`cert-pins.json\` can't be read (§4), treat it as "no pin": the result is \`NeedsPin\`, never an accept.

Client certificates (\`checkClientTrusted\`) are not used by the fetcher; \`PinnedTrust\` forwards them to the system
manager unchanged. \`getAcceptedIssuers\` returns the system issuers.

### 3.2 Carrying the result back

A rejected handshake surfaces as \`SSLHandshakeException\`, which hides the reason. \`PinnedTrust\` therefore records its
result for the connection it was built for (one \`PinnedTrust\` per hop, so no sharing between concurrent fetches).
When \`startHandshake()\` throws \`SSLException\`, \`FetchClient\` checks that record:

| Recorded result | \`Reply\` |
|---|---|
| \`NeedsPin(origin, fp)\` | new \`Reply.NeedsPin(origin, fingerprint)\` |
| \`CertChanged(origin, newFp)\` | new \`Reply.CertChanged(origin, newFingerprint)\` |
| anything else, or none | \`Reply.TlsFailed(origin)\` (unchanged) |

The existing cancellation and deadline handling (watchdog, \`Cancelled\`, \`TimedOut\`) is unchanged and is checked first.

**Hostname skip for a pinned match (as built).** The pinned `SSLSocket` is built without
`endpointIdentificationAlgorithm`, and after `startHandshake()` succeeds, `FetchClient` checks the recorded result.
If it is not `PinnedMatch` (so `SystemTrusted`, or nothing recorded), it verifies the hostname in code with
`fetch/HttpsHostCheck.kt` against `ssl.session`, and fails as `TlsFailed` if it doesn't match. If it is
`PinnedMatch`, that check is skipped. Either way nothing is written before the check passes.

- `HttpsHostCheck` replaces the design's `HttpsURLConnection.getDefaultHostnameVerifier()`. It is the tested
  equivalent: the JVM unit-test `android.jar` stub of `getDefaultHostnameVerifier()` always returns `false`. A
  `FetchClient` without the pin check keeps the platform's own check on the socket
  (`endpointIdentificationAlgorithm = "HTTPS"`).
- `HttpsHostCheck` follows the platform's HTTPS rules (RFC 2818 / 6125): an IP literal must equal an `iPAddress`
  SAN; a DNS name is matched against the `dNSName` SANs, ASCII case-insensitively, with a wildcard allowed only as
  the whole leftmost label and only for one label. CN fallback, matching the most specific CN when the certificate
  has no `dNSName` SAN, is intended.
- `Reply.NeedsPin(origin, fingerprint)` and `Reply.CertChanged(origin, newFingerprint)` carry the canonical origin
  and the fingerprint only, with no certificate subject or dates. The re-pin sheet reads the previously trusted
  fingerprint from `CertPins`.
- A `FetchClient` built without `pins` (the default) keeps the legacy behaviour: every TLS failure is
  `Reply.TlsFailed`. The app builds its clients with `pins = certPins`.

### 3.3 Redirects

Every hop gets its own decision with **its own** canonical origin. A pin on \`https://ha.example.com:8123\` never
applies to a redirect target with another host or port. An \`https\` → \`http\` hop stays refused before connecting.

### 3.4 Upgrade to a trusted certificate

If a pinned origin later serves a certificate Android trusts, step 1 accepts it. The pin stays in
\`cert-pins.json\` and is shown on the detail page (§8.5) until the user taps \`Forget certificate\`. If the server later
goes back to a self-signed certificate, the kept pin applies again: the same pinned certificate is accepted, a
different one is \`CertChanged\`.

### 3.5 Why whole-leaf SHA-256

The user compares one fingerprint that any server tool prints for the certificate file
(\`openssl x509 -fingerprint -sha256\`). Renewing a self-signed certificate normally makes a new certificate, which
correctly asks again. SPKI pinning would survive a renewal with the same key, but it is harder to check by hand.

## 4. Storage: \`CertPins\`

New \`fetch/CertPins.kt\`, modelled on \`HttpSecretAcks\`. File: \`filesDir/consent/cert-pins.json\`.

\`\`\`json
{"version":1,"pins":[{"origin":"https://ha.example.com:8123","sha256":"3A9F124B…","trustedAt":1797000000000}]}
\`\`\`

- \`origin\`: canonical \`https\` origin. \`sha256\`: the 32-byte digest as 64 uppercase hex digits (no colons on disk).
  \`trustedAt\`: epoch ms, for information only.
- At most one entry per origin.
- Writes are atomic: temp file, \`fd.sync()\`, rename, as in \`HttpSecretAcks\`.
- **Fail closed.** An unreadable file, invalid JSON, an unknown `version`, or any entry whose origin isn't canonical,
  isn't `https://`, or whose digest isn't 64 hex digits: that entry is ignored (a broken file: all entries). The origin
  then behaves as unpinned (`NeedsPin`). Nothing is ever trusted because of a broken file.
- **Per-entry rules as built (M1 review notes):**
  - A **duplicate origin** pins nothing **for that origin**, even when the duplicate entries agree (fail closed).
    Other origins in the file are unaffected.
  - A stored digest must be **uppercase**: 64 uppercase hex digits. A lowercase digest on disk is ignored, and that
    origin behaves as unpinned. (`trust` itself accepts either case and stores uppercase.)
  - A stored origin must **already be canonical** (`Origins.canonical(origin) == origin`, with the port explicit).
    A non-canonical spelling on disk is ignored.
  - A broken file is left as it is on disk until the person's next `Trust` or `Forget`, which rewrites it from what
    was loaded.
- API: `pin(origin): String?`, `trust(origin, sha256): Boolean` (first pin or re-pin; `false`, and nothing stored,
  when the origin isn't an `https` origin or the digest isn't 64 hex digits), `forget(origin): Boolean`,
  `all(): List<Pin>` (every stored pin, sorted by origin; available, but no UI code calls it: the detail page, §8.5, reads each origin's pin with `pin(origin)`, `HomeScreen.kt` `certPin = { o -> … vm.certPins.pin(o) }`), and a
  `version: StateFlow<Int>` that bumps on every change, like `HttpSecretAcks`.
- \`trust\` is called **only** from a sheet button the user tapped (\`Trust certificate\` / \`Trust new certificate\`),
  with the fingerprint that sheet showed.
- Device-local: \`consent/\` is already excluded from backup and transfer. Never written to \`launcher.json\`,
  \`status.json\`, logs, History, or any file in the config folder.
- A fingerprint is not a secret, but it is still never logged.

## 5. Waiting, warnings and unblock

\`SourceFetcher\` maps the new replies to \`Outcome.Wait\`, so the scheduler pauses the source without backoff:

| Reply | \`Outcome\` | \`Waiting\` (new) | \`status.json\` warning |
|---|---|---|---|
| \`NeedsPin\` | \`Wait\` | \`NeedsPin\` | new \`warn_cert_needs_pin\` (§8.2) |
| \`CertChanged\` | \`Wait\` | \`CertChanged\` | existing \`warn_cert_changed\` |

- Other sources of the same widget keep fetching. Last-good data is kept and shown stale.
- While waiting, the fetcher keeps the captured fingerprint **in memory**, keyed by canonical origin, for the sheet.
  It is not written anywhere. As built, this is `fetch/CertWaits.kt` (origin, fingerprint and reason `NeedsPin` or
  `CertChanged`). The trust sheets and detail rows read it, and `HomeViewModel.refreshSources()` drops entries for
  origins no card uses any more. As built (#559, #560), "uses" is not limited to approved cards:
  `refreshSources()` calls `certWaits.retain()` with the canonical `https://` origins that any card in the
  config declares (`SourcePlan.declaredHttpsOrigins`, approved or not, stack members included), plus the
  approved origins of active (allowed) sources, which keep an origin an allowed card is still approved for
  but no longer declares, such as a redirect hop. So `Forget approval`, which empties a card's approved
  origins, no longer drops its wait entry, and an entry is pruned only when no card declares its origin and
  no allowed card is still approved for it. Every caller (config reload, source removal, approval changes
  including `Forget approval`) goes through `refreshSources()`.
- As built, `fetch/CertPinActions.kt` joins the sheet and detail buttons to the store: `trust` stores the shown
  fingerprint, clears that origin's wait entry and calls `refresh.unblock()`; `forget` removes the pin and calls
  `refresh.unblock()`.
- **Redirect hops (M4 review note):** a waiting redirect hop is keyed by **the hop's own** canonical origin (the
  origin in `Reply.NeedsPin` / `Reply.CertChanged`). It therefore shows on the widget detail page only if that hop is
  an approved `net.fetch` origin of that widget. This is intended, and it holds for every redirect that connects,
  because `FetchClient` refuses an unapproved redirect origin (`UnapprovedHop`) before connecting.
- \`Trust certificate\` / \`Trust new certificate\` stores the shown fingerprint in \`CertPins\`, then calls
  \`refresh.unblock()\`, like entering a secret does, so every source waiting on that origin retries.
- \`Don't trust\` records nothing. The source stays waiting; the sheet can be reopened from the detail page.
- `Forget certificate` removes the pin, then unblocks. A source that was waiting as `CertChanged` retries at once
  and now waits as `NeedsPin`. If the source is currently healthy (not waiting, for example because the server
  moved to a certificate Android trusts, D8), `Forget` does **not** force an immediate fetch: the next scheduled
  fetch gets `NeedsPin` and waits.
- A manual `Reload data` intentionally **skips** sources that are waiting on a certificate
  (`Waiting.NeedsPin` / `Waiting.CertChanged`), the same as sources waiting for a secret or an OK:
  `RefreshScheduler.reload` starts only sources that aren't waiting. A cert-waiting source retries only once
  `Trust certificate`, `Trust new certificate` or `Forget certificate` unblocks it (or the gates reopen). If the
  certificate is still untrusted and unpinned then, it waits again.

## 6. When the sheets open

- **First trust:** never from a background refresh or a load. Two ways in, both started by the person:
  1. A follow-on sheet right after \`Allow\` on the approval sheet, when the fetch that follows \`Allow\` returns
     \`NeedsPin\` (same pattern as the \`http_secret_*\` follow-on).
  2. The \`Trust certificate…\` button on that origin's row in widget detail, whenever \`NeedsPin\` is waiting.
- As built (#556): the post-\`Allow\` expectation for a follow-on sheet ends when home stops (\`LifecycleStartEffect\`'s \`onStopOrDispose\` in \`HomeScreen.kt\` calls \`CertPinPrompts.onLeftApp()\`, which clears every pending expectation). Home also stops when the activity is recreated by a rotate, fold or multi-window resize (the manifest sets no \`android:configChanges\`). It also ends 60 s after \`Allow\` on the monotonic clock (\`SystemClock.elapsedRealtime\`, \`ALLOW_EXPECT_MS = 60_000\`): an expectation expires only once more than 60 s has passed, so one at exactly 60 s still opens the sheet. After either end, a later \`NeedsPin\` on that origin opens no sheet; the person uses \`Trust certificate…\` in widget detail, and a new \`Allow\` starts a new expectation.
- As built (#554): a fetch attempt cancelled while it runs (for example when another card's consent sheet covers home) counts as **not contacted**, so it doesn't end the post-\`Allow\` expectation, and the origin's first-pin sheet still opens when its handshake finishes.
- **Changed certificate:** the \`Review certificate…\` button on that origin's row in widget detail.
- **Several origins waiting:** one sheet at a time, in a FIFO queue, as \`HttpSecretPrompts\` does. \`Don't trust\` on
  one moves on to the next.
- As built (#554): a follow-on sheet is queued when its handshake finishes, so when two cards are approved while both handshakes are still waiting, the sheets appear in the order the handshakes finish, not the order of the \`Allow\` taps. The queue is still first-in first-out by arrival.
- The sheet pins exactly the fingerprint it displayed. If the server's certificate changed again after the sheet
  opened, the next fetch compares against the stored pin and, on a mismatch, waits as \`CertChanged\` again.

## 7. Milestones

| Milestone | Scope | Done when |
|---|---|---|
| **M1 Store and fingerprint** | \`CertPins\`, SHA-256 leaf digest, display and TalkBack formatting (§8.6) | JVM tests: round trip, atomic write, fail-closed cases, formatting |
| **M2 Trust decision** | \`PinnedTrust\`, the \`Reply.NeedsPin\` / \`Reply.CertChanged\` mapping, per-hop origin, hostname rule | \`FetchClientTest\` matrix (§9) passes on \`TestNet\` / \`TestTls\` |
| **M3 Waiting** | \`Waiting.NeedsPin\` / \`Waiting.CertChanged\`, \`warn_cert_needs_pin\`, unblock after trust or forget | scheduler tests: waiting source pauses without backoff, retries after unblock |
| **M4 Sheets and detail** | first-pin and re-pin sheets, FIFO queue, detail rows, \`Forget certificate\` dialog, card status text, strings | Compose tests for copy, focus, TalkBack text |
| **M5 Device pass** | emulator and phone with a self-signed LAN server | test-plan §24 manual rows pass |

## 8. UX (Pragma's calls, target)

### 8.1 Existing sheet copy

The first-pin sheet (\`pin_title\`, \`pin_body\`, \`pin_sha_label\`, \`pin_trust\`, \`pin_dont_trust\`, \`pin_a11y\`) and the
re-pin sheet (\`tofu_changed_title\`, \`tofu_changed_body\`, \`tofu_trust\`, \`tofu_dont_trust\`) stay as in ux.md §17.13.
\`Don't trust\` is the initial focus on both.

As built (#562), an activation key (Enter, numpad Enter, D-pad centre or Space) whose press began before the sheet was composed is ignored: its down, repeats and release do nothing, even if the release arrives as a fresh down. So holding Enter from before the first-pin or re-pin sheet opens and then letting go does not press \`Don't trust\`. Each sheet records the uptime when it is composed and ignores an activation event whose \`KeyEvent.downTime\` is earlier, in the sheet window's callback and in the sheet content. A press that starts after the sheet opened still works once, and a sheet that replaces another in place gets its own composition time (\`key(p.origin, p.fingerprint)\`).

As built (#569), while any key that was already down when the surface opened is still held, the surface ignores every key, including Tab, the arrows and Enter, until that key is released, so Tab during the hold can no longer move focus to \`Trust certificate\`, \`Trust new certificate\` or \`Forget\`. Modifier, lock, volume, mute and media keys neither count as held nor block. A hold whose release was missed ends after 600 ms without a key-down or repeat. That does not apply to a hold the surface itself got a repeat of, because Android stops repeating a held key as soon as another key goes down: such a hold lasts until its release, or until the surface loses window focus and the release can go elsewhere. So however many keys come in during the hold, none reaches a button. If another key goes down before the first repeat (about half a second), the surface learns of the hold only from its release; on a certificate prompt focus then goes back to the safe button; and the held key's own late events stay ignored. On \`main\` this covers both certificate sheets, the \`Forget certificate\` dialog and the app drawer; the long-press item sheets keep the older rule, which ignores only the held Enter. As built (#569), the sheet's drag handle stays visible and draggable but is hidden from TalkBack, so the first TalkBack stop on either sheet is \`Don't trust\`. A sheet opened by a key (the last input on home was a key press) puts its window in keyboard mode, so \`Don't trust\` shows its focus highlight right away instead of only after another key.

### 8.2 First-trust \`status.json\` copy

New \`warn_cert_needs_pin\`:
\`%1$s: "%2$s" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint.\`

### 8.3 Reopening after \`Don't trust\` (widget detail page)

On that origin's capability row under \`Approved on this phone:\`, mirroring the secret rows. As built (#554), when nothing is approved (after \`Forget approval\`, or on a card that was never approved) there is no \`Approved on this phone:\` section, so the waiting state and its button show instead under the \`https://\` origin the card declares in \`This widget can:\`. As built (#559), the certificate wait itself survives \`Forget approval\` and lasts as long as any card in the config declares the origin, or an allowed card is still approved for it (§5), so \`Trust certificate…\` stays on that row and trusting from there pins the certificate and clears the wait. The card's \`Permissions\` page, opened from the \`Permissions\` entry in its long-press sheet, is this widget detail page:

- **First-trust waiting:** state line \`Waiting for your OK to trust its certificate\`; button \`Trust certificate…\`
  (TalkBack: \`Trust certificate for %1$s\`). Card \`as of\` status line: \`Certificate not trusted\`
  (1-row corner TalkBack: \`stale, certificate not trusted\`).
- **Changed-certificate waiting:** existing state line \`Paused: certificate changed\` (\`cert_paused_status\`);
  button \`Review certificate…\` (TalkBack: \`Review new certificate for %1$s\`).

### 8.4 "Leaves the widget off"

Where existing copy says \`Don't trust\` "leaves the widget off", it means **fetching from that origin stays paused**
(last-good data kept as stale, or \`—\`). It does **not** flip the widget's \`Turn off\` switch.

### 8.5 Managing pins

Each pinned \`https\` origin gets a block under its origin on the detail page: the monospace SHA-256 fingerprint with
a copy action, and \`Forget certificate\` (\`error\` colour; TalkBack: \`Forget certificate for %1$s. Can't be undone.\`).

Confirm dialog (initial focus on \`Cancel\`, no Undo, no History row):
- Title: \`Forget certificate for %1$s?\`
- Body: \`The trusted certificate is removed from this phone. Every widget that connects to %1$s stops updating until you trust its certificate again.\`
- Buttons: \`Forget\` / \`Cancel\`
- Snackbar: \`Certificate forgotten.\` (4 s, no Undo)

As built (#562), the held-key rule in §8.1 also covers this dialog: an Enter held before the dialog opened does not press a button when it is released, even after Tab has moved focus. As built (#569), while any key held before the dialog opened is still down, the dialog ignores every key, Tab and the arrows included, until that key is released (tofu-https.md §8.1). A dialog opened by a key shows \`Cancel\`'s focus highlight right away. At 200 % font scale and high display density the dialog may stack its buttons (Material stacks \`Forget\` above \`Cancel\`); \`Cancel\` is still first in Tab order, and the first Tab lands on \`Cancel\`.

\`Forget approval\` leaves pins alone, because pins are shared per origin across widgets. As built (#554), after \`Forget approval\` the pinned SHA-256 block stays on the detail page under its origin, now under \`This widget can:\`, with \`Copy fingerprint\` and \`Forget certificate\`, so a pin shared with other widgets can still be seen and forgotten. As built (#567), when a still-pinned origin is waiting because its certificate changed, the waiting row (\`Paused: certificate changed\`, \`Review certificate…\`) comes first and the pinned block below it is labelled \`Previously trusted SHA-256\` instead of \`SHA-256\`. When nothing is approved, the waiting state and the pinned block also show under \`This widget can:\`, even on a card that was never approved.

### 8.6 Fingerprint display

- As built, `CertFingerprint.display` (visual) and `CertFingerprint.spoken` (TalkBack) return `null` when the input
  isn't a 64-hex-digit digest.
- Visual: colon-separated uppercase hex pairs (\`A1:B2:…\`) in \`FontFamily.Monospace\` inside a \`surfaceVariant\`
  rounded box, wrapping **between pairs** and never splitting a 2-character pair, even at 200 % font scale.
- A \`Copy fingerprint\` button beside the \`SHA-256\` label.
- TalkBack "in pairs": space-separated hex characters grouped in comma-separated pairs
  (\`"A 1, B 2, C 3, …"\`), so speech never reads colons as times or pairs such as \`CA\` / \`DE\` as abbreviations.
- Re-pin sheet: show both, \`New SHA-256\` first (prominent, with a Copy button) and \`Previously trusted SHA-256\`
  below in secondary style.

### 8.7 Several origins waiting

One sheet at a time, FIFO, matching \`HttpSecretPrompts\`. Follow-on sheets after \`Allow\` arrive when their handshakes finish, so with two cards approved while both handshakes wait, the sheets open in handshake-finish order, not \`Allow\`-tap order (#554).

## 9. Test matrix

JVM tests on \`TestNet\` / \`TestTls\` (extend \`TestTls\` with keystores for an expired and a not-yet-valid certificate,
and a certificate without a matching name; not MockWebServer).

| ID | Setup | Expected |
|---|---|---|
| T1 | Server certificate trusted by the test client context, no pin | \`Ok\`; hostname checked |
| T2 | Trusted certificate, a pin exists for the origin (any value) | \`Ok\` (system trust wins); pin unchanged |
| T3 | Trusted certificate, wrong hostname | \`TlsFailed\` |
| T4 | Self-signed, no pin | \`NeedsPin(origin, fp)\`; the server received **no request bytes** |
| T5 | Self-signed, pin equals its leaf | \`Ok\` |
| T6 | Self-signed, pinned, leaf CN/SAN doesn't match the host | \`Ok\` (hostname check skipped for the pinned leaf only) |
| T7 | Self-signed, pin differs | \`CertChanged(origin, newFp)\`; no request bytes |
| T8 | Self-signed, expired, no pin | \`TlsFailed\`; no \`NeedsPin\` |
| T9 | Self-signed, expired, pin equals its leaf | \`TlsFailed\` |
| T10 | Self-signed, not yet valid | \`TlsFailed\`; no pin offered |
| T11 | Pin on \`https://ha.example.com:PORT\`; same host on another port, or \`http://\` | pin doesn't apply |
| T12 | Redirect from a pinned origin to another approved https origin with a self-signed certificate | the second hop is decided by **its own** origin's pin |
| T13 | \`cert-pins.json\` corrupt, wrong version, non-canonical origin, \`http://\` origin, bad digest | entry ignored; \`NeedsPin\`, never accepted |
| T14 | Trust, then forget | pin stored then removed; waiting sources unblocked |
| T15 | \`SourceFetcher\`: \`NeedsPin\` / \`CertChanged\` | \`Outcome.Wait\` with the right warning; no backoff |
| T16 | Pins never appear in \`status.json\`, \`launcher.json\` or logs | grep of outputs |
| T17 | Compose: sheet copy, \`Don't trust\` initial focus, FIFO queue, detail rows, Forget dialog, fingerprint wrap at font scale 2.0, TalkBack pairs | as §8 |

Device (Grace / R): emulator, and a phone against a self-signed LAN server. See test-plan §24.

## 10. Open points (my calls unless Christopher says otherwise)

1. **Kept pin after an upgrade (D8).** Kept and shown, rather than deleted, so going back to the self-signed certificate doesn't ask again for one already trusted.
2. **\`cap_tofu_note\`** (ux.md §17.13, "pin on approve") describes an older idea where approving pinned the certificate. Under this design approving never pins; the follow-on sheet does. I propose not showing \`cap_tofu_note\` in #371.
3. **First-trust follow-on after \`Allow\`** needs the fetch that follows \`Allow\` to report \`NeedsPin\` back to the UI. Sprite picks the signal (for example the waiting state plus the in-memory fingerprint).
