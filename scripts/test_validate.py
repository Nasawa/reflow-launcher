#!/usr/bin/env python3
"""Tests for scripts/validate.py (#56). Run from the repo root: python3 scripts/test_validate.py

The phone's answers for every fixture are pinned in test-fixtures/phone-output.json by the JVM test
PhoneOutputGoldenTest; here the script must give the same error lines and the same canonical bytes.
"""
import hashlib, json, re, pathlib, subprocess, sys, tempfile, unittest

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))
import validate as V  # noqa: E402

FIX = ROOT / "test-fixtures" / "configs"
PARSER_TEXT = re.compile(r"not valid JSON: (Unexpected JSON token|Cannot read Json element)")
GOLDEN = json.loads((ROOT / "test-fixtures" / "phone-output.json").read_text())


class JsonNumbers(unittest.TestCase):
    """#120: same accept/reject list as the phone's JsonNumbersConformanceTest (test-fixtures/json-numbers.json)."""
    cases = json.loads((ROOT / "test-fixtures" / "json-numbers.json").read_text())

    def doc(self, token):
        return self.cases["template"].replace("@", token).encode("utf-8")

    def test_accepts_every_rfc_number_and_literal(self):
        bad = {t: V.validate(self.doc(t), use_schema=False)[1] for t in self.cases["accept"]}
        self.assertEqual({}, {t: e for t, e in bad.items() if e})

    def test_accepted_numbers_round_trip(self):
        for t in self.cases["accept"]:
            tree, _ = V.validate(self.doc(t), use_schema=False)
            out = V.canonical(tree)
            self.assertEqual([], V.validate(out.encode("utf-8"), use_schema=False)[1], t)
            # #260 review: the token keeps its exact text, as on the phone.
            self.assertIn(f'"x-v": {t}\n', out, t)
            self.assertIn(f'\n    {t},\n', out, t)

    def test_rejects_every_non_rfc_token_with_the_phone_message(self):
        for t in self.cases["reject"]:
            kind = "number" if t[0] in "+-.0123456789" else "value"
            _, errs = V.validate(self.doc(t), use_schema=False)
            self.assertEqual([f'not valid JSON: invalid {kind} "{t}" (line 4)'], errs, t)

    def test_long_token_is_cut_like_the_phone(self):
        t = "0" + "1" * 60
        self.assertEqual(f'invalid number "{t[:40]}…" (line 1)', V.prescan(t))
        e = "\U0001F600" * 50   # cut by code points, as Kotlin's offsetByCodePoints does
        self.assertEqual(f'invalid value "{e[:40]}…" (line 2)', V.prescan("\n" + e))


class RuleOrder(unittest.TestCase):
    def test_drawer_rule_keys_canonical(self):
        tree, errs = V.validate((FIX / "valid" / "drawer-rules-key-order.json").read_bytes(), use_schema=False)
        self.assertEqual([], errs)
        r = json.loads(V.canonical(tree))["drawer"]["rules"][0]
        self.assertEqual(["id", "group", "match"], list(r))
        self.assertEqual(["packages", "packagePrefix", "tag", "category"], list(r["match"]))


class MatchesPhone(unittest.TestCase):
    def test_every_fixture_same_errors_and_canonical_bytes(self):
        problems = []
        for name, want in GOLDEN.items():
            raw = (FIX / name).read_bytes()
            tree, errs = V.validate(raw, use_schema=False)   # phone rules only, like the app
            if "errors" in want:
                if len(want["errors"]) == 1 and PARSER_TEXT.match(want["errors"][0]):
                    # Syntax errors are worded by each JSON library; only the verdict has to match.
                    if len(errs) != 1 or not errs[0].startswith("not valid JSON: "):
                        problems.append(f"{name}: script {errs[:2]} != phone syntax error")
                elif errs != want["errors"]:
                    problems.append(f"{name}: script {errs[:3]} != phone {want['errors'][:3]}")
            else:
                if errs:
                    problems.append(f"{name}: script rejects {errs[:2]}, phone accepts")
                    continue
                sha = hashlib.sha256(V.canonical(tree).encode("utf-8")).hexdigest()
                if sha != want["canonicalSha256"]:
                    problems.append(f"{name}: canonical output differs from the phone's")
                # The phone lists a source it skipped (a skip-class fault) among its warnings; the script reports those as CI errors, after its own warnings.
                script = V.warnings(tree) + V.ci_errors(tree)
                if script != want.get("warnings", []):
                    problems.append(f"{name}: script warnings {script} != phone {want.get('warnings', [])}")
        self.maxDiff = None; self.assertEqual([], problems)

    def test_schema_pass_agrees_with_manifest(self):
        for e in json.loads((FIX / "manifest.json").read_text()):
            # ci=False: a skip-class fault (a source the phone skips with a warning) is a CI-only error, so a "valid" fixture may carry one.
            _, errs = V.validate((FIX / e["file"]).read_bytes(), ci=False)
            self.assertEqual(e["file"].startswith("valid/"), not errs, (e["file"], errs[:2]))


class Rules(unittest.TestCase):
    base = {"schemaVersion": 1, "grid": {"columns": 4, "rows": 5}, "pages": [{"id": "home", "items": []}]}

    def errs(self, doc):
        return V.validate(json.dumps(doc).encode(), use_schema=False)[1]

    def test_issue_example_duplicate_id_and_same_cell(self):
        d = json.loads(json.dumps(self.base))
        d["pages"][0]["items"] = [{"id": "a", "type": "app", "package": "a.b", "x": 0, "y": 0},
                                  {"id": "a", "type": "app", "package": "c.d", "x": 0, "y": 0}]
        e = self.errs(d)
        self.assertIn('pages[0].items[1].id: duplicate id "a" (also at pages[0].items[0])', e)
        self.assertIn("pages[0].items[1]: overlaps pages[0].items[0] at cell (0, 0)", e)

    def test_ids_unique_across_pages_dock_folders_and_rules(self):
        d = json.loads(json.dumps(self.base))
        d["dock"] = [{"id": "home", "type": "app", "package": "a.b"}]
        self.assertTrue(any("duplicate id" in x for x in self.errs(d)))

    def test_grid_dock_folder_rules(self):
        d = json.loads(json.dumps(self.base))
        d["pages"][0]["items"] = [{"id": "a", "type": "app", "package": "a.b", "x": 4, "y": 0},
                                  {"id": "f", "type": "folder", "x": 1, "y": 0, "items": [
                                      {"id": "g", "type": "folder", "items": []},
                                      {"id": "c", "type": "app", "package": "c.d", "x": 0, "y": 0}]}]
        d["dock"] = [{"id": "d", "type": "app", "package": "e.f", "x": 0, "y": 0}]
        e = self.errs(d)
        self.assertIn("pages[0].items[0].x: 4 is outside the grid (4 columns)", e)
        self.assertIn("pages[0].items[1].items[0]: folders cannot be nested", e)
        self.assertIn("pages[0].items[1].items[1]: x/y are not allowed in folders", e)
        self.assertIn("dock[0]: x/y are not allowed in the dock", e)


class ThemeInfo(unittest.TestCase):
    """#125: theme colours are only checked on the phone; the script says so once."""
    def tree(self, style, **bar):
        doc = {"schemaVersion": 1, "pages": [{"id": "home", "items": []}],
               "elements": [dict({"id": "t-main", "type": "titleBar", "style": style}, **bar)]}
        tree, errs = V.validate(json.dumps(doc).encode(), use_schema=False)
        self.assertEqual([], errs)
        return tree

    def test_info_only_when_a_measured_bar_uses_theme_colours(self):
        self.assertEqual([V.THEME_INFO], V.infos(self.tree({"color": "primary", "backdrop": "scrim"})))
        self.assertEqual([V.THEME_INFO], V.infos(self.tree({"color": {"dark": "onSurface"}, "backdrop": "scrim"})))
        self.assertEqual([V.THEME_INFO], V.infos(self.tree({"backdrop": {"color": "surface"}})))
        self.assertEqual([], V.infos(self.tree({"color": "primary"})))
        self.assertEqual([], V.infos(self.tree({"color": "#FFFFFF", "backdrop": "scrim"})))
        self.assertEqual([], V.infos(self.tree({"color": "primary", "backdrop": "scrim"}, requires=99)))
        t = self.tree({"backdrop": "scrim"})
        t["pages"][0]["overrides"] = {"t-main": {"style": {"color": "primary"}}}   # #118
        self.assertEqual([V.THEME_INFO], V.infos(t))

    def test_cli_prints_one_info_line(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "launcher.json"
            f.write_text(json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [
                {"id": "t-main", "type": "titleBar", "style": {"color": "primary", "backdrop": "scrim"}}]}))
            out = subprocess.run([sys.executable, str(HERE / "validate.py"), "--no-schema", str(f)], capture_output=True, text=True).stdout
        self.assertEqual(1, out.count("info: "), out)
        self.assertIn('info: theme colours (primary, secondary, onSurface, surface) are only checked on the phone; '
                      'see "checked on this phone" in .configlauncher/status.json.', out)


