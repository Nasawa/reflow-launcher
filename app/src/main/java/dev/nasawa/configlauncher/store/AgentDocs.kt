package dev.nasawa.configlauncher.store

import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.config.ConfigCodec

/**
 * ARCHITECTURE.md §20.1: put the bundled `AGENTS.md` (templates/config-folder/AGENTS.md) next to launcher.json,
 * so agent tools editing the folder find the rules. Never overwrites a file the user changed, and never brings back
 * one the user deleted, except through the explicit *Add again* action ([force]).
 */
object AgentDocs {
    const val NAME = "AGENTS.md"
    const val ASSET = "config-folder/AGENTS.md"
    private const val MAX_BYTES = 256 * 1024

    /**
     * SHA-256 of every AGENTS.md version ever shipped. A file whose hash is here is untouched by the user and may be
     * updated. When the template changes, ADD its new hash (keep the old ones); AgentDocsTest fails until you do.
     */
    val SHIPPED_SHA256 = setOf(
        "dc97f433e35682619150d2690ec1ed72262433f0b7af5f0eb20730143ef46929",   // #76 / PR #84
        "10f163955998882c875b7d77823527dfe05f38ea57a60efaca2012f2170582ce",   // #79 status.json warnings (PR #112)
        "d910994c95c3f3fb0429036095352b1bceaddfc86ad47100db3a38df810ec86d",   // #242 Reflow Launcher rename
        "038663adff4a95e6c3e047e643d2a19d3d2db2d8e3ed5bdc09a69ce3386513f6",   // repo renamed to Nasawa/reflow-launcher (links)
        "fd82639357baf06fa8ce0aa75e7afec308279f22d3c3a4e0d68b2696d019d15c",   // #298 appWidget section
        "1a9fd9640eafec21eeabfd02106e845f9828b22174d1d84d7f496a66a3ac6e8a",   // #302 widgets[], appWidgets states, landscape warnings
        "22b92923a15e4c238f86b098b86c9b7de79bfea2875f8bccc151b4ceb15b685f",   // #340 follow-up: write again when a parse error stays
        "0f7dd857595abc19628b1eb85626ea490a82ace008a6d9aeecd2ad32da7dfdf2",   // #346 follow-up: re-read to confirm your change survived
        "e23ca47c505c9414169c06a099a25051bb946283d5ef2b9e2dd97ae0052ba956",   // #365 RW-6: dashboard cards, widgets-data, temp-then-rename
        "c6cc66359cdd7c41150ea53a713d3c55d97ade81ee53a3dc454a2129c8e29ceb",   // #365 follow-up: cards only show in debug builds for now
        "a68963ad4c7c4a632cd1a28380ea4e6a9a81bf7a03a3d2a33a69bd3a3fb4eb94",   // #378 RW-13: cards show in release builds; create the root elements array if missing
        "c57c542d65a484e69fcff76e290aa13c1e0575e6c362ad49a50790bfc35b4f63",   // #370 level 7: net.fetch, data.sources, auth, limits, trusted https and the import file are explained (the template no longer says it can't fetch)
        "3b3e2b8dd11c495a3f7f4f8018ae774d918bf49dbb3f6896c40fce14b0c422b1",   // #474 S1: element & widgetStack member limits
        "d3431c9e9d389118af6b718fcedd2a6401c92605ea9fa8b7bfb3f4e5e115a43e",   // #535: `{relative}` reads only the data file; SKILL.md linked by repo URL
        "21ea059cba78cfc3c9bed861c5ac5842db844a75a68e20d5c817b7f41258d405",   // recheck 21 docs sync: self-signed hosts get a Trust certificate prompt
        "4b5070448742a0f5fbb512b418cbc2be69a6a891ddccb3dbc17b73599ffd5456",   // docs follow-up after #556: Transport wording, first-pin timing and changed-certificate case
        "9846c6824212b1409a2f895de5a00e36691f20a5c1e33756eff5bdba85482026",   // recheck 22 docs sync: first-pin origin shows "Waiting for your OK to trust its certificate"
    )

    enum class Outcome { WROTE, UPDATED, UP_TO_DATE, USER_CHANGED, USER_DELETED, OFF, FAILED }

