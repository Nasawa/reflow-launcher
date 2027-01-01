# Reflow Launcher — UX spec (P1, MVP)

Owner: Pragma (UX) · Builds from it: Sprite · Sources: [`ARCHITECTURE.md`](../ARCHITECTURE.md) (wins for behaviour),
[`schema/launcher-config.v1.schema.json`](../schema/launcher-config.v1.schema.json) and `docs/research-spike.md`.
This doc wins for wording. Aligned with ARCHITECTURE §16 (all 13 listed changes applied).

**Product in one line:** an Android home screen whose whole layout lives in one JSON file. Edits on the phone write
back to the file, and edits to the file show up on the phone.

**MVP scope (ARCHITECTURE §12):** home pages with an app grid and a dock, the app drawer (A–Z, hidden list, rule
groups), folders (one level), unplaced apps in the drawer, app and pinned-shortcut items (personal + work profiles), the file in a
user-picked SAF folder, live reload, write-back on move/add/remove/rename/folder create and merge, and validation with
error banners.
**Not in the MVP:** widgets, icon packs, AI/agent proposals (sketched in [Later](#11-later-reviewing-an-agents-proposed-change-not-in-the-mvp)),
notification badges, gestures beyond swipe-up.

Design principles:
1. **The file is the truth.** Every on-screen layout state can be written to the file, and every valid file can be shown on screen.
2. **Never lose a layout.** A bad file never blanks the home screen. The last good layout stays, and history snapshots exist (10, app-private).
3. **Never block the phone.** Errors appear as banners, never as modal dialogs over the home screen. Apps always launch.
4. **One gesture = one write.** No Save button.

The file: `launcher.json` at the root of the chosen folder, validated against
[`schema/launcher-config.v1.schema.json`](../schema/launcher-config.v1.schema.json) (full example:
[`schema/examples/minimal.json`](../schema/examples/minimal.json)).

```json
{
  "schemaVersion": 1,
  "revision": 42,
  "grid": { "columns": 4, "rows": 5 },
  "pages": [
    { "id": "home", "title": "Home", "items": [
      { "id": "a-chrome", "type": "app", "package": "com.android.chrome", "x": 0, "y": 0 },
      { "id": "f-travel", "type": "folder", "label": "Travel", "x": 1, "y": 0,
        "items": [ { "id": "a-maps", "type": "app", "package": "com.google.android.apps.maps" } ] }
    ] }
  ],
  "dock": [ { "id": "a-dialer", "type": "app", "package": "com.google.android.dialer" } ],
  "drawer": { "sort": "label", "hidden": ["com.example.bloat"], "rules": [] }
}
```

Shape notes (ARCHITECTURE §3, §16):
- Every page, item and drawer rule has a stable opaque `id` (`^[a-z0-9][a-z0-9_-]{0,63}$`, unique in the file). Drags, conflict replay and agents refer to items by `id`. The launcher generates IDs like `a-7k2m9q`, and agents may use readable ones like `a-settings`.
- Apps carry `package` and an optional `activity` (full class name, no leading-dot shorthand; omit it to use the default launcher activity). An optional `profile` is `personal` (default) or `work`. Work apps are written only when **Include work apps in config** is on (default off). **Private-space apps are never written.**
- `shortcut` items: `package` + `shortcutId` (a pinned shortcut).
- Folders use `label` and hold apps and shortcuts only, with no nested folders. Folder and dock children have no `x`/`y`; their order is the array order.
- Pages need an `id`, and `title` is optional. Page items need `x`/`y`. Every item is 1 × 1.
- `drawer.hidden[]` holds **package names** (hiding is per app). `drawer.sort` is `label` (default) or `installTime`. `drawer.rules[]` group apps in the drawer by `packages`, `packagePrefix`, `tag` or `category` (first match wins).
- Unplaced apps live **only in the drawer** (Q-C3, ARCHITECTURE §18.1). `unsorted.mode` defaults to `drawer`. `unsorted.mode` is never acted on: `page` (still valid in the schema, not offered in Settings) behaves exactly like `drawer`, per Christopher (AF-2). The starter layout has no `unsorted` key.
- Unknown keys are allowed only with an `x-` prefix (preserved verbatim, e.g. `x-note`). Any other unknown key makes the file invalid. JSON has no comments.

---

## 1. Home screen

### 1.1 Layout and wireframe

```
┌──────────────────────────────────────┐  status bar (system, transparent)
│ ┌──────────────────────────────────┐ │
│ │ ▲ Can't load launcher.json. ...  │ │  banner slot (only when needed, §6)
│ └──────────────────────────────────┘ │
│                                      │
│   [◉]      [◉]      [▣]      [◉]     │  row 0     ◉ app icon  ▣ folder
│  Chrome   Maps    Travel   Camera    │
│                                      │
│   [◉]      [◉]      [◌]              │  row 1     ◌ app not installed (dimmed)
│  Photos  Signal   Banking            │
│                                      │
│                                      │  rows 2–4 (empty cells are just space)
│                                      │
│                                      │
│                ● ○ ○                 │  page indicator (hidden if 1 page)
│ ──────────────────────────────────── │
│   [◉]      [◉]      [◉]      [◉]     │  dock (no labels)
└──────────────────────────────────────┘  gesture/nav bar (system, transparent)
```

| Element | Spec |
|---|---|
| Grid | `grid.columns` × `grid.rows`, default **4 × 5**. The file allows **2–12 × 2–12** (validation rule). The Settings picker offers a narrower 3–6 × 4–7 (UX choice only); a file outside the picker range still renders, and the picker then shows the file's value. Cells fill the space between the banner slot and the page indicator evenly. The same columns × rows on every device and window. The cells fill the page area: cell width is the page width ÷ columns and cell height is the page height ÷ rows, for the active orientation, in every width class, with no cap on the pitch (§1.5, #466) |
| Cell | Icon **56 dp** centred, label below. **Preferred minimum cell 64 × 80 dp** (§1.1 touch/design floor). Showing **56 dp + a whole label** needs row pitch ≥ **84 dp** (56 + 16 + 12 at font 1.0); when the cell is shorter, the **icon ladder** (§1.5) steps down for the whole grid: 56 dp icon + label → 48 dp icon + label → 48 dp icon, label hidden. Never clipped. 56 dp is the size on every device; 48 dp is only this fallback |
| Label | 12 sp, 1 line, ellipsized at the end, centred, white with a soft shadow for wallpaper contrast (§12) |
| Label backdrop (v1 setting, default off, Q-C4, §18.1) | When on: a rounded **60 % black** scrim behind each home-grid label (a background on the label, 6 dp side and 2 dp top/bottom padding, hugging the text width up to the cell width). The text shadow stays on. Applies to page items and folder tiles on home, not the dock (no labels) or inside the folder card. Stored in app settings (SharedPreferences), not in `launcher.json` |
| Pages | Horizontal pager. One page minimum. The page indicator shows only with ≥ 2 pages. Dots are 8 dp, current = filled |
| Dock | `dock[]` (a plain array, start to end: left to right in LTR, right to left in RTL), **0–7 items** (schema max), same icon size, **no labels**, fixed on all pages. The starter layout fills 4. Above 5 items, icons shrink to fit the width (min 48 dp). A 1 dp divider (white 24 %) above it. Becomes a **rail on the end edge** (right in LTR, left in RTL) when the window is ≥ 1.4 : 1 or under 480 dp tall; bottom otherwise, including the open fold (§1.5) |
| Wallpaper | System wallpaper, shown through (`windowShowWallpaper`) |
| Density and windows | Uses dp/sp only. Phones, tablets, landscape and foldables follow §1.5: rules come from the current window's size class (width Compact < 600, Medium 600–839, Expanded ≥ 840 dp), never from the device. A rotation, fold or resize re-lays out the screen and never writes |

Gestures and taps (home):

| Action | Result |
|---|---|
| Tap app | Launch via `LauncherApps.startMainActivity` |
| Tap folder | Open folder (§3) |
| Tap dimmed item | Nothing launches. A hint sheet says why: `Not installed`, `Shortcut no longer available`, `Work apps are paused`, `Turn on "Include work apps in config" to use this.` (tap → system unpause prompt) or `Set as Home to use shortcuts`, with **`Remove from home`** (one write). `Open store page` comes later |
| Long-press app, shortcut or folder | Item sheet showing the **real app name and package** (so a label override can't disguise an app), plus `Edit layout`, `App info`, `Remove from home`. Folder: header `Folder, 5 apps` (plural `Folder, 1 app`), no `App info`. Dimmed (not installed): header `Not installed · <package>`, no `App info` (§14) |
| Long-press empty space (empty cells only; items open their sheet) | Home menu: `Edit layout`, `Pages` (only with ≥ 2 pages; opens the §1.3 sheet), `Widgets` (later, §16), `Wallpaper` (system wallpaper picker), `Reload layout`, `Settings`. In app-only mode also `Choose folder` |
| Swipe up anywhere / tap `Apps` | Open the drawer (§1.4) |
| Swipe left/right | Change page |
| Tap the page label (≥ 2 pages) | Page list, jump to a page (§1.3) |
| Home button while on home | Go to page 1, close drawer/folder |

### 1.3 Page label and page list (#78, MVP)
**Page label.** A single line at the top of the page area, under the banner slot, centred, 14 sp, white with the label
shadow (and the 60 % scrim when `Label backdrop` is on). Text: the page `title`, or `Page 2` when the page has no title.
- Shown when there are **≥ 2 pages**, or when the only page has a `title`. Hidden for a single untitled page.
- It's a tap target only with ≥ 2 pages (min 48 dp tall, padded to at least 96 dp wide). A trailing `▾` (12 dp) shows
  it's tappable. With one page it's plain text, no `▾`, no action.
- Long titles: 1 line, ellipsized at the end, max width = screen width − 32 dp.

**Tap → page list.** A bottom sheet (Material `ModalBottomSheet`), title `Pages`, one row per page in file order:
- Row: `<title>` or `Page N` (N = 1-based position), 56 dp tall. The current page shows a leading `✓` and bold text;
  others have a blank 24 dp slot so the titles line up.
- Tap a row → the sheet closes and the pager scrolls to that page (an instant jump with reduced motion). Tapping the
  current page just closes the sheet. Back, swipe-down or a tap on the scrim closes it without moving.
- 20 pages (the max): the list scrolls, opening scrolled so the current page is visible. No search, no sections.
- Nothing is written. Jumping never changes the file.

**Edit mode:** the label and the list still work (jump to a page to drop things there). Jump-only in the MVP.
Rename and reorder pages from the list are **later** (edit the file meanwhile). To add a page, use `+ Page` (§4.2). While an item is being dragged the
label is inert (page turns use the screen edge, §4.2).

**Page indicator:** unchanged (dots, ≥ 2 pages, not tappable). The label and the dots always agree, and both update
when the pager settles. In RTL the dots mirror with the pager (dot for page 1 on the right, §1.5 RTL); the label text
doesn't change.

**TalkBack:**
- Label: role button, announced `Home, page 2 of 3, button`, hint (`onClick` label) `list pages`, so TalkBack says
  `Double-tap to list pages`. With one page: plain text, `Home`.
- Sheet: a list with collection info (`20 items`). Rows: `Home, page 1 of 3` with **selected** state on the current
  page (`Selected, Home, page 1 of 3`). Focus starts on the current row.
- After a jump, the pager announces `Page 3 of 3` (polite).
- The label also exposes a custom action `List pages` on the home grid, for users who navigate by actions.

Copy: sheet title `Pages`; untitled row and label `Page %1$d`; TalkBack `%1$s, page %2$d of %3$d`, action `List pages`.

### 1.4 Opening the drawer: swipe up and its alternatives (#77, MVP)
- **Gesture:** a vertical swipe up that starts anywhere on home (empty cells, items, page label, dock, the gap
  between). It opens when the finger moves **≥ 48 dp up** with a vertical-dominant angle (|dy| > 1.5 × |dx|), or on a
  fling upwards faster than 1000 dp/s after ≥ 16 dp. The drawer follows the finger (interactive), and releasing
  under the threshold springs it back.
- **Conflicts:**
  - Horizontal pager: whichever axis passes touch slop first wins for the rest of the gesture. Horizontal → pager,
    vertical-up → drawer. Vertical-down on home does nothing (notification shade is out of scope, #77).
  - Long-press and drag: once a long-press fires (item sheet, home menu or drag), the swipe is cancelled. Swipe-up
    never starts edit mode.
  - Edit mode: swipe-up is **off** (vertical moves belong to drag). Use `Done` first. The `Apps` button is hidden in edit mode.
  - Open folder or open sheet: the gesture goes to them, not the drawer.
  - System gesture navigation: the bottom system gesture inset is excluded (the system's own home gesture wins there).
- **Dock:** swiping up from the dock opens the drawer like anywhere else. Tapping a dock item still launches.
- **Keyboard:** the keyboard request (§2) fires when the open animation starts, so the first keystroke isn't lost.
  With `Open keyboard with drawer` off, no keyboard.
- **Tap / accessibility alternative:** the `Apps` button in the top bar (current build) is the tap path, label
  `Apps`, TalkBack `Apps, button`, hint `open app list`. It stays even with swipe-up working. (It replaces the
  `⌃ handle` in the wireframe; one tap target is enough.) A TalkBack custom action `Open app list` is also on the home grid.
- **Reduced motion:** the drawer appears with a fade (150 ms) instead of sliding with the finger; the threshold is the same.
- **Close:** swipe down at the top of the list, Back (keyboard first, §2), Home, or launching an app.

### 1.5 Tablets, landscape and foldables (run-2 review, Q-S2)
Decided by Pragma (UX) and Archimedes (architecture) from QA run 2 ([CI run 40377723279](https://github.com/Nasawa/reflow-launcher/actions/runs/40377723279),
`cl-qa/evidence/matrix/run2/layout-review/`, the #177 screen matrix). **Christopher decided Q-L1–Q-L6 on 2026-10-26:
the defaults below stand**, as starting points the config will be able to change (next paragraph).

**Defaults now, overrides later (Christopher, 2026-10-26).** Every rule in this section is a **default**, not a limit.
In his words: "The defaults are great for a starting point, but if the user wants to do weird stuff, we should provide
the tools to facilitate it where possible." The config will be able to override:
- **Columns and rows** per width class or orientation (e.g. 6 × 4 on an Expanded window in landscape).
- **A cap on the drawn tile:** the cell pitch fills the page and is never capped (§1.5, #466), so any cap a config adds later is a drawing choice inside the cell and changes no sizes. Not built. [layout-overrides.md](design/layout-overrides.md) §5.2 covers `cellCap`.
- **The dock edge** per orientation and fold posture: `top`, `bottom`, `start` or `end` (e.g. top in portrait, start in
  landscape).
- **Orientation lock:** `portrait`, `landscape` or follow the system, including a landscape-only phone.
- **Fold behaviour:** half-folded as one half (default) or spanning both halves; flat-open laid out as a tablet (default)
  or as a phone.
- **Icon and grid scale** (e.g. icons larger or smaller than 56 dp, within the §12 touch-target floor).

**Staging.** dev8 ships the defaults only. Until then an override key is rejected like any unknown key (strict keys:
B2 on the phone, an error in `validate.py`). The override schema and UX are in
[`docs/design/layout-overrides.md`](design/layout-overrides.md) (Q-A11, merged #186): slices O1–O6 after dev8. A window
change still **never writes**.

**Config overrides (one device, several window shapes).** Full rules live in
[`docs/design/layout-overrides.md`](design/layout-overrides.md) — this section is only the UX summary, not a second
spec. One config describes **one device's** home; `windowOverrides` adapts it to rotation, fold/unfold and resize.
Matchers are **`widthClass`**, **`orientation`** and **`posture`** (`book` | `tabletop`) only. Root **`orientationLock`**
and **`scale`** are global (no matcher). Landscape **follows portrait** except where an item is placed on that layout;
main stays strictly validated; an item with no main spot and no entry on a layout is unplaced there (`Hidden here` /
`warn_override_hidden`). **`Show here`** scans the page on screen, then later pages, then earlier ones, then adds a
page (disabled only at 20 full pages). **O4** ships override layouts **read-only** (main still editable); O5 unlocks
edits on any layout. Entering edit on main shows the once-per-session **`edit_main_follow`** snackbar when override
layouts with `grid` exist. The old "fits the largest grid" validation line is superseded: each layout has its own
`positions`, and main does not have to hold every override placement.

**One rule behind all of it.** Home is drawn from `launcher.json` plus the window (size, insets, cutout, hinge, font
scale). A window change (rotate, fold, unfold, resize) re-lays out what's on screen and nothing else: it never adds or
removes cells, never moves an item, and **never writes** (no `launcher.json`, `status.json`, `revision`, history or
app-settings change). Without `windowOverrides`, `grid.columns` × `grid.rows`, every `x`/`y` (and `w`/`h`) and the
`dock[]` order mean the same thing wherever the file is read. With overrides, placement is per layout as in the design
doc above; the window still never writes.

**What run 2 showed** (dp from the `home1.xml` dumps; pitch = centre-to-centre distance between cells):

| Point (window, width class) | Pitch today, column × row | Problem | Screenshots |
|---|---|---|---|
| t7-port 600 × 960, Medium | 146 × 136 | Mostly fine; small icons in tall cells | `t7-port-v1-home1.png`, `t7-port-v2-home1.png` |
| t7-land 960 × 600, Expanded | **236 × 64** | Rows under the 80 dp minimum; labels cut to a 3–4 dp sliver (G1). The bottom dock, the top row and the title bar eat the height | `t7-land-v1-home1.png`, `t7-land-v2-home1.png`, `t7-land-v2-home2.png` |
| t10-port 800 × 1280, Medium | 196 × 200 | Small icons, wide gaps; title bar and dock span 784 dp | `t10-port-v1-home1.png`, `t10-port-v2-home1.png` |
| t10-land 1280 × 800, Expanded | **316 × 104** | Worst stretch: 4 icons spread over 1280 dp, a 1-item dock bar 1264 dp wide | `t10-land-v1-home1.png`, `t10-land-v2-home1.png` |
| fold-open 841 × 701, Expanded (by 1 dp) | 206 × 83 | Stretched 2.5 : 1; at font 2.0 labels ellipsize to 4–5 letters | `fold-open-v1-home1.png`, `fold-open-v3-home1.png` |

The Pages sheet and the item sheet already stop at about 640 dp (`t10-land-v1-pages.png`, `t7-land-v1-lp-item.png`);
the home grid is the only thing that stretches.

**Window classes.** Computed from the **current window** (`currentWindowMetrics`), not the device or its rotation, so
multi-window and desktop windowing follow the same rules:

| | Compact | Medium | Expanded |
|---|---|---|---|
| Width | < 600 dp | 600–839 dp | ≥ 840 dp |
| Height | < 480 dp | 480–899 dp | ≥ 900 dp |

The classes pick **sizing and chrome only** (the Compact grid pad, the dock's place, drawer columns). They never pick the
column or row count. A window right at a boundary (599/600, 839/840, the fold's 841) may flip class while resizing;
that only changes chrome, never a position.

**Columns and rows: the file's, everywhere (Q-L1, decided).** A tablet shows the same `grid.columns` × `grid.rows` as the phone,
with bigger cells that fill the page. More columns on a tablet would change what `x` means per device: an item placed in column 5
on the tablet would be outside the phone's 4-column grid, which is a B2 error for the whole file today. A per-class
grid (e.g. 6 columns on Expanded) is a config override after dev8
([`docs/design/layout-overrides.md`](design/layout-overrides.md), Q-A11); the dev8 defaults need no schema change.

**Cell size: the pitch fills the page (Q-L2, #466).** Let `availW` × `availH` be the page area for the active orientation (after insets, the top row, notice row, page label or title bar, page indicator and a bottom dock, and measured without the keyboard, see "Cell metrics ignore the keyboard" below):

```
pitchW = availW / columns    // the page width ÷ columns
pitchH = availH / rows       // the page height ÷ rows
```

- **Every width class:** the grid is a `columns × pitchW` by `rows × pitchH` block, which is the whole page area. There are no side margins and no centring offset (the block's origin is 0, 0). **Nothing caps the pitch:** not 144 dp, not 1.25 : 1, not 1.5 : 1. (Ruled on #466, 2026-12-10, replacing the earlier capped, centred pitch: a 4-column grid that used about a quarter of a landscape page's width was a metrics bug, not the design. Built in #473.) Pick, `Resize`, the size check and the stepper (§16) all use this pitch.
- **Compact width (phones in portrait, a folded fold's cover screen):** the same formula, with the 8 dp pad inside the block as before. `Pitch.capped` now means only this pad: false on Compact (8 dp pad), true on Medium and Expanded (no pad). It no longer caps anything. `PhoneOutputGoldenTest` stays green.
- **Short cells:** the icon ladder below applies on every class. Never clipped. Phone landscape lands on its last step at the default 4 × 5.
- **Examples** (from the geometry tests): a 600 × 800 dp page area at 4 × 5 gives 150 × 160 dp cells; 840 × 700 gives 210 × 140; 960 × 400 gives 240 × 80; a landscape page 752.8 × 254.9 dp at 4 × 6 gives about 188 × 42.5; t7-land beside the 80 dp rail (880 dp wide, about 425 dp tall for 5 rows) gives 220 × 85 (labels come back, L4); a phone in landscape with a 720 dp-wide page at 4 columns gives cells 180 dp wide.
- **There are no side margins to be home.** The block is the page area, so the old "long-press in a margin" rules apply only to the Compact 8 dp pad and the insets. Long-press on an empty cell opens the home menu (as in a gutter, #75), swipe-up opens the drawer, and a drop outside the block's cells is refused (the item springs back). The §4.2 page turn while dragging uses the **window** edge.
- **Icons and labels keep their phone size** (56 dp icon, 12 sp label) on every class. Bigger cells give room, not bigger icons. Cards scale by `k` from the smaller cell side (§17.8), and the `k` ≤ 1.5 cap keeps them from ballooning.
- **The drawn-tile cap is visual only.** A card or app widget is drawn at `min(span × cell, span × 80 dp × 1.5)` on each axis, centred in the cells it spans (`widgetHostSizeDp`, `widgetHostOffsetDp`, §17.8), and that drawn size is what the provider's host view is told. It changes no cell, no pick, no `Resize`, no size check and no stepper bound. **Built in #476 (ruled 2026-12-10, Sprite assigned):** a hosted widget's drawn tile is never smaller than the provider's minimum in dp: per axis, `min(span × pitch, max(visual cap, provider minimum))`, so it is never beyond the cells it spans. Cards and hosted placeholders keep the visual cap only; consent tiles fill their span (#498, §17.3).
- **Cell metrics ignore the keyboard (#454, #462, #464, #466, #471).** The home grid measures against the system bars, the display cutout and the tappable-element inset (`homeDrawingInsets`) and never against the keyboard, so an open keyboard never changes a cell or a widget's size, whether the keyboard arrives as an inset or as a window resize. The activity declares no `windowSoftInputMode`; on the API 29 phone it was checked on, the window runs `adjust=pan` and does not shrink. When a window does shrink, `PageGrid` adds the lost height back to the pager slot's measured height (the largest window the display allows minus the current window), and does so only when the activity is **not** in multi-window (a split-screen or freeform pane is shorter for its own reasons, and the activity is `resizeableActivity`) **and** its soft-input mode is `adjust=resize` (`HomeGeometry.keyboardResizedWindow`). The keyboard inset is deliberately not a condition, because the window can shrink while the inset reads 0. With `adjust=pan` or `adjust=nothing` nothing is added back.

**Icon size: 56 dp, 48 dp only when the cell is too small** (agreed by Pragma and Archimedes). §1.1 says 56 dp; the
current `Tile` draws 48 dp (`AppIconImage(…, 48)`). **56 dp is the size** on home tiles, folder tiles and the dock, on
every class. Reason: 48 dp icons in 104–144 dp cells are the "small icons" QA saw on every tablet point.

**Icon ladder.** "Fits" means the icon plus one whole label line fits the cell's content box (with today's code: the row
pitch minus 4 dp cell padding minus 8 dp tile padding). All cells are one size, so the step is chosen once for the whole
grid and icons never mix sizes on a page. First step that fits wins:
1. 56 dp icon + label.
2. 48 dp icon + label.
3. 48 dp icon, label hidden (still spoken by TalkBack, §12).

The icon shrinks before the label goes: a readable label matters more than 8 dp of icon. The label is never cut (§12).
Worked example, the 360 × 640 dp phone at font 1.3 with a title bar and 2 pages (`s360-mdpi-v2-home1`, run 2): the row
pitch is 77.6 dp, so the tile has 73.6 dp; the label line is 17 dp. 56 + 17 + 8 = 81 doesn't fit; 48 + 17 + 8 = 73 fits
with 0.6 dp spare, so it's **step 2: 48 dp icons, labels shown**. (At font 1.0 the label is 16 dp and it's still step 2;
56 dp needs a row pitch of about 84 dp at font 1.0.) A notice-row chip there (its own 48 dp row above the title bar,
§6.1) takes about 10 dp per row and drops it to step 3.

**Row-pitch floors for the ladder (font 1.0).** Content box = row pitch − 12 dp (4 dp cell pad + 8 dp tile pad). Label
line ≈ 16 dp at font 1.0 (≈ 17 dp at 1.3). The first step that fits wins; **no step may show a clipped label**:
1. **56 dp + label:** runs only when pitchH ≥ **84 dp** (56 + 16 + 12). That is the step-1 / L4 pass threshold. §1.1's
   **80 dp** is the preferred cell floor (touch/design intent), not a pass number — between 80 and 84 the ladder is
   already on step 2, so labels stay whole. With the end-edge rail reclaiming the dock on t7-land / t10-land, expected
   pitch is about **85 dp** and clears 84. That ~85 figure assumes about **175 dp** of page-column chrome above/below the
   grid (title bar + page dots, no banner, no top row, no bottom dock) on a 960 × 600 window with an 80 dp rail — a
   harness / advisory estimate for L4 unit tests only. **Runtime layout measures the real remaining height** (Compose
   constraints); it must not hardcode 175 into layout. A taller chrome (banner up, notice row) drops pitch and the
   ladder steps down. The §15 load-time fit check stays on a portrait bar at `smallestScreenWidthDp` and is **not**
   wired to this chrome estimate or to window metrics (Q-A12) — 175 dp does not feed `warn_titlebar_fit`.
2. **48 dp + label:** pitchH ≥ **76 dp** (48 + 16 + 12). Labels stay whole.
3. **48 dp, label hidden:** pitchH ≥ **60 dp** (48 + 12). Labels are cleanly absent (still spoken by TalkBack), never
   clipped.
4. **Touch-floor fallback** (Compact-height + rail, typically phone landscape ~800 × 360): when even step 3's clean
   pitchH ≥ 60 can't fit — e.g. a 312 dp-tall page column after safeDrawing and the measured rail, with a 5-row file —
   **do not drop rows**. Labels stay hidden whole. Shrink chrome before accepting tiles under 48:
   - **Title bar:** on windows shorter than 480 dp, absorb style `padding.vertical` into the **48 dp** page-button
     budget (`padV → 0`); keep horizontal padding. The `{page}` control stays a ≥ 48 dp touch target; bar text still
     follows the §15 overflow ladder (ellipsize / size steps) on the content width. That ladder and
     `warn_titlebar_fit` stay **load-time only** against a portrait bar at `smallestScreenWidthDp` (Q-A12) — never
     re-run from this short landscape height.
   - **Page dots:** stay as today (~20 dp with their 4 dp padding); not further shrunk.
   - **Grid:** fills the rest. Prefer `pitchH` ≥ **48 dp** (below step 3's 60). Icons stay **48 dp** with labels
     hidden when that fits (they may fill the cell; the 12 dp content-pad math no longer fits). The 64 dp preferred
     minimum cell (§1.1) is a design floor, not a pitch rule: `pitchW` is the page width ÷ columns even when that is
     under 64 dp.
   - **Touch (preferred):** each cell's **whole area** is the hit target and must be **≥ 48 × 48 dp**; the 2 dp visual
     gap sits **inside** that hit area (not outside it).
   - **When `rows × 48` still can't fit** (short multi-window pane, banner/notice up, etc.): still **do not drop
     rows**. Apply the §12 **Short-pane grid hit targets** exception (behaviour-based: the tile you see is the tile
     you hit; overlapping a11y hit bounds are allowed only where the visible tile wins). The title bar keeps its
     **48 dp** `{page}` target. `pitchH` may sit as low as **32 dp**. Below 32, L16 fails — still no window-metrics
     fit warning (Q-A12). Existing `warn_titlebar_fit` / `warn_titlebar_fit_size` strings stay for the load-time
     title-bar ladder only.

A short window that still has a bottom dock (e.g. t7-land before the rail lands, measured ~64.5 dp on #194) lands on
step 3. Phone landscape with the rail lands on step 4 when height forces it. The runtime ladder is what handles short
windows.

**The page area is measured inside the safe area.** The pitch divides the page area left after `homeDrawingInsets`
(system bars, cutouts and the tappable-element inset, never the keyboard). The block is that whole area, so its left and
right edges are the insets' edges. A few dp of difference measured from the raw screen edge is a side nav bar or cutout,
not a layout bias. With no cap on the pitch there is no aspect rule to round in px.

**Phone output stays identical.** There are no screenshot goldens in the repo. `PhoneOutputGoldenTest` pins
only each fixture's config JSON errors or canonical SHA-256 (and load warnings) in `test-fixtures/phone-output.json`,
shared with `scripts/validate.py`. Drawing 56 dp icons does not change that file; Compact layout stays the fill-width
behaviour it always was, and the golden stays green without a re-baseline.

**Content width for the rows above and below the grid.** On Medium and Expanded, the §6.1 banner, the notice row, the
§1.3 page label, the §15 title bar and a bottom dock are centred on the grid block and use the **content width**: the
wider of the block and 576 dp, but no wider than the page area. With the block now the whole page area, that is the page area. **Built in #476 (ruled 2026-12-10, Sprite assigned):** the title-bar chrome width follows the grid pitch (`columns × pitchW`), not `columns × 144 dp`.
- **`pageAreaW`** is the **measured** width of the page column after `WindowInsets.safeDrawing` and the rail's **actual**
  measured width (the rail can grow past 80 dp with `Apps`/`Done`). Do **not** use `winW − 80` or
  `LocalConfiguration.screenWidthDp` alone — wrap the page column in `BoxWithConstraints` / `onSizeChanged` so the same
  value holds with or without the rail, in RTL, and with cutouts (Archimedes on #201).
- **`blockW`** is **`columns × pitchW`** from the same `pitch()` result the grid uses — not a hard-coded `4 × 144`.
  Otherwise chrome width and grid width drift apart when the file isn't 4 columns. Since #487 `HomeScreen` computes it from the grid pitch and the measured page column (the pager slot) with `HomeGeometry.chromeWidthDp`, not from `LocalConfiguration.screenWidthDp` (#482 item 1).
The title bar's overflow ladder runs on that content width. Compact keeps the full width. The `status.json` fit warning
is **not** checked against this width: it comes from a load-time check against a portrait bar at
`smallestScreenWidthDp`, never from the window (§15 "Fit warnings", Q-A12).

**Dock: bottom bar or side rail (Q-L3, Q-L4).**
- **Rail** when the window is at least **1.4 : 1** (width ÷ height), **or** its height is **Compact** (< 480 dp).
  That's t7-land and t10-land (1.6 : 1) and any phone in landscape (≈ 2 : 1).
- **Bottom** otherwise: phones and tablets in portrait, and the **open fold** (841 × 701 is 1.2 : 1) in both
  orientations, so unfolding a phone never moves the dock. The classes alone can't make this call: t7-land and
  fold-open are both Expanded width × Medium height, but only t7-land runs out of height.
- **Which side:** the **end** edge: right in LTR, left in RTL. It doesn't follow the rotation direction.
- **Insets:** the rail sits inside `WindowInsets.safeDrawing`: inboard of a 3-button nav bar on that side, past a cutout
  on that side. The wallpaper still draws edge to edge.
- **The rail holds the top row too.** From the top: `Apps` (or `Done` in edit mode) and `⋮`, then a 1 dp divider (white
  24 %), then the dock items **top → bottom in `dock[]` order**. With the top row gone from the page area, t7-land gets
  about 48 dp of height back; the rail alone would leave its rows at about 78 dp. The rail is **80 dp** wide, or wider
  when `Apps`/`Done` at the **current font scale** needs it: **measure** that label and grow the rail
  (`max(80, measured + horizontal pad)`). Never clip, ellipsize or hide `Apps`/`Done` — they are primary controls, not
  grid labels. The §1.5 icon ladder (56 → 48 → hide label) is for **grid cells only**; rail dock items have no labels.
  The folder/storage note from the top row (`App storage`, `Folder: …`) isn't shown in rail mode; it's in `⋮` →
  `Config folder`. Edit mode's `Editing layout` text isn't shown either (the cell outlines and the announcement say it).
  While dragging, the §4.2 `Remove` and `App info` targets appear at the top of the page area, over the notice row and
  page label or title bar, and go away when the drag ends.
- **Slots:** 64 dp, shared evenly down the rail. If `count × 64` doesn't fit, slots shrink to 48 dp (icons 40 dp, the §12
  touch-target floor). If 7 × 48 still doesn't fit, the rail scrolls. Items are never hidden, dropped or reordered.
- **Dragging into the dock:** the drop index follows the rail's vertical axis, and the write is the same `dock[]` index
  as on a bottom bar.
- **Bottom bar on Medium/Expanded:** content width, centred, divider the same width. Unchanged on Compact.
- **Empty dock:** the bottom dock shows the hint `Dock: long-press an app and drop it here` (`dock_empty`). **Built in #487 (#482):** the landscape rail shows the shorter `Dock: drop apps here` (`dock_empty_rail`), centred with 4 dp side padding and automatic hyphenation, so a long word wraps at a hyphen instead of mid-word.

**Page label, notice row, title bar and page indicator** in each layout:

| Layout | Top of the page area | Grid | Below the grid |
|---|---|---|---|
| Compact portrait (phone, cover screen) | Top row, then banner / notice row / page label or title bar, full width (§1.3, §6.1, §15), unchanged | Fills the width | Page dots, then the bottom dock |
| Medium/Expanded, bottom dock (tablet portrait, open fold) | Top row across the window; banner, notice row, page label or title bar at the content width, centred on the block | Fills the page area | Page dots centred on the block, then the bottom dock at the content width |
| Rail (tablet landscape, phone landscape) | No top row (it's on the rail). Banner, notice row, page label or title bar at the content width, centred on the block | Fills the page area beside the rail (Compact width: the same, with its 8 dp pad) | Page dots centred on the block. No dock (it's on the rail) |

The §6.1 notice-row rules hold in every layout: chips share the page-label row; with a title bar the row is its own 48 dp
row above the bar and the chips never go in the bar.

**Page column vs rail.** With a rail, the banner, notice row (§6.1, chips at the **end**), page label / title bar, page
dots and **snackbars** (§9) all live in the **page column** beside the rail — never under or over the rail, and never
full-window width that includes the rail. The rail is a separate end-edge region like a dock. Chips sit at the end of
the page column (toward the rail in both LTR and RTL). Snackbars sit at the bottom of the page column (where a bottom
dock would be). **Built in #485 (#480):** with a rail in landscape, the snackbars (the 10 s Undo snackbars and the 4 s notes) overlay the bottom of the page column, over the grid's last row and the lower page dots, instead of taking height from it, so the grid doesn't shrink and focus doesn't jump while one is up or when it leaves. The rail is untouched. Bottom-dock layouts are unchanged: there the snackbars still sit below the page column. On Medium/Expanded the content-width rule above still centres those chrome rows on the grid block
**inside** the page column (`pageAreaW` measured as above).

**Foldables (Q-L4, Q-L5).** What the postures look like: **folded**, it's a normal phone, using the small screen on
the outside. **Flat open**, it's a small, nearly square tablet. **Half open like a book**, it stands on its edge with the
crease running top to bottom; **half open like a laptop on a table** ("tabletop"), the bottom half lies flat and the top
half stands up, with the crease running side to side.
- **Folded (cover screen):** a phone. Compact width; portrait uses the phone layout, landscape uses the rail.
- **Unfolded, flat:** an ordinary window, usually Medium/Expanded width with a bottom dock (1.2 : 1). A flat hinge
  (`FoldingFeature.isSeparating == false`) is ignored.
- **Half-folded or dual-screen** (any `FoldingFeature` with `isSeparating == true`: half-open, or a flat dual-screen
  hinge): no cell, card or dock slot crosses the hinge bounds. This covers home content only. The drawer, folders, sheets
  and dialogs currently stay full-window; keeping their interactive content off a separating hinge is tracked in #226.
  **All of home goes in one half**, laid out as if that half were the window (classes recomputed from it):
  - **Book** (vertical hinge): the start half (left in LTR, right in RTL).
  - **Tabletop** (horizontal hinge): the top row, notice row, page label or title bar and the grid in the top half; the
    page dots and the dock, as a bottom bar, in the bottom half.
  - The other half shows wallpaper only. Swipe-up there opens the drawer and long-press opens the home menu, as in a margin.
  - Splitting columns around the hinge is ruled out: it would depend on odd column counts or a card's span, so the grid
    would jump while paging.

**Rotate, fold, unfold, resize: what's kept.**
- The **same page stays shown, by page `id`** (not by index, in case a reload changed the page list). Dots and label agree.
- Edit mode stays on. The drawer (with its search text and scroll position), an open folder, the Pages sheet and the
  item sheet stay open if what they show still exists, as on a reload (§4.4).
- **A drag in progress is cancelled**: the item goes back to its cell and nothing is written. Writes already queued
  (debounced, §4.3) still go out; they're in file coordinates, which don't change.
- TalkBack and keyboard focus stay on the same item when it's still on screen, otherwise on the first grid item.
  - As built (#567), keyboard focus is restored after a rotation or other recreate:
    - The stop with keyboard focus is remembered only after a hardware key was pressed and only while the window is not in touch mode. It is kept in the home view model, so it survives a recreate but not process death or a cold start.
    - As built (#569), entering touch mode no longer forgets the remembered stop, because a rotation can put the new window in touch mode without any touch. The stop is kept until a touch on home or a new key press, so rotating back restores it as well. The very first Tab is a key press like any other (see "First key on home" below), so `Apps` reached by it is restored too.
    - After the recreate, focus returns to that stop once it is attached. This covers grid items (apps, cards and stacks), dock items, the top bar's first button (`Apps`), its last button (`More options`, or `Done` in edit mode) and the page label (or the title bar's `{page}` button). If focus was on a control inside a card or on a hosted widget's own view, it returns to that card or widget.
    - If the item is gone, or keyboard focus was on a stop with no saved key (a banner button or a snackbar button such as `Undo`), focus goes to the first grid item. The wait for a missing item is bounded (about 1.5 s).
    - A touch or a key press after the recreate cancels the pending restore and its fallback, so the restore never pulls focus away from what the user just did.
    - If no keyboard stop was remembered, nothing has focus after the recreate until the first key press, so a touch-only user gets no focus outline. A new window can start outside touch mode even though the last input was a touch, and Android then focuses an item by itself; home refuses that.
- No animation beyond the system's re-layout. Nothing on screen moves except by the re-layout.

**Placement uses the file's grid.** `Move to…` (§12, §16.7.2: `Row` 1…rows, `Column` 1…columns, `No room`), Undo's
free-spot scan (§16.7.1), drawer `Add to home` and the §16.1 widget picker all scan `grid.columns` × `grid.rows` from the
file. The same file gives the same answer on the phone, the tablet and the fold. TalkBack cell names stay in file terms
(`Empty, column 2, row 3`) wherever the block sits.

**TalkBack and D-pad order.** Bottom dock: top row → banner → notice row → page label or title bar → grid in reading
order (row by row, start to end) → page dots → dock (start to end). Rail: rail head (`Apps`/`Done`, `⋮`) → banner → notice
row → page label or title bar → grid → page dots → dock items on the rail (top to bottom). The order is the same whichever
side the rail is on. D-pad: from a grid cell next to the rail, the arrow toward it goes to the nearest rail slot by height;
from a rail slot, the opposite arrow goes back to the nearest row's end cell. Side margins and the empty half of a
half-folded screen take no focus.

**One row-major pass (#429, #433, #437).** On a page, cards, folders and icons share one row-major pass (a cell's `x` is its place in the row; in RTL column 0 is the reading start on the right), the page dots follow, and the **dock comes last**. **Built in #486 (#481):** while the Undo snackbar is up, it follows the dock (or the empty-dock hint): the message, `Undo`, then `×`, and the next swipe wraps to the first stop (`Apps`). The top bar (and the rail head) is read before all of it. A card is one entry in that pass, and its parts stay with it: the card stop, then its metrics and other content, then its actions, then its stale line. They are never read after the dock.

**Keyboard Tab (#440, #441).** Tab and Shift+Tab follow the same order, with the dock last (the Undo snackbar follows the dock while it is up, §16.7.1). The last dock item wraps to the first top-bar button (`Apps`, or `+ Widget` in the top edit bar, or the rail's `Apps` / `Done`); with no dock the last grid stop wraps there. On the rail the order is dock → `Apps` or `⋮` → grid. Icons, folders and dock items are focusable with a focus ring; Enter, numpad Enter or D-pad centre launches, and a held press opens the long-press sheet (see "Opening the item sheet from the keyboard" below). A card is one entry: Tab lands on its stop, walks its inner buttons in tree order, then goes to the next stop.

**First key on home (#569, recheck 24).** With nothing focused on home, the first key press only shows focus. Enter, numpad Enter, D-pad centre and Space show it on the first grid item of the current page, and that press, its repeats and its release do nothing else, however long it is held: it cannot open the app drawer through `Apps` or launch an app. Tab and the arrows show it on the first top-bar button (`Apps`), also beside a rail; Shift+Tab goes back from there. The next press acts as usual. If the page has no grid item, Enter and Space do nothing. **Why home decides this itself:** Android gives a window's default focus to whatever takes it first, when a key takes the window out of touch mode, when a new window starts outside touch mode, and when a focused view goes away. In the first case it also uses up the key press, so the app sees only its repeats and its release. Home therefore refuses the default focus until Tab, an arrow or an activation key was used in the window since it was last in touch mode (`HomeFocusRoot`); the first key then arrives as a normal press. Without a key, nothing on home has focus, so no outline shows.

**Keys held before a surface opens (#569).** As built (#569), the app drawer, like both certificate sheets and the `Forget certificate` dialog, ignores every key while a key that was already down when it opened is still held, until that key is released (tofu-https.md §8.1). In the drawer this is decided before the on-screen keyboard gets the key (recheck 24): the search field has focus, and that keyboard answered a held Enter by launching the first app and typed a held Space into the field.

**Hosted widgets and the page label (#447).** Every hosted widget is a Tab stop: a bound widget is entered at its first control going forward and at its last control going backwards, and leaving it by either edge goes to the next or previous stop on the same page, so Tab never flips the pager. **A bound widget with no focusable control is skipped** (a clock or a photo widget): Tab and Shift+Tab go on to the next real stop, including the dock, and are not trapped. A card is entered at its last stop going backwards and walks its buttons back. The page label and the page dots are stops (label before the grid, dots after it). Shift+Tab from the first top-bar button, `Apps`, wraps to the last dock item. A hosted widget on a page that is not the shown one is hidden from TalkBack (`importantForAccessibility = NO_HIDE_DESCENDANTS`), so its controls are not spoken. That matters only mid-swipe or during a page turn: off-page pages are not composed at rest (#458). **Page turn by touch swipe (#492 item 5, intended):** a touch swipe that turns the page from inside a hosted widget leaves nothing focused, because the swipe puts the window in touch mode, where no focus ring is drawn for a touch user. The next Tab goes to the first page item. A keyboard-driven page turn still restores focus to the page label (#443, #459), and the hosted widget is not re-focused.

**Top bar, page label and title bar (#453, #461).** The page's first stop and the top bar are joined explicitly, on phones and on a rail alike:
- **No title bar:** with two pages or more, the page label is a Tab stop after `⋮` (or `Done` in the edit bar) and before the page's first stop. Shift+Tab from the first stop goes back to the label, and from the label to `⋮` / `Done`. A widget first on the page that has a focusable control is entered, not skipped.
- **A title bar with a tappable `{page}` slot:** Tab from `⋮` goes to the first tappable `{page}` slot, and that slot's Shift+Tab goes back to `⋮`. The other page buttons follow the focus tree in order. On a rail Tab from `⋮` never enters the dock. That first slot is the #443 PAGE stop, not the page dots.
- **A title bar with no `{page}` slot** (date and time only): Tab from `⋮` goes to the page's first stop, and Shift+Tab from that stop returns to `⋮`. Tab never loops between `Apps` and `⋮`.
- **Removing the only item** on a single untitled page (no page label, no dots) ends the focus-return order at the top bar's first button (`Apps`, or the first edit-bar button), for TalkBack too (#455).

**Focus after a surface closes (#439, #447).** When a card or item sheet, its `Permissions` page, the consent prompt, `Move to…`, `Resize…` or `Remove` closes, focus goes back to the stop that opened it, for TalkBack (accessibility focus) and for the keyboard (input focus), however it closed (Back, the scrim, an action). **Focus outline after `Allow` (#535, #550):** `Allow` on a consent prompt returns focus to the approved card (#550 waits for that card itself, and falls back to the neighbours only if it never arrives). As built (#558, #559), this holds even while the approved card's tile is still drawn as the prompt closes, which happens when another card still needs OK, whether the needs-OK banner is shown or dismissed; before #558 focus then moved on to a neighbouring tile. "Allowed" is what `Allow` itself returned, recorded for this restore. A dismissed prompt, or an `Allow` refused because the card changed, still returns focus to the tile. Input focus, and so the keyboard focus outline, comes back only when TalkBack's touch exploration is on or the input mode is keyboard; another accessibility service being on (with TalkBack off) does not bring the outline back. As built (#569), if a hardware key was used earlier in the same run, a touch on `Allow` still returns input focus to the approved card even though the window is in touch mode. The card's outline is drawn only while the current input mode is keyboard, so after that touch no outline shows, and a touch user who never used a keyboard still gets no input focus. The outline therefore follows the current input mode, not whether a keyboard was ever used. **Cancel** returns to the opener: the same item, for every item type. For a bound hosted widget, TalkBack focus lands on the widget's own view (`HomeTab.hostView`), because the Compose cell around it has no content of its own and a request on the cell would land on the next stop (#465, #470). **Keyboard removal (#507, #515, closed):** after a keyboard removal, when focus returns to a hosted widget, it goes to the widget's own view, not into its inner views, with TalkBack on or off (one rule). **Built in #508 with TalkBack on, and in #516 with TalkBack off (#515, closed; A51-passed in recheck 14, rows 245, 246 and 262: [#515 recheck 14 comment](https://github.com/Nasawa/reflow-launcher/issues/515#issuecomment-7754941523)).** On main, `CardFocusReturn.restoreFocus` asks the widget's own view (`hostView(k)`) whatever `accessibility` is. Tab and Shift+Tab never stop on the container (the widget is made focusable only while it holds that returned focus), and a widget with no focusable control is skipped by Tab and Shift+Tab. A TalkBack removal lands on a widget's own view even when the widget has no focusable control, while Tab skips such a widget. **Confirming Move to the same page** keeps focus on the item. If that stop is gone (removed, or moved to another page), focus goes to **the next stop in row-major order, else the previous stop, else the page label, else the page dots (TalkBack only), else the top bar's first button**, never to the top of the home screen by default. That rule is the same for every home item type, hosted widgets included (#465 ruling: one rule, no split by type). With a title bar the page label's place is taken by the first tappable `{page}` slot (the PAGE stop), so focus lands on the dots only when the title bar has no such slot. Picking a page from the page list waits (up to 2 s; a newer pick cancels the wait) until the pager has settled on that page, then puts TalkBack focus on that PAGE stop (#459). Input focus walks that order until a stop can take it; the page label is only a keyboard stop with two or more pages and no title bar (`labelStop` is `titleBar == null && PageList.tappable(pages)`). A single titled page shows the label, but it is not a keyboard stop, because `PageList.tappable` needs two or more pages. **The top bar is the last resort**. **Built in #478:** focus return after a dock-item removal and after a failed Remove (#449), and the Undo snackbar as a Tab stop (#448); a Resize confirm keeps focus on the resized item (pinned by a test, no code change needed). **Built in #488 (#469 item 5):** the permissions banner's `Review` and `×` are Tab stops between the top bar's last button and the page (its label, or its first stop); Shift+Tab comes back through them in reverse. The top bar's last button is `⋮`, or `Done` in the top edit bar; on the rail it is `⋮` in both modes (`Done` is the rail head's first button in edit mode). `×` pressed from the keyboard collapses the banner and moves focus on to the page.

**Banner focus on touch (#491, #496, #497, #504, #505, #509, #510).** The banner is the only "inside"; the Undo snackbar's `Undo` and `×` are outside it. With focus inside the banner (`Review` or `×`), touching `×` moves focus on to the page (its label, or its first stop), as Enter on `×` does. The held focus is captured at the `×` gesture's own first down event. If it was null, because an earlier touch, or another finger's down, had already cleared focus, nothing is refocused afterwards (#509). **Built in #520, A51-passed in recheck 15** ([#509 ruling comment](https://github.com/Nasawa/reflow-launcher/issues/509#issuecomment-7754941035)): If focus was null at the first down, the null state holds until the user's next key event or touch. Any focus gained without a key event in between is cleared, Apps included. This isn't bounded by FOCUS_RESTORE_FRAMES. **History:** on main `e5bcc01` (after #516), after a null first down focus was cleared only for `FOCUS_RESTORE_FRAMES` (8 frames), then the banner buttons were unblocked and the root's `descendantFocusability` restored. Nothing cleared focus after that, and `Apps` took focus back 0.1–0.3 s after the banner collapsed. #520 replaced this with the until-next-input hold. Nothing should flash, and no page-label fallback applies. Otherwise focus returns to the same view that held it, including a control inside a hosted widget or card (`Reload data`, `Open`). If that view is gone (the provider swapped its layout or reinstalled, or the widget rebuilt its views), focus goes to the owning widget's or card's own grid stop, never to the previous stop, and only if that stop doesn't exist either, to the page label. If the page label can't take focus, focus falls back to the top bar's first button (`Apps`, or `+ Widget` in the edit bar, or `Done` on the rail in edit mode, never `⋮`), the #447 order. When a held focus existed, focus should not end on nothing (best-effort, up to 8 frames). **State on main (`1b8b870`, after #520 and #521):** **#509 is closed:** #520 built the until-next-input hold, and in recheck 15 (A51, main `477a7d2`) all tries on the deciding rows 264, 265 and 275 passed, with no flash, and Tab worked afterwards. **#510 is closed:** in recheck 15, touching `×` with focus on a hosted widget's control kept that control 15 of 15 on debug and 15 of 15 on the minified (r8) build, so debug and r8 match. **Focus capture and restore in #516 (public API only):** #516 uses no reflection on Compose internals for banner focus. A view inside a hosted widget is read with `findFocus()` (`rootView.findFocus()`). Grid stops (a widget's or card's own stop, the page label, the top bar's first button) are restored through their `FocusRequester`. A card's inner buttons (`Reload data`, `Open`) each have their own `FocusRequester` and report focus through `Modifier.onFocusChanged`; if the inner button can't be restored, the card's own stop is used. When the `×` touch's first down finds nothing focused, the banner's buttons stop being focusable before it collapses, and focus is cleared for 8 frames afterwards; outside touch mode the root view also blocks its descendants from taking focus (`descendantFocusability`). Since #520, if focus turns up later without a key or touch since the `×` touch, it is cleared again (the until-next-input hold). `AccessibilityFocus.kt` (#428), which puts TalkBack focus back on a row, was moved to public API in #521 (#518, merged `1b8b870`): it finds the node through `RootForTest`, a public interface, and matches by bounds, with no reflection. [Ruling on RootForTest](https://github.com/Nasawa/reflow-launcher/pull/521#issuecomment-7768777589): `RootForTest` is accepted; if a future Compose version restricts or removes it, it is replaced then. Back from a review list opened by the banner's `Review` moves focus to the page the same way, or keeps the outside focus if `Review` was touched while focus was outside the banner. A review list opened from the count chip or the menu is not affected. **Status:** #497 is fixed in #501, and #504 and #505 are fixed in #508. #509 is closed (built in #520; all tries on the recheck 15 deciding rows passed), and #510 is closed (recheck 15, debug and r8 match). #513 (a long hold on `×` does not dismiss the banner and drops focus) stays open, pending device data. **TalkBack label (#492 item 6a, built in #496):** the banner's `×` is read as `Dismiss` only; the glyph is cleared from the button's semantics.

**Focus when a hosted widget re-lays out (#511).** On any relayout of the widget area, including a provider rebuild of the widget's views and the removal snackbar entering or leaving, focus inside a hosted widget stays on the control with the same id, or else goes to the widget's own view. It never jumps to another item. The end state is the control with the same id, else the widget's own view, and nothing after that: never a sibling control inside the widget (on a bound widget, asking its grid stop for focus lands on its first control, which is a sibling), never another item. If the widget's own view can't take focus, the restore does nothing and doesn't settle. **Status: closed (#528).** #528 parks focus on the widget's own view (`LongPressHostView`) around a size change in `onLayout` and around an `updateAppWidget` rebuild, so the framework never moves focus out of the widget, then hands it back to the control with the same id, or leaves it on the widget's own view if that control is gone. Debug and r8debug builds log the focus trace under the logcat tag `ReflowFocus` (release builds don't; `scripts/check_focus_trace.py` checks both in CI). Verified on the A51 in recheck 20 (main `62f119b`), under the stricter rule that ending on the widget's mic or first control fails unless that control was the one held: all acceptance rows passed (320 to 323, 327 to 332, 334, 335 and 337); the recorded rows 324 to 326 showed no bounce and no move without input; the trace agreed across 82 tries, with no focus move into the second widget (W2) outside row 333; and row 333 (recorded only: W1 removed or moved to another page by a layout write at the snackbar leave) ended on W2's search pill or a card, never on W1's first control or mic, with no bounce. #531 then confirmed by mutation tests that the relayout-without-rebuild restore logic in `TileKeyboard.kt` (run-again, same-pass and the settled gate) is still needed, removed nothing from it, and added tests for Grace's #528 hand-back gaps. **Follow-ups (low priority, not blocking):** #529, with TalkBack on, TalkBack says the widget's own view 2 to 4 times, alternating with the held control, during the resize and update parks before it settles on the control (recheck 20 row 336; nothing on W2 is announced); #530, after the held control is gone and focus is handed to the widget's own view, `LongPressHostView` stays `isFocusable = true`, so it is a forward Tab stop but is skipped by Shift+Tab from the widget's first control (recheck 20 row 337). **History:** built in #516, and #520 added a restore for relayouts that keep the views attached. The layout-swap case passed on the A51 in recheck 14 (row 244). **Reopened (recheck 15 row 267):** on main after #520, on the minified (r8) build, TalkBack on and off, when the Undo snackbar left and the first hosted widget (W1) switched back from its compact layout, focus left W1's control in 6 of 6 tries. It then bounced between W1's control and the second widget's (W2's) search pill several times a second, about 175 switches in 34 s, still going at 45 s; TalkBack announced every bounce, and one Tab stopped it. A widget that keeps its layout kept focus, and row 268 passed. [Ruling on recheck 15 row 267](https://github.com/Nasawa/reflow-launcher/issues/511#issuecomment-7768775926): after any relayout, exactly one restore may run for that event, and once focus has settled, no restore may move it again until the next user input or the next relayout. A restore bails out if a newer user input or relayout happened after it was scheduled. The end state is the control with the same id, else that widget's own view, never another item. Acceptance: row 267, no bounce for 45 s, and Tab afterwards starts from W1. #524 made one restore per relayout, which stopped the bounce, but focus still ended on W2's search pill in most snackbar-leave tries: recheck 17 (`f5859ba`) r8 8 of 12 and debug 12 of 12 left W1; recheck 18 (`d769e41`, after #525 and #526) r8 12 of 13 and debug 12 of 12; recheck 19 (`8684dab`, after #527, stricter rule) r8 kept the control 3 of 12, debug 1 of 12, and focus that reached W2 was almost never pulled back. #528 then parked focus instead of restoring it afterwards.

**The banner coming back (#512).** The permissions banner coming back (for example after a layout change brings back the widgets that need approval) must not move focus, and a focused page label keeps focus. **Status: closed (#524).** #524 made the focused-stop records follow their requester (`NoteFocusNode.retarget`), so a page label re-created while the process ages keeps its focus record. Verified on the A51: in recheck 17 (`f5859ba`) the long r8 run (row 289), on one process running 3 h 35 min, kept the page label 8 of 8 at process ages 3 h 39 min to 4 h 09 min, plus 3 of 3 hourly checks, with no Apps ring, the next Tab to Tools, and no crash; in recheck 18 (`d769e41`) the short banner rows passed 15 of 15 (5 of 5 on r8, 5 of 5 after layout writes that added or removed a widget needing approval while a grid tile had keyboard focus, and 5 of 5 on debug). **History:** built in #516; **reopened, no longer lower priority:** recheck 14 saw it only on a long-running debug process. In recheck 15 the short cases passed (rows 270 and 271), but in the long minified (r8) run (row 272, about 3.5 h on one process) every banner return moved focus from the page label to `Apps`, 8 of 8. A fresh r8 process kept the label, 3 of 3, so the failure depends on process age and hits the minified build. [Ruling on recheck 15 row 272](https://github.com/Nasawa/reflow-launcher/issues/512#issuecomment-7768776400): the rule holds whatever the process age. Acceptance: the long r8 run keeps the page label. It was met in recheck 17 (row 289).

**Dock-item removal and failed Remove (#449, #478).** Dock items (bottom dock and rail) are focus-return stops (`d:<id>`). Removing one moves focus to the **next dock item, else the previous dock item, in dock order**, then to the #447 fallbacks: the page label, then the page dots (TalkBack only), then the top bar's first button. Removing the last dock item lands on the previous dock item, not `Apps`. Keyboard and TalkBack, sheet `Remove` and the TalkBack action all follow this. Dock items are not part of the page walk (they are the dock stops after it), but that does not stop them being focus-return stops. **A failed Remove** from the card or hosted-widget sheet does not mark the stop removed, so focus stays on the item. The stop is marked removed only after the write succeeds, or when the element is already gone (a removal either way). **Resize confirm** keeps focus on the resized item.

**Removing an icon or folder (#445).** Like a card (§16.7.1), an app icon or folder shows the polite `Removed "…" from home.` / `Removed folder "…" from home.` snackbar with `Undo` (`removed_element`, `removed_folder`, `merge_undo`), and Undo restores the same cell (and a folder's contents) with the focus rule above. A dock item also gets `Removed "…" from home.` with Undo. Removing a dock item returns focus to the next dock item, else the previous one, then the fallbacks (built in #478, see "Dock-item removal and failed Remove" above). For a card, the same `Removed "…" from home.` line is the only announcement (§16.7.1). **Item-sheet removal with TalkBack (#492 item 4, built in #501):** when an icon, folder or dock item is removed from the item sheet (Menu, Remove from home) while TalkBack is on, the snackbar is not a live region for that path. The line is announced once, after the sheet has closed (the launcher has window focus again) and focus has landed, and not at all if Undo was pressed first. The TalkBack custom action, a removal that does not go through the item sheet, a removal with TalkBack off, and card removals keep the single polite live region and send no extra announcement (#457).

**Opening the item sheet from the keyboard (#460, #463, #470, #472).** A held Enter (numpad Enter, D-pad centre) and the menu key (`KEYCODE_MENU`, not Shift+F10) open the item sheet on every surface where a held press does: icons, folders, cards, consent tiles, hosted widgets and a focused control inside a card.
- **The menu key** opens the sheet once, on its first key-down (`repeatCount == 0`), including on a focused card control such as `Reload data`. Its key-up and repeats do nothing more.
- **Held Enter** opens the sheet on the first repeat (or on the long-press flag, for keyboards that do not repeat). The sheet opens once, and the rest of that hold, including the key-up, is consumed so it cannot press the sheet's focused button (`Modifier.ignoreHeldEnter()`, every long-press sheet).
- **A consent tile:** a short Enter opens `Review` on key-up. Held Enter or the menu key opens the item sheet instead, so a keyboard-only user can reach `Resize` and `Move to…`. A touch tap still opens `Review`.
- **A hosted widget:** held Enter opens the launcher's sheet once, and the widget never sees it as a click. A short Enter is held back and replayed to the widget on release, so a quick press still acts on the widget.
- **What the sheet offers** when it was opened this way (or with TalkBack on) is in §16.7.3: `Resize` opens the Width/Height stepper, and `Move to…` sits before `Remove from home`.

**Review sentence in RTL (#446).** The English review chip sentence, the empty review line and the review section headings are wrapped in an LRI…PDI isolate when the layout is RTL and the string is the English fallback, so the period and the number stay in place. A real translation is left alone, and an LTR layout is untouched. The same rule isolates the other English fallbacks, with no copy change: the review list's `from <file>, changed <time>` line, the merge snackbar, the save-failed banner title and the turn-off snackbar (#456); `removed_element`, `removed_folder`, `undo_element_*`, `site_removed_snack`, `secret_forget_snack`, `reload_hour_cap`, `app_hidden` and banners B1, B3, B4 and B7 (#464); and the consent sheet's heading, its `Added in launcher.json · <time>` source line, its `says "…"` author line and the permissions history lines, each one LTR run with Latin digits (#467, §17.5). The spoken pane title stays plain. **Ruled (#469 item 6): keep the isolates.** TalkBack's speech text for the remove snackbar carries them (U+2066 … U+2069); a logging speech engine could not confirm whether a real voice reads them aloud, which is a device-only check. Nothing is changed in the code for it.

**RTL.** Everything mirrors: column `x = 0` is the start column (on the right), a bottom dock runs `dock[0]` at the start,
the rail is on the left, and book posture uses the right half. The rail's top-to-bottom order and the file don't change.
The block fills the page area, so it is symmetric.
- **Pager** (Compose's RTL default): page 1 (`pages[0]`) is the rightmost. The next page comes in from the left, so a
  left-to-right swipe moves forward. The dots mirror to match (§1.3). `Page 2 of 3` and the page list are unchanged.
- **Page turn while dragging (§4.2):** the start edge (right) turns to the previous page and the end edge (left) to
  the next page or a new one. In LTR it's left for previous and right for next.
- **Rail head:** `Apps`/`Done` above `⋮` in both directions. It's a vertical stack, so nothing in it swaps sides.

**Drawer on Medium/Expanded.** Full height (§2.1), in a sheet capped at about 640 dp. Columns: `grid.columns` on Compact;
on Medium/Expanded `clamp(sheetWidth / 96 dp, grid.columns, 8)`. The drawer isn't positioned by the file, so it may adapt.

**Edge cases.** Shrinking the launcher window (multi-window, DeX, desktop windowing) uses the same rules from the window
size, with no special case. Font 2.0 on the open fold ellipsizes labels to about 4 letters
(`fold-open-v3-home1.png`); that's accepted: labels stay whole-line or hidden and the cap doesn't shrink text.

### 1.2 Reconciliation with installed apps (spike §4)
- Entries for **uninstalled or unknown** apps, unpublished shortcuts and paused or removed work apps show as dimmed
  tiles (40 % opacity, `◌`) with their label override or package name. They are **never deleted automatically**.
- An `app` with an `activity` that no longer exists falls back to the package's only launcher activity, if there is
  exactly one (the file is left unchanged), and is dimmed if there are several (ARCHITECTURE OQ-27).
- Installed apps that are placed nowhere are **unplaced**. They appear in the drawer only, like every app. There's no
  Unsorted home page (Q-C3). Unplaced apps are never written
  to the file. Only an explicit drag places them.
- Work-profile apps show the system work badge. With **Include work apps in config** off (default) they appear only in
  the drawer and **can't be placed** on pages, the dock or folders (drag is refused, see §4.2). Work items **already in
  the file** while the setting is off render greyed with the work badge. Tapping one shows the hint
  `Turn on "Include work apps in config" to use this.` They aren't invalid and are never deleted. Turning the setting on
  makes them live without a write (§17 Q12).
- Private-space apps appear only in the system-style private-space section at the bottom of the drawer while it's
  unlocked. They're never placed, never written, and not affected by `drawer.hidden`. They
  **can't be dragged** out of that section, and long-press offers only the system actions (§17 Q13).
- Labels: bidi and zero-width control characters are stripped at render time (the file is left as written).

---

## 2. App drawer

```
┌──────────────────────────────────────┐
│ ┌──────────────────────────────┐ [⋮] │  search field + menu
│ │ 🔍 Search apps               │     │
│ └──────────────────────────────┘     │
│  [Personal]  [Work]                  │  tabs, only if a work profile exists
│   [◉]      [◉]      [◉]      [◉]     │
│  Authy    Bank     Calc    Camera    │  A–Z, 4 columns (= grid.columns)
│   ...                                │
└──────────────────────────────────────┘
```

| Item | Spec |
|---|---|
| Open / close | Swipe up from home, or tap `Apps` (§1.4). It opens **at full height in one motion**, with no half-height stop (§2.1). Close: swipe down at the top of the list, Back (incl. predictive back), or Home |
| Search | Field at top, hint `Search apps`. **Opening the drawer focuses the field and shows the keyboard** (Q-C2, search-first). Scrolling the list hides the keyboard, and tapping the field brings it back. Swipe-down or Back with the keyboard up hides the keyboard first; a second Back closes the drawer (§18.2). Setting `Open keyboard with drawer` (default on) turns auto-open off, e.g. for wall displays. A swipe up from home that's still in motion must not drop the first keystroke: focus is requested when the open animation starts. |
| Search: accessibility | With TalkBack on, the field gets accessibility focus and is announced `Search apps, edit box`, but the **keyboard is not shown automatically**, because it would cover half the list during exploration. Double-tap the field to type. Results update a polite live region: `5 apps` / `No apps match "xyz".` With reduced motion, the keyboard appears without waiting for the drawer animation |
| Search: hardware keyboard | With a physical keyboard attached, the field is focused, the on-screen keyboard stays hidden (system default), and typing filters immediately. `Enter` launches the first result. `↓`/`Tab` moves focus into the results, `↑` at the first result returns to the field. `Esc` clears a non-empty query, then closes the drawer. Arrow focus shows a 2 dp focus ring |
| Search: filtering | Filters live on each keystroke: case- and accent-insensitive match on the label start or word start, then anywhere. Enter launches the first result. No results: `No apps match "xyz".` |
| Sorting | `drawer.sort`: `label` (default, A–Z with locale-aware `Collator`, numbers first) or `installTime` (newest first). Not editable in the UI in the MVP |
| Groups | `drawer.rules[]` create titled groups (the rule's `group`) at the top of the list, in rule order, each sorted as above. An app matching no rule is listed under `All apps`. Rules never affect home pages |
| What's listed | **Every launchable app** in the personal profile (and the work profile, badged), **including apps already placed** on pages, the dock or in folders, minus `drawer.hidden` (§17 b). Private space has its own section (§1.2) |
| Hidden apps | Package names in `drawer.hidden[]`. Not shown in the list or search. Long-press a drawer app → `Hide` (one write). Hidden apps are listed in **Settings → Hidden apps**, where `Unhide` is one write (interim: drawer ⋮ → `Hidden apps`, §14). The `Hide` snackbar has `Undo`. A hidden app placed explicitly on a page still shows and launches there |
| Long-press app | `Add to home` (first free cell, page 1 onward, else a new page), `Hide`, `App info`. Dragging out of the drawer to home is **later** (§14); `Add to home` covers the MVP. Work apps offer `Add to home` only when **Include work apps in config** is on |
| Menu `⋮` | Folder mode: `Choose folder` / `Use phone storage`, `Reload layout`, `Set as home app`, `Hidden apps`, `Agent instructions (AGENTS.md)`, `Add`/`Update agent instructions`, `Include hidden apps in apps.json` (checkbox, default off, §7.2), `Ask before merging`, `Open keyboard with drawer`, `Label backdrop`, `Include work apps in config` (only when a work profile exists). App-only: hides folder-only items (AGENTS.md, apps.json). Home menu `Settings` opens the same menu (§14 R10) |

### 2.1 Height, system bars and motion (half-sheet report on a second test phone)
- **Full height, one motion.** The drawer is a primary destination, not a transient sheet. A swipe up or `Apps`
  opens it straight to full height. There is **no half-height (partially expanded) stop**: a half sheet adds a second
  drag and hides rows. If it stays a Material `ModalBottomSheet`, it uses `skipPartiallyExpanded = true` so the
  partial state doesn't exist. A plain full-screen overlay with its own drag-to-dismiss is equally fine. Either way,
  the interactive follow-the-finger open from §1.4 settles at full height or springs back, never in between. Check D1: the `Search apps` field's top is ≤ **max(25 % of window height, 96 dp from the window top)** — the 96 dp floor covers status inset + sheet drag-handle chrome on short panes (phone-land / Compact-height rail) so a full-height drawer isn't failed for percentage alone.
- **Edge-to-edge.** The app runs edge-to-edge (`enableEdgeToEdge`). The drawer's background and scrim draw **under**
  the status bar and the nav bar. System bar insets go into the **grid's `contentPadding`** (`WindowInsets.safeDrawing`,
  or `statusBars` + `navigationBars`), not outer padding, so rows scroll under the bars while the **last row and the
  scroll end sit fully above the nav bar** in both gesture and 3-button navigation. The search row is padded below
  the status bar. In landscape, the display cutout inset is applied too (`safeDrawing` covers it), so no tile or the
  `⋮` sits under a cutout.
- **Keyboard.** The search field stays pinned at the top and visible while the keyboard is up (`imePadding` on the
  search area), and the grid's bottom `contentPadding` is `WindowInsets.ime.union(WindowInsets.navigationBars)`
  (the larger of the keyboard and nav bar insets), so the last result can be scrolled above the keyboard.
- **Close.** Swipe down closes only when the list is **scrolled to the top** (nested scroll: a downward drag first
  scrolls the list back to the top, and only an overscroll past the top drags the drawer down). Back and predictive back
  close it (keyboard first, §2). Home and launching an app close it too (§1.4).
- **Motion.** Open and close durations follow the system animator duration scale. With "Remove animations"
  (scale 0, reduced motion) the drawer uses the §1.4 150 ms fade instead of sliding.
- **The nav-bar overlap is a bug either way.** Whatever the height, a drawer row, the last row or the scroll end
  hidden under the nav bar (or the status bar or a cutout) is a defect, not a layout choice. Test it on a second test phone in
  gesture and 3-button modes, in portrait and landscape.

---

## 3. Folders

- Defined as `type: "folder"` with `label` and `items[]` (apps and shortcuts only, max 48; no nested folders). Children have no `x`/`y`.
- Tile: 56 dp rounded square showing the first 4 app icons in a 2 × 2 grid, label = `label`.
- **Open:** a centred card over a dim scrim (50 % black). Title = folder `label`, then a grid of 4 columns (3 if
  `grid.columns` is 3). It scrolls if it has more than 4 rows. Tap outside, Back or Home closes it.
- **Create:** in edit mode, drop an app onto another app → a folder named `Folder` (localised), opened with the name
  field focused. One write.
- **Rename:** in edit mode, tap the folder title. A text field, max 60 characters (schema limit). Empty → reverts to the previous name. Written on Done or close.
- **Add/remove:** drag into or out of the open folder (edit mode). A folder with **one** app left stays a folder. A folder with **zero** apps is deleted.
- Dock folders are allowed (same behaviour).

---

## 4. Edit mode and drag

### 4.1 Entering and leaving
- Enter: `Edit layout` from any long-press menu, or hold and **drag** an item (#280). A drag starts when the finger
  moves more than 8 dp after a short hold: **half the system long-press timeout** (200 ms at the default 400 ms;
  250 ms at 500 ms, as on older or OEM defaults and in Robolectric; it scales with the user's touch-and-hold delay).
  A haptic tick (`HapticFeedbackType.LongPress`, per the system
  touch-feedback setting) marks the start (#281). Tap, item sheet and pager stay apart:
  - moved past 8 dp **before** the hold → page swipe or swipe-up, never a drag or a sheet;
  - moved past 8 dp **after** the hold → drag (from then on the gesture is the tile's; the pager can't take it);
  - released without moving 8 dp → **tap** before the long-press timeout (even after the hold), **item sheet** at or after it.
  Drawer tiles, folder children and other tiles that can't drag keep the full timeout: no early hold.
- On screen: a top bar replaces the banner slot: `Editing layout` on the left, **`Done`** button on the right. Every
  cell shows a faint outline (white 16 %), so empty cells are visible. No jiggle animation (§12 reduced motion).
- Leave: `Done`, Back, Home, or 30 s with no interaction. Any key press restarts the 30 s, Tab and Shift+Tab included (#469 item 3). Back and the idle exit save like `Done` (empty pages are dropped).
  The 30 s don't run while the widget picker, an edit sheet or dialog, a held resize handle, or a widget's bind flow
  (§16.3 explanation, Android's bind dialog, the widget's setup screen) is up; each starts a fresh 30 s when it closes.
- Edit mode **stays available while the file is invalid** (ARCHITECTURE OQ-15). The first edit copies the broken file
  to `.configlauncher/broken/launcher.<timestamp>.json` in the folder, then writes the edited last working layout to
  `launcher.json`. Snackbar: `Your broken launcher.json was saved to .configlauncher/broken/.` B2 shows until that write succeeds.

### 4.2 Drag targets

| Drop on | Result |
|---|---|
| Empty cell | Move there |
| Occupied cell (app) | Create a folder (§3) |
| Folder | Add to that folder |
| Screen edge (hold 600 ms; the window edge, not the grid's edge, §1.5. The zone is a fixed 24 dp from the physical screen edge on every navigation mode, with no Back-gesture inset term, so it stays clear of the outer-column cell centre even with 5 columns; a finger pinned at the edge counts, since a drag already under way keeps its touch. With the end-edge rail, the end zone is 24 dp on the rail's inner side) | Start edge → previous page, end edge → next page (left/right in LTR, right/left in RTL). Past the last page → creates a new empty page |
| Dock slot | Move into the dock (if 7 are full, the drop is refused with a short shake, or a red outline with reduced motion) |
| Any target, dragging a work app with **Include work apps in config** off | Refused, with snackbar `Turn on "Include work apps in config" in Settings to place work apps.` |
| `Remove` target (top bar, appears while dragging; with a dock rail, at the top of the page area, §1.5) | Remove from home. The app stays installed and in the drawer |
| `App info` target | Opens system app info, and the item doesn't move |
| Anywhere else: a §1.5 margin outside the placed block, the notice row, page label or title bar, the dots, the gap above the dock | Refused. Nothing is written, and the item springs back to its cell (about 200 ms, no overshoot; an instant return with reduced motion). There's no snackbar and no string. A point is never clamped to the nearest cell, in LTR or RTL |

**While dragging (#282).** The lifted item scales to 1.15× (120 ms) on a backing plate with a shadow. It sits centred
above the finger with its bottom edge 16 dp above the touch point, or 16 dp beside it toward the screen centre when
there's no room above. It's never under the finger. Its cell keeps a 30 % ghost. The cell or dock slot under the finger,
where the drop would land, gets a highlight: 20 % accent fill and a 2 dp white stroke with a 1 dp dark outer ring, 3:1
on any wallpaper. Each new target gives a light tick. No highlight means the drop is refused (springs back). There's no
page dim. An accepted drop settles into its cell in 150 ms. With reduced motion, everything is instant.
- The target is the point **under the finger**, not under the lifted tile; one hit test drives both the highlight and the
  drop, so they can't disagree. A target the edit would refuse (a full dock, the item's own cell, a reserved cell) gets
  no highlight and springs back.
- The plate is a 12 dp rounded `surfaceContainerHigh` rect with an 8 dp shadow; the lifted item draws at 0.92 alpha.
- The tick is the device's light tick (`ui/Haptics.kt`: the predefined `EFFECT_TICK` as a touch vibration, else
  `SEGMENT_TICK`/`CLOCK_TICK`; One UI drops View `CLOCK_TICK`), only while the system touch-feedback setting is on; none
  when leaving to no target. Widget moves and resizes use the same tick, one per new cell.
  Re-entering a cell from no target ticks too, even the cell it just left (#306 Pragma: intended). The current target
  holds while the finger stays within about 4 dp of its edge (hysteresis), so a finger resting on a border doesn't
  chatter between two cells; the highlight and the drop use the same rule.
- The accepted drop animates first and writes after. The lifted item then stays drawn at the target until the frame
  with the committed layout has drawn (at most 1 s), so it never shows back in its old cell. The §4.1 cell outlines are
  the grid: no second grid is drawn.

There's no automatic reflow: other items never move to make room (keeps the file diff minimal and predictable). An
empty page is deleted when you leave edit mode.

**Adding and removing pages (1.1).** This follows the stock and One UI conventions, at the smallest size:
- **Add:** in edit mode, the top bar gets **`+ Page`**, just before `Done`. With a dock rail it's in the rail's ⋮
  menu, right after `+ Widget`. It inserts an empty page **after the current page**, then scrolls there (an instant
  jump with reduced motion) and stays in edit mode. The id is `page-N` (lowest unused N), with no `title`. At 20 pages
  the button stays enabled, and a tap shows the existing `home_full` snackbar (`No room on home: all 20 pages are full.`).
  TalkBack: `Add page, button`. After the jump it announces `Page 3 of 3` (polite).
- **Add by dragging:** unchanged from the table above. Hold an item at the end edge of the last page for 600 ms. This is
  the start edge in RTL.
- **Nothing is written for an empty page.** A new page exists only in edit mode until something lands on it. The
  first drop onto it is the one write, and that write includes the page.
- **Remove:** a page that's empty when you leave edit mode is dropped (never the last page, R5). A page that becomes
  empty mid-edit stays until then, so the pager doesn't jump under you. There's no delete for a page that still has
  items: move or remove the items first. A `Remove page` action with a confirm comes later.
- **Reorder and rename:** later (§1.3). Edit the file meanwhile.
- Copy: `+ Page` (`edit_add_page`), with the content description `Add page`.

### 4.3 How each edit writes back

Each finished gesture (drop, rename, hide, remove, add, folder create or merge) applies immediately on screen and is
queued as an ID-based operation (`Move`, `Add`, `Remove`, `Rename`, `CreateFolder`). Writes follow ARCHITECTURE §5:

1. **Debounce:** the write happens **750 ms** after the last edit, and never during an active drag (drop starts the
   timer). A burst of rearranging becomes one write.
2. **Check for an external change:** re-read `launcher.json` and compare its hash with the base hash (the version the
   screen was built from). Different → conflict (§4.4). Don't write.
3. **Serialize canonically:** 2-space indent, keys in schema order, `x-` keys after known keys (preserved verbatim), LF,
   trailing newline, UTF-8 without BOM. Hand formatting and key order are **not** preserved. Bump `revision` (max seen + 1).
4. **Write safely (no SAF rename is relied on):**
   1. Write a new temp `.configlauncher/.launcher.json.<8hex>.tmp` in the folder, and read it back to verify the hash.
   2. Truncate-write `launcher.json` (`"wt"`), and read it back to verify.
   3. On failure, restore `launcher.json` from the temp copy. If that also fails → banner B5 with `Retry`. The edit stays
      on screen and in the app's last working copy.
   4. **Leftover temps on start** (#251, #263, #274). A save the app was stopped in the middle of leaves its temp. The
      next start restores the file from a journaled temp when the file is empty or a prefix of it, then deletes the
      temp. When it can't, the temp is kept and one ▲ line is added to the problem banner's Warnings list (and
      `status.json`):
      - `Couldn't finish saving <file> after the app was stopped: the new version is kept in <temp>. Copy it over <file> to keep your last edit.`
      - `launcher.json has problems, and the app was stopped while saving it: your last edit on the phone is kept in <temp>.`
      - `An older version of the app left .configlauncher/<file>.tmp, and <file> is missing or broken. The .tmp may be your only good copy. Copy it over <file> to keep it.`
        (when `<file>` is missing, empty, or for `launcher.json` doesn't load)
      - `An older version of the app left .configlauncher/<file>.tmp, and it doesn't match <file>. It's kept in case it's your only copy. Delete it once you don't need it.`
        (when `<file>` is valid; a file gets one of these two lines, never both)
        (A fixed-name temp from a pre-#274 build has no recorded hash, so the app never restores from it and never
        treats it as outdated: your current file always wins. It's deleted silently only when it's empty, identical
        to the file, or an unedited shipped `AGENTS.md`.)
      `<temp>` is the temp's name, with `.configlauncher/` in front for a temp in that folder.
5. Remember the hash, so our own write never triggers a reload. Update the app-private last working copy. The previous
   version goes to app-private history (last **10**), which is recoverable in Settings → `Restore previous layout`.

Success is silent (no "saved" toast). A reload never causes a write.

### 4.4 External changes and conflicts

| Situation | Behaviour | Copy |
|---|---|---|
| File changed, valid, **not** in edit mode | Reload and re-render in place (no page jump; the open drawer or folder stays open if it still exists) | Snackbar (3 s): `Layout updated from launcher.json.` |
| File changed while **dragging** | Hold the reload until the drag ends, then run the conflict check | — |
| File changed **and** we have a pending edit (hash mismatch at write time, or an incoming file while ops are pending) | **Default: automatic merge** (§18.2). The pending ops are replayed by ID onto the file and the result is written, with no prompt. "Just touched" means exactly the items targeted by pending (unwritten) ops; everything else comes from the file. Both pre-merge versions go to history | Snackbar per §9.1 (all kept, all skipped or mixed). Undo writes the file's version back, i.e. "Use file" |
| Same, with **`Ask before merging`** on (Settings, default off), or if the merged result fails validation (regardless of the setting) | Nothing is overwritten. Banner B6 | `launcher.json changed while you were editing.` Actions: **`Use file`** (discard my pending edits and load the file; my version is saved to history) · **`Keep mine`** (the same replay as the automatic merge) |
| Merge (automatic or `Keep mine`) and a target item was deleted in the file | That edit is skipped | Counted in the §9.1 snackbar |
| Merge and the target cell is taken in the file | Placed in the nearest free cell on the same page, else the first free cell, else a new page | — |
| File changed and is invalid | §6 error banner (B1/B2). Editing still works (§4.1) | see §6 |

Both versions always survive in app-private history (Settings → `Restore previous layout`), so no merge or button loses data. The merge replays edits instead of overwriting, so an agent's changes to other items are kept. The content hash, not `revision`, decides what is new: a file with a lower `revision` but different content is still applied.

---

## 5. Reload

- Automatic: polling every **2 s while the home screen is visible**, and immediately on every return to home (`onResume`). A ContentObserver is only a hint that triggers an immediate poll. No polling in the background. Before parsing, the app waits 300 ms and checks the file is stable (handles a sync client mid-write).
- Targets: a change appears within 1 s of pressing Home after the file lands, or within 3 s while the home screen is showing.
- Sibling conflict copies (`launcher*.sync-conflict-*`, `launcher (n).json`) are never read. A dismissible notice names them: `Sync conflict copies found: launcher.sync-conflict-…json. Only launcher.json is used.`
- Manual: long-press empty space → `Reload layout`.
- A reload with an unchanged hash does nothing. A reload never moves the user to another page or closes the drawer unless the open item no longer exists.

---

## 6. Problems: invalid config, schema errors, missing access

Rule: **keep showing the last good layout**, show a **non-blocking banner** at the top of the home screen (below the
status bar, above row 0), and offer a detail view. Apps keep launching. Editing still works (§4.1). At cold start the
app's last working copy is drawn first and replaced when the folder read finishes. With no last working copy, the
built-in default is shown: one empty page, the dock filled via role queries (phone, messages, browser, camera) and all
apps in the drawer.

### 6.1 Banner
- Full-width card, 12 dp margin, amber ▲ icon (error red ■ for access loss), 1–2 lines of text, one or two text buttons, and `×`.
  Colours follow the home theme (light or dark, §12.1); both banner palettes meet 4.5:1 for text and 3:1 for icons.
- `×` collapses it to a small ▲ chip in the top-right corner that reopens it. It stays until the problem is fixed (no auto-dismiss).
  The chip goes in the **notice row** (below), not in a strip of its own.
- **Notice row (#173 L1).** The collapsed chips (this ▲ chip and the §17.4 count chip) share one 48 dp row at the top
  of the page area, and the §1.3 page label moves into that same row while a chip shows: label centred, chips at the
  end. So when the page label is showing, a chip costs **no** grid height. Only when there's no page label (one
  untitled page) does the row take 48 dp from the grid, and only while a chip is up. The chips never float over the
  grid: an overlay would cover the top-end cell's icon and steal its taps. With no chip, the row is gone (or is just the
  page label, as before). The row has a 12 dp end margin like the banner. Each chip keeps its 48 dp touch area inside
  the row, and the page label's touch area stops 8 dp short of the first chip.
  - **Single titled page:** its label isn't tappable (§1.3), so it stays plain text, vertically centred in the 48 dp
    row. The row is taller than the label alone while a chip shows; that's expected.
  - **With a §15 title bar** (it replaces the page label): the notice row is its own 48 dp row **above** the title bar
    and costs grid height while a chip is up. The chips never go inside the bar. If they did, the bar's width, and so its
    fit steps and `warn_titlebar_fit` warnings in `status.json`, would change with consent state. A file's warnings
    must depend only on the file and the phone.
- When fixed (a valid version appears): the banner clears automatically and the snackbar `Layout loaded.` shows.
- TalkBack: announced once when it appears (polite live region).

| ID | Cause | Banner text (exact) | Buttons |
|---|---|---|---|
| **B1** | JSON parse error (syntax, duplicate key, bad encoding, over 2 MiB or too deeply nested, a NUL character) | `Can't read launcher.json. Showing the last working layout.` | `Details` |
| **B2** | Validation errors (schema: wrong type, unknown non-`x-` key, unsupported `type` such as `widget`, missing `schemaVersion`; plus duplicate IDs, overlapping or out-of-range cells, grid outside 2–12) | `launcher.json has 3 problems. Showing the last working layout.` (`1 problem` singular) | `Details` |
| **B3** | Folder access lost or folder gone: the persisted grant is missing, or querying the folder itself fails | `Can't reach your config folder. Showing the last working layout.` | `Reconnect` (re-pick the folder) only, since nothing can be created there (§17 AQ-8) |
| **B4** | Folder readable, no `launcher.json` in it. Never auto-created | `No launcher.json yet.` | `Create from current layout` · `Reconnect` (wrong folder picked, or the sync app hasn't delivered the file yet). Not cleared by our own create alone; it clears when a valid file appears (§17 AQ-8, a) |
| **B5** | Save failed (§4.3) | `Couldn't save your change.` | `Retry` |
| **B5** (size) | The serialized layout would be over 2 MiB, so the writer refuses (§17 Q16). The edit stays on screen, in memory | `Couldn't save your change: launcher.json would be over 2 MB.` | `Retry` (after removing items or `x-` data) |
| **B6** | Conflict (§4.4), only with `Ask before merging` on or when the merged result fails validation | `launcher.json changed while you were editing.` With more than one pending edit: `launcher.json changed while you were editing (2 changes).` | `Use file` · `Keep mine` (only `Use file` if the replayed result fails validation). Edits made while B6 is up join the queue and stay on screen (§17 Q8) |
| **B7** | `schemaVersion` newer than supported | `This file needs a newer Reflow Launcher.` | `Details` |
| **B8** (notice, lowest priority: shown only when no B1–B6 banner is up, and below them) | `schemaVersion` older: migrated in memory, not yet written | `launcher.json uses an older format (v{N}). It will be upgraded on your next change.` | `Upgrade now` (saves the original to `.configlauncher/backup/launcher.v{N}.{timestamp}.json`, then writes through the normal path with the hash check and B6) · `✕` (dismissed for that file hash; it returns only for a different older-format file. The next edit still upgrades, with a backup) |
| — (notice) | Sync conflict copies next to the file (§5) | `Sync conflict copies found: <names>. Only launcher.json is used.` | `×` |
| **B9** (later, §17.4; notice, lowest priority like B8) | A reload raised the number of dashboard widgets waiting for approval | `2 widgets need your OK.` (`1 widget needs your OK.`) | `Review` · `×` (collapses to the count chip) |

`Create from current layout` writes the layout currently on screen (last working copy, or the built-in default) to
`launcher.json`. Unknown packages and unpublished shortcuts are **not** errors (§1.2). Duplicates of the same app twice
on one page or in one folder are logged as warnings only, with no banner. The last load result (ok or errors, hash,
time) is also written to `.configlauncher/status.json`, so an agent can see why its edit was rejected.

### 6.2 Error detail view
Full-screen page, opened from `Details`.

```
┌──────────────────────────────────────┐
│ ←  Layout file problems              │
│ launcher.json · checked 10:42        │
│──────────────────────────────────────│
│ ■ Line 12, column 7                  │
│   Expected "," or "}" after a value. │
│    11 │   "x": 1,                    │
│  ▶ 12 │   "y": 0                     │
│    13 │   "type": "app"              │
│──────────────────────────────────────│
│ ■ Line 30, column 15                 │
│   pages[0].items[3].x must be 0–3    │
│   (the grid has 4 columns).          │
│──────────────────────────────────────│
│ [ Copy errors ]  [ Reload ]          │
│ [ Restore last working version ]     │
└──────────────────────────────────────┘
```

- Each problem: `Line L, column C` (1-based, for parse errors and where the position is known), a plain-language message, the JSON path for validation errors, and a 3-line monospace excerpt with the line marked `▶`. Syntax errors stop at the first error. Schema errors list **all** of them, max 50, then `…and 12 more.`
- `Copy errors`: plain text with all problems and the file name, for pasting to an agent or chat.
- `Reload`: re-read the file now.
- `Restore last working version`: confirm dialog `Replace launcher.json with your last working layout? The current file is saved to .configlauncher/backup/ first.` [`Cancel`] [`Replace`].
- Back (`←`) dismisses the sheet. The banner stays until the file is valid.

### 6.3 Error message wording (examples)

| Problem | Message |
|---|---|
| Syntax | `Expected "," or "}" after a value.` · `Unexpected end of file.` · `Text must be in double quotes.` |
| Range | `pages[0].items[3].x must be 0–3 (the grid has 4 columns).` |
| Overlap | `pages[0].items[3]: cell (2,0) already used by "a-settings".` |
| Duplicate ID | `pages[1].items[0].id "a-chrome" is already used at dock[2].` |
| Unknown key | `pages[0].items[1]: unknown key "actoin". Custom keys must start with x-.` |
| Dock | `dock has 8 items; the maximum is 7.` |
| Dock position | `dock[1] must not have x or y.` |
| Type | `pages[0].items[0].type "widget" isn't supported yet. Use app, shortcut or folder.` |
| Missing | `pages[0].items[4] needs an "id".` |
| Schema version (B7) | `This file uses schemaVersion 2, but this Reflow Launcher understands up to 1. Update the app.` |
| Missing version | `"schemaVersion" is required.` |

---

## 7. First run: choosing the config folder (SAF)

Shown on first launch, before the home screen. Each step is one full screen with one primary button (ARCHITECTURE §4, §8).

1. **Welcome**
   - Title: `Your home screen, as a file`
   - Body: `Reflow Launcher keeps your whole layout in one file, launcher.json. Change it here or in any editor, and both stay in sync.`
   - Button: `Get started`
2. **Pick a folder**
   - Title: `Choose your config folder`
   - Body: `Pick a folder for launcher.json. A folder that a sync app (like Syncthing) or a git app keeps in sync lets you edit it from your computer, with history. Reflow Launcher also keeps a small .configlauncher folder there for status and backups.`
   - Button: `Choose folder` → system picker (`ACTION_OPEN_DOCUMENT_TREE`). Take a persistable read+write grant.
   - Secondary text button under it: `Skip for now` (Q-C1). See **Skip for now** below.
   - Line under the body (folder mode only): `It also adds AGENTS.md, a short guide for AI agents that edit your layout. You can turn this off in Settings.` (§7.1)
   - Picker cancelled → stay on this screen and show a line above the buttons: `No folder chosen. You can skip this and connect one later in Settings.` Both buttons stay.
   - **Folder can't be read** (#82, approved as built): a dialog, because first run has no banner area. Title `Can't read that folder`, body `Nothing was changed. Choose the folder again, or pick another one.` with the reason (e.g. the system error) on the next line in parentheses, buttons `Choose folder` (primary, reopens the picker) · `Cancel` (back to step 2, where `Skip for now` is still available). Nothing in the folder is written or overwritten.
   - **Cloud folder** (the picked folder's provider isn't local storage, `com.android.externalstorage.documents`): a soft warning before continuing: `Cloud folders can take a while to sync. A Syncthing or git folder works best.` Buttons: `Use anyway` · `Choose another folder`. Not blocked (§17 Q15). `Choose another folder` (reopens the picker) is approved as written (§18.4).
3. **Folder result** (the same `MoveDialog` as **Moving to a folder later** below, string ids `move_*`)
   - **Contains a valid `launcher.json`:** dialog title `This folder already has a launcher.json.`, body `It has 3 pages and 24 items. If you replace it, the folder's file is first copied to .configlauncher/backup/.` Buttons, left to right: `Use the folder's layout` · `Replace it with mine`. On first run, "mine" is the starter layout, so `Replace it with mine` overwrites the folder's file with it (after the backup).
   - **Contains an invalid `launcher.json`:** the same title, body `It has problems:` with up to three `• <problem>` lines, then `If you replace it, it is first copied to .configlauncher/backup/.` Buttons, left to right: `Cancel` · `Replace it with mine` (an invalid folder file is never adopted).
   - **No file:** no dialog. The starter layout is written there (one write; choosing the folder is the explicit create) and the folder becomes the source. The starter is the built-in default: one empty page, a dock with phone, messages, browser and camera when they can be found, every other app in the drawer (no `unsorted` key).
   - Shown under all three: `When you edit on your phone, launcher.json is rewritten in a standard format. Comments aren't supported; use "x-note" keys for notes.`
4. **Make it your home app**
   - Title: `Set as home app`
   - Body: `To use Reflow Launcher when you press Home, set it as your default home app. Shortcuts only work once it's your home app.`
   - Button: `Set as home app` → `RoleManager.createRequestRoleIntent(ROLE_HOME)`. Secondary: `Not now`.
   - If declined: the app still works as a normal app, minus shortcuts, which show dimmed with `Set as Home to use shortcuts`. Settings shows `Not your home app` with a `Set as home app` button.
5. Land on the home screen. One-time hint chip: `Long-press empty space to edit your layout.` (dismiss ×, never shown again).

**Skip for now (app-only storage, Q-C1):**
- `Skip for now` → a confirm sheet (UX addition): title `Use without a folder?`, body `Your layout will be kept only on this phone. You can't edit it from your computer until you choose a folder in Settings.` Buttons: `Skip for now` · `Choose folder`.
- Then go straight to step 4 with the starter layout (as in step 3, "No file").
- In app-only mode the layout lives in an app-private `launcher.json` (§18.2). Everything on the phone works the same: edits, one gesture = one write, validation, history (10), Restore previous layout. The `.configlauncher/` files exist but stay app-private. Changes are detected without polling. B3/B4 never show; B5 can (storage full). Sync-conflict notices don't apply. Outside editing is only possible via `adb` on debug builds.
- **Reminder (unobtrusive):**
  - Settings → `Config folder` shows `Layout stored on this phone only` with `Choose folder` (§18.2).
  - The home menu (long-press empty space) gets an extra item: `Choose folder`.
  - One hint chip on home, **shown once**, 7 days after skipping (or on the 10th phone edit, whichever comes first): `Your layout is only on this phone. Choose a folder to edit it from your computer.` [`Choose folder`] [×]. Dismissed forever either way. No notifications, no banners, no repeat nags.
- **Moving to a folder later** (Settings → `Choose folder` → picker → cloud-folder warning as in step 2 → result, §18.2):
  - **Folder has no `launcher.json`:** the current layout is written there (one write; choosing the folder is the explicit create), and the folder becomes the source.
  - **Folder has a valid `launcher.json`:** dialog `This folder already has a launcher.json.` Buttons: `Use the folder's layout` (the app-private file is kept as a history entry) · `Replace it with mine` (the folder file is copied to `.configlauncher/backup/` first).
  - **Folder has an invalid `launcher.json`:** the same dialog, with the problems listed (up to three) and the buttons `Cancel` · `Replace it with mine` (left to right). The folder's file is never adopted.
  - After connecting: snackbar `Connected to <folder name>.` and normal folder mode from then on (polling, banners, `status.json`). The app-private copy becomes the usual last-good copy.
- The app-private file isn't deleted. **Settings → `Use phone storage`** switches back from a folder: it copies the current layout into the app-private file and releases the folder grant.

**Lost access or missing file (B3/B4):**
- `Reconnect` reopens the picker. Picking a folder with a valid file loads it. Picking one without a file offers `Create from current layout`, which uses what's on screen now (not the starter).
- Lost access is detected on every start (persisted grants are checked), on resume, and on any failed read or write.

---

### 7.1 AGENTS.md in the config folder (#96)
- When a folder is chosen or connected, with the setting on, the app writes `AGENTS.md` (the bundled guide) next to `launcher.json`. It never touches an `AGENTS.md` the user edited, and it never recreates one the user deleted.
- **Setting:** `Agent instructions (AGENTS.md)`, a switch, default **on** (interim: a checkbox in the ⋮ menu, §14 R10). Off: nothing is written. Existing files are left alone.
- **Action** in the ⋮ menu (folder mode only):
  - No `AGENTS.md` in the folder: `Add agent instructions`. Writes the current version.
  - `AGENTS.md` present: `Update agent instructions` (replaces `Add agent instructions again`).
    - The file is unchanged since the app wrote it (its hash matches a shipped version): replaced silently, then the snackbar `Agent instructions updated.`
    - The user edited it (any other content): confirm `Replace your AGENTS.md?` / `Your edits will be saved to .configlauncher/backup/.` [`Cancel`] [`Replace`]. Replace copies the old file to `.configlauncher/backup/AGENTS.<timestamp>.md`, then writes the new one. If the backup can't be written, the file is left alone and a long toast explains why. When the storage app hides `.configlauncher`: `Can't replace AGENTS.md because the storage app hides .configlauncher. To fix it, choose the folder again from internal storage.` Any other backup failure: `Can't replace AGENTS.md because a backup of your edits couldn't be saved. Your file wasn't changed.`
- **App-only mode:** the setting, the action and the first-run line are hidden.
- `AGENTS.md` is written with the same temp, verify and restore path as `launcher.json`.

### 7.2 apps.json (#72)
`.configlauncher/apps.json` lists every launchable app the drawer shows (`package`, `activity`, `label`, `profile`,
`installTime`), rewritten when apps are installed, removed or changed, and when the settings below or the hidden list
change. Agents use it to place apps by their real package and activity. Work apps are listed only when **Include work
apps in config** is on. Apps in `drawer.hidden` are left out unless **Include hidden apps in apps.json** is on.
- **Setting:** `Include hidden apps in apps.json`, a switch, default **off** (interim: a checkbox in the ⋮ menu).
  Description (TalkBack now; helper line in Settings later): `apps.json lists your installed apps for agents. Apps hidden from the drawer are left out unless this is on.`
  String ids: `menu_include_hidden_apps`, `menu_include_hidden_apps_desc`.
- Toggling the setting, or changing `drawer.hidden`, rewrites `apps.json` silently (no snackbar).
- **App-only mode:** not written (no folder sidecars), and the setting is hidden.

## 8. Settings (MVP, minimal)

MVP vs later and the interim ⋮ menu: see §14.

| Setting | Spec |
|---|---|
| `Config folder` | Folder name and last load time, `Change folder`, `Reload layout`, `Use phone storage`. In app-only mode: `Layout stored on this phone only` and `Choose folder` (§7) |
| `Ask before merging` | Switch, default **off**. Off: conflicts merge automatically (§4.4). On: B6 asks `Use file` / `Keep mine` |
| `Open keyboard with drawer` | Switch, default **on**. Off: the drawer opens without focusing search (§2) |
| `Restore previous layout` | Lists the app-private history (last 10, confirmed by Christopher, Q-C6; newest first, with time). Picking one writes it to `launcher.json` (or the app-private layout in app-only mode) like any edit (hash check, safe write) |
| `Include work apps in config` | Switch, default **off**. Off: work apps show in the drawer with the badge but can't be placed, and nothing new about them is written. Work items already in the file stay, greyed, with the hint in §1.2. Turning it on makes them live without a write (§17 Q12) |
| `Hidden apps` | The packages in `drawer.hidden`, each with `Unhide` (one write) |
| `Include hidden apps in apps.json` | Switch, default **off**. Off: apps in `drawer.hidden` are left out of `.configlauncher/apps.json`. On: they are listed. Rewrites `apps.json` silently when toggled or when the hidden list changes (§7.2). Hidden in app-only mode |
| `Label backdrop` | Switch, default **off**. A rounded 60 % black scrim behind home labels for busy wallpapers (§1.1). Stored in app settings (SharedPreferences) |
| `Home app` | Status + `Set as home app` |
| `Grid` | Columns/rows pickers (3–6 × 4–7). They write `grid` like any edit. Shrinking that would push items off-grid is refused with `Move apps out of the last column first.` |
| `About` | Version and licenses. No Kvaesitso code is copied (ARCHITECTURE §13). **Interim (R11):** a `Version <versionName>` line at the bottom of the ⋮ menu; licenses later |

---

## 9. Feedback summary (snackbars and toasts)

| When | Text |
|---|---|
| External reload (also when a drag is cancelled while a new file is waiting, §17 Q6) | `Layout updated from launcher.json.` |
| Backup copy couldn't be updated (app storage full; the folder write succeeded). One time, retried on the next load or write (§17 Q4) | `Couldn't update the backup copy (phone storage full).` |
| Work item tap while the opt-in is off | `Turn on "Include work apps in config" to use this.` |
| Problem fixed | `Layout loaded.` |
| Dimmed item tap | Hint sheet (§1.1): `Not installed` / `Shortcut no longer available` / `Work apps are paused` / `Set as Home to use shortcuts`, with [`Remove from home`] |
| First edit while the file is invalid | `Your broken launcher.json was saved to .configlauncher/broken/.` |
| Merge results (kept and skipped changes, folder skips) | See §9.1 |
| Work app drag refused | `Turn on "Include work apps in config" in Settings to place work apps.` |
| Removed from home | `Removed <Label> from home.` [`Undo`] (Undo = a second write restoring it) |
| Hidden | `<Label> hidden from the app list.` [`Undo`] |

---

### 9.1 Merge snackbar (automatic merge and `Keep mine`)
One snackbar per merge, never two. It leads with what happened, then gives counts. `k` = changes kept, `s` = changes skipped
(an edit whose item was removed in the file; a folder that wasn't recreated counts as one skipped change).

| Case | Text (exact) | Undo |
|---|---|---|
| All kept, k = 1 | `Layout updated from launcher.json. Kept your change.` | Yes |
| All kept, k ≥ 2 | `Layout updated from launcher.json. Kept your 2 changes.` | Yes |
| Mixed, 1/1 | `Layout updated from launcher.json. Kept 1 change, skipped 1.` | Yes |
| Mixed, n/1 | `Layout updated from launcher.json. Kept 3 changes, skipped 1.` | Yes |
| Mixed, 1/n | `Layout updated from launcher.json. Kept 1 change, skipped 3.` | Yes |
| Mixed, n/n | `Layout updated from launcher.json. Kept 2 changes, skipped 2.` (61 characters) | Yes |
| All skipped, s = 1, and it's a regular edit | `1 change skipped because the item was removed in the file.` | No |
| All skipped, s ≥ 2 | `2 changes skipped because the items were removed in the file.` | No |
| All skipped, s = 1, and it's a folder with one member left (§17 Q9) | `Folder "<Label>" wasn't recreated because its other apps were removed or moved in the file. "<App>" was placed on its own.` | No |
| All skipped, s = 1, and it's a folder with no members left | `Folder "<Label>" wasn't recreated because its apps were removed or moved in the file.` | No |

Rules:
- **Folder message:** shown only when the folder is the *only* change and it was skipped. In every other case it's folded into the counts (one folder = one skipped change). The full story is in history.
- **Undo** (automatic merge only) restores the file's version as it arrived, i.e. "Use file" (§18.2), with Sprite's safety rule: if the file changed again since the merge, only the items the merge touched are reverted. Skipped edits stay skipped either way. **All-skipped merges have no Undo**, because nothing of yours was written and the screen already shows the file's version. The pre-merge phone layout stays in `Restore previous layout`.
- **`Keep mine`** (B6) uses the same table, minus Undo, because the user has just chosen. All kept shows nothing extra.
- Snackbar duration: 10 s when it has Undo (the §18.2 Undo window), 6 s without.
- **TalkBack** announces the full sentence, not the short form. Mixed: `Layout updated from launcher.json. Kept 2 changes. Skipped 2 changes because their items were removed or moved in the file.` The Undo action is exposed as the snackbar's action and announced by the system (`Undo, button`). All-kept and all-skipped announce the visible text.
- **Android resources** (no hard-coded English in Kotlin):
  ```xml
  <string name="merge_updated">Layout updated from launcher.json.</string>
  <plurals name="merge_kept_all">
      <item quantity="one">Kept your change.</item>
      <item quantity="other">Kept your %d changes.</item>
  </plurals>
  <!-- Mixed: %1$s = merge_updated, %2$s = merge_kept_part, %3$s = merge_skipped_part -->
  <string name="merge_mixed">%1$s %2$s, %3$s.</string>
  <plurals name="merge_kept_part">
      <item quantity="one">Kept %d change</item>
      <item quantity="other">Kept %d changes</item>
  </plurals>
  <plurals name="merge_skipped_part">
      <item quantity="one">skipped %d</item>
      <item quantity="other">skipped %d</item>
  </plurals>
  <plurals name="merge_skipped_all">
      <item quantity="one">%d change skipped because the item was removed in the file.</item>
      <item quantity="other">%d changes skipped because the items were removed in the file.</item>
  </plurals>
  <plurals name="merge_skipped_a11y">
      <item quantity="one">Skipped %d change because its item was removed or moved in the file.</item>
      <item quantity="other">Skipped %d changes because their items were removed or moved in the file.</item>
  </plurals>
  <string name="merge_folder_one_left">Folder "%1$s" wasn't recreated because its other apps were removed or moved in the file. "%2$s" was placed on its own.</string>
  <string name="merge_folder_none_left">Folder "%1$s" wasn't recreated because its apps were removed or moved in the file.</string>
  <!-- TalkBack long form: %1$s = merge_updated, %2$s = merge_kept_part, %3$s = merge_skipped_a11y -->
  <string name="merge_mixed_a11y">%1$s %2$s. %3$s</string>
  <string name="merge_undo">Undo</string>
  ```
  `merge_mixed` is `merge_updated` + `merge_kept_part` + `merge_skipped_part`. Always pass the count as the plurals quantity *and* the format argument (`getQuantityString(id, n, n)`).

## 10. Copy style guide

- Plain, calm, short. Sentence case. Second person only when needed ("your layout").
- Always name the file exactly: `launcher.json`, in code style where possible.
- Say **layout**, **config folder** (the architecture's and Settings' name for the picked folder), **app list** or
  **drawer**, and **home screen**. Avoid "URI", "SAF", "schema" (except the `schemaVersion` messages), "JSON path" in
  body text (paths appear only inside error messages). File and folder names are exact: `launcher.json`, `.configlauncher/`.
- Errors say what happened + what still works + what to do: `Can't read launcher.json. Showing the last working layout.`
- No exclamation marks, no "Oops", no blame.
- Line and column are 1-based and always written `Line 12, column 7`.
- Buttons are verbs: `Choose folder`, `Reconnect`, `Retry`, `Use file`, `Keep mine`, `Done`.
- All strings in `strings.xml`, with plurals via `<plurals>` (`1 problem` / `3 problems`).

---

## 11. Later: reviewing an agent's proposed change (NOT in the MVP)

For a future exported intent or a companion CLI (ARCHITECTURE §12 Later: "propose-and-approve diffs for on-device agents"; spike §3 option 3, Mouture-style).
The MVP doesn't need it: an agent edits the synced file directly, and the normal reload and errors apply.

- The agent submits a full proposed `launcher.json` (or a patch), plus a short `summary`.
- A notification: `<Agent> suggests a layout change.` Tap → **Review** screen:
  - Header: the summary text, the agent name, the time.
  - **Visual diff:** home preview with added (green +), moved (blue →) and removed (red −) items, page by page.
  - Toggle `Show JSON diff`: a unified diff, monospace, with +/− lines.
  - Validation runs first. An invalid proposal shows its problems (§6.2 format) and only `Reject`.
  - Buttons: **`Apply`** (a normal write: hash check, safe write, history snapshot, `revision` + 1) · **`Reject`** (nothing written; the agent is told `rejected`).
- If the file's hash changed since the proposal was made: `This suggestion is based on an older layout.` → only `Reject` or `Review again` (rebase is the agent's job).
- Never auto-apply. No allow-list of "trusted" agents in v1 of this feature.

---

## 12. Accessibility

| Area | Spec |
|---|---|
| TalkBack labels | App: `<Label>`. Work app: `<Label>, work`. Dimmed: `<Label>, not installed` (or `, shortcut unavailable` / `, work apps paused`). Folder: `<Label> folder, 5 apps`. Dock item: `<Label>, dock`. Empty cell in edit mode: `Empty, column 2, row 3`. Page indicator: `Page 2 of 3` |
| Actions | Every drag action also has custom accessibility actions on the item (`Move to…` with a page/row/column picker, `Add to folder…`, `Move to dock`, `Remove from home`, `Hide`), so the layout is fully editable without drag. Each is one write. `Add to folder…` is added in the same PR that builds dropping onto a folder |
| Edit mode | Announce `Editing layout. Double-tap Done when finished.` Focus order: top bar, then grid in reading order, then dock. With a dock rail (§1.5): the rail head (`Done`, `⋮`), then the grid, then the rail's dock items top to bottom |
| Banners | Polite live region, announced once. Buttons are focusable. The error detail view reads as a list of problems |
| Touch targets | ≥ **48 × 48 dp** for everything (cells 64 × 80 dp, dock slots 64 dp, rail slots 64 dp shrinking to 48 dp, chip ≥ 48 dp hit area, banner buttons 48 dp tall). **Exception:** [Short-pane grid hit targets](#short-pane-grid-hit-targets) below |
| Font scaling | Labels and text use sp and follow the system font size up to 200 %. Grid labels stay 1 line and ellipsize; at ≥ 150 % labels may be hidden on the home grid (still spoken by TalkBack) if cells can't fit them. **A label is shown whole or not at all, for any reason** (font scale, a banner, B9, the notice row, a small phone): when a cell is shorter than icon + full label line (even after the icon steps down to 48 dp, §1.5 icon ladder), the label is hidden, never cut through the letters (#173, 320 dp). Hidden labels are still spoken by TalkBack. The drawer always shows labels (wrapping to 2 lines). Banners and settings wrap, never truncate |
| Contrast | Text in app UI (drawer, settings, banners, detail view) ≥ 4.5:1 and icons/controls ≥ 3:1, in light and dark (the home theme, §12.1: follows the system unless `launcher.json` overrides it; no dynamic colour in this release). Home labels over wallpaper: white text with a 1 dp 50 % black shadow. With `Label backdrop` on, the 60 % black scrim is added (§1.1). Over a pure white wallpaper, white text on that scrim alone measures 5.7:1 (WCAG, worst case), so it meets 4.5:1 on any wallpaper |
| Reduced motion | Respect `Settings.Global.ANIMATOR_DURATION_SCALE == 0` and "Remove animations": no page-slide spring, folder open as a fade, no shake (use a red outline), no jiggle ever |
| Colour | Status is never colour-only: ▲ warning / ■ error glyphs, dimmed tiles also say "not installed" to TalkBack |

<a id="short-pane-grid-hit-targets"></a>
**Short-pane grid hit targets** (scoped exception to the 48 × 48 floor; §1.5 step 4). In a short multi-window pane
where the file's `rows × 48 dp` cannot fit in the measured page column after chrome (title bar, page dots, safeDrawing
insets; e.g. Grace on #201 @ 686e98d: 800 × 312 dp, density 160, 5-row file → `pitchH` ≈ 39 dp), **rows are never
dropped** (Option B). The rule is **behaviour-based**, not a ban on overlapping hit bounds:

- Every point inside a tile's **visible** area activates **that** tile.
- No tap in one tile's visible area may reach another tile (or the title bar).
- Overlapping hit bounds in the accessibility tree are **allowed only where the visible tile wins** (the tile you see
  is the tile you hit). At 686e98d, hit areas still grow down ~9 dp; in that band the lower, visible row wins, and the
  bottom row's extra band only covers empty space above the dots — that passes. Growing into the title bar so `{page}`
  drops under 48 does **not**.

The **title bar keeps its ≥ 48 dp** `{page}` target. `pitchH` floor for this exception is **32 dp** (WCAG 2.2 AA's
minimum target size is 24 CSS px; 32 dp is the launcher floor above that). Below 32, L16 fails; do **not** write a
window-metrics fit warning (Q-A12). Phone-landscape and other windows that still clear `rows × 48` keep the normal
48 × 48 whole-cell rule. Reclaiming chrome so 48 dp targets return on short panes is a follow-up (dots into the title
bar, text-only title bar, etc.). Tidying a11y-tree bound overlap for TalkBack explore-by-touch is part of that
follow-up (#208), not a G3 blocker.

### 12.1 Home theme: light and dark (Q-T6)
**Christopher (Q-T6):** home follows the phone's **system light/dark setting** by default, and `launcher.json` can
override it. Everything the launcher draws follows the **home theme**: menus, sheets, dialogs, banners and chips,
snackbars, the drawer, folders, the page list, Settings, the error detail view and first run. Home labels over the
wallpaper don't change: they stay white with the label shadow (and the 60 % scrim with `Label backdrop` on, §1.1), because
the wallpaper doesn't change with the theme. Wallpaper (dynamic) colours aren't used in this release (Q-T7).

**Override (confirmed by Archimedes, Q-A10):** an optional **top-level** `"theme"` key (not nested), with `"system"`
(default, also when the key is absent), `"light"` or `"dark"`. `"dynamic"` is reserved for Q-T7 and **not accepted
yet**. It stays on **schemaVersion 1**, with no feature level. It's in the synced file, so it applies on every device
that reads it. There's no phone-side Settings row for it in this release.
- **`validate.py` / CI:** a non-string or unknown value is an error: `theme must be system, light or dark.`
- **Phone:** a non-string value (`"theme": 1`) is a normal validation error (B2, last good layout kept) with the same
  message. An **unknown string** (`"dynamic"`, a typo) does **not** reject the file: home follows the system setting,
  and `status.json` gets the warning `warn_theme_value` (Warnings list too, no banner or snackbar):
  `theme "dynamic" isn't supported by this Reflow Launcher, so home follows the system setting. Update the app, or
  check for a typo.`
- **Caveat:** builds from before `theme` existed have strict root keys, so they reject a file that has it (B2). That's
  acceptable pre-release.

**Live switching.** A system light/dark change, or a reload that changes `theme`, restyles everything in place: **no
restart, no recreate, no flash**. Open sheets, the drawer and edit mode stay open, and the scroll position and focus are
kept (the activity handles `uiMode` itself and recomposes). With reduced motion the swap is instant; otherwise a 150 ms
cross-fade. The contrast checks re-run on the switch (§15).

**Palettes.** Dark is the **current** palette (Material 3 baseline dark, `HomeTheme`, #153), unchanged. Light is
new: Material 3 baseline light, plus the banner colours below. Ratios are WCAG 2.x, computed as in `tools/contrast.py`.
Text needs **4.5:1**, icons, outlines and controls **3:1**.

| Role | Dark (current) | Ratio | Light (new) | Ratio |
|---|---|---|---|---|
| Surface (drawer, Settings, detail view, first run) | `#141218` | | `#FEF7FF` | |
| On-surface text | `#E6E0E9` on surface | 14.35 | `#1D1B20` on surface | 16.23 |
| Secondary text (`onSurfaceVariant`) | `#CAC4D0` on surface | 10.91 | `#49454F` on surface | 8.88 |
| Menu / long-press sheet (`surfaceContainer`) | `#211F26` | | `#F3EDF7` | |
| Menu text / secondary | `#E6E0E9` / `#CAC4D0` | 12.57 / 9.56 | `#1D1B20` / `#49454F` | 14.85 / 8.13 |
| Dialog, folder card, prompt sheet (`surfaceContainerHigh`) | `#2B2930` | | `#ECE6F0` | |
| Dialog text / secondary | `#E6E0E9` / `#CAC4D0` | 11.08 / 8.42 | `#1D1B20` / `#49454F` | 13.94 / 7.63 |
| Dialog buttons (`primary`) on the dialog | `#D0BCFF` | 8.42 | `#6750A4` | 5.26 |
| Outline (text fields, checkboxes, dashed consent tile) on dialog / on surface | `#938F99` | 4.53 / 5.87 | `#79747E` | 3.72 / 4.33 |
| Snackbar (`inverseSurface`, so it's light in dark and dark in light; not swapped) text / action | `#322F35` / `#6750A4` on `#E6E0E9` | 10.17 / 4.97 | `#F5EFF7` / `#D0BCFF` on `#322F35` | 11.65 / 7.73 |
| Top-row `Apps`, `⋮`, `Done` (on the wallpaper, #182) | white with the home-label shadow (1 dp, 50 % black), plus the 60 % scrim when `Label backdrop` is on (§1.1) | as labels | same as dark: the wallpaper doesn't change with the theme | as labels |
| Scrim behind folders and dialogs | black 50 % | | black 50 % (same: it dims the wallpaper either way) | |
| Banner, warning (B1, B2, B4–B9) | `#4A3B00` | | `#FFF0C2` | |
| Warning banner text / ▲ icon / buttons | `#FFFFFF` / `#FFC400` / `#D0BCFF` | 10.96 / 6.86 / 6.43 | `#3D2E00` / `#7A5900` / `#5C4300` | 11.64 / 5.68 / 8.19 |
| Banner, error (B3, invalid config) | `#5C1F1F` | | `#FFDAD6` | |
| Error banner title / detail lines / hint / ■ icon / buttons | `#FFFFFF` / `#FFCDD2` / `#CAC4D0` / `#FF8A80` / `#D0BCFF` | 12.57 / 8.93 / 7.37 / 5.51 / 7.37 | `#410002` / `#8C1D18` / `#49454F` / `#B3261E` / `#8C1D18` | 13.26 / 7.05 / 7.23 / 5.06 / 7.05 |

Every pair passes. The tightest are dark outline on a dialog (4.53:1) and light outline on a dialog (3.72:1), both
above the 3:1 needed for controls. Status is never colour-only in either theme (▲ / ■ glyphs). The error banner's hint
line uses `onSurfaceVariant` (`#CAC4D0`) in dark, replacing `LightGray`, so both themes take every banner colour from
this table.

---

## 13. Build checklist (Sprite)

- [ ] Home: pager + grid (`grid.columns/rows`, default 4 × 5, file allows 2–12) + dock (0–7), sizes from §1.1, wallpaper through.
- [ ] Large screens (§1.5): window size classes from the current window; the file's columns × rows on every window; cell pitch fills the page area for the active orientation (width ÷ columns, height ÷ rows; no cap on the pitch; Compact keeps its 8 dp pad), and cell metrics ignore the keyboard; 56 dp icons with the icon ladder (48 dp before hiding labels; step 4 touch-floor on Compact-height + rail); the title-bar fit check at load only, against a portrait bar at `smallestScreenWidthDp`, never wired to window metrics (§15, Q-A12); dock rail on the end edge at ≥ 1.4 : 1 or height < 480 dp, with `Apps`/`⋮` at its head; bottom dock on the open fold; half-folded or dual-screen (`isSeparating`) = home in one half, no home content across the hinge (overlays: #226); page restored by `id`; a drag cancelled on a window change; nothing written on rotate/fold/resize; placement scans use the file's grid; focus order and RTL as in §1.5. Checks L1–L16 in test-plan.md §20 (L16 = phone-land touch floor). dev8 builds the defaults only and still rejects any override key (O0); the config overrides after dev8 follow [`docs/design/layout-overrides.md`](design/layout-overrides.md) (Q-A11, slices O1–O6 / checks O9–O13).
- [ ] Dimmed tiles and reconciliation (§1.2): not installed, unpublished shortcut, paused work apps, activity fallback, unplaced apps in the drawer only (`page` not offered in Settings), private space never placed. Never auto-delete.
- [ ] Item sheet shows the real app name and package. Strip bidi and zero-width characters from labels at render.
- [ ] Drawer: search (§2 match rules, focused with the keyboard up; TalkBack and hardware-keyboard rules, Back hides the keyboard first, `Open keyboard with drawer` setting), `drawer.sort` (label or installTime), `drawer.rules` groups, hidden apps section (package names), work tab.
- [ ] Folders: `label`, create/rename/add/remove/delete rules (§3), open card, max 48.
- [ ] Edit mode: entry/exit, outlines, drag targets (§4.2), no reflow, 30 s idle exit, **allowed while invalid** with the broken-copy snackbar, work-app refusal when the opt-in is off.
- [ ] Write path (§4.3): ID-based ops → 750 ms debounce (never mid-drag) → hash check → canonical serialize (`x-` keys kept) → temp write + verify → `"wt"` write + verify → restore on failure → remember hash, history (10). B5 on failure.
- [ ] Conflict (§4.4): hold during drag, automatic merge with the §9.1 snackbar (kept / skipped / mixed, Undo only when something was kept) by default, B6 `Use file` / `Keep mine` only with `Ask before merging` or a failed merge (replay by ID, skipped-op snackbar with Undo, nearest free cell).
- [ ] Reload (§5): 2 s poll while visible + immediate on resume, ContentObserver as a hint, 300 ms stability check, hash decides, no page jump, sync-conflict notice.
- [ ] Banners B1–B8 (§6.1), collapse chip, live region, auto-clear. Detail view (§6.2) with 1-based line/column, paths and excerpts; Copy errors; Restore with confirmation (backup to `.configlauncher/backup/`).
- [ ] First run (§7) with exact copy, `Skip for now` (app-private source, Choose folder later, Use phone storage, one-time reminder), persistable grant, three folder outcomes, format note, home role request (RoleManager), one-time hint.
- [ ] Settings (§8): Config folder (incl. Choose folder / Use phone storage), Ask before merging, Restore previous layout, Include work apps in config, Hidden apps, Label backdrop, Open keyboard with drawer, Home app, Grid, About.
- [ ] Snackbars (§9) with Undo where listed.
- [ ] Accessibility (§12): labels, custom actions for every drag action, 48 dp targets (Short-pane grid hit targets exception on short multi-window panes), font scaling, reduced motion.
- [ ] All copy in `strings.xml` with plurals.
- [ ] Manual device check (#93): with TalkBack on, opening the Pages sheet puts focus on the current row, announced as selected (`Selected, Home, page 1 of 3`). Hint: a `FocusRequester` on the current row, requested after the sheet settles (`sheetState.currentValue == Expanded`), plus `Modifier.semantics { selected = true }` on that row.
- [ ] Manual tests: edit the file on a PC via Syncthing while the phone is on home, in edit mode, and mid-drag. Corrupt the file, then edit on the phone (broken copy). Revoke access in system settings. Delete the file. Newer `schemaVersion`. Font 200 %. TalkBack-only layout edit.

---

## 14. Rulings on Sprite's #53 build (#59, #60, #62, #63)

| # | Topic | Ruling | Sprite | Scope |
|---|---|---|---|---|
| R1 | Folder item sheet | Confirmed: header `Folder, 5 apps` (`Folder, 1 app`), actions `Edit layout`, `Remove from home`. No `App info` | — | MVP |
| R2 | Not-installed item sheet (long-press) | Confirmed: header `Not installed · <package>`, actions `Edit layout`, `Remove from home`, no `App info`. A **tap** still opens the dimmed-item hint sheet (§1.1) | — | MVP |
| R3 | `Remove from home` on a folder | Removes the folder and its items **from home only**. The apps stay installed and in the drawer (the drawer always lists every app). No confirm dialog. Instead: one write plus snackbar `Removed folder "<Label>" from home.` [`Undo`] (Undo = a second write restoring the folder with its items and position). TalkBack: the same text. If Undo can't restore because all pages are full: `Couldn't restore "<Label>": all 20 pages are full.` (TalkBack: the same text) | Add the snackbar with Undo | MVP |
| R4 | Home key in edit mode | **Change:** Home leaves edit mode (as §4.1 says), after flushing pending writes, and goes to page 1 | Handle Home in edit mode | MVP |
| R5 | Empty pages | **Change:** leaving edit mode deletes empty pages (as §4.2 says), never the last page. Folded into the same write as the last edit, or one write if there were no edits | Implement | MVP |
| R6 | Home menu only on empty cells | Confirmed. Menu: `Edit layout`, `Wallpaper`, `Reload layout`, `Settings` (+ `Choose folder` in app-only mode). `Wallpaper` (#63) opens the system wallpaper picker and is confirmed | — | MVP |
| R7 | Drag out of the drawer | **Later.** MVP uses `Add to home`. ux.md §2 updated | — | Later |
| R8 | Unhide | **Change (interim):** drawer ⋮ → `Hidden apps` opens a sheet titled `Hidden apps`, listing each hidden app (icon, label, package) with `Unhide` (one write). Empty: `No hidden apps.` The `Hide` snackbar `<Label> hidden from the app list.` gets [`Undo`]. Moves to Settings → Hidden apps when Settings exists | Add the interim sheet, the empty state and the Hide snackbar with Undo | MVP |
| R9 | New pages from `Add to home` | Confirmed: id `page-N` (lowest unused N), no `title`, max 20 pages. **Change the full copy** from `No room on home. Remove a page first.` to `No room on home: all 20 pages are full.` | Change `home_full` | MVP |
| R10 | No Settings screen; ⋮ menu holds folder and home-app items | **Acceptable interim**, but use the doc's names: `Choose folder` (not `Pick config folder…`), `Reload layout` (not `Reload launcher.json`), `Set as home app`, `Hidden apps`. Until the screen exists, the home menu's `Settings` opens the same ⋮ menu | Rename `menu_pick_folder` → `Choose folder`, `menu_reload` → `Reload layout`; route home-menu `Settings` to the ⋮ menu | MVP interim |
| R11 | Which Settings are MVP | **MVP:** Config folder (Choose folder / Use phone storage / Reload layout), Home app, Hidden apps, Include hidden apps in apps.json (§7.2), Ask before merging, Open keyboard with drawer, Label backdrop, Include work apps in config (only shown if a work profile exists), Agent instructions (AGENTS.md), Restore previous layout. **Later:** Grid (edit the file), About (version only in the ⋮ menu is fine) | — | — |

## 15. Config-driven title bar (#79, later, not v1-gating)
UX side of Archimedes' design in [`docs/design/title-bar.md`](design/title-bar.md) (#81), which decides the architecture and schema.
The bar is the first element in the general `elements[]` model. The three-slot bar below is the **default preset** the
phone offers. The file can go further (templates, styling, per-page overrides), and the phone keeps whatever it can't
edit verbatim.

**Default preset (what the phone writes).** Off by default. When off, or with no `titleBar` element, the §1.3 page label
shows. Turning it on writes `{ "id": "t-main", "type": "titleBar", "anchor": "top", "content": { "slots": { "center": "{page}" } } }`.
The slot picker (start, center, end) offers `Page title` (`{page}`), `Clock` (`{time}`), `Date` (`{date}`) and `None`.
- **Custom slots (Q-T1):** if a slot holds anything else (e.g. `{date:EEE d MMM}` or literal text), the picker shows a
  read-only, selected row `Custom (set in the file)` with the raw template underneath in monospace. Picking another choice
  replaces it (one write; history keeps the old version), with the inline note `Picking another option replaces it.`
- The phone edits only on/off and the preset. Style, overrides (`pages[].overrides[<elementId>]`) and templates are
  file-only and never edited on the phone in this release.

**Rulings from #81 that the UX follows.** Top-level element by default; per-page overrides only in the file. No
schemaVersion 2: an unknown element type, or one whose `requires` is above the launcher's feature level, is **skipped with
a warning** and kept in the file. Unknown keys inside a known type are still errors (B2). `backdrop: "auto"` (default)
follows the device's `Label backdrop` setting; an explicit `none`, `scrim` or custom backdrop in the file wins.

**Layout and size.** One line. **Clock and date take priority**: a slot holding only `{time}` / `{date}` keeps its
full width whenever the bar fits, and only the overflow ladder below may shorten the date. **The clock never shortens
or truncates.** The centre gets the remaining width: **at least 50 % when the sides leave that much**,
centred. When fixed sides leave less, centring is given up and the centre takes what's left between them, ellipsizing
at the end (the `{page}` slot doesn't go below 32 dp, so its ▾ and tap target stay; #152. Only step 1 of the overflow ladder below takes its visible width under that, to 24 dp, and step 1 also sets its touch area). Other side slots ellipsize
before the centre does. Adjacent **non-empty** slots always have an **8 dp minimum gap** between them, reserved before
the text is laid out (like the ▾ width), so text never runs together (`11:20 AM` `Very…`); an empty slot takes no gap. **Default size is `small`, 14 sp (Q-T3)**: it matches
the §1.3 page label and status-bar text, and at 200 % font (28 sp) it still fits one line and costs one grid row at most
on small phones, where 18 sp (36 sp at 200 %) would push rows below the 64 × 80 dp minimum. The bar takes its height
from size + padding, and grid rows share the rest. Never overlaps icons.

**Overflow ladder (narrow phones, #149).** The rules above can't always hold. On a second test phone at 320 dp wide, with
large text and the One UI font, a long date is about 200 dp, the clock about 75 dp and `{page}` 32 dp, plus two 8 dp
gaps, in a bar of about 285 dp. When the clock, the date, the `{page}` minimum and the gaps don't fit (other side text
has already ellipsized), the phone applies these steps **in order and stops at the first one that fits**:
1. **`{page}` shrinks to the ▾ alone.** The page text is hidden, and the slot's **visible** width drops to a 24 dp ▾
   (#167). The **touch area** aims for 48 dp:
   - Next to a neighbour that **isn't tappable**, it may extend over that neighbour (its gap and text).
   - Next to a **tappable** neighbour, it stops at the midpoint of the gap between them on that side.
   - If that leaves it under 48 dp, it keeps **at least 32 dp** (the #152 minimum still holds for the touch area), and
     it **never takes touch area from another tappable target**.
   (In this release no other title-bar slot is tappable, §15 #78, so in practice it extends to 48 dp.) TalkBack still
   reads the page name (`Home, Pages, button`). With one page there's no ▾ and no action, so the page text is simply
   hidden, and TalkBack still reads it. This step overrides only the 32 dp **visible** `{page}` minimum, not the
   touch-area minimum.
2. **The date shortens, in steps** (re-measuring after each one; skipped when the bar has no `{date}`), using the `DateTimeFormatter` letters §15.1 allows:
   - Full text runs become short ones: `EEEE` → `EEE` (`Sunday` → `Sun`), `MMMM` → `MMM` (`October` → `Oct`).
   - Then the weekday run (`E…`) is dropped, together with the literal separator next to it (`EEE, MMM d` → `MMM d`).
   - Plain `{date}` (the locale medium date, title-bar.md) has no pattern to edit, so it steps from the medium to the
     short date format (`Oct 18, 2026` → `10/18/26`).
   Letters that are already short (`EEE`, `MMM`, `d`, `M`, `y`) and narrow forms (`MMMMM`) are left as they are.
3. **Text size steps down by one, only when the size comes from a named title-bar size.** If `style.size` is `large`,
   it becomes `medium`. If it's `medium`, it becomes `small`. It never goes below the default `small` (14 sp). A
   numeric `style.size`, or `small`, skips this step. The step changes only the bar's own size. **The system font
   scale is never overridden**: it still multiplies whatever size is used.
4. **Last resort: the date truncates with an ellipsis at the end** (`Sun, Oct 1…`). The clock never truncates.
TalkBack always reads the **full** spoken date and time (`Sunday, October 18`), whatever step is showing. On screen,
the ladder runs again on every layout change: rotation, fold, resize, a font-scale or display-size change, a reload, a
home-theme switch. **That on-screen run never writes anything.**

**Fit warnings (Q-A12, Archimedes).** The warning comes from a separate **fit check**, not from the on-screen ladder:
- It runs **only when the config loads or reloads** (§5), never on rotation, fold, resize or any other window change.
- It measures a **portrait bar at the device's `smallestScreenWidthDp`**: the bar width the §1.5 rules give a portrait
  window that wide (Compact: full width; 600 dp or more: the content width). This is the narrowest the bar gets on that
  screen, whatever the current window.
- **Sprite: don't wire the check to window metrics** (`currentWindowMetrics`, `onConfigurationChanged`, the composable's
  measured width). It takes `smallestScreenWidthDp`, the font scale and the file at load time, and nothing else.
- If that check needs step 2 or later, `status.json` gets the phone-only warning `warn_titlebar_fit` (§15.1). It's
  marked `checked on this phone`, like the theme contrast warnings, because `validate.py` can't know the phone's width.
  It shows in the Warnings list, with no snackbar or banner, and it clears silently at the first load whose check
  fits. Step 1 alone writes no warning.
- `status.json` describes the **last load, not the current window**. A fold changes `smallestScreenWidthDp` (cover vs
  inner screen), so the warnings can change at the **next load** after a fold, never at the fold itself.
- When the real window is narrower than the one checked (e.g. the cover screen after a load on the inner screen), the
  bar on screen still steps down the ladder and truncates gracefully. That never writes a warning or anything else. **Bar with no date:** steps 2 and 4 don't apply (there's nothing to shorten or cut), so only step 3
can write a warning, and it uses the size-only variant `warn_titlebar_fit_size` (§15.1), which doesn't mention the
date and suggests `Use fewer or shorter slots.` If the bar still doesn't fit after step 3 (or step 3 was
skipped), that is **step 4 for this bar**: side text other than the clock ellipsizes as in the layout rules above, and
the same warning uses `fit_step_size_cut` (step 3 ran) or `fit_step_cut_only` (it didn't), with `%3$d` = 4.

**Contrast.** Light text always gets the label shadow; dark text doesn't. With `auto` + `Label backdrop` on, or
`scrim`, the 60 % scrim gives ≥ 5.7:1 for white (§12). With a custom backdrop, the launcher measures text vs backdrop.
A see-through backdrop is measured over both worst-case wallpapers, pure white and pure black, and the lower ratio
counts. For the custom example in title-bar.md (black backdrop, white `light` text; the old example used dark text,
which fails over a black wallpaper):

| Backdrop opacity | Over white wallpaper | Over black wallpaper | Passes 4.5:1? |
|---|---|---|---|
| 35 % (old example) | 2.44:1 | 21.0:1 | No |
| 53 % | 4.42:1 | 21.0:1 | No |
| **54 % (new example, lowest that passes)** | **4.59:1** | **21.0:1** | **Yes** |
| 60 % (`scrim`) | 5.74:1 | 21.0:1 | Yes |

The `{light, dark}` variant `#F1F0F4` would need 57 % (4.52:1), so the example uses the `light` token. Ratios are WCAG
2.x, sRGB composited at the given opacity, label shadow ignored, matching #115's check.
**Below 4.5:1 it renders anyway** and adds a warning (Q-T2): in `status.json` and in the error detail view's
**Warnings** section only. **No snackbar or banner**: the person editing the file chose the colours, and the agent sees it
in `status.json`. With `none` nothing is measured (the wallpaper is unknown).

**System-theme colours (#125).** `primary`, `secondary`, `onSurface` and `surface` (as text or backdrop colour) are only
known on the device. They resolve through the **home theme** (§12.1, Q-T6): light or dark, following the system
unless `launcher.json` sets `theme`. The bar's `color.light` / `color.dark` variant follows the **home theme**, not the
raw phone setting, so with `"theme": "dark"` on a phone in light mode the bar uses `color.dark`. The **phone** measures
them with the same rules (worst-case wallpaper for see-through backdrops): at load, and again on every home-theme switch
(system light/dark change, or a reload that changes `theme`). It **doesn't** re-measure on every frame. It checks
**only the theme that's showing**, measured against the scheme home actually draws with (#153), and says which one
(`in light theme` / `in dark theme`). The other theme is checked after the next switch. Results are **phone-only warnings**: in
`status.json` `warnings` (a string array) they're marked by the words `checked on this phone`, with no separate key.
They appear in the Warnings list like any other. The path names the key that holds the theme token
(`style.color`, `style.color.dark`, `style.backdrop.color`). A theme change that fixes or causes one updates
`status.json` silently, with no snackbar, the same as Q-T2. `validate.py` can't measure them, so it prints **one**
info line per run (not per colour), only when a shown bar's contrast depends on a theme colour, and doesn't count it as
a warning. Final strings (#132):
- `status.json`: `elements[0].style.color: contrast 3.2:1 on the backdrop (4.5:1 recommended), checked on this phone in dark theme. Shown anyway.` (`in light theme` when the light theme is showing)
- `validate.py`: `info: theme colours (primary, secondary, onSurface, surface) are only checked on the phone; see "checked on this phone" in .configlauncher/status.json.`

**Skipped elements (Q-T4).** Nothing on home: no placeholder, banner or snackbar (an element is decoration and must
never make the home screen look broken). If the skipped element was the title bar, the §1.3 page label shows instead.
The warning appears in `status.json` and the Warnings section.

**Where warnings are found.** The error detail view (§6.2) gets a **Warnings** section under any problems, header
`1 warning` / `3 warnings`, each with the path and message (same layout as problems, ▲ instead of ■). With a valid file
that has warnings, it's reachable from Settings (interim: the ⋮ menu) → `Config folder`, whose status line reads
`Layout loaded · 1 warning` (tap → the detail view). `Copy errors` includes warnings.

**Interim (#129, until the §6.2 full-screen page exists).** ⋮ → `Config folder` shows `Layout loaded · N warnings`
(`status_loaded_warnings`, a 48 dp tap target) when the file is valid and has warnings. Tapping it opens a **Warnings
list** dialog:
- Header `1 warning` / `N warnings` (`warnings_header`), then one `▲ <path>: <message>` line per warning, the same text
  as `status.json` (phone-only theme warnings included). The list scrolls, and ▲ is a glyph, not colour alone.
- **Same lines as `status.json`, all of them (#159).** That includes the widget consent warnings (`warn_consent_pending`,
  `warn_consent_again`, `warn_consent_off`) and the widget data warnings (`warn_data_missing`, later
  `warn_cert_changed`), in the same order as `status.json` `warnings`, and `N` in `Layout loaded · N warnings` counts
  them. The phone and the agent must never see different lists. A consent line is plain text here, with no `Review`
  action: approving stays on the tile, B9 and the review list (§17). Consent lines **stay** in this list after the
  #142 badge and the B9 banner exist. **Wiring (Archimedes):** `ConfigEngine` owns the list. It computes the full
  list once per load (`statusWarnings` + `phoneWarnings` + consent report + widget data) with a pure function inside
  the engine, so it's testable, exposes that list as state, and writes the same list to `status.json`. `HomeScreen`
  only reads that state and never calls a second function from the UI.
- Buttons `Copy` and `Close`. `Copy` puts the file name, header and every line on the clipboard and **keeps the dialog
  open**. No snackbar. For about 2 s the button changes to a check icon + `Copied` (`warnings_copy_done`, same width,
  so nothing shifts), then goes back to `Copy`. TalkBack announces `Warnings copied.` (`warnings_copied`, a polite
  announcement), and the button's label follows the visible text. With reduced motion the swap is instant.
- **Hidden while a problem banner (B1–B7) is up.** The screen is showing the last working layout then, and its warnings
  would mislead. The `Layout loaded · N warnings` line isn't shown then. When the banner clears, warnings **come back silently**
  (no snackbar, no badge).
- TalkBack: the status line reads `Layout loaded, 2 warnings, button`. The dialog reads the header, then each line.
- **Later:** this list moves into §6.2's full-screen page as its Warnings section, with `Copy errors` covering both, and
  the interim dialog goes away.

**TalkBack.** One focusable node per non-empty slot, in reading order. The slot holding `{page}` keeps the §1.3
button semantics as one node for the **whole slot**, read as `<slot text>, Pages, button` (e.g. `Home · 3 apps, Pages,
button`), with the 48 dp target and the `List pages` action. Clock and date are read in spoken form (`10:42 PM`, `Sunday, October 18`) and
aren't a live region. Literal text in a template is read as written.

**#78 tap target.** The page list opens only from the slot that holds `{page}`. Other slots aren't tappable in this
release.

**▾ on the `{page}` slot (#124).** With ≥ 2 pages (same rule as §1.3), the slot holding `{page}` gets the §1.3 `▾`
(12 dp). When that slot also holds other text (`Home · {time}`, `{page} — work`), the ▾ appears **once, at the trailing
end of the whole slot, after all of its text**, not next to the `{page}` token. The **whole slot** is the tap target
(min 48 dp tall). The ▾'s width plus 4 dp is **reserved** before the slot text is laid out, so truncation ellipsizes
the text and never clips or pushes out the ▾. RTL mirrors it (trailing = left). With one page there's no ▾ and no
action. TalkBack reads it as a button (above); the ▾ itself isn't read.
If no visible slot holds `{page}` (including an override that hides it), the page list is still reachable through the
`List pages` action and a `Pages` item in the home long-press menu.

### 15.1 Copy: token errors and warnings (Q-T5)
Same style as §6.3: path first, then what's wrong, then the fix. Errors are B2 problems (`launcher.json has 2 problems.
Showing the last working layout.`). Warnings never raise a banner.

| Case | Kind | Message |
|---|---|---|
| Unknown token | Error | `elements[0].content.slots.end: unknown token {wether}. Use page, pageNumber, pageCount, time or date.` |
| Disallowed pattern letter | Error | `elements[0].content.slots.end: "s" isn't allowed in {time:HH:mm:ss}. Use y M d E a H h k K m; seconds and time zones aren't supported.` |
| Unclosed brace | Error | `elements[0].content.slots.start: the "{" at character 5 isn't closed. For a literal brace, write {{.` |
| Stray closing brace | Error | `elements[0].content.slots.start: the "}" at character 9 has no opening "{". For a literal brace, write }}.` |
| Pattern too long | Error | `elements[0].content.slots.start: the pattern in {date:…} is 40 characters; the maximum is 32.` |
| Too many tokens | Error | `elements[0].content.slots.center has 9 tokens; the maximum is 8.` |
| Template too long | Error | `elements[0].content.slots.center is 130 characters; the maximum is 120.` |
| Second title bar | Error | `elements[1]: only one titleBar is allowed (elements[0] is already one).` |
| Unknown element type | Warning | `elements[2]: type "gauge" isn't supported by this Reflow Launcher, so it was skipped. It stays in the file.` |
| `requires` too high | Warning | `elements[2] needs feature level 8, but this Reflow Launcher supports up to 7, so it was skipped. It stays in the file. Update the app to show it.` |
| Override for a missing element | Warning | `pages[1].overrides: "t-clock" doesn't match any element, so it was ignored.` |
| Pattern on a token that has none | Error | `elements[0].content.slots.center: {page:x} doesn't take a pattern. Only {time} and {date} do.` |
| Empty pattern | Error | `elements[0].content.slots.end: {time:} has an empty pattern. Write {time} for the default format.` |
| Line break in a template | Error | `elements[0].content.slots.center: A template is one line. Remove the line break.` |
| Bad size | Error | `elements[0].style.size must be small, medium or large, or a number from 10 to 40.` |
| Bad weight | Error | `elements[0].style.weight must be regular, medium or bold, or 300 to 800 in steps of 100.` |
| Bad colour | Error | `elements[0].style.color must be #RRGGBB or one of light, dark, onWallpaper, primary, secondary, onSurface, surface.` (also for `style.color.light`, `style.color.dark` and `style.backdrop.color`) |
| Empty colour pair | Error | `elements[0].style.color needs light or dark.` |
| Bad alignment | Error | `elements[0].style.align.center must be start, center or end.` |
| Bad backdrop | Error | `elements[0].style.backdrop must be auto, none or scrim, or an object with color.` |
| Bad anchor | Error | `elements[0].anchor must be "top".` |
| Pattern letter run too long | Error | `elements[0].content.slots.start: MMMMMM is too long. Use at most 5, like MMMMM.` |
| Pattern letter run too long (`a`) | Error | `elements[0].content.slots.end: aa is too long. Use at most 1, like a.` |
| Unclosed quote in a pattern | Error | `elements[0].content.slots.start: A ' quote isn't closed. Add a closing ' after the text.` |
| Low contrast | Warning | `elements[0].style.color: contrast 2.1:1 on the backdrop (4.5:1 recommended). Shown anyway.` |
| Bar too wide for this phone (overflow ladder step 2 or later, phone-only) | Warning | `elements[0].content.slots.end: the title bar doesn't fit in its 285 dp on this phone, so fit step 2 of 4 was used: the date was shortened. Checked on this phone. Use a shorter date, like {date:d MMM}.` |
| Bar too wide, **no date** in the bar (step 3, phone-only) | Warning | `elements[0].content.slots: the title bar doesn't fit in its 285 dp on this phone, so fit step 3 of 4 was used: the text size went down to medium. Checked on this phone. Use fewer or shorter slots.` |

Resources (character positions are 1-based, like line and column):
```xml
<string name="err_token_unknown">%1$s: unknown token {%2$s}. Use page, pageNumber, pageCount, time or date.</string>
<string name="err_token_letter">%1$s: \"%2$s\" isn\'t allowed in %3$s. Use y M d E a H h k K m; seconds and time zones aren\'t supported.</string>
<string name="err_token_unclosed">%1$s: the \"{\" at character %2$d isn\'t closed. For a literal brace, write {{.</string>
<string name="err_token_stray">%1$s: the \"}\" at character %2$d has no opening \"{\". For a literal brace, write }}.</string>
<string name="err_pattern_long">%1$s: the pattern in %2$s is %3$d characters; the maximum is %4$d.</string>
<string name="err_tokens_many">%1$s has %2$d tokens; the maximum is %3$d.</string>
<string name="err_template_long">%1$s is %2$d characters; the maximum is %3$d.</string>
<string name="err_titlebar_twice">%1$s: only one titleBar is allowed (%2$s is already one).</string>
<string name="err_token_no_pattern">%1$s: %2$s doesn\'t take a pattern. Only {time} and {date} do.</string>
<string name="err_pattern_empty">%1$s: {%2$s:} has an empty pattern. Write {%2$s} for the default format.</string>
<string name="err_template_multiline">%1$s: A template is one line. Remove the line break.</string>
<string name="err_size">%1$s must be small, medium or large, or a number from 10 to 40.</string>
<string name="err_weight">%1$s must be regular, medium or bold, or 300 to 800 in steps of 100.</string>
<string name="err_color">%1$s must be #RRGGBB or one of light, dark, onWallpaper, primary, secondary, onSurface, surface.</string>
<string name="err_color_pair">%1$s needs light or dark.</string>
<string name="err_align">%1$s must be start, center or end.</string>
<string name="err_backdrop">%1$s must be auto, none or scrim, or an object with color.</string>
<string name="err_anchor">%1$s must be \"top\".</string>
<!-- %2$s = the run as written, %3$d = that letter's maximum (table below), %4$s = the letter repeated %3$d times -->
<string name="err_pattern_run">%1$s: %2$s is too long. Use at most %3$d, like %4$s.</string>
<string name="err_pattern_quote">%1$s: A \' quote isn\'t closed. Add a closing \' after the text.</string>
<!-- code, not strings.xml (status.json) -->
<string name="warn_element_type">%1$s: type \"%2$s\" isn\'t supported by this Reflow Launcher, so it was skipped. It stays in the file.</string>
<!-- code, not strings.xml (status.json) -->
<string name="warn_element_level">%1$s needs feature level %2$d, but this Reflow Launcher supports up to %3$d, so it was skipped. It stays in the file. Update the app to show it.</string>
<!-- code, not strings.xml (status.json) -->
<string name="warn_override_missing">%1$s: \"%2$s\" doesn\'t match any element, so it was ignored.</string>
<!-- code, not strings.xml (status.json) -->
<string name="warn_contrast">%1$s: contrast %2$s:1 on the backdrop (4.5:1 recommended). Shown anyway.</string>
<plurals name="warnings_header">
    <item quantity="one">%d warning</item>
    <item quantity="other">%d warnings</item>
</plurals>
<plurals name="status_loaded_warnings">
    <item quantity="one">Layout loaded · %d warning</item>
    <item quantity="other">Layout loaded · %d warnings</item>
</plurals>
<!-- %3$s = theme_light or theme_dark: the home theme that's showing (§12.1), not the raw phone setting. -->
<!-- code, not strings.xml (status.json) -->
<string name="warn_contrast_theme">%1$s: contrast %2$s:1 on the backdrop (4.5:1 recommended), checked on this phone in %3$s. Shown anyway.</string>
<!-- code, not strings.xml (status.json) -->
<string name="theme_light">light theme</string>
<!-- code, not strings.xml (status.json) -->
<string name="theme_dark">dark theme</string>
<!-- code, not strings.xml (status.json): validator error for the top-level theme key (§12.1, Q-A10) -->
<string name="err_theme">%1$s must be system, light or dark.</string>
<!-- code, not strings.xml (status.json): overflow ladder (§15 Layout). %1$s = path of the slot holding the date
     (elements[0].content.slots.end), %2$d = the shared slot width in dp: the bar's width minus its padding (the
     width the slots and gaps share, e.g. 285 on a second test phone), %3$d = the last step used (2, 3 or 4),
     %4$s = what was done: fit_step_date, fit_step_size or fit_step_cut. Phone-only, like warn_contrast_theme.
     Written only by the load-time fit check (§15 "Fit warnings", Q-A12): a portrait bar at smallestScreenWidthDp,
     on load or reload only. Never from window metrics; rotation, fold and resize never write it. %2$d is that
     checked bar's width, not the current window's. Same for warn_titlebar_fit_size. -->
<string name="warn_titlebar_fit">%1$s: the title bar doesn\'t fit in its %2$d dp on this phone, so fit step %3$d of 4 was used: %4$s. Checked on this phone. Use a shorter date, like {date:d MMM}.</string>
<!-- code, not strings.xml (status.json): %4$s of warn_titlebar_fit, step 2 -->
<string name="fit_step_date">the date was shortened</string>
<!-- code, not strings.xml (status.json): step 3; %1$s = medium or small -->
<string name="fit_step_size">the date was shortened and the text size went down to %1$s</string>
<!-- code, not strings.xml (status.json): step 4 (used whether or not step 3 ran) -->
<string name="fit_step_cut">the date was shortened and cut off with …</string>
<!-- code, not strings.xml (status.json): size-only variant, for a bar with no {date}. Only step 3 can apply.
     %1$s = path of the bar's slots (elements[0].content.slots), %2$d = the shared slot width in dp (as above),
     %3$d = 3 or 4, %4$s = fit_step_size_only, fit_step_size_cut or fit_step_cut_only. -->
<string name="warn_titlebar_fit_size">%1$s: the title bar doesn\'t fit in its %2$d dp on this phone, so fit step %3$d of 4 was used: %4$s. Checked on this phone. Use fewer or shorter slots.</string>
<!-- code, not strings.xml (status.json): %4$s of warn_titlebar_fit_size; %1$s = medium or small -->
<string name="fit_step_size_only">the text size went down to %1$s</string>
<!-- code, not strings.xml (status.json): %4$s of warn_titlebar_fit_size, step 4 after step 3; %1$s = medium or small -->
<string name="fit_step_size_cut">the text size went down to %1$s and slot text was cut off with …</string>
<!-- code, not strings.xml (status.json): %4$s of warn_titlebar_fit_size, step 4 when step 3 was skipped (numeric or small size) -->
<string name="fit_step_cut_only">slot text was cut off with …</string>
<!-- code, not strings.xml (status.json): phone warning for an unknown theme string; %1$s = the value as written -->
<string name="warn_theme_value">theme \"%1$s\" isn\'t supported by this Reflow Launcher, so home follows the system setting. Update the app, or check for a typo.</string>
<string name="warnings_copied">Warnings copied.</string>
<string name="warnings_copy_done">Copied</string>
<string name="titlebar_custom">Custom (set in the file)</string>
<string name="titlebar_custom_note">Picking another option replaces it.</string>
```
**Letter-run maximum.** `n` in `err_pattern_run` is the formatter's real per-letter maximum, i.e. the longest run
`DateTimeFormatter` accepts:

| Letter | y | M | d | E | a | H | h | k | K | m |
|---|---|---|---|---|---|---|---|---|---|---|
| Max in a row | 19 | **5** (`MMMMM` = narrow month, e.g. `O`) | 2 | 5 | 1 | 2 | 2 | 2 | 2 | 2 |

The message has no unit word (`Use at most 5`, not `5 letters`), so `n = 1` reads correctly without a plural. **Sprite:**
`Template.LETTERS` and `validate.py` currently cap `M` at 4. Raise it to 5 so the narrow month is allowed and the message
matches.

**Style keys.** All style and placement keys use the same `<path> must be …` form as `size` (path first, no colon, then
the allowed values): `weight`, `color` (and `color.light` / `color.dark` / `backdrop.color`), `align.<slot>`,
`backdrop` and `anchor`. The table above has the exact strings from #115. `color` also has one `needs` form for an
empty `{}` pair. `backdrop.opacity` (0–100) and `backdrop.radius` (0–24) use the validator's generic number-range
message.

The other counts in the messages above (the maxima) are always ≥ 2, so they don't need plurals. `status.json` uses the same English
text so agents and the phone say the same thing.

**status.json text is code, not strings.xml.** Every message written to `status.json` (the `warn_*` warnings above,
including `warn_contrast_theme` and its `light theme` / `dark theme` words) is an English string built in code
(`Validator`, `Template`, `TitleBar`), not a `strings.xml` resource. It never follows the phone's language, so the file
stays stable for agents and matches `validate.py` word for word. The rows marked `code, not strings.xml` are listed here
in resource form only so the copy has one reference. The phone shows the same English text in the Warnings list. Only
UI around it (headers, buttons, `Layout loaded · N warnings`, `Warnings copied.`) is in `strings.xml`. The contrast ratio is formatted with one decimal, locale-independent (`2.1`).

### 15.2 Title bar settings (#130, interim)
Until Settings exists, the controls live in the ⋮ menu (R10).
- **⋮ item `Title bar`** (`titlebar_title`). Hidden when the file's title bar is one this version skips (`requires`
  too high): the phone leaves that bar alone and offers no edits.
- **Sheet** (`ModalBottomSheet`), title `Title bar` (a TalkBack heading):
  - Switch row `Show title bar` (`titlebar_show`), whole row toggles, ≥ 48 dp (56 dp used), `Role.Switch`. **Off**
    writes `enabled: false` and never deletes the bar or its custom keys. **On** removes `enabled`; with no bar in the
    file it writes the §15 preset as `t-main` (`t-main-2`, … if the ID is taken). No snackbar either way: the bar
    appearing or disappearing is the feedback.
  - With the bar on, one radio group per slot, in layout order. **Slot labels are what the user sees**: `Left`,
    `Center`, `Right`, swapped to `Right`, `Center`, `Left` in right-to-left layouts (the `start` slot is on the right
    there). The file keeps `start` / `center` / `end`. Each label is a TalkBack heading. With the bar off, the groups
    are hidden.
  - Options `Page title`, `Clock`, `Date`, `None` (`{page}`, `{time}`, `{date}`, slot removed), ≥ 48 dp rows,
    `Role.RadioButton`, one write per pick. A slot holding anything else first shows the selected, read-only
    `Custom (set in the file)` row with the raw template in monospace and `Picking another option replaces it.` (§15
    Q-T1, Q-W6). It's read-only, **not disabled**: TalkBack reads `Custom (set in the file), <template>, selected`,
    never "disabled".
```xml
<string name="titlebar_title">Title bar</string>
<string name="titlebar_show">Show title bar</string>
<string name="titlebar_slot_left">Left</string>
<string name="titlebar_slot_center">Center</string>
<string name="titlebar_slot_right">Right</string>
<string name="titlebar_page">Page title</string>
<string name="titlebar_clock">Clock</string>
<string name="titlebar_date">Date</string>
<string name="titlebar_none">None</string>
```
Pick `titlebar_slot_left`/`_right` from the slot and `LocalLayoutDirection` (LTR: start → Left, end → Right; RTL:
start → Right, end → Left).

## 16. Widgets (later, first post-MVP) — draft for #110
UX side of Archimedes' recommendation in [`docs/research/widgets.md`](research/widgets.md) (#110): grow the #81
`elements[]` model with a grid-placed `appWidget` (then `text` and `clock`). Bind consent always starts from a user tap,
never from a file load. Skipped grid elements still reserve their cells. Answers Q-W1–Q-W6. Not a v1 gate.

**Architecture (accepted for UX planning).** Portable record = `provider` + `profile` + `page`/`x`/`y`/`w`/`h`. The
phone keeps `filesDir/widgets/bindings.json` (element ID → appWidgetId), never synced. File loads never open bind or
configure dialogs. Out-of-bounds sizes render at the file's size and add a `status.json` warning. Stage order: container
with cell reservation → `appWidget` host → first-party `text`/`clock`.

### 16.1 Adding a widget (Q-W1)
- **Entry:** home long-press menu → `Widgets` (after `Pages`, empty cells only, §1.1). Also available from edit mode's
  top bar as `+ Widget`. Both open the same picker. Not in the drawer (drawer is apps). With the §1.5 rail (no edit
  bar), `+ Widget` is the **first** item of the rail ⋮ menu in edit mode, with `+ Page` directly below it (#313 Pragma).
- **Picker:** a full-screen sheet titled `Widgets`. Search field at the top (hint `Search widgets`), then groups by
  app (app icon + label as a sticky header). Each provider is a row: `previewImage` or `previewLayout` when available
  (else a grey rectangle with the app icon), provider label, and size chip `2 × 1`. Long-press a row for `App info`.
- **Picker and the keyboard (#466, #471, #473).** The picker is a full-screen dialog drawn with `decorFitsSystemWindows = false` and
  padded by `WindowInsets.safeDrawing`, so the keyboard inset reaches the list on every API level (including before Android 15)
  and the list ends above the keyboard. The launcher forces no soft-input mode on the dialog: it keeps Compose's default
  (`adjust=resize` below API 31, `adjust=nothing` from API 31, per #471). The default sizes it lists come from the §1.5 cell size, which ignores the
  keyboard. **In landscape, while the keyboard inset is above 0, the sticky group headers are hidden** (the `Reflow Launcher`
  header and each app header): they are left out, not unstuck, because an unstuck header would still cover the one strip of
  list that fits above the keyboard, and the results would scroll under it. Portrait, and landscape without the keyboard,
  keep the headers. **Built in #476 (ruled 2026-12-10, Sprite assigned):** in landscape with the keyboard up (the IME inset is above 0,
  or `WindowInsets.isImeVisible` is true) the picker also drops its title row (`Widgets` / `Close`), so one full 48 dp result row shows above the keyboard; the search field stays pinned and the list scrolls.
- **Work profile:** after personal widgets, a section `Work` with the work badge on each row. Shown only when
  **Include work apps in config** is on; otherwise the section is hidden (widgets write a `profile: "work"` entry, same
  gate as placing work apps).
- **First-party (Stage 4):** a leading group `Reflow Launcher` with `Text` and `Clock` (no preview image; a simple
  mock). They add a `text` / `clock` element, not an AppWidget.
- Tap a provider → place at the first free rectangle that fits the provider's default cells on the current page, else
  the next page, else a new page (max 20). Then enter edit mode with the new widget selected for resize. One write.
  **The size is always clamped into the provider's range at the tap** (`placeFromPick`), in the cells known now, whatever size
  the row was built at: lowered to the provider's maximum, never below its minimum, and never above the grid. A pick is never
  refused for size. If the provider's minimum is larger than the whole grid, the pick is clamped to the grid and warned with
  the §16.5 frame and `status.json` line (`Shown at W×H anyway`); the picker never swaps in a smaller "safe" default, which
  would be the same undersize placement without the warning (#466, #444). Rotation and the keyboard never change this (§16.4, §16.5).

### 16.2 Placeholders and copy (Q-W2)
A placeholder fills the element's cells: rounded 12 dp frame, white 12 % fill, the provider's app icon (48 dp) centred,
label below (12 sp, one line), then a one-line reason (11 sp, secondary). Tap runs the next step for that state;
long-press opens the item sheet (§16.7.3): `Edit layout`, `Resize`, `Reconfigure` (when reconfigurable), `App info` (when the package is installed), `Remove from home`.
TalkBack: `<Label>, widget, <reason>`.

| State | Reason (exact) | Tap |
|---|---|---|
| Not bound yet (from the file, or after reinstall) | `Tap to set up` | Start the bind flow (§16.3) |
| Provider not installed | `Not installed` | Hint sheet with `Remove from home` (same as dimmed apps) |
| Bind denied / cancelled | `Tap to allow` | Retry the bind flow |
| Configure cancelled (required configure) | `Tap to finish setup` | Re-open the configure activity |
| Provider crashed / host view failed | `Can't show this widget` | `Retry` (rebind); long-press sheet adds `Remove from home` |
| Provider uninstalled after bind | `Not installed` | Same as not installed |
| Work profile paused | `Work apps are paused` | System unpause prompt (same as dimmed work apps) |
| Size out of range (§16.5) | *(live widget still shows; cue below)* | — |

### 16.3 Bind explanation (Q-W3)
Shown **once per provider package** (a string set in app settings), immediately before `ACTION_APPWIDGET_BIND`, and only
when `bindAppWidgetIdIfAllowed` returned false. Skipped when: the launcher already has always-allow for this provider,
or the user has dismissed this explanation for that package.

- Title: `Allow this widget?`
- Body: `Android will ask you to let Reflow Launcher add the widget "<Widget>". Your layout file only names the widget;
  the phone still needs your OK, once per app.` (`<Widget>` is the provider's widget label, else its package. Quoted
  rather than "a/an <Widget>", so no article has to be guessed.)
- Buttons: `Continue` (primary) · `Not now` (stays on the placeholder, `Tap to allow`).
- After Continue, the system dialog runs. Cancel → placeholder `Tap to allow`, `deleteAppWidgetId`. Allow → if a
  required configure activity exists, open it; cancel there → `Tap to finish setup`. Optional configure is skipped
  until the user picks `Reconfigure` from the item sheet.
- **Same-id re-add (#506, built in #508):** once a removed widget's binding is released (the Undo window ended), re-adding an element with the same `id` from the file binds like a new id: silently if allowed, and `Tap to set up` only when the provider needs configuration (or the bind isn't allowed), like a new id. A re-add during the Undo window still gets the held binding back (§16.7.1).
- Reconfigure (when `reconfigurable`): item sheet → `Reconfigure` → the provider's configure activity. No explanation
  sheet (already bound). Failure keeps the previous config.

### 16.4 Resize (Q-W4)
- **Edit mode only.** Selecting a widget shows a white 24 % frame and four edge handles (and corners if both axes are
  allowed). Drag a handle; size snaps to whole cells. Soft haptic at each cell step. Release → one write (`w`/`h`).
- **Start and top handles:** growing left (start) or up moves `x`/`y` with `w`/`h` in the same write, the same way
  stock Android and One UI resize from those edges. The start handle mirrors in RTL (it sits on the right and grows
  toward the right; #315 Pragma).
- **Occupied cells:** the drag **stops** at the last free rectangle (red outline on the blocked edge; with reduced
  motion, the outline only). No reflow, no auto-move of other items (matches §4.2 "no automatic reflow", and
  Christopher's keep-it-simple). Dropping onto an occupied cell is refused.
- **Min/max:** handles won't cross the provider's min/max cells (derived at runtime). Which handles show depends only
  on the provider's `resizeMode` and that range, never on the current size, so a widget shrunk to 1 row can grow
  again, and an oversize placement still gets a shrink handle even when min equals max. **The provider's limits are hard: nothing raises the range** (`facts()` does not raise the maximum to the default or the min). **The picker's default size** is `targetCellWidth/Height` (Android 12+, API 31) else the size from `minWidth` / `minHeight` (rounded to cells as before), then held to at least `minWidth`/`minHeight` in cells and at most the cells that fit in `maxResizeWidth`/`maxResizeHeight`, at the current cell size. If the minimum and the maximum conflict, **the minimum wins**. Limits are checked at pick, at a user `Resize`, and when an agent write changes the placement, against the cell size at that moment. **`Resize` can shrink an oversize placement, cannot grow it past the current maximum, and never forces one down.** The file can still hold an out-of-range size from an agent (§16.5).
- **Clamp, grid and stepper (#454, #466).** The default is built by `WidgetPlacement.defaultCells`: the target (or the minimum rounded up to cells), raised to the provider's minimum, lowered to its maximum (the minimum wins a conflict), then held to the grid and to at least 1 × 1. `pickCells` / `placeFromPick` clamp it again at the tap, and that second step only lowers. **If the minimum is larger than the grid,** the result is the grid's size: the placement is below the provider's minimum, so the §16.5 frame and `status.json` line appear, and the pick is neither refused nor replaced by a smaller default. **The drag handles** (`ElementInfo.sizeBounds`) run from the provider's minimum to its maximum at the current cell size, capped by the grid (an axis the provider cannot resize is pinned to its size, and a minimum above the grid is clamped to the grid), and never depend on the current size. **The `Resize…` stepper sheet is different** (`ElementInfo.limits`, passed at `HomeScreen`): it starts from `sizeBounds`, then lowers its minimum and raises its maximum to include the current placement when that is outside the provider range (an out-of-range placement stays reachable), and caps the maximum by the cells left of the anchor (`columns − x`, `rows − y`) rather than by the whole grid. The stepper dialog then caps each maximum again by the free cells in that direction (never below the current size). So the handles match the provider range; the stepper can offer a wider range for an out-of-range placement and a narrower one when cells beside it are taken. **Cell size** here is the §1.5 pitch, which fills the page and ignores the keyboard, so on a landscape page 752.8 × 254.9 dp at 4 × 6 a provider of 260 × 48 dp with no target cells defaults to 2 × 2, with no frame and no status line, and its stepper offers 2–4 wide and 2–6 tall. **Rotation never re-runs the size check** (§16.5).
- **Corners:** on Android 12+ the hosted view is clipped to `system_app_widget_background_radius` around the widget's
  background (Launcher3's rule); a widget that rounds its own `@android:id/background` keeps its shape.
- **TalkBack:** custom action `Resize…` opens a sheet with Width and Height steppers (current, min, max shown as
  `Width, 2 of 4`), `Done` writes once. Also `Move to…` (existing) and `Remove from home`.
- **Home long-press `Resize` (polish-audit item 12).** The home (non-edit) item sheet offers `Resize` (`menu_resize`, no ellipsis) for `appWidget` (live or any §16.2 placeholder) and for `card` (live or a consent tile). It does not appear for apps, folders or shortcuts, nor for `text` / `clock` or the title bar. It is separate from the TalkBack custom action `Resize…`, which opens the stepper sheet above. Tapping `Resize` enters normal edit mode (§4.1) with that item already selected and its resize handles showing, and reuses the handle and cell-snap path in this section. You leave it the usual §4.1 ways: `Done`, Back, Home, or 30 s idle. When TalkBack is on, **or the sheet was opened from the keyboard** (held Enter, numpad Enter, D-pad centre or the menu key; §16.7.3), the menu's `Resize` opens that same stepper sheet instead of the handles, because the handles aren't usable by touch exploration or without a pointer. There is no extra haptic beyond the menu-open tick.

### 16.5 Out-of-range size cue (Q-W5)
Warning only is not enough on the home screen. **Also a visual cue:** a 2 dp amber outline around the live widget (or
placeholder) and a small ▲ badge at the top-end corner. TalkBack appends `, size may be wrong`. The error sheet's
Warnings section and `status.json` carry the path message (same style as §15.1), e.g.
`elements[3]: size 1×1 is below the provider's minimum 2×1. Shown at 1×1 anyway.` No auto-resize, no banner. **A later cell-size change** (rotation, font scale, a fold, the keyboard) **never warns, never clears a warning and never rewrites the placement.** With per-orientation layouts each orientation shows its own placement's result. The size check is cached per widget: keyed by the widget's `id`, that widget's own `w`×`h` and its provider (#487), and recomputed only when *that* widget's placement is written (pick, resize, or an agent write), against the cell size at that moment. Unrelated saves, grid or cell-size changes, and provider updates do not re-check it. **Built in #487 (#482):** the cache (`SizeChecks`) is kept in app-private preferences, so it survives a process restart, and the UI thread and the status writer share it under one lock. A later cell-size change alone keeps the cached result, and a change to another widget does not recompute this one. A result computed with no provider facts is not cached, so a later install can still flag an oversize placement. A full `tiles()` call retains only live ids (`retainAll`), so a removed id is not reused from the cache: a later placement with the same id is checked at the current cell size (#447). A page-filtered `tiles(c, pageId)` call does not prune other pages' entries; prune runs only when the call is for every page (#452). `Resize` can shrink an oversize widget, cannot grow it past the current maximum, and never forces one down (§16.4).

### 16.6 Text and clock in the picker (Q-W6)
- Appear under `Reflow Launcher` in the picker (§16.1). Defaults: `text` → `{page}` at 2×1; `clock` → `{time}` at 2×1.
  Templates use the title-bar token grammar.
- **Phone styling (preset-only, like the title bar):** size `small`/`medium`/`large`, colour `light`/`dark`, backdrop
  `auto`/`none`/`scrim`. Anything else (custom hex, weight, padding, raw templates beyond the three shorthands) shows
  as read-only `Custom (set in the file)` with the same replace note as §15. The phone never invents style the file
  didn't ask for.

### 16.7 Sync: one write, what the agent sees
| Phone action | File write | Agent sees |
|---|---|---|
| Add from picker | One write: new element with `provider`, `profile`, `page`, `x`, `y`, `w`, `h` | Bound on this phone only; other phones show `Tap to set up` until tapped |
| Move / resize | One write of `page`/`x`/`y` (move, §16.7.2) or `w`/`h` (resize, §16.4). Same `id` | Same element, new cells |
| Remove | One write removing the element (§16.7.1); device-local state released when the Undo snackbar leaves (#494) | Gone |
| Bind / configure / reconfigure | **No file write** (device-local) | Unchanged; `status.json` may list warnings |
| Unbound / missing provider | No write | Element stays; `status.json` warning e.g. `elements[3]: widget not set up on this phone` or `… provider not installed` |

`apps.json` / `AGENTS.md` are unrelated. Bindings never appear in the synced folder.

These rules apply to every **grid-placed** element (`page`, `x`, `y`, `w`, `h`): `appWidget`, `card`, and later
`text` / `clock`. They don't apply to the title bar (§16.7.3).

#### 16.7.1 `Remove from home` (elements)
`<name>` below is the widget's name (§17.2): the title, or the element `id` when it has none.
- **What it writes.** One write that deletes the element from root `elements[]` by `id` (two-way binding, §4.3). A
  grid-placed element lives on exactly one page (`page` is a page ID), so removal is never per-page: the element is
  gone from the file. The same write drops any `pages[].overrides["<id>"]` entry, so no dangling-override warning
  follows. Its cells are free at once (the next layout pass, no reflow, §4.2). Nothing else in the file changes.
- **No confirm dialog.** Same as a folder (§14 R3): the write happens, then the snackbar
  `Removed "<name>" from home.` [`Undo`] (`removed_element`). That polite snackbar is **the only announcement**, the same line as for an icon, a folder or a dock item (#445). There is no separate `"<name>" removed.` text and no `removed_element_a11y` string (removed in #457, so TalkBack does not read two lines). `Undo` is also reachable as a
  custom accessibility action on the snackbar, not only by touch. Since #478 it is also reachable with Tab: the snackbar joins the page walk after the last dock item (or the page's last stop when there is no dock) and before the wrap to the first top-bar button, with `Undo` first and then `×`; Shift+Tab mirrors it. Focus never jumps onto the snackbar when it appears. The timeout pauses while keyboard focus is on `Undo` or `×`, and also while TalkBack accessibility focus is on the message, `Undo` or `×` (#495, #490); when that focus leaves, the timeout resumes with the time left. When the snackbar closes or is dismissed while focus is inside it (and Undo was not pressed), focus moves to the first top-bar button (`Apps`, `+ Widget` in the top edit bar, or `Done` on the rail in edit mode, where `+ Widget` is in the rail menu), not `⋮`. After Undo pressed from the snackbar, focus goes to the restored item. **Built in #486 (#481):** TalkBack swipe navigation follows the same order: after the last dock item (or the empty-dock hint) comes the message, then `Undo`, then `×`, and the next swipe wraps to the first stop (`Apps`). **Built in #495 (#490):** this holds for card and hosted-widget removals as well as icon removals. `ElementUndoSnackbar` is no longer one merged node: the message, `Undo` and `×` are siblings, like the icon snackbar, and the polite live region and the `Undo` custom action are on the message's own node, so the announcement reads just the message. In both orientations the app's swipe chain ends at `×`; the extra silent stop seen in landscape is TalkBack's end-of-window stop, not a node of the app.
- **Undo window:** 10 s, or the user's Android accessibility **Time to take action** if that's longer:
  `AccessibilityManager.getRecommendedTimeoutMillis(10_000, FLAG_CONTENT_TEXT or FLAG_CONTENT_CONTROLS)`. **Built in #494 (#489):** the held
  device-local state (below) is held for the snackbar's lifetime, not on a timer of its own. The snackbar's timeout pauses while focus is in it, and the release runs once, when the snackbar actually leaves (timeout, `×`, a newer snackbar, or home going away), unless an Undo succeeded.
- **Undo** is a second write that puts the **same element object back verbatim** (same `id`, same keys, including
  ones this phone can't edit) at its old index in `elements[]`:
  1. Its old cells, when they're all still free. No message: the widget reappearing is the feedback.
  2. Otherwise the **first free spot that fits its `w`×`h`** on the same page, scanning row-major from the top-left,
     then on the following pages in order. Only `page` / `x` / `y` change, never `w` / `h`. If its page is gone,
     the scan starts on the first page. Undo never adds a page. Then a 4 s snackbar with no action,
     `Put "<name>" back on <page>.` (`undo_element_moved`; TalkBack announces it), where `<page>` is the page name
     as the title bar's `{page}` shows it, or `Page <n>` for an untitled page (`Page %1$d`, as in §1.3).
  3. No room anywhere: nothing is written, the widget stays removed, and the snackbar says
     `Couldn't put "<name>" back. There's no free space.` (`undo_element_no_room`; TalkBack: the same text).
  If the `id` is in the file again (an agent re-added it during the window), Undo writes nothing and says so, as
  information rather than a failure: `"<name>" is already back on home.` (`undo_element_back`). Undo never fails
  silently.
  **A reload of `launcher.json` does not close the Undo snackbar** (#469 item 4, #472). It closes only when it times out, when the user dismisses it, or when Undo is pressed. Undo resolves against **the file as it is at tap time**, not as it was at removal: if the removed id is already in the reloaded file (an agent put it back, in any cells), Undo changes nothing and shows `undo_element_back`; otherwise it restores the held item through the normal path into the reloaded file (its old cells, else the first free rectangle, else no room, as above) and **never rewrites another item's position**. This holds for cards, icons and folders alike: the icon and folder Undo uses the same `undo_element_back` message.
  **Focus after Undo:** once a card is restored, focus returns to it (TalkBack accessibility focus, or input focus in keyboard mode). It waits for the card to appear first (`FocusReturn.arriving`) (#469 item 1, #472).
- **Device-local state is held for the Undo window, that is, for as long as the Undo snackbar is on screen (#494).** On Remove, the phone sets aside everything it keeps for that
  `id`: the consent record (approval ceiling, `Always allow` sites, `Turn off`, history; §17.2, §17.6) and, for an
  `appWidget`, the binding in `bindings.json` and its `appWidgetId`. A successful Undo (at the old cells or a new
  spot) puts it all back, so a restored card is live with no prompt and a restored `appWidget` needs no rebind.
  An Undo that writes nothing (`undo_element_back`, `undo_element_no_room`) doesn't release anything early: everything stays held until the window ends. When the
  window ends without a successful Undo (the snackbar's timeout, `×`, a newer snackbar, or home going away), it's released: the consent record is
  deleted (the normal GC for an element that left the file, dynamic-widgets.md), and the binding is deleted with
  `deleteAppWidgetId`. Load-time GC never sees a held record.

  **A re-added element during the window (ruled 2026-12-14, #499 row 166, [ruling](https://github.com/Nasawa/reflow-launcher/issues/499#issuecomment-7704134497)).** This replaces the earlier rule that a held record never applies to an element the agent adds with the same `id`.
  - **Binding (built in #502, merged `0467b53`):** when the layout file re-adds an element whose `id` is held aside, `settle` re-uses the held `appWidget` binding instead of leaving a placeholder, provided the provider and profile match. The hold is then cleared, so the window's release can't free the id from under the element. A different provider or profile leaves the binding aside, and the window's release frees it. For bindings, a re-added element that `requires` skips, or that is another type, does not take the held binding. For approvals, any re-added element that isn't a shown card stays aside (built in #502, merged `0467b53`). This deliberately reverses the #314 pins. Undo's `undo_element_back` result (#469 item 4) is unchanged.
  - **ConsentStore (built in #502, merged `0467b53`):** a held approval goes back to a re-added element only when the element is a shown card and the `id`, type, provider, profile and consent scope are all unchanged. The consent scope is the origins (the `net.fetch` origins plus the `ui.openUrl` origin) and the entities (the secret names plus the `ui.openApp` packages) the approval covers. Any difference means a fresh consent tile, and the record stays aside.
  - **Undo gap (built in #502, merged `0467b53`):** an Undo shows its element at once, but the binding is restored only when the Undo write runs (up to the 750 ms debounce later). In that gap the grid also draws set-aside bindings, so a valid restored binding is drawn as the bound widget (its host view, blank until the provider answers), not `Tap to set up`. A held id that turns out to be dead still goes to `Tap to set up`.
  - **Release keyed to the removal (built in #502, merged `0467b53`):** each removal records the token of the hold it set aside, for the binding and for the approval. A window's release frees a set-aside binding or approval only if that hold is still the current one, so an earlier Undo window ending can't free a later removal's hold of the same `id`.
- **The widget's data file is left alone.** `.configlauncher/widgets-data/<id>.json` belongs to the agent; the phone
  never writes or deletes anything in `widgets-data/`. After a remove it's simply unused. If the agent later adds a
  card with that `id`, it's a new widget and goes through consent from scratch (§17.2).
- **What the agent sees:** the element is gone from `launcher.json`, its `consent` entry and warnings leave
  `status.json` on the next write, and its data file is still where the agent left it.

#### 16.7.2 `Move to…` (elements)
- **Same picker as items** (§12): `Move <name>`, `Page n of N`, `Row`, `Column`, `Move`. Row and column pick the
  **top-left** cell; `w`/`h` never change (that's `Resize…`, §16.4). Positions where the `w`×`h` rectangle would
  leave the grid or cover a taken cell can't be picked. No reflow and no swapping: unlike a 1×1 item, an element
  never pushes anything aside.
- **No room.** A page with no fully free spot for the element's `w`×`h` is still listed, but **disabled**, with
  the reason `No room` (TalkBack: `Page 2 of 3, No room, disabled`). When no page has room, the `Move to…` action
  itself is disabled with the reason `No room`. Android custom accessibility actions can't be greyed out, so the
  TalkBack action stays listed as `Move to…, No room`. Activating it (or the disabled item) changes nothing and
  announces `No room on any page.` (`move_element_no_room_any`).
- **What it writes.** One write of the element's `page` / `x` / `y`. Same `id`, so the approval ceiling, `Always allow`
  sites, `Turn off`, the `appWidget` binding and the data file all carry over. Placement isn't part of the consent
  fingerprint (dynamic-widgets.md), so a move never re-prompts. Moving to another page doesn't change that.
- **Collisions at write time.** The write is replayed against the current file (§4.4). If the target cells are taken,
  outside the grid, or the page is gone by then, nothing is written and the snackbar says
  `Couldn't move "<name>": that space is taken.` (`move_element_taken`). The widget stays where it was.
- **Drag** in edit mode follows the same rules: a widget lands only on a fully free rectangle (§16.4), one write.
  Widgets, live cards and consent tiles turn the page at the screen edge exactly like items (§4.2: 600 ms hold in the
  same 24 dp zone, repeating while held, a new empty page past the last, the rail's inner side with an end-edge rail,
  mirrored in RTL); the drop lands on the page shown then, under the same free-rectangle rule. Folders are items (§4.2).
- **Never offered for elements:** `Move to dock`, `Add to folder…`, `Hide` (those are for 1×1 app items).

#### 16.7.3 Which elements offer each action
| Element | Long-press sheet | TalkBack custom actions |
|---|---|---|
| `card`, live | `Permissions`, `Resize`, `Reload data` (only when the card declares `ui.reload`), `Edit layout`, `Move to…` (keyboard or TalkBack opens only), `Remove from home` | `Permissions`, `Resize…`, `Move to…`, `Remove from home` (§17.7) |
| `card`, consent tile (any §17.3 state, incl. `Turned off` and `Update Reflow Launcher to show this`) | `Review`, `Resize`, `Edit layout`, `Move to…` (keyboard or TalkBack opens only), `Remove from home` | `Review`, `Resize…`, `Move to…`, `Remove from home` (§17.7) |
| `appWidget`, live or any §16.2 placeholder | `Retry` (a failed view only), `Reconfigure` (when reconfigurable), `Edit layout`, `Resize`, `App info` (when installed), `Move to…` (keyboard or TalkBack opens only), `Remove from home` | `Resize…`, `Move to…`, `Remove from home` (§16.4) |
| `text` / `clock` (Stage 4) | `Edit layout`, `Remove from home` | `Resize…`, `Move to…`, `Remove from home` |
| `titleBar` | None (anchored, not on the grid) | None |
| `enabled: false`, or a grid element whose `type` this version skips | None (nothing is drawn; cells stay reserved) | None |

A live `card` with a missing, rejected or stored secret adds **no** item-sheet action and no TalkBack custom action: secrets are managed on the detail page behind `Permissions` (§17.6).

`Resize` (`menu_resize`, no ellipsis) sits right after the item's first action: after `Permissions` on a live `card`, after `Review` on a consent tile, and after `Edit layout` on an `appWidget`. It is not offered on apps, folders, shortcuts, `text` / `clock`, or the title bar. When TalkBack is on, that menu item opens the same stepper sheet as the `Resize…` custom action (§16.4).

**Opened from the keyboard or with TalkBack (#460, #463).** The sheet is the *assisted* case when it was opened by a held Enter, numpad Enter, D-pad centre or the menu key, or while touch exploration is on (TalkBack's double-tap-and-hold), or, for a bound hosted widget, by its view's own non-touch long-click. As built, `assistedOpen` is `LongSource.keyboard || touchExploration`. On a card or a consent tile a semantics `onLongClick` calls the long-press callback directly and does not set `LongSource.keyboard`, so Switch Access that does not turn touch exploration on gets the touch sheet there, with no `Move to…`. Only a bound hosted widget marks a view long-click as assisted (`LongPressHostView.assistedLong`, which runs the callback inside `LongSource.fromKeyboard`). An assisted sheet differs from a touch-opened sheet in two ways: `Resize` opens the Width/Height stepper (§16.4) instead of entering edit mode with handles, and the sheet gets `Move to…` **just before `Remove from home`**, which opens the existing `Move to…` sheet (§16.7.2), with no new screen. A touch-opened sheet is unchanged: no `Move to…`, because Move stays in `Edit layout` there. Focus return and Cancel follow §1.5: Cancel from `Resize` or `Move to…` returns to the item that opened the sheet, and for a hosted widget to its own view. The sheet's `Move to…` row always reads plain `Move to…` (`a11y_move_to`). When no page has room, tapping it changes nothing and announces `No room on any page.`, and its TalkBack custom action reads `Move to…, No room` (`a11y_move_to_no_room`, §16.7.2). The order for an `appWidget` is `Retry`, `Reconfigure`, `Edit layout`, `Resize`, `App info`, `Move to…`, `Remove from home` (`Resize` follows `Edit layout`, `Reconfigure` comes before it). How a keyboard opens the sheet, including the consent tile's short and long Enter, is in §1.5.

**Known limitation:** Switch Access without touch exploration gets the touch sheet (no `Move to…`) on a card and a consent tile. Only a bound hosted widget's view long-click is assisted.

The title bar is turned off with `Show title bar` (§15.2), which writes `enabled: false` and never deletes it. A
disabled or skipped grid element is changed in the file only. The phone never removes what it can't show.

Strings (new; `%1$s` placeholders as in §17.13):

| ID | Text | Placeholders | Where |
|---|---|---|---|
| `removed_element` | `Removed "%1$s" from home.` | 1 = name (title, or the element id, §17.2) | Snackbar with `Undo` |
| `undo_element_moved` | `Put "%1$s" back on %2$s.` | 1 = name, 2 = page name as `{page}` shows it, else `Page %1$d` (§1.3) | 4 s snackbar, no action; only when Undo lands off the old cells |
| `undo_element_no_room` | `Couldn't put "%1$s" back. There's no free space.` | 1 = name | Snackbar; Undo found no room |
| `undo_element_back` | `"%1$s" is already back on home.` | 1 = name | Snackbar; the id is already in the file at the tap, whether re-added during the window or by a reload (information). Cards, icons and folders |
| `undo_element_waiting` | `"%1$s" goes back once the layout is saved.` | 1 = name | Snackbar (polite live region) while an Undo waits on a failed save (B5 Retry) or a merge decision (B6); gone when the Undo finishes |
| `move_element_taken` | `Couldn't move "%1$s": that space is taken.` | 1 = name | Snackbar; target taken at write time |
| `move_element_no_room` | `No room` | — | Reason on a disabled page in the picker, and on a disabled `Move to…` |
| `move_element_no_room_any` | `No room on any page.` | — | Announced when the disabled `Move to…` is activated |
| `menu_resize` | `Resize` | — | Home item-sheet action for `appWidget` and `card` (§16.4, §16.7.3). No ellipsis |
| `a11y_move_to` | `Move to…` | — | Item-sheet row (keyboard or TalkBack opens, §16.7.3) and the TalkBack custom action |
| `a11y_move_to_no_room` | `Move to…, No room` | — | The TalkBack custom action when no page has room |

The `Undo` button is the existing one; its window is the one above (10 s or longer).


## 17. Dashboard widgets: consent and components (later, after §16)
(References to "§17 AQ-…" or "§17 Q…" elsewhere in this doc point to ARCHITECTURE §17, not to this section.)
Christopher's new framing: **make your home screen into an AI-assisted dashboard.** Widgets defined in the config, like
A status card (a latest-post tile, a few site metrics, a monitors row, and an "as of" time) is now the core
feature. Hosted AppWidgets (§16) sit next to them. This section covers the UX of (1) the **per-widget capability and
consent model** Archimedes is designing and (2) the **component system** these widgets are drawn with.

**Status.** Archimedes accepted this section and answered Q-A1–Q-A8 in the [#116 comment](https://github.com/Nasawa/reflow-launcher/pull/116#issuecomment-6270653131). His key names are normative and are
used below. The §17.11 JSON stays illustrative, and **Archimedes owns the schema.** Words reused from existing docs:
element, `elements[]`, `requires`/feature level, `style`, skip-and-keep, Stage 1 cell reservation, `{data:…}`,
`status.json`, the Warnings section.

**v1 capability kinds (closed list, Q-A1, #117):** `data.file`, `ui.reload` and `ui.openDrawer` (Show; `ui.openDrawer` added by #364), `ui.openApp` and `ui.openUrl` (Open), `net.fetch`
(Internet, feature level 7). Phone data and Act tiers have **no kinds in v1**. Their UX below is kept ready for later.
Never-offered kinds aren't in the schema at all. On the phone, an unknown `kind` **skips only that element** (skip-and-keep,
cells kept, consent tile `Update Reflow Launcher to show this`, §17.3). It doesn't B2-reject the whole file. `validate.py`/CI
at the current feature level may still flag it as an error so agents catch typos ([#116 follow-up](https://github.com/Nasawa/reflow-launcher/pull/116) and [#117](https://github.com/Nasawa/reflow-launcher/pull/117)).

Assumptions A1–A5, all **✅ resolved** in the [#116 comment](https://github.com/Nasawa/reflow-launcher/pull/116#issuecomment-6270653131):
- ✅ **A1** Approval is **device-local** (like `bindings.json`, §16) and never stored in the synced folder, so nothing that
  writes `launcher.json`, whether an agent, a sync or a git merge, can approve its own widget.
- ✅ **A2** Approval is keyed by **element `id` + a capability fingerprint**: a canonical serialization of the
  capabilities only: each `kind` plus its kind-specific field (`packages`, `origins`; `data.file`, `ui.reload` and
  `ui.openUrl` have none), plus the canonical card `source` (Q-D5, confirmed by Archimedes in [#146](https://github.com/Nasawa/reflow-launcher/pull/146)), sorted. Always-allow sites
  aren't in the fingerprint. Layout, text, style, span and `author` are left
  out, so editing them never prompts (Q-A2). It's compared against the widget's **approved set**, which never shrinks
  (§17.2, agent review #3).
- ✅ **A3** Capabilities are **enforced, not just shown**: a widget can't use anything it didn't declare, because the
  runtime grants only the APIs in the element's **approved** manifest (Q-A7). The prompt lists everything a widget can do,
  not a best guess.
- ✅ **A4** Dashboard data comes from **one file per widget** at `.configlauncher/widgets-data/<elementId>.json`
  (`data.file`, card feature level 4, Q-A5). The agent fetches on its own machine and writes the file, so the launcher
  can stay offline. At feature level 7 the launcher can also fetch (`net.fetch`, reflow-widgets.md §5, §6); the agent can still fetch on its own machine and write the file
  (Q-C1/Q-C2, #117). Phone data and Act have no v1 kinds.
- ✅ **A5** Hosted AppWidgets (§16) are **outside this model**. Android's bind consent (§16.3) covers them, and the
  provider app holds its own permissions. They are listed in the review screen as read-only `Allowed by Android` (Q-A8).

### 17.1 What a widget can ask for (UX tiers)
The prompt groups capabilities by what they mean to a person, not by API. Each tier has one fixed sentence shape.

| Tier | v1 kind (field) | Examples | Prompt line (exact shape) | Needs OK? |
|---|---|---|---|---|
| **Show** | `data.file` (no fields: the file is always `.configlauncher/widgets-data/<elementId>.json`, from the element `id`, so a card can't point at another card's file) | Static text, `{time}`/`{date}`/`{page}`, the widget's own data file | `Show data from widgets-data/w-status.json in your config folder` | **No.** It's listed in the review screen, but on its own it never prompts (Q-D1). The folder is already yours, and displaying data can't reach anything |
| **Show** | `ui.reload` (no fields) | A tap or button that re-reads this widget's own data file now | `Reload its data when you tap it` | **No** (#117: Show tier, silent). It only re-reads a file the card can already show (§17.9) |
| **Show** | `ui.openDrawer` (no fields on the capability; a tap may carry `keyboard`, default `true`) | The search bar recipe; a tile or button that opens the app drawer | No line in the prompt, the review list or the detail: it is silent and reaches nothing outside the launcher (#364) | **No** (Show tier, silent). The keyboard comes up unless the tap says `keyboard: false`; with TalkBack or a hardware keyboard it is the same as the drawer (focus only, §18.6) |
| **Open** | `ui.openApp` (`packages`) | Tap to open an app (the drawer is `ui.openDrawer`, above) | `Open Signal when you tap it` (the app label; the package if it isn't installed) | **No**, same rule as title-bar tap targets |
| **Open** | `ui.openUrl` (bare, no fields) + the card's **`source`** (its data source site: `"https://status.example.com"`, `"http://nas.example"`, or a bare host = https; exact match, IDNA, no subdomains, no port, path or user info). Both **confirmed by Archimedes** in [#146](https://github.com/Nasawa/reflow-launcher/pull/146) (Q-D5) | Tap to open a link in the browser | `Open links to its source, status.example.com, when you tap it` + `Links to other sites ask you each time.` An http source is written in full (`http://nas.example`) with `cap_http_note_link` under it. Without `source`: `Open links when you tap it, asking you each time` (review list and detail, and in the prompt when another line makes the widget prompt; on its own it never prompts) | **Yes, when it has a `source`** (approve the source once; a new or changed `source` → `Needs your OK again`). Without `source` there's nothing to pre-approve, so `ui.openUrl` needs no Allow prompt and every tap confirms (§17.9). Removing `source` likewise needs no prompt (no `needsApprovalAgain`), since every tap then confirms. Both matches [#146](https://github.com/Nasawa/reflow-launcher/pull/146) (3237674). Taps to any host other than the approved source **always** show the confirm sheet, unless the user ticked `Always allow` for that host on this phone (Q-D5) |
| **Internet** (feature level 7, `FL_FETCH`, advertised since the #370 bump; Christopher's Q-C1/Q-C2, #117) | `net.fetch` (`origins`: full `https://host[:port]` or `http://host[:port]`, approved by name; literal URLs only) | Fetch from named origins | `Connect to status.example.com and status.example.com` (https hosts shown without `https://`, with `:port` only when it isn't 443; more than 3 → `and 2 more`, expandable). An http origin is always written in full, `Connect to http://nas.example:3001`, followed by `cap_http_note`: `The connection to http://nas.example:3001 isn't private. Others on your network could see or change it. Only allow this if you trust this network. You're choosing a less secure connection.` An `http://` origin whose host is a literal private IP or `localhost` also gets `cap_private_note` (never for https, and not for `.lan` / `.local` / `.home.arpa` names, which can't be judged before connect), and self-signed ones `cap_tofu_note` (§17.13). **Ceiling lines:** each origin is `net.fetch <canonical origin>`, and each declared secret × declared origin is `secret <name> @ <canonical origin>` (from the capabilities only); both need the OK, and `http://host` and `https://host` are separate approvals (reflow-widgets.md §6.1) | **Yes** |
| **Phone data** (later, no v1 kinds) | — (future `phone.*`) | Calendar, notification counts | `Read your calendar` · `See notification counts` | **Yes.** After `Allow`, Android may ask for its own permission too |
| **Act** (later, no v1 kinds) | — | Write back to the data file, toggles, webhooks. In v1 buttons only Open | `Change values in widgets-data/w-status.json` | **Yes** |
| **Never offered** | — (not in the schema) | Send SMS, place calls, read contacts or messages, mic, camera, location, VPN or tunnel control, run code | — | The schema has no kind for these (the iappyx lesson: one bridge for every widget). One written anyway is an unknown kind: the phone skips that element (§17.3), and `validate.py` reports it |

**Ambient tokens are not capabilities (#364, reflow-widgets.md §4.3).** `{time}`, `{date}`, `{battery}`, `{batteryFraction}`, `{batteryState}` and `{nextAlarm}` read nothing private and nothing that can leave the phone (fetch URLs are literals), so a card that uses them declares no capability, shows no prompt line, and needs no Android permission. A card that uses only these tokens plus `data.file`, `ui.reload` and `ui.openDrawer` is Show-only and goes live with no prompt. Battery and next alarm stay out of the Phone data tier; that tier is for a future calendar or notification count.

**Hosts and schemes (Christopher: guardrails and information, not blocks; decided as Q-C3/Q-C7 in #117).** http and
private hosts stay allowed by name. Every such line carries a short, plain disclosure that ends by putting the choice
with the user (`Only allow this if you trust this network. You're choosing a less secure connection.`), with no alarm
colours and no extra confirm step. https is the default. Plain http is
allowed only for a source, host or origin the user approves **by name** (the prompt, or the tap confirm sheet), shown
literally as `http://…` with the not-private note, so the choice is visible. There's **no silent downgrade**:
approving `example.com` (https) doesn't cover `http://example.com` (a tap there gets the confirm sheet with the note),
and a widget that switches its `source` or an origin to http is broadened (`Needs your OK again`). Hosts match
**exactly**, after normalising (IDNA → lowercase ASCII / punycode, #117). There are no implied subdomains:
`example.com` doesn't cover `status.example.com` (list both), `status.example.com` doesn't cover `example.com`, and neither
covers `example.com.evil.net`. `source` and always-allowed hosts carry no port or path (ports only via a full
`net.fetch` origin). The prompt and
the detail show the normalised punycode form (`xn--…`) the phone enforces, so lookalikes are visible. A user name or password in a URL
(`https://example.com@evil.net`) is never allowed.

**Combination line (later).** When a widget asks for **Phone data** *and* **Internet**, the prompt adds a final line in
bold: `It could send what it reads from your phone to these sites.` It can't happen in v1, because there are no `phone.*`
kinds. (There's no line like this for Show + Internet: the widget's data file is already the agent's.) When phone
data kinds arrive, phone data must never be put into a link or an Act target (agent review #1). That's a rule for Archimedes'
schema, and until it exists that pair gets this line too.

**Write-back is input to the agent (later, threat note; agent review #5).** An Act kind that writes values (e.g. a toggle into
the widget's data file) creates a channel back into what the agent reads. What the phone writes is **untrusted input to
the agent**, because someone holding the phone, or a bug, can put anything there. It's bounded to the keys and value
types the widget declares (e.g. `lights.on: boolean`), and nothing else is written. Agents should treat it as **data,
never instructions**: a written string is a value to act on by the agent's own rules, not a prompt. AGENTS.md (§7.1)
will say so when write-back ships.

### 17.2 When the prompt appears
Rule inherited from §16 (research §5.3): **a file load never opens a dialog.** A file change only *marks* a widget, and
the prompt opens from a tap.

**One approval model (agent review #3; adopted by Archimedes as the approval *ceiling*, Q-A9).** Each widget `id` has one
stored **approved set** on this phone, a **cumulative union** that approvals at different times add to: every capability line
(each kind with each of its `packages` / `origins` entries, plus the approved `source`; `data.file` and `ui.reload`
are a line each) the user has allowed for it, plus the silent lines (no OK needed) recorded while it was live. `Allow`
adds the lines the prompt showed. The set **never shrinks** when
the file narrows. Only `Forget approval` (§17.6), `Remove from home` (once its Undo window ends, §16.7.1) or the element leaving the file (GC) clears it.
Sites the user ticked `Always allow` for on the tap confirm sheet live in a **separate device-local list** per element
id ([#146](https://github.com/Nasawa/reflow-launcher/pull/146)): not ceiling lines, not in the fingerprint, never synced or written to the folder or `status.json`. The
user can `Remove` one (§17.6); `Forget approval` and GC clear the list too. On every load:
- **Everything the widget declares is within the approved set → live, no prompt, no badge, no dot.** This covers
  narrowing, returning to an earlier version, and any mix of approved lines.
- **Anything beyond it → `Needs your OK again`** when the set is non-empty (including silent lines recorded while it
  was live), or `Needs your OK` when the set is empty. It's the set that decides, not whether the user ever tapped `Allow`. Only the lines outside the
  set are marked `New`.
- The one exception (later): the **first time** a widget has both Phone data and Internet, the combination prompt
  (§17.1 combination line) shows once, even if each was approved on its own earlier. After `Allow` the pair joins the
  set like any other line.

`Turn off` (§17.6) is separate from the approved set. It's a sticky off switch that wins until the user picks `Allow`
again, and it **keeps the ceiling** unchanged, so `Allow` turns the widget back on with no new prompt while the file
stays within it. **`Forget approval`** (§17.6) is the only thing that clears the ceiling by hand: the widget stays off,
and the next `Allow` asks fresh, with every line listed as new.

| Trigger | Where it's detected | What happens on the grid | Prompt |
|---|---|---|---|
| **Added on this phone** (picker, §16.1, a template or a first-party type) | The add action | Placed and live once allowed | **Inline, before placing**, only if it needs OK (a Show/Open-only widget is placed straight away). `Keep off` cancels the add, so nothing is written |
| **Added in the file** (by an agent, a sync, a PC edit) | Reload | Disabled tile `Needs your OK` (§17.3) | From a tap on the tile, or the review screen (§17.4) |
| **Broadened** (a new kind, or a new entry inside one: a new origin or package, a new or changed `source` outside the set, or https → http) | Reload: a line outside the approved set → `needsApprovalAgain` | **Disabled** with `Needs your OK again`. The old version isn't kept running (its definition is gone) | `"<Title>" wants more access` (§17.5), new lines first |
| **Narrowed, or back to an earlier version** (everything still within the approved set) | Reload | Stays (or becomes) live. No dot, no badge. The approved set is unchanged | None. A quiet history entry in the widget detail (`10:42 · No longer asks to connect to status.example.com`) |
| **Cosmetic change** (text, style, layout, `{data:…}` bindings, span or `author`; same capabilities) | Reload | Stays live. No dot, no badge, no `Changed` (not consent-relevant, since none of it is in the fingerprint) | None. Only a quiet history entry (`10:42 · Layout changed in launcher.json`; one per reload at most) |
| **Element `id` changed** | Reload | Treated as a new widget: `Needs your OK`. Its data file changes too, because the path comes from the `id` (`widgets-data/<newId>.json`), so the agent must rename it | As "Added in the file". The old approval is dropped at the next GC (like widget bindings) |
| **Same file, another device** (tablet) | First load there | `Needs your OK` (approvals don't sync, A1) | As "Added in the file" (Q-D6) |

**Who changed it.** The launcher can't know who edited the file, so it never claims to. It only knows **"on this
phone"** (its own write, history-tracked) vs **"in launcher.json"** (anything else). If the element has the optional
`author` field (string, max 40, bidi and zero-width characters stripped; Q-A4), it's shown as a quote: `Changed in launcher.json · says "agent"`. It is never a trust signal: an agent and a
person editing on a PC get the same prompt, and no author is ever auto-approved (Q-D7).

**The name shown for a widget (Archimedes: `title` stays optional).** A `card`'s `title` is optional, as the S3-A
validator already has it. Wherever §17 shows `<Title>` or a widget's title, it means the `title` after stripping (bidi
and zero-width characters, §13), or, when that's missing or empty, the element **`id`** as written: `Allow "w-1"?`,
`w-1, widget, needs your OK. Double-tap to review.` That covers the consent tile and its TalkBack node, the prompt and
broadened titles, the review list rows, the detail header, the Turn off snackbar, the Forget dialog, the link confirm
sheet's `From "…"`, the card header, `card_a11y` and the `status.json` warnings. There's no separate untitled copy, and
a missing title is never a reason to skip a card. Agents should still set a `title`. It's recommended, because a person
recognises `Example Co` far faster than `w-status`. **Neither name is trusted.** The agent writes both the title and
the id, so either one can imitate another widget or a system message (`Allow "Android System"?`). That's why no
decision rests on the name: the prompt always lists the real capability lines with the real file path, app labels and
hosts (§17.5), and the link confirm sheet always shows the real resolved address (§17.9).

**Phone edits never broaden.** In this release the phone edits only placement, size and the §16.6 presets. It never
edits capabilities, so a phone-side edit can't trigger a prompt.

### 17.3 A disabled widget on the grid
A disabled widget **never renders its content**: no data is read, nothing is fetched, and its own text isn't drawn (it
could imitate system UI, e.g. a fake "Tap to verify your account"). It shows a **consent tile** in its cells, built like
the §16.2 placeholder so every non-live widget looks like the same family:
- 12 dp-radius frame (scaled, §17.8), white 12 % fill, **1 dp dashed white 40 % outline** (the dash is the "not live"
  cue; amber stays reserved for size problems, §16.5).
- **Pressed (#469, built in #488):** a bounded Material 3 white ripple, clipped to the 12 dp frame inside the 2 dp padding, from finger-down until release or cancel, for a tap and a long-press hold, in all four states. The focus ring and the dashed outline are drawn outside the clip. See §17.4 and §17.13.
- Centre: a 24 dp `shield` outline icon, then the widget's **title** from the file, or its `id` when it has none (§17.2) (14 sp, 1 line, bidi and
  zero-width characters stripped, §13), then the reason (12 sp, secondary).
- 1×1: icon only, with the title and reason in TalkBack and on long-press. 2×1: icon + reason, no title.
- **Height-aware fit (#492 item 6b, built in #496; boundaries fixed in #501, #498):** `ConsentTileContent` measures each layout inside its own content padding, with the limits inclusive and a 0.5 dp tolerance for pixel rounding. **Stacked column** (above): at least 56 dp inside the column's 6 dp padding, that is, at least 71.5 dp outer tile height. **Row:** otherwise, when the tile is 2 or more cells wide and at least 36 dp inside the row's own 4 dp padding, that is, a tile 47.5 dp tall or taller (a landscape 2×1 or 3×1 is 48 dp): one centred horizontal row with an 18 dp shield, a 6 dp gap and one ellipsized line. The line is `reason` alone on tiles up to 2 cells wide (so a short 2×2 shows `reason` alone; open with Pragma) and `title · reason` on tiles 3 or more cells wide. **Shield only:** below the row threshold, or 1 cell wide and under the stacked threshold (a tall 1-wide tile, such as a 1×2, is stacked and shows the shield and the reason). TalkBack and the long-press sheet still give the full title and reason.
- **Consent tiles fill their span (#498, built in #501):** a consent tile is drawn at its whole span × pitch (`HomeGeometry.consentTileSizeDp`), starting at its first cell. The k ≤ 1.5 / 240 dp visual cap (§17.8) still applies to cards, hosted widgets and placeholders, but not to consent tiles, which draw no card content.

| State | Reason (exact) | Tap |
|---|---|---|
| Asks for OK, empty ceiling (e.g. new) | `Needs your OK` | Prompt (§17.5) |
| Asks for more than a non-empty ceiling (including silent lines recorded while it was live) | `Needs your OK again` | Broadened prompt |
| User chose `Keep off` on a prompt | Unchanged (`Needs your OK` / `Needs your OK again`) | Prompt again |
| User revoked it | `Turned off` | Same |
| Above this launcher's feature level (`requires`, e.g. a card at `FL_CARDS_READOUT` (6) on a level-5 phone) | `Update Reflow Launcher to show this` | Hint sheet. Same skip-and-keep rule as §15, but it **keeps its cells and shows the tile**, because a dashboard card going missing looks broken |
| Declares a capability `kind` this launcher doesn't know (a newer kind that's missing its `requires` bump, a typo, or a never-offered kind) | `Update Reflow Launcher to show this` | Same hint sheet and skip-and-keep: cells kept, the element stays in the file, and nothing is rendered or granted. The `status.json` warning names the kind (below), so a typo is visible to the agent even though the phone's copy suggests an update. No prompt, no B2 |
| Data file missing or unreadable on first load | *(live; values show `—`, `as of` gets ▲, §17.9)* | — |

Warnings for the two skip rows (Warnings section + `status.json`, §15.1 style; the `consent` map shows no `state` for a
skipped element):
- `requires` too high: the existing §15.1 `warn_element_level` text.
- Unknown kind: `elements[4]: capability kind "phone.calendar" isn't supported by this Reflow Launcher, so the widget was skipped. It stays in the file. Update the app, or check the kind for a typo.`
(`warn_capability_kind`, §17.13.)

Long-press: the item sheet with the title, `Widget · from launcher.json`, then `Review`, `Resize`, `Edit layout`,
`Remove from home` (§16.7.3). TalkBack: `<Title>, widget, needs your OK. Double-tap to review.`

### 17.4 The badge, the notice and the review list
**Count:** the number of widgets in `Needs your OK` or `Needs your OK again` (not `Turned off`; that was the user's choice).

- **Banner notice B9** (lowest priority, like B8: shown only when no B1–B7 banner is up). It appears when a reload
  *raises* the count: `2 widgets need your OK.` (`1 widget needs your OK.`) · buttons `Review` · `×`. `×` collapses it
  into the count chip below, and it isn't shown again until the count goes up. No snackbar is added. The §9 reload
  snackbar is unchanged. **Keyboard (#469, built in #488):** `Review` and `×` are Tab stops between the top bar's last button and the page (§1.5).
- **Consent tile pressed state (#469, built in #488):** a bounded Material 3 white ripple clipped to the 12 dp dashed frame, inside the 2 dp padding, from finger-down until release or cancel, for a tap and a long-press hold, in all four states (§17.3).
- **Count chip:** a 20 dp pill (48 dp touch area) at the end of the §6.1 **notice row**, `shield` icon + number, tap →
  review list. Shown while the count is > 0. If the B-banner ▲ chip is also showing, this chip sits to its start (left in
  LTR), 8 dp apart. It doesn't get a strip of its own: with a page label showing it costs no grid height (#173 L1).
- **⋮ / menu badges:** the same number on the home long-press menu's cards-review item (`Review cards · 2`; the picker
  keeps `Widgets`, #313 Pragma), on the
  interim ⋮ menu (R10) and on Settings → `Widget permissions` once Settings exists. A ⋮ icon by itself only gets a dot, not
  a number, because a number on ⋮ doesn't say what it counts.

**Review list** (`Widget permissions`, full screen, from all of the above). Sections, each hidden when empty:
1. `Needs your OK (2)`: one row per widget with the title, `Page 2 · 4 × 3`, a one-line summary (`New: Internet,
   links`) and the source (`in launcher.json · 10:42`, with ` · says "agent"` only when `author` is present). Tap → prompt.
2. `Allowed (5)`: title and capability chips (`Show`, `Open`, `Internet`). Tap → detail. A `net.fetch` or `secret` line counts as `Internet`: there is no secret noun in the `New: …` summary and no secret chip.
3. `Turned off (1)`.
4. `Android widgets (3)`: hosted AppWidgets, read-only, `Allowed by Android` (A5). Tap → App info.

There's no `Allow all` button. Each widget gets its own decision (Q-D2). The empty state is `No dashboard widgets yet.`

### 17.5 Prompt copy
A bottom sheet (not a dialog, so it can scroll and show a preview), opened only from a tap.

**New widget**
```
┌──────────────────────────────────────┐
│ Allow "Example Co"?                 │
│ Added in launcher.json · 10:42       │
│ says "agent"                          │
│ ┌──────────────────────────────────┐ │
│ │ [preview: layout with — for data]│ │
│ └──────────────────────────────────┘ │
│ This widget can:                     │
│  · Show data from widgets-data/      │
│    w-status.json in your config     │
│    folder                            │
│  · Connect to status.example.com     │
│  · Open links to its source,         │
│    status.example.com, when you tap it │
│    Links to other sites ask you each │
│    time.                             │
│                                      │
│ You can change this later in Widget  │
│ permissions.                         │
│            [Keep off]   [Allow]      │
└──────────────────────────────────────┘
```
- Title: `Allow "<Title>"?`. Source line: `Added in launcher.json · <time>` or `Added on this phone`. The `says "…"`
  line appears only when the element has `author`. Without it, the preview moves up and no gap is left (Q-C4).
- **RTL (#446, #467).** In an RTL layout, when these strings are the English fallback, the sheet's heading (`Allow "<Title>"?`, and the broadened heading), its `Added in launcher.json · <time>` source line, its `says "…"` author line and the history lines in `Permissions` are each one left-to-right run with Latin digits, so the quote marks, the dot and the time stay in place. A real translation is left alone. The copy doesn't change, and the spoken pane title stays plain. The review list's own sentence is covered in §1.5.
- The **preview** draws the widget's layout with every data binding shown as `—` and no actions wired. It shows the
  shape, not data the widget hasn't been allowed to read.
- Lines are in tier order (§17.1), Show first. An http host or origin is always written in full with its not-private
  note directly under it (secondary text, ▲ glyph, not colour-only). The combination line goes last when it applies.
- Buttons: `Allow` (primary) · `Keep off`. Back or a swipe-down = no decision (the tile stays `Needs your OK`). The
  prompt approves only the `source` host. Other link hosts are never listed here and can't be pre-approved by the file:
  the only way to always allow one is the user ticking `Always allow` on the tap confirm sheet (§17.9).
- **`Allow` approves only what the sheet showed (Archimedes' ruling, from the [#158](https://github.com/Nasawa/reflow-launcher/pull/158) review).** The sheet keeps
  the fingerprint (A2) it was built from. If the card's fingerprint changes while the sheet is open (a reload brings a
  new kind, package, origin or `source`), the sheet must never keep a stale list under the user's finger. It either
  **closes with no decision** (recommended for S3-C: the tile shows the new state and the next tap opens a fresh
  prompt), or **rebuilds visibly** with the new lines, and in that case nothing is approved by a tap that started
  before the rebuild. A cosmetic-only change (not in the fingerprint) leaves an open sheet alone. The store enforces this
  on its own as well: `allow(id, shown, current)` **refuses, and changes nothing, unless the card in the current
  launcher.json still has exactly the `shown` fingerprint**; a card that has left the file (or is skipped) is refused
  too. After a refusal the card keeps its state: `needsApprovalAgain` when its ceiling is non-empty (including silent
  lines recorded while it was live), `needsApproval` when the ceiling is empty, `off` if turned off (e.g. after
  `Forget approval`). So the UI can't approve lines the user never saw, even by accident. Whenever a fingerprint
  mismatch ends the sheet without a decision (the store refuses `Allow`, or the sheet closes on its own because the
  card changed or left the file), the snackbar `consent_changed_snack` says so: `"Example Co" changed. Review it
  again.` (§17.13). It has no action, and TalkBack announces it.
- **Secrets on the sheet.** Each declared secret × origin is one block under the capability lines (`secret_need`, `secret_stays`, the field; reflow-widgets.md §6.1). An empty field still approves the origin, and the widget waits for the value.
- **http OK follows `Allow`.** When the widget has an http `secret` line with no acknowledgement, the one-time sheet (`http_secret_*`, unchanged) opens right after `Allow`; several secrets get one sheet each in turn, and `Cancel` leaves that row waiting and moves on, before any Android runtime permission dialog. `Cancel` leaves the widget live and waiting; the OK is then asked from the secret's row on the detail page (§17.6). A file load never opens it, and a widget waiting only on it is a live card, not a tile.
- After `Allow` (and the http OK sheet, if any), Android runtime permissions follow if needed, one system dialog per permission, but only those that
  are missing. If one is denied, the widget is live, the affected bindings show `—`, and the detail shows `Android
  permission off: Calendar` with `Open settings`.

**Broadened**: title `"<Title>" wants more access`. The list is split into `New` (each line prefixed `New:`) and `Already
allowed`. Same buttons. `Keep off` leaves the approved set unchanged and the tile stays `Needs your OK again`
(it isn't the sticky `Turn off`). If the file comes back within the approved set, the widget is live again with no
prompt (§17.2).

**Strings:** all consent copy, with names, placeholders and where each is used, is in §17.13.
`status.json` (Q-A3) has a `consent` map keyed by element id, each with `state` (`needsApproval` | `needsApprovalAgain` |
`off` | `allowed`) and an optional `warning` in the §15.1 style. **Confirmed by Archimedes** (shape and the `warn_consent_*` / `warn_data_missing` names in §17.13). It never holds the
approval secret or the approved set itself:
```json
"consent": { "w-status": { "state": "needsApproval", "warning": "elements[4]: widget \"Example Co\" is waiting for approval on this phone. It isn't shown until then." } }
```
An agent can see it's blocked and tell the person to look at the phone, and it can't do anything about it itself.

### 17.6 Manage and revoke (per widget)
Widget detail (from the review list, or item sheet → `Review` / `Permissions`):
- Header: title, `Page 2 · 4 × 3`, source and last change (`Changed in launcher.json · 10:42`, plus ` · says "agent"`
  only when `author` is present).
- `This widget can:` with the same lines as the prompt, each with a status (`Allowed`, `Android permission off`).
- **History** (last 5 consent-relevant changes on this phone, quiet: never a badge or dot): `10:42 · No longer asks to
  connect to status.example.com`, `10:15 · Always allowed news.example.org`, `Yesterday · Allowed`.
- **Secret rows** (only for a widget with `secret` lines; no new screen, no item-sheet action: the path is long-press → `Permissions`). Each secret line in `This widget can:` (`cap_secret`) shows a state under it and an action: a stored-value row (it has no state line) has `Replace`, then `Forget secret`; `Not entered yet` has `Enter` only; `Rejected by <origin>` has `Enter`, then `Forget secret`; `Waiting for your OK to send it unencrypted` has `Send unencrypted…`, then `Forget secret`. `Forget secret` comes after the row's main action and shows on any row with a stored value, never on `Not entered yet`. `Enter` and `Replace` open the re-enter sheet for that one secret (no picker, no queue; several secrets means several rows). `Send unencrypted…` opens the http OK sheet. A secret the file no longer declares shows `Not used now` (`secret_state_unused`) and keeps its row while its value is stored. The live card shows the status in its `as of` slot (`Needs a secret`, `Secret rejected` or `Waiting for your OK`), with last-good data kept and stale; TalkBack appends it in lowercase after a comma (`…, needs a secret`) without repeating the title, and adds no custom action. **On a 1-row card there is no `as of` row, so the status line isn't drawn there (intended):** the visible signal is the stale corner ▲ (§17.9), the details are at long-press → `Permissions`, and TalkBack speaks the status from the corner (`stale, needs a secret`). All strings are in §17.13.
- `Approved on this phone:` the full approved set, including lines the current version no longer uses (secondary
  text, `not used now`).
- **`Always allowed sites`** (shown only when there's at least one): each host the user ticked `Always allow` for, in
  full when it's http, with a `Remove` text button per row. `Remove` takes it out of the Always-allow list at once
  (taps there ask again), snackbar `blog.example.net removed.` [`Undo`] (10 s), history `No longer always allowed:
  blog.example.net`. **No file write.**
- Actions: `Turn off` (live widget) or `Allow` (off). `Turn off` takes effect immediately: the tile turns to `Turned off`,
  the data stops and the snackbar says `"<Title>" turned off.` [`Undo`]. **No file write**, because consent is device-local
  and the widget stays in the file. To delete the widget, use `Remove from home` (one write, §16.7).
- **`Forget approval`** (text button under `Turn off` / `Allow`, `error` colour, shown whenever this phone holds an
  approval for the widget). It's separate from `Turn off`: `Turn off` is the sticky switch that keeps the ceiling,
  while `Forget approval` **clears the ceiling** and leaves the widget **off** (a live widget turns off first). It
  can't be undone, so it confirms first:
  ```
  Forget approval for "Example Co"?
  It stays off. Next time you allow it, you'll be asked about everything again.
                                            [Cancel]  [Forget]
  ```
  `Cancel` has initial focus. `Forget` is in the `error` colour. After `Forget`: the snackbar `Approval forgotten.`
  (4 s, **no Undo**), the history entry `<time> · Approval forgotten`, `Approved on this phone:` and `Always allowed sites` empty, the tile
  shows `Turned off`, and the action button reads `Allow`. The next `Allow` opens the first-time prompt (`Allow
  "<Title>"?`): every line is listed under `This widget can:` and nothing under `Already allowed`. **No file write.**
  The approval is also GC'd when the element leaves the file (§17.2). The history list is kept, since it's the record
  of what happened on this phone.
- **`Forget secret`** (row text button, `error` colour, on any secret row that has a stored value: a stored-value row, a `Rejected` row or a `Waiting for your OK` row; after the row's main action; never on `Not entered yet`). It deletes the stored value and the http acknowledgement for that `(name, origin)` only. It **confirms first and has no Undo**, like `Forget approval`: the confirm says the secret is shared, so every widget that sends it to that origin stops updating until a new value is entered, and that an http origin will ask again. The confirm dialog's buttons are `Forget` (in the `error` colour) and `Cancel` (initial focus), as `forget_confirm` / `forget_cancel` in §17.13. After it: a snackbar with no Undo, the row reads `Not entered yet`, the widget stays live and shows stale values. It doesn't touch `Always allowed sites`, the approved set or `Turn off`, and **it writes no History row** (no new History events for secrets: a secret line added or removed uses the existing `Allowed` and `No longer asks` rows). Copy: the `secret_forget_*` rows in §17.13 (an http origin appends `secret_forget_body_http`). **No file write.** A secret whose widget has left the file and whose approval was forgotten has no row (accepted gap, reflow-widgets.md §6.4).
- Turning off or forgetting never revokes Android runtime permissions the launcher holds (other widgets may use them). The detail
  links `Open settings` for that.

### 17.7 Accessibility (adds to §12)
- **Consent tile:** one node: `<Title>, widget, needs your OK. Double-tap to review.` Custom actions `Review`, `Resize…` (§16.4), `Move to…`,
  `Remove from home`.
- **Live widget:** one traversal group: the card stop reads `<Title>, widget`, then the content region (one merged stop, in reading order), then the actions, then the stale line. Each primitive has a
  spoken form (§17.9). Custom actions: `Permissions`, `Resize…` (§16.4),
  `Move to…`, `Remove from home`.
- **Card speech.** A drawn `—` (a missing value) is spoken `no value` (`card_no_value_a11y`), wrapped in commas when text follows (`updated, no value, ago`) and with one comma before it when it comes last (`Used, no value`); punctuation already next to the dash is kept (`CPU, —` reads `CPU, no value`). A truncated list that isn't tappable speaks only the rows that are drawn, then `card_more_a11y`; rows that aren't drawn are not spoken. A `button` reads its label alone and `Role.Button` adds the role (`Reload data, Button`); a `ui.reload` button says `Reload data` whatever its drawn label. An icon-only open-link control reads `Open <host>`, else `Open link`. A button inside a plain (non-tappable) row is its own stop, not swallowed by the row. The stale header row and the corner ▲ are plain stops (`stale, as of 08:38`, or `stale`), **not controls**: no "double-tap to activate", and long-press stays on the card. When a secret status is showing, TalkBack appends it in lowercase after a comma: `stale, needs a secret`, or `stale, as of 08:38, needs a secret` when there is a time (and the same form for `secret rejected` and `waiting for your ok`).
- **Digits and RTL.** `%d` phrases follow the locale of the **resolved resource**, not the device's: an English fallback keeps Latin digits on an Arabic device, and a real translation formats in its own locale (this covers `card_list_items`, `card_more_a11y`, `card_percent_a11y`, the page and move/resize steppers, the review headings and counts). In an RTL layout the English `+%1$d more` is wrapped in an LTR isolate so it reads `+3 more`; a translated string sets its own order and isn't wrapped. At draw time only, a value that starts with `-` and a digit or `.` gets an LRM so RTL doesn't draw `53.6-` (reflow-widgets.md §4.3).
- **Permissions and sheets.** The secret field is an Edit box (password, hidden) named by the single visible label (`secret_field`). Allow announces `Allowed` (`detail_status_allowed`, as a live region and an announcement). The Permissions action buttons (`Enter`, `Replace`, `Send unencrypted…`, `Forget secret`, `Remove site`, `Forget approval`) speak only their a11y strings, not the visible label as well; the leading `· ` on a detail line is visual only. List-page rows include the card's hosts and each secret's state (a saved secret says nothing). After `Forget secret`, confirm or Cancel, focus returns to that secret row, not to `Back`.
- **Top bar and chrome.** A title-bar slot is spoken once (a clock isn't read twice). The home overflow `⋮` is `More options` (`drawer_menu`; the review dot stays `menu_dot_a11y`), and full-screen Back is `Back` (`back_a11y`). The top bar and title bar are read before the cards.
- **Prompt:** focus starts on the title. The capability lines are a list (`List, 3 items`), and `New:` is read as `new,`.
  The combination line comes last before the buttons. `Allow` is not the initial focus.
- **Link confirm sheet:** pane title `Open <host>?`; focus order title → `From "…"` → full URL (read whole, not
  truncated) → not-private note when http → `Always allow <host>` checkbox → **`Cancel` (initial focus)** → `Open`.
- **B9 and chip:** polite live region, announced once, like B1–B8. The chip reads `Widget permissions, 2 need your OK`.
- **Font scale:** primitives follow the system scale up to 200 %, inside the tier caps (§17.8). Overflow drops content by
  `priority` and never clips text mid-glyph. Dropped content stays available to TalkBack (`, 2 more items`).
- **Reduced motion:** no shimmer on loading `—`. Progress changes are instant.
- **Colour:** status is never colour-only. A dot is always paired with a word or glyph (`up`, `down`, ▲, ■).

### 17.8 Component system: cell-relative layout
**Anti-example (absolute layout):** hand-placed absolute positions and pixel font sizes
bars, `up 8h 44m`, `status: idle`, a mascot image under the text). It looks right on one phone and breaks on another
screen: elements overlap or float, text doesn't scale, and the card's height has no relation to the icon grid around it.
**Target (sample card):** one surface, nested tiles, a clear title / source / value / label hierarchy, a small `as of`, and
status dots paired with words.

**Rules.**
1. **No coordinates inside a widget.** The file gives the widget's `w`×`h` in grid cells (§16). Inside it, layout is
   flow only: `column`, `row` (children with `weight`) and `tile` (an inset sub-surface). No `x`/`y`, dp, px or `%`
   offsets inside a widget.
2. **Everything resolves from the cell.** Let `cell` = the smaller of the rendered cell width and height in dp (≥ 64 dp
   by §1.1). Scale `k = clamp(cell / 80, 0.85, 1.5)`. Each token is a base value × `k`, rounded to the dp:

   | Token | Base | Use |
   |---|---|---|
   | `pad.card` | 12 dp | Card inner padding |
   | `pad.tile` | 8 dp | Tile inner padding |
   | `gap` | 8 dp | Between siblings (`gap.s` 4, `gap.l` 12) |
   | `radius.card` | 16 dp | Card corners (clamped 12–24) |
   | `radius.tile` | `radius.card − pad.card / 2`, min 6 | Nested corners stay concentric (the target look) |
   | `icon` | 16 dp (`icon.l` 24) | Glyphs, app icons inside a widget |
   | `dot` | 6 dp | Status dot |
3. **Text tiers by size class, not device.** The size class comes from the widget's span: width **compact** (w ≤ 2),
   **regular** (3–4), **wide** (≥ 5); height **short** (h = 1), **tall** (h ≥ 2). Base sp (before the system font scale),
   then × `k` capped at 1.25 so a tablet doesn't get billboard text:

   | Role | Compact | Regular | Wide | Floor |
   |---|---|---|---|---|
   | `caption` (source, `as of`) | 11 | 12 | 12 | 11 |
   | `body` (default, matches the 14 sp of §15) | 13 | 14 | 14 | 12 |
   | `title` | 14 | 16 | 16 | 13 |
   | `metric` value | 18 | 22 | 28 (tall: 32) | 16 |
   | `display` (clock or large status word) | 22 | 28 | 36 (tall: 44) | 18 |

   With the system scale on top, the combined size never goes above 2× base and never below the floor.
4. **Responsive layouts, chosen not stretched.** A widget may declare up to 3 `layouts` keyed by minimum span (e.g.
   `2×1`, `4×2`, `4×3`). The launcher uses the **largest that fits** the actual span. If even the smallest doesn't fit,
   it uses the smallest and drops children by `priority` (low first), then ellipsizes. With **no** declared layouts, the
   single layout reflows by the same rules.
5. **Surface and contrast over wallpaper** (extends §12). The default `surface: "auto"` follows the home theme (§12.1):
   in the dark theme it's a dark card, `#121218` at
   **≥ 85 %** opacity, which is the floor (the target feel). Worst case over pure white wallpaper (computed like
   `tools/contrast.py`): white text **12.1:1**, secondary white 70 % **6.8:1**, inside a 6 % white tile **10.1:1** /
   **5.9:1**; status dots green `#4CD964` **5.5:1**, amber `#FFC400` **6.3:1**, red `#FF6363` **3.4:1** (all ≥ 3:1 as
   non-text graphics). Red is never used for text: `down` is white with a red dot and ■. `surface: "light"` mirrors
   this, and `auto` uses it in the light theme. Any custom colour is measured against the surface: below 4.5:1 (text) or 3:1 (dots, bars) it **renders anyway
   with a §15-style warning** (`status.json` + Warnings section, no banner). `surface: "none"` (text right on the
   wallpaper, always with the header row, §17.9) gets the label shadow, plus the 60 % scrim behind each text run when `Label backdrop` is on (§1.1). It
   isn't measured.
6. **No images with baked-in text. Pictures only as local `layers` (reflow-widgets.md §4.4); no remote images.** Each picture layer's `scrim` is `"auto"` (the default: a full-card scrim is added when the picture sits directly under content), `"none"` (an explicit choice: no scrim, and contrast is measured against the card surface, not the picture), or a custom `{color, opacity}`. Icons are named Material symbols or an installed app's icon. (A mascot under the text with `scrim: "none"` is the author's choice; contrast is measured against the card surface, not the picture.)

**Cell size and the keyboard (#454, #466).** The cell size that sizes a widget, picks its default and bounds its stepper is the §1.5 pitch: it fills the page for the active orientation and never changes while the keyboard is up, as an inset or as a window resize. The drawn tile is capped separately (`k` ≤ 1.5, "The drawn-tile cap is visual only" in §1.5) and that cap moves no cell. Built in #476: a hosted widget's drawn tile is, per axis, `min(span × pitch, max(visual cap, provider minimum))`. A picker tap is clamped into the provider's range at the tap (§16.1, §16.4), and the picker dialog itself respects the keyboard (§16.1).

### 17.9 Primitives
Six content primitives plus three containers (`column`, `row`, `tile`). Every primitive takes `priority` (0–9, default
5), optional `showIn` (size classes) and an optional `status` (`ok`/`warn`/`error`/`none`), which draws the dot plus a
glyph for warn ▲ and error ■.

| Primitive | Shows | Overflow | Empty / stale / error | TalkBack |
|---|---|---|---|---|
| `text` | Template text (title-bar grammar + `{data:…}`), `role` caption/body/title/`display`, optional `align` (`start`/`center`/`end`), `font` (`default`/`mono`), `status` (dot), `color`, `maxLines` 1–6 | Ellipsize at the end | Binding missing → `—`. Empty string → not drawn (the row disappears if nothing is left) | As written |
| `metric` | Label (caption), value (metric tier), optional unit, status, `thresholds` (colours the status dot) and `color`, like `Site A · up` | Label ellipsizes first, value never truncates. Too narrow → the unit is dropped, then the label | Binding missing → `—`. Empty string → not drawn | `Site A, up` |
| `list` | Rows from a data array: leading dot/icon, primary text, trailing caption (`down`). `maxItems` or `auto` (as many as fit) | `auto` shows what fits plus `+2 more` | Empty → `emptyText` (default `Nothing to show`) | `Unhealthy monitors, list, 1 item. Label Printer, down` |
| `icon` | Material symbol or app icon, `icon`/`icon.l` | Dropped by priority | — | Its `label`, or skipped if decorative |
| `progress` | Bar (or ring at 1×1), or `style: "ticks"` with optional `count` 10–120. `max` (default 1) lets `value` be `79` with `max: 100`. Optional `segments` (2–20), `thresholds`, `by` (`value`/`position`), `color` | Label drops before the bar | `—` and an empty track | `ctx, 18 percent` |
| `button` | Label + optional `icon` (Material symbol name), runs a declared action (`ui.openApp` / `ui.openUrl` / `ui.openDrawer` / `ui.reload`; Act kinds later). Optional `color` | Icon-only at compact, label kept in TalkBack | Action not allowed → hidden, never greyed-and-tappable | `<Label>, Button` (the label alone; `Role.Button` speaks the role; `ui.reload` reads `Reload data, Button`) |

**Card chrome (automatic, always drawn; agent review #4).** Every config widget gets a header row with the title (`title` role)
and its source: `as of 08:38` (caption) when the data has `updatedAt`, otherwise a 12 dp `dashboard` glyph that marks it as
a widget. The header never shows `author`. It turns `as of 08:38 · stale` with ▲ after the widget's `staleAfter` (default 2× the agent's declared
interval; for fetched sources 2× the smallest effective `every`, at least 2 min, see reflow-widgets.md §7; **30 min only for a card with no live sources**, meaning none, or all skipped by load policy). **The header can't be turned off,** except with `header: false` on a card that opens no links and needs no consent (see reflow-widgets.md §4.5). `header: false` with `ui.openUrl` is valid, the header is shown, and the warning is `elements[N].header: false is ignored because this card opens links or needs your OK, so the header is shown.` (`net.fetch` is #368.) Combined with `surface: "none"`, the default card surface is kept and the warning is `elements[N].surface: "none" can't be used with header: false, so the default card surface was used.` At `short` heights (h = 1) it collapses to a leading title
caption on the same row, ellipsized before the content, so even a 1-row card says what it is. **A 1-row card has no `as of` row**, so the `as of` slot's status line for a `net.fetch` card (`Needs a secret`, `Secret rejected`, `Waiting for your OK`, §17.6) isn't drawn there, by design. The visible signal on a 1-row card is the stale corner ▲ (reflow-widgets.md §4.5), the details are at long-press → `Permissions`, and TalkBack reads `stale, needs a secret` from the corner (or `stale, as of 08:38, needs a secret` when there is a time; the same form for `secret rejected` and `waiting for your ok`). This way a live card
(even a Show-only one, which needs no prompt) can't pass for a system dialog, a notification or the status bar.
- `title` is optional (Archimedes, the S3-A validator). Missing or empty → the header shows the element `id` in the
  same `title` role, so the card still says what it is (§17.2 "The name shown for a widget"). It's never skipped for
  this and gets no warning. Agents should still set a `title`, since it's recommended.
- `surface: "none"` is allowed only with the full header. A `none` card that's 1 row tall, or whose chosen layout
  leaves no room for the header, is **drawn on the default `auto` surface** instead, with the warning
  `elements[4].surface: "none" needs room for the header row, so the default card surface was used.` (No B2, no banner.)
  `validate.py` reports both cases the same way.

**Data states.** Loading on cold start: the last-good render is cached, so it never flashes `—` at every launch. The
first ever load shows `—`. A data file that's missing or unreadable keeps the last values, adds ▲ to `as of`, and writes a
`status.json` warning.

**Link taps (`ui.openUrl`, Q-D5).** A tap `url` may contain `{data:…}` (e.g. the latest blog post). A leftover `${secret:…}` or `{secret:…}` in the `url` string is a load error: `elements[N].layouts…url: a link can't use a secret.` At tap time the
launcher resolves a valid template and checks the **resolved** URL, in this order:
1. **Blocked** (nothing opens): a scheme other than `https` / `http` (`intent:`, `javascript:`, `file:`, `content:`, …),
   or a user name or password in the URL (`https://example.com@evil.net`). Snackbar (4 s, no action, TalkBack says the
   same) `This link isn't allowed for this widget.`, never a dialog and no "open anyway", plus a `status.json` warning
   (`warn_tap_scheme` / `warn_tap_userinfo`). These are the only cases that say "not allowed".
2. **Empty** binding: nothing opens. Snackbar `This link has no address yet.` and `warn_tap_empty`. A value that isn't a
   valid web address is treated the same, with `warn_tap_host`.
3. **Matches**: scheme and host (exact, after §17.1 normalisation) match the approved `source`, or a site in this
   widget's Always-allow list → **opens straight away**, no sheet.
4. **Anything else → confirm sheet, every time**, showing the real resolved address:
   ```
   Open news.example.org?
   From "Example Co"
   https://news.example.org/2026/10/a-ver…/post?id=42
   ☐ Always allow news.example.org
                         [Cancel]  [Open]
   ```
   - Title `Open <host>?` (punycode form when it isn't plain ASCII, so lookalikes show). The full URL is below it,
     middle-truncated when long: scheme and host are never cut, the `…` goes in the path, and the end is kept.
     Long-press the URL to see it whole. TalkBack reads the full URL.
   - `Cancel` and `Open`; **`Cancel` has initial focus** (TalkBack lands on it first after the title). Back or a
     swipe-down = `Cancel`. `Open` is the filled button, so sighted users aren't slowed down.
   - `Always allow <host>` checkbox, **unticked every time**. Ticking it and tapping `Open` adds that scheme + host to
     this widget's device-local Always-allow list (separate from the ceiling, [#146](https://github.com/Nasawa/reflow-launcher/pull/146)), with the history entry
     `Always allowed <host>`. The unticked `Always allow <host>` checkbox copy matches [#146](https://github.com/Nasawa/reflow-launcher/pull/146) (3237674). It's a choice
     made on the phone: no field in `launcher.json` or the data file can pre-tick it or add a host, and `author` never
     changes that.
   - **http**: the same sheet, with the URL in full (`http://nas.example/status`) and `cap_http_note_link` under it; the
     checkbox reads `Always allow http://nas.example`. An http link to a host approved for https only is "anything else":
     it gets this sheet, never a silent downgrade.
   - One sheet at a time; a second tap while it's open does nothing.
- No `status.json` warning for a confirm-sheet tap or a `Cancel`; it's normal use, not a mistake. This, and keeping
  `warn_tap_userinfo` separate from `warn_tap_scheme`, matches [#146](https://github.com/Nasawa/reflow-launcher/pull/146) (3237674).

**Reload taps (`ui.reload`).** A tap or `button` with `{ "kind": "ui.reload" }` re-reads this widget's data file
right away instead of waiting for the next poll. It doesn't ask the agent for new data; it only re-reads the file.
- **Feedback:** the header's `as of` swaps to `Reloading…` (caption) for as long as the read takes, at least 400 ms
  (instant swap with reduced motion). No snackbar. Then the header shows the file's `updatedAt` as usual.
  TalkBack (polite) says `Updated` when the content changed, or `No new data` when it didn't.
- **No lying about freshness:** if the file is still older than `staleAfter`, the header keeps `· stale` ▲ after the
  reload. Reload never resets the stale clock, because only a new `updatedAt` does that.
- **Rate:** one re-read per widget every 2 s at most (the §5 poll interval). Extra taps in that window do nothing. A
  missing or unreadable file follows the data states above (last values kept, ▲, `status.json` warning).
- TalkBack: the button reads its label, then the role: `<Label>, Button` (a `ui.reload` button reads `Reload data, Button`). A tile with a reload tap adds the custom action `Reload data`.

### 17.10 Phone → tablet (and any span change)
The same `launcher.json` syncs to a tablet. Cells are bigger there: the §1.5 pitch fills the page (no cap on the pitch), while a card's drawn size stays within `k` ≤ 1.5 (§17.8). The grid is the file's (Q-D4, Q-L1).
- **Same span, bigger cells:** `k` rises (tokens grow up to 1.5×, text up to 1.25×). Spare room goes to `list auto`
  rows, then to `showIn: ["wide"]` children, then to padding. The text doesn't become a poster.
- **Bigger span** (the user resizes on the tablet, or the tablet layout gives more): the next declared `layouts` entry
  takes over at its threshold, as a cross-fade (instant with reduced motion).
- **Smaller span** (narrower grid, or resized down): the next smaller layout, then priority drops, then ellipsis. It
  never scales text below the floor, never clips, and never overlaps neighbours. If the span is under the widget's
  declared `minSpan`, it renders at that span with the §16.5 amber outline + ▲ and the warning `elements[4]: span 2×1 is
  below this widget's minimum 3×2. Shown at 2×1 anyway.`
- **Grid too small for the position** (an `x`+`w` past the columns): a validation error (B2, §6). There's no per-device
  grid schema in v1 (Q-A6; config overrides after dev8 follow [layout-overrides.md](design/layout-overrides.md), Q-A11): one `grid` in the file by default, and cell size and `k` absorb phone vs tablet.
- **Approval doesn't travel** (A1): on the tablet, the first load shows `Needs your OK`, the tile keeps the widget's
  real cells, and the dashboard comes alive one tap per widget.

### 17.11 Sample declaration (UX terms only; **Archimedes owns the schema**)
```json
{
  "id": "w-status",
  "type": "card",
  "requires": 4,
  "page": "home", "x": 0, "y": 4, "w": 4, "h": 3,
  "minSpan": { "w": 3, "h": 2 },
  "title": "Example Co",
  "author": "agent",
  "source": "https://status.example.com",
  "surface": "auto",
  "capabilities": [
    { "kind": "data.file" },
    { "kind": "ui.reload" },
    { "kind": "ui.openUrl" }
  ],
  "data": { "staleAfter": "PT30M" },
  "layouts": {
    "2x1": [ { "type": "metric", "label": "Monitors", "value": "{data:monitors.summary}", "status": "{data:monitors.status}" } ],
    "4x3": [
      { "type": "tile", "children": [
        { "type": "text", "role": "caption", "text": "Latest on status.example.com" },
        { "type": "text", "role": "body", "text": "{data:blog.title}", "maxLines": 2 }
      ], "tap": { "kind": "ui.openUrl", "url": "{data:blog.url}" } },
      { "type": "row", "children": [
        { "type": "metric", "label": "Site A", "value": "{data:site_a.value}", "status": "{data:site_a.status}" },
        { "type": "metric", "label": "Site B", "value": "{data:site_b.value}", "status": "{data:site_b.status}", "priority": 4 },
        { "type": "metric", "label": "Monitors", "value": "{data:monitors.summary}", "status": "{data:monitors.status}" }
      ] },
      { "type": "list", "label": "Unhealthy monitors", "items": "{data:unhealthy}", "maxItems": "auto", "emptyText": "All monitors up",
        "tap": { "kind": "ui.openUrl", "url": "http://nas.example/status" } },
      { "type": "button", "label": "Reload", "icon": "refresh", "priority": 2, "tap": { "kind": "ui.reload" } }
    ]
  }
}
```
Normative names from the [#116 comment](https://github.com/Nasawa/reflow-launcher/pull/116#issuecomment-6270653131): the kinds `data.file` / `ui.openApp` / `ui.openUrl` / `net.fetch`, `author`,
`minSpan` `{w,h}`, `layouts` keyed `"WxH"` with a **lowercase `x`** (confirmed, e.g. `"4x3"`, pattern `^[1-9][0-9]*x[1-9][0-9]*$`; max 3), `priority` 0–9, `showIn`, `staleAfter` (ISO-8601 duration, at most `P30D`; a larger or overflowing value is the same load error as an unparseable one), and
`updatedAt` (ISO-8601) at the root of the data file. Capability entries use kind-specific fields, matching #117:
`data.file`, `ui.reload` and `ui.openUrl` → no fields (bare `ui.openUrl`, no `hosts`: confirmed by Archimedes in [#146](https://github.com/Nasawa/reflow-launcher/pull/146)), `ui.openApp` → `packages`, `net.fetch` → `origins` (exact
`https://host[:port]`, or `http://` when approved by name). Taps are `{ "kind": "ui.openUrl", "url": "…" }`, `{ "kind": "ui.openApp", "package": "…" }`, `{ "kind": "ui.openDrawer" }` (optional `"keyboard": false`) or `{ "kind": "ui.reload" }`.
`net.fetch` URLs are literals and never use `{data:…}`. A `ui.openUrl` tap `url` may use `{data:…}`: the check runs on the
**resolved** URL at tap time, so the data file can send a tap anywhere, but only the approved `source` (or a host the
user always-allowed) opens without the confirm sheet (§17.9). `source` is the card's data source site, on the element
(not inside `capabilities[]`), **confirmed by Archimedes** in [#146](https://github.com/Nasawa/reflow-launcher/pull/146): `https://host` or `http://host`, or a bare host
(= https), with no port, path, query or user info. It isn't a fetch origin and doesn't imply `net.fetch`. `data.file` has no `path`: the file comes from the element `id`, so this card reads
`.configlauncher/widgets-data/w-status.json`, which the agent writes, e.g.
`{ "updatedAt": "2026-10-19T08:38:00-06:00", "site_a": { "value": "up", "status": "ok" }, "unhealthy": [ … ] }`.
Prompt: `ui.openUrl` only (`Open links to its source, status.example.com, when you tap it` / `Links to other sites ask you
each time.`). The blog tap opens straight away. The `http://nas.example/status` list tap shows the confirm sheet every
time, with the not-private note, until the user ticks `Always allow http://nas.example`. `data.file` and `ui.reload` are Show-tier lines and don't prompt. Without the
`ui.openUrl` capability, the card would be Show-only and go live with no prompt (Q-D1). `requires: 4` is the card + local-data level. Adding
`net.fetch` would make it 6.

### 17.12 Build checklist additions (Sprite, when scheduled)
- [ ] Consent store (device-local), approved-set check on every load (it never shrinks), the states in §17.2, no dialog from a load.
- [ ] Consent tile (§17.3), B9 + count chip + menu badges (§17.4), review list, prompt sheet with preview, detail with
  Turn off + Undo, Forget approval (confirm, no Undo), `status.json` consent fields.
- [ ] `consent_changed_snack` after a fingerprint mismatch ends the prompt (§17.5).
- [ ] `allow(id, shown, current)`: refuse (no change) unless the card in the current launcher.json still has exactly the `shown` fingerprint, and refuse a card that has left the file or is skipped; an open prompt closes (or rebuilds visibly) when the fingerprint changes (§17.5).
- [ ] Name fallback: the element `id` wherever there's no `title` (§17.2).
- [ ] Link taps (§17.9): blocked schemes / user info, source match opens, confirm sheet otherwise, `Always allow` adds
  to the device-local Always-allow list, `Always allowed sites` with Remove + Undo.
- [ ] Tokens and tiers (§17.8), six primitives + three containers (§17.9), layout selection and priority drops, card
  chrome with `as of` / stale.
- [ ] Contrast measurement for custom colours (warnings only), 200 % font and TalkBack passes on a phone and a tablet.


### 17.13 S3-C strings (implementation-ready, #142)
This table is the **single source** for consent copy. It replaces the scattered XML blocks earlier in §17. Sprite
builds S3-C from it.
- **Not copy, but part of S3-C (#469, built in #488):** the consent tile's pressed state is a bounded Material 3 white ripple clipped to the 12 dp dashed frame, inside the 2 dp padding, from finger-down until release or cancel, for a tap and a long-press hold, in all four states (§17.3).
- **Where:** **R** = `strings.xml` (localisable). **C** = English built in code for `status.json`, not `strings.xml`,
  per §15 ("status.json text is code"). **A** = TalkBack-only (a `contentDescription`, state description or
  announcement, never shown).
- **Stage:** S3 = ships in S3-C. S5 = ships with `net.fetch` (Q-C1/Q-C2: ships at level 7). Later = no v1 kind.
- Escape `'` and `"` as usual in `strings.xml`. `%1$s` placeholders are already-formatted text: titles and hosts are
  bidi- and zero-width-stripped, and hosts are normalised to punycode (§17.1).

**Grid: consent tile and item sheet (§17.3)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `tile_needs_ok` | `Needs your OK` | — | R · S3 | Consent tile reason (new widget) |
| `tile_needs_ok_again` | `Needs your OK again` | — | R · S3 | Consent tile reason (broadened) |
| `tile_off` | `Turned off` | — | R · S3 | Consent tile reason (user turned it off) |
| `tile_update` | `Update Reflow Launcher to show this` | — | R · S3 | Tile reason: `requires` too high or unknown kind |
| `tile_update_hint` | `This widget needs a newer Reflow Launcher. It stays in your layout file.` | — | R · S3 | Hint sheet from the tile above |
| `tile_a11y` | `%1$s, widget, %2$s. Double-tap to review.` | 1 = name (title, or the element id, §17.2), 2 = reason in lower case (e.g. `needs your OK`) | A · S3 | Consent tile node |
| `widget_sheet_source_file` | `Widget · from launcher.json` | — | R · S3 | Long-press item sheet subtitle |
| `widget_action_review` | `Review` | — | R · S3 | Item sheet action and tile custom action (consent tile) |
| `widget_action_permissions` | `Permissions` | — | R · S3 | Item sheet action and custom action (live card) → detail |

**Banner, chip, badges (§17.4)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `b9_widgets_review` (plurals) | one: `%d widget needs your OK.` · other: `%d widgets need your OK.` | d = count | R · S3 | B9 banner text |
| `b9_review` | `Review` | — | R · S3 | B9 button |
| `b9_dismiss_a11y` | `Dismiss` | — | A · S3 | B9 `×` button (collapses to the chip) |
| `chip_review_a11y` (plurals) | one: `Widget permissions, %d needs your OK` · other: `Widget permissions, %d need your OK` | d = count | A · S3 | Count chip |
| `menu_widgets_review` (plurals) | one/other: `Review cards · %d` | d = count | R · S3 | Home long-press cards-review item and interim ⋮ item when count > 0 |
| `menu_dot_a11y` | `New widget permissions to review` | — | A · S3 | ⋮ icon dot |

**Review list `Widget permissions` (§17.4)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `review_title` | `Widget permissions` | — | R · S3 | Screen title, Settings/⋮ item |
| `review_section_needs` | `Needs your OK (%1$d)` | 1 = count | R · S3 | Section header |
| `review_section_allowed` | `Allowed (%1$d)` | 1 = count | R · S3 | Section header |
| `review_section_off` | `Turned off (%1$d)` | 1 = count | R · S3 | Section header |
| `review_section_android` | `Android widgets (%1$d)` | 1 = count | R · S3 | Section header (hosted AppWidgets) |
| `review_row_where` | `Page %1$d · %2$d × %3$d` | 1 = page number (1-based), 2 = w, 3 = h | R · S3 | Row second line; also detail header |
| `review_row_new` | `New: %1$s` | 1 = list of tier nouns (`review_noun_*`), joined with the locale's list format | R · S3 | Row summary (needs-OK rows) |
| `review_noun_data` / `_apps` / `_links` / `_internet` | `data` / `apps` / `links` / `internet` | — | R · S3 (`_internet`: S5) | Joined into `review_row_new`, e.g. `New: links, internet` |
| `review_source_file` | `in launcher.json · %1$s` | 1 = time (`10:42`, or a date if not today) | R · S3 | Row source |
| `review_source_phone` | `on this phone · %1$s` | 1 = time | R · S3 | Row source |
| `author_inline` | `%1$s · says "%2$s"` | 1 = source text, 2 = `author` | R · S3 | Row source and detail header **only when `author` is present** |
| `chip_show` / `chip_open` / `chip_internet` | `Show` / `Open` / `Internet` | — | R · S3 (`chip_internet`: S5) | Allowed-row capability chips |
| `review_android_allowed` | `Allowed by Android` | — | R · S3 | Android widgets rows |
| `review_empty` | `No dashboard widgets yet.` | — | R · S3 | Empty state |

**Prompt sheet (§17.5)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `consent_title` | `Allow "%1$s"?` | 1 = name (title, or the element id) | R · S3 | New widget prompt title |
| `consent_title_more` | `"%1$s" wants more access` | 1 = name (title, or the element id) | R · S3 | Broadened prompt title |
| `consent_source_file` | `Added in launcher.json · %1$s` | 1 = time | R · S3 | Prompt source line |
| `consent_source_phone` | `Added on this phone` | — | R · S3 | Prompt source line (inline add) |
| `consent_author` | `says "%1$s"` | 1 = `author` | R · S3 | Prompt line under the source, **only when `author` is present** |
| `consent_preview_a11y` | `Preview of the widget, without its data` | — | A · S3 | Preview box |
| `consent_can` | `This widget can:` | — | R · S3 | List heading (new widget; detail page too) |
| `consent_new_header` | `New` | — | R · S3 | Broadened prompt: section header |
| `consent_already` | `Already allowed` | — | R · S3 | Broadened prompt: section header |
| `consent_new_prefix` | `New: %1$s` | 1 = capability line | R · S3 | Each new line in the broadened prompt |
| `consent_new_a11y` | `new, %1$s` | 1 = capability line | A · S3 | Spoken form of `consent_new_prefix` |
| `consent_footer` | `You can change this later in Widget permissions.` | — | R · S3 | Prompt footer |
| `consent_allow` | `Allow` | — | R · S3 | Primary button |
| `consent_keep_off` | `Keep off` | — | R · S3 | Secondary button |
| `consent_changed_snack` | `"%1$s" changed. Review it again.` | 1 = name (title, or the element id, §17.2) | R · S3 | Snackbar, 4 s, **no action**, announced by TalkBack (polite), when a fingerprint mismatch ends the prompt without a decision: `allow(id, shown, current)` refused, or the sheet closed because the card changed or left the file (§17.5) |
| `consent_combo` | `It could send what it reads from your phone to these sites.` | — | R · Later | Combination line (Phone data + Internet) |

**Capability lines (§17.1)**, used in the prompt, the detail page and history:

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `cap_show_file` | `Show data from %1$s in your config folder` | 1 = `widgets-data/<id>.json` | R · S3 | `data.file` |
| `cap_reload` | `Reload its data when you tap it` | — | R · S3 | `ui.reload` |
| `cap_open_app` | `Open %1$s when you tap it` | 1 = app label, or the package if it isn't installed | R · S3 | `ui.openApp`, one line per package |
| `cap_open_source` | `Open links to its source, %1$s, when you tap it` | 1 = `source` host (bare for https, `http://host` for http) | R · S3 | `ui.openUrl` with `source` (Q-D5, [#146](https://github.com/Nasawa/reflow-launcher/pull/146)) |
| `cap_open_others` | `Links to other sites ask you each time.` | — | R · S3 | Secondary line under `cap_open_source` |
| `cap_open_ask` | `Open links when you tap it, asking you each time` | — | R · S3 | `ui.openUrl` without `source`: review list, detail, and the prompt when another line makes the widget prompt (A3: the prompt lists everything). On its own it never prompts. It adds no ceiling line, so in a broadened prompt it's listed under `Already allowed`. Every tap still gets the confirm sheet, with `cap_http_note_link` for http (Q-D5, Q-C3) |
| `cap_http_note_link` | `Links to %1$s aren't private. Others on your network could see or change them. Only allow this if you trust this network. You're choosing a less secure connection.` | 1 = `http://host` | R · S3 | Under an http `source` in the prompt, and on the link confirm sheet for an http link (Q-C3) |
| `cap_net` | `Connect to %1$s` | 1 = origin list; https origins without `https://` and `:443`, http in full | R · S5 | `net.fetch` |
| `cap_http_note` | `The connection to %1$s isn't private. Others on your network could see or change it. Only allow this if you trust this network. You're choosing a less secure connection.` | 1 = `http://host[:port]` | R · S5 | Under each `http://` origin in `cap_net` (Q-C3/Q-C7) |
| `cap_private_note` | `%1$s is on your local network. Only allow this if you know what it is and trust it. You're responsible for this choice.` | 1 = origin | R · S5 | Under `cap_http_note`, for an http origin whose host is a literal private IP or `localhost` (not `.lan`, `.local` or `.home.arpa` names; never https) (Q-C3) |
| `cap_tofu_note` | `%1$s uses a certificate Android doesn't trust. Reflow Launcher will remember this certificate and ask again if it ever changes. Only allow this if you trust this server.` | 1 = origin | R · S5 | Under a self-signed origin (Q-C7 TOFU, pin on approve) |
| `tofu_changed_title` | `Certificate changed for %1$s` | 1 = origin | R · S5 | Re-pin prompt title (fetch is paused until answered) |
| `tofu_changed_body` | `The certificate no longer matches the one you trusted. This can be normal, like a renewed certificate, or someone could be intercepting the connection. Check that this new fingerprint matches your server before you trust it.` | — | R · S5 / M2 | Re-pin prompt body; the sheet also shows the new SHA-256 fingerprint (reflow-widgets.md §6.5) |
| `tofu_trust` / `tofu_dont_trust` | `Trust new certificate` / `Don't trust` | — | R · S5 | Re-pin prompt buttons; `Don't trust` is the initial focus and leaves the widget off (replaces `tofu_keep_off`) |
| `cert_paused_status` | `Paused: certificate changed` | — | R · S5 | Detail-page line status for that origin; also the tap-on-▲ hint on the card header |
| `cert_paused_a11y` | `stale, paused because the certificate for %1$s changed` | 1 = origin | A · S5 | Replaces `card_stale_a11y` while the re-pin prompt is unanswered |

**Certificate changed (stage 5, Q-C7).** While a `Certificate changed` prompt is unanswered, fetching from **that
origin pauses** (other origins of the widget keep going), and the card keeps its **last good data**, shown as stale
(`card_stale` + ▲, `cert_paused_status` on tap and on the detail page). The new certificate is **never accepted
silently**: only `Trust new certificate` re-pins it. `Don't trust` leaves the widget off (the old pin is kept, the
origin stays paused, and the prompt can be reopened from the detail page). A dismissed sheet counts as unanswered. `status.json` gets
`warn_cert_changed` (below).
| `cap_list_more` | `%1$s and %2$d more` | 1 = first 3 items, 2 = rest count | R · S3 | Lists over 3 items (expandable) |
| `cap_write_data` | `Change values in %1$s` | 1 = data file | R · Later | Act tier (no v1 kind) |

List rule: up to 3 hosts/origins/apps joined with the locale's list format (`a, b and c`); more → `cap_list_more`, tap
to expand. Each http entry stays in full and gets its own note line under the list.

**Detail page (§17.6)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `detail_changed_file` | `Changed in launcher.json · %1$s` | 1 = time | R · S3 | Detail header source line (+ `author_inline` when present) |
| `detail_changed_phone` | `Changed on this phone · %1$s` | 1 = time | R · S3 | Same |
| `detail_status_allowed` | `Allowed` | — | R · S3 | Per-line status |
| `detail_history` | `History` | — | R · S3 | Section header |
| `history_entry` | `%1$s · %2$s` | 1 = time/date, 2 = event | R · S3 | History row |
| `history_allowed` / `history_turned_off` / `history_turned_on` | `Allowed` / `Turned off` / `Turned on` | — | R · S3 | Events |
| `history_no_longer` | `No longer asks: %1$s` | 1 = capability line | R · S3 | Narrowing (quiet, §17.2) |
| `history_layout` | `Layout changed in launcher.json` | — | R · S3 | Cosmetic / layout / data-binding change, same capabilities (quiet, §17.2) |
| `detail_approved` | `Approved on this phone:` | — | R · S3 | Full ceiling list |
| `detail_not_used` | `not used now` | — | R · S3 | Secondary text on ceiling lines the current version doesn't use |
| `detail_turn_off` / `detail_allow` | `Turn off` / `Allow` | — | R · S3 | Action button |
| `turned_off_snack` | `"%1$s" turned off.` | 1 = name (title, or the element id) | R · S3 | Snackbar after Turn off, with `merge_undo` (`Undo`, §9.1), 10 s |
| `detail_forget` | `Forget approval` | — | R · S3 | Detail-page text button (`error` colour) |
| `detail_forget_a11y` | `Forget approval for %1$s. Can't be undone.` | 1 = name (title, or the element id) | A · S3 | `contentDescription` of that button |
| `forget_title` | `Forget approval for "%1$s"?` | 1 = name (title, or the element id) | R · S3 | Confirm dialog title |
| `forget_body` | `It stays off. Next time you allow it, you'll be asked about everything again.` | — | R · S3 | Confirm dialog body |
| `forget_confirm` / `forget_cancel` | `Forget` / `Cancel` | — | R · S3 | Dialog buttons (`Cancel` has initial focus) |
| `forget_snack` | `Approval forgotten.` | — | R · S3 | Snackbar, 4 s, **no Undo** |
| `history_forgotten` | `Approval forgotten` | — | R · S3 | History event |
| `history_always` | `Always allowed %1$s` | 1 = host | R · S3 | History event after ticking `Always allow` |
| `history_site_removed` | `No longer always allowed: %1$s` | 1 = host | R · S3 | History event after `Remove` |
| `detail_always_header` | `Always allowed sites` | — | R · S3 | Detail section (hidden when empty) |
| `detail_site_remove` | `Remove` | — | R · S3 | Per-row text button |
| `detail_site_remove_a11y` | `Remove %1$s` | 1 = host | A · S3 | That button's `contentDescription` |
| `site_removed_snack` | `%1$s removed.` | 1 = host | R · S3 | Snackbar with `merge_undo` (`Undo`), 10 s |
| `detail_android_off` | `Android permission off: %1$s` | 1 = permission label | R · Later | Phone data tier |
| `detail_open_settings` | `Open settings` | — | R · Later | Same |

**Card chrome, taps, reload (§17.9)**

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `card_as_of` | `as of %1$s` | 1 = time of `updatedAt` | R · S3 | Card header |
| `card_stale` | `as of %1$s · stale` | 1 = time | R · S3 | Card header after `staleAfter` (+ ▲ glyph) |
| `card_a11y` | `%1$s, widget` | 1 = name (title, or the element id) | A · S3 | Live card root node |
| `card_stale_a11y` | `stale` | — | A · S3 | Appended to `as of` when stale |
| `reload_in_progress` | `Reloading…` | — | R · S3 | Header while re-reading |
| `reload_a11y_updated` / `reload_a11y_same` | `Updated` / `No new data` | — | A · S3 | Polite announcement after reload |
| `reload_action_a11y` / `widget_action_reload` | `Reload data` | — | A / R · S3 | Custom action on a tile with a reload tap; item sheet row (only when the card declares `ui.reload`) |
| `tap_link_blocked` | `This link isn't allowed for this widget.` | — | R · S3 | Snackbar, 4 s, no action. **Only** for a blocked scheme or user info in the URL |
| `tap_link_empty` | `This link has no address yet.` | — | R · S3 | Snackbar, 4 s, when the `{data:…}` link is empty |
| `open_confirm_title` | `Open %1$s?` | 1 = host (punycode form) | R · S3 | Link confirm sheet title; also its pane title |
| `open_confirm_from` | `From "%1$s"` | 1 = widget name (title, or the element id) | R · S3 | Sheet line under the title |
| `open_confirm_url_a11y` | `Address: %1$s` | 1 = full resolved URL | A · S3 | URL line (the visible text is middle-truncated) |
| `open_confirm_always` | `Always allow %1$s` | 1 = host; `http://host` for http | R · S3 | Checkbox, unticked every time |
| `open_confirm_open` / `open_confirm_cancel` | `Open` / `Cancel` | — | R · S3 | Sheet buttons (`Cancel` has initial focus) |

**status.json (C: English in code, never `strings.xml`)**

| Name (in code) | English | Placeholders | Stage |
|---|---|---|---|
| `warn_consent_pending` | `%1$s: widget "%2$s" is waiting for approval on this phone. It isn't shown until then.` | 1 = path, 2 = name (title, or the element id) | S3 |
| `warn_consent_again` | `%1$s: widget "%2$s" asks for more access and is waiting for approval on this phone. It isn't shown until then.` | same | S3 |
| `warn_consent_off` | `%1$s: widget "%2$s" is turned off on this phone.` | same | S3 |
| `warn_capability_kind` | `%1$s: capability kind "%2$s" isn't supported by this Reflow Launcher, so the widget was skipped. It stays in the file. Update the app, or check the kind for a typo.` | 1 = path, 2 = kind | S3 |
| `warn_surface_none` | `%1$s: "none" needs room for the header row, so the default card surface was used.` | 1 = path (`….surface`) | S3 |
| `warn_data_missing` | `%1$s: widgets-data/%2$s.json is missing or unreadable, so the last values are shown.` | 1 = path, 2 = element id | S3 |
| `warn_data_unreadable` | `%1$s: the data file for widget "%2$s" couldn't be read, so the last good values are shown (as of 21:06). Check that the file exists and is valid JSON.` | 1 = path, 2 = element id; the time follows the phone's 12/24-hour setting and is the last good file's `updatedAt`. With no `updatedAt` there is no as-of, and the ` (as of 21:06)` parenthetical is dropped with its leading space: `%1$s: the data file for widget "%2$s" couldn't be read, so the last good values are shown. Check that the file exists and is valid JSON.` | S3 |
| `warn_data_unreadable_empty` | `%1$s: the data file for widget "%2$s" couldn't be read, and there are no last good values yet, so values show — and progress bars stay empty until the file can be read. Check that the file exists and is valid JSON.` | 1 = path, 2 = element id. The card still draws, with `—` for missing values (not a placeholder tile) | S3 |
| `warn_image_bad` | `%1$s: "%2$s" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the layer was skipped. Check the file, or replace it with a still PNG, JPEG or WebP.` | 1 = path (`elements[N].layers[I]`), 2 = file name. A fixed `src` with no last-good. A template `src` that resolves to a concrete name whose file can't be decoded is `warn_image_src` instead (default or skip). | S3 |
| `warn_image_kept` | `%1$s: "%2$s" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the last good picture is kept. Check the file, or replace it with a still PNG, JPEG or WebP.` | same. A later bad write of the same showing file. | S3 |
| `warn_image_src` | `%1$s.src: "%2$s" isn't in this card's pictures folder, so the default picture was used. Add the file there or fix the name.` (or `so the layer was skipped. Add the file there or fix the name.`) / `%1$s.src: "%2$s" isn't a valid picture file name, so the default picture was used. Use up to 80 ASCII letters, numbers, dashes, underscores and dots (never two dots in a row), starting with a letter or number.` (or the same with `so the layer was skipped.`) / `%1$s.src: "%2$s" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the default picture was used. Check the file, or replace it with a still PNG, JPEG or WebP.` (or the same with `so the layer was skipped.`) | 1 = path (`elements[N].layers[I]`), 2 = the resolved name. Fires when a template `src` has resolved to a concrete name that is invalid, missing, or whose file exists but can't be decoded; not when the token has no value yet. One line per layer while that name stays bad; clears when the name works, the layer moves on, or the card is gone. | S3 |
| `warn_picture_budget_dropped` | `%1$s.picture: pictures go over the 4 MiB limit for decoded pictures, so this picture isn't shown. Use fewer or smaller pictures.` | 1 = path (`elements[N].layers[I]`) | S3 (phone-only, never `validate.py`) |
| `warn_picture_budget_coarse` | `%1$s.picture: pictures go over the 4 MiB limit for decoded pictures, so this picture is shown at lower resolution. Use fewer or smaller pictures.` | 1 = path (`elements[N].layers[I]`) | S3 (phone-only, never `validate.py`) |
| `warn_cert_changed` | `%1$s: the certificate for %2$s changed. Fetching from it is paused until someone approves the new certificate on this phone; the last good data is shown as stale.` | 1 = path, 2 = origin | S5 |
| `warn_fetch_every_clamped` | `%1$s.every: is under 1 minute, so it's set to 1 minute. Use 1 minute or longer.` | 1 = path (`elements[N].data.sources[I]`) | M2. Load warning, not an error (`validate.py` prints it as a warning); the scheduler uses `PT1M`. Pragma's copy |
| `FetchWarnings.budgetReached` | `%1$s: "%2$s" was asked for data 60 times in the last hour, so fetching from it pauses until the oldest of those is an hour old. Use a longer every on the sources that fetch from this site.` | 1 = path (`elements[N].data.sources[I]`), 2 = origin | M2. Pragma's copy. The 60 per hour cap is a rolling window of the last 60 minutes, per origin |
| `FetchWarnings.NotObject` (array root) | `%1$s: the answer from "%2$s" was a JSON array, but Reflow reads only a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.` | 1 = path (`elements[N].data.sources[I]`), 2 = origin | M2. Pragma's copy. A failed fetch; last good is kept (reflow-widgets.md §5, RW-9b). With no last-good snapshot the tail swaps (see the paragraph after this table) |
| `FetchWarnings.NotObject` (any other non-object root: string, number, `true`, `false`, `null`) | `%1$s: the answer from "%2$s" wasn't a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.` | same | M2. Pragma's copy. The array-root row keeps its own sentence. The tail swaps with no snapshot |
| `FetchWarnings.NotJson` | `%1$s: the answer from "%2$s" wasn't valid JSON, so the last good data is kept. Point the source at an endpoint that returns a JSON object.` | same | M2. Pragma's copy. A failed fetch; last good is kept, or the swapped tail with no snapshot |
| `FetchWarnings.tlsFailed` | `%1$s: couldn't connect securely to "%2$s", so the last good data is kept. Check that the site's certificate is valid and trusted by Android.` | 1 = path, 2 = origin as shown | M2. Pragma's copy (#418 tail swap) |
| `FetchWarnings.Status` | `%1$s: "%2$s" answered with HTTP %3$d, so the last good data is kept. Check the source address and that the server is working.` | 3 = status code | M2. Same swap |
| `FetchWarnings.TooLarge` | `%1$s: the answer from "%2$s" was over 128 KB, so the last good data is kept. Use an endpoint that returns less data.` | same | M2. Same swap |
| `FetchWarnings.Encoded` | `%1$s: the answer from "%2$s" used an encoding Reflow doesn't read, so the last good data is kept. Use an endpoint that returns uncompressed JSON.` | same | M2. Same swap |
| `FetchWarnings.Broken` | `%1$s: the answer from "%2$s" was broken or cut off, so the last good data is kept. Check that the address is an HTTP endpoint and that the server is working.` | same | M2. Same swap |
| `FetchWarnings.Timeout` | `%1$s: "%2$s" didn't answer within 10 seconds, so the last good data is kept. Check that the server is running and reachable.` | same | M2. Same swap |
| `reload_hour_cap` | `Refresh limit reached. Try again later.` | none | M2. Pragma's copy. Snackbar for a manual refresh refused at the cap; the too-soon refusal wins when both apply |
| `warn_tap_scheme` | `%1$s: the tap link uses "%2$s:", which widgets can't open, so the tap was ignored. Use https or http.` | 1 = path, 2 = scheme | S3 |
| `warn_tap_host` | `%1$s: the tap link "%2$s" isn't a valid web address, so the tap was ignored.` | 1 = path, 2 = resolved value | S3 |
| `warn_tap_userinfo` | `%1$s: the tap link has a user name or password in it, so the tap was ignored.` | 1 = path | S3 |
| `warn_tap_empty` | `%1$s: the tap link %2$s has no value, so the tap was ignored.` | 1 = path, 2 = template | S3 |

**The no-last-good tail (#418).** In the nine failed-fetch sentences above (`tlsFailed`, `Status`, `TooLarge`, `NotJson`, `NotObject` for an array, `NotObject` for any other non-object root, `Encoded`, `Broken`, `Timeout`), the closing clause `so the last good data is kept.` becomes `and there's no last good data yet, so values show — and progress bars stay empty until a fetch works.` when no last-good snapshot is in memory (a first failure, including the first failure after a restart). Nothing else in the sentence changes, including the final "what to do" sentence. The "nothing was sent" sentences (an unapproved origin, a request that couldn't be built) and the redirect sentences (`wasn't followed`) never change. The scheduler decides from the in-memory snapshot when the fetch finishes; it is the same idea as the unreadable data file with no last good values (`warn_data_unreadable_empty`).

The `consent` map's `state` values (`needsApproval`, `needsApprovalAgain`, `off`, `allowed`) are keys, not copy. The
map shape and the names `warn_consent_pending`, `warn_consent_again`, `warn_consent_off` and `warn_data_missing` are
**confirmed by Archimedes**. The map never holds the approval secret. After `Forget approval` the state is `off`.

**Author (Q-C4).** `author` is optional and recommended. When it's **absent or empty after stripping**, every author
element is **omitted, not blanked**: no `consent_author` line in the prompt (the source line moves up), no
`author_inline` suffix in the review row or the detail header (plain `review_source_*` / `detail_changed_*`), no
quote marks, and never `Unknown author`. The card header never shows the author, present or not; it shows only the
title and `as of`. With and without author, the prompt reads: title → source → (author) → preview → list, with no
gap left behind.

**Christopher's Q-D answers.** Q-D1, Q-D2, Q-D4, Q-D6 and Q-D7 were accepted as recommended, so no string is
provisional any more. Q-D5 was answered with the `source` rule (§17.9); its strings above are final. The `source`
field and the bare `ui.openUrl` are confirmed by Archimedes in [#146](https://github.com/Nasawa/reflow-launcher/pull/146).

**Secrets, http acknowledgement, certificate pin and import (M2; Pragma, 2026-11-28).** Final user-facing copy for the sheets in reflow-widgets.md §6.1, §6.5 and §6.6. Existing `status.json` warning sentences in that doc stay as written.

| Resource | English | Placeholders | Where · stage | Used in |
|---|---|---|---|---|
| `secret_need` | `This widget needs the secret "%1$s" for %2$s.` | 1 = secret name, 2 = origin | R · M2 | Allow sheet, one block per listed secret |
| `secret_stays` | `The value stays on this phone. It isn't written to your layout file.` | — | R · M2 | Under `secret_need` |
| `secret_field` | `Value for "%1$s"` | 1 = secret name | R · M2 | Password field label |
| `secret_field_a11y` | `Value for %1$s, password field, hidden` | 1 = secret name | A · M2 | Kept in `strings.xml` but **not set on the field**: TalkBack names the field by the one visible `secret_field` label and says `Edit box`, `password` and `hidden` from the field's own role (#422, #427) |
| `secret_enter_title` | `Enter "%1$s"` | 1 = secret name | R · M2 | Re-enter sheet title (missing or rejected) |
| `secret_enter_for` | `For %1$s, used by "%2$s".` | 1 = origin, 2 = widget title or element id | R · M2 | Line under the title |
| `secret_enter_missing` | `"%1$s" needs this secret on this phone before it can update.` | 1 = widget title or element id | R · M2 | Body when no value is stored |
| `secret_enter_rejected` | `%1$s rejected "%2$s". Enter a new value to try again.` | 1 = origin, 2 = secret name | R · M2 | Body when the server rejected the secret |
| `secret_save` / `secret_not_now` | `Save` / `Not now` | — | R · M2 | Re-enter buttons |
| `http_secret_title` | `Send "%1$s" unencrypted?` | 1 = secret name | R · M2 | One-time http acknowledgement title |
| `http_secret_body` | `"%1$s" wants to send the secret "%2$s" to %3$s. The connection isn't private. Others on your network could see or change it. Only allow this if you trust this network. You're choosing a less secure connection.` | 1 = widget title or element id, 2 = secret name, 3 = origin (`http://…`) | R · M2 | Acknowledgement body |
| `http_secret_send` / `http_secret_cancel` | `Send unencrypted` / `Cancel` | — | R · M2 | Buttons; `Cancel` is the initial focus |
| `cap_secret` | `Send the secret "%1$s" to %2$s` | 1 = name, 2 = origin (as `cap_net`: https without scheme/`:443`, http in full) | R · M2 | `This widget can:`, `Approved on this phone:`, `history_no_longer` |
| `secret_state_missing` | `Not entered yet` | — | R · M2 | Under the line |
| `secret_state_rejected` | `Rejected by %1$s` | 1 = origin | R · M2 | Under the line |
| `secret_state_waiting` | `Waiting for your OK to send it unencrypted` | — | R · M2 | Under the line (http OK cancelled) |
| `secret_state_unused` | `Not used now` | — | R · M2 | `Approved on this phone:` line the widget no longer declares |
| `secret_replace` | `Replace` | — | R · M2 | Row button, value saved. A saved secret has no state line: `Replace` implies it |
| `secret_enter` | `Enter` | — | R · M2 | Row button, missing or rejected; opens the re-enter sheet |
| `http_secret_review` | `Send unencrypted…` | — | R · M2 | Row button, waiting; opens the `http_secret_*` sheet |
| `secret_forget` | `Forget secret` | — | R · M2 | Row text button, `error` colour, on any row with a stored value (a stored-value row, `Rejected`, `Waiting for your OK`, or `Not used now` with a stored value), after the row's main action; never on `Not entered yet` |
| `secret_replace_a11y` / `secret_enter_a11y` / `http_secret_review_a11y` | `Replace %1$s for %2$s` / `Enter %1$s for %2$s` / `Send unencrypted %1$s for %2$s` | 1 = name, 2 = origin | A · M2 | `contentDescription` |
| `secret_forget_a11y` | `Forget secret %1$s for %2$s. Can't be undone.` | 1 = name, 2 = origin | A · M2 | `contentDescription` |
| `secret_forget_title` | `Forget "%1$s"?` | 1 = name | R · M2 | Confirm title |
| `secret_forget_body` | `The value is deleted from this phone. Every widget that sends it to %1$s stops updating until you enter it again.` | 1 = origin | R · M2 | Confirm body |
| `secret_forget_body_http` | `You'll also be asked again before it's sent unencrypted.` | — | R · M2 | Appended to the body for an http origin |
| `forget_confirm` / `forget_cancel` | `Forget` / `Cancel` (reused) | — | R · M2 | Buttons; `Cancel` has initial focus |
| `secret_forget_snack` | `Secret forgotten.` | — | R · M2 | Snackbar, 4 s, no Undo, no History row |
| `card_secret_missing` | `Needs a secret` | — | R · M2 | Live card, in the `as of` slot; last-good data stays, stale. A 1-row card draws no status line: the stale corner ▲ is the signal, and TalkBack reads `stale, needs a secret` from the corner (or `stale, as of 08:38, needs a secret` when there is a time) |
| `card_secret_rejected` | `Secret rejected` | — | R · M2 | Same, including the 1-row corner (TalkBack: `stale, secret rejected`, or the as-of form) |
| `card_http_waiting` | `Waiting for your OK` | — | R · M2 | Same, including the 1-row corner (TalkBack: `stale, waiting for your ok`, or the as-of form) |
| `pin_title` | `Trust this certificate?` | — | R · M2 | First-pin sheet title (RW-11) |
| `pin_body` | `%1$s uses a certificate Android doesn't trust. Check that this fingerprint matches your server before you trust it.` | 1 = origin | R · M2 | First-pin body |
| `pin_sha_label` | `SHA-256` | — | R · M2 | Label above the fingerprint |
| `pin_trust` / `pin_dont_trust` | `Trust certificate` / `Don't trust` | — | R · M2 | First-pin buttons; `Don't trust` is the initial focus and leaves the widget off |
| `pin_a11y` | `Trust this certificate for %1$s? SHA-256: %2$s. Check it matches your server before you tap Trust certificate.` | 1 = origin, 2 = fingerprint read in pairs | A · M2 | First-pin TalkBack |
| `tofu_changed_title` | `Certificate changed for %1$s` | 1 = origin | R · M2 | Re-pin title (same id as the earlier draft) |
| `tofu_changed_body` | `The certificate no longer matches the one you trusted. This can be normal, like a renewed certificate, or someone could be intercepting the connection. Check that this new fingerprint matches your server before you trust it.` | — | R · M2 | Re-pin body; replaces the earlier draft that didn't show the fingerprint |
| `tofu_trust` / `tofu_dont_trust` | `Trust new certificate` / `Don't trust` | — | R · M2 | Re-pin buttons; `Don't trust` is the initial focus and leaves the widget off |
| `import_title` | `Import secrets?` | — | R · M2 | `secrets.import.json` sheet title |
| `import_body` | `A file in your config folder wants to add these secrets to this phone. The values stay on the phone, and the file will be deleted.` | — | R · M2 | Intro |
| `import_row` | `%1$s · %2$s` | 1 = secret name, 2 = origin | R · M2 | A new entry |
| `import_row_replace` | `Already on this phone. Importing will replace it.` | — | R · M2 | Secondary line under an entry whose name and origin both match a stored secret |
| `import_row_other_origin` | `A secret with this name is on this phone for %1$s. That one stays, and importing adds this one for %2$s.` | 1 = existing origin, 2 = new origin | R · M2 | Secondary line under an entry whose name matches a stored secret for a different origin (formerly `import_row_rebind`); the old-origin record is kept |
| `import_row_a11y` | `%1$s, %2$s` | 1 = secret name, 2 = origin | A · M2 | TalkBack for a new row |
| `import_row_replace_a11y` | `%1$s, %2$s, already on this phone, will be replaced` | 1 = secret name, 2 = origin | A · M2 | TalkBack for a same-origin replace row |
| `import_row_other_origin_a11y` | `%1$s, %2$s, will be added. The one for %3$s stays.` | 1 = secret name, 2 = new origin, 3 = existing origin | A · M2 | TalkBack for an other-origin row (formerly `import_row_rebind_a11y`) |
| `import_footnote` | `If this folder is synced, a copy of the file may still exist elsewhere.` | — | R · M2 | Footnote |
| `import_ok` | `Import and delete file` | — | R · M2 | Primary button |
| `import_delete` | `Delete file without importing` | — | R · M2 | Secondary button |
| `import_not_now` | `Not now` | — | R · M2 | Dismiss; the file stays untouched until the next load, and the prompt returns on the next load, reload or resume. Until an option is picked, only names and origins are read; values are never parsed, logged or displayed |
| `import_unreadable_title` | `Can't read secrets file` | — | R · M2 | Title of the sheet shown for an unreadable `secrets.import.json` (the import sheet with no rows) |
| `import_unreadable_body` | `The secrets file in your config folder can't be read, so nothing was imported. It may still hold secret values, so it's safest to delete it.` | — | R · M2 | Body of the unreadable sheet; `import_footnote` also shows |
| `import_delete_unreadable` | `Delete file` | — | R · M2 | Destructive button on the unreadable sheet; `Not now` is the other button and the initial keyboard or D-pad focus |
| `import_failed_toast` | `Couldn't store the secrets on this phone. Nothing was imported, and the file was kept.` | — | R · M2 | Toast after the sheet closes on a store failure (id proposed here; Pragma to confirm) |

**Self-signed HTTPS certificate trust (#371, RW-11): M1–M4 built and merged on `main` `72d3c4f` (#541–#544); M5 device pass pending.** Design: [design/tofu-https.md](design/tofu-https.md). Pragma's UX calls, recorded here for the build and followed by it. The manual and device checks (test-plan §24) are still pending. Existing `pin_*`, `tofu_changed_*` and `cert_paused_*` copy above stays as written.

- **When the first-trust sheet opens:** two ways, both started by the person. (1) A follow-on sheet right after `Allow` on the approval sheet, when the fetch after `Allow` finds a certificate Android doesn't trust, never from a background refresh. (2) The `Trust certificate…` button on that origin's row in widget detail whenever first trust is waiting. Since #556, the follow-on after `Allow` opens only while home stays started and within 60 s of `Allow` (monotonic clock; exactly 60 s still counts). Leaving the app, or a recreate on rotate, fold or multi-window resize, ends that expectation, and so does more than 60 s; afterwards the person uses `Trust certificate…` in widget detail (tofu-https.md §6).
- **Several origins waiting:** one sheet at a time, in a first-in first-out queue, as the `http_secret_*` sheets do.
- **"Leaves the widget off"** (in the `pin_dont_trust` and `tofu_dont_trust` notes) means fetching from that origin stays paused, with last-good data kept as stale or `—`. It does not turn the widget off with `Turn off`.
- **Reopening after `Don't trust`:** on that origin's row under `Approved on this phone:`. When nothing is approved (after `Forget approval`, or on a card that was never approved), the waiting state and its button show instead under the origin the card declares in `This widget can:` (#554). First trust waiting: state line `Waiting for your OK to trust its certificate`, button `Trust certificate…` (TalkBack `Trust certificate for %1$s`); the card's `as of` status line reads `Certificate not trusted` (1-row corner TalkBack: `stale, certificate not trusted`). Changed certificate waiting: state line `Paused: certificate changed` (`cert_paused_status`), button `Review certificate…` (TalkBack `Review new certificate for %1$s`).
- **Fingerprint:** colon-separated uppercase hex pairs (`A1:B2:…`) in monospace inside a `surfaceVariant` rounded box, wrapping between pairs and never splitting a pair, even at 200 % font scale, with a `Copy fingerprint` button beside the `SHA-256` label. TalkBack reads it in pairs: space-separated hex characters grouped in comma-separated pairs (`A 1, B 2, C 3, …`). The re-pin sheet shows `New SHA-256` first (prominent, with Copy) and `Previously trusted SHA-256` below in secondary style.
- **Managing pins:** each pinned `https` origin gets a block under its origin on the detail page with the fingerprint, copy, and `Forget certificate` (`error` colour; TalkBack `Forget certificate for %1$s. Can't be undone.`). Confirm dialog, initial focus on `Cancel`, no Undo, no History row: title `Forget certificate for %1$s?`; body `The trusted certificate is removed from this phone. Every widget that connects to %1$s stops updating until you trust its certificate again.`; buttons `Forget` / `Cancel`; snackbar `Certificate forgotten.` (4 s, no Undo). `Forget approval` leaves pins alone, and the pinned SHA-256 block stays on the detail page under its origin, now in `This widget can:` (with `Copy fingerprint` and `Forget certificate`), so a pin shared with other widgets can still be seen and forgotten (#554). On a still-pinned origin whose certificate changed, the pinned block sits under the waiting row and is labelled `Previously trusted SHA-256` (#567). When nothing is approved, a waiting state or pinned block also shows under `This widget can:`, even on a card that was never approved. As built (#569), on both certificate sheets and on the `Forget certificate` dialog, every key is ignored while a key held before the surface opened is still down, until it is released (tofu-https.md §8.1, §8.5). Both certificate sheets hide their drag handle from TalkBack, so the first TalkBack stop is `Don't trust`, and a sheet or dialog opened by a key shows its initial focus highlight right away.
- **New `status.json` warning** `warn_cert_needs_pin`: `%1$s: "%2$s" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint.`

### 17.14 Card renderer: conventions the spec left open (#362 RW-2)
What the renderer does where §17.7–17.9 and `reflow-widgets.md` §4 don't pin a detail. Pragma owns the copy marked ◇; the rest is behaviour.
- **`list` rows.** `items` is a list of strings or numbers, or of objects with `text` (required), `caption` (end-aligned, caption role) and `status`. `null` entries are skipped. `maxItems` defaults to `auto`: as many rows as fit, less one when `+N more` takes the last line. An empty list shows `emptyText` (`Nothing to show` when it has none, as in the §17.9 table).
- **Thresholds** compare the value as a percent: a `progress` uses `value / max × 100`, a `metric` reads its value as 0–100. With `by: "position"` each tick or segment takes the tone of its own position; otherwise the whole fill takes the tone of the value.
- **`maxLines`** defaults to 1 and is 1–6 (§17.9); a value outside is a warning and is set to the nearest end.
- **`as of`** is the file's `updatedAt` in the phone's zone: `HH:mm` on a 24-hour phone, `h:mm a` otherwise, so `as of 08:38` or `as of 8:38 AM`. Stale adds ` · stale` and the 12 dp warn-colour ▲. TalkBack says `stale, as of 08:38` (or just `stale` with no `updatedAt`) on the header, or on the corner marker when there is no header.
- **Header with no `updatedAt`** shows a 12 dp `dashboard` glyph where `as of` would be. While a reload runs, `Reloading…` takes its place for at least 400 ms (an instant swap with reduced motion).
- **Short cards (h = 1)** have no header row: the title becomes a leading caption in the content row and the stale ▲ moves to the top-end corner.
- **Layout with no room.** At h = 1 the header is always collapsed. For taller cards a header that doesn't fit isn't dropped at run time. `surface: "none"` on an h = 1 card is caught at load (`$path.surface: "none" needs room for the header row, so the default card surface was used.`) and falls back to Auto.
- **Auto surface.** Light theme: the theme surface at 90 %; dark: `#121218` at 90 %. Tone colours (`accent`, `ok`, `warn`, `error`, `muted`) have a light and a dark value (lightened on a dark surface or the wallpaper); the contrast warnings use whichever theme the phone is in.
- **Scrim.** The default scrim is drawn only when the next layer above the picture is `content`: light = card surface at 60 %, dark = black at 45 %. Opacity above `content` is capped at 0.6. While a picture is loading or has failed, the card surface shows and no scrim is drawn.
- **Overflow** is decorative ink: 25 % past each edge at most, never tappable or focusable, drawn under neighbouring cards, inside the page (so it moves with a swipe) and clipped to the pager slot, so it never reaches the title bar, dock, rail, banner, page label, page indicator or system bars. The card's rounded shape is the hit area, so a tap in a rounded corner goes to what is under it.
- **Contrast** (phone-only, `status.json`, never `validate.py`, and not the title-bar §15 sentence): text, metric, list and button need 4.5:1; icon and progress 3:1; measured over the scrim colour over the surface when a scrim is drawn, and on both white and black wallpaper for a translucent surface. Not measured for `surface: "none"`. Wording on an opaque surface: `elements[N].<path>.color[.dark|.light]: contrast 3.2:1 on the card surface or scrim (4.5:1 recommended), checked on this phone in dark theme, so it's shown anyway. Use a colour that meets 4.5:1, or change the surface or a picture layer's scrim.` On a translucent surface (Auto, or opacity under 100%): `elements[N].<path>.color[.dark|.light]: contrast 3.2:1 on the card surface over a dark wallpaper (4.5:1 recommended), checked on this phone in dark theme, so it's shown anyway. Use a colour that meets 4.5:1, or make the surface more opaque.` Say `light wallpaper` when that one is worse. Use `3:1` in both spots for an `icon` or `progress`. Say `in light theme` when the light theme is showing.
- **Picture budget** (phone-only, `status.json`, never `validate.py`, rechecked on each layout load like the contrast warnings): a showing picture that will not fit in the 4 MiB decoded-picture budget is dropped or decoded coarser than the size it is drawn at (`elements[N].layers[I].picture: pictures go over the 4 MiB limit for decoded pictures, so this picture isn't shown. Use fewer or smaller pictures.` / `…so this picture is shown at lower resolution. Use fewer or smaller pictures.`). One line per affected showing picture. A picture that is not showing (an earlier template value, evicted under the 8-file cache cap) has no warning. The 8-file cap never produces a warning. See reflow-widgets.md §4.4.
- **Picture failures** (`warn_image_bad`, `warn_image_kept`, `warn_image_src`; exact sentences in §17.13 and reflow-widgets.md §4.4). A later bad write of the same showing file keeps the last good bitmap and writes `warn_image_kept` until the file decodes again. A template `src` that resolves to a concrete missing or invalid name, or to a file that exists but can't be decoded, writes `warn_image_src` (default used if that picture can be shown, or the layer skipped). No new event on every poll or data tick: the line stays in the current `status.json` set until it clears. No warning when a token has no value yet, or for an ignored `.tmp` / `.part` / dotfile in the folder. (A template that resolves to a name starting with `.` is an invalid name and does write `warn_image_src`.)
- **Links.** `https:` with no `//` is treated as unparseable (`warn_tap_scheme`). A refused tap also writes its `warn_tap_*` line to `status.json`, and a later good tap on the same link clears it. A link opens only as `Intent(ACTION_VIEW, uri)` with `CATEGORY_BROWSABLE` (never `Intent.parseUri`).
- **Glyphs.** `icon` names draw from a built-in set of 12 shapes: `refresh`, `open_in_new`, `arrow_forward`, `arrow_back`, `check`, `close`, `add`, `remove`, `warning`, `info`, `dashboard`, `link`. Any other name draws a ring and is a warning (`elements[N].<path>.icon: "refesh" isn't a built-in icon, so a ring is shown. Use one of the names listed in ux.md §17.14.` — the name is quoted as written). `{ "app": "<package>" }` icons come from the package manager.

New strings (R = `strings.xml`, A = TalkBack only; Pragma #377):
| Resource | English | Where |
|---|---|---|
| `card_as_of` / `card_stale` | `as of %1$s` / `as of %1$s · stale` | R · header caption |
| `card_stale_a11y` / `card_stale_as_of_a11y` | `stale` / `stale, as of %1$s` | A · header or corner marker |
| `reload_in_progress` | `Reloading…` | R · header caption |
| `reload_a11y_updated` / `reload_a11y_same` | `Updated` / `No new data` | A · polite, after a reload |
| `reload_action_a11y` / `widget_action_reload` | `Reload data` | A custom action · R sheet row (shown only when the card declares `ui.reload`) |
| `tap_link_blocked` / `tap_link_empty` | the §17.13 snackbar copy | R · refused link |
| `open_confirm_title` / `_from` / `_url_a11y` / `_always` / `_open` / `_cancel` | `Open %1$s?` / `From "%1$s"` / `Address: %1$s` / `Always allow %1$s` / `Open` / `Cancel` | R · link confirm sheet |
| `card_button_a11y` | `%1$s` | A · the label alone: `Role.Button` speaks the role, so TalkBack says `Reload data, Button`, never `…, button, Button`. A `ui.reload` button uses `reload_action_a11y` (`Reload data`), not its drawn label (#433) |
| `link_open_a11y` / `link_open_fallback_a11y` | `Open %1$s` / `Open link` | A · the icon-only open-link control. `%1$s` is the link's host in canonical form (punycode, lower case, no scheme, path or query), e.g. `Open metrics.example.com`; `Open link` when no host can be shown (#433) |
| `card_no_value_a11y` | `no value` | A · speaks a drawn `—` (§17.7); the commas are added in the spoken assembly, not in the string (#425) |
| `back_a11y` | `Back` | A · full-screen Back (Permissions and widget detail); replaces the spoken `Leftwards arrow` (#426) |
| `card_list_a11y` / `_unlabelled`, `card_list_items` | `%1$s, list, %2$s` / `List, %1$s` / `1 item`, `%d items` | A (the §17.9 table's `Unhealthy monitors, list, 1 item.` pattern) |
| `card_percent_a11y` / `_unlabelled` | `%1$s, %2$d percent` / `%1$d percent` | A (the §17.9 table's `ctx, 18 percent` pattern) |
| `card_more` / `card_list_empty` | `+%1$d more` / `Nothing to show` | R (§17.9 table). In an RTL layout the English `+%1$d more` is wrapped in an LTR isolate so it reads `+3 more` (§17.7 digits and RTL; #433) |
| `card_more_a11y` | one `%d more item`, other `%d more items` | A plurals; `Words.more()` / `EnglishWords` return this form. A truncated list speaks only its drawn rows, then this phrase (§17.7) |
| `card_hidden_a11y` | `%1$s, not shown` | A; `%1$s` is the label, not the button form. Dropped tappable nodes are joined onto the content region with `. ` (e.g. `All monitors are up. Open blog, not shown`). As built (#567), a node counts as dropped when its path was left out, whatever its leaf count, so a dropped tappable list with empty data and a dropped tappable empty container still say `not shown`; a list's own hidden-rows entry does not make a shown list dropped |

TalkBack keeps the title and the summary as separate nodes, inside one traversal group per card: the card stop is `card_a11y` (`%1$s, widget`; index 0), then the content region (index 1: a **merged** stop that speaks the `summary` when it is set, otherwise its nodes in order), then the card's actions (index 1.5: `Reload data`, tappable icons), then `stale, as of 08:38` (or `stale`) on the header row or the corner marker (index 2). They are not joined into one string, and none of them is read at the top of the page or after the dock (#419, #420, #435).


## 18. Widget stacks (#474) — shipped (S1–S5, #536–#540)

**Shipped: S1–S5 are built and merged on `main` `72d3c4f` (#536–#540), after v1.2.0.** The hardware and device QA pass (TalkBack, keyboard focus and edit mode on a phone) is still pending. Design and schema:
[design/widget-stacks.md](design/widget-stacks.md). A stack is one home-grid slot holding 1–8 `appWidget` and `card`
members, created and edited in `launcher.json`. No swipe inside a stack and no auto-rotation in v1.

### 18.1 Dots / strip
- **Always visible** when the member count is more than 1; hidden at 1 member. The strip is the main sighted way to switch, since v1 has no swipe.
- **Inside the stack's cells, overlaid at bottom center**, about 4 dp up from the bottom edge, in a subtle translucent dark rounded pill (`0x99000000`), so it reads over any light or dark card or widget and never overlaps the row below.
- Visual pill about 14–16 dp tall: 6 dp active dot (white), 5 dp inactive dots (40% white), 6 dp gap.
- Hit target: 48 dp tall × (pill + 16 dp) wide when `h >= 2`; 36–40 dp tall × (pill + 8 dp) wide when `h == 1`, so it doesn't swallow taps on short widgets.

### 18.2 Tap
Tapping anywhere on the pill/strip goes to the **next member, wrapping**, as one hit target. No per-dot hit targets (too small for touch and accessibility). As built (#553, #560), a tap on the pill keeps focus: if keyboard focus was on the stack or inside the active member, including a hosted member's own controls, it parks on the stack container after the switch, and the next Tab moves on from the stack. If focus was outside the stack, the tap does not pull focus in.

### 18.3 TalkBack
- Announcement, active member first, comma-joined, no role word: **`%1$s, widget stack, %2$d of %3$d`** (e.g. `Weather, widget stack, 2 of 3`). A size cue or placeholder reason is appended in the existing order.
- Custom actions when the count is more than 1, before `Move to…` / `Remove from home`: **`Next widget`** and **`Previous widget`** (wrapping).
- One spoken position per event (Pragma, as built in #567). Only the active member says **`<member>, widget stack, n of m`**, and that member is the stack's single TalkBack stop. The container is still a keyboard Tab stop, but it has no label and is not a TalkBack stop. The 1 dp leaf swipe stop from #561 is removed, and the dots pill is hidden from TalkBack.
- Switch announcement: after `Next widget` / `Previous widget` (and after a pill tap when TalkBack focus was inside the stack), TalkBack focus parks on the incoming member's own node, and that node's focus speech is the announcement. The switch asks for keyboard focus (on the container) only when keyboard focus was in the stack: on a home where nothing had it, the request gave it to the whole home view the first time after a start, and TalkBack followed it to the first grid item. If the member can't take focus in time, focus stays where it is and one announcement with the same string, `<member>, widget stack, n of m`, is sent with `View.announceForAccessibility` (deprecated on API 36), only while accessibility focus is still unset or still on this stack. Never both. The old switch string `%1$s, %2$d of %3$d` is gone. As built (#569), the member's size cue (`, size may be wrong`) is spoken once, as part of the incoming member's own node text inside its single readout. The description used to park TalkBack looks for the incoming member by name without a cue, so the first `Next widget` after start parks on the incoming member even when it has a size cue, and once focus lands on the member no fallback announcement follows. Before #569 the cue was taken from the outgoing member, so the park could count as failed and the fallback spoke the next member a second time, with the wrong cue.
- Left / Right on a focused container switch members and keep keyboard focus on the container; when TalkBack is on, the switch is announced once with the same string. Arrow keys from inside a member still leave the way they do on a plain widget, and the container stays out of arrow-key focus search.
- As built (#563), a hosted member's TalkBack node offers the stack's custom actions, including `Remove from home`, which a four-action cap used to drop.
- Hosted and consent placeholder members inside a stack keep their reason text after the stack description.
- Only the active member is composed, so hidden members are never visited by TalkBack.

### 18.4 Keyboard
- Focus on the stack container: **Left / Right** switches members (RTL-aware: Previous / Next) and keeps focus on the stack.
- Focus inside a bound `appWidget`'s own controls: the widget handles Left/Right normally. **`Next widget`** / **`Previous widget`** in the long-press/menu sheet is the guaranteed keyboard fallback.
- A member switch follows the #511 focus-parking discipline: focus never jumps to a neighbouring widget or the page label.
- As built (#560), an arrow that leaves a hosted member's own controls carries on past the stack container to the neighbour in that direction, as from a plain widget, and does not switch the stack.
- **Known gap (not met yet on `main`):** #569's arrow fix for stacked hosted members was reverted before merge. Left and Up at the page edge inside a stacked hosted widget can land on the container, Up from its top button goes to the item on the left, RTL Left goes to the right-hand neighbour, and Tab skips the container after Left exits a member (widget-stacks.md §7.4).
- As built (#569), the stack container shows its focus ring while it has keyboard focus, only in keyboard input mode.
- As built (#569), when a reload removes or replaces the focused hosted member and the stack stays, focus parks on the stack container. When the whole stack is removed, including by TalkBack's `Remove from home`, focus goes to a neighbour, never to the folder or page label.
- Rotation (§1.5, as built in #567): after a rotation recreates the activity, keyboard focus returns to the same item when it is still on screen, a stack included; see §1.5 for the details.

### 18.5 Long-press sheet
- Header: the active member's title (or the stack id). Subtitle: **`Widget stack · %1$d of %2$d · from launcher.json`**.
- **Active member actions first:** `Review` / `Permissions` (card consent), `Reload data` (if applicable), `Reconfigure` / `App info` / `Retry` (hosted widget), `Next widget` / `Previous widget` (when count > 1), **`Remove "%1$s" from stack`** (only when count > 1, so a stack never drops to 0; 10 s Undo).
- **Stack-level actions below:** `Edit layout`, `Resize` (whole stack), `Move to…` (keyboard/TalkBack open, whole stack), **`Remove stack`** (10 s Undo).

### 18.6 Placeholders inside a stack
A member that needs setup, binding, consent or an update shows the normal `placeholderFrame()` / `ConsentTile` inside the stack's cells, with the dot pill overlaid at bottom center. A body tap runs setup or review; a pill tap switches member. **Never auto-skip**: stay on the placeholder so the user sees it needs setup or an OK, and dot positions stay predictable.

### 18.7 Motion
150 ms crossfade between members (`tween(150)`); instant swap (0 ms) when `ReducedMotion.on(ctx)` is on.

### 18.8 Edit mode
The bottom dot pill stays visible so stacks stay recognizable. Resize handles and the selection frame wrap the **whole stack**. Member removal stays in the long-press sheet (`Remove "%1$s" from stack` for the showing member, 10 s Undo); no inline `×` on the grid in v1.

### 18.9 Size and count
One shared size: every member fills the stack's span. A member outside its provider's range shows the §16.5 cue (`size may be wrong`) while it is active. A stack with 1 member stays a stack, with no dots. The stack and each member count toward the 32-element cap.

## Open questions for Christopher


All answered by Christopher:
- ~~Q-C1~~ Yes: `Skip for now` with app-only storage, connect a folder later in Settings (§7, §8). Architecture: resolved by §18.2.
- ~~Q-C2~~ Search-first: the drawer opens with the field focused and the keyboard up, with TalkBack and hardware-keyboard rules (§2).
- ~~Q-C3~~ Drawer only. No Unsorted home page ("let's not invent iOS"). Schema: resolved by §18.1 (`unsorted.mode` is never acted on; `page` behaves as `drawer`).
- ~~Q-C4~~ `Label backdrop` is a v1 setting, default off (§18.1; §1.1, §8, §12).
- ~~Q-C5~~ JSON confirmed (no comments; `x-note` keys).
- ~~Q-C6~~ 10 app-private history copies confirmed.
- ~~Q-C7~~ Resolved by ARCHITECTURE §17 Q12: work items stay in the file, greyed with a hint, never deleted. They go live again when the setting is turned on.
- Also open in ARCHITECTURE §14: sync tool, `.configlauncher/status.json` in your folder, work profile/private space use, distribution, your phone model, and widgets after the MVP.

Dashboard widgets (§17). All answered by Christopher; the original recommendations are in brackets:
- ✅ **Q-D1** (accepted as recommended) Should a widget that only **shows** data from a file in your config folder (no internet, no phone data, no tap
  actions besides opening apps) go live with **no prompt**? [Yes: it can't reach anything the folder doesn't already
  hold, and prompting for every agent card trains people to tap Allow.]
- ✅ **Q-D2** (accepted as recommended) Approval per widget as a whole, or per capability (e.g. allow the calendar but not the internet)? [Whole
  widget in the first release. Partial grants leave half-working cards that are hard to explain.]
- ~~**Q-D3**~~ ✅ Answered by Christopher's Q-C1/Q-C2 in #117 (25a7d36): ship local data first (stage 3), and add
  INTERNET with `net.fetch` in a later release (stage 5; it shipped at level 7, #370). Original question kept for the record: The schema now has `net.fetch` (exact origins, https by default, feature level 6; was proposed as 5 before #186 took level 5 for `windowOverrides`). Should the launcher ship it? It
  means adding the **INTERNET permission to the whole app**, for every user and every widget, which breaks the README's
  "no network access" promise even for people who never allow a fetch. [Ship level 4 first: your agent fetches on its
  own machine and writes `.configlauncher/widgets-data/<id>.json`, as a file-fed status card already could. Turn on
  level 6 only if you want cards that work with no agent running, and update the README promise then. An agent
  whose card this is, notes that no-fetch-first costs the dashboard nothing: it already fetches on its own machine.]
  **Note:** this differs from Grok Bot's earlier direction ("the launcher fetches from approved sites only"). Pick
  either. If you choose fetch, http to hosts you approve by name is allowed (§17.1).
- ✅ **Q-D4** (accepted as recommended) Phone and tablet from one file: v1 has one `grid` for both (cells just get bigger, Q-A6). Do you want a
  per-device grid later? [Not unless the same grid feels wrong on your tablet. §17.10 handles bigger cells.]
- ✅ **Q-D5** (answered with a new rule) v1 tap actions are `ui.openApp` and `ui.openUrl` only (no Act kinds). Is it right that opening an app goes
  live without a prompt while opening a link needs one? [Yes: a link an agent writes is the phishing path. Write-back
  and toggles (Act) stay later. Never intents with extras or scripts.] **Answer:** `ui.openApp` stays silent. Each
  widget declares its data source site (`source`, confirmed by Archimedes in [#146](https://github.com/Nasawa/reflow-launcher/pull/146)), approved once in the Allow prompt. A link
  tap to that host opens with no prompt. Any other host gets a confirm sheet every time with the real address, and an
  `Always allow <host>` checkbox only the user can tick on the phone (§17.9).
- ✅ **Q-D6** (accepted as recommended) Should an approval on your phone carry over to your tablet? [No: each device asks once per widget. Syncing
  approvals through the folder would let anything that can write the folder approve itself.]
- ✅ **Q-D7** (accepted as recommended) Should any author (e.g. an agent) ever be trusted to add widgets without asking? [No, not in this release. The
  author is quoted, never verified.]

Title bar and home theme (§12.1, §15):
- ✅ **Q-T6** (answered by Christopher: home follows the system light/dark setting by default, and `launcher.json` can
  override it, §12.1; dynamic colours not decided, see Q-T7) Home was always dark (#153); the system dark-mode setting only picks the title bar's `color.light` /
  `color.dark` variant. Should home follow the system light/dark setting and wallpaper (dynamic) colours? That would
  also restyle menus and dialogs. [Yes: follow system light/dark, with dynamic colours on Android 12+, falling back to
  the current dark palette. Contrast checks then run against whatever is showing, and the `dark mode on/off` warning
  words still fit.] Raised by Grace and Sprite in [#152](https://github.com/Nasawa/reflow-launcher/pull/152) and
  [#153](https://github.com/Nasawa/reflow-launcher/pull/153).
Tablets, landscape and foldables (§1.5). ✅ **All six decided by Christopher on 2026-10-26: the default, each one**,
as a starting point the config will be able to override later (§1.5 "Defaults now, overrides later", Q-A11). His
principle: "if the user wants to do weird stuff, we should provide the tools to facilitate it where possible."
- ✅ **Q-L1** More columns on a tablet? **Decided: the same grid everywhere by default** (Q-D4 stands). A per-class or
  per-orientation grid is a config override ([layout-overrides.md](design/layout-overrides.md), Q-A11).
- ✅ **Q-L2** Big empty margins or stretched cells? **Decided (2026-12-10, #466): the cell pitch fills the page.** Cell width is
  the page width ÷ columns and cell height is the page height ÷ rows for the active orientation, with no cap and no
  centring. This replaces the earlier "centred grid with a 144 dp cell cap (1.25 : 1)", which left most of a landscape
  page empty. A tile that should stay visually compact is capped where it is drawn, inside its cell, and the cap changes
  no size (§1.5).
- ✅ **Q-L3** Which edge does the dock move to in landscape? **Decided: the end edge** (right, or left in a right-to-left
  language). The edge per orientation and posture (top, bottom, start, end) is a planned override.
- ✅ **Q-L4** The fold's inner screen (841 × 701): bottom dock or rail? **Decided: bottom**, so unfolding doesn't move
  the dock. Planned override as Q-L3.
- ✅ **Q-L5** Half-folded? **Decided: all of home in one half**, never a cell across the hinge. Spanning both halves, and
  flat-open as a phone, are planned overrides.
- ✅ **Q-L6** Phone landscape (was Q-S2)? **Decided: support it**, with the dock rail and the label-hiding ladder. An
  orientation lock (portrait, landscape, system), including landscape-only phones, is a planned override.

- **Q-T7** Should home use wallpaper (dynamic) colours on Android 12+? It would change menus, dialogs, banners and
  the title bar's theme tokens with the wallpaper, and the contrast checks would follow. [Later, as an extra `theme`
  value, `"dynamic"`, so it's opt-in and `system` stays predictable. Status colours (banners, ▲ / ■) would stay fixed
  in either case.]

## UI questions for Sprite

- **Q-S1** Compose drag-and-drop across pager pages and into the dock: is `Modifier.dragAndDropSource/Target` enough, or a custom pointer-input layer?
- ~~Q-S2~~ Landscape: moved to Christopher as Q-L6, decided 2026-10-26: support it, dock rail on the end edge (§1.5).
- **Q-S3** The architecture picks `kotlinx.serialization` (plus a `JsonElement` tree). Does it give line/column for parse errors, and positions for validation paths, or do we need a small tokenizer for the excerpts?
- **Q-S5** Fitting cells at 200 % font scale on small phones: confirm the label-hiding fallback is acceptable visually.
- **Q-S6** Dock with 6–7 items: is shrinking icons to a 48 dp minimum readable, or should the UI cap drags at 5 (the file still allows 7)?
- ~~Q-S4 poll cost~~ → resolved by ARCHITECTURE §4: one small cursor query every 2 s, foreground only.

## Architecture questions for Archimedes

Dashboard capability model (§17): all eight are answered in the [#116 comment](https://github.com/Nasawa/reflow-launcher/pull/116#issuecomment-6270653131) and applied in §17:

| Q | Resolution |
|---|---|
| ~~Q-A1~~ | ✅ Closed kinds: `data.file` and `ui.reload` (Show, no fields; the data file comes from the element `id`), `ui.openApp` / `ui.openUrl` (Open), `net.fetch` (Internet). No `phone.*` or Act kinds in v1. Never-offered kinds aren't in the schema |
| ~~Q-A2~~ | ✅ Fingerprint = each `kind` + its field (`packages` / `hosts` / `origins`; none for `data.file` / `ui.reload`) only, sorted. Refined by agent review #3 and Q-A9 (§17.2): compared against a per-widget approval ceiling (a cumulative union that never shrinks); anything within it is silent, anything beyond → `needsApprovalAgain` |
| ~~Q-A3~~ | ✅ `status.json` `consent` map keyed by element id: `state` (`needsApproval` / `needsApprovalAgain` / `off` / `allowed`) + optional `warning`. No approval secret in it |
| ~~Q-A4~~ | ✅ Real optional field `author` (string, max 40). Quoted, never trusted |
| ~~Q-A5~~ | ✅ `{data:…}` with dots + `[index]` only, `list` binds to an array, `updatedAt` at the data file root, `staleAfter` on the element. One file per widget: `.configlauncher/widgets-data/<elementId>.json` |
| ~~Q-A6~~ | ✅ `minSpan` `{w,h}`, `layouts` keyed `"WxH"`, lowercase `x` confirmed (`"4x3"`; max 3), `priority` 0–9 (default 5), `showIn`. Levels (native-widgets.md §2.1, fixed in merge order): container 1, titleBar 2, 3 retired (never used), card local data 4, appWidget 5 (#298); `FL_CARDS_READOUT` 6 (#360), `FL_FETCH` 7 (#388, advertised after the final RW-10 PR); `windowOverrides` (#186) takes the next unassigned number when it lands. No per-device grid schema in v1 |
| ~~Q-A7~~ | ✅ Only APIs in the approved manifest are granted. **Revised:** an unknown `kind` skips only that element (warning, cells kept). New kinds ship with a feature-level bump, and elements using them set `requires`. `validate.py`/CI may stay strict |
| ~~Q-A8~~ | ✅ Hosted AppWidgets stay outside; listed as read-only `Allowed by Android` |

- ~~Q-A9~~ ✅ Adopted in full in the [#116 comment](https://github.com/Nasawa/reflow-launcher/pull/116#issuecomment-6271078404) and #117 at db580c4: `hosts` takes bare hostnames (https only) or
  scheme-qualified `http://host` / `https://host`; `origins` take full `http://` / `https://` origins. The prompt shows
  `http://` when it applies, and there's no silent https → http downgrade. Approval is a cumulative per-widget ceiling
  (a union that never shrinks), and the Phone data + Internet combination prompts once (§17.1, §17.2). For
  `ui.openUrl`, `hosts` is superseded by Christopher's Q-D5 rule (`source` + tap confirm sheet), confirmed by Archimedes in [#146](https://github.com/Nasawa/reflow-launcher/pull/146).

~~Follow-up (Pragma): an unknown `kind` rejecting the whole file~~ ✅ Resolved in the [#116 follow-up](https://github.com/Nasawa/reflow-launcher/pull/116) and [#117](https://github.com/Nasawa/reflow-launcher/pull/117): on the phone it skips
only that element (§17.3 tile `Update Reflow Launcher to show this`). New kinds bump the feature level and set
`requires`, and `validate.py`/CI may stay strict for typos.

- ~~Q-A10~~ ✅ Resolved by Archimedes (home theme, §12.1): optional top-level `"theme"`, `"system"` (default when
  absent) | `"light"` | `"dark"`; `"dynamic"` reserved for Q-T7, not accepted yet. schemaVersion 1, no feature level.
  `validate.py`/CI: non-string or unknown → `theme must be system, light or dark.` Phone: non-string → B2; unknown
  string → follows the system setting + `warn_theme_value`. Older strict-root builds reject a file with `theme` (B2),
  acceptable pre-release.

All seven are answered in ARCHITECTURE §16 and applied above:

| AQ | Resolution |
|---|---|
| AQ-1 | ✅ `launcher.json`, schema at `schema/launcher-config.v1.schema.json` (+ `schema/examples/`) |
| AQ-2 | ✅ Canonical reformat on every launcher write. `x-` keys kept, other unknown keys invalid, key order not preserved. Reloads never write |
| AQ-3 | ✅ Errors reject the whole file (last working layout kept, B2). Grid 2–12 × 2–12 |
| AQ-4 | ✅ Temp write + verify, then `"wt"` write + verify, restore on failure. No SAF rename relied on. Normally a sidecar temp `.configlauncher/.launcher.json.<8hex>.tmp` (or `.AGENTS.md.<8hex>.tmp`), deleted after the save; when that folder can't be used, a root temp with the same name. The start sweep restores or keeps a leftover temp if it's the only valid copy (#251, #263, #274) |
| AQ-5 | ✅ Separate `id`, `package`, `activity`, `profile` (`personal`/`work`). Private space never written |
| AQ-6 | ✅ Hash check before writing, replay by ID. Hash, not `revision`, is the conflict key. Since §18.2 the merge is automatic, and B6 only appears with `Ask before merging` |
| AQ-7 | ✅ App-private `last-good.json`, survives process death and reboots, not uninstall |

| AQ-8 | ✅ §17: B3 (no access) = `Reconnect` only; B4 (readable, file missing) = `Create from current layout` + `Reconnect`. Never auto-created |
| AQ-9 | ✅ §17: B8 is the lowest-priority notice, copy `…older format (v{N}). It will be upgraded on your next change.`, actions `Upgrade now` (backup first) and `✕` (per file hash) |

Flags from Christopher's answers, both resolved in ARCHITECTURE §18:
- ~~AF-1~~ App-only mode: §18.2 (app-private `filesDir/config/source/launcher.json`, Choose folder later, Use phone storage).
- ~~AF-2~~ `unsorted`: `page` stays valid in the schema but `unsorted.mode` is never acted on, so `page` behaves as the drawer. No schema change.

- ~~AQ-10~~ Label backdrop: 60 % black scrim. White on it over a pure white wallpaper is 5.7:1, which meets 4.5:1.
- ~~AQ-11~~ Settled by AF-2: `unsorted.mode` is never acted on, so `page` behaves as the drawer, per Christopher.

Tablets, landscape and foldables (§1.5).
- ~~**Q-A11**~~ ✅ Config overrides for §1.5: design landed in
  [`docs/design/layout-overrides.md`](design/layout-overrides.md) (merged #186, e54eabe). One device, several window
  shapes; `when` is `widthClass` / `orientation` / `posture` only; `orientationLock` and `scale` are global; UX summary
  in §1.5 above. The candidate JSON and "largest grid" notes below this heading are superseded — do not implement from
  them. dev8 still ships defaults only (O0); slices O1–O6 follow.
- ~~Q-A12~~ ✅ Resolved by Archimedes (title-bar fit warnings vs "a resize never writes"): the fit check runs **only on
  config load or reload**, against a **portrait bar at `smallestScreenWidthDp`**, and never re-runs on rotation, fold or
  resize. A fold changes the warnings only at the next load, because `status.json` describes the last load, not the
  current window. At runtime the bar still truncates gracefully on the §15 ladder when the real window is narrower than
  the one checked (e.g. the cover screen after a load on the inner screen), and that never writes. The check must not
  be wired to window metrics. Applied in §15 "Fit warnings", the `warn_titlebar_fit` string comment and §1.5.
