# Agent instructions: Reflow Launcher layout

This folder holds `launcher.json`, the home screen of an Android phone running **Reflow Launcher**. The phone reads this file and writes it back when the user rearranges icons. You can edit it; the phone picks up valid changes within seconds of syncing.

Schema `$id`: https://reflowlauncher.com/schema/launcher-config.v1.schema.json (a local copy may exist at `.configlauncher/launcher-config.v1.schema.json`; the old GitHub `$schema` URL is still accepted). Full guide: https://github.com/Nasawa/reflow-launcher#editing-launcherjson-for-agents-and-humans

## Before you edit
1. If this folder is a git repo: `git pull --rebase` first. The phone commits its own edits.
2. Read `.configlauncher/apps.json` for installed apps (`package`, `activity`, `label`, `profile`). **Never invent a package name.** If an app isn't listed, don't add it; tell the user.
3. Read `.configlauncher/status.json` to see whether the current file loaded cleanly.

## Editing rules
- JSON only: no comments, no trailing commas. UTF-8, 2-space indent, keys in schema order (see the guide).
- Every page, item and drawer rule has an `id` matching `^[a-z0-9][a-z0-9_-]{0,63}$`, **unique across the whole file**. Keep existing IDs; give new things new IDs. Convention: `a-` apps, `s-` shortcuts, `f-` folders, `r-` drawer rules; page IDs are readable words (`home`, `work`). Any valid ID works.
- Page items need `x`/`y` (0-based, inside `grid`, one item per cell). Write them in row-major order (by `y`, then `x`). Dock and folder items have **no** `x`/`y`; their order is the array order. No folders inside folders.
- Page item types: `app`, `shortcut`, `folder` only (no `widget` or `text`). Cards and Android widgets go in `elements`, below.
- Put notes in keys starting with `x-` (for example `"x-note"`). Any other unknown key makes the file invalid.
- Bump `revision` by 1 when you write.
- Leave out blocks you don't use (for example `drawer`); don't add default values you didn't change.
- **Never write:** private-space apps, user IDs or serial numbers, `profile: "work"` items unless `apps.json` lists work apps, anything inside `.configlauncher/` except `widgets-data/` (below), or apps just to "list" them (unplaced apps already show in the drawer).

