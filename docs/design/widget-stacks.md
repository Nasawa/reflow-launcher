# Widget stacks: several widgets in one home-grid slot (#474)

**Status:** **shipped.** S1–S5 are built and merged on `main` `72d3c4f` (S1 #536, S2 #537, S3 #538, S4 #539, S5 #540).
The hardware and device QA pass (the S3–S5 phone-check rows) is still pending. Author: Archimedes.
**Baseline:** design written on main `5db9598`; shipped state checked on main `72d3c4f`.
**Decisions:** Christopher approved the product defaults (2026-12-19): mixed Android widgets and Reflow cards, a
`widgetStack` element with `members[]` and one shared size, tap on the dots plus TalkBack and keyboard (no swipe in
v1), no auto-rotation, create and edit in `launcher.json` with whole-stack move, resize and remove plus remove member
on the phone (drag-to-stack later). Pragma's UX calls (2026-12-19) are in §7 and [ux.md](../ux.md) §18.

Related docs:
- [native-widgets.md](native-widgets.md): the hosted `appWidget` element, bindings, bind flow and size rules.
- [reflow-widgets.md](reflow-widgets.md): Reflow readout `card`s, consent and fetch.
- [../research/widgets.md](../research/widgets.md) §5.1: the grid-placement block and the device-local binding table.
  Its "stack composites" are rows and columns inside one card, not this.

## 0. Rulings in one screen

| # | Ruling |
|---|---|
| S-1 | New `elements[]` type `widgetStack`. It takes the **next free feature level when its schema PR merges** (8 if nothing else lands first; `windowOverrides` has no reserved number). `schemaVersion` stays 1. **Shipped:** `widgetStack` took level 8 (`Elements.FL_WIDGET_STACK = 8`, and `Elements.FEATURE_LEVEL = 8`). |
| S-2 | The stack owns `page, x, y, w, h`. `members[]` holds **1–8** `appWidget` and `card` objects (mixed), each with a file-wide unique `id` and **no placement keys**. Two or more is the normal case; one is allowed after a removal (§5). |
| S-3 | Older launchers skip the stack as an unknown type (or as too new when `requires` is set) and keep the stack and its cells reserved, through the existing skip path. |
| S-4 | One **shared element + member walk** feeds `WidgetBindings.settle`, `WidgetRuntime.silentBind`, `HostedWidgets.tiles`, consent cleanup, ID uniqueness, `status.json` and element edits, so member bindings and approvals are never orphaned. |
| S-5 | **One shared size:** every member fills the stack's span. A member outside its provider's range draws with the existing §16.5 "size may be wrong" cue. |
| S-6 | The shown member is stored **device-local by member id** (like `PageById`), never in `launcher.json`. If it was removed, fall back to the first member. |
| S-7 | Only the **active member is composed**, so hidden members never enter Tab or TalkBack order. A member switch reuses the #511 focus-parking discipline, so focus never jumps to a neighbouring widget. |
| S-8 | Not in v1: swipe inside a stack, auto-rotation, drag-to-create on the phone, nested stacks, app or folder members. |
| S-9 | A stack with 1 member stays a stack (matches folders). An empty stack is rejected on load and deleted by an edit. |
| S-10 | The stack **and** each member count toward the 32-element cap (`Limits.MAX_ELEMENTS`). At most 8 members per stack. A stack that is itself skipped counts only as 1 (§2.4). |

## 1. Research: how others do stacks

| Launcher | How a stack works |
|---|---|
| **Samsung One UI** (reference only, not a UI to copy) | One widget-sized spot holding several widgets; swipe sideways to move between them; small page dots under the tile show the count and position. Dots show for about a second after you interact and on arriving at a page, not otherwise. The home page swipe still works. |
| **Niagara** | Widget stacks and pop-ups hold third-party widgets (reflow-widgets.md §1.1). |
| **Smart Launcher** | Widget stacks hold third-party widgets (reflow-widgets.md §1.1). |
| **iOS Smart Stack** | Several widgets in one spot, changed by swiping or by timed rotation. |

Takeaways: one shared spot and one shared size are the common model. Swipe is the usual gesture, but it competes
with the home page swipe, and Reflow's page swipe, drag and edit-mode gestures already share the grid. So v1 uses an
explicit tap target (the dots) plus TalkBack and keyboard, and leaves swipe for later.

## 2. Schema

### 2.1 Shape

```json
{
  "id": "stack-glance",
  "type": "widgetStack",
  "requires": 8,
  "page": "home", "x": 0, "y": 2, "w": 4, "h": 2,
  "members": [
    { "id": "weather-main", "type": "appWidget",
      "content": { "provider": { "package": "com.example.weather", "class": ".WeatherWidget" } } },
    { "id": "status-card", "type": "card", "requires": 6, "title": "Status",
      "layouts": { "4x2": [{ "type": "metric", "label": "Monitors", "value": "{data:monitors.summary}" }] } }
  ]
}
```

- **Stack keys:** `id`, `type`, optional `requires`, optional `enabled`, the placement block `page, x, y, w, h`
  (all five required; a stack is never anchored), and `members` (required). Strict like every known type: unknown
  keys are errors, `x-` keys allowed at the top level only.
- **Members:** each member is an `appWidget` or a `card` object exactly as it would be written at top level,
  **minus** `page, x, y, w, h` and `anchor`. A placement key on a member is an error:
  `elements[2].members[1]: a stack member has no placement; the stack sets the size.`
  A member's own rules (provider, capabilities, secrets, `requires`, `enabled`) are unchanged and validated by
  the member type's existing validator.
- **Member `requires`:** a member is skipped inside the stack (kept verbatim, cells unaffected) when its
  `requires` is above the launcher's level or its capability kind is unknown, with the usual warning. It still
  counts as a member for the count.
- **Member order** in `members[]` is the order of the dots and of Next / Previous.
- **Paths** for errors and warnings: `elements[i].members[j]…`.

### 2.2 Validation (phone, `validate.py`, schema, fixtures)

| Rule | Result |
|---|---|
| `members` missing, not an array, or empty | Error: `elements[i].members: a widget stack needs at least one member.` |
| More than 8 members | Error: `elements[i].members: at most 8 members in a stack.` |
| Member `type` is `widgetStack` | Error: `elements[i].members[j]: stacks can't be nested.` |
| Member `type` anything but `appWidget` or `card` | Error: `elements[i].members[j]: a stack holds appWidget and card members only.` |
| Duplicate `id` (stack, member, top-level element, or item) | Existing duplicate-id error |
| Placement missing, or `anchor` present | Existing placement errors |
| Stack + members + other elements over 32 | Error, same sentence style as the current `elements` limit, counting members |

The schema adds `$defs/widgetStack` and a `members` item that is `oneOf` the card and appWidget definitions with the
placement keys forbidden. The element base block's description lists `widgetStack` and its level.

**Forward compatibility (S1 review note):** the nested-stack check applies only to a member this launcher can show.
A member whose own `requires` is above the launcher's level is skipped with the usual warning before its type is
checked, so a nested `widgetStack` member with, for example, `requires: 9` is **skipped with a warning, not rejected**
as nested. This matches the forward-compatibility rule: an element that needs a newer level is kept verbatim and
never validated further. Both the phone and `scripts/validate.py` do this.

### 2.3 Older launchers and forward compatibility

- A launcher below the stack's level skips the whole `widgetStack` through the existing path: unknown `type`, or
  `requires` too high. The warning is the existing one, the element is kept verbatim on every write, and
  `Elements.reserved()` keeps its cells free of apps. Members are not looked at.
- The stack's level also covers its members: a stack never contains a member that needs a level above the stack's
  own level unless the member sets its own `requires`.
- `pages[].overrides` keyed by the **stack id** may set `enabled: false` (hides the whole stack, cells kept), as for
  other elements. An override keyed by a **member id** is ignored with a warning in v1:
  `pages[j].overrides: "<member id>" is a stack member, so its override was ignored.`

### 2.4 Limits

- `Limits.MAX_ELEMENTS = 32` counts top-level elements **plus** every stack member, shown or skipped.
- **Skipped stacks (S1 review note):** "every stack member" means every member of a stack this launcher **shows**.
  Every member of a shown stack counts, whether that member is shown or skipped. A stack that is **itself skipped**
  (for example `requires: 9` at level 8, or a launcher below level 8) counts only as 1 skipped element: its members
  are neither inspected nor counted. So 30 top-level elements plus such a stack with 3 members is accepted. This
  matches §2.3 ("Members are not looked at"), and both the phone (`Validator`) and `scripts/validate.py` behave
  this way, because a skipped element's type validation, which adds its members, never runs.
- `Limits.MAX_STACK_MEMBERS = 8` per stack.
- Agents are told both limits in AGENTS.md / the schema README when S1 lands.

## 3. The shared element + member walk

Before S2, several places read `c.elements` directly and filtered on `type == "appWidget"` or looked cards up by element
id: `WidgetBindings.settle` (lines ~94–128), `ConsentStore.settle` (the id set and `byId` map), `HostedWidgets.tiles`,
`WidgetRuntime.silentBind`, the status writer, and the element edits and undo merge. A member is invisible to all of
them unless they look inside stacks, and a member whose binding or approval is treated as "gone" would be deleted.

**Rule:** one helper, e.g. `Elements.walk(c)`, yields every element-like object with:
- its `id`,
- its object,
- its **path** (`elements[i]` or `elements[i].members[j]`),
- its **effective placement**: its own for a top-level element, the stack's for a member,
- its **container**: top level, or the stack id,
- whether it is shown (the container's skip state and its own).

Everything that keys device-local state by element id uses the walk:

| Place | Change |
|---|---|
| `WidgetBindings.settle` | The `appWidget` id map comes from the walk, so a member's binding is kept while its member is in the file, including a skipped stack or skipped member. A member that left the file follows the existing remove / hold / Undo rules. |
| `WidgetRuntime.silentBind` | Binds allowed providers for members too. |
| `HostedWidgets.tiles` | A member `appWidget` becomes a tile with the stack's placement (so the size check uses the stack's span) and its container. Only the active member is drawn (§6). |
| Consent cleanup (`ConsentStore.settle`, `Consent.cards`) | Member cards keep their approvals; a member card is a card for consent. |
| ID uniqueness | Members join the file-wide id set. |
| `status.json` | Member ids appear in `appWidgets` and `consent` like top-level ones. New, optional: `widgetStacks`: stack id → `{ "members": [...ids in order...], "active": "<member id>" }`. |
| Refresh schedule (`fetch/SourcePlan.kt`, S3) | A card member's `net.fetch` sources are scheduled from the walk, with the stack's page; a member is left out when the member or its stack is skipped, or when the stack is `enabled: false`. |
| Card lookup and tap links (`ui/CardHost.kt`, S3) | `element(id)` finds a card member through the walk. `link(...)` reports a refused or confirmed tap link at the walk's path, so a member's warning path is `elements[i].members[j]…`. |
| Element names (`ui/ElementActions.kt`, S5) | `ElementInfo.name` finds a member through the walk, so sheets and menus name a member by its own `title` or label. |
| Element edits, undo merge, reserved cells | Move, resize and remove act on the stack as a whole; removing a stack removes its members' bindings and approvals through the same held/Undo path as a removed widget. Reserved cells are the stack's cells. |

Hidden members keep their bindings, approvals, fetched data and refresh schedule. Hiding is only about drawing and
input, never about state.

## 4. Size

- One size for the stack. Every member is laid out in the stack's `w × h` cells.
- A hosted member outside its provider's min/max shows the existing §16.5 cue (amber outline, ▲ badge, TalkBack
  `, size may be wrong`) **when it is the active member**, and its warning is in `status.json` whether or not it is
  active. The warning path is `elements[i].members[j]`, and the size named is the stack's.
