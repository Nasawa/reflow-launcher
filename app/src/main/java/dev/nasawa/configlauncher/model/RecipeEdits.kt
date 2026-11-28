package dev.nasawa.configlauncher.model

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.hosted.WidgetPlacement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * #364 RW-5 (reflow-widgets.md §9): the `Reflow Launcher` picker group. Each recipe is a ready-made card, added as one
 * [Edit.AddElement] (one write, one undo), placed the way the widget picker places a provider
 * ([WidgetPlacement]: this page, then the later pages, then the earlier ones, then a new page). There is no
 * phone-side style editor: the look is whatever the recipe wrote, and the user or the agent changes it in the file.
 *
 * A recipe uses only ambient tokens (`{time}`, `{date}`, `{battery}`, `{batteryFraction}`, `{batteryState}`,
 * `{nextAlarm}`), literal text and the silent `ui.openDrawer`, so it needs no consent. It adds no edit type to
 * [Edit]. The texts in a recipe are file content (the card's own title and words), listed for Pragma in the PR.
 */
object RecipeEdits {
    enum class Recipe(val key: String, val w: Int, val h: Int) {
        ClockDate("clock", 2, 2),
        Battery("battery", 2, 2),
        NextAlarm("alarm", 2, 1),
        AtAGlance("glance", 4, 1),
        Note("note", 2, 2),
        SearchBar("search", 4, 1),
    }

    /** The picker's order. */
    val ALL = Recipe.entries.toList()

    private fun json(s: String) = Json.parseToJsonElement(s) as JsonObject

    /** The card element for [r], without its id and cell (those come from [element]). Cards need `requires` 6 for their readout keys. */
    private fun body(r: Recipe): String = when (r) {
        Recipe.ClockDate -> """
            "title":"Clock","header":false,"summary":"{time}, {date}",
            "layouts":{
              "2x1":[{"type":"text","role":"display","text":"{time}","align":"center"}],
              "2x2":[{"type":"column","children":[
                {"type":"text","role":"display","text":"{time}","align":"center"},
                {"type":"text","role":"body","text":"{date}","align":"center"}]}]}"""
        Recipe.Battery -> """
            "title":"Battery","summary":"{battery} percent, {batteryState|default:not charging}",
            "layouts":{
              "2x1":[{"type":"progress","label":"{battery}%","value":"{batteryFraction}","max":1}],
              "2x2":[{"type":"column","children":[
                {"type":"text","role":"display","text":"{battery}%"},
                {"type":"progress","value":"{batteryFraction}","max":1},
                {"type":"text","role":"caption","text":"{batteryState}"}]}]}"""
        Recipe.NextAlarm -> """
            "title":"Next alarm","summary":"{nextAlarm|default:No alarm set}",
            "layouts":{"2x1":[{"type":"text","role":"display","text":"{nextAlarm|default:No alarm set}"}]}"""
        Recipe.AtAGlance -> """
            "title":"At a glance","header":false,"summary":"{time}, {date}, {nextAlarm}, {batteryState}",
            "layouts":{
              "4x1":[{"type":"row","children":[
                {"type":"text","role":"title","text":"{time}"},
                {"type":"text","role":"body","text":"{date}","weight":1},
                {"type":"text","role":"caption","text":"{nextAlarm}"},
                {"type":"text","role":"caption","text":"{batteryState}","align":"end"}]}]}"""
        Recipe.Note -> """
            "title":"Note","summary":"Your note goes here. Change it in your layout file.",
            "layouts":{"2x2":[{"type":"text","role":"body","text":"Your note goes here. Change it in your layout file.","maxLines":6}]}"""
        Recipe.SearchBar -> """
            "title":"Search","header":false,"summary":"Search apps",
            "capabilities":[{"kind":"ui.openDrawer"}],
            "layouts":{"4x1":[{"type":"tile","tap":{"kind":"ui.openDrawer"},"children":[{"type":"text","role":"body","text":"Search apps"}]}]}"""
    }

    /** The element [r] writes: [id] at ([x], [y]) on [page] in its own size. */
    fun element(r: Recipe, id: String, page: String, x: Int, y: Int): JsonObject {
        val head = """{"id":"$id","type":"card","requires":${Elements.FL_CARDS_READOUT},"page":"$page","x":$x,"y":$y,"w":${r.w},"h":${r.h},"""
        return json(head + body(r).trim() + "}")
    }

    /**
     * The one [Edit.AddElement] for [r]: [pageId] first, then the pages after it, then the ones before, then a new page
     * ([Edits.MAX_PAGES] at most). Null when home is full (`home_full`). A clamped grid narrower than the recipe is full too.
     */
    fun place(c: LauncherConfig, pageId: String?, r: Recipe, random: () -> Int = { (0..Int.MAX_VALUE).random() }): Edit.AddElement? {
        val start = c.pages.indexOfFirst { it.id == pageId }.coerceAtLeast(0)
        val order = c.pages.drop(start) + c.pages.take(start)
        val id = Edits.newId(c, Edits.IdKind.WIDGET, r.key, random)
        for (p in order) WidgetPlacement.freeRect(c, p, r.w, r.h)?.let { (x, y) -> return Edit.AddElement(element(r, id, p.id, x, y)) }
        if (c.pages.size >= Edits.MAX_PAGES) return null
        val g = c.effectiveGrid
        if (r.w > g.columns || r.h > g.rows) return null
        val taken = c.pages.map { it.id }.toSet()
        val newId = generateSequence(1) { it + 1 }.map { "page-$it" }.first { it !in taken }
        return Edit.AddElement(element(r, id, newId, 0, 0), newPage = newId)
    }
}
