---
name: reflow-launcher
description: Edit a Reflow Launcher home screen (launcher.json) safely - place, move and group Android apps, manage pages, the dock and drawer rules, validate against the schema, and read the phone's status. Use when a folder contains launcher.json and .configlauncher/, or the user asks to organize their Android home screen.
---

# Reflow Launcher layout editing

## When to use
The working folder contains `launcher.json` (usually with `.configlauncher/` beside it), or the user asks to organize the home screen of a phone running Reflow Launcher.

## Inputs to read first
- `launcher.json`: the layout. Schema: https://github.com/Nasawa/reflow-launcher/blob/main/schema/launcher-config.v1.schema.json
- `.configlauncher/apps.json`: installed apps. The only valid source of package and activity names.
- `.configlauncher/status.json`: whether the phone accepted the current file, with error paths.
- `AGENTS.md` in the folder, if present: the same rules, kept with the file.

## Procedure
1. Git folder: `git pull --rebase`.
2. Plan the edit by IDs. Keep existing IDs; new IDs match `^[a-z0-9][a-z0-9_-]{0,63}$`, unique file-wide (`a-` app, `s-` shortcut, `f-` folder, `r-` rule; readable page IDs).
3. Edit:
   - Page items: `x`/`y` inside `grid`, one per cell, array in row-major order (y, then x).
   - Dock (≤ 7) and folder items (≤ 48): no `x`/`y`; array order is display order. No nested folders.
   - Only `app`, `shortcut`, `folder` types. Notes go in `x-` keys. Bump `revision`.
   - Omit blocks you don't use; don't add defaults.
   - Apps not in `apps.json`: don't add; report them to the user.