## Android widgets (`appWidget`)
- Widgets go in the root `elements` array, never in page items: `{"id": "w-weather", "type": "appWidget", "requires": 5, "page": "home", "x": 0, "y": 1, "w": 4, "h": 2, "content": {"provider": {"package": "com.example.weather", "class": "com.example.weather.WeatherWidget"}}}`.
- `requires` is 5. The cells (`x`, `y`, `w`, `h`) must be inside the grid and must not overlap items or other elements. Optional: `"enabled": false`, `content.label` (up to 40 characters, shown until the widget is set up), `content.profile` (`"work"` only if `apps.json` lists work apps; work widgets show a placeholder for now). No `style`.
- Never invent a provider: use one the user names or one from `widgets[]` in `.configlauncher/apps.json`. Each entry has `package`, `class`, `label`, `profile`, `size` (the default `w`/`h`, in cells of this phone's current grid), `minSize`, `maxSize` (or null), `resize` (`none`, `h`, `v`, `both`) and `configure` (`none`, `optional`, `required`). Use `size` for `w`/`h` unless the user asks otherwise. The phone binds a new widget by itself when Android allows it and the widget has no setup screen; otherwise it shows `Tap to set up` on the phone. Older app versions skip it with a warning and keep its cells free.
- `.configlauncher/status.json` has `appWidgets`: element ID → `bound`, `needsSetup`, `needsConfig` (setup screen not finished), `notInstalled`, `unsupported` (work widgets, for now) or `failed`. Only the user can fix `needsSetup` and `needsConfig`, on the phone; don't change the file for them.
- Size warnings compare `w`/`h` with the provider's limits in the phone's current cell size, so they can appear in landscape and disappear in portrait. Don't change a widget's size for a warning that only shows after a rotation.

## Dashboard cards (`card`, `requires` 6)
A card is a read-only readout on the home screen: text, numbers, bars and an optional picture, drawn from a data file that **you** write. It runs nothing. Add it to the root `elements` array (create the array if the file doesn't have one), never to page items.
- Shape: `id`, `type: "card"`, `requires: 6` (use 6; don't guess another number. An older app shows an `Update` tile and keeps the cells), `page`, `x`, `y`, `w`, `h` (inside the grid, no overlap), `title` (≤ 40), `author: "agent"`, `capabilities`, `layouts`. Optional: `summary` (≤ 120, one sentence for TalkBack), `header` (`false` hides the title row), `surface` (`"auto"`, `"none"` or `{"color": "#RRGGBB", "opacity": 50-100}`), `layers`, `minSpan`, `data.staleAfter` (ISO-8601 duration, default `PT30M`), `x-` notes.
- `layouts`: up to 3, keyed `"WxH"` in cells with a lowercase `x`; the phone uses the largest that fits. Nodes: `column`, `row`, `tile` (all with `children`), `text` (`role` caption, body, title or display; `maxLines` 1-6; `align`; `font` default or mono; `status`), `metric` (`label`, `value`, `unit`, `status`), `progress` (`value`, `max`, `style: "ticks"`, `thresholds`, `by`), `list`, `icon`, `button`. Any node can have `weight`, `priority` (0-9) and `tap`. At most 12 children per container, 48 nodes, depth 4, 200 characters per text. `status` is `ok`, `warn`, `error`, `accent` or `muted`.
- Values: `{data:path}` reads your data file (dot keys and `[0]`). Formatters, at most 2 per token: `|round:1`, `|duration`, `|since`, `|time`, `|default:text`. `{relative}` is `5 minutes ago`. A missing path draws `—`; an empty string draws nothing, so a row with nothing left disappears. The phone also gives `{time}`, `{date}`, `{battery}`, `{batteryFraction}`, `{batteryState}` and `{nextAlarm}` with no capability, no prompt and no file.
- Capabilities: `data.file` (reads `.configlauncher/widgets-data/<card id>.json`), `ui.reload` (a tap re-reads it), `ui.openDrawer` (a tap opens the app drawer) and `ui.openApp` (`packages`, an app the user has) go live with no prompt. `ui.openUrl` needs the card's `source` (a host such as `"https://status.example.com"`) for a silent link to that site, and then the user approves it once on the phone; without `source` every tap asks. Approvals never go in this folder, so read `consent` in `status.json`. A tap can only use a kind the card declares.
- **The data file.** Create `.configlauncher/widgets-data/` first (it isn't there yet on a fresh folder). Write the data file before the card in `launcher.json`, or the phone warns that the data file is missing. The file is `.configlauncher/widgets-data/<card id>.json`, UTF-8, an object at the root, at most 256 KiB, with `updatedAt` (ISO-8601 with an offset) at the root. The phone re-reads it within seconds and marks the card stale after `staleAfter`.
- **Write temp-then-rename.** Write `.<card id>.json.tmp` in the same folder, then rename it over `<card id>.json`. Never write the final name in place. The phone ignores names that start with `.` or end in `.tmp` or `.part`, and if the file is half-written or invalid it keeps the last good values and says so in `status.json`. A half-written file is never repaired for you.
- **Pictures** are files you add (the phone doesn't create them), in `.configlauncher/widgets-data/<card id>/`: PNG, JPEG or WebP (still, not animated), at most 1 MiB and 2048 px on the longest side. A name has up to 80 ASCII letters, numbers, dashes, underscores and dots (never two dots in a row), starting with a letter or number. Put them in `layers` (back to front, at most 4, one `content`), and write each file temp-then-rename. `src` can be a name or a template such as `sticker-{data:state}.webp` with a `default` file. A picture right under content gets a default scrim unless you set `scrim: "none"`. Check `warnings` in `status.json` for a file that can't be shown.
- Example, with `.configlauncher/widgets-data/w-uptime.json`:
```json
{
  "id": "w-uptime", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 2, "w": 4, "h": 2,
  "title": "Example Co", "author": "agent",
  "capabilities": [ { "kind": "data.file" }, { "kind": "ui.reload" } ],
  "data": { "staleAfter": "PT30M" },
  "layouts": {
    "4x2": [
      { "type": "row", "children": [
        { "type": "metric", "label": "Site A", "value": "{data:site_a.value}", "status": "{data:site_a.status}", "weight": 1 },
        { "type": "metric", "label": "Site B", "value": "{data:site_b.value}", "status": "{data:site_b.status}", "weight": 1 }
      ] },
      { "type": "text", "role": "caption", "text": "{relative}" }
    ]
  }
}
```
```json
{ "updatedAt": "2026-11-27T19:41:00-07:00", "site_a": { "value": "up", "status": "ok" }, "site_b": { "value": "up", "status": "ok" } }
```
- More examples (a status card with a link, an agent-usage card with a sticker, the battery, next-alarm and search recipes) are in `skills/reflow-launcher/SKILL.md`.

## Live data: the phone fetches (`net.fetch`, `data.sources`, `requires` 7)
From feature level 7 a card can have the **phone** fetch JSON for it, instead of you writing a data file. The card still runs nothing: the phone does one GET per source, only to origins the user approved on the phone, and only while the home screen is showing. An older app (level 6 or lower) shows the `Update` tile and keeps the cells.
- A card that uses `net.fetch` or `data.sources` has `"requires": 7` (6 or less is an error). Add `{"kind": "net.fetch", "origins": [...], "secrets": [...]}` to `capabilities` (keep `data.file` too if you also write a data file). `origins` has 1-8 entries, each `https://host[:port]` or `http://host[:port]`, **with no path, no userinfo and no trailing slash**; `secrets` (up to 8) lists the secret names the card's sources use, and may be left out when none do.
- `data.sources` has 1-6 entries: `name` (`^[a-z][a-z0-9]{0,15}$`), `url` (a literal URL under one of the card's `origins`: no `{data:...}`, no `{fetch:...}`, no secret in it; a query string is fine), `every` (an ISO-8601 duration; the phone fetches at most once a minute, so anything shorter is raised to `PT1M`, with a warning), optional `auth` and `headers`. Use the answer in layouts as `{fetch:<name>.<path>}`, the same path syntax and formatters as `{data:...}`. `data.asOf` names a timestamp path in the answer for the `as of` line; without it the fetch time is used. `data.staleAfter` applies as before.
- `auth` (up to 4 per source) says where a secret goes at request time: `{"secret": "ha", "as": "bearer"}` sends `Authorization: Bearer <value>`; `{"secret": "k", "as": "header", "name": "X-Api-Key"}` sends that header; `{"secret": "k", "as": "query", "name": "appid"}` adds that query parameter. A secret name is `^[a-z][a-z0-9-]{0,31}$` and must be in the capability's `secrets`. `name` is required for `header` and `query` and not allowed for `bearer`. `headers` is an optional object of up to 8 plain, literal, non-secret headers (such as `"Accept": "application/json"`); never put a secret, a `{...}` template or a control character in one.
- **Secrets never go in `launcher.json`, a data file or any synced file.** There is no `${secret:...}` placeholder: the file holds only the secret's *name*. The user types the value on the phone, once, on the Allow sheet (or from the card's long-press), and it stays on the phone, bound to one origin. Don't ask the user to paste a token into the chat or the folder. Everything the card needs shows in `.configlauncher/status.json` (`consent`, and a `warnings` line such as a missing or rejected secret): read it, and tell the user what to do on the phone.
- **Approvals are on the phone.** A new or broadened `net.fetch` origin or `secret` name asks the user again. You can't approve for them and you can't see approvals in this folder.
- **Transport.** https works for any public host. Plain `http` works only to an address on the user's own network (the phone checks the address the name resolves to, not just the name), and the phone asks the user to confirm sending a secret over it. GET only, no cookies, answers up to 128 KiB and 10 seconds. A 401 or 403 marks the secret as rejected, the card keeps its last good values (shown as stale), and the user is offered to enter a new value.
- **Home Assistant** is just a source: `url` is `https://ha.example.com/api/states/sensor.example_status` and `auth` is `[{"secret": "ha", "as": "bearer"}]`. Use a **separate non-admin Home Assistant user** for the phone's token (a token can do anything its user can): in Home Assistant, Settings, People, add a non-admin user; sign in as that user, open its profile and create a long-lived access token. Don't use an administrator account, and never write the token into a synced file.
- **`secrets.import.json` (optional, one shot).** To save the user typing a token on a phone keyboard, you may write `secrets.import.json` at the folder root, next to `launcher.json`, just before you ask them to open the launcher: `{"secrets": [{"name": "ha", "origin": "https://ha.example.com", "value": "..."}]}` (up to 16 entries, 4 KiB; `origin` as in `origins`). The phone lists names and origins (never values) and asks the user to import and delete the file, delete it without importing, or wait. It is read only on load, reload or home resume. It is not a vault: the value is on shared storage until the phone deletes the file, so add `secrets.import.json` to `.gitignore`, don't commit or sync it longer than you must, and rotate the token if it was synced. Never leave it in the folder.
- Example (`w-ha`; the phone fetches, no data file):
```json
{
  "id": "w-ha", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 2, "w": 4, "h": 2,
  "title": "Example Co", "author": "agent",
  "capabilities": [ { "kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"] }, { "kind": "ui.reload" } ],
  "data": { "staleAfter": "PT15M", "asOf": "last_updated", "sources": [
    { "name": "status", "url": "https://ha.example.com/api/states/sensor.example_status", "every": "PT5M", "auth": [ { "secret": "ha", "as": "bearer" } ] }
  ] },
  "layouts": { "4x2": [ { "type": "metric", "label": "Status", "value": "{fetch:status.state}" }, { "type": "text", "role": "caption", "text": "{relative}" } ] }
}
```

## Limits
2 MiB file, 20 pages, 144 items per page, 2000 items total, 48 per folder, 7 in the dock, grid 2–12 × 2–12, labels 60 characters, IDs 64, other strings 256, 16 tags per item.

## After you edit
1. Validate: `python3 validate.py launcher.json` (get it from https://raw.githubusercontent.com/Nasawa/reflow-launcher/main/scripts/validate.py; stdlib only, optional `pip install jsonschema`). `--format` rewrites the file exactly as the phone would.
2. Write the whole file in one go. Commit and push (git). Never force-push; on a rejected push, `git pull --rebase`, re-validate, push again. Never commit conflict markers.
3. After the phone syncs, read `.configlauncher/status.json`. If it lists errors, the phone kept its last working layout: fix those errors (paths and messages are given) and write again. `warnings` (for example an element this version skipped) don't block loading; the element stays in the file.
4. If reading `launcher.json` fails to parse, the phone may be mid-write: wait a second and retry. If it still doesn't parse and `.configlauncher/status.json` says `parse_error` with a warning that the phone has a change that isn't saved yet, write the file again.
5. If your change must not be lost, re-read `launcher.json` a few seconds after `status.json` shows `ok` and check that your change is in it. A write that lands at the very moment the phone saves its own change can be replaced without a trace; if your change is missing and there was no conflict, write it again.

The phone never runs anything from this file. If the user edits on the phone at the same time, the phone keeps your version except for the items the user just touched.
