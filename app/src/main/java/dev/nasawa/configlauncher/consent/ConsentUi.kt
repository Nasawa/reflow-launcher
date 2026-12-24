package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #142 (S3-C): what the grid and the prompt sheet show for a card that isn't live (ux.md §17.3, §17.5). Pure Kotlin;
 * the copy itself is in strings.xml (§17.13), chosen by [Reason] and [Line.Kind].
 */
object ConsentUi {
    enum class Reason { NeedsOk, NeedsOkAgain, Off, Update }

    /** A consent tile in a card's cells. [title] is null when the card has none. [status] is null for [Reason.Update]. */
    data class Tile(val id: String?, val placement: Elements.Placement, val title: String?, val reason: Reason, val status: Consent.Status?)

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * Tiles for [pageId]: every shown card that is waiting or turned off, and every grid-placed element this launcher
     * skips (newer `requires`, unknown type or capability kind: cells kept, `Update Reflow Launcher to show this`).
     * Allowed cards get no tile; they're drawn by the card renderer (#140).
     */
    fun tiles(c: LauncherConfig, report: List<Consent.Status>, pageId: String, featureLevel: Int = Elements.FEATURE_LEVEL): List<Tile> {
        val byId = report.associateBy { it.id }
        return c.elements.orEmpty().mapNotNull { e ->
            val p = Elements.placement(e)?.takeIf { it.page == pageId } ?: return@mapNotNull null
            val title = e.str("title")?.takeIf { it.isNotBlank() }
            if (Elements.skip(e, featureLevel) != null) return@mapNotNull Tile(e.str("id"), p, title, Reason.Update, null)
            if (Elements.typeOf(e, featureLevel) != Card) return@mapNotNull null
            val st = byId[e.str("id")] ?: return@mapNotNull null
            val r = when (st.state) {
                Consent.State.NeedsApproval -> Reason.NeedsOk
                Consent.State.NeedsApprovalAgain -> Reason.NeedsOkAgain
                Consent.State.Off -> Reason.Off
                Consent.State.Allowed -> return@mapNotNull null
            }
            Tile(st.id, p, title, r, st)
        }
    }

    /** A live (allowed) card's cells: a long-press / TalkBack target until the #140 renderer draws its content there. */
    data class Live(val id: String, val placement: Elements.Placement, val title: String?)

    fun live(c: LauncherConfig, report: List<Consent.Status>, pageId: String, featureLevel: Int = Elements.FEATURE_LEVEL): List<Live> {
        val allowed = report.filter { it.state == Consent.State.Allowed }.map { it.id }.toSet()
        return c.elements.orEmpty().mapNotNull { e ->
            val id = e.str("id")?.takeIf { it in allowed && Elements.typeOf(e, featureLevel) == Card && Elements.skip(e, featureLevel) == null } ?: return@mapNotNull null
            val p = Elements.placement(e)?.takeIf { it.page == pageId } ?: return@mapNotNull null
            Live(id, p, e.str("title")?.takeIf { it.isNotBlank() })
        }
    }

    /**
     * Long-press sheet for a widget (§17.3, §16.7.3): `Review` on a consent tile, `Permissions` on a live card, then
     * `Edit layout` and (#303) `Remove from home`.
     */
    enum class SheetAction { REVIEW, PERMISSIONS, RELOAD, RESIZE, EDIT_LAYOUT, MOVE_TO, REMOVE }

    /**
     * #362 RW-2: a live card that declares `ui.reload` also offers `Reload`, right after `Permissions`.
     * #460 (§16.4, §16.7.3): [resize] puts `Resize` right after the first action (`Permissions` or `Review`). [move] is the
     * keyboard / TalkBack case only: `Move to…` just before `Remove from home` (a touch sheet keeps Move in `Edit layout`).
     */
    fun sheetActions(live: Boolean, reload: Boolean = false, resize: Boolean = false, move: Boolean = false): List<SheetAction> =
        listOf(if (live) SheetAction.PERMISSIONS else SheetAction.REVIEW) + listOfNotNull(SheetAction.RESIZE.takeIf { resize }) +
            listOfNotNull(SheetAction.RELOAD.takeIf { live && reload }) +
            listOfNotNull(SheetAction.EDIT_LAYOUT, SheetAction.MOVE_TO.takeIf { move }, SheetAction.REMOVE)

