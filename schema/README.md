# Schema
- `launcher-config.v1.schema.json`: JSON Schema 2020-12 for `launcher.json`. See ARCHITECTURE.md §3.
- `examples/minimal.json`: a valid example.
- Element limits (feature level 8): at most 32 elements total (top-level `elements[]` entries plus every `widgetStack` member, shown or skipped) and at most 8 members per `widgetStack`.

Validate locally:
```
pip install jsonschema
python -c "import json,jsonschema;jsonschema.validate(json.load(open('schema/examples/minimal.json')),json.load(open('schema/launcher-config.v1.schema.json')),cls=jsonschema.Draft202012Validator)"
```