    /** Pure decision. [existing] null = no file; [writtenBefore] = we wrote it into this folder once already. */
    fun decide(bundled: ByteArray, existing: ByteArray?, writtenBefore: Boolean, enabled: Boolean, force: Boolean): Outcome {
        if (force) return if (existing == null) Outcome.WROTE else Outcome.UPDATED.takeIf { !existing.contentEquals(bundled) } ?: Outcome.UP_TO_DATE
        if (!enabled) return Outcome.OFF
        if (existing == null) return if (writtenBefore) Outcome.USER_DELETED else Outcome.WROTE
        if (existing.contentEquals(bundled)) return Outcome.UP_TO_DATE
        return if (ConfigCodec.sha256(existing) in SHIPPED_SHA256) Outcome.UPDATED else Outcome.USER_CHANGED
    }

    /** Apply [decide] to [src]. When [remember] is true for the outcome, the caller records "written before" for the folder. */
    fun sync(src: ConfigSource, bundled: ByteArray, writtenBefore: Boolean, enabled: Boolean, force: Boolean = false): Outcome = try {
        if (!enabled && !force) Outcome.OFF
        else {
            val o = decide(bundled, src.readRoot(NAME, MAX_BYTES), writtenBefore, enabled, force)
            if (o == Outcome.WROTE || o == Outcome.UPDATED) src.writeRoot(NAME, bundled)
            o
        }
    } catch (e: Exception) { Outcome.FAILED }

    /** The folder has (or had) an AGENTS.md from here on: if it disappears later, the user deleted it. */
    fun remember(o: Outcome) = o == Outcome.WROTE || o == Outcome.UPDATED || o == Outcome.UP_TO_DATE || o == Outcome.USER_CHANGED

    // ---- ux.md §7.1 menu action: `Add agent instructions` / `Update agent instructions` ----

    enum class MenuAction { ADD, UPDATE }
    fun menuAction(existing: ByteArray?) = if (existing == null) MenuAction.ADD else MenuAction.UPDATE

    enum class Update {
        ADDED, UPDATED, NEEDS_CONFIRM, FAILED, FAILED_HIDDEN;
        /** User-facing reason when the update didn't happen; null when there's nothing to show. */
        fun message(): Msg? = when (this) {
            FAILED_HIDDEN -> Msg(R.string.agent_docs_replace_hidden)
            FAILED -> Msg(R.string.agent_docs_replace_failed)
            else -> null
        }
    }

    /** Backup name under `.configlauncher/backup/`, e.g. `AGENTS.20261018-235300.md`. */
    fun backupName(nowMillis: Long): String =
        "AGENTS." + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date(nowMillis)) + ".md"

    /**
     * The menu action. No file → write. An untouched file (same bytes or a shipped hash) → replace silently (UPDATED,
     * caller shows `Agent instructions updated.`). An edited file → NEEDS_CONFIRM unless [confirmed]; confirmed copies
     * it to `.configlauncher/backup/<backupName>` first, and writes nothing if that backup fails
     * ([FAILED_HIDDEN] when the storage app hides `.configlauncher`, otherwise [FAILED]). The caller shows
     * [Update.message].
     */
    fun update(src: ConfigSource, bundled: ByteArray, confirmed: Boolean, nowMillis: Long = System.currentTimeMillis()): Update = try {
        val existing = src.readRoot(NAME, MAX_BYTES)
        when {
            existing == null -> { src.writeRoot(NAME, bundled); Update.ADDED }
            existing.contentEquals(bundled) || ConfigCodec.sha256(existing) in SHIPPED_SHA256 -> {
                if (!existing.contentEquals(bundled)) src.writeRoot(NAME, bundled); Update.UPDATED
            }
            !confirmed -> Update.NEEDS_CONFIRM
            else -> {
                // No backup, no overwrite: a failed copy must not reach writeRoot.
                try { src.writeSidecar("backup", backupName(nowMillis), existing) }
                catch (e: FolderHiddenException) { return@update Update.FAILED_HIDDEN }
                catch (e: Exception) { return@update Update.FAILED }
                src.writeRoot(NAME, bundled)
                Update.UPDATED
            }
        }
    } catch (e: Exception) { Update.FAILED }

    fun readExisting(src: ConfigSource): ByteArray? = runCatching { src.readRoot(NAME, MAX_BYTES) }.getOrNull()
}