    /** Widgets the badge counts (§17.4): waiting for OK, not turned off. */
    fun count(report: List<Consent.Status>): Int =
        report.count { it.state == Consent.State.NeedsApproval || it.state == Consent.State.NeedsApprovalAgain }

    /** One capability line in the prompt (§17.1 shapes). [arg] is the file, app package or `source` as shown. */
    data class Line(val kind: Kind, val arg: String? = null, val isNew: Boolean = false, val http: Boolean = false,
                    /** RW-10: a [Kind.Secret] line's canonical origin ([arg] is its name). A [Kind.Net] group keeps its origins in [arg], space-separated. */
                    val origin: String? = null) {
        enum class Kind { ShowFile, Reload, OpenApp, OpenSource, OpenAsk, Net, Secret }
        /** The canonical origins of a [Kind.Net] line or group. */
        val origins: List<String> get() = if (kind == Kind.Net) arg.orEmpty().split(' ').filter { it.isNotEmpty() } else emptyList()
    }

    /** The prompt for one card: broadened or first-time, and its lines in tier order (Show, then Open). */
    data class Prompt(val id: String, val title: String?, val author: String?, val broadened: Boolean, val seen: Long?, val lines: List<Line>) {
        val newLines get() = group(lines.filter { it.isNew })
        val already get() = group(lines.filterNot { it.isNew })
    }

    private fun tier(k: Line.Kind) = k.ordinal

    /** RW-10: one `Connect to a, b and c` line for all of a list's `net.fetch` origins, in the place of the first one. Other lines are untouched. */
    fun group(lines: List<Line>): List<Line> {
        val nets = lines.filter { it.kind == Line.Kind.Net }
        if (nets.size < 2) return lines
        val merged = Line(Line.Kind.Net, nets.joinToString(" ") { it.arg.orEmpty() }, nets.all { it.isNew }, nets.any { it.http })
        var placed = false
        return lines.mapNotNull { if (it.kind != Line.Kind.Net) it else if (!placed) { placed = true; merged } else null }
    }

    /** An origin as `cap_net` writes it: https without `https://` and `:443`, http in full (`:80` dropped). */
    fun netHost(origin: String): String =
        if (origin.startsWith("https://")) origin.removePrefix("https://").removeSuffix(":443") else origin.removeSuffix(":80")

    /**
     * RW-10 (Archimedes, #409): `cap_private_note` shows at prompt time for an `http://` origin whose host is **a literal** private, loopback, link-local, unique-local or CGNAT
     * address (the fetcher's [Addresses] classifier, mapped and NAT64 forms included), or `localhost`. No suffix guessing: `.lan`, `.local` and `.home.arpa` names get only the http note.
     * Never for https. The always-refused metadata addresses are not on a local network (the fetcher never contacts them) and get no note.
     */
    fun privateNote(origin: String): Boolean {
        if (!origin.startsWith("http://")) return false
        if (loopbackOrigin(origin)) return false
        val host = httpHost(origin)
        val a = dev.nasawa.configlauncher.fetch.Addresses.literal(host) ?: return false
        return dev.nasawa.configlauncher.fetch.Addresses.classify(a) == dev.nasawa.configlauncher.fetch.Addresses.Kind.Lan
    }

    /**
     * #535 item 2: an `http://` origin that is this phone itself: `localhost`, or a literal loopback address (`127/8`, `::1`,
     * and their IPv4-mapped or NAT64 forms). Nothing on it crosses a network, so the prompt uses on-device copy instead of
     * the "others on your network" and "local network" notes. A name other than `localhost` is never judged before connect.
     */
    fun loopbackOrigin(origin: String): Boolean {
        if (!origin.startsWith("http://")) return false
        val host = httpHost(origin)
        if (host.equals("localhost", ignoreCase = true)) return true
        val a = dev.nasawa.configlauncher.fetch.Addresses.literal(host) ?: return false
        return dev.nasawa.configlauncher.fetch.Addresses.isLoopback(a)
    }

    private fun httpHost(origin: String): String {
        val authority = origin.removePrefix("http://")
        return if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBeforeLast(':')
    }

    /** The `secret` lines of a prompt, one entry block each on the Allow sheet. */
    fun secretLines(lines: List<Line>): List<Line> = lines.filter { it.kind == Line.Kind.Secret }

    /**
     * The prompt as the user opened it, with the fingerprint it was built from. `Allow` approves exactly [lines]
     * (ConsentStore.allow refuses if the card changed), never whatever the file says when the button is tapped.
     */
    data class Opened(val prompt: Prompt, val lines: List<String>)