class CardOpenDrawer(unittest.TestCase):
    """#364 RW-5: ui.openDrawer, the silent in-launcher tap (mirrors CardOpenDrawerTest.kt)."""
    def errs(self, caps, tap):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 0, "w": 2, "h": 1,
                "layouts": {"2x1": [{"type": "button", "label": "Apps", "tap": tap}]}}
        if caps is not None:
            card["capabilities"] = caps
        raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [card]}).encode()
        return V.validate(raw, use_schema=False)[1]

    def test_optional_boolean_keyboard(self):
        decl = [{"kind": "ui.openDrawer"}]
        self.assertEqual([], self.errs(decl, {"kind": "ui.openDrawer"}))
        self.assertEqual([], self.errs(decl, {"kind": "ui.openDrawer", "keyboard": False}))
        self.assertEqual(["elements[0].layouts.2x1[0].tap.keyboard: must be true or false"], self.errs(decl, {"kind": "ui.openDrawer", "keyboard": "yes"}))
        self.assertTrue(any('unknown key "page"' in e for e in self.errs(decl, {"kind": "ui.openDrawer", "page": 2})))

    def test_needs_the_capability(self):
        self.assertEqual(["elements[0].layouts.2x1[0].tap: ui.openDrawer isn't in this card's capabilities"], self.errs(None, {"kind": "ui.openDrawer"}))

    def test_kinds_message_names_it(self):
        self.assertEqual(["elements[0].layouts.2x1[0].tap.kind: must be one of ui.openUrl, ui.openApp, ui.openDrawer or ui.reload, so the last working layout is shown. Use one of those kinds."],
                         self.errs([{"kind": "ui.openDrawer"}], {"kind": "ui.openSettings"}))

    def test_capability_takes_no_fields(self):
        self.assertTrue(any('unknown key "keyboard"' in e for e in self.errs([{"kind": "ui.openDrawer", "keyboard": True}], {"kind": "ui.openDrawer"})))