4. Validate: `python3 validate.py launcher.json`, then `python3 validate.py --format launcher.json` for canonical output (download `scripts/validate.py` from https://raw.githubusercontent.com/Nasawa/reflow-launcher/main/scripts/validate.py if it isn't present).
5. Write the whole file at once; commit and push (never force-push; on rejection pull --rebase, re-validate, push).
6. After sync, read `.configlauncher/status.json`. Errors mean the phone kept its last working layout; fix the listed paths and repeat. A parse error on read means a write in progress: retry after a second. If it still doesn't parse and `status.json` shows `parse_error` with the warning that the phone has a change that isn't saved yet, write the file again. `result` `conflict` means the user is choosing between your file and the phone's change (wait); if `conflict` lists errors, your latest write doesn't load, so write a valid file (the user still picks). A `warnings` line saying another write overlapped the phone's save and was cut off means your write was lost: write the file again. If your change must not be lost, re-read `launcher.json` a few seconds after `status.json` shows `ok` and check that your change is in it: a write that lands at the very moment the phone saves its own change can be replaced without a trace. If it's missing and there was no conflict, write it again.
7. Optional, with adb: `adb shell am broadcast -a com.anigeek.reflowlauncher.RELOAD -p com.anigeek.reflowlauncher` (or `-n com.anigeek.reflowlauncher/dev.nasawa.configlauncher.ReloadReceiver`) reloads immediately and rewrites `status.json`. Result codes: `0` unchanged, `1` reloaded, `2` rejected (read `status.json` and fix; the phone merges its pending change once the file is valid), `3` unavailable (retry later), `4` busy: a drag, the phone's conflict prompt, or a phone edit still in its sub-second save delay (back off and retry), `5` timeout after 8 s (retry later), `6` save_failed: the phone couldn't save its own change and will merge it onto your file (see `warnings` in `status.json`; retry later).

## Android widgets
Root `elements[]` entry, not a page item: `{"id": "w-…", "type": "appWidget", "requires": 5, "page", "x", "y", "w", "h", "content": {"provider": {"package", "class"}}}`, optional `enabled`, `content.label` (≤ 40), `content.profile` (`personal` | `work`). Cells inside the grid, no overlap with items or elements. No `style` (rejected). Never invent a provider: use `widgets[]` in `apps.json` (`package`, `class`, `label`, `size` = default cells on this phone's grid, `minSize`, `maxSize`, `resize`, `configure`) and take `w`/`h` from `size`. The phone binds it silently when Android allows and no setup screen is needed; otherwise it shows `Tap to set up`. `status.json` `appWidgets` maps element ID → `bound` | `needsSetup` | `needsConfig` | `notInstalled` | `unsupported` | `failed`; setup states are fixed on the phone, not in the file. Size warnings use the current cell size, so landscape-only warnings after a rotation need no change. Older app versions skip it with an "Update the app" warning and keep its cells.

## Dashboard cards
A `card` is a read-only readout in the root `elements` array (`requires` 6, or 7 when the phone fetches the data, Example 3), drawn from a data file you write or, at level 7, from a source the phone fetches. The rules (shape, nodes, tokens, capabilities, limits) are in the folder's `AGENTS.md`; this section has the worked examples.

**Where files go.** Create `.configlauncher/widgets-data/` first (it isn't there yet on a fresh folder). Write the data file before the card in `launcher.json`, or the phone warns that the data file is missing. The data file is `.configlauncher/widgets-data/<card id>.json` (UTF-8 object, `updatedAt` at the root, at most 256 KiB). Pictures are files you add (the phone doesn't create them) in `.configlauncher/widgets-data/<card id>/` (PNG, JPEG or WebP, still, at most 1 MiB and 2048 px; names of up to 80 ASCII letters, numbers, dashes, underscores and dots, never two dots in a row, starting with a letter or number). Commit `widgets-data/` with the layout: it is yours, unlike `status.json` and `apps.json`.

The examples below each fit the default 4×5 grid and use separate pages so they don't overlap. Add that page if it isn't in the file, or place the card in a free cell on an existing page.

**Write temp-then-rename.** Write `.<name>.tmp` (or `<name>.tmp`) in the same folder, then rename it over the real name. Never write the final name in place. The phone ignores names that start with `.` or end in `.tmp` or `.part`, and keeps the last good values or picture if a file is half-written or can't be read. Do the same for every picture.

**Notes.** Put notes in keys that start with `x-`, on the card or in `launcher.json`. Any other unknown key is an error.

### Example 1: a status card with a link (data file only)
A card with `source` and `ui.openUrl`: a tap on a link under `status.example.com` opens silently after the user approves the source once; any other host asks every time. `header: false` would be ignored here, because the card opens links.
```json
{
  "id": "w-status", "type": "card", "requires": 6,
  "page": "home", "x": 0, "y": 0, "w": 4, "h": 5,
  "minSpan": { "w": 2, "h": 2 },
  "title": "Example Co", "author": "agent",
  "source": "https://status.example.com",
  "capabilities": [ { "kind": "data.file" }, { "kind": "ui.reload" }, { "kind": "ui.openUrl" } ],
  "data": { "staleAfter": "PT30M" },
  "layouts": {
    "2x2": [
      { "type": "metric", "label": "Monitors", "value": "{data:monitors.summary}", "status": "{data:monitors.status}" }
    ],
    "4x5": [
      { "type": "tile", "tap": { "kind": "ui.openUrl", "url": "{data:blog.url}" }, "children": [
        { "type": "text", "role": "caption", "text": "Latest on status.example.com" },
        { "type": "text", "role": "title", "text": "{data:blog.title}", "maxLines": 2 },
        { "type": "text", "role": "body", "text": "{data:blog.excerpt}", "maxLines": 1 }
      ] },
      { "type": "row", "children": [
        { "type": "metric", "label": "Site A", "value": "{data:site_a.value}", "status": "{data:site_a.status}", "weight": 1 },
        { "type": "metric", "label": "Site B", "value": "{data:site_b.value}", "status": "{data:site_b.status}", "weight": 1, "priority": 4 },
        { "type": "metric", "label": "Monitors", "value": "{data:monitors.summary}", "status": "{data:monitors.status}", "weight": 1 }
      ] },
      { "type": "tile", "children": [
        { "type": "text", "role": "caption", "text": "Unhealthy monitors" },
        { "type": "row", "children": [
          { "type": "text", "text": "{data:unhealthy.text}", "status": "{data:unhealthy.status}", "weight": 1 },
          { "type": "text", "text": "{data:monitors.summary}", "align": "end" }
        ] }
      ] }
    ]
  }
}
```
Its data file, `.configlauncher/widgets-data/w-status.json`:
```json
{
  "updatedAt": "2026-11-27T19:41:00-07:00",
  "blog": { "title": "Why the launcher reads a file", "excerpt": "A short story about config, agents and phones that stay…", "url": "https://status.example.com/launcher-file" },
  "site_a": { "value": "up", "status": "ok" },
  "site_b": { "value": "up", "status": "ok" },
  "monitors": { "summary": "All up", "status": "ok" },
  "unhealthy": { "text": "All healthy", "status": "ok" }
}
```

### Example 2: an agent-usage card with a sticker (no link, no prompt)
Pictures `sticker-idle.webp` (the `default`) and `sticker-brain_full.webp` go in `.configlauncher/widgets-data/w-usage/`. The sticker is `sticker-` plus `state` plus `.webp`, so changing `state` in the data file swaps it. With no link and no `source`, `header: false` is honoured.
```json
{
  "id": "w-usage", "type": "card", "requires": 6,
  "page": "usage", "x": 0, "y": 0, "w": 4, "h": 3,
  "title": "Agent usage", "author": "agent",
  "header": false,
  "surface": { "color": "#0F6E6E" },
  "layers": [
    { "kind": "picture",
      "src": "sticker-{data:state}.webp",
      "default": "sticker-idle.webp",
      "fit": "fixed",
      "width": 0.4,
      "align": "bottom",
      "offset": { "x": 0, "y": 0.15 },
      "overflow": true,
      "opacity": 0.8,
      "scrim": "none" },
    { "kind": "content" }
  ],
  "summary": "Agent usage, {data:state}. Context {data:ctx|round} percent",
  "capabilities": [ { "kind": "data.file" }, { "kind": "ui.reload" } ],
  "data": { "staleAfter": "PT15M" },
  "layouts": {
    "4x3": [
      { "type": "text", "role": "caption", "font": "mono", "align": "end", "text": "up {data:started_at|since}" },
      { "type": "progress", "label": "ctx", "value": "{data:ctx}", "max": 100, "style": "ticks", "by": "position",
        "thresholds": [ { "from": 0, "tone": "accent" }, { "from": 75, "tone": "warn" } ] },
      { "type": "progress", "label": "5h", "value": "{data:five_hour}", "max": 100, "style": "ticks", "by": "position",
        "thresholds": [ { "from": 0, "tone": "accent" }, { "from": 75, "tone": "warn" } ] },
      { "type": "progress", "label": "7d", "value": "{data:seven_day}", "max": 100, "style": "ticks", "by": "position",
        "thresholds": [ { "from": 0, "tone": "accent" }, { "from": 75, "tone": "warn" } ] },
      { "type": "text", "role": "caption", "font": "mono", "align": "end", "text": "status: {data:state|default:unknown}" }
    ]
  }
}
```
Its data file, `.configlauncher/widgets-data/w-usage.json`:
```json
{ "updatedAt": "2026-11-27T21:06:00-07:00", "ctx": 79, "five_hour": 31, "seven_day": 8, "started_at": "2026-11-27T20:53:00-07:00", "state": "idle" }
```

### Recipes that need no data file
The phone supplies `{time}`, `{date}`, `{battery}`, `{batteryFraction}`, `{batteryState}` (`charging`, `full`, `low`, `not charging` when plugged in but not taking charge, or empty when unplugged) and `{nextAlarm}`. Parts that resolve empty aren't drawn, and `{token|default:text}` fills an empty phone value. A summary is one sentence for TalkBack and doesn't repeat the title.

`{relative}` (`5 minutes ago`) and `{relative:path}` read only the card's data file: the root `updatedAt`, or that path. A card with no data file, such as a fetch-only card, shows `—` for it. The card header's `as of` line still shows the fetch time (or `data.asOf`), and a caption can say `updated {fetch:status.last_updated|since} ago`.
```json
{
  "id": "w-battery", "type": "card", "requires": 6, "page": "battery", "x": 0, "y": 0, "w": 2, "h": 2,
  "title": "Battery",
  "summary": "{battery} percent, {batteryState}",
  "layouts": {
    "2x2": [ { "type": "column", "children": [
      { "type": "text", "role": "display", "text": "{battery}%" },
      { "type": "progress", "value": "{batteryFraction}", "max": 1 },
      { "type": "text", "role": "caption", "text": "{batteryState}" }
    ] } ]
  }
}
```
```json
{
  "id": "w-search", "type": "card", "requires": 6, "page": "search", "x": 0, "y": 0, "w": 4, "h": 1,
  "title": "Search", "header": false, "summary": "Search apps",
  "capabilities": [ { "kind": "ui.openDrawer" } ],
  "layouts": {
    "4x1": [ { "type": "tile", "tap": { "kind": "ui.openDrawer" }, "children": [ { "type": "text", "role": "body", "text": "Search apps" } ] } ]
  }
}
```

### Example 3: Home Assistant, fetched by the phone (`net.fetch`, `requires` 7)
Feature level 7 lets the **phone** fetch JSON for a card, so you don't write a data file for it. Use a page id that exists in the file (this example uses `ha`; add that page, or use another). The answer must be a JSON object, the phone fetches at most 60 times an hour per origin (use `every` of `PT5M` or longer for several sources on one host), and https works with a certificate Android trusts, or with a self-signed one once the user has trusted it on the phone: until then the card waits, pinned by its whole-leaf SHA-256 for that `https://host:port` on the device only, and until the user taps `Trust certificate` the card's `Permissions` page shows `Waiting for your OK to trust its certificate` for that origin. The `Trust this certificate?` sheet appears only right after `Allow` or from `Trust certificate…` on the card's `Permissions` page, never from a background refresh, so point the user to `Permissions` instead of waiting for a prompt. If a trusted certificate later changes, fetching pauses again and the user trusts the new one with `Review certificate…` on `Permissions`. The rules (`origins`, `secrets`, `data.sources`, `auth`, `headers`, limits, transport) are in the folder's `AGENTS.md`, section "Live data". A Home Assistant card is a plain JSON URL with the token as a bearer secret. The file holds only the secret's **name**, never its value.
```json
{
  "id": "w-ha", "type": "card", "requires": 7, "page": "ha", "x": 0, "y": 0, "w": 4, "h": 2,
  "title": "Example Co", "author": "agent",
  "capabilities": [ { "kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"] }, { "kind": "ui.reload" } ],
  "data": { "staleAfter": "PT15M", "asOf": "last_updated", "sources": [
    { "name": "status", "url": "https://ha.example.com/api/states/sensor.example_status", "every": "PT5M", "auth": [ { "secret": "ha", "as": "bearer" } ] }
  ] },
  "layouts": { "4x2": [ { "type": "metric", "label": "Status", "value": "{fetch:status.state}" }, { "type": "text", "role": "caption", "text": "updated {fetch:status.last_updated|since} ago" } ] }
}
```
- **Use a separate non-admin Home Assistant user** for the phone's token, because a token can do anything its user can: in Home Assistant, Settings, People, add a non-admin user for the phone; sign in as that user, open the profile, create a long-lived access token, and use it as `ha`. Don't use an administrator account. A non-admin user is not necessarily read-only; its token may still be able to call services, so create it only for this phone, name it for the phone, and delete it in HA if the phone is lost.
- **The user approves and enters the token on the phone.** On first load the card shows an `Allow` tile for `net.fetch https://ha.example.com` and the secret `ha`; the user approves it and types the token once (it stays on the phone, bound to that origin). Until then, or after a 401 or 403, the card shows `Needs a secret` or `Secret rejected` and keeps its last good values as stale. Read `.configlauncher/status.json` (`consent` and `warnings`) to see which, and tell the user; never ask for the token in chat.
- **Optional, `secrets.import.json`** at the folder root, to save typing on a phone keyboard: `{"secrets": [{"name": "ha", "origin": "https://ha.example.com", "value": "..."}]}`. Write it just before you ask the user to open the launcher, add it to `.gitignore`, and don't commit or leave it synced: the phone lists the names and origins, imports on the user's choice and deletes the file. It is read only on load, reload or home resume. Rotate the token if the file was ever synced.
- Several sources work too (up to 6, each its own `{fetch:<name>.<path>}`); a public JSON endpoint needs `net.fetch` and `sources` but no `auth` and no `secrets`. An app at level 6 or lower shows the `Update` tile for this card and keeps its cells.

## Never
Private-space apps, user IDs or serials, work-profile items unless `apps.json` lists them, writes inside `.configlauncher/` other than `widgets-data/`, comments, unknown non-`x-` keys, `widget`/`text` items, files over 2 MiB.

## Limits
20 pages, 144 items per page, 2000 items, 32 elements total (counting `widgetStack` members), 8 members per `widgetStack`, grid 2–12, labels 60 chars, IDs 64, other strings 256, 16 tags.
