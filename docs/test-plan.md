# Test plan: reflow-launcher (formerly config-launcher)

Sources: [`ARCHITECTURE.md`](../ARCHITECTURE.md) (cited as **A§n**; resolved questions as **A§15 OQ-n**, **A§16 AQ-n**, **A§17 Qn** and **A§18.n**), [`schema/launcher-config.v1.schema.json`](../schema/launcher-config.v1.schema.json), [`docs/ux.md`](ux.md) (banners B1-B8, **UX§n**), and [`docs/research-spike.md`](research-spike.md) (**spike §n**). Later sections override earlier ones: A§18 > A§17 > A§15/§16. **v3** (this revision) replaces Q1-Q16 of v2 with the A§17 rulings and adds the A§18 changes: **minSdk 29** (coordinator ruling of 2026-10-18 15:27 MDT, now in A§18.3 via #32; A§18.6 resolves the v3 questions), automatic merge, Skip for now, the keyboard-up drawer, the label backdrop, the device matrix and performance budgets. Each case cites its ruling. The questions still open are listed at the end.

Levels: **U** = JVM unit test (`model`/`config`, no Android), **S** = store test against the fake `DocumentAccess` (A§11), **R** = Robolectric, **I** = instrumented (emulator matrix API 29, 35, 36, test `DocumentsProvider`), **M** = manual on a real phone.

Fixtures are real files in [`test-fixtures/configs/`](../test-fixtures/configs/). Each one's expected outcome is in `manifest.json` (see §2 below). `test-fixtures/gen_fixtures.py` regenerates them deterministically, and `test-fixtures/check_schema.py` checks them against the schema (0 mismatches; one fixture can't be checked because Python's parser hits its recursion limit). A copy lives in `app/src/test/resources/configs/` for the JVM tests (A§11); keep the two in sync by regenerating them.

## 1. Schema validation (A§3, A§15)

| ID | Steps | Expected | Level | Ref |
|---|---|---|---|---|
| SV-1 | Load `valid/minimal.json`. | Model built and rendered, no banner. | U, R | A§3 |
| SV-2 | Conformance (A§17 Q2), in `KotlinOnlyConformanceTest` and `check_schema.py`. | Both validators accept everything in `valid/`. Kotlin rejects everything the schema rejects (`both`). Each fixture tagged with a Kotlin-only rule in `manifest.json` (`kotlinOnly`: duplicate-ids, overlapping-cells, cell-outside-grid, item-total, duplicate-keys, parser-depth, byte-cap, nul-or-encoding) **must be accepted by the schema**, so the list stays honest, and must be rejected by Kotlin. | U | A§17 Q2 |
| SV-3 | `widget`, `text`, `intent` item types. | Rejected, B2, last-good kept. No v1 type is ever silently dropped. | U | A§15 OQ-1 |
| SV-4 | Grid out of 2-12, cell outside the grid, overlapping cells, non-integer x. | Errors that are never clamped: the whole file is rejected with B2 listing each problem. | U | A§15 OQ-2, AQ-3 |
| SV-5 | `schemaVersion` missing, `"1"`, or `2`. | Missing or a string: invalid. 2: refused with the banner "This file needs a newer Reflow Launcher" and never downgrade-written. | U, R | A§3 rule 4, A§15 OQ-3 |
| SV-6 | Migration (once v2 exists): load a v1 file. | Migrated in memory, with no write until a user edit or "Upgrade file". Then a backup goes to `.configlauncher/backup/launcher.v1.<ts>.json` first, `x-` keys and IDs are unchanged, and there are golden-file tests per step. | U, S | A§3 rules 2-5 |
| SV-7 | `x-` keys at the root, on a page, and on an item (`valid/x-keys.json`), then make an edit. | Preserved verbatim, written after the known keys. Any other unknown key, typos included, is B2. | U | A§15 OQ-4 |
| SV-8 | Duplicate `id` anywhere; same app in the dock and on a page; same app twice on one page. | Duplicate id: error. Dock plus page: valid. Twice on one page or in one folder: warning only. | U | A§15 OQ-5 |
| SV-9 | File named `layout.yaml`, `launcher.json5`, or a JSON file with comments or trailing commas. | Only `launcher.json` at the folder root is read. Comments and trailing commas: B1. | U, S | A§15 OQ-6 |
| SV-10 | Canonical write: make one edit and compare bytes. | 2-space indent, schema key order, `x-` keys last, LF, trailing newline, no BOM, `revision` = max seen + 1. | U | A§3 Canonical, A§15 OQ-20, AQ-2 |
| SV-11 | Missing `revision`, or `revision` lower than the last seen. | Valid and accepted, because the hash decides. The next launcher write uses max + 1. | U, S | A§15 OQ-19, OQ-20 |

## 2. Malformed and hostile configs (A§8 "data, never code", A§15 OQ-4, OQ-9, OQ-11, OQ-12)

Principle: nothing in the file ever builds an Intent. The launcher only launches (package, activity) pairs resolved through `LauncherApps`, and shortcuts through `startShortcut`.

| ID | Steps | Expected | Level | Ref |
|---|---|---|---|---|
| HC-1 | For each fixture in `manifest.json`, load it as the folder file while a valid layout is showing. | Matches the `expect` column. Every invalid fixture leaves the current model unchanged and never crashes. | U, S, R | manifest |
| HC-2 | `hostile-key-{action,uri,extras,script,cmd,exec}`, `intent-type`, `package-{intent-uri,tel-uri,http-url}`. | B2. A Robolectric assertion confirms no activity was started and `Intent.parseUri` was never called. | U, R | A§8, A§15 OQ-4 |
| HC-3 | `valid/unknown-package.json`, then tap the item. | Greyed out. Tapping launches nothing and shows the hint "Not installed" plus "Remove from layout". | R | A§3, A§15 OQ-28 |
| HC-4 | Shortcut whose `shortcutId` the package doesn't publish. | Valid file. Greyed out at runtime and never launched ("Shortcut no longer available"). | R | A§15 OQ-8 |
| HC-5 | 2 MiB cap: `valid/size-257k.json`, `valid/size-just-under-2mib.json` (exactly 2,097,152 bytes), `invalid/size-just-over-2mib.json` (2,097,153). Repeat the over-cap file with a fake provider whose `COLUMN_SIZE` lies (reports 1 KiB). | The 257 KiB and exactly-2 MiB files load. The cap is inclusive. Over 2 MiB is refused before a full read, using `COLUMN_SIZE`, and the streaming cap stops a lying size at 2 MiB. No OOM, and last-good is kept. | U, S | A§4 step 1, A§17 Q16 |
| HC-6 | `deep-nesting.json` (100k levels), `depth-9.json`, `valid/max-depth-8.json`. | Depth 9 or more: parse error, fails fast, no StackOverflowError. Exactly 8: valid. | U | A§15 OQ-9 |
| HC-7 | Totals: `2016-items.json` (compact so it stays under the byte cap), `21-pages.json`, 145 items on one page, 8 dock items, 49 folder items, `tags-17.json`. Plus `valid/2000-items-long-strings.json`: 2000 items with 100-char packages, 152-char activities, 60-emoji labels and 64-char IDs, 1.46 MiB canonical. | All the over-limit files are rejected: 2000 items, 20 pages, 144 per page, 7 dock, 48 per folder, 16 tags. The long-string file is valid, and its canonical re-encode is ≤ 2 MiB (`CanonicalSizeTest`). | U | A§15 OQ-9, A§17 Q1, Q16 |
| HC-8 | String caps: label of 61 chars and of 200 KiB, id of 65 chars, package of 1000 chars, shortcutId of 257 chars, and 257-char `activity`, `drawer.hidden[]`, `packagePrefix` and `match.packages[]`. | All rejected, by the schema too (A§17 Q1 added `maxLength: 256`). | U | A§15 OQ-9, A§17 Q1 |
| HC-8b | **Writer refusal** (WB-REFUSE): load `valid/writer-overflow-seed.json` (compact, 1.89 MiB, canonical form 2.13 MiB) and make any edit. | Write refused with B5 `Couldn't save your change: launcher.json would be over 2 MB.` The file stays byte-identical, and the edit is kept in memory (`WriterRefusalTest`). | S | A§17 Q16 |
| HC-9 | Unicode: `valid/bidi-label.json`, `valid/emoji-label.json`, `invalid-utf8`, `lone-surrogate`, `nul-in-label` (escaped `\u0000`), `nul-raw` (raw 0x00 byte), `utf16`, `valid/bom.json`. | Bidi, zero-width and other Cf/Cc characters are stripped at render and the file is untouched. The real icon is shown, and long-press shows the real name and package. Invalid UTF-8, lone surrogates, NUL (escaped or raw) and UTF-16: **B1** (parse error, A§17 Q3). A BOM is accepted, and the next write has none. | U, R | A§15 OQ-7, OQ-11 |
| HC-10 | `duplicate-key.json`. | B1 with a path. | U | A§15 OQ-12 |
| HC-11 | Package names: empty, `..`, leading digit, `/`, space, no dot, non-ASCII. Activity with `/` or `;`. | B2 from schema patterns. Nothing reaches `LauncherApps`. | U | schema `packageName`, `className` |
| HC-12 | Fuzz the parser and validator with 10k mutations of the valid fixtures. | Only "valid" or a typed error. Never an uncaught exception, and never a launch. | U | A§4 step 4 |
| HC-12b | Q1 cap in the schema: `package-1000-chars` is now a `both` fixture. | The schema rejects it too. | U | A§17 Q1 |
| HC-13 | Error mirror: load any invalid fixture. | `.configlauncher/status.json` gets {result, errors with JSON paths, hash, time} and no private-space data. | S | A§9, A§15 OQ-31 |

### Fixture index (`test-fixtures/configs/manifest.json`)

| File | Expected | Layer | Ref |
|---|---|---|---|
| `valid/minimal.json` | valid | both | §3 |
| `valid/bom.json` | valid (BOM stripped; next write has no BOM) | parser | §15 OQ-7 |
| `valid/x-keys.json` | valid; x- keys round-trip verbatim | both | §15 OQ-4 |
| `valid/no-revision.json` | valid | both | §15 OQ-20 |
| `valid/same-app-dock-and-page.json` | valid | both | §15 OQ-5 |
| `valid/same-app-twice-on-page.json` | valid with warning | kotlin | §3, §15 OQ-5 |
| `valid/unknown-package.json` | valid; renders greyed, never launched | both | §3, §15 OQ-28 |
| `valid/bidi-label.json` | valid; bidi/zero-width stripped at render, file untouched | both | §15 OQ-11 |
| `valid/emoji-label.json` | valid | both | §15 OQ-11 |
| `valid/grid-12x12-max.json` | valid | both | §15 OQ-2 |
| `valid/work-profile.json` | valid; work item honoured only if "Include work apps" on | both | §15 OQ-29 |
| `valid/revision-lower.json` | valid; accepted even if lower than last seen (hash decides) | both | §15 OQ-19 |
| `valid/max-depth-8.json` | valid (exactly depth 8) | parser | §15 OQ-9 |
| `invalid/empty.json` | parse error, B1, last-good kept | parser | §4, §15 OQ-14 |
| `invalid/truncated.json` | parse error, B1 | parser | §4 step 4, §15 OQ-18 |
| `invalid/trailing-garbage.json` | parse error, B1 | parser | §15 OQ-6 |
| `invalid/comments.json` | parse error, B1 (no comments) | parser | §15 OQ-6 |
| `invalid/json5-trailing-comma.json` | parse error, B1 | parser | §15 OQ-6 |
| `invalid/utf16.json` | parse error, B1 | kotlin-only (nul-or-encoding) | §15 OQ-7 |
| `invalid/invalid-utf8.json` | parse error, B1 | kotlin-only (nul-or-encoding) | §15 OQ-11 |
| `invalid/lone-surrogate.json` | parse error, B1 | kotlin-only (nul-or-encoding) | §15 OQ-11 |
| `invalid/nul-in-label.json` | parse error, B1 (escaped NUL) | kotlin-only (nul-or-encoding) | §17 Q3 |
| `invalid/nul-raw.json` | parse error, B1 (raw NUL byte: an unescaped control character, so a syntax error for any JSON parser) | parser | §17 Q3 |
| `invalid/duplicate-key.json` | parse error with path, B1 | kotlin-only (duplicate-keys) | §15 OQ-12 |
| `invalid/deep-nesting.json` | parse error, depth > 8, no StackOverflowError | kotlin-only (parser-depth) | §15 OQ-9 |
| `invalid/depth-9.json` | parse error, depth 9 > 8 | kotlin-only (parser-depth) | §15 OQ-9 |
| `invalid/missing-schemaVersion.json` | invalid, B2 | both | §15 OQ-3 |
| `invalid/newer-schemaVersion.json` | refused, "needs a newer Reflow Launcher" banner, never downgrade-written | both | §3 rule 4, §15 OQ-3 |
| `invalid/schemaVersion-string.json` | invalid, B2 | both | §15 OQ-3 |
| `invalid/missing-pages.json` | invalid, B2 | both | §3 |
| `invalid/zero-pages.json` | invalid, B2 | both | schema minItems |
| `invalid/21-pages.json` | invalid, B2 | both | §15 OQ-9 |
| `invalid/widget-type.json` | invalid, B2 | both | §15 OQ-1 |
| `invalid/text-type.json` | invalid, B2 | both | §15 OQ-1 |
| `invalid/intent-type.json` | invalid, B2; nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-action.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-uri.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-extras.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-script.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-cmd.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/hostile-key-exec.json` | invalid, B2 (unknown key); no Intent built, nothing launched | both | §8, §15 OQ-4 |
| `invalid/unknown-key-typo.json` | invalid, B2 | both | §3, §15 OQ-4 |
| `invalid/package-intent-uri.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-tel-uri.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-http-url.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-empty.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-dotdot.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-leading-digit.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-slash.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-space.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-no-dot.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-unicode.json` | invalid, B2; nothing launched | both | §3 schema packageName, spike §3 |
| `invalid/package-1000-chars.json` | invalid, B2 (256-char cap, now in the schema) | both | §17 Q1 |
| `invalid/activity-injection.json` | invalid, B2 | both | schema className |
| `invalid/id-uppercase.json` | invalid, B2 | both | §3 Stable IDs |
| `invalid/id-65-chars.json` | invalid, B2 | both | §15 OQ-9 |
| `invalid/duplicate-id.json` | invalid, B2 | kotlin-only (duplicate-ids) | §3, §15 OQ-5 |
| `invalid/overlapping-cells.json` | invalid, B2 | kotlin-only (overlapping-cells) | §15 OQ-2, AQ-3 |
| `invalid/cell-outside-grid.json` | invalid, B2 (grid is 4 wide) | kotlin-only (cell-outside-grid) | §15 OQ-2 |
| `invalid/negative-x.json` | invalid, B2 | both | §15 OQ-2 |
| `invalid/grid-13.json` | invalid, B2 | both | §15 OQ-2 |
| `invalid/grid-1.json` | invalid, B2 | both | §15 OQ-2 |
| `invalid/x-float.json` | invalid, B2 | both | §15 OQ-2 |
| `invalid/x-huge.json` | invalid, B2/B1; no overflow | both | §15 OQ-2 |
| `invalid/page-item-missing-xy.json` | invalid, B2 | both | §3 |
| `invalid/dock-item-with-xy.json` | invalid, B2 | both | §3 |
| `invalid/folder-child-with-xy.json` | invalid, B2 | both | §3 |
| `invalid/nested-folder.json` | invalid, B2 | both | §15 OQ-10 |
| `invalid/dock-8-items.json` | invalid, B2 | both | schema maxItems 7 |
| `invalid/label-61-chars.json` | invalid, B2 | both | §15 OQ-9 |
| `invalid/label-1mb.json` | invalid, B2 | both | §15 OQ-9 |
| `invalid/profile-private.json` | invalid, B2 | both | §15 OQ-31 |
| `invalid/profile-numeric.json` | invalid, B2 | both | §15 OQ-29 |
| `invalid/revision-negative.json` | invalid, B2 | both | schema |
| `invalid/unsorted-mode-bad.json` | invalid, B2 | both | §15 OQ-25 |
| `invalid/2016-items.json` | invalid, B2 (>2000 items total) | kotlin-only (item-total) | §15 OQ-9 |
| `valid/size-257k.json` | valid (under the 2 MiB cap) | store | §17 Q16 |
| `valid/size-just-under-2mib.json` | valid: exactly 2 MiB (2,097,152 bytes) is accepted | store | §17 Q16 |
| `invalid/size-just-over-2mib.json` | refused before full read (COLUMN_SIZE + streaming cap), last-good kept | kotlin-only (byte-cap) | §4 step 1, §17 Q16 |
| `valid/2000-items-long-strings.json` | valid: 2000 items, 100-char packages, 152-char activities, 60-emoji labels, 64-char IDs (~1.46 MiB canonical) | both | §17 Q16 |
| `valid/writer-overflow-seed.json` | valid to read (compact, under 2 MiB); after any edit the canonical output is over 2 MiB, so the writer refuses with B5 "launcher.json would be over 2 MB." and keeps the edit in memory | store | §17 Q16 |
| `invalid/tags-17.json` | invalid, B2 (tags maxItems 16) | both | §17 Q1 |
| `invalid/activity-257-chars.json` | invalid, B2 | both | §17 Q1 |
| `invalid/hidden-257-chars.json` | invalid, B2 | both | §17 Q1 |
| `invalid/package-prefix-257-chars.json` | invalid, B2 | both | §17 Q1 |
| `invalid/match-packages-257-chars.json` | invalid, B2 | both | §17 Q1 |
| `invalid/git-conflict-markers.json` | parse error, B1; with PR #21: "git merge conflict markers (line 3); finish the merge in git", last-good kept, no write | parser | A§18.1 git primary, CM-21, MG-4 |

## 3. Last-good fallback (A§4, A§15 OQ-13, OQ-14, OQ-15, OQ-16, AQ-7)

| ID | Steps | Expected | Level | Ref |
|---|---|---|---|---|
| LG-1 | Valid A is showing, then the file becomes invalid. | A stays, B1 or B2 appears, the folder file is not touched, and `last-good.json` is not overwritten. | S, R | A§4 step 4 |
| LG-2 | Fix the file to valid B. | B is swapped in atomically (one StateFlow assignment) and the banner clears. `last-good.json` = B, and A goes to history. | S, R | A§4 steps 6-7, A§9 |
| LG-3 | Kill the process, put an invalid folder file in place, cold start. | `filesDir/config/last-good.json` renders in the first frame, then the banner appears. | R, I | A§4 Fallback, AQ-7 |
| LG-4 | Fresh install: no last-good, invalid or missing file. | Built-in default (one empty page, dock from role queries, all apps in the drawer). B4 `No launcher.json yet.` with `Create from current layout` and `Reconnect`, or B1/B2. No crash loop, and nothing is ever auto-created. | R, I | A§15 OQ-14, A§17 (a), AQ-8 |
| LG-5 | While the file is invalid, drag an icon. | The broken file is copied to `.configlauncher/broken/launcher.<ts>.json`. Then the edited last-good layout is written to `launcher.json`, with the snackbar "Your broken launcher.json was saved to .configlauncher/broken/". | S, R | A§15 OQ-15, A§16 item 12 |
| LG-6 | Make 11 successful loads. | `filesDir/config/history/` holds 10. None are in the synced folder. | S | A§15 OQ-16 |
| LG-7 | `last-good.json` is written via temp + `File.renameTo`; kill between the two steps. | The previous last-good is intact. | U, R | A§4 step 7 |
| LG-8 | "Restore previous layout" (Settings) and "Restore last-good to file" (error sheet). | The restored version is written. The replaced folder file is first backed up to `.configlauncher/backup/`. | S, R | A§6, A§9, A§16 item 9 |
| LG-9 | Android backup and restore (`adb shell bmgr`). | `last-good.json` and history are excluded (`dataExtractionRules`). | I | A§15 OQ-13 |

## 4. Self-write guard (A§5, A§15 OQ-17)

| ID | Steps | Expected | Level | Ref |
|---|---|---|---|---|
| SW-1 | Drag, write, then the next poll. | The hash is in the self-write set: zero reloads, zero recompositions from the reload, one write. | S | A§5 steps 4-5 |
| SW-2 | 20 drags within 750 ms of each other. | One write after the last drop. Zero self-reloads. | S | A§5 step 2, A§15 OQ-22 |
| SW-3 | Five writes in a row, then the oldest content is externally restored. | The self-write set holds 4, so the oldest hash is treated as external and reloaded. That's correct, because it is a real change. | S | A§5 step 4 |
| SW-4 | An external rewrite that only changes whitespace or key order. | Reloads with an equal model. No write-back, and no re-canonicalisation. | S | A§15 OQ-17, AQ-2 |
| SW-5 | Syncthing or git touches the mtime only, or rewrites identical bytes. | The hash equals the last applied hash: no-op. | S | A§4 "SHA-256" |
| SW-6 | The provider changes the document ID on replace, with the same content. | Re-resolved by name, the hash is equal: no-op. | S, I | A§4, A§13 |

## 5. Store fault injection (fake `DocumentAccess`, A§5 Atomic writes, A§11, A§15 OQ-18, AQ-4)

Write sequence under test: write a new sidecar temp `.configlauncher/.launcher.json.<8hex>.tmp` or `.AGENTS.md.<8hex>.tmp` (or, when `.configlauncher` can't be used, a root temp with the same name) and verify by reading back → `"wt"` write to `launcher.json` and verify → on failure, restore from tmp → on failure, B5 Retry → delete the temp. Every temp is journaled. If a kill leaves the target empty or invalid and the temp is valid, the start sweep restores from that temp or keeps it as the only copy (#251, #263, #274). A fixed-name `.configlauncher/<name>.tmp` from a pre-#274 build has no hash: it is never restored from and never deleted as outdated; the start sweep deletes it only when it's empty, byte-identical to the target, or (AGENTS.md) byte-identical to a shipped template, else keeps it with one ▲ line (ux.md §4.3): `An older version of the app left .configlauncher/<name>.tmp, and <name> is missing or broken. The .tmp may be your only good copy. Copy it over <name> to keep it.` when the target is missing, empty or (launcher.json) invalid, else `An older version of the app left .configlauncher/<name>.tmp, and it doesn't match <name>. It's kept in case it's your only copy. Delete it once you don't need it.`, and a null display name after a create is treated as unconfirmed. Unit tests: `SafWritesTest`, `SidecarTempsTest` (kill mid-Replace of AGENTS.md, repeated Replaces/starts on a renaming, name-hiding provider leaving no `(N)` or fixed-name temps, null display name, legacy temps). The in-memory model and `last-good.json` keep the edit.

| ID | Fault injected | Expected | Level |
|---|---|---|---|
| FI-1 | `renameDocument`/`moveDocument` unsupported (throws or auto-renames to `launcher (1).json`). | Never called on the write path (assert zero calls), and the write succeeds. | S |
| FI-2 | Tmp write fails halfway. | `launcher.json` untouched. B5. Edit kept in memory and in last-good. | S |
| FI-3 | Tmp read-back hash mismatch (silent corruption). | `launcher.json` untouched. B5. | S |
| FI-4 | `launcher.json` write fails halfway (partial bytes on disk). | Restored from tmp with `"wt"`. The read-back hash equals the pre-edit content, and B5 offers a retry. | S |
| FI-5 | FI-4 and the restore also fails. | B5 "Couldn't save your change". Memory and last-good keep the edit, and Retry writes again. Nothing claims success. | S |
| FI-6 | Provider ignores truncate (old `"w"` bug: longer old content leaves a tail). | Always opened with `"wt"`. The read-back detects a tail and goes to restore, then B5. | S |
| FI-7 | Persisted permission revoked between reads (`SecurityException`). | B3 "Can't reach your layout folder", last-good rendered, edits queued in memory. No crash. On start, the `persistedUriPermissions` check shows B3. | S, R, I |
| FI-8 | Provider unavailable: cloud offline, provider process dead, `query` returns null, `openInputStream` throws `FileNotFoundException`. | Poll fails quietly with last-good kept. Writes give B5. Recovers on the next successful poll. | S |
| FI-9 | Disk full (`IOException: ENOSPC`) on the tmp write. | Caught before `launcher.json` is touched. B5. | S |
| FI-10 | Disk full on app-private storage (the last-good write). | The folder write still counts as success. One snackbar `Couldn't update the backup copy (phone storage full).`, logged in status.json, no banner, retried on the next load or write. The previous last-good stays intact. | S | A§17 Q4 |
| FI-11 | `launcher.json` deleted externally while the folder stays readable. | B4 with `Create from current layout` and `Reconnect`. Never recreated automatically. Tapping Create writes last-good (the starter only when there is no last-good). B4 isn't cleared by our own create alone: it clears when the next poll loads a valid file. | S, R | A§17 (a), AQ-8 |
| FI-12 | Torn read: the reader sees half of an external write. | The 300 ms stability re-check restarts. If it still parses, it fails validation and is rejected, never applied. | S |
| FI-13 | `.configlauncher/` can't be created (read-only provider). | B5 on write. Reads still work. | S |
| FI-15 | Grant revoked vs file missing, side by side: (a) remove the URI from `persistedUriPermissions`; (b) tree query throws `SecurityException` or `FileNotFoundException` for the tree itself; (c) tree readable but no `launcher.json` child. | (a) and (b): **B3** `Can't reach your config folder…` with **`Reconnect` only** (no Create). (c): **B4** with `Create from current layout` and `Reconnect`. B3 and B4 never show in app-private mode (A§18.2), and B4's Reconnect is hidden there (#16). | S, R | A§17 AQ-8, A§18.2 |
| FI-16 | Upgrade from a pre-#274 build with `.configlauncher/AGENTS.md.tmp` / `launcher.json.tmp` left over: (a) identical to the target; (b) a shipped AGENTS.md template, AGENTS.md deleted; (c) the target is a strict prefix of it (user shortened AGENTS.md); (d) it is a partial write starting with the complete target; (e) the target is torn (not a prefix), empty, missing, or (launcher.json) invalid; (f) the target is a different valid file. | (a), (b): deleted, no warning; AGENTS.md is not re-created. (c)–(f): the target is byte-identical afterwards, the temp is kept, and one ▲ `An older version of the app left …` line is shown on every start (`… is missing or broken … Copy it over <name> to keep it.` for an empty, missing or invalid target in (e); `… doesn't match … Delete it once you don't need it.` otherwise, never both) until the user deletes it or it matches the target (`SidecarTempsTest`). | S, R | A§17 AQ-4 |
| FI-14 | Provider whose `COLUMN_LAST_MODIFIED` never changes (always 0 or a constant), with a same-size external edit (e.g. one digit changed). | Not caught by the stamp. Caught by the hash read on **every 5th foreground poll** (≤ 10 s) and on every resume. Assert: with a fake clock and constant stamp, the edit is applied within 5 polls, and immediately after `onStart`. | S | A§17 Q5 |
| FI-17 | #317: an agent's `launcher.json` write lands during a phone save: (a) after the hash check, before the target write; (b) during the target write (read-back shows the agent's file); (c) again during the merge's own write; (d) on every attempt; (e) a torn mix of both writers; (f) with `Ask before merging`, and during `Keep mine`. | (a)–(c): the phone's ops are replayed onto the agent's newest file (revision = agent's + 1), status.json `ok` names that file's hash, merge snackbar. (d): B5 after 3 attempts, the agent's last file untouched, edit pending, no `ok` receipt; Retry merges. (e): never restored over; B6. (f): B6 / Keep mine replays onto the newest file (`LostWriteRaceTest`). | S, R | A§5 |

## 6. Concurrent edits: the conflict and drag matrix (A§5, A§6, A§17 Q6-Q9, A§18.2)

**Default since A§18.2: automatic merge.** On a hash mismatch at write time, or when a file arrives while ops are pending, the launcher replays the pending ops by ID onto the file and writes the result with no prompt. Snackbar: `Layout updated from launcher.json. Kept your N changes.` with `Undo`, which writes the file's version back. Both pre-merge versions go to history. **`Ask before merging`** (Settings, off by default) brings back the B6 `Use file` / `Keep mine` prompt. If the replay fails validation, B6 appears whatever the setting.

"Agent edit" means the file's hash changes to something that is neither base nor ours. Logic is tested at **S**, snackbars and B6 at **R**, and the rows marked † also get a Compose drag test at **I**. "Auto" is the default; "Ask" is with `Ask before merging` on.

| ID | Timing / setup | Expected (Auto, default) | Expected (Ask) |
|---|---|---|---|
| CM-1 | Agent edit, no pending local edits. | Applied directly. No merge snackbar beyond `Layout updated from launcher.json.` The replaced version goes to history. | Same. |
| CM-2 | Agent edit lands mid-drag. † | No model swap mid-gesture, and the file is parked as `incoming`. On drop, the move is replayed onto `incoming` and written. Snackbar `…Kept your 1 change.` + Undo. | On drop: B6. |
| CM-3 | CM-2, but the drop is cancelled (no op). † | `incoming` applied as a normal reload with `Layout updated from launcher.json.` No merge, no B6 (Q6). | Same (nothing is pending). |
| CM-4 | Agent edit within the 750 ms debounce after a drop. | Write-time hash ≠ base, so auto replay and write. Snackbar + Undo. | B6. |
| CM-5 | Agent edit arrives after our write but before our poll sees it. | External, applied (nothing pending). | Same. |
| CM-6 | **Undo** on the merge snackbar. | **Undo safety rule (A§18.2, A§18.6 Q-v3-6):** Undo re-reads and hashes the file. Unchanged since the merge: the pre-merge file content is restored through the normal write path. Undo must **never** overwrite an external change. The pre-merge file is always in history. See CM-22–CM-26. Tests: `AutoMergeTest`, `UndoSafetyTest` (#37). | n/a |
| CM-7 | Agent touched different items from mine. | Both changes survive. `revision` = max + 1. Only my ops' targets ("just touched") come from me; everything else comes from the file. | `Keep mine` gives the same result. `Use file` discards mine (snapshotted). |
| CM-8 | Agent deleted the item I moved. | Op dropped. Skip snackbar `1 change skipped because the item was removed in the file` + Undo. | Same after `Keep mine`. |
| CM-9 | Agent put something in my target cell. | Placed in the nearest free cell on the same page, else the first free cell on any page, else a new page. | Same after `Keep mine`. |
| CM-10 | My `Add` duplicates an app the agent already added to that container. | Skipped as a duplicate. | Same. |
| CM-11 | Replay result fails validation (injected). | Nothing written. **B6 regardless of the setting**, with only `Use file`. | Same. |
| CM-12 | The agent writes `revision` lower than, equal to, or missing compared with ours. | Ignored for conflicts: the hash decides. Our next write = max seen + 1. | Same. |
| CM-13 | Agent writes twice within 300 ms. | The stability re-check applies only the final content. | Same. |
| CM-14 | Q7 (a): the file was broken, I edit, and the file is **still the same broken bytes** at write time. | Broken copy to `.configlauncher/broken/launcher.<ts>.json`, then write mine (OQ-15). Snackbar `Your broken launcher.json was saved…`. | Same. |
| CM-15 | Q7 (b): the file was broken, I edit, and the agent **replaced it** before my write. | The hash check comes first: the new file is validated. If it's valid, it's a normal merge (Auto: replay + snackbar; Ask: B6), and **no** broken copy is made. If it's still invalid but different, it's treated as broken again (snapshot those bytes). | B6 when the new file is valid. |
| CM-16 | Q8: I make two more edits while the merge is pending (Auto) or B6 is up (Ask). | Auto: all queued ops replay together, and the snackbar counts them (`Kept your 3 changes.`). | Edits stay on screen and join the queue. Nothing is written until I pick. The banner counts them (`3 changes`). `Use file` discards all, `Keep mine` replays all. |
| CM-17 | Q9: replay `CreateFolder(f, [a,b,c])` where the agent removed `b` and moved `c` into another folder. | Partial folder from the members that still exist and aren't in another folder. Here only `a` is left, which is fewer than 2, so the folder is skipped and `a` placed on its own. Snackbar per A§18.4: `Folder "<Label>" wasn't recreated because its other apps were removed or moved in the file. "<App>" was placed on its own.` + Undo. With 2+ survivors the folder is built and the skipped members are reported. With none: `…because its apps were removed or moved in the file.` | Same after `Keep mine`. |
| CM-18 | Rename vs an agent rename of the same item. | Mine wins (the item is "just touched"). | Same after `Keep mine`. |
| CM-19 | Toggle `Ask before merging` on and off with ops pending. | The next conflict follows the new value. The setting is in app settings (SharedPreferences), not launcher.json, so toggling it doesn't write the file. | — |
| CM-20 | Syncthing conflict siblings `launcher.sync-conflict-*.json`, or `launcher (1).json`. | Ignored by the loader. A dismissible notice names them, and status.json lists them. Never merged or deleted. | Same. |
| CM-22 | Undo, file unchanged since the merge. | Pre-merge content restored (compare by ID; item order isn't semantic). Snapshots: pre-merge file + my merged model in history. Undo is one-shot. | n/a |
| CM-23 | Undo after an external change that doesn't touch the merged items (git pull via rename, **before** the next poll). | Only merged items are reverted by ID onto the new file; the external change is kept. The pulled file, pre-merge file and merged model are all in history. | n/a |
| CM-24 | Undo after an external change that moved/edited a merged item, or occupies the cell Undo would restore. | Cancelled, no write. Exact copy: `File changed again, Undo cancelled.` File bytes unchanged. Pre-merge file still in history (from the merge). | n/a |
| CM-25 | Undo when the file is now invalid or deleted. | Cancelled with the same message. Invalid bytes untouched; a deleted file isn't recreated. | n/a |
| CM-26 | git pull during the 10 s snackbar, polled (model reloads). | Undo stays offered (an external reload doesn't expire it) and then follows CM-23/CM-24. A local edit written after the merge, or ✕, expires Undo. Residual risk: an external write between Undo's hash read and its write (milliseconds) isn't detectable through SAF. | n/a |
| CM-21 | git: the pull brings a merge-conflicted file (`<<<<<<<` markers). | B1 with line and column, last-good kept. My pending ops stay queued until a valid file arrives, then merge as above. | Same (B6 once it's valid). |

Unit-level table test for the replay engine: rows for {Move, Add, Remove, Rename, CreateFolder} × {target exists, removed, cell occupied, duplicate, moved to another folder}.

## 7. Live reload and latency targets (A§4, A§15 OQ-22, OQ-23, A§11)

| ID | Steps | Expected / target | Level |
|---|---|---|---|
| LR-1 | File lands, then the user presses Home (`onStart`/`onResume` poll). | Visible **≤ 1 s** after landing on the device. | I, M |
| LR-2 | File lands while the home screen is already showing. | Visible **≤ 3 s** (2 s poll + 300 ms stability + parse). | S (fake clock), I, M |
| LR-3 | ContentObserver callback fires. | Immediate poll. | S, R |
| LR-4 | Launcher in the background. | Zero polls (assert with the fake clock and no wakeups). | S |
| LR-5 | Cold start, 300-item config. | First frame **< 500 ms** on a mid device, from last-good. | I (macrobenchmark) |
| LR-6 | Write-back debounce. | Write starts 750 ms after the last edit and never mid-drag. | S |
| LR-7 | **Poll cost and battery** (A§17 Q10). Targets: ≤ 5 ms CPU per poll (one children query, plus a ≤ 2 MiB hash read every 5th poll), < 1 %/h battery with home on screen, zero polls when home isn't visible. | **Per-poll cost:** a Macrobenchmark or instrumented trace with `Trace.beginSection("cl-poll")` around `engine.poll()`, then read the slice CPU time in Perfetto. Report the median and p95 over 300 polls with a 5 KB file and with a 2 MiB file (the hash poll). Run on the mid-range test phone. **Battery:** mid-range test phone, screen on at fixed brightness, launcher in front, airplane mode on, for 60 min. `adb shell dumpsys batterystats --reset`, then afterwards `adb bugreport` and load it in **Battery Historian**. Compare the app's estimated mAh with the battery capacity: < 1 % of capacity per hour. Repeat with home in the background for 15 min and assert 0 `cl-poll` slices and no wakeups. | I, M |
| LR-8 | The file is replaced via rename (new docId), as git or Syncthing do. | Re-found by name and reloaded. | S, I |

Sync transfer time is excluded from all targets (A§15 OQ-23).

## 8. New and uninstalled apps, Unsorted (A§3 Unsorted, A§7, A§15 OQ-25 to OQ-28)

| ID | Steps | Expected | Level |
|---|---|---|---|
| UN-1 | Install an unplaced app, `unsorted.mode: drawer` (default). | In the drawer. Home pages untouched, file untouched. | R, M |
| UN-2 | Same with `mode: page`. | Also shown on a synthetic last page titled `pageTitle`. Not written. | R |
| UN-3 | Same with `mode: hidden`. | The synthetic Unsorted page is removed (only that). The app **still shows in the drawer**. | R | A§17 Q11 |
| UN-4 | App in `drawer.hidden`. | Not in the drawer and not in Unsorted. Still shows and launches where it's placed explicitly. Listed under Settings → Hidden apps, where unhiding writes the file. | R | A§17 (b) |
| UN-4b | **The drawer includes placed apps:** an app placed on a page, one in the dock and one in a folder. | All three are listed in the drawer (personal plus badged work), minus `drawer.hidden`. | R, I | A§17 (b) |
| UN-5 | Drag an Unsorted app onto a page. | The only path that writes it. Explicit edit. | R |
| UN-6 | Uninstall a placed app. | Greyed, kept in the file. Tap shows "Not installed" plus "Remove from layout". | R, M |
| UN-7 | Reinstall it. | Active again in place. | R, M |
| UN-8 | Item without `activity`, and the package changes its default activity. | Follows the new default. | R |
| UN-9 | Item with `activity` that disappears: (a) the package has one launcher activity, (b) several. | (a) Falls back, file untouched until the next edit. (b) Greyed. | R |
| UN-10 | Package changes while the process is dead. | Reconciled on start. | R, I |
| UN-11 | Drawer rules: first match wins, and rules never move home items. | | U |

## 9. Work profiles and private space (A§7, A§15 OQ-29 to OQ-31)

| ID | Steps | Expected | Level |
|---|---|---|---|
| WP-1 | "Include work apps in config" **off** (default). | Work apps in the drawer with the badge. They can't be placed on pages, and nothing about them reaches the file or status.json. | R, I |
| WP-2 | Toggle **on**, drag a work app to a page. | Written with `"profile": "work"`. Launches in the work profile through LauncherApps. | I |
| WP-3 | File contains `profile: work` items while "Include work apps in config" is off. | Rendered greyed with the work badge and the hint `Turn on "Include work apps in config" to use this.` Not invalid, never deleted. Turning the setting on makes them live **without a write** (assert 0 writes). | R | A§17 Q12 |
| WP-4 | Same package in personal and work. | Two distinct items keyed by (package, activity, profile). | R |
| WP-5 | Work profile paused. | Items greyed with the badge. Tap calls `requestQuietModeEnabled(false)` (system prompt). Not deleted. | I, M |
| WP-6 | Work profile removed, or the file synced from a phone without one. | Greyed, kept in the file, "Remove from layout" offered. | R |
| WP-7 | Two work profiles. | First one wins. | R |
| WP-8 | Numeric user IDs or serials. | Never written: grep the written file and status.json. `profile-numeric.json` and `profile-private.json` are rejected. | U |
| PS-1 | Private space (API 35+) unlocked. | Private apps appear only in the private-space section at the bottom of the drawer. Not in Unsorted, and not affected by `drawer.hidden`. **Drag is blocked:** long-press offers only the system actions, and they can't be dropped on a page, the dock or a folder. Compose test: start a drag on a private tile and assert no `Edit` is emitted. | I, M | A§17 Q13 |
| PS-2 | Private space locked. | Its apps appear nowhere. | I, M |
| PS-3 | Any write or status.json update while private space is unlocked. | Contains no private-space package. | I |

## 10. Banners B3, B4 and B8 (A§17 AQ-8, AQ-9)

| ID | Steps | Expected | Level |
|---|---|---|---|
| BN-1 | B3 vs B4: see FI-15. Also check what each banner offers. | B3: `Reconnect` only. B4: `Create from current layout` and `Reconnect`. | S, R |
| BN-2 | B4, then tap `Create from current layout`. | Writes last-good (the starter only if there's no last-good). The banner stays until the next poll loads the valid file, then clears. It isn't cleared by the tap itself. | S, R |
| BN-3 | B4 while the git client is mid-pull (the file shows up 2 s later). | No write from us. B4 clears on its own when the file appears. | S, M |
| BN-4 | B8: load a file with an older `schemaVersion`. Needs a v0/v2 migration fixture once v2 exists; until then use a fake migration in a unit test. | Notice `launcher.json uses an older format (v{N}). It will be upgraded on your next change.` with `Upgrade now` and `✕`. Lowest priority: hidden while any B1-B6 is showing, and stacked below them. | R |
| BN-5 | B8 `Upgrade now`. | The original goes to `.configlauncher/backup/launcher.v{N}.{timestamp}.json`, then a write through the normal path (hash check; auto-merge or B6 on conflict). | S, R |
| BN-6 | **B8 `✕`, dismissed per hash:** dismiss, then (a) reload the same bytes, (b) restart the launcher, (c) have the agent write a *different* older-format file, (d) make an edit. | (a) and (b): B8 stays hidden, because the dismissed hash is in app settings (SharedPreferences). (c): B8 comes back for the new hash. (d): the edit still upgrades, with a backup first. | R |
| BN-7 | B8 while B2 is up. | Only B2 shows. B8 appears once B2 clears. | R |

## 11. Skip for now and app-private storage (A§18.2)

| ID | Steps | Expected | Level |
|---|---|---|---|
| SK-1 | Onboarding step 2 → `Skip for now`. | Source = `filesDir/config/source/launcher.json`, created explicitly by this choice. Settings shows `Layout stored on this phone only` with `Choose folder`. No B3 or B4 ever. | R, I, M |
| SK-2 | App-private mode: make an edit. | True atomic temp + `renameTo`. `.configlauncher/` artifacts go under `filesDir/config/source/.configlauncher/`. FileObserver-driven, with no 2 s polling (assert 0 `cl-poll` slices). | S, R |
| SK-3 | App-private mode, disk full. | B5. The edit is kept in memory. | S |
| SK-4 | **Phone → folder**, folder **without** `launcher.json`. | One write of the current layout to the folder, then the folder becomes the source. The app-private file is not deleted. | S, R, M |
| SK-5 | Phone → folder, folder **with a valid** `launcher.json`. | Dialog `This folder already has a launcher.json.` (a) `Use the folder's layout`: the folder file is loaded and the app-private file is kept as a history entry. (b) `Replace it with mine`: the folder file is copied to `.configlauncher/backup/` first, then mine is written. | S, R, M |
| SK-6 | Phone → folder, folder with an **invalid** `launcher.json`. | Same dialog, with up to three problems listed in the body and the buttons `Cancel` · `Replace it with mine`. The folder's file is never adopted. `Cancel` changes nothing; `Replace it with mine` copies the folder file to `.configlauncher/backup/` first. Neither choice loses either file. | R |
| SK-7 | **Folder → phone** (Settings → `Use phone storage`). | The current layout is copied into the app-private file, and the persisted grant is released (it's gone from `persistedUriPermissions`). No B3 afterwards. | R, I |
| SK-8 | Round trip: phone → folder → phone. | `Use phone storage` **overwrites** the app-private file with the on-screen layout (temp + rename) after snapshotting the previous app-private version to history (A§18.6 Q-v3-1). Folder → phone → folder then follows the ux.md §7 connect-later flow. | R |
| SK-9 | Debug build: `adb push` a new `launcher.json` into the app-private path (`run-as`). | FileObserver picks it up within 1 s. | I |

## 12. Drawer, keyboard and label backdrop (A§17 (b), A§18.1, A§18.2)

| ID | Steps | Expected | Level |
|---|---|---|---|
| DR-1 | Open the drawer (default settings). | The search field is focused and the keyboard is up (Q-C2). The list includes placed apps (UN-4b). | I, M |
| DR-2 | Keyboard up, press **Back**. | First Back hides the keyboard only. A second Back closes the drawer. | I, M |
| DR-3 | Keyboard up, **swipe down** on the list. | Hides the keyboard first. A further swipe down closes the drawer. | I, M |
| DR-4 | Settings → `Open keyboard with drawer` **off**, then open the drawer. | No focus, no keyboard. Tapping the field shows it. The setting survives a restart (app settings) and doesn't touch launcher.json. | R, I |
| DR-5 | Keyboard up with 2000 apps: type 3 letters. | Results filter on each keystroke (UX§2 rules). Enter launches the first result. | I |
| DR-6 | Hardware keyboard or Samsung DeX (mid-range test phone or flagship, if available). | Search field always focused. The IME is requested only when `hardKeyboardHidden != HARDKEYBOARDHIDDEN_NO`; with a hardware keyboard/DeX none is forced. `Open keyboard with drawer` controls focus only (A§18.6 Q-v3-2). Bug: #39. | M |
| LB-1 | Settings → `Label backdrop` (off by default). | Off: white label with a 1 dp 50% black shadow. On: a rounded 40% black scrim behind each home label. Stored in app settings (SharedPreferences), never written to launcher.json (assert 0 writes on toggle). | R, I |
| LB-2 | Backdrop on, on a busy, bright wallpaper. | Label contrast ≥ 4.5:1 against the scrim (screenshot + contrast check). Applies to home-grid labels incl. the label under a folder icon; **not** the open folder sheet, the drawer or the dock (A§18.6 Q-v3-3). | M |
| LB-3 | Backdrop on with a 60-emoji label and with a bidi-stripped label. | The scrim wraps the ellipsized text, with no overflow outside the cell. | I |

## 13. API-level gates (minSdk 29)

minSdk is 29 (Android 10). RoleManager, `LauncherApps.getProfiles`, shortcuts, adaptive icons and `requestQuietModeEnabled` are therefore always available. The pre-29 cases from the minSdk-23 draft are dropped: shortcuts below 26, plain icons, the home-settings fallback, the SAF `Show internal storage` hint. The old wall-display devices are **test-only** (Q-v3-9). Robolectric runs at `@Config(sdk = [29, 35])`. Android Lint `NewApi` is an error in CI.

| ID | Steps | Expected | Level |
|---|---|---|---|
| API-1 | Install on API 28 (an older test-only phone, if it's used, or an API 28 emulator locally). | `INSTALL_FAILED_OLDER_SDK`. Documented as unsupported, not a bug. | M |
| API-2 | Onboarding `Set as Home` on 29+. | `RoleManager.createRequestRoleIntent(ROLE_HOME)`. If the user declines, the onboarding step stays, and the app still works as a normal activity minus shortcuts (A§8). | R (sdk 29), I |
| API-3 | Shortcut items on 29+. | Launch when we're the default launcher. Otherwise disabled with `Set as Home to use shortcuts` (A§8). | R, I |
| API-4 | Private space below 35. | No private-space API calls. Gated at 35. | R (sdk 29) |
| API-5 | Quiet mode on 29+: paused work app. | Greyed with the badge. Tap brings up the system unpause prompt (`requestQuietModeEnabled`). | R, I |
| API-6 | Lint `NewApi` = error. | A deliberately ungated API 30+ call in a scratch branch fails CI (one-time check). | CI |

## 14. Samsung One UI quirks

Marked **(R)** where the expectation comes from research (public reports or docs), not from a device run. Confirm on the mid-range test phone first.

| ID | Steps | Expected / what to record | Basis |
|---|---|---|---|
| OU-1 | **Default launcher prompt:** install, open, `Set as Home`. Then press Home after installing another launcher, and after an OTA. | The RoleManager dialog on One UI 8 (mid-range test phone / flagship). Record whether One UI resets the default home after an update or an app update (reported on some OEMs, A§13 "home role resets"). | (R) for resets |
| OU-2 | **Secure Folder as a profile.** One UI 8 reclassified Secure Folder as a **private** profile. Older One UI implemented it as a **work (managed) profile** (Android Authority, Android Police reports on One UI 8). On the mid-range and flagship phones: Secure Folder exists, open or hidden. | One UI 8: not in our drawer as a work profile, and not shown unless we hold ACCESS_HIDDEN_PROFILES + HOME (we don't). On older One UI (e.g. the optional second test phone on Android 13): Secure Folder may show up as the "first managed profile" and be treated as `work`. Record which profile `InstalledApps` picks when both a real work profile and Secure Folder exist. Ruling A§18.6 Q-v3-4: skip managed profiles containing `com.samsung.knox.securefolder`; real work profile wins; detected Secure Folder is treated like private space. Heuristic **unverified**: see SF-A51. Bug: #40. | (R) |
| OU-3 | **Game Launcher / Game Booster.** | Game Launcher is an app, not a profile. Record whether games are hidden from LauncherApps when "Hide game apps" is on in Game Launcher. Expected: still listed by LauncherApps (they're normal launchable activities), unless Samsung hides them. | (R), unverified |
| OU-4 | **Battery optimisation and app sleeping:** Settings → Battery → Background usage limits (Sleeping / Deep sleeping apps), and "Put unused apps to sleep". | Our polling runs only while home is visible, so sleep should not affect it. Check: (a) after 1 h idle with the launcher in "Sleeping apps", pressing Home polls immediately (LR-1 ≤ 1 s); (b) the launcher is never auto-added to Deep sleeping; (c) the git client's own sync isn't killed (that's the git client's problem, but record it). The default home is normally exempt from app standby (R). | (R) |
| OU-5 | **One UI Home gestures:** Settings → Display → Navigation bar → Swipe gestures, with our launcher as Home. | Gestures stay enabled with a third-party home. Record (a) swipe-up-to-home latency before the first tap registers (a known One UI delay with third-party launchers: recents are provided by One UI Home), and (b) whether the recents animation targets our icon. Document it, but don't treat it as our bug. | (R) |
| OU-6 | **Edge panels:** enable the Apps edge panel and open apps from it. | The panel works independently of our launcher. Opening an app from it and returning Home leaves our state intact (no reload, no re-poll beyond the resume poll). | (R) |
| OU-7 | Samsung `Show internal storage` and the "Samsung My Files" provider in the SAF picker (mid-range test phone). | The picked git folder's authority is `com.android.externalstorage.documents`, so no cloud warning (Q15). | (R) |
| OU-8 | One UI "Lock Home screen layout" and "Home screen only" settings. | Apply to One UI Home only. No effect on us. Record it. | (R) |

## 15. Devices, emulators and performance

### 15.1 Device matrix
API levels are the latest **official** Android for each model, as listed in A§18.3. The version actually installed on Christopher's units isn't known; record it on first run (`adb shell getprop ro.build.version.sdk`, and the One UI version from Settings → About).

| Order | Device | Latest official Android (API) | Coverage |
|---|---|---|---|
| 1 | **a mid-range test phone (One UI)** | 16 (36) | **Full manual pass**, git sync first, One UI quirks (§14), poll cost and battery (LR-7), cold start (PF-2) |
| 2 | **a current flagship phone (daily)** | 16 (36) | Full pass after the mid-range test phone. Private space, Secure Folder (OU-2) |
| optional | a second test phone | 13 (33) | Smoke. Secure Folder on older One UI (OU-2). No private space |
| test-only | older test-only devices (API 28 / 24 / 23, and a modded phone whose ROM version is unknown) | Below minSdk 29 | Not supported. At most API-1 (install refused). No performance targets |

### 15.2 Emulator matrix (CI)
| API | Image | Purpose |
|---|---|---|
| 29 | `default` x86 | minSdk floor. RoleManager, `getProfiles`, quiet-mode request |
| 35 | `google_apis` x86_64 | Private space. Edge-to-edge |
| 36 | `google_apis` x86_64 | Current (flagship / mid-range test-phone level) |

Implemented as `.github/workflows/emulator-smoke.yml` (PR #23): nightly, on demand, on every PR and on pushes to main. It installs and cold-starts with crash/ANR detection, plus `am start -W` timings. Instrumented tests (`connectedDebugAndroidTest`) join the same matrix once `app/src/androidTest` exists.

### 15.3 Performance budgets and how to measure them
| ID | Budget | Device | Method | Pass |
|---|---|---|---|---|
| PF-2 | Cold start to first frame < 500 ms with a 300-item config (A§11) | mid-range test phone | `adb shell am force-stop com.anigeek.reflowlauncher`, then `adb shell am start -W -n com.anigeek.reflowlauncher/dev.nasawa.configlauncher.MainActivity` and read `TotalTime`. 10 runs after one warm-up. Cross-check with Macrobenchmark `StartupTimingMetric` (`timeToInitialDisplayMs`), R8-minified release build with a baseline profile. | Median < 500 ms |
| PF-5 | Poll cost and battery | mid-range test phone | See LR-7 | ≤ 5 ms per poll, < 1%/h |

## 16. Manual QA matrix, for later

**git is tested first** (A§18.1). Syncthing and Drive come after.

| ID | Setup | Steps | Expected |
|---|---|---|---|
| MG-1 | **git**, primary: a git client folder on the mid-range test phone (e.g. MGit, or Termux + git), cloned from a repo the PC agent pushes to. | Agent commits and pushes; pull on the phone; press Home. | Reload ≤ 1 s after the pull on Home, ≤ 3 s if home is showing. The file is replaced, so the docId may change and it's re-resolved by name. |
| MG-2 | git | Drag on the phone, commit and push from the git client, pull on the PC. | A small canonical diff (2-space, schema order). `revision` + 1. |
| MG-3 | git | Phone drag not yet committed, then pull a PC change to a different item. | Depends on the git client: it may refuse the pull (dirty tree). If it merges: auto-merge snackbar `Kept your 1 change.` (CM-7). Record the client's behaviour. |
| MG-4 | git | Pull a conflicted merge (markers; fixture `invalid/git-conflict-markers.json`). | B1 with line/column, last-good kept, no write from us (CM-21). |
| MG-5 | git | Check `git status` after a week of use. | Only `launcher.json` (and backup/broken, by preference) changes. `.configlauncher/*.tmp` and `status.json` are gitignored per the README snippet (A§17 Q14). |
| MG-6 | git | `git checkout` an old commit (file replaced while home is showing). | Reloads the old layout. Undo is possible with git, and the launcher's history has the previous one. |
| MS-1 | Syncthing (second) | Edit on the PC, then drag on the phone, then edit on both at once. | As MG-1/MG-3. A Syncthing conflict copy shows the notice (CM-20). |
| GD-1 | Google Drive (third, best effort) | Pick a Drive folder. | Soft warning `Cloud folders can take a while to sync. A Syncthing or git folder works best.` with `Use anyway` / `Choose another folder`. Record latency. Airplane mode leads to B5 or a delayed write, and the edit is never lost. |
| WP-M | Work profile (Test DPC on an emulator if no phone has one) | WP-1, WP-2, WP-3, WP-5 | As in §9 |
| PS-M | Private space on the flagship or mid-range test phone (Android 15+) | PS-1, PS-2, PS-3 | As in §9 |
| SF-M | Secure Folder on the mid-range and second test phones | OU-2 | Record it |

### Pending manual case (unverified heuristic, do later)
| ID | Device | Steps | Record / expected |
|---|---|---|---|
| SF-A51 | second test phone (Android 13, pre-One UI 8), Secure Folder set up; optionally also a real work profile. Later repeat on the mid-range and flagship phones (One UI 8). | `adb shell pm list users`; `adb shell dumpsys user`; for each managed user `adb shell cmd package query-activities --user <id> -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \| grep -i securefolder`; open our drawer. | **Pending.** Confirm Secure Folder appears as a *managed profile* whose launchable activities include `com.samsung.knox.securefolder`; that it's excluded and the real work profile wins (A§18.6 Q-v3-4). On One UI 8 record what shows (expected: private profile, invisible to us). Paste the outputs here. |

## 17. Manual checklist: mid-range test phone (One UI) (≈10 min, git sync, no app-killing)

Before you start: the launcher is set as Home, the config folder is the git repo folder in your git app, and the PC side can commit and push `launcher.json`. Have one small app ready to install.

1. **Home (30 s).** Press Home. The layout matches the file. No banner.
2. **Agent edit via git (2 min).** On the PC, move one app, commit and push. In the git app on the phone, pull. Press Home: it updates within about a second.
3. **Your edit via git (1.5 min).** Long-press and drag one icon. In the git app, commit and push. On the PC, pull: the file shows the move as a small diff.
4. **Merge (1.5 min).** Drag one icon, and before committing, pull a PC change that moved a *different* icon. Expected: `Layout updated from launcher.json. Kept your 1 change.` Both moves are kept. Tap **Undo** once to see the PC version come back, then drag again if you like. (If your git app refuses to pull with local changes, note that and skip.)
5. **Broken file (1 min).** On the PC, delete one `}`, commit, push and pull. The layout stays and the banner says the file can't be read, with the line number. Revert, push and pull: the banner goes away.
6. **Drawer (1 min).** Open the drawer: the keyboard comes up. Type 2 letters to filter. Check that an app you placed on the home screen is also in the list. Press Back twice (keyboard, then drawer).
7. **New app (1 min).** Install the small app: it appears in the drawer, not on a home page.
8. **Settings (1 min).** Turn on `Label backdrop`: dark pills behind the home labels. Turn it off again. Optionally turn off `Open keyboard with drawer` and reopen the drawer.
9. **Gestures (30 s).** Open any app and swipe up to go Home. Note if the first tap after returning feels delayed (a known One UI effect, just record it).

Report anything that differs, with a screenshot.

## 18. Automation and CI

- `build` job (existing): `./gradlew testDebugUnitTest` (JVM + Robolectric + store fakes, including `FixtureConformanceTest`, `KotlinOnlyConformanceTest`, `WriterRefusalTest`) and `assembleDebug`.
- Add a step for `python3 test-fixtures/check_schema.py` (needs `pip install jsonschema`).
- `emulator-smoke` job (PR #23): API 29/35/36 matrix, nightly, on demand, on every PR and on pushes to main.
- Robolectric at `@Config(sdk = [29, 35])` for the API-gate cases. Lint `NewApi` as an error.
- A test that fails on `android.*` imports in `model` and `config` (A§10, exists as `PureLayerTest`).

## 19. Long-press, tap and drag (ux.md §1 l.99–100, §2 l.150, §4 l.172, §12; A§15 #11, A§17 Q13; issue #53)

**Why v3 missed #53:** every UI test called `performClick()` or tested pure models, and the smoke script only cold-starts and checks for a crash or ANR. No test held a pointer or asserted a sheet or menu, so the `clickable` + `detectDragGesturesAfterLongPress` path on a stationary hold went unexercised.

| ID | Case | Expected | Auto |
|---|---|---|---|
| LP-1 | Tap a home app, shortcut or dock tile (< long-press timeout, including a still hold past the #280 drag hold). | Launches. No sheet. | R `LongPressGestureTest.tapLaunches`, `DragStartTest.releaseBetweenTheHoldAndTheTimeoutIsStillATap` |
| LP-2 | Stationary long-press (≥ `ViewConfiguration.longPressTimeout`, ~400–500 ms; jitter < 8 dp), release. | Item sheet opens with the **real app name and package** (even with a `label` override, A§15 #11), `Edit layout`, `App info`, `Remove from home`. **Nothing launches** on release. | R `longPressDoesNotLaunch`, `DragStartTest.stationaryHoldPastTheTimeoutStillOpensTheSheet`, E `scripts/longpress-smoke.sh` |
| LP-3 | Long-press on a folder tile; on a shortcut tile. | Same item sheet (folder: label + member count; shortcut: owning app's real name/package). | R/M |
| LP-4 | Hold then move > 8 dp after the drag hold (#280: half `ViewConfiguration.longPressTimeout`, 200 ms at the default 400 ms, 250 ms at 500 ms as on older or OEM defaults and in Robolectric). | Drag starts (lifted tile) before the long-press timeout, no sheet. Release on a new cell writes once. Moving back to the origin before release is still a drag, not a menu. Jitter < 8 dp after the hold is the tile's, so the pager can't take the gesture. | R `TimedLongPressTest`, `DragStartTest.moveAfterTheShortHoldStartsADragBeforeTheLongPressTimeout` + M (feel on hardware, #253) |
| LP-5 | Move > 8 dp *before* the drag hold (non-draggable tiles: before the timeout). | Page swipe / scroll, neither drag nor sheet. | R `TimedLongPressTest.moveBeforeTheHoldIsASwipeNotADrag`, `DragStartTest.moveBeforeTheHoldPagesAndNeverDrags` + M |
| LP-6 | Long-press empty grid space. | Home menu: `Edit layout`, `Reload layout`, `Settings` (app-only mode adds `Choose folder`). | E/M |
| LP-7 | Long-press a drawer app. | `Add to home` (first free cell, page 1 onward, else a new page), `Hide` (one write), `App info`. Work apps: `Add to home` only with "Include work apps". Drawer tiles don't drag from a stationary hold. | R/E |
| LP-8 | Long-press a folder child (open folder sheet). | Item sheet for the child; no launch. | R/M |
| LP-9 | Long-press a private-space app (A§17 Q13). | Only the system actions (`App info`); no `Add to home`, not draggable. | M (API 35+) |
| LP-10 | Item sheet actions: `Remove from home` (one write; folder → Undo snackbar per ux §14 R3), `App info` (opens system app details for the right user/profile), `Edit layout` (enters edit mode). | As described; one write per action. | R/M |
| LP-11 | Haptics (#281). | One `HapticFeedbackType.LongPress` tick through `LocalHapticFeedback` when a drag starts: once per drag, none per move, none on a tap or the item sheet. The system touch-feedback setting decides whether it buzzes (default flags, never forced). | R `DragStartTest.oneLongPressHapticPerDragStart` + M (on, then touch feedback off) |
| LP-12 | TalkBack: double-tap-and-hold on a tile; the tile node exposes `AccessibilityAction.ACTION_LONG_CLICK` **on the same merged node that carries the label**. | Opens the same sheet. The label isn't a separate focus stop without actions. | R `tileExposesLongClickAction` |
| LP-13 | TalkBack custom actions (ux.md §12): `Move to…`, `Add to folder…`, `Move to dock`, `Remove from home`, `Hide`. | Present on every placed item; each is one write. | R (semantics `CustomActions`) |
| LP-14 | Back / Home while a sheet or menu is open. | Back closes it; Home closes it and leaves edit mode (ux §14 R4). | M/E |
| LP-15 | #282 lift: drag in the top, middle and bottom rows. | Scales 1.0 → 1.15× over 120 ms on a 12 dp `surfaceContainerHigh` plate with an 8 dp shadow, at 0.92 alpha. Centred above the finger, bottom edge 16 dp above it; in the top row 16 dp beside it toward the screen centre. Never under the finger, always inside the window. | R `DragStateTest` (`raiseEasesInOver120ms`, `liftedTileSitsCentredAboveTheFinger`, `topRowGoesBesideTheFingerTowardTheCentre`, `placementClampsInsideTheWindowAndIsNeverUnderTheFinger`), `DragOverlayHomeTest` + M |
| LP-16 | #282 ghost. | The origin cell shows the source at 30 % alpha while lifted, settling or springing back. | R `DragOverlayTest.liftedTileIsPaintedOverTheDockAndTheSourceIsAGhost` |
| LP-17 | #282 target: the cell or dock slot under the finger (LTR, RTL, dock, rail). | One `targetAt(finger)` drives the highlight and the drop: the drop lands in the highlighted cell, the one under the finger, not under the lifted tile. Highlight: inset 2 dp, 8 dp corners, 20 % primary fill, 2 dp white stroke, 1 dp 60 % black ring outside it. | R `DragStateTest` (`dropAndHighlightUseTheFingerNotTheTileCentre`, `rtlHighlightAndDropMirrorTogether`, `dockSlotTargetUsesTheSameBands`, `highlightRectsMatchTheHitMathsEverywhere`), `DragOverlayTest.targetHighlightStyleUnderTheFinger`, `DragOverlayHomeTest` + M |
| LP-18 | #282 no target: a margin, the notice row, the dots, the hinge, a book fold's end half, a full dock, the item's own cell. | No highlight; the drop springs back (#212) and writes nothing. | R `DragStateTest.refusedOrOutsideMeansNoHighlightAndASpringBack`, `DragOverlayHomeTest` (title bar, book end half) + M |
| LP-19 | #282 tick. | One tick (`Haptics.cellTick`, dev1 fix) per new non-null target; none on leaving to no target, none at start (#281's buzz). Touch feedback off → no ticks. | R `DragStateTest.oneTickPerNewTargetAndNoneWhenLeavingToNoTarget` + M (setting off) |
| LP-20 | #282 accepted drop. | The tile moves and scales 1.15 → 1.0 into the target over 150 ms, then the edit is submitted (once). The highlight clears at release. Leaving composition mid-settle still writes once. The overlay then holds at the target until the tile has been laid out in its new place and that frame has drawn (1 s timeout): no frame shows the tile in its old cell. | R `DragStateTest` (`acceptedDropSettlesFor150msThenWrites`, `settleEndsOverTheTargetCell`, `leavingCompositionMidSettleStillWritesOnce`, `landingHoldsTheOverlayAtTheTargetUntilTheTileIsLaidOutThereThenOneFrame`, `landingGivesUpAfterTheTimeoutWhenTheTileNeverMoves`, `aNewDragDuringLandingEndsItWithoutASecondWrite`), `DropSpringBackTest.successfulDropSettlesThenWrites`, `DragOverlayHomeTest` landing (every frame) + M |
| LP-21 | #282 refused drop and reduced motion. | The #212 spring-back is unchanged (`RETURN_SPEC`, about 170–200 ms, no overshoot). Animator scale 0: no raise, settle or return animation, the write is immediate; the ghost, highlight and tick stay. | R `DragStateTest` (`refusedDropKeepsThe212SpringBack`, `reducedMotionRaisesAtOnce`, `reducedMotionWritesAtOnce`), `DropSpringBackTest` |
| LP-22 | Item sheet from the keyboard (#460, #463, #470). Held Enter, numpad Enter, D-pad centre or the menu key on a live card, a consent tile and a bound widget | The sheet opens once and the release of the held key does not press its focused button. The menu key opens it on its first key-down (also from a focused card control such as `Reload data`). Card: `Permissions`, `Resize`, `Reload data` (when declared), `Edit layout`, `Move to…`, `Remove from home`. Consent tile: `Review`, `Resize`, `Edit layout`, `Move to…`, `Remove from home`. App widget: `Retry` (failed only), `Reconfigure`, `Edit layout`, `Resize`, `App info`, `Move to…`, `Remove from home`. `Resize` opens the Width/Height stepper; `Move to…` opens the Move sheet; Cancel from each returns to the same item (a hosted widget: its own view). With TalkBack on, the same sheet | R `HomeItemSheetResizeMoveTest`, `HomeHeldEnterSheetTest`, `HeldEnterGuardTest`, `HomeHostedCancelFocusTest` + M (keyboard) |
| LP-23 | Touch-opened sheet (#460) | `Resize` is there and enters edit mode with the handles showing; there is no `Move to…` (Move stays in `Edit layout`) | R `HomeItemSheetResizeMoveTest` |
| LP-24 | Consent tile and hosted widget Enter (#463, #470) | Consent tile: a short Enter opens `Review` on key-up; held Enter or the menu key opens the item sheet. Hosted widget: held Enter opens the launcher's sheet once and the widget sees no click; a short Enter is replayed to the widget on release | R `HomeItemSheetResizeMoveTest`, `LongPressHostViewTest` + M |
| LP-25 | Menu key (#463, #468) | Menu on a card, a focused card control, a consent tile and an app widget opens the same sheet as held Enter, once, on the first key-down | R `HomeItemSheetResizeMoveTest`, `CardStopKeysTest` + M |
| LP-26 | Undo across a reload (#469 item 4, #472). Remove a card, an icon and a folder in turn, then reload `launcher.json` from disk inside the Undo window | The snackbar stays through the reload. If the id is already back (an agent put it back, even in other cells), Undo shows `"…" is already back on home.` and moves nothing. If another item now holds the old cells, Undo puts the card in the first free spot and leaves the other item alone. After Undo of a card, focus is on the restored card | R `HomeUndoReloadTest`, `HomeCardUndoFocusTest` + M |
| LP-27 | Edit-mode idle (#469 item 3). Press Tab and Shift+Tab for longer than 30 s in edit mode | Edit mode stays on while keys are pressed and ends about 30 s after the last key | R `EditIdleTest` (test clock) + M |

Automation: R = Robolectric Compose UI test (`performTouchInput { longClick() }`), E = `scripts/longpress-smoke.sh` (seeds app-only mode with one tile via `run-as`, `input swipe x y x y 800`, then a `uiautomator dump` that must contain `App info` and the real package, and the launcher must still be on top).

## 20. Tablets, landscape and foldables (ux.md §1.5, Archimedes' large-screen notes)

Evidence so far: QA run 2 ([CI run 40377723279](https://github.com/Nasawa/reflow-launcher/actions/runs/40377723279) on bee4fe3; the #177 matrix), points t7-port, t7-land,
t10-port, t10-land and fold-open at font 1.0 / 1.3 / 2.0. Until these checks exist, #177's Q2 interim stands: tablet,
landscape and fold G1–G3 are advisory through dev7 and blocking at dev8.

**Gaps in that evidence** (each needs a new point or fixture before its check can block):
- The fold points are a **simulated** inner screen (`wm size` 841 × 701). No live `FoldingFeature` on the matrix AVDs;
  L9 covers hinge geometry with `androidx.window:window-testing` injection. A real fold ↔ unfold / cover-screen matrix
  row stays later and advisory.
- No phone-landscape point, no RTL point, no width-class boundary points (599/600, 839/840 dp). The fold's 841 dp is 1 dp
  above Expanded.
- No cards on large screens, and no 6–7 item dock.

| # | Check | Expected | How |
|---|---|---|---|
| L1 | **No write on a window change.** Rotate ×4, fold/unfold ×2, resize in multi-window | `launcher.json` hash and `revision` unchanged, no `status.json` write, history unchanged | File hash before/after; logcat for writes |
| L2 | **Positions are exact** on every point | Every item and card is in column `x`, row `y` (span `w` × `h`) | From the xml: `floor((centre − blockLeft) / pitchW)` |
| L3 | **Pitch fills the page** on Medium/Expanded (and phone landscape) | `pitchW` = page width ÷ columns and `pitchH` = page height ÷ rows for the active orientation, so the block is the whole page area: left and right edges are the safe-area insets' edges (`homeDrawingInsets`, within 1 px), with no 144 dp cap and no 1.25 : 1 / 1.5 : 1 aspect cap (#466; the old capped, centred check is withdrawn). Compact keeps its 8 dp pad inside the block and its phone output unchanged (verified by `PhoneOutputGoldenTest`'s config JSON/SHA check; there are no screenshot goldens) | xml bounds inside safe insets; `HomeGeometryTest` (`landscapeCellWidthIsPageWidthDividedByColumns`, `medium600FillsThePage`, `expanded840FillsThePage`), `DockRailGeometryTest`; `PhoneOutputGoldenTest` |
| L4 | **Minimum and labels** (ladder-aware) | **Step 1 pass threshold:** `pitchH` ≥ **84 dp** at font 1.0 on t7-land and t10-land **once the end-edge rail is present** (L5). That is 56+16+12 — step 1 (56 dp + label) **runs only at ≥ 84 dp**, so a pass can never clip a label. §1.1's **80 dp** stays the preferred cell floor (touch/design intent), not an L4 pass number; between 80 and 84 the ladder is already on step 2. The rail's expected ~85 dp (from a ~175 dp page-column chrome estimate with no banner — harness/advisory only; runtime measures real height; not Q-A12) clears 84 — no column/row reflow. **When pitchH &lt; 84** (bottom dock still eating height, banner/notice chrome, Compact landscape, etc.) the §1.5 icon ladder runs: step 2 needs `pitchH` ≥ **76 dp** (48+label, labels whole); step 3 needs `pitchH` ≥ **60 dp** (48, labels cleanly hidden). **On every point** every label is full height or absent, never clipped (L15 / G1) — no step may pass with a clipped label. Matrix L4 reads pitch from xml dumps, not from the 175 dp helper. Until L5 lands, t7-land with a bottom dock (~64.5 dp on #194) is expected step 3 — the ≥84 half stays advisory there; the labels-whole-or-absent half still applies. No title-bar fit step for short windows (Q-A12) | xml pitch + label bounds ≥ 1 line or no label node |
| L5 | **Dock placement** | Rail on t7-land and t10-land (end edge; left in RTL), with `Apps`/`⋮` at its head; bottom on t7-port, t10-port and fold-open. Rail inside `safeDrawing` (nav bar on the same side, cutout side) | xml + insets dump |
| L6 | **Dock count.** Fixture `dock7` at t7-land, phone landscape and t7-port | All 7 fit, slots ≥ 48 dp, in file order (top → bottom on the rail); the rail scrolls rather than hides | New fixture `dock7` (dev8). Rail-geometry half stays **advisory** until the dock-rail PR lands; bottom-dock points can block earlier |
| L7 | **Page continuity.** On page 2, rotate and fold/unfold | Still `Second`, `Page 2 of 2` (restored by page `id`); edit mode, drawer and open sheets kept | Screenshot + xml |
| L8 | **Drag on a config change.** Start a drag, then rotate | Drag cancelled, nothing written, item in its old cell | Instrumented rotate-mid-drag (dev8) |
| L9 | **Hinge.** `FoldingFeature` injected via `androidx.window:window-testing` (`WindowLayoutInfoPublisherRule` + FoldingFeature test factory: book, tabletop, flat). Fold and posture come only from `WindowInfoTracker` | No cell, card or dock slot intersects the hinge bounds; book uses the start half, tabletop puts the grid on top and the dock below. Flat with `isSeparating == false`: hinge ignored. A flat hinge that separates (dual screen) splits like book/tabletop | Instrumented test with window-testing. A real fold-emulator posture row stays a later **advisory** matrix point (current fold points are `wm size` only) |
| L10 | **Placement is window-independent** | `Move to…` shows Column 1–4 / Row 1–5 everywhere; Undo's free spot, `Add to home` and the widget picker give the same answer on every point for the same file | Pure unit test on placement functions (dev8, cheap on JVM) + one UI smoke |
| L11 | **Page edges** | With the block equal to the page area there are no side margins on Medium/Expanded. Long-press on an empty cell opens the home menu, swipe-up opens the drawer, a drop outside the block's cells is refused, and a tap at each column centre hits the right item. Compact's 8 dp pad behaves as before | Instrumented (dev8 if time, else dev9) |
| L12 | **Class boundaries, phone landscape, RTL** | Points at 599/600 and 839/840 dp width, phone landscape (e.g. 800 × 360: rail, step 4 touch-floor — see L16) and one RTL point (grid mirrored, rail on the left; LTR keeps it on the right; page 1 and its dot on the right, left-to-right swipe moves forward) | New matrix rows (dev8) |
| L13 | **Cards.** Fixture with a 2×2 and a 4×1 card | `k` ≤ 1.5 on t10-land, no stretching, nothing crosses the hinge. Built in #476: a hosted widget's drawn tile is, per axis, `min(span × pitch, max(visual cap, provider minimum))`, never larger than its cells; cards keep the visual cap only. Built in #501 (#498): consent tiles fill their span (`HomeGeometry.consentTileSizeDp`); the cap applies to cards, hosted widgets and placeholders | New fixture `cards-large` (dev8) |
| L14 | **Fit warning comes from the load only** (Q-A12). Fixture with a long `{date}` bar. Load on the fold's inner screen, fold to the cover screen, rotate, resize in multi-window, then reload | No `status.json` write on fold, rotate or resize; the cover-screen bar steps down the ladder and truncates on screen with no new warning. The reload rewrites the warnings from a portrait bar at the cover screen's `smallestScreenWidthDp`. The matrix T3 check compares the warning with that load-time check, not with the step on screen (they match on a phone in portrait) | File hash + logcat; xml of the bar |
| L15 | **Icon ladder at 360 dp, font 1.3** (§1.5). `s360-mdpi-v2` (360 × 640 dp, font 1.3, title bar, 2 pages) after the 56 dp change | **Pass: every label is whole or cleanly hidden (no label node, still read by TalkBack), never clipped.** Expected today is step 2 (48 dp icons, labels whole): row pitch 77.6 dp, tile 73.6 dp, 48 + 17 + 8 = 73 fits with only 0.6 dp spare, so rounding or density on a real device may land on step 3 (48 dp, labels hidden), which also passes. The check doesn't pin the step. With a notice-row chip up it's step 3. **Fail:** a cut label (G1), a label overlapping its icon, or a 56 dp icon with its label cut | xml: each label height ≥ one full line or no label node; G1 |
| L16 | **Phone-land / short-pane touch floor** (§1.5 step 4, §12 Short-pane grid hit targets). Compact-height + rail, e.g. 800 × 360 phone-land, and short multi-window panes e.g. 800 × 312 (5-row file, title bar with `padding.vertical` that would otherwise steal height) | **Pass:** row count = file (never dropped); labels hidden whole; title-bar `padV` absorbed on height &lt; 480; `{page}` target still ≥ **48**; page dots still present. **When `rows × 48` fits:** `pitchH` ≥ **48 dp** and every home-tile hit area ≥ **48 × 48 dp** (2 dp gap inside the hit area). **When it doesn't** (short pane): `pitchH` ≥ **32 dp**; **behaviour** — every point in a tile's visible area activates that tile, and no tap in one tile's visible area reaches another (or the title bar); overlapping a11y hit bounds are allowed only where the visible tile wins (686e98d grow-down ~9 dp with the lower row winning is fine); title bar stays ≥ 48. **Fail:** rows dropped; a clipped label; `pitchH` &lt; 32; a tap in one tile's visible area activating another / the title bar; `{page}` &lt; 48; or a new `status.json` fit warning from window metrics (Q-A12). Banner/notice stealing height is a fail until dismissed — not a cue to drop rows. Strictly non-overlapping a11y bounds are **not** required (TalkBack explore-by-touch tidy-up is #208, not a G3 blocker) | xml + tap/visible-area hit testing on short panes; `PhoneLandLayoutTest` (#201) |
| L17 | **Landscape pick fills the page and ignores the keyboard** (#454, #466, #471, #473). A 4 × 6 file in landscape (page 752.8 × 254.9 dp, title bar off, rail), provider 260 × 48 dp, `RESIZE_BOTH`, no `targetCell*` | Cell width = page width ÷ 4 and cell height = page height ÷ 6; the pick is **2 × 2**, in range, with **no frame and no status line**; the stepper runs 2–4 wide and 2–6 tall. The same with the search keyboard open and with it closed (the keyboard changes no cell, as an inset or as a window resize; the window height is added back only outside multi-window and with `adjust=resize`). Rotating to portrait and back never adds, clears or re-runs the check | JVM: `WidgetLandscapeSizeTest.a51LandscapePageSlotGivesTheShortcutsProviderAnInRange2x2`, `HomeLandscapeCellTest`, `HomeGeometryTest`; one device pass |
| L18 | **A minimum larger than the grid** (#466 item 2) | The pick is clamped to the grid (not refused, not swapped for a smaller default); the amber frame and the `status.json` line (`size W×H is below the provider's minimum … Shown at W×H anyway`) appear; the stepper's minimum is clamped to the grid | JVM: `WidgetLandscapeSizeTest.aMinimumAboveTheGridIsClampedToTheGridAndWarnedNeverRefusedOrShrunk` |
| L19 | **Picker above the landscape keyboard** (#466, #473) | Landscape, Search focused, keyboard up: the sticky group headers are hidden, the first result row is displayed and ends above the keyboard. Portrait, and landscape without the keyboard, keep the headers. **Built in #476 (ruled 2026-12-10, Sprite assigned):** in landscape while the keyboard is up (IME inset > 0 or `isImeVisible`) the title row (`Widgets` / `Close`) is left out along with the section headers, so one full 48 dp result row shows, with the search field pinned and the list scrolling | JVM: `WidgetPickerHeaderImeTest.landscapeKeyboardUpCollapsesTitleAndHeadersAndShowsAFull48dpRow`, `WidgetPickerImeTest`; one device pass |
| L20 | **Drawn tile and chrome width follow the pitch** (built in #476, ruled 2026-12-10) | A hosted widget is drawn, per axis, at `min(span × pitch, max(visual cap, provider minimum))` in dp (cards and hosted placeholders keep the visual cap only; consent tiles fill their span since #501); the title-bar chrome width is `columns × pitchW`, not `columns × 144 dp`. (#482 item 1: on a device the landscape chrome is still short of the grid; routed to Sprite) | JVM: `HomeGeometryTest.drawnTileIsAtLeastTheProviderMinimumAndNeverLargerThanItsCells`, `HomeLandscapeCellTest.titleBarChromeWidthFollowsTheGridPitch` |

**dev8 automation scope (Pragma + Archimedes, from #193 / #194 eeff98f).** Automate now: **L10** (JVM unit), **L8** (instrumented rotate mid-drag), **L12** (matrix rows), **L6** (`dock7`) and **L13** (`cards-large`) as new fixtures — L6's rail half advisory until the rail lands — and **L9** via `androidx.window:window-testing` (not a real fold AVD). **L16** (phone-land touch floor) is covered by `PhoneLandLayoutTest` on the rail PR (#201); keep it green. **L11** if time else defer to dev9. L1–L5 and L7 stay on the existing large-tier matrix (L3/L4 wording above; L5 advisory until the rail PR). A real fold-emulator posture row is a later advisory add-on for L9.

**Config overrides (after dev8; placeholders until Q-A11 has a schema shape).** dev8 ships the §1.5 defaults only. Until
then the only check is O0.

| # | Check | Expected | When |
|---|---|---|---|
| O0 | An override key (e.g. `windowOverrides`) in a dev8 file | Rejected like any unknown key: B2 on the phone, an error in `validate.py` | dev8 |
| O1 | Columns/rows override per width class and orientation | That window uses the override grid; the other windows keep theirs; no write on rotate | after dev8 |
| O2 | Items outside a smaller override grid | Skipped on that window only, never moved or written; shown again on a window whose grid holds them; the warning comes from the file and matches on every device | after dev8 |
| O3 | Cell cap off, and a custom cap size | Cells stretch, or cap at the given size; still centred when on | after dev8 |
| O4 | Dock edge per orientation and posture (`top`, `bottom`, `start`, `end`) | Dock on that edge, inside `safeDrawing`, in `dock[]` order, mirrored for `start`/`end` in RTL | after dev8 |
| O5 | Orientation lock `portrait`, `landscape`, `system`, incl. a landscape-only phone | The lock holds; the rule doesn't flip itself after the lock rotates the screen | after dev8 |
| O6 | Fold: half-folded `span`, flat `asPhone` | `span`: home across both halves; `asPhone`: phone layout on the inner screen; no write on fold or unfold | after dev8 |
| O7 | Icon scale | Icons at scale × 56 dp, the ladder still runs, touch targets ≥ 48 dp, labels whole or hidden | after dev8 |
| O8 | Several matching entries | Later entries win field by field; an empty `when` matches every window | after dev8 |

Manual (TalkBack and keyboard, one tablet in landscape and one RTL point): focus order is rail head → banner → notice row
→ page label or title bar → grid in reading order → page dots → rail dock items top to bottom, whichever side the rail
is on. D-pad from a grid cell next to the rail moves to the nearest rail slot and back. Side margins take no focus.

Manual (keyboard Tab and TalkBack focus on a phone; ux §1.5, §17.7, #441): Tab follows the TalkBack order (grid row-major over cards, folders and icons, a card's own parts with it, the dock last, and the Undo snackbar after the dock while it is up: message, `Undo`, `×`, #486; the same for a card removal as for an icon removal, #495), the last dock item wraps to the first top-bar button, and Shift+Tab goes back through it. On the rail Tab goes dock → `Apps` or `⋮` → grid. Enter, numpad Enter or D-pad centre launches a focused icon or dock item, and a held press opens its sheet. A card's stop, then its buttons, then the next stop. After a card sheet, its `Permissions` page or the consent prompt closes (Back, the scrim or an action), focus is on that card, not the top of home. Remove lands on the next stop, else the previous one, else the page. With a bound hosted widget on the page (#447): Tab enters its first control, leaves to the next stop on the same page without flipping the pager, and Shift+Tab enters its last control and walks back; a bound widget with no focusable control is skipped; a card is entered at its last stop going backwards; the page label and dots are stops; Shift+Tab from `Apps` wraps to the dock. Cancelling Move or Resize, and removing the last item on a page, land on the next stop, then the previous, then the page label, the dots, then the top bar (last resort). Confirming Move to the same page keeps focus on the item. Removing an icon or folder says `Removed "…" from home.` and Undo restores the same cell. Removing a card announces only that same snackbar line, no separate `"…" removed.` (#457). Tab from `⋮` goes to the page label (no title bar) or to the first tappable `{page}` slot (title bar with one) and Shift+Tab comes back; with a date/time-only title bar Tab from `⋮` goes to the page's first stop, on a phone and on a rail (#461). TalkBack remove lands on the next stop, else the previous one, for every item type including a hosted widget (#465). Built in #508 with TalkBack on (#507), and in #516 with TalkBack off (#515, closed; A51-passed in recheck 14, rows 245, 246 and 262: [#515 recheck 14 comment](https://github.com/Nasawa/reflow-launcher/issues/515#issuecomment-7754941523)): after a keyboard removal, with TalkBack on or off, focus goes to the next hosted widget's own view, not into its inner views; it lands on that widget's own view even when the widget has no focusable control, while Tab skips such a widget. Picking a page from the page list puts TalkBack focus on the PAGE stop (#459). Built in #478: the Undo snackbar is a Tab stop after the last dock item and before `Apps` (`Undo`, then `×`), and its timeout pauses while focus is on it; removing a dock item lands on the next dock item, else the previous one; a failed Remove keeps focus on the item. Built in #488: the permissions banner's `Review` and `×` are Tab stops between the top bar's last button and the page. Built in #501 (#497): touching the banner's `×` with focus outside the banner (including focus the touch itself took away) keeps focus there; with focus on `Review` or `×`, focus goes to the page; focus never ends on nothing. Built in #508 (#504, recheck rows 191–192): focus dropped before the banner `×` gesture (an earlier touch, or another finger already down) no longer comes back to `Apps`. Built in #508 (#505, recheck row 194): with focus on the Undo snackbar's `Undo` or `×`, touching the banner's `×` keeps focus there. **Closed (#509, #510):** row 191 (a late focus loss after a quick tap) fell under #509. #509 closed after all tries on its deciding rows 264, 265 and 275 passed in recheck 15 (no flash, Tab working afterwards), and #510 is closed (recheck 15, 15 of 15 on debug and 15 of 15 on r8). With nothing focused at the `×` gesture's first down, touching `×` should refocus nothing. **Built in #520, A51-passed in recheck 15** ([#509 ruling comment](https://github.com/Nasawa/reflow-launcher/issues/509#issuecomment-7754941035)): If focus was null at the first down, the null state holds until the user's next key event or touch. Any focus gained without a key event in between is cleared, Apps included. This isn't bounded by FOCUS_RESTORE_FRAMES. **History:** on main `e5bcc01` (after #516), after a null first down focus was cleared only for `FOCUS_RESTORE_FRAMES` (8 frames), then the banner buttons were unblocked and the root's `descendantFocusability` restored. Nothing cleared focus after that, and `Apps` took focus back 0.1–0.3 s after the banner collapsed. #520 replaced this with the until-next-input hold. With focus on a control inside a hosted widget or card, it should keep that control, else go to that widget's or card's own grid stop, never the page label. The debug and R8 builds must match (historically, in recheck 14 on `e5bcc01`, #510 failed on the debug build only). **Open (#513):** a long hold on `×` (10 s or more) does not dismiss the banner and drops focus; not fixed in #516, pending device data. TalkBack reads the banner's `×` as `Dismiss` only (#492 item 6a, #496). Built in #501 (#492 item 4): with TalkBack on, removing an icon, folder or dock item from the item sheet is announced once after the sheet closes and focus lands, and the snackbar is not a live region on that path. Built in #501 (#498): a landscape consent tile 47.5 dp tall or taller, 2 or more cells wide, shows one row of text and fills its cells.

Manual (hosted widget bind after release; ux §16.3, #506): remove a bound hosted widget and wait for the Undo window to end, so its binding is released. Re-add an element with the same `id` from the layout file. Built in #508: it binds like a new id, silently if the bind is allowed, and shows `Tap to set up` only when the provider needs configuration or the bind isn't allowed.

Manual (hosted widget relayout and the banner coming back; ux §1.5 "Banner focus on touch", #511, #512): keyboard focus on a control inside a hosted widget; let the widget re-lay out (the provider rebuilds its views, or the removal snackbar enters or leaves). Expected: focus stays on the control with the same id, else goes to the widget's own view, and never jumps to another item. The end state is the control with the same id, else the widget's own view, and nothing after that; never a sibling control inside the widget (the widget's first control counts as a sibling unless it was the one held), never another item. If the widget's own view can't take focus, the restore does nothing and doesn't settle. **Closed (#511, fixed by #528):** recheck 20 (A51, main `62f119b`, stricter rule) passed every acceptance row: 320 (r8) 12 of 12 and 321 (debug) 12 of 12 kept the held control; 322 12 of 12 and 332 6 of 6 had Tab start from the restored control without being pulled back; 323 6 of 6, 330 4 of 4 and 331 (debug) 4 of 4 put focus on the widget's own view when the held control was gone; 327 7 of 7, 328 6 of 6 and 329 (debug) 6 of 6 passed; 334 and 335 (trace) and 337 passed. Rows 324 to 326 (recorded) showed no bounce and no move without input, the trace agreed across 82 tries, and row 333 (recorded) never ended on W1's first control or mic. For a FAIL, attach `adb logcat -s ReflowFocus` (debug or r8debug). Recorded follow-ups, low priority: #529 (row 336, TalkBack repeats the widget's own view 2 to 4 times during the parks) and #530 (row 337, the widget's own view stays a forward-only Tab stop after the control-gone hand-back). #531 kept the relayout-without-rebuild restore logic in `TileKeyboard.kt` after mutation tests showed it is still needed, and added hand-back tests. **History (#511, reopened):** on main after #520, in recheck 15 row 267 (r8, TalkBack on and off, 6 of 6), when the Undo snackbar left and the first hosted widget (W1) switched back from its compact layout, focus left W1's control and bounced between it and the second widget's search pill several times a second, still going at 45 s. Expected ([Ruling on recheck 15 row 267](https://github.com/Nasawa/reflow-launcher/issues/511#issuecomment-7768775926)): exactly one restore per relayout, and no restore moves focus again once it has settled until the next user input or relayout; focus ends on the control with the same id, else the widget's own view. Acceptance: row 267, no bounce for 45 s, and Tab afterwards starts from W1.

Manual (debug and R8 builds match, #510): run the banner `×` checks with focus on a hosted widget's control and on a card's inner button (`Reload data`, `Open`) on the debug APK, then on the `r8debug` APK. Expected: the same result on both; a pass on one build and a fail on the other is a failure. History: on main `e5bcc01` the debug build failed #510 and the R8 build passed; in recheck 15 (main `477a7d2`) both passed 15 of 15.

Manual (long-running process, #512): on a process (debug or minified r8) that has been running for several hours, dismiss the banner by keyboard with focus on the page label, then bring the banner back. Expected: focus stays on the page label and the banner coming back moves no focus. **Closed (#512, fixed by #524):** in recheck 17 (`f5859ba`) the long r8 run (row 289), on one process running 3 h 35 min, kept the page label 8 of 8 at process ages 3 h 39 min to 4 h 09 min, plus 3 of 3 hourly checks, with no Apps ring and the next Tab to Tools; in recheck 18 (`d769e41`) the short banner rows 303 to 305 passed 15 of 15 (r8, r8 after layout writes that added or removed a widget needing approval, and debug). **History (#512, reopened, no longer lower priority):** in recheck 15 the short cases passed (rows 270 and 271), but in the long r8 run (row 272, about 3.5 h on one process) every banner return moved focus from the page label to `Apps`, 8 of 8; a fresh r8 process kept the label, 3 of 3. The rule holds whatever the process age ([Ruling on recheck 15 row 272](https://github.com/Nasawa/reflow-launcher/issues/512#issuecomment-7768776400)). Acceptance: the long r8 run keeps the page label.

Recorded only (snackbar timing with TalkBack on, not filed): in recheck 17 and recheck 18, after a removal done with a TalkBack action on the minified (r8) build, the Undo snackbar was gone within about 5.4 s when TalkBack focus wasn't on it (recheck 18: up at +2.4 s and gone by +5.4 s, 3 of 3), while keyboard removals with TalkBack on kept it about 10 to 11 s. Recheck 16 had seen it still up after 12 to 13 s. This is filed only if Undo becomes unreachable.

CI (R8 builds, #516): `app/build.gradle.kts` has a `r8debug` build type that starts from `release` (`initWith`), so it has the same code, R8 minification and resource shrinking, but is signed with the committed debug key and needs no release secrets; release signing is unchanged. CI builds it with `assembleR8debug`, checks that it is signed with the debug key and that its R8 mapping renames app classes (so it is minified), and uploads it as the artifact `reflow-launcher-r8-debugsigned-apk`, next to `reflow-launcher-debug-apk`. It installs over a debug build, but needs an uninstall over a release-signed one; use it for device rechecks of minified behaviour. CI also runs `scripts/check_r8_reflection.py` on the `r8debug` mapping (and its tests, `scripts/test_check_r8_reflection.py`). Since #521 the app looks no class or method up by name, so the looked-up-name checks have nothing to check in the app; they still apply to any lookup added later, failing if a looked-up class was removed or a looked-up method was renamed or removed in the class it is looked up on. The check fails if `ComposeFocusAccess` or `ensureTouchMode` is back in the app code, if a file uses a reflective `getDeclaredMethod` on Compose internals, or if code dispatches on method names in a dynamic proxy (`Proxy.newProxyInstance`, #497's pattern). Robolectric unit tests run unminified code, so this check guards against a repeat of the #497 release-only break.

## 21. Cards in release builds (#257, #378)

`#257` put a "Cards arrive in a later version" placeholder in release builds until live cards landed. #378 (RW-13) removed that placeholder and the `CARDS_LIVE` flag, so a release APK no longer needs it: it draws the same live cards and consent UI as debug. The old `CardPlaceholder*Test` files are replaced by `CardsLiveTest` and `CardsLiveStatusTest`.

Automated: `BuildConfig.CARDS_LIVE`, `tile_later_version` and `tile_later_version_a11y` don't exist; a shown card is the consent tile until approved, then the live tile; a skipped card (`requires` too high, or an unknown kind) is still `tile_update` (`Update Reflow Launcher to show this`); the engine polls card data and writes the consent warning in every build; stored approvals are left alone; the home menu offers `Widget permissions` / `Review cards · N` when cards wait.

**Release APK:** a shown card asks for approval (the consent tile) and draws live once allowed, exactly as on debug. No "Cards arrive in a later version" tile, and no `isn't shown in this version of Reflow Launcher` line in `status.json` or the Warnings list. A skipped card still uses `tile_update`.

## 22. Live card renderer (#362 RW-2)

Automated (JVM and Robolectric, pinned clock, fake pictures, nothing on the emulator):
- Pure checks in `card/*Test` (`CardSizingTest`, `CardResolveTest`, `CardChromeTest`, `CardLayersTest`, `CardLinksTest`, `CardContrastTest`): `k`, size classes, role sizes and floors, header and surface rules, layers (default scrim, opacity cap, picture fallback), links (every refused scheme including scheme-relative `//example.com/path`, userinfo, source match, Always-allow, http), contrast, `as of` and stale phrasing. `PureLayerTest` also keeps `card` free of `android` imports.
- `CardTileTest`: both ux.md §8 examples at 76, 102 and 150 dp cells and font scale 1.0, 1.3 and 2.0 (text stays inside the card); every span from 1×1 to 6×3 at font scale 2.0; stale / fresh / `Reloading…` / below-`minSpan` TalkBack text; the rounded-corner hit test; button tap path; picture loading shows the surface; default fallback; overflow drawn only when the layer asks, clipped to the page, under a neighbour, and with no semantics or taps.
- `CardHostTest`: refused links (`intent:`, `javascript:`, `file:`, `content:`, `android-app:`, `data:`, `//example.com/path`, userinfo, empty) open nothing and write `status.json`; a source match opens `Intent(ACTION_VIEW, uri)` with only `CATEGORY_BROWSABLE`; another host asks every time; Always-allow is remembered only when ticked; reload announcement.
- `CardSheetsTest`: long-press sheet title, `as of` caption and `Reload data`; confirm sheet copy, Cancel focus, unticked Always-allow, http note.

Manual (device pass, Grace): the two §8 cards on the second test phone at 320 dp and 411 dp, font scale 2.0, light and dark; a long-press on a picture's overflow ink hits whatever is under it; swipe a page with overflow and watch it move with the page and never cross the title bar, dock or page indicator; TalkBack walks title, summary, tappable nodes and the stale phrase in that order. The emulator screen matrix has no card-specific checks yet (the `cards-large.json` fixture only has L13 size checks).

## 23. Readout QA pass for the v1.2.0 checkpoint (#372, RW-12)

Grace's emulator QA pass on main `5db9598` (debug builds), against the RW-12 matrix in `docs/design/reflow-widgets.md` §12. Results are from Grace's #372 status record. The box has no hardware virtualization, so emulators run in software only. The RW-12 split: Grace runs emulator profiles on debug builds; the signed release APK and hands-on spot checks on a phone and a tablet belong to the maintainer.

**Runs.**
- CI on `5db9598`, all success: CI 50152460796, Dependency submission 50152460878, Emulator smoke 50152460656 (push, API 29, 35 and 36), 50265245862 and 50470105158 (scheduled).
- `assembleDebug` plus 41 targeted JVM/Robolectric test classes: 593 tests, 0 failures, 0 skipped.
- Box emulators: `s29` (API 29) and `s35` (API 35), phone AVDs. API 36 has no system image on the box, so it is covered by CI smoke only.
- Seed layout: one app, an M1 file card (`requires: 6`, `data.file`) and an M2 fetch card (`requires: 7`, `net.fetch` to `https://status.example.com/status.json`).

**Upgrade note.** Untagged debug builds have `versionCode` 1, lower than v1.1.0's 1010099, so `adb install -r` of an untagged build over v1.1.0 fails with `INSTALL_FAILED_VERSION_DOWNGRADE`. Use `adb install -r -d`, or a tagged build. On API 35 the first `-r -d` install failed with `INSTALL_FAILED_VERIFICATION_FAILURE` (a Play Protect timeout on the software emulator); the rerun turned the verifier off.

**UI dump note.** On the box emulators, dismiss the API 29 "System UI isn't responding" dialog and unlock the API 35 lock screen ("Unlock for all features and data") before taking a `uiautomator` dump. In this pass every dump was covered by one of them, so no launcher UI was observed.

**§7 battery and background wakeups.** The source manifest declares only `VIBRATE`, `INTERNET` and `ACCESS_NETWORK_STATE`; the merged debug manifest adds only the AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. There is no `<service>`, and no WorkManager, JobScheduler or AlarmManager scheduling (AlarmManager is only read for the next alarm clock in `AmbientSources`; broadcast receivers are dynamic and registered while home is started). `RefreshGates` starts and stops with home. After the runs, `dumpsys alarm` and `dumpsys jobscheduler` showed 0 matches for the app on both API 29 and API 35.

**Matrix rows by verification surface.**

| RW-12 matrix row | JVM/Robolectric | Box emulator | CI smoke | Device |
|---|---|---|---|---|
| Reboot | – | Not a reboot: 2 force-stop cold starts each on API 29 and API 35, seed `launcher.json` intact | – | Not run |
| Update over a FEATURE_LEVEL 5 APK (v1.1.0 debug, `versionCode` 1010099) | `CardsLiveTest`, `CardsLiveStatusTest` | In-place upgrade to `5db9598` (debug, `versionCode` 1, `install -r -d`) succeeded on API 29 and API 35, data kept ("Retain data"); the skip tile itself not observed | – | Not run |
| File mode (M1) | `CardReadoutTest`, `CardTileTest`, `CardTest` | Seeded; not observed on screen | – | Not run |
| Fetch mode (M2) | `CardFetchTest`, `FetchClientTest`, `SourceFetcherTest`, `SourcePlanTest`, `RefreshSchedulerTest`, `RefreshEndToEndTest`, `CardFetchRenderTest`, `RememberCardHostFetchTest`, `ConsentRw10Test` | Seeded; not observed on screen | – | Not run |
| Offline | Fetch and refresh tests with failing servers | API 29: started offline, process alive. API 35: start ok, but no process id returned (inconclusive). Fallback display not observed | – | Not run |
| Rotated screen | `HomeConsentLandscape498Test` (landscape consent tiles) | Landscape dump had no launcher nodes (covered) | – | Not run |
| Folded screen | `FoldHalfTest`, `FoldSplitTest` | Not run | – | Not run |
| Token removed (`warn_secret_missing`, last-good stale, no further fetches) | `SecretStoreTest`, `SecretActionsTest`, `FetchWarningsCopyTest` | Not exercised | – | Not run |
| TalkBack | `CardTalkBackTest` and card focus tests | Not run | – | Not run in #372 |
| §7 battery budget, no background wakeups | `RefreshGatesTest`, `RefreshSchedulerTest`, `CodeScanTest` | Static audit and `dumpsys` checks above: pass | – | Not run |
| Crashes | – | 0 app crashes on `5db9598` on API 29 and API 35 | Pass on API 29, 35 and 36 | – |

**Known gaps from this pass** (listed in `docs/release-notes/v1.2.0.md`): the signed release APK, real-device TalkBack, fold and tablet, API 36 on the box, a real reboot, and on-screen readout rendering, skip tile, offline fallback and rotation on the box emulators.

## 24. Self-signed HTTPS certificate trust (#371, RW-11): M1–M4 built, M5 device pass pending

Design: [design/tofu-https.md](design/tofu-https.md) §9; UX: [ux.md](ux.md) §17.13 (#371 subsection). M1–M4 are built and merged on `main` `72d3c4f` (#541–#544). The automated checks below are covered by JVM and Compose tests in those PRs. The manual rows (M5: emulator and a phone against a self-signed LAN server) are still pending the device pass.

Automated (JVM, `TestNet.kt` / `TestTls`, not MockWebServer):
- A certificate the system trusts is accepted, with or without a pin for that origin, and the hostname is still checked.
- A self-signed certificate with no pin gives `NeedsPin`; with a different pin, `CertChanged`; with the same leaf pinned, it is accepted, even when the certificate's name doesn't match the host. In the waiting cases the server receives no request bytes.
- An expired or not-yet-valid self-signed certificate is an ordinary TLS failure, and no pin is offered.
- A pin applies only to its own canonical origin (scheme, host and port), including on each redirect hop.
- A corrupt or non-canonical `cert-pins.json` entry is ignored and never trusted.
- `NeedsPin` and `CertChanged` make the source wait without backoff, and trusting or forgetting the certificate unblocks it.
- Compose: sheet copy, `Don't trust` has initial focus, one sheet at a time in order, detail-page rows and buttons, the `Forget certificate` dialog, fingerprint wrapping at font scale 2.0, and TalkBack reading the fingerprint in pairs.

Manual (emulator and a phone against a self-signed LAN server, for example `https://ha.lan:8123`):
- Approving a widget whose server is self-signed opens the `Trust this certificate?` sheet after `Allow`. `Don't trust` leaves fetching from that origin paused; `Trust certificate…` on the detail page reopens it; `Trust certificate` makes the card update.
- Since #556, the `Trust this certificate?` sheet after `Allow` opens only while home stays started and within 60 s of `Allow` (monotonic clock; exactly 60 s still counts). Leaving the app, or a recreate on rotate, fold or multi-window resize, ends that expectation, and so does more than 60 s. Afterwards a later refresh opens no sheet; `Trust certificate…` on the detail page still does.
- Replacing the server certificate shows `Certificate changed` behaviour: stale data, `Paused: certificate changed`, and only `Trust new certificate` resumes fetching.
- `Forget certificate` asks first, then fetching pauses until the certificate is trusted again. `Forget approval` keeps the pin.
- After a backup or device transfer, pins are not carried over.

**Recheck 21:** the device recheck ran on `main` `ebad89a`: 36 pass, 11 partial, 1 fail. Its findings were fixed in #549–#554 (default focus on the certificate sheets and the `Forget certificate` dialog, focus after `Allow`, stack card size, the dropped-rows note, stack keyboard and TalkBack, and polish). A device re-check of those fixes is pending.

## 25. Widget stacks (#474) — shipped (S1–S5, #536–#540); device QA pending

**Shipped: S1–S5 are built and merged on `main` `72d3c4f` (#536–#540).** The JVM, Robolectric and Compose checks landed with those PRs. The hardware and device QA rows (phone, TalkBack, keyboard focus, RTL, edit mode) are still pending device verification.
Design: [design/widget-stacks.md](design/widget-stacks.md) §9–§10. UX: [ux.md](ux.md) §18. Debug and minified (r8) builds must agree.

**Recheck 21:** the device recheck ran on `main` `ebad89a`: 36 pass, 11 partial, 1 fail. Its findings were fixed in #549–#554 (default focus on the certificate sheets and the `Forget certificate` dialog, focus after `Allow`, stack card size, the dropped-rows note, stack keyboard and TalkBack, and polish). A device re-check of those fixes is pending.

**Recheck 22:** the recheck 22 code is complete (#558–#564, #566 and #567): focus after `Allow`, certificate waits after `Forget approval`, stack pill and TalkBack focus, held keys on certificate prompts, the stack position readout (one spoken position per event), dropped-rows counts and the temporary squeeze, and keyboard focus restore after rotation. Recheck 23 ran on `e063a5c`; its fixes are in #569, and a device re-check is pending. #569's arrow-key fix for stacked hosted members was reverted before merge, so that gap is still open (widget-stacks.md §7.4).

| ID | Step | Check | Expected |
|---|---|---|---|
| WS-1 | S1 | Load a valid mixed stack (`appWidget` + `card`) | Shown; cells reserved; no warnings |
| WS-2 | S1 | Empty `members`; 9 members; nested stack; app member; placement key on a member | Each rejected with its design §2.2 sentence |
| WS-3 | S1 | Duplicate id between a member and a top-level element | Duplicate-id error |
| WS-4 | S1 | 30 top-level elements + a stack of 3 members | Over 32: rejected |
| WS-5 | S1 | Stack at a launcher level below its own (lower level in a test) | Skipped with the usual warning, kept verbatim on write, cells free of apps |
| WS-6 | S1 | 1-member stack | Valid, shown, no dots |
| WS-7 | S2 | Bind a member widget, reload, reorder members, restart | Binding kept; no `Tap to set up` |
| WS-8 | S2 | Approve a member card, reload, move the stack | Approval kept |
| WS-9 | S2 | Remove the stack, then Undo within 10 s | Members' bindings and approvals back |
| WS-10 | S2 | Remove one member, then Undo | Member back in its place with its binding or approval |
| WS-11 | S2 | `status.json` | Member ids in `appWidgets` / `consent`; `widgetStacks` lists members and the active one |
| WS-12 | S3 | Switch member, recreate the activity (rotate), reload | Same member shown, by id |
| WS-13 | S3 | Agent removes the shown member | First member shown |
| WS-14 | S3 | Member outside its provider's min/max | §16.5 cue when active; warning path `elements[i].members[j]` |
| WS-15 | S3 | Placeholder member (needs setup or consent) | Normal placeholder inside the stack; not auto-skipped |
| WS-16 | S4 | Tap the pill repeatedly | Next member each tap, wraps; 150 ms crossfade; instant with reduced motion |
| WS-17 | S4 | Pill size and placement at `h == 1` and `h >= 2`, font scale 2.0 | ux.md §18.1 sizes; inside the cells; readable over light and dark |
| WS-18 | S4 | TalkBack on the stack | `%1$s, widget stack, %2$d of %3$d`, spoken by the active member only (the container and the pill are not TalkBack stops); `Next widget`, `Previous widget` before `Move to…`; after a switch, TalkBack focus on the incoming member, whose focus speech is the announcement, or one announcement with the same string if it can't take focus, never both (#567) |
| WS-19 | S4 | TalkBack swipe through the page | Hidden members never visited |
| WS-20 | S4 | Keyboard Tab through the page | Hidden members never focused; Left/Right on the container switches and keeps focus on the stack |
| WS-21 | S4 | Left/Right inside a bound widget's controls | Widget handles it; the sheet fallback switches |
| WS-22 | S4 | Switch member with focus on the stack, on an inner control, and with TalkBack focus, next to another widget | Focus stays on the stack or the new active member; never on a neighbour or the page label; no bounce (ReflowFocus trace) |
| WS-23 | S4 | Long-press sheet | ux.md §18.5 header, subtitle and order; `Remove "…" from stack` absent at 1 member |
| WS-24 | S5 | Move, resize and remove the stack in edit mode and from the sheet | Whole stack moves, resizes or leaves; 10 s Undo on remove |
| WS-25 | S5 | Remove members until one is left | Stays a stack, dots hidden |
| WS-26 | S5 | Edit mode look | Pill visible; frame and handles around the whole stack; no inline `×` |
| WS-27 | S5 | RTL layout | Left/Right reversed |

## Open questions (v3)

All v3 questions are resolved in A§18.6 (Q-v3-1, -2, -3, -4, -6, -9); the rulings are folded into SK-8, DR-6, LB-2, OU-2, CM-6/CM-22–26 and §13. Remaining unknown: the Secure Folder detection heuristic (SF-A51, pending manual run).