- A card member uses its normal span rules (`minSpan`, layouts) against the stack's span. As built (#551), a card member is laid out at the stack's shared `w`×`h`: its `layouts` breakpoints are matched against the stack's size, so a card member in a 4×2 stack picks its `4x2` layout, the same as the card outside a stack. A card member in a 1-row stack shows no `as of` header, the same as a standalone 1-row card.
- Resizing the stack re-runs the size check for each member at the new span (#444 / #466 rules, unchanged).
- No auto-resize, no per-member size.

## 5. Members, count and removal

- Create and edit stacks in `launcher.json`. A new stack normally has 2–8 members.
- Removing a member on the phone writes `launcher.json` without that member. If one member is left, the stack
  **stays a stack** (matches folders) and the dots are hidden.
- An edit that would leave zero members deletes the stack (and frees its cells). A file with an empty `members`
  is rejected (§2.2).
- Removing the stack removes all members. Both removals offer the 10 s Undo snackbar (§7.5).
- The removal snackbar for a stack names the active member by the sheet header rule: the active member's title, else its member id, else the stack id. A stack has no title of its own, so before #554 it showed the raw stack id. Since #556 this holds on every removal path, not only `Remove stack` in the stack sheet: TalkBack's `Remove from home` custom action on the stack goes through the same `removeElement`, which names a stack with `WidgetStackUi.activeLabel` (#556). As built (#563, #564), the same rule names a stack in the `Resize %1$s` and `Move %1$s` dialogs, opened from TalkBack's `Resize…` / `Move to…` actions, from the stack sheet's assisted `Resize` or its `Move to…`, and in their failure notes `Couldn't resize "%1$s": that space is taken.` and `Couldn't move "%1$s": that space is taken.`. The "space is taken" notes of a drag resize or drag move use it too, and keep the last active-member name shown for the stack if the stack has already left the config when the write is refused. All of these go through `removedName(id)`.
- Adding a member, reordering, and drag-to-stack are file edits in v1.

## 6. The shown member and rendering

- **Device-local selection:** a small store keyed by **stack id → shown member id**, device-local like the binding
  and consent stores (excluded from backup and transfer), and kept across activity recreation like `PageById`
  keeps the page by id. Never written to `launcher.json`.
- **Shipped store:** `store/StackSelectionStore.kt` keeps it in `filesDir/widgets/stack-selection.json`, under
  `widgets/`, which `res/xml/data_extraction_rules.xml` excludes from cloud backup and device transfer. If the
  saved member is absent, removed or skipped, it falls back to the first shown member without changing the file.
- If the stored member id is no longer in the stack, show the **first** member. If nothing is stored, show the first.
- If an agent reorder moves members, the shown member follows its id.
- **Only the active member is composed.** Hidden members have no views, so they can't take Tab focus, TalkBack
  focus or taps. A hidden hosted member's `AppWidgetHostView` is not attached while hidden; its binding stays.
- **Member switch and focus (#511 discipline):** before the old member leaves composition, if keyboard focus
  is on the stack or inside the active member, park it on the **stack container**. TalkBack focus is not parked there:
  it goes to the incoming member's own node (ux.md §18), and a TalkBack switch asks for no keyboard focus. Then compose the
  new member and hand focus back: to the stack container when the switch came from the container, the dots, a
  TalkBack action or the sheet; never to a neighbouring widget or the page label. A switch never moves focus to W2
  or any other element, and never bounces.
- If the active member is removed or replaced by a reload while focused, the same parking applies and focus lands
  on the stack container.
- As built (#569), this also holds when keyboard focus is inside a hosted member's own controls and a reload removes or replaces that member while the stack stays on the page: focus parks on the stack container instead of moving to a neighbouring widget. A late release of an older view of the same member, from the stack's crossfade, no longer drops the view still on screen, and the check runs even when the removed widget is already detached.
- As built (#569), when the whole stack is removed, including by TalkBack's `Remove from home` on the stack, focus uses the usual neighbour fallback (the next stop in row-major order, else the previous stop, else the page label, else the top bar; ux.md "Focus after a surface closes"), never the folder label or the page label as a default. Before #569 the stack's actions recorded the return under the active member's key, so no return was found.

## 7. UX (Pragma, 2026-12-19)

### 7.1 Dots / strip
- **Always visible** when the member count is more than 1; hidden at 1 member. v1 has no swipe, so the strip is
  the primary sighted way to switch.
- Placed **inside the stack's cells, overlaid at bottom center**, about 4 dp up from the bottom edge, in a subtle
  translucent dark rounded pill (`0x99000000`), so it reads over any light or dark card or widget and never
  overlaps the row below.
- Visual pill about 14–16 dp tall: 6 dp active dot (white), 5 dp inactive dots (40% white), 6 dp gap.
- Hit target: **48 dp tall × (pill + 16 dp) wide** when `h >= 2`; **36–40 dp tall × (pill + 8 dp) wide** when
  `h == 1`, so it doesn't swallow taps on short widgets.

### 7.2 Tap
Tapping anywhere on the pill/strip goes to the **next member, wrapping**. It is one hit target; there are no
per-dot hit targets (too small for touch and accessibility). As built (#553, #560), a tap on the pill keeps
focus. If keyboard focus was on the stack or inside the active member, including a hosted member's own
controls, it parks on the stack container after the switch, and the next Tab moves on from the stack. A tap
puts the window in touch mode, where the container's focus request would be refused, so when that tap is the
one that entered touch mode and focus had been inside the stack, the stack first leaves touch mode. If focus
was outside the stack, the tap does not pull focus in and leaves the input mode alone.

### 7.3 TalkBack
- Announcement, active member first, comma-joined, no role word: **`%1$s, widget stack, %2$d of %3$d`**
  (e.g. `Weather, widget stack, 2 of 3`). Any size cue or placeholder reason is appended in the existing order.
- Custom actions when the count is more than 1, before `Move to…` / `Remove from home`: **`Next widget`** and
  **`Previous widget`** (wrapping).
- One spoken position per event (Pragma, as built in #567). Only the active member says **`<member>, widget stack, n of m`**, and that member is the stack's single TalkBack stop. Every member type carries it on its own node, including a live card member with no rendered view, which gets it through `stackA11y`.
- The container is still a keyboard Tab stop, with its focus ring (drawn only while it has keyboard focus and the input mode is keyboard, #569), but it has no label and is not a TalkBack stop, so TalkBack skips it. The 1 dp leaf swipe stop from #561, and the hosted member's `setTraversalAfter` to it, are removed. The dots pill is hidden from TalkBack; a tap on it still switches the member.
- Switch announcement: after `Next widget` / `Previous widget`, TalkBack focus parks on the **incoming member's own node** (a card, consent tile or placeholder node, or a bound widget's host view), and that node's focus speech, `<member>, widget stack, n of m`, is the announcement. Parking is retried over a few frames and once more after the crossfade. A pill tap does the same when TalkBack focus was inside the stack. If the member can't take focus in time, focus stays where it is and one announcement with the same string is sent with `View.announceForAccessibility` (deprecated on API 36), and only while accessibility focus is still unset or still on this stack. Never both: once the incoming member has taken TalkBack focus, a later loss within the crossfade window does not add the fallback announcement. The old switch string `%1$s, %2$d of %3$d` (`stack_switched_a11y`) and the container label `Widget stack, n of m` (`stack_container_a11y`) are gone. As built (#569), the member's size cue (`, size may be wrong`) is spoken once, as part of the incoming member's own node text inside its single readout. The description used to park TalkBack looks for the incoming member by name without a cue, so the first `Next widget` after start parks on the incoming member even when it has a size cue, and once focus lands on the member no fallback announcement follows. Before #569 the cue was taken from the outgoing member, so the park could count as failed and the fallback spoke the next member a second time, with the wrong cue.
- Left / Right on a focused container switch members and keep keyboard focus on the container. When TalkBack is on, that switch is announced once with `<member>, widget stack, n of m`; with TalkBack off nothing is announced. Arrow keys from inside a member still leave the way they do on a plain widget, and the container stays out of arrow-key focus search (§7.4).
- As built (#563), a hosted member's TalkBack node offers the stack's custom actions, `Next widget` and `Previous widget` (when more than one member is shown) followed by `Resize…`, `Move to…` and `Remove from home`. Before #563 a hosted view exposed at most four custom actions, so `Remove from home` was dropped on a hosted member; the cap now follows the seven action ids.
- Hosted placeholder members (for example unbound) and consent placeholder members inside a stack keep their reason text after the stack description: `<member>, widget stack, n of m, <reason>`.

### 7.4 Keyboard
- When focus is on the stack container itself, **Left / Right** switches members (RTL-aware: Left is Next in RTL,
  Right is Previous) and keeps focus on the stack.
- When focus is inside a bound `appWidget`'s own controls, the widget handles Left/Right normally.
  **`Next widget`** / **`Previous widget`** in the long-press/menu sheet is the guaranteed keyboard fallback.
- Left / Right that leaves a member's inner controls for a neighbouring widget behaves the same as on a plain widget: focus moves to the neighbour and the stack doesn't switch (#6b ruling, recheck 21). As built (#560), this holds for a hosted member too: an arrow pressed while focus is inside the hosted member's own controls is noted, and if the container then takes focus, it carries focus on in the same direction, so Left, and Up, leave the stack instead of stopping on the container. The note applies only to that arrow's own key event and is cleared one frame after its key-up. The container stays a Tab stop, and Left / Right on the container itself still switch members.
- **Known gap (not met yet on `main`):** the group 4 change in #569 that kept the stack container out of arrow search inside a hosted member was reverted before #569 merged, because it dropped the container from the Tab order and did not fix the arrows. So on `main`, Left and Up at the page edge inside a stacked hosted widget can land on the container; Up from the top button of such a member goes to the item on the left instead of the one above; in RTL, Left goes to the right-hand neighbour; and after Left takes focus out of a member, later Tab cycles skip the stack container. The rule above stays the target.
- As built (#569), the stack container draws the same focus ring as the other stops while it has keyboard focus, and only while the input mode is keyboard, so touch mode shows no ring.
- **Menu** and a held **Enter** (or D-pad centre) on the stack container open the stack sheet, as on every other home item (#553). **Shift+F10** does not, the same as on other surfaces. A short Enter does nothing.
- Tab moves through the stack container and the active member's controls only.
- Rotation (ux.md §1.5, as built in #567): a rotation recreates the activity (the manifest sets no `android:configChanges`), and afterwards keyboard focus returns to the same item when it is still on screen, a stack included. See ux.md §1.5 for which stops are restored and when the restore is cancelled.

### 7.5 Long-press sheet
- Header: the active member's title (or the stack id). Subtitle: **`Widget stack · %1$d of %2$d · from launcher.json`**.
- **Active member actions first:** `Review` / `Permissions` (card consent), `Reload data` (if applicable),
  `Reconfigure` / `App info` / `Retry` (hosted widget), `Next widget` / `Previous widget` (when count > 1),
  **`Remove "%1$s" from stack`** (only when count > 1, so a stack never drops to 0; 10 s Undo).
- **Stack-level actions below:** `Edit layout`, `Resize` (whole stack), `Move to…` (keyboard/TalkBack open, whole
  stack), **`Remove stack`** (10 s Undo).

### 7.6 Placeholders inside a stack
A member that needs setup, binding, consent or an update shows the normal `placeholderFrame()` / `ConsentTile`
inside the stack's cells, with the dot pill overlaid at bottom center. A body tap runs setup or review; a pill tap
switches member. **Never auto-skip** a placeholder member: stay on it so the user sees it needs setup or an OK, and
dot positions stay predictable.

### 7.7 Motion
A 150 ms crossfade between members (`tween(150)`); an instant swap (0 ms) when `ReducedMotion.on(ctx)` is on.

### 7.8 Edit mode
The bottom dot pill stays visible so stacks stay recognizable. Resize handles and the selection frame wrap the
**whole stack**. Member removal stays in the long-press sheet (`Remove "%1$s" from stack` for the showing member,
with 10 s Undo); no inline `×` on the grid in v1. Dragging moves the whole stack.

## 8. Consent and privacy

- Each member keeps its own consent: a card member has its own approval, a hosted member has Android's bind
  dialog. A stack adds no consent of its own.
- A hidden member's approval state is unchanged; its consent tile appears when it becomes active.
- The selection store holds ids only, stays on the phone, and is excluded from backup and transfer.
- Examples and fixtures use placeholders only (`com.example.*`, `status.example.com`, `sensor.example_*`).

## 9. Milestones (build order)

| Step | Scope | Done when |
|---|---|---|
| **S1 Schema** | `widgetStack` type, level bump, schema, codec, `Validator`, `validate.py`, fixtures (valid mixed stack, 1-member stack, empty, 9 members, nested, bad member type, placement on member, duplicate ids, 32-cap counting members), skip path for older levels, AGENTS.md limits | Fixtures pass on phone rules and `validate.py`; an older level skips and keeps cells |
| **S2 Shared walk** | `Elements.walk` and every caller in §3; `status.json` `widgetStacks`; edits and undo for whole stack and remove member | Unit tests: member bindings and approvals survive loads, reloads, reorders and Undo; none orphaned |
| **S3 Render and selection** | Stack container, active member only, device-local selection with first-member fallback, shared size and cue, placeholders inside a stack | Only the active member is drawn; selection survives recreation and reload |
| **S4 Input and UX** | Dots pill and hit targets, tap cycle, TalkBack copy and actions, polite announcement, keyboard Left/Right, long-press sheet, motion and reduced motion, focus parking on switch | QA matrix rows for S4 pass on debug and minified |
| **S5 Phone edits** | Whole-stack move, resize, remove; remove member; 1-member stack; Undo; edit mode frame | QA matrix rows for S5 pass; docs synced |

Each step is its own PR where practical. S2 can land before S3 with no visible change.

## 10. QA matrix (Sprite and Grace)

Target behaviour for #474. S1–S5 are built and merged on `main` `72d3c4f` (#536–#540); the hardware and device QA
rows are still pending. Debug and minified (r8) builds must agree.

| ID | Step | Check | Expected |
|---|---|---|---|
| WS-1 | S1 | Load a valid mixed stack (appWidget + card) | Shown; cells reserved; no warnings |
| WS-2 | S1 | Empty `members`; 9 members; nested stack; app member; placement key on a member | Each rejected with the §2.2 sentence |
| WS-3 | S1 | Duplicate id between a member and a top-level element | Duplicate-id error |
| WS-4 | S1 | 30 top-level elements + a stack of 3 members | Over 32: rejected |
| WS-5 | S1 | Stack on a launcher below its level (test with a lower level) | Skipped with the usual warning, kept verbatim on write, cells free of apps |
| WS-6 | S1 | 1-member stack | Valid, shown, no dots |
| WS-7 | S2 | Bind a member widget, reload, reorder members, restart | Binding kept; no "Tap to set up" |
| WS-8 | S2 | Approve a member card, reload, move the stack | Approval kept |
| WS-9 | S2 | Remove stack, then Undo within 10 s | Members' bindings and approvals back |
| WS-10 | S2 | Remove one member, then Undo | That member back in its place with its binding/approval |
| WS-11 | S2 | `status.json` | Member ids in `appWidgets` / `consent`; `widgetStacks` lists members and active |
| WS-12 | S3 | Switch member, recreate activity (rotate), reload | Same member shown by id |
| WS-13 | S3 | Agent removes the shown member | First member shown |
| WS-14 | S3 | Member outside provider min/max | §16.5 cue when active; warning path `elements[i].members[j]` |
| WS-15 | S3 | Placeholder member (needs setup / consent) | Normal placeholder in the stack; not auto-skipped |
| WS-16 | S4 | Tap the pill repeatedly | Next member each tap, wraps; 150 ms crossfade; instant with reduced motion |
| WS-17 | S4 | Pill size and placement at `h == 1` and `h >= 2`, font scale 2.0 | §7.1 sizes; inside the cells; readable over light and dark |
| WS-18 | S4 | TalkBack on the stack | `%1$s, widget stack, %2$d of %3$d`, spoken by the active member only (the container and the pill are not TalkBack stops); `Next widget`, `Previous widget` before `Move to…`; after a switch, TalkBack focus on the incoming member, whose focus speech is the announcement, or one announcement with the same string if it can't take focus, never both (#567) |
| WS-19 | S4 | TalkBack swipe through the page | Hidden members never visited |
| WS-20 | S4 | Keyboard Tab through the page | Hidden members never focused; Left/Right on the container switches and keeps focus on the stack |
| WS-21 | S4 | Keyboard Left/Right inside a bound widget's controls | Widget handles it; sheet fallback switches |
| WS-22 | S4 | Switch member with focus on the stack, on an inner control, and with TalkBack focus, stack next to another widget | Focus stays on the stack or the new active member; never on a neighbour or the page label; no bounce (ReflowFocus trace) |
| WS-23 | S4 | Long-press sheet | §7.5 header, subtitle and order; `Remove "…" from stack` absent at 1 member |
| WS-24 | S5 | Move, resize, remove stack in edit mode and from the sheet | Whole stack moves/resizes/leaves; 10 s Undo on remove |
| WS-25 | S5 | Remove members until one is left | Stays a stack, dots hidden |
| WS-26 | S5 | Edit mode look | Pill visible; frame and handles around the whole stack; no inline `×` |
| WS-27 | S5 | RTL layout | Left/Right reversed; dots order mirrored as appropriate |

## 11. Out of scope for v1

Swipe inside a stack; auto-rotation or timed switching; drag-to-stack or phone-side stack creation; nested stacks;
app, folder or shortcut members; per-member sizes; per-member page overrides; adding members on the phone.