    fun open(c: LauncherConfig, report: List<Consent.Status>, entry: (String) -> Consent.Entry?, id: String, featureLevel: Int = Elements.FEATURE_LEVEL): Opened? {
        val st = report.firstOrNull { it.id == id }?.takeIf { it.state != Consent.State.Allowed } ?: return null
        val card = cardEntry(c, id, featureLevel)?.element ?: return null
        return Opened(prompt(card, st, entry(id)), st.lines)
    }

    /** The open sheet still shows this card as it is: same fingerprint and still not live. Otherwise it closes. */
    fun current(o: Opened, report: List<Consent.Status>): Boolean =
        report.firstOrNull { it.id == o.prompt.id }?.let { it.lines == o.lines && it.state != Consent.State.Allowed } == true

    fun prompt(card: JsonObject, st: Consent.Status, entry: Consent.Entry?): Prompt {
        val ceiling = entry?.ceiling.orEmpty()
        // Broadened whenever something is missing from a remembered approval: NeedsApprovalAgain, or a turned-off card
        // whose file has since asked for more. After Forget the ceiling is empty, so it's first-time again.
        val broadened = st.missing.isNotEmpty() && ceiling.isNotEmpty()
        return Prompt(st.id, card.str("title")?.takeIf { it.isNotBlank() }, card.str("author")?.takeIf { it.isNotBlank() },
            broadened, entry?.seen, shown(card, st) { broadened && it !in ceiling })
    }

    /** A host as the copy writes it (§17.1): bare for https, in full for http. */
    fun host(origin: String): String = if (origin.startsWith("http://")) origin else origin.removePrefix("https://")

    /** One ceiling line as a prompt/detail/history line; null for a kind stage 3 doesn't have. */
    fun line(id: String, l: String, isNew: Boolean = false): Line? = when {
        l == "data.file" -> Line(Line.Kind.ShowFile, "widgets-data/$id.json", isNew)
        l == "ui.reload" -> Line(Line.Kind.Reload, null, isNew)
        l.startsWith("ui.openApp ") -> Line(Line.Kind.OpenApp, l.removePrefix("ui.openApp "), isNew)
        l.startsWith("ui.openUrl ") -> l.removePrefix("ui.openUrl ").let { o -> Line(Line.Kind.OpenSource, host(o), isNew, o.startsWith("http://")) }
        l.startsWith(Consent.NET) -> l.removePrefix(Consent.NET).let { o -> Line(Line.Kind.Net, o, isNew, o.startsWith("http://")) }
        Consent.secretOf(l) != null -> Consent.secretOf(l)!!.let { (n, o) -> Line(Line.Kind.Secret, n, isNew, o.startsWith("http://"), o) }
        else -> null  // an unknown kind skips the card before it gets here
    }

