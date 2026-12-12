# Pre-release screen matrix (emulator, free tooling)

Owner: Grace (QA). Status: **approved by Christopher** (#177, merged at c330340 / dev7). #185 (ux.md §1.5) and #186 merged; L1–L13 (test-plan §20) land in the matrix for dev8. Extends test-plan §15.2 (emulator matrix) and §18
(automation). It doesn't replace the device passes in test-plan §15.1/§17. Spec references: `ux.md §x` is
docs/ux.md and `A§x` is ARCHITECTURE.md. When this plan and a spec disagree, the spec wins, so fix this file.

**Why.** The app is going public. So far every layout check has run at second-test-phone widths (320 dp at max display
size, 411 dp default) on one API 29 emulator (evidence/pr167, dev6-a51). This matrix covers small, typical and large
phones, 7" and 10" tablets in both orientations, and an unfolded foldable. It also covers font scales 1.0/1.3/2.0 and
dark/light, using only free emulator images and adb.

**How.** There are three system images: API 29 `default` x86 (the minSdk floor), API 35 and API 36 `google_apis`
x86_64, the same images as test-plan §15.2. Inside each image, a point is set with adb:
`wm size` / `wm density` (screen), `settings put system font_scale`, `cmd uimode night yes|no` (theme), and
`settings put system user_rotation 1` with `accelerometer_rotation 0` (landscape). Each image boots once per shard,
and each point costs about 2–3 minutes, not a full AVD boot.

## 1. Matrix

`scripts/screen-matrix/points.tsv` is the source of truth. Each row is one *point* (a geometry plus a variant).

**Variants** (pairwise, not full factorial):

| Variant | Font scale | Theme | Fixture |
|---|---|---|---|
| v1 | 1.0 | light | `launcher.json` |
| v2 | 1.3 | dark | `launcher.json` |
| v3 | 2.0 (ux.md §12 maximum) | light | `launcher.json` |
| c1 | 1.0 | light | `launcher-chip.json` (adds a card that needs approval, so the §17.4 chip shows) |

**Geometries:**

| Geometry | px @ dpi | dp | Kind | Variants | Shard (image) |
|---|---|---|---|---|---|
| s320-ldpi | 240x427 @ 120 | 320×569 | simulated | v1 v2 v3 | small-a (API 29) |
| s320-mdpi | 320x640 @ 160 | 320×640 | simulated (the image's native size) | v1 v2 | small-a |
| s360-mdpi | 360x640 @ 160 | 360×640 | simulated | v1 (small-a), v2 (small-b) | small-a/b |
| s320-a51 | 640x1422 @ 320 | 320×711 | **device-shaped**: a second test phone at max display size (1080x2400 @ 540 → 320×711 dp, dev6-a51/widths) | v1 v2 v3 c1 | small-b (API 29) |
| s360-ldpi | 270x480 @ 120 | 360×640 | simulated | v1 | small-b |
| p360-xxhdpi | 1080x1920 @ 480 | 360×640 | simulated | v1 | phones (API 35) |
| p411-a51 | 1080x2400 @ 420 | 411×914 | **device-shaped**: a second test phone at default density, exact pixels and density | v1 v2 v3 c1; v1 again on API 36 | phones (API 35), fold (API 36) |
| l448 | 1344x2992 @ 480 | 448×997 | simulated large phone | v1 v2 | phones |
| t7-port / t7-land | 1200x1920 @ 320 | 600×960 / 960×600 | simulated 7" tablet | v1 v2 each | tablets (API 35) |
| t10-port / t10-land | 1600x2560 @ 320 | 800×1280 / 1280×800 | simulated 10" tablet | v1 v2 each | tablets |
| fold-open | 2208x1840 @ 420 | 841×701 | simulated unfolded inner screen | v1 v2 v3 | fold (API 36) |

In total there are 31 points across 5 shards (small-a 6, small-b 6, phones 7, tablets 8, fold 4).

- *Device-shaped* means the dp size and density bucket match a real device we own. It still runs AOSP fonts and
  system UI, not One UI, so it doesn't replace the second-test-phone / One UI pass. In dev6-a51 the One UI font measured wider than the emulator's.
- *Simulated* means a plausible class size with no claim about any specific model. The generic 7" and 10" profiles stay
  (Christopher's decision) and remain the tablet gate.
- *Optional real-device spot check:* a 10-inch tablet (Android 15). Run the
  local script on it when a build is ready for a tablet look (§5 "Local run on your own machine"). It is not a matrix
  point or a gate, and the layout isn't designed around it ("we shouldn't conform to my personal hardware too much",
  Christopher, Q1). Its results are notes for the §1.1 review; a failure there is triaged like any manual finding.
- No point is a real foldable posture: `wm size` can't do hinge, fold state or multi-display. A foldable device image
  is a later add-on.

**Fixtures** (`scripts/screen-matrix/`, AOSP packages only, so they work on every image; `scripts/validate.py` passes):
- `launcher.json`: two pages, `Home` and `Second`.
  - Tiles: `QA Settings`, one 40-character label (ellipsis), one wide label (`Wide WWWW`), and one package that isn't
    installed (`org.example.notinstalled`, tests the missing-app tile).
  - A Settings dock slot.
  - The second-test-phone title bar from dev6-recheck: `{date:EEE d MMM yyyy}` / `{page}` / `{time:HH:mm}`, size `large`, with a backdrop.
- `launcher-chip.json`: the same, plus a card with `requires: 4` that needs approval (from pr172 `c172-launcher.json`).
- `settings.xml`: app-only mode, home prompt already shown, drawer keyboard off.

Fixtures live outside `test-fixtures/` on purpose, because CI diffs that tree against gen_fixtures.py.

## 2. Flows per point

`scripts/screen-matrix.sh` runs these on every point. Before the flows, it runs `pm clear`, sets the launcher as home,
and seeds the fixture with `run-as` (debug APK). Prefs and `launcher.json` are copied **before** `set-home-activity`, then the driver force-stops again and re-copies (avoids a race where set-home auto-launches into empty prefs → FirstRun). Home is verified before F/G; failures are X3 (harness), not product.

| ID | Flow | Pass | Spec |
|---|---|---|---|
| F1 | Cold start: `am start -W`, then RELOAD | No `FATAL EXCEPTION` or `ANR in com.anigeek.reflowlauncher` in logcat, and no "Reflow Launcher isn't responding" dialog. System UI ANR dialogs (common on software-only emulators) are recorded and dismissed, not failed | test-plan §15.2, A§11 |
| F2 | Seeded layout + RELOAD broadcast | Home shows the seeded title bar (`Home, Pages`) and the dock | ux.md §5 (Reload) |
| F3 | Long-press a home item (800 ms) | Item sheet with `App info` and the real package, and the launcher still on top (nothing launched) | ux.md §1.1 gestures; test-plan §19 LP-2 |
| F4 | Long-press empty grid space | Home menu with `Edit layout`, `Reload layout`, `Settings`, and not the item sheet | ux.md §1.1; test-plan §19 LP-6 |
| F5 | Swipe up from the grid (70 % → 25 % of the real screen height) | Drawer with `Search apps`. If only the `Apps` button opens it, the swipe failed | ux.md §1.4, §2 |
| F5b | Long-press the first app in the drawer (`Calendar`/`Camera`/`Clock`/`Contacts`, else `Settings`) | `Add to home`, `Hide`, `App info` | ux.md §2; test-plan §19 LP-7 |
| F6 | Tap the `{page}` slot, then `Second, page 2 of 2` | Pages list, then page 2 (`Second, Pages`) | ux.md §1.3, §15 #78 |
| F7 | ⋮ → `Config folder` → `Layout loaded · N warnings` | Warnings list reachable (app-only mode has no status.json, A§18.5) | ux.md §15 "Interim (#129)" |

## 3. Checks and pass criteria

`scripts/screen_matrix_check.py check <dir>` decides every check from the dumps alone, with no adb, so it can be
re-run on old evidence. Measurements are in dp (px ÷ density/160). A check that can't run because a dump is missing
is `SKIP`. On a real run, a SKIP of a blocking check makes the point `INCOMPLETE`, which also fails.

**Harness** (every point):

| ID | Check | Pass |
|---|---|---|
| X0 | Requested display size applied | The `wm size` override in `run.txt` equals the point's `size_px`. Android clamps an override to a multiple of the AVD panel, so CI sets a panel per shard (§5). A FAIL means the point ran at another size, so its other results describe that size, not the point |
| X1 | Requested night mode applied | advisory. `cmd uimode night` reads back the variant's theme, and `meta.txt` records `night_via`. The API 29 image locks night mode (`mNightModeLocked=true`, pr182), so `cmd uimode night yes` and `settings put secure ui_night_mode` are both ignored there (runs 1–3, as in #150). The driver tries, in order: `cmd`, the secure setting, `cmd` after `adb root` (a locked mode still accepts a caller with `MODIFY_DAY_NIGHT_MODE`), then the Settings › Display › Dark theme switch (what pr182 did by hand). `via none` means nothing stuck; TH1 is judged against the theme that really applied, and dark is still covered by the eight API 35/36 v2 points. Stays advisory: it describes the harness, not the app |
| X2 | Gestures registered first time | advisory. Lists the flows the driver had to repeat (`retries.txt`, §5): F3/F4 when the menu didn't open, F5 when the swipe didn't open the drawer, F5b when the app menu didn't open. A retried flow is still judged on its second dump, so a flake shows here instead of failing the point; a flow that fails twice fails its own check |
| X3 | Seeded home showing before F/G checks | advisory (harness). After each seed the driver verifies `Home, Pages` + a dock slot on `home1`, and retries clear+reseed (prefs copied *before* `set-home-activity`) up to 3 times. A first-run "Choose your config folder" screen means the seed did not stick — recorded as X3 FAIL, not as product F2/F4/F5/G*. `seed-failed.txt` + `partial=yes` skip F3–F7 so those checks stay SKIP advisory |

**Title bar** (both pages; ux.md §15 "Overflow ladder (narrow phones, #149)"):

| ID | Check | Pass |
|---|---|---|
| T1 | Ladder order | The visible step is inferred from the dump. `{page}` with text means step 0. `{page}` showing only ▾ means step 1. A visible date that differs from its spoken date means steps 2–3. A date ending in `…` means step 4. Fail when the date is shortened or cut while `{page}` still shows text (step 2 before step 1). Steps 2 and 3 can't be told apart from a dump (step 3 changes only the size); the unit tests cover step 3 |
| T2 | Clock never truncates | The clock text matches `H:mm`/`HH:mm` and equals its spoken text |
| T3 | Warning exactly once | `warn_titlebar_fit` appears in the Warnings list exactly once when any page is at step ≥ 2, and is absent at step 0/1 (§15 "Step 1 alone writes no warning", the paragraph after the ladder). The step the warning names is recorded |
| T4 | `{page}` touch bounds | The touch area is the smallest clickable node around the slot. At step ≥ 1: 48×48 dp, or ≥ 32 dp only beside a tappable neighbour (§15 ladder step 1). At step 0: ≥ 32 dp wide (#152, §15 centre-slot rule) and 48 dp tall. It never intersects another clickable node |
| T5 | ≥ 8 dp gap between visible slots (0.5 dp px-rounding slack) | advisory |
| T6 | Step 0 at ≥ 411 dp, font 1.0 (phones) | advisory. This is our expectation from pr167 r4, not a spec rule (§7) |
| A1 | No duplicate title-bar strings in the a11y tree | advisory. Catches unplaced ladder candidates leaking to TalkBack |

**Grid** (both pages; ux.md §1.1 Cell, §12):

| ID | Check | Pass |
|---|---|---|
| G1 | Labels whole or hidden, never cut | Every visible grid label is ≥ 12 sp × font scale × 0.85 tall. The 0.85 allows for tight font metrics; a normal label is 16 dp at 1.0. A hidden label passes ("labels are hidden first … the layout is never clipped", §1.1; hidden allowed at ≥ 150 %, §12) |
| G2 | No overlaps | No two grid labels intersect, and no two tiles partially overlap |
| G3 | Targets and bounds | Tiles and dock slots are ≥ 48 dp (§12 Touch targets), fully on screen, and no label is under the title bar (§15 "never overlaps icons") |
| G5a | Count chip (c1 only) | The first load shows the B9 banner, so the driver taps its `×` (ux.md §17.4: "`×` collapses it into the count chip") and dumps `home-chip`. The chip is present there with a ≥ 48×48 dp hit area (§17.4, §12) |
| G5b | Collapsed chip in the notice row (c1, `home-chip`) | Blocking since #178 (the #175 implementation). ux.md §6.1 Notice row: the chips never float over the grid, and no grid tile or label intersects the chip. **With a §15 title bar** (every matrix fixture has one): the notice row is its own 48 dp row above the bar (#183), so the chip's bottom is at or above the bar's top. **With no title bar:** the chip shares the row with the §1.3 page label (`…, page N of M`) when one shows; with no page label it only has to stay off the grid. Dry-run on pr178's `nobar320-chip`/`bar320-chip` dumps (both pass) and a shifted copy (fails) |
| G5c | Labels whole or hidden with the banner/chip showing (c1) | Blocking since #178. ux.md §12 Font scaling: grid labels are whole or hidden, never cut (run 1 had 4.5 dp labels at s320-a51-c1) |
| D1 | Drawer opens full height | Blocking since #181 (fixed #179). ux.md §2.1: the `Search apps` field's top is ≤ **max(25 % of window height, 96 dp from the window top)**. Intent is a full-height drawer with search at the top, not a half sheet. The 96 dp floor is status inset + sheet drag-handle chrome (~88 dp measured on phone-land / the #201 800×312 short pane) plus ~8 dp slack — so the same absolute spot that passes at 24 % on 800×360 (88 dp) still passes at 28 % on 800×312. Half-sheet regressions (runs 1–3: 55–61 %) still fail |
| D3 | Drawer labels not clipped | advisory (§2.1, §12: the drawer always shows labels). Rows cut by the real screen bottom (the list scrolls) don't count |
| D4 | Drawer label contrast ≥ 3:1 | Blocking. For each drawer label above the screen bottom, the background is the most common colour on the label's bounds' edge in `drawer.png`, the text colour is the inside pixel furthest from it, and the ratio is the WCAG 2.x contrast ratio, (L1 + 0.05) / (L2 + 0.05). As data: WCAG's large-text minimum is 3:1 and its normal-text AA level is 4.5:1. The bar is 3:1 because a screenshot of 12 sp anti-aliased text can read lower than the real colours; ux.md §12 Contrast sets 4.5:1 for app UI text, which is D4a. Added after pr182, where light-mode labels were white on `#FEF7FF` (1.05:1) and D3 passed. Needs Pillow |
| D4a | Drawer label contrast ≥ 4.5:1 | advisory. Same measurement as D4, ux.md §12 Contrast's target for app UI text; reports how many labels are under it |
| G6 | Grid label contrast on the wallpaper (both pages) | advisory. The same measurement on the home-grid labels in `home1.png`/`home2.png`, ≥ 3:1. The background is the wallpaper behind the label, so the result depends on the AVD's wallpaper: the default one is light blue/pink at the top, and white labels with the 1 dp shadow (ux.md §1.1 Cell, §12 Contrast) read ~1.4–2.9:1 there in run 2's dumps. ux.md §12 sets no ratio for labels on wallpaper without `Label backdrop`, so this is data for a human look, not a bug by itself |
| TH1 | Theme | advisory. The drawer surface pixel is within 16/255 of `#141218` (dark) or `#FEF7FF` (light), per ux.md §12.1 Palettes. Needs Pillow |
| P1 | `TotalTime` recorded | advisory. Emulator timing is not PF-2, which is device-only (test-plan §15.3) |

Page-2 variants (`T1p2`, `G1p2`, `G5cp2`, …) have the same severity as their check. Every point directory also keeps `home1/home-chip/home2/lp-item/lp-empty/drawer/drawer-lp/pages/config-folder/warnings` `.xml` and
`.png`, plus `start.txt`, `crash.txt`, `anr.txt`, `retries.txt` (when a gesture was retried), `focus.txt`, `meta.txt`, `result.json` and `result.md`. The
summary is `summary.md`, which CI also posts to the job summary.

## 4. dev7 / dev8 gate

A point is **blocking** when a FAIL there fails the run. **Advisory** results are listed in the summary and need a
human look. **Pending** results are reported, never block, and switch to blocking when the cited implementation lands
(none are pending now: G5b/G5c block since #178, D1 since #181). The policy is coded in `severity()` in
`screen_matrix_check.py`, keyed on `gate=dev7|dev8` in each point's `meta.txt`.

**Severity switch.** Set by `--matrix-gate LEVEL` or `MATRIX_GATE` (default `dev7`). The workflow accepts a `gate`
input on `workflow_dispatch`; a tag whose name contains `dev8` (e.g. `v0.0.1-dev8`) forces `dev8`. Under `dev7`,
L1–L13 and G1–G3 on tablet/landscape/fold stay advisory so main does not go red before Sprite's ux.md §1.5 work
lands. Under `dev8` they block. F1 (crashes/ANRs) always blocks.

**Blocks dev7 (and dev8):**
1. The build and the install on all three images, and X0 (the point really ran at its size) wherever the point blocks.
2. F1 (no launcher crash or ANR) at **every** point, including tablets, the fold and font 2.0.
3. F2–F7 at every point at font 1.0 and 1.3, tablets and fold included.
4. T1–T4 (ladder order, clock, warning exactly once, touch bounds) at every point at font 1.0 and 1.3.
5. G1–G3 and G5a on **phone** points (≤ 448 dp wide, portrait) at font 1.0 and 1.3.
6. G5b, G5c, D1, D4 wherever they apply (same as dev7).

**Blocks dev8 only** (advisory under dev7):
- L1–L5 and L7 on large-tier points (tablets, fold; see §4.1); L5 also on phone-landscape points. L5 is gated
  exactly like the other L checks (advisory under dev7, blocking under dev8, advisory at font 2.0). L6/L8/L10/L12/L13 automated per #197; L9 needs Sprite (WindowInfoTracker); L11 deferred to dev9.
- G1–G3 on tablets, landscape and the fold (Q2 resolved by #185 / ux.md §1.5).
- **R1** (grid column order follows the layout direction: RTL mirrors, LTR doesn't; #187 / #210) at every point
  that seeds `launcher.json`, phones included. It's gated exactly like L*: advisory under dev7, blocking under
  dev8, and advisory at font 2.0. See §4.2.
- **Edge drag-and-drop.** Every debug prerelease (dev8 onward) needs a scripted CI pass
  (`probes=edge`, which runs in the dnd shard only, see §5; software rendering is fine there). The hands-on pass on a stable host (a hardware-accelerated
  emulator or a real device) is **optional for debug prereleases and blocking for v1.0** (Christopher's decision, 2026-11-02).
  The hands-on pass covers what CI can't: drag feel, touch slop, long-press timing, the dragged tile and its spring-back near
  edges, a real hinge, and OEM edge-gesture zones. Software rendering hits SystemUI ANRs that limited the #194 review,
  which is why it needs a stable host. Short checklist, not a matrix shard:

  | Size | Orientations |
  |---|---|
  | 411 dp phone | port + land |
  | t7 (7") | port + land |
  | t10 (10") | port + land |
  | Fold open | flat |

  For each: long-press a home item and drop on **every grid edge and corner**, then into each **side gutter**. Pass = drop snaps to a real cell on edges/corners; a gutter drop is **refused** (item returns); **no crash**. One pass per size/orientation is enough — no font/night variants.

**Advisory everywhere:**
- Everything at font 2.0 except F1 (crashes always block). ux.md §12 allows hidden labels at ≥ 150 % and Q-S5
  (fitting cells at 200 %) is open.
- T5, T6, A1, D3, D4a, G6, TH1, X1, X2, X3 and P1.

**Minimum on-box gate** (when CI isn't available, see §5): `--gate` runs `s320-a51-v1`, `s320-a51-v2`, `s320-mdpi-v1`,
`p411-a51-v1`, `p411-a51-v2` and `t7-land-v1`.

**dev7 gates on T1–T4** (Christopher's decision). ux.md §15 is headed "later, not v1-gating": that is about v1.0
scope (the config-driven title bar isn't required for v1.0), while dev7's headline is the #149 overflow-ladder fix,
so dev7 can't be tagged with the ladder broken.

### 4.1 L1–L13 (ux.md §1.5 / test-plan §20 / #197)

Source of truth is **#197** (`docs/l-check-rulings`) updating docs/test-plan.md §20 and docs/ux.md §1.5. Severity
follows the dev7/dev8 switch above. L14/L15 stay out of this pass (L15 ≈ G1 on `s360-mdpi-v2` after 56 dp icons).
**L5 end edge.** On landscape / rail points the rail must sit on the **end edge**: flush with the right
window edge in LTR, the left edge in RTL. Concretely, on the `rail_panel` View's raw bounds (not the clamped
`rail_geom` ones), with tol = max(2 px, 1 dp):

- **side**: rail centre on the end-edge half of the window; a rail on the start edge FAILs;
- **hug**: the outer edge is within tol of the safeDrawing edge (`W − safeR` in LTR, `safeL` in RTL), or of the
  raw window edge when that side has an inset (rail painted edge-to-edge), and every rail slot and the Apps/Done
  head stay inside safeDrawing;
- **page column on the other side**: every grid tile ends at or before the rail's inner edge (LTR) / starts at or
  after it (RTL).

Layout direction comes from the point's config or the dump, **never from where the rail is**: dumped
`layout_dir` (1/rtl, 0/ltr) first, then `force_rtl=1`, then an RTL locale (`ar`/`he`/`iw`/`fa`/`ur`, `*-XB`) or an
`rtl` shape, else LTR. If X4 says the RTL request wasn't applied, L5 SKIPs (harness fault, not a product score).
Points with no placement rule (bound-599/600/839/840) score the end-edge part only when a rail is drawn
(bound-840) and omit L5 otherwise. The L5 detail line records the measured side, x range, outer-edge gap, safe
inset and tolerance. Unit tests: `L5EndEdge` in `scripts/test_screen_matrix_dnd.py` (the four LTR/RTL ×
left/right cases, dev7/dev8 severity, a fabricated 40 px gap and real run-40581041514 captures under a swapped
direction and mirrored).

### 4.2 R1: RTL grid order (#187 / #210 / #211)

| ID | Spec | Probe | Pass | Severity | Points | Status |
|---|---|---|---|---|---|---|
| R1 | ux.md §1.5 RTL; #187 | `home1.xml` row-0 fixture tiles (`launcher.json`: QA Settings x=0 … Wide WWWW x=3), sorted by physical x | LTR: x=0 leftmost; RTL (`ar-*` locale or `rtl` shape, X4 confirms it applied): x=0 **rightmost**. Needs ≥ 2 row-0 tiles found, else SKIP | advisory→block at dev8 (same as L*; advisory at font 2.0) | every `launcher.json` point; `rtl-*` points are the real test | **auto** |

L2/L3 map physical columns to logical ones under RTL, so a correctly mirrored grid passes them (#211).

| ID | Source | Measured | Threshold / pass | Severity | Points | Auto? |
|---|---|---|---|---|---|---|
| L1 | §20 L1 | `sha256` before/after one reverse-rotate | hashes equal | advisory→block at dev8 | large tier | **auto** (full ×4 / fold↔unfold manual) |
| L2 | §20 L2 | `floor((centre − blockLeft) / pitchW)` vs fixture `(x,y)` | every matched tile on its cell | advisory→block at dev8 | large (home1) | **auto** |
| L3 | §20 L3 (#197) | pitchW and pitchH; cell W×H **in px**; tile-block left/right edges vs the **pager slot** | Pitch fills the page (#466, ux.md §1.5 Q-L2): `pitchW` = page-column width ÷ columns and `pitchH` = page height ÷ rows, so the block is the whole page column and abs(L−R) ≤ **1 px** inside the safe area. No 144 dp cap and no 1.25 : 1 / 1.5 : 1 aspect cap (withdrawn). Since #477, `scripts/screen_matrix_check.py` checks the full-page pitch: `pitchW` and `pitchH` against the pager slot ÷ columns / rows (±1 px), and the block's left and right edges against the slot's left and right edges (±1 px). There is no vertical-edge check (tile semantics bounds sit a few px inside their cell). | advisory→block at dev8 | Medium/Expanded | **auto** |
| L4 | §20 L4 (#197) | pitchH on t7/t10-land @ font 1.0; label heights | **Step-1 floor ≥ 84 dp** once rail (L5) present; else ladder ≥76 / ≥60 and report **depends on L5** (no plain fail for ≥84). Labels whole or absent always | advisory→block at dev8 | large | **auto** |
| L5 | §20 L5; ux.md §1.5 Q-L3/Q-L4; #187 | `dock_is_rail`, `rail_panel` raw bounds, `layout_rtl_of`, `rail_end_edge` | rail on t7/t10-land + phone-land, on the **end edge** (right in LTR, left in RTL), hugging safeDrawing, page column on the other side; width ≥ 80 dp, head with the rail; bottom on port / fold-open | advisory→block at dev8 (advisory at font 2.0) | large + phone-land (+ bound-840 end edge) | **auto** |
| L6 | §20 L6 (#197) | fixture `dock7.json` | 7 slots ≥ 48 dp, file order; rail-geometry half **advisory** until rail (`L6r`) | advisory→block at dev8 (L6r always advisory) | dock7-t7-land/port, dock7-phone-land | **auto** |
| L7 | §20 L7 | `home2-rot.xml` still page 2 | page id preserved | advisory→block at dev8 | large with home2 | **auto** |
| L8 | §20 L8 (#197) | cancel mid-drag | cancelled, nothing written, old cell | unit + androidTest | JVM + instrumented | **auto** (unit in CI; rotate smoke in androidTest) |
| L9 | §20 L9 (#197) | `WindowLayoutInfoPublisherRule` | no cell/card/dock ∩ hinge; book/tabletop/flat | unit (CI `testDebugUnitTest`) | JVM (Robolectric, `FoldHalfTest`) | **auto** (book/tabletop/flat/none, LTR+RTL; real fold posture stays manual) |
| L10 | §20 L10 (#197) | `Edits.freeCell` / `AddToHome` / `MoveToCell` | same answers for the same file (grid only) | unit (CI `testDebugUnitTest`) | JVM | **auto** |
| L11 | §20 L11 | margin long-press / swipe / drop / column taps | per §20 | — | — | **deferred to dev9** |
| L12 | §20 L12 (#197) | new rows | 599/600, 839/840 dp; phone-land 800×360; RTL t7-land | via L3/L5 on those points | bound-*, phone-land-v1, rtl-t7-land-v1 | **auto** |
| TR1 | §12 / #197 / #201 tap routing | short-pane tile hit vs title / next row / chrome below | T4 ≥48; centre→item; overlap band (48−pitchH) winner; last-row ext hit ≠ dots/dock/gesture; record visual sizes vs G3 | scripts/screen_matrix_tap_routing.py via screen-matrix.sh | split-phone-v1 | **auto** |
| L12+#201 | §1.5 / #201 coverage | new rows | RTL phone-land; font 2.0 t7-land + phone-land; long-label (de) t7-land; cutout phone-land; dock7 scroll (L6s) | L5 side/width, G7 chrome centre, A2 rail structure, L6s | rtl-phone-land-v1, t7-land-v3, phone-land-v3, t7-land-longlabel-v1, cutout-phone-land-v1, dock7-*-land | **auto** (DnD rail advisory → manual checklist) |
| L13 | §20 L13 (#197) | fixture `cards-large.json` | k ≤ 1.5, no stretch on t10-land | advisory→block at dev8 | cards-t10-land-v1 | **auto** |

**safeDrawing insets (L3 / L5).** Driver writes `dumpsys window` → `insets.txt` after `home1`. Checker
`parse_safe_drawing_insets` takes the max inset on each side from:

1. Legacy lines `mSystemInsets` / `systemBarsInsets` / `mStableInsets` = `Insets{left, top, right, bottom}`
2. `InsetsSource` frames for `ITYPE_STATUS_BARS`, `ITYPE_NAVIGATION_BARS`, `ITYPE_DISPLAY_CUTOUT` (and
   `statusBars` / `navigationBars` / `displayCutout` spellings)

That approximates `WindowInsets.safeDrawing` with IME closed. Content box = `[left, top, W−right, H−bottom]`.
L3 compares the tile block's left and right edges with the pager slot's left and right edges, within **1 px**, and checks `pitchW` and `pitchH` against the pager slot ÷ columns / rows (±1 px) (#477). Raw-edge asymmetry from a
side nav/cutout is not a layout bias (#197).

**Manual / remaining:**

| ID | Status | Notes |
|---|---|---|
| L1 full | manual | rotate ×4 / fold↔unfold |
| L11 | dev9 | instrumented margins |
| L8 full hash | matrix + androidTest | unit pins cancel contract; device rotate smoke is best-effort without seeded fixture |
| Edge DnD | CI scripted pass for prereleases; **manual blocks v1.0** (optional for debug prereleases) | every grid edge/corner + side gutters; 411 / t7 / t10 port+land + fold open; manual pass on a stable host only (§4) |

## 5. CI vs on-box

**CI** (`.github/workflows/screen-matrix.yml`, GitHub-hosted `ubuntu-latest` with KVM, free for this public repo):
- **Triggers:**
  - `workflow_dispatch`, with inputs `shards` (comma list or `all`), `points` (an id regex), `gate`
    (`dev7` advisory L*/large-G*, or `dev8` blocking; default `dev7`), and `probes` (`dnd` = the live
    drag-and-drop / pager probe, #187).
  - Pushes of `v*-dev*` / `v*-rc*` tags, so `v0.0.1-dev7` runs it; a tag whose name contains `dev8` forces gate=dev8.
  - A PR getting the label `screen-matrix` (the label exists). Only the `labeled` event fires: pushing to a labelled
    PR doesn't rerun it, so re-apply the label or dispatch.
  - Not on every push or PR. The cheap per-PR smoke stays in emulator-smoke.yml.
- **Jobs:**
  1. `plan` picks the shards with `scripts/screen_matrix_plan.py` (tests: `scripts/test_screen_matrix_plan.py`).
  2. `build` runs assembleDebug and uploads the APK (~6 min).
  3. One `shard` job per image group, with `reactivecircus/android-emulator-runner@v2.38.0`, `disable-animations`,
     4 GB RAM, a 60 min timeout, Pillow (TH1) and an AVD panel (`-skin`) per shard: small 720x1440, phones 1344x2992,
     tablets 1600x2560, fold 2208x2400. The runner's default panel is 320x640, and Android clamps `wm size` to a
     multiple of the panel (2× on API 29, 1920 px on API 35/36 in run 1), so run 1's large points ran smaller (X0).
     - Shards: small-a, small-b, phones, tablets, fold, and **dnd** when `probes` has `dnd` and tablets is in the run
       (or `shards=dnd`). The dnd shard uses the tablets image and runs the tablets rows that match `DND_POINTS` with
       `MATRIX_PROBES=dnd-only`: seed, the DnD / pager probe, crash log; no F3–F7 and no checker, because the same
       points get their verdict in the tablets shard. The tablets shard then runs without the probe. Before this
       split the probe ran inside tablets and outran 60 min, so PR #246 had raised that shard to 90 min.
     - Phone DnD points (phone-land, p411, rtl-phone-*) still run the probe inline in the phones shard.
     - `probes=edge` (#243) adds the dnd shard whatever `shards` says and gives it `MATRIX_PROBES=edge-only`: the
       edge drag-and-drop pass (§4) on one point per form factor, p411-a51-v1, rtl-phone-port-v1, t10-port-v1 and
       fold-open-v1 (`EDGE_POINTS`, taken from any points.tsv shard), base rotation only. It never runs inline in
       another shard. With it the dnd shard's panel is 2208x2560 so fold-open fits. Each point is probe-only
       (`probe_only=edge`); `scripts/screen_matrix_drop.py score` writes `edge-score.json` / `.md`: an edge or corner
       cell drop must commit to that cell, a gutter drop must be refused, an outer drop (2 dp from the window edge)
       must commit to the edge column or be refused, and no case may crash, ANR, lose or duplicate the tile, or move
       another item. `EDGE_BUDGET_S` (default 2700 s) stops starting cases near the 60 min timeout; skipped cases
       score n/a.
  4. `summary` merges `result.json` into the job summary and fails if any point isn't PASS. Probe-only points
     (`probe_only=dnd` / `edge` in `meta.txt`) are listed in their own advisory table with the probe's PASS / FAIL /
     n/a tally and never count toward the verdict. A probe-only row with no results says **NO RESULTS**, and the
     table opens with how many there are.
- **Estimate** (KVM; made before run 1, kept for comparison):
  - Each shard spends ~5 min on runner setup, image download and boot, then ~2.5 min per point.
  - small-a ≈ 20 min, small-b ≈ 20, phones ≈ 23, tablets ≈ 25, fold ≈ 15.
  - Build 6 and plan/summary 2.
  - **≈ 110 runner-minutes (range 90–150) and ≈ 35 min wall clock** for the full matrix.
  - A single-shard dispatch is ~25–30 runner-minutes.
- **Measured, run 1** ([40373955590](https://github.com/Nasawa/reflow-launcher/actions/runs/40373955590), label
  trigger on #177): **≈ 56 runner-minutes (≈ 61 billed with per-job rounding) and 16 min wall clock**. That is low:
  most large points ran clamped to smaller screens and F5b was skipped on 17 points, so expect more after the fixes.
  Minutes are free while the repo is public; a private repo would bill each run.
- **Measured, run 2** ([40377723279](https://github.com/Nasawa/reflow-launcher/actions/runs/40377723279), dispatch on
  bee4fe3, all points at their real size): **≈ 59 runner-minutes (≈ 63 billed) and ≈ 18 min wall clock**
  (build 1.5 min, shards 9–15.5 min, tablets the longest). So ≈ 2 min per point, boot included;
  the estimate above is about 2× too high on minutes. Use ≈ 60 runner-minutes and ≈ 20 min wall for the full matrix.

**On-box fallback** (the box AVD has no working KVM, so it runs software-only emulation and is very slow):
- Use only when CI is unavailable, and run only the gate subset: `scripts/screen-matrix.sh --gate --settle 20 --apk <apk> --out <dir>`.
- That is ~8–10 min per point, so ~1 h for the 6 gate points. The full matrix would be ~5 h, so don't.
- One AVD at a time. Check that no other job owns it first.
- System UI ANR dialogs are expected there. The script records them in `anr.txt` and taps `Wait`. Only a Config
  Launcher ANR fails.

**Local run on your own machine** (any emulator or test phone with a debug build):
```sh
./gradlew assembleDebug
emulator -avd <api35_avd> -no-snapshot &   # or a USB device; adb must see exactly one
scripts/screen-matrix.sh --shard phones --out screen-matrix-out          # one shard
scripts/screen-matrix.sh --points '^p411-a51-v1$' --out screen-matrix-out # one point
python3 scripts/screen_matrix_check.py check screen-matrix-out/p411-a51-v1   # re-judge a point from its dumps
```
**Gestures** (both CI and on-box):
- Long-presses are a zero-length `input swipe` held `LP_MS` (default 1600 ms). 800 ms sometimes registered as a tap
  on the software-only emulator (pr178); 1.6 s held 3/3.
- The first touch after a cold start is often dropped (pr181: the first swipe never reached the launcher; main does
  the same). After F2 the driver spends it on a tap on empty grid space, which does nothing.
- F1 treats `am start -W` `Status: timeout` as started when MainActivity is ours and there is no crash/ANR (software emulators often time out the idle wait).
- F3, F4, F5 and F5b retry once when the expected menu or drawer isn't in the dump, and log it for X2 (§3).
- On API 29, night mode may need `adb root` or the Settings UI (X1, §3). `adb root` stays on for the rest of the run.
- A system ANR dialog (the image's own launcher, System UI) that appears between the ANR check and a dump replaces the
  whole dump, so `dump` clears it (taps `Wait`) and dumps again once (run 4, t7-port-v1).

The script changes the display size, density, font scale, night mode and rotation, and resets them at the end
(`wm size reset`, `wm density reset`, font 1.0, night no, rotation 0). Don't point it at a phone you're using:
`pm clear` wipes the launcher's app data.

## 6. Validation

- `actionlint` (with shellcheck) and `yamllint` on the workflow, and `shellcheck` on the script.
- `pyflakes` on the checker, and `scripts/validate.py` on the fixtures.
- The checker was dry-run against existing dumps in `evidence/pr167/runs/*-70b1c26` (r1–r5), the dev6-recheck 40–43
  flow dumps, and pr174 `s2-chip`/`f1`.
  - It agreed with the hand analysis: step 2 with the warning once at 320 dp; step 1 with no warning (r5 step1b);
    step 0 with no warning at 411 dp; a 48×48 wrapper.
  - It flagged the known pr174 item-e label clipping (8 dp labels) as G1/G5c.
- The driver ran against a stub `adb` to exercise the point loop, filtering, rotation and the summary.
- **Run 1** (CI run 40373955590, fd0618f, 31 points): 11 PASS, 11 FAIL, 9 INCOMPLETE. Triage in the #177 comment and
  `evidence/matrix/run1/`:
  - Real app bugs: the drawer opens as a half sheet (#179, ux.md §2.1), and the drawer stays dark in light mode
    (#180, §12.1).
  - Known, tracked by #173/#175 (fix in #178): grid labels cut at s320-ldpi (2.7 dp), l448 at font 1.3, t7-land
    (advisory) and the c1 chip point (G5c, pending).
  - Harness: wm size clamped (X0 added, panels per shard), the F5 swipe started below the real screen, F5b looked
    for `Settings` below the half sheet, G5a read the banner instead of the chip, TH1 had no Pillow, `G5cp2` missed
    the pending severity, a duplicate point id merged two results, and D3 used the requested height.
  - Re-judging run 1's dumps with the fixed checker (`evidence/matrix/run1/rejudged/`) leaves only X0, the known
    label cuts, TH1 and the skipped F5b; F5/F5b/G5a and the API 29 night-mode retry need the rerun.
  - Also harness: the API 29 points asked for dark but stayed light (X1).
- **Run 2** (CI run 40377723279, bee4fe3, 31 points): 27 PASS, 4 FAIL, 0 INCOMPLETE. Triage in the #177 comment and
  `evidence/matrix/run2/`:
  - The run-1 fixes worked: X0 passes at all 31 points (real sizes applied), F5 and F5b pass at all 31, G5a finds the
    chip at both c1 points, TH1 runs (Pillow) and D3 passes everywhere.
  - F3 failed at both c1 points. That was the harness: collapsing the banner moved the grid up ~28 px and the
    long-press still used `home1`'s coordinates. The driver now uses the latest home dump (`home-chip` when present).
  - Known: s320-ldpi v1/v2 grid labels cut (G1, #173/#175/#178); G1 advisory at s320-ldpi-v3 and t7-land v1/v2; G5b
    at both c1 points (pending #175); TH1 at the 24 light points (#180); the half-sheet drawer at every point (#179,
    now D1). G5c passed at both c1 points once they ran at the real size.
  - X1: the API 29 night retry still didn't apply dark (see X1 above).
- **Run 3** (CI run 40381106973, c47c6f8, small-b and phones, the two c1 points): 2 PASS. F3 and F4 pass at both
  c1 points with the latest home dump; D1 (57 %/59 %), G5b and TH1 were the known advisory FAILs then.
- **Checker changes after run 3, dry-run on old dumps:** D4 on pr182's light drawer (white on `#FEF7FF`) fails at
  1.05:1 for all 8 labels, and passes on main's dark drawer (17.1:1, white on `#1D1B20`) at every run-2 point. G5b
  passes on pr178's title-bar and no-title-bar chip dumps and fails on a copy with the page label moved out of the
  chip's row.
- **Run 4** ([40399082476](https://github.com/Nasawa/reflow-launcher/actions/runs/40399082476), 02782e2, full matrix,
  with main through #178/#181/#183 merged): **30 PASS, 1 FAIL, 0 INCOMPLETE**. ≈ 62 runner-minutes (≈ 67 billed), ≈ 18 min
  wall clock. Triage in the #177 comment and `evidence/matrix/run4/`:
  - D1 passes everywhere (#181), D4 passes everywhere (main's drawer is dark in both themes, labels 15–17:1), G5a/G5b/G5c
    pass at both c1 points (chip row above the title bar, #183), and G1 passes at s320-ldpi v1/v2 now (#178).
  - X1: the API 29 dark points switch through `adb root` (`night_via=root`) at s320-ldpi-v2 and s320-a51-v2, so all
    twelve v2 points ran dark.
  - The one FAIL, t7-port-v1, was the harness: a "Pixel Launcher isn't responding" system dialog came up after the
    ANR check and replaced the `home1` dump (F2, and F3/T1/T2/T4 SKIP). `dump` now clears it and redumps (§5).
  - Advisory: TH1 at the 20 light points (#180, fixed in #182, not merged); G6 at 16 points (white labels on the
    default wallpaper's light areas, 1.4–2.9:1; data, §3); X2 once (F4 at t7-port-v1, behind the same dialog).

## 7. Open questions

**Decided** (Christopher, on #177):
- dev7 gates on T1–T4 (§4).
- The blocking/advisory split in §4 is approved as written.
- G5b/G5c stay advisory until the #175 implementation lands, then block. Done: they block since #178.
- The generic 7" and 10" tablet profiles stay and remain the gate.
- Q1, resolved by Christopher (2026-10-26): a 10-inch tablet (Android 15) is only an
  optional real-device spot check on Android 15, not a matrix target or a design driver (§1).

**Resolved by QA** (reasons inline; say if you disagree):
- Font 2.0: advisory except crashes (§4). ux.md §12 allows hidden labels at ≥ 150 % and Q-S5 is open.
- `warn_titlebar_fit` in app-only mode: T3 reads the in-app Warnings list. App-only mode has no `status.json`
  (A§18.5), and since #168 the Warnings list shows the same lines as `status.json`, so the list is the contract there.
- TalkBack: the AOSP/google_apis images have none, so a11y is checked from the uiautomator dumps (content-desc, A1,
  T4 bounds). A spoken TalkBack pass stays manual (ux.md §12; test-plan §15.1/§17).
- G1 with the chip showing: the c1 label check is G5c, pending #175, so G1 doesn't double-count it.
- T6 (step 0 at ≥ 411 dp) stays an advisory expectation; no spec says when the ladder must not engage.
- Triggers: the `screen-matrix` label exists; the `v*-dev*` / `v*-rc*` tag globs stay.
- test-plan §15.2 said emulator-smoke runs "on PRs labelled `emulator`", but emulator-smoke.yml runs on every PR and on
  pushes to main. The workflow is right, so test-plan.md is corrected in this PR.
- Minutes: free while the repo is public; run 1's measured numbers are in §5.

**Needs Christopher:**
- **Q2 (resolved by #185 / ux.md §1.5).** Tablet, landscape and fold layout checks (G1–G3 and L1–L13) stay
  **advisory through dev7** and become **blocking at dev8**, via the `gate` / `MATRIX_GATE` switch (§4). The §1.5
  defaults (file columns×rows, Medium/Expanded cell cap + centring, dock = rail when aspect ≥ 1.4 or height Compact)
  replace the old "Phones only in MVP" interim. Baseline evidence before Sprite's §1.5 lands:
  `evidence/matrix/dev8-baseline/`.
