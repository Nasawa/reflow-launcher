package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.ui.HomeGeometry
import org.junit.Assert.*
import org.junit.Test

/** #466: the layout-overrides `cellCap` is deprecated: accepted and ignored, never acted on, never written. */
class CellCapDeprecatedTest {
    private val plain = """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}]}"""
    private fun withCap(v: String) = plain.dropLast(1) + ""","cellCap":$v}"""

    @Test fun cellCapLoadsWithoutErrorWhateverItsValue() {
        for (v in listOf("""{"maxWidthDp":160}""", """{"enabled":false,"maxWidthDp":64,"maxAspect":1.0}""", "true", "7", "\"wide\"", "null", "[]")) {
            val r = ConfigCodec.decode(withCap(v))
            assertTrue("cellCap $v: $r", r is ParseResult.Ok)
        }
    }

    @Test fun cellCapHasNoEffectOnThePitch() {
        val a = (ConfigCodec.decode(plain) as ParseResult.Ok).config
        val b = (ConfigCodec.decode(withCap("""{"maxWidthDp":160,"maxAspect":1.25}""")) as ParseResult.Ok).config
        assertEquals(a.grid, b.grid)
        // t7-land page area beside the rail, 4 × 5 (ux.md §1.5 example: 220 × 85).
        for (wc in HomeGeometry.WidthClass.entries) {
            val pa = HomeGeometry.pitch(880f, 425f, a.effectiveGrid.columns, a.effectiveGrid.rows, wc)
            val pb = HomeGeometry.pitch(880f, 425f, b.effectiveGrid.columns, b.effectiveGrid.rows, wc)
            assertEquals(pa.pitchW, pb.pitchW, 0f)
            assertEquals(pa.pitchH, pb.pitchH, 0f)
        }
        val p = HomeGeometry.pitch(880f, 425f, 4, 5, HomeGeometry.WidthClass.Expanded)
        assertEquals(220f, p.pitchW, 0.01f)
        assertEquals(85f, p.pitchH, 0.01f)
    }

    @Test fun serializerNeverWritesCellCap() {
        val c = (ConfigCodec.decode(withCap("""{"maxWidthDp":160}""")) as ParseResult.Ok).config
        assertFalse(ConfigCodec.encode(c).contains("cellCap"))
    }
}
