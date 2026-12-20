package dev.nasawa.configlauncher.store

import dev.nasawa.configlauncher.config.ConfigCodec

/**
 * ARCHITECTURE.md §20.2: keep `.configlauncher/launcher-config.v1.schema.json` (the bundled schema) in a connected folder,
 * so agents can validate offline. Checked when a folder is chosen or connected and on every start (so an app update
 * brings the new schema). Hash-guarded like [AgentDocs]: an existing file is replaced only if it is a version we shipped;
 * a file the user edited is never touched. Writes only that one file. `validate.py` is not shipped.
 */
object SchemaCopy {
    const val NAME = "launcher-config.v1.schema.json"
    const val ASSET = NAME
    private const val MAX_BYTES = 1024 * 1024

    /**
     * SHA-256 of every schema copy ever shipped. When schema/launcher-config.v1.schema.json changes, ADD its new hash
     * (keep the old ones); SchemaCopyTest fails until you do.
     */
    val SHIPPED_SHA256 = setOf(
        "8ed3e407309d41e58c9529c2e0b6bce70f9e35deaedd11f7835c990651eb0ab8",   // first shipped with #88
        "40a72b35f54f47c11e7ff6ae57466257ab2093b28f229e72578249581f3969eb",   // #79 elements container
        "f5f2eb264a2d77fed49f2102482272674df7733ce31874d6d83c5656a274fc79",   // #79 title bar (level 2)
        "c6fbbaad19f2527d1f40069432e8b26c9e5d3850a564e6ee0358f40cb3fe0e7f",   // #137 card (level 4)
        "669d1197b6a860ebc7ed07c3b3f199804ceac68fc23a709452bf5dedb8bbe725",   // #242 Reflow Launcher $id / title
        "a4eb5a224e329288cabcf252b8db1fc5c052b66e45451420dab31d11a96a3f13",   // #298 appWidget (level 5)
        "47a233cc9ab7cd4914a6f6c13a5a5d43c36d02899aa448e2fc7d359c83aa3a95",   // #360 M1 readout keys (FL_CARDS_READOUT = 6)
        "5b83a41fee39a38ae6ea678a26cec9869ee0076dc6ba69482dd5499e4b3446a6",   // #361 data.asOf
        "7ec382323b8fa75dbfa7901389b63d740348f2ce557a23bfd807cbe4df7a2059",   // #364 ui.openDrawer
        "f2ff178f1a7c51fa440f291da1332af94871d08ee9351e8482a63e1061b4f5e8",   // #366 M2 net.fetch, data.sources, auth, headers (FL_FETCH = 7)
        "5518d5c5214aebdcf2d7f7bf34cb726601dcd769071497de87083452e23b5905",   // #466 cellCap deprecated: accepted and ignored
        "987cb17c7acf485eedcef227196bc4e998fff2849c959d9ddce2eda526e190cf",   // #474 S1 widgetStack (FL_WIDGET_STACK = 8)
    )

    enum class Outcome { WROTE, UPDATED, UP_TO_DATE, USER_CHANGED, FAILED }

    fun decide(bundled: ByteArray, existing: ByteArray?): Outcome = when {
        existing == null -> Outcome.WROTE
        existing.contentEquals(bundled) -> Outcome.UP_TO_DATE
        ConfigCodec.sha256(existing) in SHIPPED_SHA256 -> Outcome.UPDATED
        else -> Outcome.USER_CHANGED
    }

    fun sync(src: ConfigSource, bundled: ByteArray): Outcome = try {
        decide(bundled, src.readSidecar("", NAME, MAX_BYTES)).also {
            if (it == Outcome.WROTE || it == Outcome.UPDATED) src.writeSidecar("", NAME, bundled)
        }
    } catch (e: Exception) { Outcome.FAILED }
}