class CardKinds(unittest.TestCase):
    """#137: the phone skips a card with an unknown capability kind (warning); the script (CI) calls it an error."""
    doc = {"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [
        {"id": "w-1", "type": "card", "requires": 4, "page": "home", "x": 0, "y": 0, "w": 1, "h": 1,
         "capabilities": [{"kind": "data.file"}, {"kind": "phone.sms"}],
         "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}]}

    def test_phone_rules_warn_ci_errors(self):
        raw = json.dumps(self.doc).encode()
        tree, errs = V.validate(raw, use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(['elements[0]: capability kind "phone.sms" isn\'t supported by this Reflow Launcher, so the widget was skipped. '
                          'It stays in the file. Update the app, or check the kind for a typo.'], V.warnings(tree))
        _, errs = V.validate(raw, use_schema=False, ci=True)
        self.assertEqual(['elements[0].capabilities[1].kind: unknown capability "phone.sms". Use data.file, ui.reload, ui.openApp, ui.openUrl, ui.openDrawer, net.fetch.'], errs)

    def test_cli_rejects_unknown_kind(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "launcher.json"
            f.write_text(json.dumps(self.doc))
            p = subprocess.run([sys.executable, str(HERE / "validate.py"), "--no-schema", str(f)], capture_output=True, text=True)
        self.assertEqual(1, p.returncode, p.stdout)
        self.assertIn('unknown capability "phone.sms"', p.stdout)


class CardFetch(unittest.TestCase):
    """#366 RW-7: net.fetch / data.sources rules. The fixtures live with the others in configs/valid and configs/invalid (since the
    level-7 bump, #370) and are parsed at the shipped level, 7. Below it (6) a requires:7 card is reported as too new. Skip-class faults
    are a CI error and a phone skip with the same sentence."""
    FETCH = FIX

    def at_fetch(self):
        old = V.FEATURE_LEVEL
        V.FEATURE_LEVEL = V.FL_FETCH
        self.addCleanup(setattr, V, "FEATURE_LEVEL", old)

    def raw(self, kind, name):
        return (self.FETCH / kind / name).read_bytes()

    def test_a_level_6_app_reports_a_fetch_card_needs_a_newer_version(self):
        raw = self.raw("valid", "card-fetch-ha.json")
        old = V.FEATURE_LEVEL
        V.FEATURE_LEVEL = 6
        self.addCleanup(setattr, V, "FEATURE_LEVEL", old)
        tree, errs = V.validate(raw, use_schema=False)
        self.assertEqual([], errs)
        msg = "elements[0] needs feature level 7, but this Reflow Launcher supports up to 6, so it was skipped. It stays in the file. Update the app to show it."
        self.assertEqual([msg], V.warnings(tree))
        self.assertEqual([], V.ci_errors(tree))

    def test_the_cli_at_level_6_reports_a_fetch_card_needs_a_newer_version(self):
        f = self.FETCH / "valid" / "card-fetch-ha.json"
        code = ("import sys; sys.path.insert(0, %r); import validate as V; V.FEATURE_LEVEL = 6; sys.argv = ['validate.py', '--no-schema', %r]; V.main()" % (str(HERE), str(f)))
        p = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("needs feature level 7, but this Reflow Launcher supports up to 6", p.stdout)
        self.assertIn("warning:", p.stdout)

    def test_valid_fixtures_parse_fully_at_level_7(self):
        self.at_fetch()
        clean = {
            "card-fetch-ha.json", "card-fetch-origin-spellings.json", "card-fetch-header-caps.json",
            "card-fetch-header-multibyte.json", "card-fetch-origins-8.json", "card-fetch-secrets-8.json",
            "card-fetch-auth-4.json", "card-fetch-sources-6.json",
        }
        skip = {
            "card-fetch-headers-9.json": "elements[0].data.sources[0].headers: a source can set at most 8 headers, so this source was skipped. Keep 8 or fewer.",
            "card-fetch-header-1025.json": 'elements[0].data.sources[0].headers["X-Big"]: the value is longer than 1 KB, so this source was skipped. Shorten it to 1 KB or less.',
            "card-fetch-header-multibyte-1026.json": 'elements[0].data.sources[0].headers["X-Name"]: the value is longer than 1 KB, so this source was skipped. Shorten it to 1 KB or less.',
            "card-fetch-auth-twice.json": "elements[0].data.sources[0]: Authorization is set more than once (auth[0] and headers), so this source was skipped. Keep one.",
            "card-fetch-header-name-twice.json": "elements[0].data.sources[0]: x-api-key is set more than once (auth[0] and auth[1]), so this source was skipped. Keep one.",
            "card-fetch-query-twice.json": "elements[0].data.sources[0]: appid is set more than once (auth[0] and auth[1]), so this source was skipped. Keep one.",
            "card-fetch-query-in-url.json": 'elements[0].data.sources[0].auth[0]: query name "appid" is already in the url, so the source wasn\'t used.',
            "card-fetch-header-template.json": 'elements[0].data.sources[0].headers["X-Example"]: the value uses a template or secret, so this source was skipped. Use fixed text here, and put secrets in auth.',
            "card-fetch-header-secret-ref.json": 'elements[0].data.sources[0].headers["X-Example"]: the value uses a template or secret, so this source was skipped. Use fixed text here, and put secrets in auth.',
            "card-fetch-header-control.json": 'elements[0].data.sources[0].headers["X-Example"]: the value contains a line break or other control character, so this source was skipped. Remove it.',
        }
        for p in sorted((self.FETCH / "valid").glob("card-fetch-*.json")):
            tree, errs = V.validate(p.read_bytes(), use_schema=False, ci=False)
            self.assertEqual([], errs, p.name)
            # Phone-style warnings() do not include skip-class source faults; those are ci_errors.
            self.assertEqual([], V.warnings(tree), p.name)
            want = [] if p.name in clean else [skip[p.name]]
            self.assertEqual(want, V.ci_errors(tree), p.name)
            tree_ci, ci_errs = V.validate(p.read_bytes(), use_schema=False, ci=True)
            self.assertEqual(want, ci_errs, p.name)
            self.assertEqual([], V.warnings(tree_ci), p.name)

    def test_invalid_fixtures_are_rejected_at_level_7(self):
        self.at_fetch()
        for p in sorted((self.FETCH / "invalid").glob("card-fetch-*.json")):
            _, errs = V.validate(p.read_bytes(), use_schema=False)
            self.assertTrue(errs, p.name)

    def test_specific_error_sentences(self):
        self.at_fetch()
        want = {
            "card-fetch-requires-6.json": "elements[0].requires: a card that uses net.fetch or data.sources needs feature level 7 or higher",
            "card-fetch-secret-unlisted.json": "elements[0].data.sources[0].auth[0]: secret \"ha\" isn't listed in the net.fetch capability's secrets.",
            "card-fetch-reserved-header-auth.json": "elements[0].data.sources[0].auth[0]: header name \"Cookie\" isn't allowed.",
            "card-fetch-url-template.json": "elements[0].data.sources[0].url: the url must be a fixed address. Secrets go in auth, not in the url.",
            "card-fetch-url-secret-ref.json": "elements[0].data.sources[0].url: the url must be a fixed address. Secrets go in auth, not in the url.",
            "card-fetch-origins-9.json": "elements[0].capabilities[1].origins: has 9 entries, at most 8 allowed",
            "card-fetch-secrets-9.json": "elements[0].capabilities[1].secrets: has 9 entries, at most 8 allowed",
            "card-fetch-sources-7.json": "elements[0].data.sources: has 7 entries, at most 6 allowed",
            "card-fetch-auth-5.json": "elements[0].data.sources[0].auth: has 5 entries, at most 4 allowed",
        }
        for name, msg in want.items():
            self.assertEqual([msg], V.validate(self.raw("invalid", name), use_schema=False)[1], name)

    def test_a_reject_fault_beats_a_skip_fault(self):
        self.at_fetch()
        tree, errs = V.validate(self.raw("invalid", "card-fetch-reject-and-skip.json"), use_schema=False, ci=True)
        self.assertTrue(any("isn't listed in the net.fetch capability's secrets" in e for e in errs), errs)
        # CI skip errors are only considered when there are no semantic errors.
        self.assertFalse(any("skipped" in e for e in errs), errs)

    def test_canonical_origin(self):
        for s in ("https://ha.example", "https://ha.example:443/", "https://HA.EXAMPLE", "HTTPS://Ha.Example:443"):
            self.assertEqual("https://ha.example:443", V.canonical_origin(s), s)
        self.assertEqual("http://ha.lan:80", V.canonical_origin("http://ha.lan"))
        self.assertEqual("https://xn--bcher-kva.example:443", V.canonical_origin("https://bücher.example"))
        self.assertEqual("https://ha.example:443", V.origin_of_url("https://ha.example/api/states/x?y=1"))
        self.assertNotEqual(V.canonical_origin("http://ha.example"), V.canonical_origin("https://ha.example"))
        for bad in ("https://ha.example/api", "https://u@ha.example", "ftp://ha.example", "https://ha.example:0", "https://ha.example:65536", "ha.example"):
            self.assertIsNone(V.canonical_origin(bad), bad)
        self.assertIsNone(V.origin_of_url("https://u@ha.example/x"))
        self.assertEqual(V.canonical_origin("https://[::1]"), V.canonical_origin("https://[0:0:0:0:0:0:0:1]"))
        self.assertEqual("https://[::1]:443", V.canonical_origin("https://[0:0:0:0:0:0:0:1]"))
        self.assertEqual(V.canonical_origin("https://[2001:db8::1]"), V.canonical_origin("https://[2001:0db8:0000:0000:0000:0000:0000:0001]"))
        self.assertEqual(V.canonical_origin("https://[::ffff:192.0.2.1]"), V.canonical_origin("https://[0:0:0:0:0:ffff:c000:201]"))
        self.assertEqual("https://[::ffff:192.0.2.1]:443", V.canonical_origin("https://[::ffff:192.0.2.1]"))
        self.assertIsNone(V.canonical_origin("https://[::1%lo]"))
        self.assertIsNone(V.canonical_origin("https://[gggg::1]"))
        # IPv4-compatible dotted quads (any valid position) match Kotlin after expand-and-compress.
        self.assertEqual("https://[::c000:201]:443", V.canonical_origin("https://[::192.0.2.1]"))
        self.assertEqual(V.canonical_origin("https://[::192.0.2.1]"), V.canonical_origin("https://[0:0:0:0:0:0:192.0.2.1]"))
        self.assertEqual("https://[::1]:443", V.canonical_origin("https://[::0.0.0.1]"))
        self.assertEqual(V.canonical_origin("https://[::0.0.0.1]"), V.canonical_origin("https://[0:0:0:0:0:0:0.0.0.1]"))
        self.assertEqual("https://[::ffff:192.0.2.1]:443", V.canonical_origin("https://[::ffff:192.0.2.1]"))
        self.assertEqual(V.canonical_origin("https://[::ffff:192.0.2.1]"), V.canonical_origin("https://[0:0:0:0:0:ffff:192.0.2.1]"))
        self.assertEqual("https://[2001:db8::c000:201]:443", V.canonical_origin("https://[2001:db8::192.0.2.1]"))
        self.assertIsNone(V.canonical_origin("https://[::ffff:192.0.2.999]"))
        self.assertIsNone(V.canonical_origin("https://[::192.0.2.999]"))
        self.assertNotEqual(V.canonical_origin("https://192.0.2.1"), V.canonical_origin("https://[::ffff:192.0.2.1]"))
        self.assertNotEqual(V.canonical_origin("http://192.0.2.1"), V.canonical_origin("http://[::ffff:192.0.2.1]"))

    def test_tab_and_del_in_a_header_value_are_skip_class(self):
        # A mutant that treated tab or U+007F as allowed text would miss this sentence (same pin as CardFetchTest).
        msg = 'elements[0].data.sources[0].headers["X-Example"]: the value contains a line break or other control character, so this source was skipped. Remove it.'
        base = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        for value in ("a\t1", "a\u007f1"):
            src = {"name": "usage", "url": "https://ha.example.com/x", "headers": {"X-Example": value}}
            raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(base, data={"sources": [src]})]}).encode()
            tree, errs = V.validate(raw, use_schema=False, ci=False, feature_level=V.FL_FETCH)
            self.assertEqual([], errs, repr(value))
            self.assertEqual([], V.warnings(tree, feature_level=V.FL_FETCH), repr(value))
            self.assertEqual([msg], V.ci_errors(tree, feature_level=V.FL_FETCH), repr(value))
            _, ci = V.validate(raw, use_schema=False, ci=True, feature_level=V.FL_FETCH)
            self.assertEqual([msg], ci, repr(value))

    def test_every_under_one_minute_is_a_warning_with_pragmas_sentence_never_an_error(self):
        # `warn_fetch_every_clamped` (#403). Same sentences and cases as CardFetchTest.everyUnderOneMinute...
        base = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        under = lambda i: f"elements[0].data.sources[{i}].every: is under 1 minute, so it's set to 1 minute. Use 1 minute or longer."

        def check(sources):
            raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(base, data={"sources": sources})]}).encode()
            tree, errs = V.validate(raw, use_schema=False, ci=True, feature_level=V.FL_FETCH)
            self.assertEqual([], errs)
            return V.warnings(tree, feature_level=V.FL_FETCH)

        s = lambda name, every=None, **kw: dict({"name": name, "url": f"https://ha.example.com/{name}"}, **({"every": every} if every else {}), **kw)
        self.assertEqual([under(0)], check([s("a", "PT30S")]))
        self.assertEqual([under(0)], check([s("a", "PT0S")]))
        self.assertEqual([under(0)], check([s("a", "PT59S")]))
        self.assertEqual([under(0)], check([s("a", "P0D")]))
        self.assertEqual([under(1)], check([s("a", "PT1M"), s("b", "PT59S"), s("c", "PT1H")]))
        for ok in ("PT1M", "PT60S", "PT5M", "PT1H", "P1D", "PT1M1S"):
            self.assertEqual([], check([s("a", ok)]), ok)
        self.assertEqual([], check([s("a")]))                     # no every: the default PT15M
        # A source that is skipped (here a raw Authorization header and bearer auth) gets only its skip fault (a CI error), not this warning.
        skipped = s("a", "PT30S", auth=[{"secret": "ha", "as": "bearer"}], headers={"authorization": "x"})
        raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}],
                          "elements": [dict(base, capabilities=[{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"]}], data={"sources": [skipped]})]}).encode()
        tree, errs = V.validate(raw, use_schema=False, ci=False, feature_level=V.FL_FETCH)
        self.assertEqual([], V.warnings(tree, feature_level=V.FL_FETCH))
        self.assertEqual(1, len(V.ci_errors(tree, feature_level=V.FL_FETCH)))

    def test_every_and_stale_after_are_capped_at_p30d_and_share_cases_with_kotlin(self):
        # #403 follow-up: larger than P30D, or an overflowing part, is the existing invalid-duration error (not saturated). Same cases as CardDurationCapTest.
        cases = json.loads((HERE / "testdata" / "durations.json").read_text())["cases"]
        self.assertGreater(len(cases), 20)
        for c in cases:
            self.assertEqual(c["ms"], V.Card.duration_ms(c["s"]), repr(c["s"]))
        base = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}

        def errs(every, stale="PT5M"):
            raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(base, data={
                "staleAfter": stale, "sources": [{"name": "a", "url": "https://ha.example.com/a", "every": every}]})]}).encode()
            tree, e = V.validate(raw, use_schema=False, ci=True, feature_level=V.FL_FETCH)
            if tree is not None:
                V.warnings(tree, feature_level=V.FL_FETCH)       # must not raise for any value
            return e

        for c in cases:
            s = c["s"]
            if not s.startswith("P") or s.strip() != s:
                continue
            if c["ms"] is not None:
                self.assertEqual([], errs(s), s)
                self.assertEqual([], errs("PT5M", s), s)
            else:
                self.assertEqual([f'elements[0].data.sources[0].every: "{s}" is not valid'], errs(s), s)
                self.assertEqual([f'elements[0].data.staleAfter: "{s}" is not valid'], errs("PT5M", s), s)
        self.assertEqual([], errs("P30D"))
        self.assertEqual(['elements[0].data.sources[0].every: "P30DT1S" is not valid'], errs("P30DT1S"))

    def test_cli_prints_the_every_clamp_as_a_warning_and_exits_zero(self):
        import tempfile
        card = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                "data": {"sources": [{"name": "a", "url": "https://ha.example.com/a", "every": "PT30S"}]},
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        with tempfile.TemporaryDirectory() as d:
            p = pathlib.Path(d) / "launcher.json"
            p.write_text(json.dumps({"schemaVersion": 1, "grid": {"columns": 4, "rows": 12}, "pages": [{"id": "home", "items": []}], "elements": [card]}))
            # The CLI's level is the shipped one (7), where a requires:7 card is read in full.
            code = ("import sys, pathlib; sys.path.insert(0, %r); import validate as V; sys.argv = ['validate.py', '--no-schema', %r]; V.main()" % (str(HERE), str(p)))
            r = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stdout + r.stderr)
            self.assertIn("warning: elements[0].data.sources[0].every: is under 1 minute, so it's set to 1 minute. Use 1 minute or longer.", r.stdout)
            self.assertNotIn("invalid", r.stdout)

    def test_query_names_are_decoded_like_the_phone(self):
        q = V.Card._query_names
        self.assertEqual({"appid"}, q("https://ha.example.com/x?app%69d=1"))
        self.assertEqual({"app-id", "b"}, q("https://ha.example.com/x?APP%2did=1&b=2"))
        self.assertEqual({"app%6", "app id"}, q("https://ha.example.com/x?app%6=1&app+id=2"))

    def test_no_message_repeats_a_value(self):
        self.at_fetch()
        marker = "zq9-marker-text"
        card = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"]}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        for src in ({"name": "a", "url": "https://ha.example.com/" + marker + "/{data:x}"},
                    {"name": "a", "url": "https://ha.example.com/x", "headers": {"X-A": "${secret:" + marker + "}"}},
                    {"name": "a", "url": "https://ha.example.com/x", "headers": {"X-A": marker * 100}},
                    {"name": "a", "url": "https://ha.example.com/x", "headers": {"X-A": marker + "\r\n"}}):
            doc = {"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(card, data={"sources": [src]})]}
            tree, errs = V.validate(json.dumps(doc).encode(), use_schema=False, ci=True)
            out = errs + (V.warnings(tree) if tree else []) + (V.ci_errors(tree) if tree else [])
            self.assertTrue(out)
            self.assertFalse([m for m in out if marker in m], out)


    def test_illegal_secret_names_use_the_nameless_sentence(self):
        self.at_fetch()
        nameless = "must be a secret name: lowercase letters, digits and hyphens, starting with a letter, up to 32 characters"
        card_base = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                     "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        for pasted in ("haEXTRA", "ha_PASTED_TOKEN", "eyJhbGciOiJIUzI1NiJ9", "Ghp_AbCdEf0123456789"):
            listed = dict(card_base, capabilities=[{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": [pasted]}],
                          data={"sources": [{"name": "usage", "url": "https://ha.example.com/x"}]})
            auth = dict(card_base, capabilities=[{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"]}],
                        data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "auth": [{"secret": pasted, "as": "bearer"}]}]})
            for doc in (listed, auth):
                _, errs = V.validate(json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [doc]}).encode(), use_schema=False)
                self.assertTrue(errs, pasted)
                self.assertTrue(all(e.endswith(nameless) for e in errs), (pasted, errs))
                self.assertFalse(any(pasted in e for e in errs), (pasted, errs))

    def test_percent_encoded_secret_ref_is_refused(self):
        self.at_fetch()
        url_msg = "elements[0].data.sources[0].url: the url must be a fixed address. Secrets go in auth, not in the url."
        hdr_msg = 'elements[0].data.sources[0].headers["X-Example"]: the value uses a template or secret, so this source was skipped. Use fixed text here, and put secrets in auth.'
        tap_msg = "elements[0].layouts.1x1[0].tap.url: a link can't use a secret."
        cap = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
               "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"]}],
               "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        for ref in ("%24%7Bsecret:ha", "%24%7bsecret:ha", "$%7Bsecret:ha", "%24{secret:ha"):
            src = {"name": "usage", "url": "https://ha.example.com/x?k=" + ref}
            doc = {"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(cap, data={"sources": [src]})]}
            self.assertEqual([url_msg], V.validate(json.dumps(doc).encode(), use_schema=False)[1], ref)
            src = {"name": "usage", "url": "https://ha.example.com/x", "headers": {"X-Example": ref}}
            _, herr = V.validate(json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [dict(cap, data={"sources": [src]})]}).encode(), use_schema=False, ci=True)
            self.assertEqual([hdr_msg], herr, ref)
            tap = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                   "capabilities": [{"kind": "ui.openUrl"}],
                   "layouts": {"1x1": [{"type": "button", "label": "Go", "tap": {"kind": "ui.openUrl", "url": "https://ha.example.com/?k=" + ref}}]}}
            self.assertEqual([tap_msg], V.validate(json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}], "elements": [tap]}).encode(), use_schema=False)[1], ref)

    def test_no_message_echoes_a_token_in_any_fetch_name_or_reference_field(self):
        self.at_fetch()
        token = "eyJhbGciOiJIUzI1NiJ9"
        pages = [{"id": "home", "items": []}]
        def pack(el):
            return json.dumps({"schemaVersion": 1, "pages": pages, "elements": [el]}).encode()
        base = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        fetch = {"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": ["ha"]}
        cases = [
            dict(base, capabilities=[{"kind": "net.fetch", "origins": ["https://ha.example.com"], "secrets": [token]}],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x"}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "auth": [{"secret": token, "as": "bearer"}]}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": token, "url": "https://ha.example.com/x"}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "auth": [{"secret": "ha", "as": "header", "name": token}]}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "auth": [{"secret": "ha", "as": "query", "name": token}]}]}),
            dict(base, capabilities=[{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "headers": {token: "x"}}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x?k=${secret:" + token + "}"}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x?k=%24%7Bsecret:" + token}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "headers": {"X-Example": "${secret:" + token + "}"}}]}),
            dict(base, capabilities=[fetch],
                 data={"sources": [{"name": "usage", "url": "https://ha.example.com/x", "headers": {"X-Example": "%24%7Bsecret:" + token}}]}),
            {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
             "capabilities": [{"kind": "ui.openUrl"}],
             "layouts": {"1x1": [{"type": "button", "label": "Go", "tap": {"kind": "ui.openUrl", "url": "https://ha.example.com/?k=${secret:" + token + "}"}}]}},
            {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 0, "w": 4, "h": 3,
             "capabilities": [{"kind": "ui.openUrl"}],
             "layouts": {"1x1": [{"type": "button", "label": "Go", "tap": {"kind": "ui.openUrl", "url": "https://ha.example.com/?k=%24%7Bsecret:" + token}}]}},
        ]
        out = []
        for el in cases:
            tree, errs = V.validate(pack(el), use_schema=False, ci=True)
            out.extend(errs)
            if tree:
                out.extend(V.warnings(tree))
                out.extend(V.ci_errors(tree))
        self.assertTrue(out)
        leaked = [m for m in out if token in m]
        self.assertFalse(leaked, leaked)