    /** Everything the card can do, in tier order, plus the bare `ui.openUrl` line that has no ceiling entry (A3). */
    private fun shown(card: JsonObject, st: Consent.Status, isNew: (String) -> Boolean = { false }): List<Line> {
        val lines = st.lines.mapNotNull { line(st.id, it, isNew(it)) }.toMutableList()
        val caps = (card["capabilities"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("kind") }
        if ("ui.openUrl" in caps && card.str("source") == null) lines += Line(Line.Kind.OpenAsk)
        return lines.sortedBy { tier(it.kind) }
    }

    // ---- #142 S3-C.2: review list and widget detail (ux.md §17.4, §17.6) ----

    /** Tier nouns for `New: …` (`review_noun_*`); `internet` comes with `net.fetch` (S5). */
    enum class Noun { Data, Apps, Links, Internet }
    /** Allowed-row capability chips (`chip_*`); `Internet` comes with `net.fetch` (S5). */
    enum class Chip { Show, Open, Internet }

    private fun noun(l: Line.Kind) = when (l) {
        Line.Kind.ShowFile, Line.Kind.Reload -> Noun.Data; Line.Kind.OpenApp -> Noun.Apps; Line.Kind.Net, Line.Kind.Secret -> Noun.Internet; else -> Noun.Links
    }
    /** A new `net.fetch` or `secret` line counts as Internet, with no noun or chip of its own for secrets. */
    private fun chip(l: Line.Kind) = when (l) { Line.Kind.ShowFile, Line.Kind.Reload -> Chip.Show; Line.Kind.Net, Line.Kind.Secret -> Chip.Internet; else -> Chip.Open }

    /** Where a card sits: 1-based page number and its span, for `Page 2 · 4 × 3`. */
    data class Where(val page: Int, val w: Int, val h: Int)

    data class Row(val id: String, val title: String, val where: Where?, val state: Consent.State, val author: String?,
                   val changed: Long?, val news: List<Noun>, val chips: List<Chip>,
                   /** Hosts this card talks to, as [host] shows them (list-page TalkBack, #423). */
                   val hosts: List<String> = emptyList(),
                   /** Each declared or stored secret: name, origin, and its state on this phone. */
                   val secretStates: List<Triple<String, String, SecretStates.State>> = emptyList())

    data class Review(val needs: List<Row>, val allowed: List<Row>, val off: List<Row>) {
        val empty get() = needs.isEmpty() && allowed.isEmpty() && off.isEmpty()
    }

    private fun cardEntry(c: LauncherConfig, id: String, featureLevel: Int = Elements.FEATURE_LEVEL): Elements.Entry? =
        Elements.walk(c, featureLevel).firstOrNull { it.id == id && it.shown && Elements.typeOf(it.element, featureLevel) == Card }

    private fun card(c: LauncherConfig, id: String, featureLevel: Int = Elements.FEATURE_LEVEL) = cardEntry(c, id, featureLevel)?.element

    private fun where(c: LauncherConfig, card: JsonObject): Where? {
        val p = Elements.placement(card)
            ?: Elements.walk(c).firstOrNull { it.element === card }?.placement
            ?: return null
        val i = c.pages.indexOfFirst { it.id == p.page }
        return if (i < 0) null else Where(i + 1, p.w, p.h)
    }

    /** The `Widget permissions` list: one row per card in the file, in file order, by section (no `Allow all`, Q-D2). */
    fun review(c: LauncherConfig, report: List<Consent.Status>, entries: Map<String, Consent.Entry>, featureLevel: Int = Elements.FEATURE_LEVEL,
               secretState: (name: String, origin: String) -> SecretStates.State = { _, _ -> SecretStates.State.Saved }): Review {
        val rows = report.mapNotNull { st ->
            val card = card(c, st.id, featureLevel) ?: return@mapNotNull null
            val e = entries[st.id]
            val lines = shown(card, st)
            val hosts = (group(lines).filter { it.kind == Line.Kind.Net }.flatMap { it.origins } +
                lines.filter { it.kind == Line.Kind.Secret }.mapNotNull { it.origin }).distinct().map(::netHost)
            val secretStates = (st.lines + e?.ceiling.orEmpty()).mapNotNull(Consent::secretOf).distinct()
                .map { (n, o) -> Triple(n, o, secretState(n, o)) }
            Row(st.id, st.title, where(c, card), st.state, card.str("author")?.takeIf { it.isNotBlank() }, e?.changed ?: e?.seen,
                st.missing.mapNotNull { line(st.id, it)?.kind?.let(::noun) }.distinct().sorted(),
                lines.map { chip(it.kind) }.distinct().sorted(), hosts, secretStates)
        }
        return Review(rows.filter { it.state == Consent.State.NeedsApproval || it.state == Consent.State.NeedsApprovalAgain },
            rows.filter { it.state == Consent.State.Allowed }, rows.filter { it.state == Consent.State.Off })
    }

    data class Detail(val id: String, val title: String, val author: String?, val where: Where?, val changed: Long?,
                      val state: Consent.State,
                      /** `This widget can:` with whether each line is within the approval (`Allowed`). */
                      val lines: List<Pair<Line, Boolean>>,
                      /** `Approved on this phone:` the full ceiling, flagged `not used now` when the card no longer declares it. */
                      val approved: List<Pair<Line, Boolean>>,
                      /** `Always allowed sites`: canonical origins (shown with [host]). */
                      val always: List<String>,
                      val history: List<Consent.Event>,
                      /** Nothing missing, so `Allow` turns it back on without a prompt. */
                      val allowNeedsNoPrompt: Boolean,
                      /** RW-10: what each `secret` line (declared or only approved) is on this phone, keyed by `(name, origin)`. Empty below level 7. */
                      val secrets: Map<Pair<String, String>, SecretStates.State> = emptyMap(),
                      /** #371 M4: waiting certificate states keyed by canonical `https://` origin. */
                      val certWaits: Map<String, dev.nasawa.configlauncher.fetch.CertWaits.Why> = emptyMap(),
                      /** #371 M4: pinned SHA-256 leaf fingerprints keyed by canonical `https://` origin. */
                      val certPins: Map<String, String> = emptyMap()) {
        /** `Forget approval` shows whenever this phone holds an approval for the widget. */
        val canForget get() = approved.isNotEmpty() || always.isNotEmpty()
    }

    fun detail(c: LauncherConfig, st: Consent.Status, e: Consent.Entry?,
               secretState: (name: String, origin: String) -> SecretStates.State = { _, _ -> SecretStates.State.Saved },
               featureLevel: Int = Elements.FEATURE_LEVEL,
               certWait: (origin: String) -> dev.nasawa.configlauncher.fetch.CertWaits.Why? = { null },
               certPin: (origin: String) -> String? = { null }): Detail? {
        val card = card(c, st.id, featureLevel) ?: return null
        val ceiling = e?.ceiling.orEmpty()
        val allowedNow = st.state == Consent.State.Allowed
        val single = shown(card, st).map { l -> l to (allowedNow || l.kind == Line.Kind.OpenAsk || !Consent.needsOk(raw(l)) || raw(l) in ceiling) }
        // RW-10: the `net.fetch` origins are one `Connect to …` line; it is allowed when every origin in it is.
        val nets = single.filter { it.first.kind == Line.Kind.Net }
        val lines = if (nets.size < 2) single else {
            val merged = group(nets.map { it.first }).single { it.kind == Line.Kind.Net } to nets.all { it.second }
            var placed = false
            single.mapNotNull { if (it.first.kind != Line.Kind.Net) it else if (!placed) { placed = true; merged } else null }
        }
        val approved = ceiling.sorted().mapNotNull { r -> line(st.id, r)?.let { it to (r !in st.lines) } }.sortedBy { tier(it.first.kind) }
        val secrets = (st.lines + ceiling).mapNotNull(Consent::secretOf).distinct().associateWith { (n, o) -> secretState(n, o) }
        // Recheck 21 slice 6: pins are per origin and outlive `Forget approval` (which clears the ceiling), so the pinned
        // block is also looked up for the `https://` origins the card still declares.
        val httpsOrigins = (ceiling.asSequence() + st.lines.asSequence()).filter { it.startsWith(Consent.NET) }.map { it.removePrefix(Consent.NET) }.filter { it.startsWith("https://") }.distinct().toList()
        val certWaits = httpsOrigins.mapNotNull { o -> certWait(o)?.let { o to it } }.toMap()
        val certPins = httpsOrigins.mapNotNull { o -> certPin(o)?.let { o to it } }.toMap()
        return Detail(st.id, st.title, card.str("author")?.takeIf { it.isNotBlank() }, where(c, card), e?.changed ?: e?.seen, st.state,
            lines, approved, e?.alwaysAllow.orEmpty().sorted(), e?.history.orEmpty().reversed(), st.missing.isEmpty(), secrets, certWaits, certPins)
    }

    /** The ceiling line a shown line came from (for the open-source line, its canonical origin). */
    private fun raw(l: Line): String = when (l.kind) {
        Line.Kind.ShowFile -> "data.file"
        Line.Kind.Reload -> "ui.reload"
        Line.Kind.OpenApp -> "ui.openApp ${l.arg}"
        Line.Kind.OpenSource -> "ui.openUrl ${Consent.canonicalSource(l.arg!!)}"
        Line.Kind.OpenAsk -> "ui.openUrl"
        Line.Kind.Net -> Consent.netLine(l.arg!!)
        Line.Kind.Secret -> Consent.secretLine(l.arg!!, l.origin!!)
    }

    /**
     * B9 (§17.4): shown when the count went up past what the user last dismissed (`×` or `Review`), and never above a
     * B1–B8 banner. [dismissedAt] follows the count down, so the next rise shows it again.
     */
    object B9 {
        fun visible(count: Int, dismissedAt: Int, otherBanner: Boolean) = !otherBanner && count > 0 && count > dismissedAt
        /**
         * The dismissed-at count follows the count down, so the next rise shows B9 again. Only a count read from the
         * file ([fromFile]) lowers it: the default or last-good layout at a cold start mustn't reset a dismissal.
         */
        fun follow(count: Int, dismissedAt: Int, fromFile: Boolean = true) = if (fromFile) minOf(count, dismissedAt) else dismissedAt
    }
}
