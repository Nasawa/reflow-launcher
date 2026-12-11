#!/usr/bin/env python3
"""Unit tests for screen_matrix_check rail / page-column fixes (HARNESS-BUGS 1–8).

Fixtures: CI XML/meta from Actions run 40499453840 (#201 @ 8f2795f + harness).
Run from repo root: python3 scripts/test_screen_matrix_check.py
"""
from __future__ import annotations

import json
import os
import pathlib
import shutil
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))
import screen_matrix_check as c  # noqa: E402

FIX = HERE / "testdata" / "matrix-rail"


def _point(name: str) -> pathlib.Path:
    return FIX / name


class RailTileDetector(unittest.TestCase):
    """Bug 1: tile detector returned 0 tiles when the rail is on."""

    def test_t7_land_finds_tiles(self):
        d = _point("t7-land-v1")
        nodes = c.load(str(d / "home1.xml"))
        meta = c.meta_of(str(d))
        s = float(meta["density"]) / 160
        W, H = c.screen_of(nodes)
        tb = c.title_bar(nodes, s)
        labels, tiles, dock, cards, region = c.grid_parts(nodes, tb, (W, H))
        self.assertGreater(len(tiles), 0, f"expected tiles on rail; region={region}")
        self.assertTrue(c.dock_is_rail(dock, W, H))

    def test_phone_land_finds_tiles(self):
        d = _point("phone-land-v1")
        nodes = c.load(str(d / "home1.xml"))
        meta = c.meta_of(str(d))
        s = float(meta["density"]) / 160
        W, H = c.screen_of(nodes)
        tb = c.title_bar(nodes, s)
        labels, tiles, dock, cards, region = c.grid_parts(nodes, tb, (W, H))
        self.assertGreater(len(tiles), 0)
        self.assertTrue(c.dock_is_rail(dock, W, H))


class PitchFromRowTops(unittest.TestCase):
    """Bug 3: pitchH nonsense (7.0 dp) — derive from row tops."""

    def test_phone_land_pitch_h_from_row_tops(self):
        d = _point("phone-land-v1")
        nodes = c.load(str(d / "home1.xml"))
        meta = c.meta_of(str(d))
        s = float(meta["density"]) / 160
        W, H = c.screen_of(nodes)
        tb = c.title_bar(nodes, s)
        pairs, labels, dock = c.grid_tiles(nodes, tb, (W, H), s)
        tiles = [n for n, _ in pairs]
        pitch = c.pitch_of(tiles, s)
        self.assertIsNotNone(pitch)
        # Manual row-top gap ≈ 46 dp; must not be the old 7.0 cy-gap flake.
        self.assertGreater(pitch[1], 30.0, pitch)
        self.assertLess(pitch[1], 60.0, pitch)

    def test_t7_land_pitch_h_matches_manual(self):
        d = _point("t7-land-v1")
        nodes = c.load(str(d / "home1.xml"))
        meta = c.meta_of(str(d))
        s = float(meta["density"]) / 160
        W, H = c.screen_of(nodes)
        tb = c.title_bar(nodes, s)
        pairs, _, _ = c.grid_tiles(nodes, tb, (W, H), s)
        pitch = c.pitch_of([n for n, _ in pairs], s)
        self.assertAlmostEqual(pitch[1], 92.5, delta=1.0)


class FindEmptyPageColumn(unittest.TestCase):
    """Bug 2: F4 empty LP must land in the page column, not on a rail item."""

    def test_find_empty_outside_rail(self):
        for name in ("t7-land-v1", "phone-land-v1", "bound-840-v1"):
            d = _point(name)
            nodes = c.load(str(d / "home1.xml"))
            meta = c.meta_of(str(d))
            dens = meta["density"]
            W, H = c.screen_of(nodes)
            dock = [n for n in nodes if (n.desc or "").endswith(", dock")]
            is_rail, side, rl, rr = c.rail_geom(dock, W, H, nodes=nodes)
            self.assertTrue(is_rail, name)
            import io
            from contextlib import redirect_stdout
            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = c.cmd_find_empty(str(d / "home1.xml"), dens)
            self.assertEqual(rc, 0, name)
            x, y = map(int, buf.getvalue().split())
            if side == "right":
                self.assertLess(x, rl, f"{name}: empty ({x},{y}) must be left of rail@{rl}")
            else:
                self.assertGreater(x, rr, f"{name}: empty ({x},{y}) must be right of rail@{rr}")