class AppWidgetLevel(unittest.TestCase):
    """#298 NW-1: appWidget is feature level 5 (level 3 retired); a level-4 app (v1.0.0) skips it and keeps its cells."""
    def test_level_matches_phone(self):
        kt = (ROOT / "app/src/main/java/dev/nasawa/configlauncher/config/Elements.kt").read_text()
        self.assertEqual(8, V.FEATURE_LEVEL)
        self.assertEqual(6, V.FL_CARDS_READOUT)
        self.assertEqual(7, V.FL_FETCH)
        self.assertEqual(8, V.FL_WIDGET_STACK)
        self.assertIn("const val FL_CARDS_READOUT = 6", kt)
        self.assertIn("const val FL_FETCH = 7", kt)
        self.assertIn("const val FL_WIDGET_STACK = 8", kt)
        self.assertIn("const val FEATURE_LEVEL = FL_WIDGET_STACK", kt)
        self.assertEqual(5, V.ELEMENT_TYPES["appWidget"].LEVEL)
        self.assertEqual(8, V.ELEMENT_TYPES["widgetStack"].LEVEL)
        self.assertEqual({"titleBar", "card", "appWidget", "widgetStack"}, set(V.ELEMENT_TYPES))

    def test_level_four_app_skips_and_reserves(self):
        raw = (FIX / "valid" / "appwidget-personal.json").read_bytes()
        old = V.FEATURE_LEVEL
        V.FEATURE_LEVEL = 4
        self.addCleanup(setattr, V, "FEATURE_LEVEL", old)
        tree, errs = V.validate(raw, use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(["elements[0] needs feature level 5, but this Reflow Launcher supports up to 4, so it was skipped. "
                          "It stays in the file. Update the app to show it."], V.warnings(tree))
        # Its cells stay reserved: an app placed there is B2 even though the widget is skipped.
        plain = json.loads(raw)
        plain["pages"][0]["items"].append({"id": "a-drop", "type": "app", "package": "com.android.settings", "x": 1, "y": 1})
        _, errs = V.validate(json.dumps(plain).encode(), use_schema=False)
        self.assertTrue(any("overlaps" in e for e in errs), errs)


class Format(unittest.TestCase):
    hand = ('{"pages":[{"items":[{"y":0,"x":1,"x-note":"hi","package":"a.b","type":"app","id":"a"}],"id":"home"}],'
            '"x-z":1.50,"schemaVersion":1,"revision":3,"unsorted":{"mode":"page"}}')

    def test_canonical_order_xkeys_last_lf_newline(self):
        tree, errs = V.validate(self.hand.encode(), use_schema=False)
        self.assertEqual([], errs)
        out = V.canonical(tree)
        self.assertEqual(out, """{
  "schemaVersion": 1,
  "revision": 3,
  "pages": [
    {
      "id": "home",
      "items": [
        {
          "id": "a",
          "type": "app",
          "package": "a.b",
          "x": 1,
          "y": 0,
          "x-note": "hi"
        }
      ]
    }
  ],
  "x-z": 1.50
}
""")

    def test_cli_format_is_idempotent_and_check_mode(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "launcher.json"
            f.write_text(self.hand)
            run = lambda *a: subprocess.run([sys.executable, str(HERE / "validate.py"), "--no-schema", *a, str(f)], capture_output=True, text=True)
            self.assertEqual(1, run("--format", "--check").returncode)
            self.assertEqual(0, run("--format").returncode)
            first = f.read_bytes()
            self.assertFalse(first.startswith(b"\xef\xbb\xbf"))
            self.assertTrue(first.endswith(b"}\n") and b"\r" not in first)
            self.assertEqual(0, run("--format", "--check").returncode)
            self.assertEqual(first, f.read_bytes())

    def test_invalid_file_is_never_rewritten(self):
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "launcher.json"
            f.write_text('{"schemaVersion":1,"pages":[]}')
            r = subprocess.run([sys.executable, str(HERE / "validate.py"), "--no-schema", "--format", str(f)], capture_output=True, text=True)
            self.assertEqual(1, r.returncode)
            self.assertIn(".pages: needs at least 1 entries", r.stdout)
            self.assertEqual('{"schemaVersion":1,"pages":[]}', f.read_text())


class SchemaId(unittest.TestCase):
    """#242: old GitHub and new reflowlauncher.com $schema both validate; round-trip preserves them."""
    OLD = "https://github.com/Nasawa/config-launcher/schema/launcher-config.v1.schema.json"
    NEW = "https://reflowlauncher.com/schema/launcher-config.v1.schema.json"

    def _doc(self, schema):
        return json.dumps({"$schema": schema, "schemaVersion": 1, "pages": [{"id": "home", "items": []}]}).encode()

    def test_old_github_url_loads_clean(self):
        tree, errs = V.validate(self._doc(self.OLD), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(self.OLD, tree["$schema"])

    def test_new_reflow_url_loads_clean(self):
        tree, errs = V.validate(self._doc(self.NEW), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(self.NEW, tree["$schema"])

    def test_round_trip_preserves_old(self):
        tree, errs = V.validate(self._doc(self.OLD), use_schema=False)
        self.assertEqual([], errs)
        out = V.canonical(tree)
        self.assertIn(self.OLD, out)
        self.assertNotIn(self.NEW, out)
        tree2, errs2 = V.validate(out.encode(), use_schema=False)
        self.assertEqual([], errs2)
        self.assertEqual(self.OLD, tree2["$schema"])

    def test_round_trip_preserves_new(self):
        tree, errs = V.validate(self._doc(self.NEW), use_schema=False)
        self.assertEqual([], errs)
        out = V.canonical(tree)
        self.assertIn(self.NEW, out)
        tree2, errs2 = V.validate(out.encode(), use_schema=False)
        self.assertEqual([], errs2)
        self.assertEqual(self.NEW, tree2["$schema"])


class CardReadout(unittest.TestCase):
    """#360 RW-1: M1 readout keys; Kotlin and validate.py agree on every message."""
    def _doc(self, card):
        return {"schemaVersion": 1, "grid": {"columns": 4, "rows": 12}, "pages": [{"id": "home", "items": []}], "elements": [card]}

    def _raw(self, card):
        return json.dumps(self._doc(card)).encode()

    def test_examples_validate(self):
        for name in ("card-status.json", "card-usage.json"):
            raw = (FIX / "valid" / name).read_bytes()
            tree, errs = V.validate(raw, use_schema=False)
            self.assertEqual([], errs, name)
            self.assertEqual([], V.warnings(tree), name)

    def test_new_keys_need_level(self):
        card = {"id": "w-1", "type": "card", "requires": 4, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "header": False, "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        _, errs = V.validate(self._raw(card), use_schema=False)
        self.assertIn("elements[0].requires: a card that uses readout keys needs feature level 6 or higher", errs)

    def test_level_five_app_skips_readout_card(self):
        raw = (FIX / "valid" / "card-usage.json").read_bytes()
        old = V.FEATURE_LEVEL
        V.FEATURE_LEVEL = 5
        self.addCleanup(setattr, V, "FEATURE_LEVEL", old)
        tree, errs = V.validate(raw, use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(["elements[0] needs feature level 6, but this Reflow Launcher supports up to 5, so it was skipped. "
                          "It stays in the file. Update the app to show it."], V.warnings(tree))

    def test_header_false_openurl_warning(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "header": False, "capabilities": [{"kind": "ui.openUrl"}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(['elements[0].header: false is ignored because this card opens links or needs your OK, so the header is shown.'], V.warnings(tree))

    def test_header_false_net_fetch_warning(self):
        # #368 RW-8: a net.fetch card shows its header, the same sentence as ui.openUrl; Kotlin's Card.honorsHeaderFalse agrees.
        card = {"id": "w-1", "type": "card", "requires": 7, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "header": False, "capabilities": [{"kind": "net.fetch", "origins": ["https://ha.example.com"]}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False, feature_level=V.FL_FETCH)
        self.assertEqual([], errs)
        self.assertEqual(['elements[0].header: false is ignored because this card opens links or needs your OK, so the header is shown.'],
                         V.warnings(tree, feature_level=V.FL_FETCH))
        self.assertFalse(V.Card.honors_header_false(tree["elements"][0]))
        file_only = dict(card, requires=6, capabilities=[{"kind": "data.file"}])
        tree, errs = V.validate(self._raw(file_only), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual([], V.warnings(tree))
        self.assertTrue(V.Card.honors_header_false(tree["elements"][0]))

    def test_header_false_surface_none_warning(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "header": False, "surface": "none", "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(['elements[0].surface: "none" can\'t be used with header: false, so the default card surface was used.'], V.warnings(tree))

    def test_secret_url_and_data_link(self):
        base = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "capabilities": [{"kind": "ui.openUrl"}]}
        ok = {**base, "layouts": {"1x1": [{"type": "text", "text": "go", "tap": {"kind": "ui.openUrl", "url": "{data:blog.url}"}}]}}
        _, errs = V.validate(self._raw(ok), use_schema=False)
        self.assertEqual([], errs)
        bad = {**base, "layouts": {"1x1": [{"type": "text", "text": "go", "tap": {"kind": "ui.openUrl", "url": "https://example.com/${secret:ha}"}}]}}
        _, errs = V.validate(self._raw(bad), use_schema=False)
        self.assertIn("elements[0].layouts.1x1[0].tap.url: a link can't use a secret.", errs)
        brace = {**base, "layouts": {"1x1": [{"type": "text", "text": "go", "tap": {"kind": "ui.openUrl", "url": "https://example.com/{secret:ha}"}}]}}
        _, errs = V.validate(self._raw(brace), use_schema=False)
        self.assertIn("elements[0].layouts.1x1[0].tap.url: a link can't use a secret.", errs)

    def test_from_75_accepted(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layouts": {"1x1": [{"type": "progress", "value": 79, "max": 100,
                                     "thresholds": [{"from": 0, "tone": "accent"}, {"from": 75, "tone": "warn"}]}]}}
        _, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)

    def test_width_offset_count_warning_sentences(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layers": [{"kind": "picture", "src": "a.webp", "fit": "cover", "width": 2,
                            "offset": {"x": -0.4, "y": 0.3}}, {"kind": "content"}],
                "layouts": {"1x1": [{"type": "progress", "value": 0.5, "style": "ticks", "count": 200, "segments": 8}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        ws = V.warnings(tree)
        self.assertIn('elements[0].layers[0].width is ignored unless fit is "fixed", so the picture is sized with "cover". Set fit to "fixed" to use width, or drop width.', ws)
        self.assertIn("elements[0].layers[0].offset.x: -0.4 is outside -0.25 to 0.25, so it was set to -0.25. Use a value in that range.", ws)
        self.assertIn("elements[0].layers[0].offset.y: 0.3 is outside -0.25 to 0.25, so it was set to 0.25. Use a value in that range.", ws)
        self.assertIn("elements[0].layouts.1x1[0].count: 200 is outside 10 to 120, so it was set to 120. A ticks bar can have at most 120 ticks.", ws)
        self.assertIn('elements[0].layouts.1x1[0].segments is ignored when style is "ticks", so the bar uses ticks. Drop segments, or drop style to use a segmented bar.', ws)
        wide = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layers": [{"kind": "picture", "src": "a.webp", "fit": "fixed", "width": 2, "scrim": "none"},
                           {"kind": "content"}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(wide), use_schema=False)
        self.assertEqual([], errs)
        self.assertIn("elements[0].layers[0].width: 2 is outside 0.1 to 1.5, so it was set to 1.5. Use a value in that range.", V.warnings(tree))
        contain = {**wide, "layers": [{"kind": "picture", "src": "a.webp", "fit": "contain", "width": 0.4, "scrim": "none"}, {"kind": "content"}]}
        tree, errs = V.validate(self._raw(contain), use_schema=False)
        self.assertEqual([], errs)
        self.assertIn('elements[0].layers[0].width is ignored unless fit is "fixed", so the picture is sized with "contain". Set fit to "fixed" to use width, or drop width.', V.warnings(tree))
        low = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
               "layouts": {"1x1": [{"type": "progress", "value": 0.5, "style": "ticks", "count": 5}]}}
        tree, errs = V.validate(self._raw(low), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(["elements[0].layouts.1x1[0].count: 5 is outside 10 to 120, so it was set to 10. A ticks bar needs at least 10 ticks."], V.warnings(tree))
        ignored = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                   "layouts": {"1x1": [{"type": "progress", "value": 0.5, "count": 40}]}}
        tree, errs = V.validate(self._raw(ignored), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(['elements[0].layouts.1x1[0].count is ignored unless style is "ticks", so the tick count isn\'t used. Set style to "ticks" to use count, or drop count.'], V.warnings(tree))
        above = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                 "layers": [{"kind": "content"}, {"kind": "picture", "src": "over.webp", "opacity": 0.9}],
                 "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(above), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(["elements[0].layers[1].opacity is above 0.6 on a layer above content, so it's shown at 0.6 to keep text readable. Use 0.6 or less, or move the layer under the content."], V.warnings(tree))

    def test_max_lines_warning_sentences(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layouts": {"2x2": [{"type": "text", "text": "a"}, {"type": "text", "text": "b", "maxLines": 9}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(
            ["elements[0].layouts.2x2[1].maxLines: 9 is outside 1 to 6, so it was set to 6. Use a value in that range."],
            V.warnings(tree),
        )
        card["layouts"] = {"2x2": [{"type": "text", "text": "a"}, {"type": "text", "text": "b", "maxLines": 0}]}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(
            ["elements[0].layouts.2x2[1].maxLines: 0 is outside 1 to 6, so it was set to 1. Use a value in that range."],
            V.warnings(tree),
        )
        card["layouts"] = {"2x2": [{"type": "text", "text": "a"}, {"type": "text", "text": "b", "maxLines": -2}]}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(
            ["elements[0].layouts.2x2[1].maxLines: -2 is outside 1 to 6, so it was set to 1. Use a value in that range."],
            V.warnings(tree),
        )
        for n in (1, 6):
            card["layouts"] = {"1x1": [{"type": "text", "text": "a", "maxLines": n}]}
            tree, errs = V.validate(self._raw(card), use_schema=False)
            self.assertEqual([], errs)
            self.assertTrue(all("maxLines" not in w for w in V.warnings(tree)), V.warnings(tree))


    def test_unknown_icon_warning_sentences(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "capabilities": [{"kind": "ui.reload"}],
                "layouts": {"2x2": [{"type": "button", "label": "Go", "icon": "refesh", "tap": {"kind": "ui.reload"}}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(
            ['elements[0].layouts.2x2[0].icon: "refesh" isn\'t a built-in icon, so a ring is shown. Use one of the names listed in ux.md §17.14.'],
            V.warnings(tree),
        )
        card["capabilities"] = []
        card["layouts"] = {"2x2": [{"type": "icon", "name": "refesh"}]}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual(
            ['elements[0].layouts.2x2[0].name: "refesh" isn\'t a built-in icon, so a ring is shown. Use one of the names listed in ux.md §17.14.'],
            V.warnings(tree),
        )
        card["layouts"] = {"2x2": [{"type": "icon", "name": "refresh"}]}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertTrue(all("built-in icon" not in w for w in V.warnings(tree)), V.warnings(tree))

    def test_default_scrim_uses_real_index(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layers": [{"kind": "picture", "src": "photo.webp"}, {"kind": "content"}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual([
            'elements[0].layers[0]: a picture is right under content, so a default scrim was added to keep text readable. Set this layer\'s scrim to choose it, or "none" to turn it off.'
        ], V.warnings(tree))
        not_under = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                     "layers": [{"kind": "picture", "src": "a.webp"}, {"kind": "picture", "src": "b.webp", "scrim": "auto"}, {"kind": "content"}],
                     "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(not_under), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual([
            'elements[0].layers[1]: a picture is right under content, so a default scrim was added to keep text readable. Set this layer\'s scrim to choose it, or "none" to turn it off.'
        ], V.warnings(tree))

    def test_extra_layers_and_above_content_opacity(self):
        layers = [{"kind": "picture", "src": f"p{i}.webp"} for i in range(1, 6)] + [{"kind": "content"}]
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layers": layers, "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(card), use_schema=False)
        self.assertEqual([], errs)
        ws = V.warnings(tree)
        self.assertEqual("elements[0].layers: has 6 layers, so the last 2 were skipped. A card can have at most 4.", ws[0])
        self.assertIn(
            'elements[0].layers[3]: a picture is right under content, so a default scrim was added to keep text readable. Set this layer\'s scrim to choose it, or "none" to turn it off.',
            ws,
        )
        above = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                 "layers": [{"kind": "content"}, {"kind": "picture", "src": "over.webp", "opacity": 0.9}],
                 "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(above), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual([
            "elements[0].layers[1].opacity is above 0.6 on a layer above content, so it's shown at 0.6 to keep text readable. Use 0.6 or less, or move the layer under the content."
        ], V.warnings(tree))
        above_ok = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                    "layers": [{"kind": "content"}, {"kind": "picture", "src": "over.webp", "opacity": 0.5}],
                    "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        tree, errs = V.validate(self._raw(above_ok), use_schema=False)
        self.assertEqual([], errs)
        self.assertEqual([], V.warnings(tree))

    def test_nested_light_dark_color_is_rejected(self):
        raw = json.dumps({"schemaVersion": 1, "pages": [{"id": "home", "items": []}],
                          "elements": [{"id": "t-main", "type": "titleBar",
                                        "style": {"color": {"light": {"light": "primary", "dark": "dark"}, "dark": "dark"},
                                                  "backdrop": "scrim"}}]}).encode()
        _, errs = V.validate(raw, use_schema=False)
        self.assertIn("elements[0].style.color.light must be #RRGGBB or one of light, dark, onWallpaper, primary, secondary, onSurface, surface.", errs)

    def test_missing_file_sentences(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layers": [{"kind": "picture", "src": "status-ok.webp", "default": "status-idle.webp", "scrim": "none"}, {"kind": "content"}],
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        ws = V.Card.load_warnings(card, "elements[0]", files=set())
        self.assertEqual([
            'elements[0].layers[0].src: "status-ok.webp" isn\'t in this card\'s pictures folder, so the layer was skipped.',
            'elements[0].layers[0].default: "status-idle.webp" isn\'t in this card\'s pictures folder, so the default picture was skipped.',
        ], ws)

class Formatters(unittest.TestCase):
    """#361 RW-4: Bindings and Thresholds match the Kotlin strings."""

    def setUp(self):
        from datetime import datetime
        from zoneinfo import ZoneInfo
        self.zone = ZoneInfo("America/Denver")
        self.now = datetime.fromisoformat("2026-11-28T16:38:00+00:00")
        self.env = {
            "now": self.now,
            "zone": self.zone,
            "locale": "en_US",
            "is24Hour": False,
            "data": {
                "ctx": V.Num("79.43"),
                "started_at": "2026-11-28T07:35:00-07:00",
                "state": "idle",
                "updatedAt": "2026-11-28T09:33:00-07:00",
                "blank": "",
            },
            "fetch": {},
            "batteryPercent": 80,
            "charging": False,
            "full": False,
            "nextAlarm": datetime.fromisoformat("2026-11-28T18:00:00+00:00"),
        }

    def text(self, s, env=None):
        return V.Bindings.expand(s, env or self.env)["text"]

    def value(self, s, env=None):
        return V.Bindings.expand(s, env or self.env)

    def test_round_default_n_is_zero(self):
        self.assertEqual("79", self.text("{data:ctx|round}"))
        self.assertEqual("79.4", self.text("{data:ctx|round:1}"))
        self.assertEqual("—", self.text("{data:missing|round}"))

    def test_two_formatters_left_to_right(self):
        self.assertEqual("79", self.text("{data:ctx|round:1|round}"))
        self.assertEqual("1m 19s", self.text("{data:ctx|round|duration}"))

    def test_since_and_duration(self):
        self.assertEqual("9h 3m", V.Bindings.format_duration(9 * 3600 + 3 * 60))
        self.assertEqual("2h 3m", self.text("{data:started_at|since}"))
        # #415: a timestamp later than the injected clock is 0s, not a negative age. format_duration itself still prints a minus.
        from datetime import datetime
        early = dict(self.env, now=datetime.fromisoformat("2026-11-28T14:34:35+00:00"))  # 25s before started_at
        self.assertEqual("0s", self.text("{data:started_at|since}", early))
        equal = dict(self.env, now=datetime.fromisoformat("2026-11-28T14:35:00+00:00"))
        self.assertEqual("0s", self.text("{data:started_at|since}", equal))
        fetched = dict(self.env, fetch={"status": {"last_updated": "2026-11-28T09:38:25-07:00"}})
        self.assertEqual("0s", self.text("{fetch:status.last_updated|since}", fetched))
        # #417 / Grace #416: a large future skew is also 0s (the zero clamp, not a minus).
        year = dict(self.env, now=datetime.fromisoformat("2025-11-28T14:35:00+00:00"))
        self.assertEqual("0s", self.text("{data:started_at|since}", year))
        self.assertEqual("-1h", V.Bindings.format_duration(-3600))

    def test_missing_versus_empty_versus_default(self):
        missing = self.value("{data:missing}")
        self.assertEqual("—", missing["text"])
        self.assertFalse(missing["empty"])
        self.assertEqual("offline", self.value("{data:missing|default:offline}")["text"])
        empty = self.value("{data:blank}")
        self.assertEqual("", empty["text"])
        self.assertTrue(empty["empty"])
        empty_def = self.value("{data:blank|default:offline}")
        self.assertTrue(empty_def["empty"])

    def test_battery_and_relative(self):
        self.assertEqual("80", self.text("{battery}"))
        self.assertEqual("0.8", self.text("{batteryFraction}"))
        self.assertEqual("5 minutes ago", self.text("{relative}"))
        env = dict(self.env)
        env["data"] = dict(self.env["data"])
        env["data"]["updatedAt"] = "2026-11-28T09:37:30-07:00"
        self.assertEqual("just now", self.text("{relative}", env))
        env["data"]["updatedAt"] = "2026-11-28T09:37:00-07:00"
        self.assertEqual("1 minute ago", self.text("{relative}", env))
        env["data"]["updatedAt"] = "2026-11-28T08:38:00-07:00"
        self.assertEqual("1 hour ago", self.text("{relative}", env))
        env["data"]["updatedAt"] = "2026-11-27T09:38:00-07:00"
        self.assertEqual("1 day ago", self.text("{relative}", env))
        env["data"]["updatedAt"] = "2026-11-28T09:39:00-07:00"
        self.assertEqual("1 minute from now", self.text("{relative}", env))

    def test_battery_state_words_and_empty_ambient_default(self):
        self.assertEqual("", self.value("{batteryState}")["text"])
        self.assertTrue(self.value("{batteryState}")["empty"])
        self.assertEqual("not charging", self.text("{batteryState|default:not charging}"))
        env = dict(self.env, charging=True)
        self.assertEqual("charging", self.text("{batteryState}", env))
        self.assertEqual("charging", self.text("{batteryState|default:not charging}", env))
        env = dict(self.env, batteryPercent=15)
        self.assertEqual("low", self.text("{batteryState}", env))
        env = dict(self.env, batteryPercent=100, charging=True, full=True)
        self.assertEqual("full", self.text("{batteryState}", env))
        env = dict(self.env, nextAlarm=None)
        self.assertEqual("No alarm set", self.text("{nextAlarm|default:No alarm set}", env))
        self.assertEqual("80 percent", self.text("{battery} percent, {batteryState}"))
        self.assertEqual("80 percent.", self.text("{battery} percent."))
        env = dict(self.env, plugged=True)
        self.assertEqual("not charging", self.text("{batteryState}", env))
        self.assertEqual("80 percent, not charging", self.text("{battery} percent, {batteryState}", env))
        env = dict(self.env, batteryPercent=15)
        self.assertEqual("15 percent, low", self.text("{battery} percent, {batteryState}", env))
        self.assertEqual("80 percent, not charging", self.text("{battery} percent, {batteryState|default:not charging}"))
        # Optional parts in a comma list drop empty tokens without leaving a trailing or doubled comma.
        env = dict(self.env, nextAlarm=None)
        self.assertEqual(self.text("{time}", env) + ", " + self.text("{date}", env),
                         self.text("{time}, {date}, {nextAlarm}, {batteryState}", env))
        env = dict(self.env, charging=True, nextAlarm=None)
        self.assertEqual(self.text("{time}", env) + ", " + self.text("{date}", env) + ", charging",
                         self.text("{time}, {date}, {nextAlarm}, {batteryState}", env))

    def test_expand_keeps_literal_only_text_and_separators_except_before_an_empty_token(self):
        for lit in ("...", ".", ",", ":", ";", " "):
            v = self.value(lit)
            self.assertEqual(lit, v["text"])
            self.assertFalse(v["empty"])
        self.assertEqual("idle, ", self.text("{data:state}, "))
        self.assertEqual("idle..webp", self.text("{data:state}.{data:blank}.webp"))
        self.assertEqual("a..webp", self.text("a.{data:blank}.webp"))
        self.assertEqual("idle, , rest", self.text("{data:state}, {data:blank}, rest"))
        self.assertEqual("..webp", self.text("{data:blank}.{data:blank}.webp"))
        env = dict(self.env, nextAlarm=None, charging=True)
        self.assertEqual("charging", self.text("{nextAlarm}, {batteryState}", env))
        self.assertEqual("charging, ", self.text("{nextAlarm}, {batteryState}, ", env))
        self.assertTrue(self.value("{nextAlarm}, ", env)["empty"])

    def test_time_12_and_24(self):
        self.assertEqual("9:38 AM", self.text("{time}"))
        env = dict(self.env, is24Hour=True)
        self.assertEqual("9:38", self.text("{time}", env))
        self.assertEqual("09:38", self.text("{time:HH:mm}", env))

    def test_threshold_74_75_76(self):
        entries = [(0, "accent"), (75, "warn"), (90, "error")]
        self.assertEqual("accent", V.Thresholds.tone(74, entries))
        self.assertEqual("warn", V.Thresholds.tone(75, entries))
        self.assertEqual("warn", V.Thresholds.tone(76, entries))
        self.assertEqual("accent", V.Thresholds.tick_tone(74, 100, entries))
        self.assertEqual("warn", V.Thresholds.tick_tone(75, 100, entries))
        self.assertEqual("warn", V.Thresholds.tick_tone(76, 100, entries))

    def test_load_errors_and_as_of(self):
        card = {"id": "w-1", "type": "card", "requires": 6, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "layouts": {"1x1": [{"type": "text", "text": "{foo}"}]}}
        doc = {"schemaVersion": 1, "grid": {"columns": 4, "rows": 12},
               "pages": [{"id": "home", "items": []}], "elements": [card]}
        _, errs = V.validate(json.dumps(doc).encode(), use_schema=False)
        self.assertTrue(any(e.startswith("elements[0].layouts.1x1[0].text: unknown token {foo}") for e in errs), errs)
        card2 = dict(card)
        card2["layouts"] = {"1x1": [{"type": "text", "text": "hi"}]}
        card2["data"] = {"asOf": "bad path!"}
        _, errs = V.validate(json.dumps({**doc, "elements": [card2]}).encode(), use_schema=False)
        self.assertTrue(any(e.startswith('elements[0].data.asOf: "bad path!" isn\'t a data path') for e in errs), errs)


        self.assertEqual(
            "elements[0].text: the number after round in {data:ctx|round:11} isn't a whole number from 0 to 10, so the last working layout is shown. Write {…|round} or {…|round:1}.",
            V.Bindings.check("{data:ctx|round:11}", "elements[0].text"),
        )
        self.assertEqual(
            "elements[0].text: {relative:bad path!} isn't a data path, so the last working layout is shown. Write {relative} or {relative:updatedAt}.",
            V.Bindings.check("{relative:bad path!}", "elements[0].text"),
        )
        self.assertEqual(
            "elements[0].text: {battery:foo} doesn't take a path, so the last working layout is shown. Write {battery}.",
            V.Bindings.check("{battery:foo}", "elements[0].text"),
        )
        self.assertEqual(
            'elements[0].layers[0].src: "{time}" isn\'t allowed in a picture file name, so the last working layout is shown. Use {data:…} or {fetch:…}.',
            V.Bindings.check_file_token("time", "elements[0].layers[0].src"),
        )
        self.assertEqual(
            "elements[0].layers[0].src: {data:state|round} has a formatter, so the last working layout is shown. Use a bare {data:…} or {fetch:…} in a picture file name.",
            V.Bindings.check_file_token("data:state|round", "elements[0].layers[0].src"),
        )

    def test_as_of_is_a_readout_key(self):
        card = {"id": "w-1", "type": "card", "requires": 4, "page": "home", "x": 0, "y": 1, "w": 2, "h": 2,
                "data": {"asOf": "last_updated"},
                "layouts": {"1x1": [{"type": "text", "text": "hi"}]}}
        doc = {"schemaVersion": 1, "grid": {"columns": 4, "rows": 12},
               "pages": [{"id": "home", "items": []}], "elements": [card]}
        _, errs = V.validate(json.dumps(doc).encode(), use_schema=False)
        self.assertIn("elements[0].requires: a card that uses readout keys needs feature level 6 or higher", errs)

    def test_non_finite_round_is_missing(self):
        env = dict(self.env)
        env["data"] = dict(self.env["data"])
        env["data"]["nan"] = "NaN"
        env["data"]["inf"] = "Infinity"
        env["data"]["ninf"] = "-Infinity"
        self.assertEqual("—", self.text("{data:nan|round}", env))
        self.assertEqual("—", self.text("{data:inf|round}", env))
        self.assertEqual("—", self.text("{data:ninf|round}", env))
        self.assertEqual("—", self.text("{data:nan|duration}", env))

    def test_round_arg_must_be_strict_digits(self):
        def msg(tok):
            return (
                f"elements[0].text: the number after round in {tok} isn't a whole number from 0 to 10, "
                "so the last working layout is shown. Write {…|round} or {…|round:1}."
            )
        self.assertEqual(msg("{data:ctx|round:01}"), V.Bindings.check("{data:ctx|round:01}", "elements[0].text"))
        self.assertEqual(msg("{data:ctx|round:+1}"), V.Bindings.check("{data:ctx|round:+1}", "elements[0].text"))
        self.assertEqual(msg("{data:ctx|round:-1}"), V.Bindings.check("{data:ctx|round:-1}", "elements[0].text"))
        self.assertEqual(msg("{data:ctx|round:00}"), V.Bindings.check("{data:ctx|round:00}", "elements[0].text"))
        self.assertIsNone(V.Bindings.check("{data:ctx|round:0}", "elements[0].text"))
        self.assertIsNone(V.Bindings.check("{data:ctx|round:10}", "elements[0].text"))
        self.assertIsNone(V.Bindings.check("{data:ctx|round}", "elements[0].text"))

    def test_default_date_follows_locale_medium(self):
        # Title-bar grammar: DateTimeFormatter.ofLocalizedDate(MEDIUM). US stays MMM d, yyyy.
        self.assertEqual("Nov 28, 2026", self.text("{date}"))
        env = dict(self.env, locale="de_DE")
        self.assertEqual("28.11.2026", self.text("{date}", env))


class AgentKitDocs(unittest.TestCase):
    """RW-6 (#365): every JSON snippet in the agent kit validates, and the kit says what the spec says."""
    FILES = ("templates/config-folder/AGENTS.md", "skills/reflow-launcher/SKILL.md")
    FENCE = re.compile(r"```json\n(.*?)\n```", re.S)

    def snippets(self, rel):
        return [json.loads(m.group(1)) for m in self.FENCE.finditer((ROOT / rel).read_text())]

    @classmethod
    def default_grid(cls):
        """The app's default grid, from `Grid`'s parameter defaults in LauncherConfig.kt."""
        src = (ROOT / "app/src/main/java/dev/nasawa/configlauncher/model/LauncherConfig.kt").read_text()
        m = re.search(r"data class Grid\(val columns: Int = (\d+), val rows: Int = (\d+)\)", src)
        assert m, "Grid defaults not found in LauncherConfig.kt"
        return {"columns": int(m.group(1)), "rows": int(m.group(2))}

    @classmethod
    def wrap(cls, card, grid=None):
        grid = grid or cls.default_grid()
        page = card.get("page", "home")
        return json.dumps({"schemaVersion": 1, "revision": 1, "grid": grid,
                           "pages": [{"id": page, "items": []}], "elements": [card]}).encode()

    @staticmethod
    def data_paths(card):
        return re.findall(r"\{data:([^}|]+)", json.dumps(card))

    @staticmethod
    def has_path(data, path):
        cur = data
        for part in path.split("."):
            if not isinstance(cur, dict) or part not in cur:
                return False
            cur = cur[part]
        return True

    def test_every_card_snippet_validates_and_its_data_file_has_every_path(self):
        seen = 0
        for rel in self.FILES:
            waiting = None
            for s in self.snippets(rel):
                if s.get("type") == "card":
                    seen += 1
                    _, errs = V.validate(self.wrap(s))
                    self.assertEqual([], errs, f"{rel} {s['id']}")
                    # #370: a card the phone fetches for (net.fetch / data.sources) needs level 7; a data-file card stays at 6.
                    fetches = "net.fetch" in json.dumps(s) or "sources" in s.get("data", {})
                    self.assertEqual(7 if fetches else 6, s["requires"], f"{rel} {s['id']}")
                    self.assertEqual(V.FL_FETCH if fetches else V.FL_CARDS_READOUT, s["requires"])
                    waiting = s if self.data_paths(s) else None
                elif "updatedAt" in s:
                    datetime_ok = re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d[+-]\d\d:\d\d", s["updatedAt"])
                    self.assertTrue(datetime_ok, rel)
                    self.assertIsNotNone(waiting, f"{rel}: a data file with no card before it")
                    for path in self.data_paths(waiting):
                        self.assertTrue(self.has_path(s, path), f"{rel} {waiting['id']}: {{data:{path}}} is not in its data file")
                    waiting = None
            self.assertIsNone(waiting, f"{rel}: a card with data tokens and no data file after it")
        self.assertEqual(7, seen)  # AGENTS.md: 2 (data file, fetch); SKILL.md: 2 examples + 2 recipes + the Home Assistant card

    def test_the_two_worked_examples_are_the_valid_fixtures(self):
        cards = {s["id"]: s for s in self.snippets(self.FILES[1]) if s.get("type") == "card"}
        for card_id, fixture in (("w-status", "card-status.json"), ("w-usage", "card-usage.json")):
            fx = json.loads((FIX / "valid" / fixture).read_text())["elements"][0]
            self.assertEqual(fx, cards[card_id], card_id)

    def test_snippets_use_placeholder_hosts_only(self):
        for rel in self.FILES:
            for m in self.FENCE.finditer((ROOT / rel).read_text()):
                for host in re.findall(r"https?://([^/\"\s]+)", m.group(1)):
                    self.assertTrue(host == "example.com" or host.endswith(".example.com"), f"{rel}: {host}")

    def test_skill_cards_fit_the_default_grid_together_without_overlapping(self):
        cards = [s for s in self.snippets(self.FILES[1]) if s.get("type") == "card"]
        self.assertGreaterEqual(len(cards), 4)
        grid = self.default_grid()
        self.assertEqual({"columns": 4, "rows": 5}, grid)
        pages = {}
        for c in cards:
            page = c.get("page", "home")
            pages.setdefault(page, {"id": page, "items": []})
        doc = {"schemaVersion": 1, "revision": 1, "grid": grid, "pages": list(pages.values()), "elements": cards}
        _, errs = V.validate(json.dumps(doc).encode())
        self.assertEqual([], errs, errs)

    def test_the_kit_carries_the_write_rule_the_files_the_ha_advice_and_the_readme_line(self):
        agents, skill = ((ROOT / f).read_text() for f in self.FILES)
        for text in (agents, skill):
            self.assertIn("temp-then-rename", text)
            self.assertIn(".configlauncher/widgets-data/<card id>.json", text)
            self.assertIn(".configlauncher/widgets-data/<card id>/", text)
            self.assertIn("non-admin", text)
            self.assertIn("x-", text)
            self.assertIn("Create `.configlauncher/widgets-data/` first", text)
            self.assertIn("Write the data file before the card", text)
            self.assertIn("files you add (the phone doesn't create them)", text)
            self.assertNotIn("Cards only show in debug builds", text)  # #378: cards show in every build
            self.assertNotIn("Cards arrive in a later version", text)
        self.assertIn('"auth": [ { "secret": "ha", "as": "bearer" } ]', skill)
        self.assertIn("Settings, People, add a non-admin user", skill)
        # #370: the kit explains fetching, and no longer says it can't (the old copy said "this version can't fetch" and "the validator rejects").
        for text in (agents, skill):
            for word in ("net.fetch", "data.sources", "auth", "secrets.import.json", "Allow", ".gitignore"):
                self.assertIn(word, text)
            self.assertNotIn("can't fetch", text)
            self.assertNotIn("validator rejects", text)
            self.assertNotIn("needs a later version", text)
            self.assertNotIn("Home Assistant card needs a later", text)
        # #370 review: the limits an agent can't see from the schema.
        for needle in ("60 times an hour per origin", "at most one per 5 seconds", "`PT15M`", "`P30D`", "JSON object", "self-signed",
                       "2× the smallest `every`", "at most 3 hops", "a secret is dropped on a hop to another origin"):
            self.assertIn(needle, agents, needle)
        self.assertNotIn("default `PT30M`)", agents)
        self.assertNotIn("(use 6; don't guess", agents)
        for text in (agents, skill):
            self.assertNotIn('"text": "{relative}" } ] }\n}\n```\n\n## Limits', text)
            self.assertIn("{fetch:status.last_updated|since}", text) if "w-ha" in text else None
        self.assertIn("anything inside `.configlauncher/` except `widgets-data/`", agents)
        self.assertIn("create the array if the file doesn't have one", agents)
        self.assertIn("Do commit `.configlauncher/widgets-data/`", (ROOT / "README.md").read_text())


class StandaloneValidate(unittest.TestCase):
    """AGENTS.md tells agents to download scripts/validate.py on its own."""

    def test_downloaded_script_does_not_crash_when_jsonschema_is_installed_but_the_schema_file_is_missing(self):
        doc = '{"schemaVersion": 1, "pages": [{"id": "home", "items": []}]}\n'
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            (d / "validate.py").write_bytes((HERE / "validate.py").read_bytes())
            (d / "launcher.json").write_text(doc)
            r = subprocess.run([sys.executable, str(d / "validate.py"), str(d / "launcher.json")],
                               cwd=d, capture_output=True, text=True)
            self.assertNotIn("FileNotFoundError", r.stdout + r.stderr)
            self.assertNotIn("Traceback", r.stdout + r.stderr)
            self.assertEqual(0, r.returncode, r.stdout + r.stderr)
            self.assertIn("valid", r.stdout)
            try:
                import jsonschema  # noqa: F401
                self.assertIn("schema file not found", r.stderr)
            except ImportError:
                pass
        # The same path through the imported module, with SCHEMA forced missing.
        old = V.SCHEMA
        try:
            V.SCHEMA = pathlib.Path("/no/such/schema/launcher-config.v1.schema.json")
            self.assertFalse(V.SCHEMA.is_file())
            self.assertIsNone(V.schema_errors({"schemaVersion": 1, "pages": [{"id": "home", "items": []}]}))
            tree, errs = V.validate(doc.encode(), use_schema=True)
            self.assertEqual([], errs)
            self.assertIsNotNone(tree)
        finally:
            V.SCHEMA = old

class CellCapDeprecated(unittest.TestCase):
    """#466: the layout-overrides `cellCap` is deprecated: accepted and ignored, whatever its value."""
    plain = '{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}]}'

    def _with(self, v):
        return (self.plain[:-1] + ',"cellCap":' + v + '}').encode()

    def test_cellcap_accepted_whatever_its_value(self):
        for v in ['{"maxWidthDp":160}', '{"enabled":false,"maxWidthDp":64,"maxAspect":1.0}', 'true', '7', '"wide"', 'null', '[]', '{"bogus":1}']:
            _tree, errs = V.validate(self._with(v), use_schema=True)
            self.assertEqual([], errs, v)

    def test_cellcap_not_written_by_canonical(self):
        tree, errs = V.validate(self._with('{"maxWidthDp":160}'), use_schema=False)
        self.assertEqual([], errs)
        self.assertNotIn('cellCap', V.canonical(tree))

    def test_other_unknown_root_keys_still_errors(self):
        _tree, errs = V.validate(self._with('1')[:-1] + b',"cellCaps":1}', use_schema=False)
        self.assertTrue(any('unknown key "cellCaps"' in e for e in errs), errs)





class WidgetStackLevel(unittest.TestCase):
    """#474 S1: widgetStack is feature level 8; WS-1..WS-6 and older-level skip path."""
    def test_ws1_mixed_stack_valid_no_warnings(self):
        raw = (FIX / "valid" / "widgetstack-mixed.json").read_bytes()
        tree, errs = V.validate(raw)
        self.assertEqual([], errs)
        self.assertEqual([], V.warnings(tree))

    def test_ws2_exact_error_sentences(self):
        cases = [
            ("widgetstack-empty-members.json", "elements[0].members: a widget stack needs at least one member."),
            ("widgetstack-9-members.json", "elements[0].members: at most 8 members in a stack."),
            ("widgetstack-nested.json", "elements[0].members[0]: stacks can't be nested."),
            ("widgetstack-bad-member-type.json", "elements[0].members[0]: a stack holds appWidget and card members only."),
            ("widgetstack-member-placement.json", "elements[0].members[0]: a stack member has no placement; the stack sets the size."),
        ]
        for name, want in cases:
            _, errs = V.validate((FIX / "invalid" / name).read_bytes(), use_schema=False)
            self.assertIn(want, errs, (name, errs))

    def test_ws3_duplicate_id_and_ws4_over_32(self):
        _, errs = V.validate((FIX / "invalid" / "widgetstack-duplicate-id.json").read_bytes(), use_schema=False)
        self.assertTrue(any('duplicate id "dup-widget"' in e for e in errs), errs)
        _, errs32 = V.validate((FIX / "invalid" / "widgetstack-over-32.json").read_bytes(), use_schema=False)
        self.assertIn("elements: has 34 entries (counting stack members), at most 32 allowed", errs32)

    def test_ws5_level_seven_skips_keeps_verbatim_and_reserves_cells(self):
        raw = (FIX / "valid" / "widgetstack-mixed.json").read_bytes()
        tree, errs = V.validate(raw, use_schema=False, feature_level=7)
        self.assertEqual([], errs)
        self.assertEqual([
            "elements[0] needs feature level 8, but this Reflow Launcher supports up to 7, so it was skipped. "
            "It stays in the file. Update the app to show it."
        ], V.warnings(tree, feature_level=7))
        raw_order = (FIX / "valid" / "widgetstack-key-order.json").read_bytes()
        tree_o, errs_o = V.validate(raw_order, use_schema=False, feature_level=7)
        self.assertEqual([], errs_o)
        self.assertEqual([
            'elements[0]: type "widgetStack" isn\'t supported by this Reflow Launcher, so it was skipped. It stays in the file.'
        ], V.warnings(tree_o, feature_level=7))
        out7 = V.canonical(tree_o, feature_level=7)
        self.assertLess(out7.index('"members"'), out7.index('"id": "stack-order"'))
        plain = json.loads(raw)
        plain["pages"][0]["items"].append({"id": "a-drop", "type": "app", "package": "com.android.settings", "x": 1, "y": 2})
        _, errs_ov = V.validate(json.dumps(plain).encode(), use_schema=False, feature_level=7)
        self.assertTrue(any("overlaps" in e for e in errs_ov), errs_ov)

    def test_ws6_single_member_and_member_override_warning(self):
        tree, errs = V.validate((FIX / "valid" / "widgetstack-single-member.json").read_bytes())
        self.assertEqual([], errs)
        self.assertEqual([], V.warnings(tree))
        tree_ov, errs_ov = V.validate((FIX / "valid" / "widgetstack-member-override.json").read_bytes())
        self.assertEqual([], errs_ov)
        self.assertEqual(['pages[0].overrides: "m-weather" is a stack member, so its override was ignored.'], V.warnings(tree_ov))

if __name__ == "__main__":
    unittest.main()