# #466: synthetic "pitch fills the page" dumps. The matrix testdata was captured before #466 (the old 144 dp /
# aspect-capped, centred pitch), so a filled-page dump is made from t7-land-v1 by mapping every node inside the
# pager slot from the old block (left 416 px, pitch 232 × 185 px) onto the slot (0,168..1760,1096; 4 × 5 →
# 440 × 185.6 px). Geometry only; no device.
FILL_OLD = (416.0, 232.0, 183.0, 185.0)
FILL_SLOT = (0, 168, 1760, 1096)


def fill_page_xml(xml: str, cols: int = 4, rows: int = 5) -> str:
    import re
    slot = FILL_SLOT
    old_left, old_pw, old_top, old_ph = FILL_OLD
    new_pw = (slot[2] - slot[0]) / cols
    new_ph = (slot[3] - slot[1]) / rows

    def f(mm):
        x1, y1, x2, y2 = map(int, mm.groups())
        inside = (y1 >= slot[1] - 1 and y2 <= slot[3] + 1 and x1 >= slot[0] and x2 <= slot[2]
                  and not (x1 <= slot[0] + 1 and x2 >= slot[2] - 1))
        if not inside:
            return mm.group(0)
        nx1 = slot[0] + (x1 - old_left) * new_pw / old_pw
        nx2 = slot[0] + (x2 - old_left) * new_pw / old_pw
        ny1 = slot[1] + (y1 - old_top) * new_ph / old_ph
        ny2 = slot[1] + (y2 - old_top) * new_ph / old_ph
        return f'bounds="[{round(nx1)},{round(ny1)}][{round(nx2)},{round(ny2)}]"'
    return re.sub(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', f, xml)


def shrink_width_xml(xml: str, factor: float) -> str:
    """Scale the x of every node inside the pager slot about the slot centre (a width-capped, centred block)."""
    import re
    slot = FILL_SLOT
    cx = (slot[0] + slot[2]) / 2

    def f(mm):
        x1, y1, x2, y2 = map(int, mm.groups())
        inside = (y1 >= slot[1] - 1 and y2 <= slot[3] + 1 and x1 >= slot[0] and x2 <= slot[2]
                  and not (x1 <= slot[0] + 1 and x2 >= slot[2] - 1))
        if not inside:
            return mm.group(0)
        return f'bounds="[{round(cx + (x1 - cx) * factor)},{y1}][{round(cx + (x2 - cx) * factor)},{y2}]"'
    return re.sub(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', f, xml)


def map_slot_xml(xml: str, fx=lambda x: x, fy=lambda y: y) -> str:
    """Map the x / y of every node inside the pager slot (the same nodes as fill_page_xml) through [fx] / [fy]."""
    import re
    slot = FILL_SLOT

    def f(mm):
        x1, y1, x2, y2 = map(int, mm.groups())
        inside = (y1 >= slot[1] - 1 and y2 <= slot[3] + 1 and x1 >= slot[0] and x2 <= slot[2]
                  and not (x1 <= slot[0] + 1 and x2 >= slot[2] - 1))
        if not inside:
            return mm.group(0)
        return f'bounds="[{round(fx(x1))},{round(fy(y1))}][{round(fx(x2))},{round(fy(y2))}]"'
    return re.sub(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', f, xml)



class PitchFillsThePageL3(unittest.TestCase):
    """#466 L3: pitchW = page width ÷ columns, pitchH = page height ÷ rows; no 144 dp or aspect cap, no centring."""

    def _check(self, name, edit=None):
        d = _point(name)
        td = tempfile.mkdtemp()
        try:
            for f in os.listdir(d):
                shutil.copy(os.path.join(d, f), td)
            if edit is not None:
                x = open(os.path.join(td, "home1.xml"), encoding="utf-8").read()
                open(os.path.join(td, "home1.xml"), "w", encoding="utf-8").write(edit(x))
            meta = open(os.path.join(td, "meta.txt")).read()
            if "gate=" not in meta:
                open(os.path.join(td, "meta.txt"), "a").write("\ngate=dev8\n")
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            return {x["id"]: x for x in res["checks"]}
        finally:
            shutil.rmtree(td, ignore_errors=True)

    def test_filled_page_passes(self):
        ch = self._check("t7-land-v1", fill_page_xml)
        self.assertEqual(ch["L3"]["status"], "PASS", ch["L3"].get("detail"))
        self.assertIn("220.0×92.8 dp", ch["L3"]["detail"])
        self.assertEqual(ch["L2"]["status"], "PASS", ch["L2"].get("detail"))

    def test_filled_page_with_width_capped_block_fails(self):
        ch = self._check("t7-land-v1", lambda x: shrink_width_xml(fill_page_xml(x), 0.8))["L3"]
        self.assertEqual(ch["status"], "FAIL", ch.get("detail"))

    @staticmethod
    def _deltas(detail):
        """(Δ pitchW px, Δ pitchH px, left px, right px) from an L3 detail line."""
        import re
        mm = re.search(r"\(Δ ([+-][\d.]+)/([+-][\d.]+) px\); block L/R edges vs page slot L/R ([+-][\d.]+)/([+-][\d.]+) px", detail)
        assert mm, detail
        return tuple(float(g) for g in mm.groups())

    def test_height_only_error_fails_on_pitch_h_alone(self):
        # Rows squeezed to 80 % about the slot top: pitchH is wrong, pitchW and both edges are right.
        top = FILL_SLOT[1]
        ch = self._check("t7-land-v1", lambda x: map_slot_xml(fill_page_xml(x), fy=lambda y: top + (y - top) * 0.8))["L3"]
        self.assertEqual(ch["status"], "FAIL", ch.get("detail"))
        dw, dh, left, right = self._deltas(ch["detail"])
        self.assertLessEqual(abs(dw), 1, ch["detail"])
        self.assertLessEqual(abs(left), 1, ch["detail"])
        self.assertLessEqual(abs(right), 1, ch["detail"])
        self.assertGreater(abs(dh), 1, ch["detail"])

    def test_width_only_error_fails_on_pitch_w(self):
        # Columns squeezed to 80 % about the slot's left edge: the left edge and pitchH are right, pitchW is wrong
        # (and with it the right edge, since right = left + columns × pitchW).
        left_edge = FILL_SLOT[0]
        ch = self._check("t7-land-v1", lambda x: map_slot_xml(fill_page_xml(x), fx=lambda v: left_edge + (v - left_edge) * 0.8))["L3"]
        self.assertEqual(ch["status"], "FAIL", ch.get("detail"))
        dw, dh, left, _right = self._deltas(ch["detail"])
        self.assertGreater(abs(dw), 1, ch["detail"])
        self.assertLessEqual(abs(dh), 1, ch["detail"])
        self.assertLessEqual(abs(left), 1, ch["detail"])

    def test_horizontal_shift_with_the_pitch_unchanged_fails_on_the_edges_only(self):
        ch = self._check("t7-land-v1", lambda x: map_slot_xml(fill_page_xml(x), fx=lambda v: v + 40))["L3"]
        self.assertEqual(ch["status"], "FAIL", ch.get("detail"))
        dw, dh, left, right = self._deltas(ch["detail"])
        self.assertLessEqual(abs(dw), 1, ch["detail"])
        self.assertLessEqual(abs(dh), 1, ch["detail"])
        self.assertGreater(left, 1, ch["detail"])
        self.assertGreater(right, 1, ch["detail"])

    def test_pre_466_captures_fail_the_fill_rule(self):
        # Captured with the old capped, centred pitch (t7-land pitchW 116 dp of a 220 dp page-slot share).
        for name in ("t7-land-v1", "fold-open-v1", "phone-land-v1"):
            ch = self._check(name)["L3"]
            self.assertEqual(ch["status"], "FAIL", f"{name}: {ch.get('detail')}")
            self.assertIn("page slot ÷", ch["detail"])
            self.assertNotIn("≤144", ch["detail"])


class G5bBarIdentity(unittest.TestCase):
    """Bug 6: G5b bar identity robust on a51-c1 chip points."""

    def test_s320_a51_c1_g5b_pass(self):
        d = _point("s320-a51-c1")
        td = tempfile.mkdtemp()
        try:
            for f in os.listdir(d):
                shutil.copy(os.path.join(d, f), td)
            meta = open(os.path.join(td, "meta.txt")).read()
            if "gate=" not in meta:
                open(os.path.join(td, "meta.txt"), "a").write("\ngate=dev8\n")
            c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            g5b = next(x for x in res["checks"] if x["id"] == "G5b")
            self.assertEqual(g5b["status"], "PASS", g5b.get("detail"))
        finally:
            shutil.rmtree(td, ignore_errors=True)


class L6ScrolledRail(unittest.TestCase):
    """Bugs 7–8: ignore partial scrolled cells; wording says rail not bottom dock."""

    def test_dock7_phone_land_l6(self):
        d = _point("dock7-phone-land-v1")
        td = tempfile.mkdtemp()
        try:
            for f in os.listdir(d):
                shutil.copy(os.path.join(d, f), td)
            meta = open(os.path.join(td, "meta.txt")).read()
            if "gate=" not in meta:
                open(os.path.join(td, "meta.txt"), "a").write("\ngate=dev8\n")
            c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            l6 = next(x for x in res["checks"] if x["id"] == "L6")
            self.assertEqual(l6["status"], "PASS", l6.get("detail"))
            self.assertIn("rail", l6["detail"])
            self.assertNotIn("bottom dock", l6["detail"])
            self.assertIn("scrolled", l6["detail"])
        finally:
            shutil.rmtree(td, ignore_errors=True)


class RailGeom(unittest.TestCase):
    def test_rail_panel_80dp(self):
        d = _point("phone-land-v1")
        nodes = c.load(str(d / "home1.xml"))
        W, H = c.screen_of(nodes)
        dock = [n for n in nodes if (n.desc or "").endswith(", dock")]
        is_rail, side, rl, rr = c.rail_geom(dock, W, H, nodes=nodes)
        self.assertTrue(is_rail)
        self.assertEqual(side, "right")
        self.assertEqual(rr - rl, 80)



class CardsLargeL2L3(unittest.TestCase):
    """#205: cards-large icons alone at row 4 must not report L2 row 0 or asymmetric L3."""

    def _check(self, name):
        d = _point(name)
        td = tempfile.mkdtemp()
        try:
            for f in os.listdir(d):
                shutil.copy(os.path.join(d, f), td)
            meta = open(os.path.join(td, "meta.txt")).read()
            if "gate=" not in meta:
                open(os.path.join(td, "meta.txt"), "a").write("\ngate=dev8\n")
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            return {x["id"]: x for x in res["checks"]}
        finally:
            shutil.rmtree(td, ignore_errors=True)

    def test_cards_t10_land_l2_l3_pass(self):
        ch = self._check("cards-t10-land-v1")
        self.assertEqual(ch["L2"]["status"], "PASS", ch["L2"].get("detail"))
        # #466: captured before the pitch filled the page (pitchW 144 dp of a 300 dp page-slot share).
        self.assertEqual(ch["L3"]["status"], "FAIL", ch["L3"].get("detail"))


class D1ShortPaneFloor(unittest.TestCase):
    """#202 D1: short-pane floor max(25%, 96 dp); half-sheet regressions still fail."""

    def _check(self, name):
        d = _point(name)
        td = tempfile.mkdtemp()
        try:
            for f in os.listdir(d):
                shutil.copy(os.path.join(d, f), td)
            meta = open(os.path.join(td, "meta.txt")).read()
            if "gate=" not in meta:
                open(os.path.join(td, "meta.txt"), "a").write("\ngate=dev8\n")
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            return {x["id"]: x for x in res["checks"]}
        finally:
            shutil.rmtree(td, ignore_errors=True)

    def test_split_phone_short_pane_passes(self):
        # 800×312 short pane: search at 88 dp (28%) — same absolute chrome as 24% on 800×360.
        ch = self._check("split-phone-v1")["D1"]
        self.assertEqual(ch["status"], "PASS", ch.get("detail"))
        self.assertIn("88 dp", ch["detail"])
        self.assertIn("96", ch["detail"])

    def test_half_sheet_still_fails(self):
        # Synthetic half-sheet: Search apps top at 55% of an 800 dp tall window (runs 1–3).
        td = tempfile.mkdtemp()
        try:
            xml = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node index="0" text="" resource-id="" class="android.widget.FrameLayout"
        package="com.anigeek.reflowlauncher" content-desc="" checkable="false" checked="false"
        clickable="false" enabled="true" focusable="false" focused="false" scrollable="false"
        long-clickable="false" password="false" selected="false" bounds="[0,0][400,800]">
    <node index="0" text="Search apps" resource-id="" class="android.widget.EditText"
          package="com.anigeek.reflowlauncher" content-desc="Search apps" checkable="false"
          checked="false" clickable="true" enabled="true" focusable="true" focused="false"
          scrollable="false" long-clickable="false" password="false" selected="false"
          bounds="[16,440][384,488]" />
  </node>
</hierarchy>
"""
            open(os.path.join(td, "drawer.xml"), "w").write(xml)
            open(os.path.join(td, "home1.xml"), "w").write(xml)
            open(os.path.join(td, "meta.txt"), "w").write(
                "id=half-sheet-synth\ndensity=160\nscreen_px=400x800\n"
                "font_scale=1.0\nnight=no\nrotation=0\napi=35\ngate=dev8\n"
                "tier=phone\n")
            open(os.path.join(td, "run.txt"), "w").write(
                "Override size: 400x800\nOverride density: 160\nNight mode: no\n")
            open(os.path.join(td, "retries.txt"), "w").write("")
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            d1 = next(x for x in res["checks"] if x["id"] == "D1")
            self.assertEqual(d1["status"], "FAIL", d1.get("detail"))
            self.assertIn("440 dp", d1["detail"])
        finally:
            shutil.rmtree(td, ignore_errors=True)




class G3ShortPaneOptionB(unittest.TestCase):
    """docs PR #209 / Pragma (B): short-pane G3 gates on TR1 behaviour, not a11y bounds.

    At 800×312 chrome is 116 dp → ~196 dp grid ≈ 39.2 dp/row. Overlapping a11y
    hit-bounds are #208 (info), not a G3 fail. Sprite unchanged at 686e98d.
    """

    def _synth(self, pitch_h=39, tile_h=39, tr=None, pitch_fail=False):
        """Two-row 5-col-ish short pane; one tile a11y-clipped to tile_h."""
        dens = 160
        W, H = 800, 312
        # chrome: status 24 + title 48 + dots 20 + nav 24 = 116; grid top ≈ 72
        grid_top = 72
        # Minimal §15 title bar so title_bar() excludes chrome from tiles (clock + Pages).
        title = (
            f'  <node text="" content-desc="12:00" class="android.view.View" '
            f'package="com.anigeek.reflowlauncher" clickable="false" bounds="[400,34][480,62]" />\n'
            f'  <node text="12:00" content-desc="" class="android.widget.TextView" '
            f'package="com.anigeek.reflowlauncher" clickable="false" bounds="[400,34][480,62]" />\n'
            f'  <node text="" content-desc="Home, Pages" class="android.view.View" '
            f'package="com.anigeek.reflowlauncher" clickable="true" bounds="[320,24][396,72]" />\n'
            f'  <node text="Home" content-desc="" class="android.widget.TextView" '
            f'package="com.anigeek.reflowlauncher" clickable="false" bounds="[323,34][388,62]" />\n'
        )
        tiles_xml = []
        # Row 0 at y=grid_top, Row 1 at y=grid_top+pitch
        for r in (0, 1):
            y0 = grid_top + r * pitch_h
            for col in range(2):
                x0 = 40 + col * 80
                h = tile_h if (r == 0 and col == 0) else 48
                # clip row0 col0 height to simulate a11y under-48 (#208)
                y1 = y0 + h
                label = "QA Settings" if (r == 0 and col == 0) else f"App {r}-{col}"
                tiles_xml.append(
                    f'  <node text="" content-desc="{label}" class="android.view.View" '
                    f'package="com.anigeek.reflowlauncher" clickable="true" '
                    f'bounds="[{x0},{y0}][{x0+49},{y1}]" />\n'
                    f'  <node text="{label}" content-desc="" class="android.widget.TextView" '
                    f'package="com.anigeek.reflowlauncher" clickable="false" '
                    f'bounds="[{x0},{y1-12}][{x0+49},{y1}]" />\n'
                )
        dock = (
            f'  <node text="" content-desc="Phone, dock" class="android.view.View" '
            f'package="com.anigeek.reflowlauncher" clickable="true" '
            f'bounds="[40,{H-48}][88,{H}]" />\n'
        )
        xml = (
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n"
            f'<hierarchy rotation="0">\n'
            f' <node class="android.widget.FrameLayout" package="com.anigeek.reflowlauncher" '
            f'bounds="[0,0][{W},{H}]">\n'
            + title + "".join(tiles_xml) + dock +
            " </node>\n</hierarchy>\n"
        )
        td = tempfile.mkdtemp()
        open(os.path.join(td, "home1.xml"), "w").write(xml)
        open(os.path.join(td, "meta.txt"), "w").write(
            f"id=split-phone-g3b\nshard=phones\nsize_px={W}x{H}\nscreen_px={W}x{H}\n"
            f"density={dens}\nrotation=0\nfont_scale=1.0\nnight=no\nfixture=launcher.json\n"
            f"tier=phone\napi=35\ngate=dev8\nlocale=en-US\n"
            "multiwindow_sim=wm_size_short_pane\n"
            "shape=#201 short multi-window pane via wm size\n"
        )
        open(os.path.join(td, "run.txt"), "w").write(
            f"Override size: {W}x{H}\nOverride density: {dens}\n")
        open(os.path.join(td, "retries.txt"), "w").write("")
        open(os.path.join(td, "crash.txt"), "w").write("")
        open(os.path.join(td, "focus.txt"), "w").write("mCurrentFocus=com.anigeek.reflowlauncher")
        if tr is not None:
            open(os.path.join(td, "tap-routing.json"), "w").write(json.dumps(tr))
        return td

    def _check(self, td):
        try:
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                c.cmd_check(td)
            res = json.load(open(os.path.join(td, "result.json")))
            return {x["id"]: x for x in res["checks"]}
        finally:
            shutil.rmtree(td, ignore_errors=True)

    def test_option_b_pass_with_tr1_visible_wins(self):
        tr = {"summary": {"overlap_findings": [], "results": [
            {"id": "overlap-r1", "kind": "overlap", "ok": True, "winner": "Row two"},
            {"id": "centre-0", "kind": "centre", "ok": True},
        ]}}
        ch = self._check(self._synth(tr=tr))
        self.assertEqual(ch["G3"]["status"], "PASS", ch["G3"].get("detail"))
        self.assertIn("#209", ch["G3"]["spec"])
        self.assertIn("hit=visible", ch["G3"]["detail"])
        self.assertEqual(ch["G3a"]["status"], "FAIL")  # advisory info #208
        self.assertEqual(ch["G3a"]["severity"], "advisory")
        self.assertEqual(ch["L16"]["status"], "PASS", ch["L16"].get("detail"))

    def test_option_b_fail_without_tr1(self):
        ch = self._check(self._synth(tr=None))
        self.assertEqual(ch["G3"]["status"], "FAIL", ch["G3"].get("detail"))
        self.assertIn("no tap-routing.json", ch["G3"]["detail"])

    def test_option_b_fail_upper_row_steals(self):
        tr = {"summary": {"overlap_findings": ["upper won band"], "results": [
            {"id": "overlap-r1", "kind": "overlap", "ok": False, "winner": "QA Settings"},
        ]}}
        ch = self._check(self._synth(tr=tr))
        self.assertEqual(ch["G3"]["status"], "FAIL", ch["G3"].get("detail"))
        self.assertIn("upper-row", ch["G3"]["detail"])

    def test_option_b_l16_fail_below_32(self):
        tr = {"summary": {"overlap_findings": [], "results": []}}
        ch = self._check(self._synth(pitch_h=28, tile_h=28, tr=tr))
        self.assertEqual(ch["G3"]["status"], "FAIL", ch["G3"].get("detail"))
        self.assertEqual(ch["L16"]["status"], "FAIL", ch["L16"].get("detail"))
        self.assertIn("< 32", ch["L16"]["detail"])



if __name__ == "__main__":
    unittest.main()
