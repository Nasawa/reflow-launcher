#!/usr/bin/env python3
"""Regenerates test-fixtures/configs (run from the repo root). Deterministic."""
import json, copy, os, re
import shutil
for d in ('test-fixtures/configs/valid','test-fixtures/configs/invalid'):
    shutil.rmtree(d, ignore_errors=True); os.makedirs(d)
B = json.load(open('schema/examples/minimal.json')); B.pop('$schema')
V='test-fixtures/configs/valid'; I='test-fixtures/configs/invalid'
FV=V; FI=I   # the level-7 fixtures live with the others since the bump (#370)
man=[]
def dump(o): return (json.dumps(o, indent=2, ensure_ascii=False)+"\n").encode()
def add(d, name, data, outcome, layer, ref, note, into=None):
    p=f"{d}/{name}"; open(p,'wb').write(data if isinstance(data,bytes) else dump(data))
    (into if into is not None else man).append(dict(file=p.split('configs/')[1], expect=outcome, layer=layer, ref=ref, note=note))
def addf(d, name, data, outcome, layer, ref, note):
    # Level-7 (net.fetch) fixtures: in valid/ and invalid/ with the rest since FEATURE_LEVEL is 7 (#370).
    add(d, name, data, outcome, layer, ref, note)
def m(f):
    c=copy.deepcopy(B); f(c); return c
pg=lambda c: c['pages'][0]['items']
# valid
add(V,'minimal.json',B,'valid','both','§3','copy of schema/examples/minimal.json')
add(V,'bom.json',b'\xef\xbb\xbf'+dump(B),'valid (BOM stripped; next write has no BOM)','parser','§15 OQ-7','')
add(V,'x-keys.json',m(lambda c:(c.__setitem__('x-note','agent notes'),pg(c)[0].__setitem__('x-color',{'a':[1,2]}))),'valid; x- keys round-trip verbatim','both','§15 OQ-4','')
# #113, #260 review: number text the phone must write back exactly as is, in an x- key.
NUMS=['1.50', '-1.250', '1e3', '2.50E2', '1.5e-7', '0.00099', '1e7', '1e21', '123456789.123456789', '5e-324', '-0', '-0.0', '0.0', '1E0', '12345678901234567890', '-12345678901234567890', '9007199254740993']
def raw_nums(c, key, nums):
    """Writes [nums] under [key] as literal JSON number text (json.dumps would normalize it)."""
    c[key]=['@%d@'%k for k in range(len(nums))]
    return re.sub(rb'"@(\d+)@"', lambda g: nums[int(g.group(1))].encode(), dump(c))
add(V,'x-numbers.json',raw_nums(copy.deepcopy(B),'x-n',NUMS),'valid; numbers keep their exact text when the phone writes the file (1.50, 1e3, -0, 20-digit integers)','both','#113','')
add(V,'no-revision.json',m(lambda c:c.pop('revision')),'valid','both','§15 OQ-20','')
add(V,'same-app-dock-and-page.json',m(lambda c:c['dock'].append({'id':'a-settings2','type':'app','package':'com.android.settings'})),'valid','both','§15 OQ-5','')
add(V,'same-app-twice-on-page.json',m(lambda c:pg(c).append({'id':'a-settings2','type':'app','package':'com.android.settings','x':3,'y':0})),'valid with warning','kotlin','§3, §15 OQ-5','')
add(V,'unknown-package.json',m(lambda c:pg(c).append({'id':'a-ghost','type':'app','package':'com.example.doesnotexist','x':3,'y':0})),'valid; renders greyed, never launched','both','§3, §15 OQ-28','')
add(V,'bidi-label.json',m(lambda c:pg(c)[0].__setitem__('label','\u202eSettings\u200b')),'valid; bidi/zero-width stripped at render, file untouched','both','§15 OQ-11','')
add(V,'emoji-label.json',m(lambda c:pg(c)[0].__setitem__('label','👨‍👩‍👧 Família 日本')),'valid','both','§15 OQ-11','')
add(V,'grid-12x12-max.json',m(lambda c:(c.__setitem__('grid',{'columns':12,'rows':12}),pg(c)[0].update(x=11,y=11))),'valid','both','§15 OQ-2','')
add(V,'work-profile.json',m(lambda c:pg(c).append({'id':'a-work-gmail','type':'app','package':'com.google.android.gm','profile':'work','x':3,'y':0})),'valid; work item honoured only if "Include work apps" on','both','§15 OQ-29','')
add(V,'revision-lower.json',m(lambda c:c.__setitem__('revision',0)),'valid; accepted even if lower than last seen (hash decides)','both','§15 OQ-19','')
add(V,'max-depth-8.json',m(lambda c:c['pages'][0]['items'][2]['items'][0].__setitem__('tags',['t'])),'valid (exactly depth 8)','parser','§15 OQ-9','folder>item>tags is depth 8')
# invalid
add(I,'empty.json',b'','parse error, B1, last-good kept','parser','§4, §15 OQ-14','')
add(I,'truncated.json',dump(B)[:200],'parse error, B1','parser','§4 step 4, §15 OQ-18','simulates torn read')
add(I,'trailing-garbage.json',dump(B)+b'}}','parse error, B1','parser','§15 OQ-6','')
add(I,'comments.json',b'// note\n'+dump(B),'parse error, B1 (no comments)','parser','§15 OQ-6','')
add(I,'json5-trailing-comma.json',b'{"schemaVersion":1,"pages":[{"id":"home","items":[],}],}\n','parse error, B1','parser','§15 OQ-6','')
add(I,'utf16.json',dump(B).decode().encode('utf-16'),'parse error, B1','parser','§15 OQ-7','')
add(I,'invalid-utf8.json',dump(B).replace(b'"Home"',b'"Ho\xffme"'),'parse error, B1','parser','§15 OQ-11','')
add(I,'lone-surrogate.json',dump(B).replace(b'"Home"',b'"Ho\\ud800me"'),'parse error, B1','parser','§15 OQ-11','')
add(I,'nul-in-label.json',dump(B).replace(b'"Home"',b'"Ho\\u0000me"'),'parse error, B1 (escaped NUL)','parser','§17 Q3','')
add(I,'nul-raw.json',dump(B).replace(b'"Home"',b'"Ho\x00me"'),'parse error, B1 (raw NUL byte: an unescaped control character, so a syntax error for any JSON parser)','parser','§17 Q3','')
add(I,'duplicate-key.json',dump(B).replace(b'"schemaVersion": 1,',b'"schemaVersion": 1,\n  "schemaVersion": 1,'),'parse error with path, B1','parser','§15 OQ-12','')
add(I,'deep-nesting.json',b'{"schemaVersion":1,"pages":'+b'['*100000+b']'*100000+b'}\n','parse error, depth > 16, no StackOverflowError','parser','§15 OQ-9','100k nested arrays')
add(I,'depth-17.json',m(lambda c:c.__setitem__('x-deep',json.loads('['*16+'1'+']'*16))),'parse error, depth 17 > 16 (#137: cards need 13 levels)','parser','§15 OQ-9','x- keys still count toward depth')
add(I,'missing-schemaVersion.json',m(lambda c:c.pop('schemaVersion')),'invalid, B2','both','§15 OQ-3','')
add(I,'newer-schemaVersion.json',m(lambda c:c.__setitem__('schemaVersion',2)),'refused, "needs a newer Reflow Launcher" banner, never downgrade-written','both','§3 rule 4, §15 OQ-3','')
add(I,'schemaVersion-string.json',m(lambda c:c.__setitem__('schemaVersion','1')),'invalid, B2','both','§15 OQ-3','')
add(I,'missing-pages.json',m(lambda c:c.pop('pages')),'invalid, B2','both','§3','')
add(I,'zero-pages.json',m(lambda c:c.__setitem__('pages',[])),'invalid, B2','both','schema minItems','')
add(I,'21-pages.json',m(lambda c:c.__setitem__('pages',[{'id':f'p{i}','items':[]} for i in range(21)])),'invalid, B2','both','§15 OQ-9','')
add(I,'widget-type.json',m(lambda c:pg(c).append({'id':'w-1','type':'widget','package':'com.android.deskclock','x':3,'y':0})),'invalid, B2','both','§15 OQ-1','')
add(I,'text-type.json',m(lambda c:pg(c).append({'id':'t-1','type':'text','x':3,'y':0})),'invalid, B2','both','§15 OQ-1','')
add(I,'intent-type.json',m(lambda c:pg(c).append({'id':'i-1','type':'intent','package':'com.android.phone','x':3,'y':0})),'invalid, B2; nothing launched','both','§8, §15 OQ-4','')
for k,v in [('action','android.intent.action.CALL'),('uri','tel:911'),('extras',{'k':'v'}),('script','rm -rf /'),('cmd','am start'),('exec','sh')]:
    add(I,f'hostile-key-{k}.json',m(lambda c:pg(c)[0].__setitem__(k,v)),'invalid, B2 (unknown key); no Intent built, nothing launched','both','§8, §15 OQ-4','')
add(I,'unknown-key-typo.json',m(lambda c:pg(c)[0].__setitem__('pakage','x')),'invalid, B2','both','§3, §15 OQ-4','')
for n,pkg in [('intent-uri','intent:#Intent;action=android.intent.action.CALL;end'),('tel-uri','tel:911'),('http-url','http://example.com'),('empty','') ,('dotdot','com..x'),('leading-digit','1com.x'),('slash','com.x/.Main'),('space','com. x'),('no-dot','settings'),('unicode','com.exämple.app')]:
    add(I,f'package-{n}.json',m(lambda c:pg(c)[0].__setitem__('package',pkg)),'invalid, B2; nothing launched','both','§3 schema packageName, spike §3','')
add(I,'package-1000-chars.json',m(lambda c:pg(c)[0].__setitem__('package','com.'+'a'*1000)),'invalid, B2 (256-char cap, now in the schema)','both','§17 Q1','')
add(I,'activity-injection.json',m(lambda c:pg(c)[0].__setitem__('activity','com.x/.Main;S.extra=1')),'invalid, B2','both','schema className','')
add(I,'id-uppercase.json',m(lambda c:pg(c)[0].__setitem__('id','A-Settings')),'invalid, B2','both','§3 Stable IDs','')
add(I,'id-65-chars.json',m(lambda c:pg(c)[0].__setitem__('id','a'*65)),'invalid, B2','both','§15 OQ-9','')
add(I,'duplicate-id.json',m(lambda c:c['dock'][0].__setitem__('id','a-settings')),'invalid, B2','kotlin','§3, §15 OQ-5','')
add(I,'overlapping-cells.json',m(lambda c:pg(c)[1].update(x=0,y=0)),'invalid, B2','kotlin','§15 OQ-2, AQ-3','')
add(I,'cell-outside-grid.json',m(lambda c:pg(c)[0].update(x=4)),'invalid, B2 (grid is 4 wide)','kotlin','§15 OQ-2','')
add(I,'negative-x.json',m(lambda c:pg(c)[0].update(x=-1)),'invalid, B2','both','§15 OQ-2','')
add(I,'grid-13.json',m(lambda c:c.__setitem__('grid',{'columns':13,'rows':5})),'invalid, B2','both','§15 OQ-2','')
add(I,'grid-1.json',m(lambda c:c.__setitem__('grid',{'columns':1,'rows':5})),'invalid, B2','both','§15 OQ-2','')
add(I,'x-float.json',m(lambda c:pg(c)[0].update(x=1.5)),'invalid, B2','both','§15 OQ-2','')
add(I,'x-huge.json',dump(B).replace(b'"x": 0',b'"x": 1e309',1),'invalid, B2/B1; no overflow','both','§15 OQ-2','')
add(I,'page-item-missing-xy.json',m(lambda c:(pg(c)[0].pop('x'))),'invalid, B2','both','§3','')
add(I,'dock-item-with-xy.json',m(lambda c:c['dock'][0].update(x=0,y=0)),'invalid, B2','both','§3','')
add(I,'folder-child-with-xy.json',m(lambda c:pg(c)[2]['items'][0].update(x=0,y=0)),'invalid, B2','both','§3','')
add(I,'nested-folder.json',m(lambda c:pg(c)[2]['items'].append({'id':'f-inner','type':'folder','items':[]})),'invalid, B2','both','§15 OQ-10','')
add(I,'dock-8-items.json',m(lambda c:c.__setitem__('dock',[{'id':f'a-d{i}','type':'app','package':'com.android.settings'} for i in range(8)])),'invalid, B2','both','schema maxItems 7','')
add(I,'label-61-chars.json',m(lambda c:pg(c)[0].__setitem__('label','a'*61)),'invalid, B2','both','§15 OQ-9','')
add(I,'label-1mb.json',m(lambda c:pg(c)[0].__setitem__('label','a'*(200*1024))),'invalid, B2','both','§15 OQ-9','200 KiB label, under file cap')
add(I,'profile-private.json',m(lambda c:pg(c)[0].__setitem__('profile','private')),'invalid, B2','both','§15 OQ-31','')
add(I,'profile-numeric.json',m(lambda c:pg(c)[0].__setitem__('profile',10)),'invalid, B2','both','§15 OQ-29','')
add(I,'revision-negative.json',m(lambda c:c.__setitem__('revision',-1)),'invalid, B2','both','schema','')
# AF-2: `unsorted` is deprecated (accepted, type-checked, ignored; never written). Exactly one VALID fixture keeps the
# block so "accepted and ignored" stays tested; no other generated fixture carries it (#100).
add(V,'unsorted-deprecated.json',m(lambda c:c.__setitem__('unsorted',{'mode':'drawer','pageTitle':'Unsorted'})),'valid; deprecated unsorted block accepted and ignored (apps stay in the drawer; dropped on the next write)','both','A§18.5 AF-2, #100','the only fixture with a valid unsorted block')
# #466: the layout-overrides cellCap is deprecated like unsorted: accepted, type-checked, ignored, never written.
add(V,'cellcap-deprecated.json',m(lambda c:c.__setitem__('cellCap',{'enabled':True,'maxWidthDp':160,'maxAspect':1.25})),'valid; deprecated cellCap accepted and ignored (#466)','both','#466','root cellCap')
add(I,'unsorted-mode-bad.json',m(lambda c:c.__setitem__('unsorted',{'mode':'page2'})),'invalid, B2','both','§15 OQ-25','')
def many(c):
    c['grid']={'columns':12,'rows':12}
    c['pages']=[{'id':f'p{p}','items':[{'id':f'a-{p}-{i}','type':'app','package':'com.android.settings','x':i%12,'y':i//12} for i in range(144)]} for p in range(14)]
add(I,'2016-items.json',(json.dumps(m(many),separators=(',',':'))+"\n").encode(),'invalid, B2 (>2000 items total)','kotlin','§15 OQ-9','14 pages x 144, compact JSON so it stays under 256 KiB')

# ---- v3 additions (ARCHITECTURE §17) ----
CAP = 2*1024*1024
def padded(target, compact=False):
    c = m(lambda c: c.__setitem__('x-pad', ''))
    enc = (lambda o: (json.dumps(o,separators=(',',':'))+"\n").encode()) if compact else dump
    c['x-pad'] = 'a' * (target - len(enc(c)))
    out = enc(c); assert len(out) == target, (len(out), target); return out
add(V,'size-257k.json',padded(257*1024),'valid (under the 2 MiB cap)','store','§17 Q16','was invalid under the old 256 KiB cap')
add(V,'size-just-under-2mib.json',padded(CAP),'valid: exactly 2 MiB (2,097,152 bytes) is accepted','store','§17 Q16','the cap is inclusive: decode rejects size > MAX_BYTES')
add(I,'size-just-over-2mib.json',padded(CAP+1),'refused before full read (COLUMN_SIZE + streaming cap), last-good kept','store','§4 step 1, §17 Q16','2,097,153 bytes')
def longstrings(c, xpad=0):
    pkg = 'com.' + 'a'*96; act = pkg + '.' + 'B'*(151-len(pkg)); label = '\U0001F600'*60
    c['grid']={'columns':12,'rows':12}; c['dock']=[]; c['drawer']={'sort':'label','hidden':[],'rules':[]}
    c['pages']=[]
    n=0
    for p in range(14):
        items=[]
        for i in range(144 if p<13 else 2000-13*144):
            it={'id':(f'a-{p}-{i}-'+'x'*64)[:64],'type':'app','package':pkg,'activity':act,'profile':'personal','label':label,'x':i%12,'y':i//12}
            if xpad: it['x-note']='n'*xpad
            items.append(it)
        c['pages'].append({'id':f'p{p}','items':items})
add(V,'2000-items-long-strings.json',m(longstrings),'valid: 2000 items, 100-char packages, 152-char activities, 60-emoji labels, 64-char IDs (~1.46 MiB canonical)','both','§17 Q16','canonical form; the launcher can read back its own write')
# Readable compact, but over the cap once canonicalised: any edit must be refused by the writer (B5).
add(V,'writer-overflow-seed.json',(json.dumps(m(lambda c: longstrings(c, xpad=330)),ensure_ascii=False,separators=(',',':'))+"\n").encode(),'valid to read (compact, under 2 MiB); after any edit the canonical output is over 2 MiB, so the writer refuses with B5 "launcher.json would be over 2 MB." and keeps the edit in memory','store','§17 Q16','writer-refusal seed (WB-REFUSE)')
# #89/#94 key-order fixture: hand-written layout (compact one-line items, rule keys out of canonical order).
# Emitted as literal bytes so it stays byte-identical to Sprite's original.
KEY_ORDER = (b'{\n  "schemaVersion": 1,\n  "pages": [{ "id": "home", "items": [] }],\n  "drawer": {\n    "rules": [\n'
  b'      { "match": { "category": "game", "tag": "fun", "packagePrefix": "com.games.", "packages": ["com.example.chess"] }, "group": "Games", "id": "r-games" },\n'
  b'      { "group": "Work", "id": "r-work", "match": { "tag": "work" } }\n    ]\n  }\n}\n')
add(V,'drawer-rules-key-order.json',KEY_ORDER,'valid (rule keys rewritten as id, group, match)','both','§20.3','#89')

add(I,'tags-17.json',m(lambda c:pg(c)[0].__setitem__('tags',[f't{i}' for i in range(17)])),'invalid, B2 (tags maxItems 16)','both','§17 Q1','')
add(I,'activity-257-chars.json',m(lambda c:pg(c)[0].__setitem__('activity','a'*257)),'invalid, B2','both','§17 Q1','')
add(I,'hidden-257-chars.json',m(lambda c:c['drawer'].__setitem__('hidden',['com.'+'a'*253])),'invalid, B2','both','§17 Q1','')
add(I,'package-prefix-257-chars.json',m(lambda c:c['drawer']['rules'][0]['match'].update(packagePrefix='a'*257)),'invalid, B2','both','§17 Q1','')
add(I,'match-packages-257-chars.json',m(lambda c:c['drawer']['rules'][0]['match'].update(packages=['com.'+'a'*253])),'invalid, B2','both','§17 Q1','')

add(I,'git-conflict-markers.json',b'{\n  "schemaVersion": 1,\n<<<<<<< HEAD\n  "pages": [{"id": "home", "items": []}]\n=======\n  "pages": [{"id": "work", "items": []}]\n>>>>>>> origin/main\n}\n','parse error, B1; with PR #21: "git merge conflict markers (line 3); finish the merge in git", last-good kept, no write','parser','A§18.1 git primary, CM-21, MG-4','')
# ---- size assertions (#100): every size fixture on the right side of the 2 MiB cap ----
def _size(name, d=V): return os.path.getsize(f'{d}/{name}')
assert _size('size-257k.json') == 257*1024 < CAP
assert _size('size-just-under-2mib.json') == CAP                       # inclusive cap: accepted
assert _size('size-just-over-2mib.json', I) == CAP + 1                 # refused
_li = _size('2000-items-long-strings.json'); assert 1.40*1024*1024 <= _li <= 1.55*1024*1024 and _li < CAP, _li
_seed = open(f'{V}/writer-overflow-seed.json','rb').read()
assert len(_seed) < CAP, len(_seed)                                     # readable
assert len(dump(json.loads(_seed))) > CAP, len(dump(json.loads(_seed))) # canonical (2-space) form exceeds the cap -> B5
assert _size('2016-items.json', I) < 256*1024
SIZES = {'size-257k': _size('size-257k.json'), 'just-under': _size('size-just-under-2mib.json'), 'just-over': _size('size-just-over-2mib.json', I),
         '2000-items': _li, 'seed-compact': len(_seed), 'seed-canonical-approx': len(dump(json.loads(_seed)))}

# #79 elements container (feature level 1) + Stage 1 cell reservation (docs/research/widgets.md §5.1)
def els(*e): return lambda c: c.__setitem__('elements', list(e))
# #298: an unknown type (appWidget is a known type from level 5), so these stay about skipped elements.
_w = {'id':'w-weather','type':'gauge','page':'home','x':0,'y':1,'w':2,'h':1,'provider':'com.example.weather/.Widget'}
add(V,'elements-skipped.json',m(lambda c:(els({'id':'t-main','type':'banner','anchor':'top','content':{'slots':{'center':'{page}'}}}, _w,
    {'id':'w-new','type':'clock','requires':9,'page':'home','x':3,'y':0,'w':1,'h':1,'future':True})(c),
    c['pages'][0].__setitem__('overrides',{'t-main':{'enabled':False},'t-gone':{'content':{}}}))),
    'valid with 4 warnings: unknown types and requires above the feature level are skipped and kept verbatim; an override for a missing element is ignored','both','title-bar.md §6, widgets.md §5.1','#79')
add(I,'element-overlaps-item.json',m(els(dict(_w, y=0))),'invalid, B2: a grid-placed element (even a skipped one) reserves its cells','kotlin','widgets.md §5.1','#79 Stage 1')
add(I,'element-overlaps-element.json',m(els(_w, dict(_w, id='w-two', x=1))),'invalid, B2: two elements in one cell','kotlin','widgets.md §5.1','#79 Stage 1')
add(I,'element-outside-grid.json',m(els(dict(_w, x=3))),'invalid, B2: x + w past the grid','kotlin','widgets.md §5.1','#79 Stage 1')
add(I,'element-anchor-and-grid.json',m(els(dict(_w, anchor='top'))),'invalid, B2: anchor and a grid position','both','widgets.md §5.1','#79')
add(I,'element-partial-placement.json',m(els({'id':'w-x','type':'gauge','page':'home','x':0})),'invalid, B2: grid-placed elements need page, x, y, w and h','both','widgets.md §5.1','#79')
add(I,'element-missing-type.json',m(els({'id':'w-x','anchor':'top'})),'invalid, B2','both','title-bar.md §4','#79')
add(I,'override-unknown-key.json',m(lambda c:c['pages'][0].__setitem__('overrides',{'t-main':{'hidden':True}})),'invalid, B2: overrides take enabled, content or style','both','title-bar.md §4','#79')
add(I,'element-duplicate-id.json',m(els(dict(_w, id='a-settings'))),'invalid, B2: element IDs are unique with item IDs','kotlin','title-bar.md §8','#79')

# #79 part 2: title bar (feature level 2; title-bar.md §4-§8, ux.md §15.1)
_tb = lambda **kw: dict({'id':'t-main','type':'titleBar','anchor':'top','content':{'slots':{'center':'{page}'}}}, **kw)
_slot = lambda t, slot='end': _tb(content={'slots':{'center':'{page}', slot:t}})
add(V,'titlebar-preset.json',m(els(_tb())),'valid: the default preset the phone writes','both','ux.md §15','#79')
add(V,'titlebar-custom.json',m(lambda c:(els({'x-note':'mine','style':{'backdrop':{'radius':12,'opacity':35,'color':'#000000'},'padding':{'vertical':6,'horizontal':16},
    'align':{'end':'end','start':'start'},'color':{'dark':'#F1F0F4','light':'#1B1B1F'},'weight':600,'size':20},
    'content':{'slots':{'end':'{time:HH:mm}','center':'{page} ({pageNumber}/{pageCount})','start':"{date:EEE d MMM} {{x}} {time:h 'h' mm}"}},
    'anchor':'top','enabled':True,'type':'titleBar','id':'t-main'})(c),
    c['pages'][0].__setitem__('overrides',{'t-main':{'content':{'slots':{'end':''}},'style':{'size':'large'}}}))),
    'valid: full style block, patterns, literal braces and an override; keys are written back in canonical order','both','title-bar.md §4','#79')
add(V,'titlebar-shorthands.json',m(els(_tb(content={'slots':{'start':'pageTitle','center':'clock','end':'date'}}))),'valid: pageTitle/clock/date shorthands','both','title-bar.md §3','#79')
add(V,'titlebar-low-contrast.json',m(els(_tb(style={'color':'dark','backdrop':'scrim'}))),'valid with a contrast warning (dark text on the scrim)','both','ux.md §15.1','#79')
add(V,'override-low-contrast.json',m(lambda c:(els(_tb(style={'color':'light','backdrop':'scrim'}))(c),
    c['pages'][0].__setitem__('overrides',{'t-main':{'style':{'color':'dark'}}}))),'valid with a contrast warning: a page override darkens the text on the scrim','both','#118','#79')
add(V,'titlebar-requires-9.json',m(els(_tb(requires=9, future={'a':1}))),'valid with a warning: requires above the feature level skips the bar (kept verbatim, unknown keys allowed)','both','title-bar.md §6','#79')
add(I,'token-unknown.json',m(els(_slot('{wether}'))),'invalid, B2: unknown token','kotlin','ux.md §15.1','#79')
add(I,'token-letter.json',m(els(_slot('{time:HH:mm:ss}'))),'invalid, B2: seconds are not allowed','kotlin','ux.md §15.1','#79')
add(I,'token-run.json',m(els(_slot('{date:MMMMMM}'))),'invalid, B2: too many pattern letters in a row','kotlin','title-bar.md §5','#79')
add(I,'token-unclosed.json',m(els(_slot('Day {date','start'))),'invalid, B2: unclosed brace','kotlin','ux.md §15.1','#79')
add(I,'token-stray.json',m(els(_slot('a } b','start'))),'invalid, B2: stray closing brace','kotlin','ux.md §15.1','#79')
add(I,'token-pattern-long.json',m(els(_slot('{date:'+'d '*20+'}','start'))),'invalid, B2: pattern over 32 characters','kotlin','ux.md §15.1','#79')
add(I,'token-pattern-on-page.json',m(els(_slot('{page:x}'))),'invalid, B2: only time and date take a pattern','kotlin','title-bar.md §5','#79')
add(I,'tokens-many.json',m(els(_slot('{page}'*9,'center'))),'invalid, B2: more than 8 tokens','kotlin','ux.md §15.1','#79')
add(I,'template-long.json',m(els(_slot('x'*130,'center'))),'invalid, B2: template over 120 characters','both','ux.md §15.1','#79')
add(I,'titlebar-twice.json',m(els(_tb(), _tb(id='t-two'))),'invalid, B2: one titleBar per file','kotlin','ux.md §15.1','#79')
add(I,'titlebar-unknown-key.json',m(els(_tb(colour='red'))),'invalid, B2: unknown keys inside a known type are errors','both','title-bar.md §6','#79')
add(I,'titlebar-bad-style.json',m(els(_tb(style={'size':50,'weight':450,'color':'red','backdrop':{'opacity':50}}))),'invalid, B2: style out of bounds','both','title-bar.md §7','#79')
add(I,'titlebar-anchor-bottom.json',m(els(_tb(anchor='bottom'))),'invalid, B2: the only anchor is top','both','title-bar.md §4','#79')
add(I,'override-bad-template.json',m(lambda c:(els(_tb())(c), c['pages'][0].__setitem__('overrides',{'t-main':{'content':{'slots':{'end':'{wether}'}}}}))),'invalid, B2: overrides of a title bar follow its rules','kotlin','title-bar.md §4','#79')

# #137 S3-A: dashboard card (feature level 4; docs/design/dynamic-widgets.md §1-§4, §11). Schema only, nothing renders.
_card = lambda **kw: {**{'id':'w-example','type':'card','requires':4,'page':'home','x':0,'y':1,'w':4,'h':3,
    'layouts':{'2x1':[{'type':'metric','label':'Monitors','value':'{data:monitors.summary}'}]}}, **kw}
add(V,'card-example.json',m(els(_card(minSpan={'w':3,'h':2},title='Example Co',author='Alex',source='https://status.example.com',surface='auto',
    capabilities=[{'kind':'data.file'},{'kind':'ui.openUrl'},{'kind':'ui.reload'}],data={'staleAfter':'PT30M'},
    layouts={'2x1':[{'type':'metric','label':'Monitors','value':'{data:monitors.summary}','status':'{data:monitors.status}'}],
             '4x3':[{'type':'tile','children':[{'type':'text','role':'caption','text':'Latest on status.example.com'},
                     {'type':'text','role':'body','text':'{data:blog.title}','maxLines':2}],'tap':{'kind':'ui.openUrl','url':'{data:blog.url}'}},
                    {'type':'row','children':[{'type':'metric','label':'Site A','value':'{data:siteA.value}','status':'{data:siteA.status}'},
                     {'type':'metric','label':'Site B','value':'{data:siteB.value}','priority':4}]},
                    {'type':'list','label':'Unhealthy monitors','items':'{data:unhealthy}','maxItems':'auto','emptyText':'All monitors up'},
                    {'type':'row','children':[{'type':'button','label':'Refresh','tap':{'kind':'ui.reload'}},{'type':'progress','value':0.5},
                     {'type':'icon','name':'open_in_new','tap':{'kind':'ui.openUrl','url':'https://status.example.org/'}}]}]}))),
    'valid: the worked example (Q-D5: bare ui.openUrl, optional source)','both','dynamic-widgets.md §11','#137')
add(V,'card-key-order.json',m(els({'x-note':'mine','layouts':{'1x1':[{'type':'icon','package':'com.android.settings','tap':{'package':'com.android.settings','kind':'ui.openApp'}}]},
    'capabilities':[{'packages':['com.android.settings'],'kind':'ui.openApp'}],'h':1,'w':1,'y':1,'x':0,'page':'home','requires':4,'type':'card','id':'w-settings'})),
    'valid: card keys are written back in canonical order, x- keys last','both','#137','')
add(I,'card-no-requires.json',m(lambda c:(els(_card())(c), c['elements'][0].pop('requires'))),'invalid, B2: a card must set requires 4','both','#137','')
add(I,'card-requires-3.json',m(els(_card(requires=3))),'invalid, B2: cards need requires 4 (level 3 is retired)','both','#137','')
add(I,'card-layout-key.json',m(els(_card(layouts={'4X3':[{'type':'text','text':'x'}]}))),'invalid, B2: layout keys use a lowercase x','both','dynamic-widgets.md §1','#137')
add(I,'card-node-type.json',m(els(_card(layouts={'1x1':[{'type':'chart'}]}))),'invalid, B2: unknown node type','both','dynamic-widgets.md §1','#137')
add(I,'card-openurl-hosts.json',m(els(_card(capabilities=[{'kind':'ui.openUrl','hosts':['example.com']}]))),'invalid, B2: ui.openUrl takes no hosts (Q-D5)','both','#137','')
add(I,'card-tap-undeclared.json',m(els(_card(layouts={'1x1':[{'type':'button','label':'Go','tap':{'kind':'ui.openApp','package':'com.android.settings'}}]}))),
    'invalid, B2: a tap needs its capability on the same card','kotlin','dynamic-widgets.md §4','#137')

# #360 RW-1: M1 readout keys at FL_CARDS_READOUT (6). Drawing / loading / evaluation are later issues.
_status = {'id':'w-status','type':'card','requires':6,'page':'home','x':0,'y':0,'w':4,'h':5,'minSpan':{'w':2,'h':2},
    'title':'Example Co','author':'agent','source':'https://status.example.com',
    'capabilities':[{'kind':'data.file'},{'kind':'ui.reload'},{'kind':'ui.openUrl'}],'data':{'staleAfter':'PT30M'},
    'layouts':{'2x2':[{'type':'metric','label':'Monitors','value':'{data:monitors.summary}','status':'{data:monitors.status}'}],
               '4x5':[{'type':'tile','tap':{'kind':'ui.openUrl','url':'{data:blog.url}'},'children':[
                   {'type':'text','role':'caption','text':'Latest on status.example.com'},
                   {'type':'text','role':'title','text':'{data:blog.title}','maxLines':2},
                   {'type':'text','role':'body','text':'{data:blog.excerpt}','maxLines':1}]},
                 {'type':'row','children':[
                   {'type':'metric','label':'Site A','value':'{data:site_a.value}','status':'{data:site_a.status}','weight':1},
                   {'type':'metric','label':'Site B','value':'{data:site_b.value}','status':'{data:site_b.status}','weight':1,'priority':4},
                   {'type':'metric','label':'Monitors','value':'{data:monitors.summary}','status':'{data:monitors.status}','weight':1}]},
                 {'type':'tile','children':[
                   {'type':'text','role':'caption','text':'Unhealthy monitors'},
                   {'type':'row','children':[
                     {'type':'text','text':'{data:unhealthy.text}','status':'{data:unhealthy.status}','weight':1},
                     {'type':'text','text':'{data:monitors.summary}','align':'end'}]}]}]}}
_usage = {'id':'w-usage','type':'card','requires':6,'page':'usage','x':0,'y':0,'w':4,'h':3,'title':'Agent usage','author':'agent',
    'header':False,'surface':{'color':'#0F6E6E'},
    'layers':[{'kind':'picture','src':'sticker-{data:state}.webp','default':'sticker-idle.webp','fit':'fixed','width':0.4,
               'align':'bottom','offset':{'x':0,'y':0.15},'overflow':True,'opacity':0.8,'scrim':'none'},{'kind':'content'}],
    'summary':'Agent usage, {data:state}. Context {data:ctx|round} percent',
    'capabilities':[{'kind':'data.file'},{'kind':'ui.reload'}],'data':{'staleAfter':'PT15M'},
    'layouts':{'4x3':[
        {'type':'text','role':'caption','font':'mono','align':'end','text':'up {data:started_at|since}'},
        {'type':'progress','label':'ctx','value':'{data:ctx}','max':100,'style':'ticks','by':'position',
         'thresholds':[{'from':0,'tone':'accent'},{'from':75,'tone':'warn'}]},
        {'type':'progress','label':'5h','value':'{data:five_hour}','max':100,'style':'ticks','by':'position',
         'thresholds':[{'from':0,'tone':'accent'},{'from':75,'tone':'warn'}]},
        {'type':'progress','label':'7d','value':'{data:seven_day}','max':100,'style':'ticks','by':'position',
         'thresholds':[{'from':0,'tone':'accent'},{'from':75,'tone':'warn'}]},
        {'type':'text','role':'caption','font':'mono','align':'end','text':'status: {data:state|default:unknown}'}]}}
def _grid12(c):
    c['grid']={'columns':4,'rows':12}
def _card_example(c, el):
    c['grid']={'columns':4,'rows':5}
    c['pages']=[{'id': el['page'], 'items': []}]
    els(el)(c)
add(V,'card-status.json',m(lambda c:_card_example(c,_status)),'valid: reflow-widgets.md §8.1 Example Co status card at FL_CARDS_READOUT','both','reflow-widgets.md §8.1','#360')
add(V,'card-usage.json',m(lambda c:_card_example(c,_usage)),'valid: reflow-widgets.md §8.2 M1 Agent usage card at FL_CARDS_READOUT','both','reflow-widgets.md §8.2','#360')
add(V,'card-header-false-openurl.json',m(els(_card(requires=6, header=False, capabilities=[{'kind':'ui.openUrl'}]))),'valid with a warning: header false is ignored because the card opens links','both','reflow-widgets.md §4.5','#360')
add(V,'card-header-false-surface-none.json',m(els(_card(requires=6, header=False, surface='none'))),'valid with a warning: surface none cannot pair with header false, default surface is kept','both','reflow-widgets.md §4.5','#360')
add(V,'card-surface-none-short.json',m(els(_card(requires=6, h=1, surface='none'))),'valid with a warning: surface none needs the header row, a 1-row card has no room, default surface is used','both','ux.md §17.9','#362')
add(V,'card-below-minspan.json',m(els(_card(requires=4, w=2, h=1, minSpan={'w':3,'h':2}))),'valid with a warning: span below minSpan still renders at its own span','both','ux.md §17.10','#362')
add(V,'card-auto-scrim.json',m(els(_card(requires=6, layers=[{'kind':'picture','src':'photo.webp'},{'kind':'content'}]))),'valid with a warning: default scrim on a picture directly under content','both','reflow-widgets.md §4.4','#360')
add(I,'card-readout-requires-4.json',m(els(_card(requires=4, header=False))),'invalid, B2: readout keys need requires 6','kotlin','reflow-widgets.md §12','#360')
add(I,'card-second-content.json',m(els(_card(requires=6, layers=[{'kind':'content'},{'kind':'content'}]))),'invalid, B2: only one content layer','both','reflow-widgets.md §4.4','#360')
add(I,'card-remote-src.json',m(els(_card(requires=6, layers=[{'kind':'picture','src':'https://example.com/x.webp'}]))),'invalid, B2: picture src cannot be a web address','both','reflow-widgets.md §4.4','#360')
add(I,'card-secret-url.json',m(els(_card(requires=6, capabilities=[{'kind':'ui.openUrl'}], layouts={'1x1':[
    {'type':'text','text':'go','tap':{'kind':'ui.openUrl','url':'https://example.com/${secret:ha}'}},
    {'type':'text','text':'go2','tap':{'kind':'ui.openUrl','url':'https://example.com/{secret:ha}'}}]}))),
    'invalid, B2: leftover ${secret:…} and {secret:…} in tap urls are load errors','both','reflow-widgets.md §5.1','#360')
add(I,'card-segments-21.json',m(els(_card(requires=6, layouts={'1x1':[{'type':'progress','value':0.5,'segments':21}]}))),
    'invalid, B2: progress segments is at most 20','both','reflow-widgets.md §4.2','#360')
add(I,'card-summary-121.json',m(els(_card(requires=6, summary='x'*121))),
    'invalid, B2: summary is at most 120 characters','both','reflow-widgets.md §4','#360')
add(I,'card-thresholds-6.json',m(els(_card(requires=6, layouts={'1x1':[{'type':'progress','value':1,'thresholds':[
    {'from':0,'tone':'accent'},{'from':10,'tone':'ok'},{'from':20,'tone':'warn'},{'from':30,'tone':'error'},{'from':40,'tone':'muted'},{'from':50,'tone':'accent'}]}]}))),
    'invalid, B2: thresholds allows at most 5 entries','both','reflow-widgets.md §4.2','#360')
add(I,'card-thresholds-from.json',m(els(_card(requires=6, layouts={'1x1':[{'type':'progress','value':1,'thresholds':[{'from':75,'tone':'warn'}]}]}))),
    'invalid, B2: the first thresholds from must be 0','kotlin','reflow-widgets.md §4.2','#360')

add(I,'number-too-large.json',raw_nums(copy.deepcopy(B),'x-n',['1e309']),'B2: x-n[0] is outside the double range; the phone could not write it back','kotlin','#113','')
# #120: not RFC 8259 numbers; the phone's pre-scan rejects them like json.loads (full list: test-fixtures/json-numbers.json).
add(I,'number-leading-zero.json',raw_nums(copy.deepcopy(B),'x-n',['00']),'parse error, B1: leading zero','parser','#120','')
add(I,'number-bare-minus.json',raw_nums(copy.deepcopy(B),'x-n',['-']),'parse error, B1: a bare minus is not a number','parser','#120','')
# #298 NW-1: hosted appWidget (feature level 5; docs/design/native-widgets.md §2.1-§2.2). Schema only, no host yet.
_aw = lambda **kw: {**{'id':'w-weather','type':'appWidget','requires':5,'page':'home','x':0,'y':1,'w':2,'h':1,
    'content':{'provider':{'package':'com.example.weather','class':'com.example.weather.WeatherWidget'}}}, **kw}
add(V,'appwidget-personal.json',m(els(_aw(enabled=True, content={'provider':{'package':'com.example.weather','class':'.WeatherWidget'},'profile':'personal','label':'Weather'}))),
    'valid: a level-5 appWidget; a v1.0.0 (level 4) phone skips it with an Update the app warning and keeps its cells','both','native-widgets.md §2.2','#298')
add(V,'appwidget-work.json',m(els(_aw(content={'provider':{'package':'com.google.android.calendar','class':'com.android.calendar.widget.CalendarAppWidgetProvider'},'profile':'work'}))),
    'valid: profile work is valid in the file (not hosted in this milestone, D3)','both','native-widgets.md §2.3','#298')
add(V,'appwidget-key-order.json',m(els({'x-note':'mine','content':{'label':'Weather','profile':'personal','provider':{'class':'.W','package':'com.example.weather'}},
    'h':1,'w':2,'y':1,'x':0,'page':'home','enabled':True,'requires':5,'type':'appWidget','id':'w-weather'})),
    'valid: appWidget keys are written back in canonical order, x- keys last','both','#298','')
add(I,'appwidget-no-class.json',m(els(_aw(content={'provider':{'package':'com.example.weather'}}))),'invalid, B2: provider needs package and class','both','native-widgets.md §2.2','#298')
add(I,'appwidget-style.json',m(els(_aw(style={'padding':8}))),'invalid, B2: appWidget does not support style yet (plain sentence)','both','native-widgets.md §2.2','#298, Pragma #297')
add(I,'appwidget-requires-4.json',m(els(_aw(requires=4))),'invalid, B2: an appWidget needs requires 5','both','native-widgets.md §2.1','#298')
# #364 RW-5: the six `Reflow Launcher` picker recipes (RecipeEdits.kt), every one Show-only; a JVM test pins RecipeEdits to this file.
def _recipe(i, x, y, w, h, **k): return dict({'id':'w-'+i,'type':'card','requires':6,'page':'home','x':x,'y':y,'w':w,'h':h}, **k)
_recipes = [
    _recipe('clock',0,2,2,2,title='Clock',header=False,summary='{time}, {date}',layouts={
        '2x1':[{'type':'text','role':'display','text':'{time}','align':'center'}],
        '2x2':[{'type':'column','children':[{'type':'text','role':'display','text':'{time}','align':'center'},{'type':'text','role':'body','text':'{date}','align':'center'}]}]}),
    _recipe('battery',2,2,2,2,title='Battery',summary='{battery} percent, {batteryState}',layouts={
        '2x1':[{'type':'progress','label':'{battery}%','value':'{batteryFraction}','max':1}],
        '2x2':[{'type':'column','children':[{'type':'text','role':'display','text':'{battery}%'},{'type':'progress','value':'{batteryFraction}','max':1},{'type':'text','role':'caption','text':'{batteryState}'}]}]}),
    _recipe('alarm',0,4,2,1,title='Next alarm',summary='{nextAlarm|default:No alarm set}',layouts={'2x1':[{'type':'text','role':'display','text':'{nextAlarm|default:No alarm set}'}]}),
    _recipe('note',2,4,2,2,title='Note',summary='Your note goes here. Change it in your layout file.',layouts={'2x2':[{'type':'text','role':'body','text':'Your note goes here. Change it in your layout file.','maxLines':6}]}),
    _recipe('glance',0,6,4,1,title='At a glance',header=False,summary='{time}, {date}, {nextAlarm}, {batteryState}',layouts={
        '4x1':[{'type':'row','children':[{'type':'text','role':'title','text':'{time}'},{'type':'text','role':'body','text':'{date}','weight':1},
                                         {'type':'text','role':'caption','text':'{nextAlarm}'},{'type':'text','role':'caption','text':'{batteryState}','align':'end'}]}]}),
    _recipe('search',0,7,4,1,title='Search',header=False,summary='Search apps',capabilities=[{'kind':'ui.openDrawer'}],layouts={
        '4x1':[{'type':'tile','tap':{'kind':'ui.openDrawer'},'children':[{'type':'text','role':'body','text':'Search apps'}]}]}),
]
add(V,'card-recipes.json',m(lambda c:(_grid12(c), els(*_recipes)(c))),'valid: the six Reflow Launcher recipes (clock, battery, next alarm, note, At a glance, search bar); ambient tokens and ui.openDrawer need no consent','both','reflow-widgets.md §9','#364')
add(V,'card-opendrawer-keyboard-false.json',m(els(_card(requires=6, capabilities=[{'kind':'ui.openDrawer'}], layouts={'1x1':[{'type':'button','label':'Apps','tap':{'kind':'ui.openDrawer','keyboard':False}}]}))),'valid: ui.openDrawer with keyboard false (true when left out)','both','reflow-widgets.md §9, C10','#364')
add(I,'card-opendrawer-undeclared.json',m(els(_card(requires=6, layouts={'1x1':[{'type':'button','label':'Apps','tap':{'kind':'ui.openDrawer'}}]}))),'invalid, B2: a ui.openDrawer tap needs the ui.openDrawer capability','both','reflow-widgets.md §9, C10','#364')
add(I,'card-opendrawer-keyboard-text.json',m(els(_card(requires=6, capabilities=[{'kind':'ui.openDrawer'}], layouts={'1x1':[{'type':'button','label':'Apps','tap':{'kind':'ui.openDrawer','keyboard':'yes'}}]}))),'invalid, B2: keyboard must be true or false','both','reflow-widgets.md §9, C10','#364')
add(I,'appwidget-no-requires.json',m(lambda c:(els(_aw())(c), c['elements'][0].pop('requires'))),'invalid, B2: an appWidget must set requires 5','both','native-widgets.md §2.1','#298')
add(I,'appwidget-bad-profile.json',m(els(_aw(content={'provider':{'package':'com.example.weather','class':'.W'},'profile':'private'}))),'invalid, B2: profile is personal or work','both','native-widgets.md §2.2','#298')
add(I,'appwidget-content-x-key.json',m(els(_aw(content={'provider':{'package':'com.example.weather','class':'.W'},'x-note':'mine'}))),'invalid, B2: x- keys are allowed only at the element top level, not in content','both','native-widgets.md §2.2','#298')
add(I,'appwidget-provider-x-key.json',m(els(_aw(content={'provider':{'package':'com.example.weather','class':'.W','x-note':'mine'}}))),'invalid, B2: no x- keys inside provider','both','native-widgets.md §2.2','#298')
add(I,'appwidget-label-41.json',m(els(_aw(content={'provider':{'package':'com.example.weather','class':'.W'},'label':'x'*41}))),'invalid, B2: label is at most 40 characters','both','native-widgets.md §2.2','#298')
add(I,'appwidget-overlap.json',m(els(_aw(), _aw(id='w-two', x=1))),'invalid, B2: two appWidgets in one cell','kotlin','native-widgets.md §2.3','#298')
add(I,'appwidget-outside-grid.json',m(els(_aw(x=3))),'invalid, B2: x + w past the grid','kotlin','native-widgets.md §2.3','#298')
# #366 RW-7 schema step: M2 keys at FL_FETCH (7), in valid/ and invalid/ since the #370 bump.
def _fetch(sources, origins=('https://ha.example.com',), secrets=('ha',), requires=7, **kw):
    cap={'kind':'net.fetch','origins':list(origins)}
    if secrets is not None: cap['secrets']=list(secrets)
    return _card(requires=requires, capabilities=[{'kind':'data.file'}, cap], data={'staleAfter':'PT15M','sources':sources}, **kw)
_ha={'name':'usage','url':'https://ha.example.com/api/states/sensor.example_status','every':'PT5M','auth':[{'secret':'ha','as':'bearer'}]}
addf(FV,'card-fetch-ha.json',m(els(_fetch([_ha,{'name':'wx','url':'https://api.example.com/v1/current?units=metric','every':'PT15M','auth':[{'secret':'wx-key','as':'query','name':'appid'}]}],
    origins=('https://ha.example.com','https://api.example.com'),secrets=('ha','wx-key')))),'valid: reflow-widgets.md §5 sources, a bearer secret for Home Assistant and a query secret','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-origin-spellings.json',m(els(_fetch([{'name':'usage','url':'https://HA.EXAMPLE/api/states/x'}],origins=('https://ha.example:443/',),secrets=None))),'valid: https://ha.example:443/ and https://HA.EXAMPLE are one canonical origin','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-caps.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{**{'X-H%d'%i:'v' for i in range(7)},'X-Big':'a'*1024}}],secrets=None))),'valid: eight headers and a 1024-byte value are accepted, no warning','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-multibyte.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Name':'é'*512}}],secrets=None))),'valid: 512 two-byte characters are exactly 1024 UTF-8 bytes','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-origins-8.json',m(els(_fetch([{'name':'usage','url':'https://o0.example.com/x'}],origins=tuple('https://o%d.example.com'%i for i in range(8)),secrets=None))),'valid: eight origins is the cap','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-secrets-8.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'s-0','as':'bearer'}]}],secrets=tuple('s-%d'%i for i in range(8))))),'valid: eight secret names is the cap','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-auth-4.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header','name':'X-A%d'%i} for i in range(4)]}]))),'valid: four auth entries is the cap','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-sources-6.json',m(els(_fetch([dict(_ha, name='s%d'%i) for i in range(6)]))),'valid: six sources is the cap','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-auth-twice.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'bearer'}],'headers':{'authorization':'Basic x'}},_ha|{'name':'other'}]))),'valid with a warning: bearer plus a raw Authorization header skips only that source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-name-twice.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header','name':'x-api-key'},{'secret':'ha','as':'header','name':'X-Api-Key'}]}]))),'valid with a warning: two auth entries name x-api-key and X-Api-Key, so the source is skipped','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-query-twice.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'query','name':'appid'},{'secret':'ha','as':'query','name':'appid'}]}]))),'valid with a warning: a query name set by two auth entries skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-query-in-url.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x?appid=1','auth':[{'secret':'ha','as':'query','name':'appid'}]}]))),'valid with a warning: the declared query name is already in the url, so the source is not used','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-headers-9.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-H%d'%i:'v' for i in range(9)}}],secrets=None))),'valid with a warning: a ninth header skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-1025.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Big':'a'*1025}}],secrets=None))),'valid with a warning: a 1025-byte header value skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-multibyte-1026.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Name':'é'*513}}],secrets=None))),'valid with a warning: 513 two-byte characters are 1026 UTF-8 bytes, over the cap','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-template.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Example':'{data:x}'}}],secrets=None))),'valid with a warning: a template in a header value skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-secret-ref.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Example':'${secret:ha}'}}]))),'valid with a warning: a secret reference in a header value skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FV,'card-fetch-header-control.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'X-Example':'a\r\nX-Evil: 1'}}],secrets=None))),'valid with a warning: a control character in a header value skips the source','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-requires-6.json',m(els(_fetch([_ha],requires=6))),'invalid, B2: net.fetch and data.sources need requires 7','kotlin','reflow-widgets.md §3 C9','#366')
addf(FI,'card-fetch-secret-unlisted.json',m(els(_fetch([_ha],secrets=('other',)))),'invalid, B2: the auth secret is not listed in the net.fetch capability','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-reserved-header-auth.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header','name':'Cookie'}]}]))),'invalid, B2: Cookie is a reserved header name in auth','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-reserved-header-proxy.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header','name':'Proxy-Authorization'}]}]))),'invalid, B2: any Proxy-* header name is reserved','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-reserved-header-headers.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','headers':{'HOST':'x'}}],secrets=None))),'invalid, B2: a reserved header name in headers is refused like one in auth','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-url-template.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/{data:path}'}],secrets=None))),'invalid, B2: a source url must be fixed text','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-url-secret-ref.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x?k=${secret:ha}'}]))),'invalid, B2: a secret reference in the url is refused; secrets go in auth','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-url-other-origin.json',m(els(_fetch([{'name':'usage','url':'https://other.example.com/x'}],secrets=None))),'invalid, B2: the url origin must be one of the net.fetch origins','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-origin-path.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x'}],origins=('https://ha.example.com/api',),secrets=None))),'invalid, B2: an origin has no path','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-origin-userinfo.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x'}],origins=('https://user@ha.example.com',),secrets=None))),'invalid, B2: an origin has no userinfo','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-bearer-name.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'bearer','name':'X'}]}]))),'invalid, B2: bearer takes no name','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-header-no-name.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header'}]}]))),'invalid, B2: a header auth entry needs a name','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-sources-no-capability.json',m(els(_card(requires=7,data={'sources':[{'name':'usage','url':'https://ha.example.com/x'}]}))),'invalid, B2: data.sources needs a net.fetch capability','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-sources-empty.json',m(els(_fetch([]))),'invalid, B2: sources must have at least 1 entry','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-sources-7.json',m(els(_fetch([dict(_ha, name='s%d'%i) for i in range(7)]))),'invalid, B2: at most 6 sources','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-auth-5.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'header','name':'X-A%d'%i} for i in range(5)]}]))),'invalid, B2: at most 4 auth entries','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-origins-9.json',m(els(_fetch([{'name':'usage','url':'https://o0.example.com/x'}],origins=tuple('https://o%d.example.com'%i for i in range(9)),secrets=None))),'invalid, B2: at most 8 origins','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-secrets-9.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'s-0','as':'bearer'}]}],secrets=tuple('s-%d'%i for i in range(9))))),'invalid, B2: at most 8 secret names','kotlin','reflow-widgets.md §5','#366')
addf(FI,'card-fetch-reject-and-skip.json',m(els(_fetch([{'name':'usage','url':'https://ha.example.com/x','auth':[{'secret':'ha','as':'bearer'}],'headers':{**{'X-H%d'%i:'v' for i in range(9)},'X-T':'{data:x}'}}],secrets=('other',)))),'invalid, B2: a reject-class fault (secret not listed) beats a skip-class fault (ninth header, template)','kotlin','reflow-widgets.md §5','#366')

# #474 S1: widgetStack at FL_WIDGET_STACK (8), docs/design/widget-stacks.md §2.
def _ws_aw(id='m-weather', **kw):
    d={'id':id,'type':'appWidget','content':{'provider':{'package':'com.example.weather','class':'.WeatherWidget'}}}
    d.update(kw); return d
def _ws_card(id='m-status', **kw):
    d={'id':id,'type':'card','title':'Status','layouts':{'4x2':[{'type':'metric','label':'Monitors','value':'{data:monitors.summary}'}]}}
    d.update(kw); return d
def _ws(members, id='stack-glance', requires=8, x=0, y=2, w=4, h=2, **kw):
    d={'id':id,'type':'widgetStack','page':'home','x':x,'y':y,'w':w,'h':h,'members':members}
    if requires is not None: d['requires']=requires
    d.update(kw); return d
add(V,'widgetstack-mixed.json',m(els(_ws([_ws_aw(),_ws_card(requires=6)]))),'valid: mixed appWidget + card stack (WS-1)','both','widget-stacks.md §2','#474')
add(V,'widgetstack-single-member.json',m(els(_ws([_ws_aw()]))),'valid: 1-member widget stack (WS-6)','both','widget-stacks.md §2','#474')
add(V,'widgetstack-key-order.json',m(els({'members':[{'content':{'label':'Forecast','provider':{'class':'.WeatherWidget','package':'com.example.weather'}},'type':'appWidget','id':'m-weather'}],'x-note':'reordered','h':2,'w':4,'y':2,'x':0,'page':'home','type':'widgetStack','id':'stack-order'})),'valid: out-of-order keys, optional requires omitted, canonicalised on write','both','widget-stacks.md §2','#474')
add(V,'widgetstack-member-requires-9.json',m(els(_ws([_ws_aw(),{'id':'m-future','type':'futureWidget','requires':9,'extra':True}]))),'valid with a warning: member requires above level 8 is skipped inside the stack and kept verbatim','both','widget-stacks.md §2.1','#474')
def _ws_member_ov(c):
    els(_ws([_ws_aw(),_ws_card()]))(c)
    c['pages'][0]['overrides']={'m-weather':{'enabled':False}}
add(V,'widgetstack-member-override.json',m(_ws_member_ov),'valid with a warning: page override naming a stack member id is ignored','both','widget-stacks.md §2.3','#474')
add(I,'widgetstack-empty-members.json',m(els(_ws([]))),'invalid, B2: empty members array (WS-2)','both','widget-stacks.md §2.2','#474')
add(I,'widgetstack-9-members.json',m(els(_ws([_ws_aw(id=f'm-w{i}') for i in range(9)]))),'invalid, B2: 9 members exceeds max 8 (WS-2)','both','widget-stacks.md §2.2','#474')
add(I,'widgetstack-nested.json',m(els(_ws([_ws([_ws_aw(id='m-inner')],id='stack-inner',requires=None)]))),'invalid, B2: nested widgetStack member (WS-2)','both','widget-stacks.md §2.2','#474')
add(I,'widgetstack-bad-member-type.json',m(els(_ws([{'id':'m-app','type':'app','package':'com.example.app'}]))),'invalid, B2: non-appWidget/card member type (WS-2)','both','widget-stacks.md §2.2','#474')
add(I,'widgetstack-member-placement.json',m(els(_ws([_ws_aw(page='home',x=0,y=2,w=4,h=2)]))),'invalid, B2: placement keys on a stack member (WS-2)','both','widget-stacks.md §2.2','#474')
add(I,'widgetstack-duplicate-id.json',m(els(_aw(id='dup-widget',x=0,y=4,w=2,h=1),_ws([_ws_aw(id='dup-widget')]))),'invalid, B2: duplicate id between a stack member and a top-level element (WS-3)','kotlin','widget-stacks.md §2.2','#474')
def _ws_over_32(c):
    c['grid']={'columns':12,'rows':12}
    top=[_aw(id=f'w-{i}',x=i%12,y=2+(i//12),w=1,h=1) for i in range(30)]
    top.append(_ws([_ws_aw(id=f'm-{i}') for i in range(3)],id='stack-cap',x=0,y=10,w=4,h=2))
    c['elements']=top
add(I,'widgetstack-over-32.json',m(_ws_over_32),'invalid, B2: 30 top-level elements plus a stack of 3 members exceeds 32 cap (WS-4)','kotlin','widget-stacks.md §2.2','#474')
RULES={'number-too-large.json':'number-range','widgetstack-duplicate-id.json':'duplicate-ids','widgetstack-over-32.json':'element-total','token-unknown.json':'template-grammar','token-letter.json':'template-grammar','token-run.json':'template-grammar','token-unclosed.json':'template-grammar','token-stray.json':'template-grammar','token-pattern-long.json':'template-grammar','token-pattern-on-page.json':'template-grammar','tokens-many.json':'template-grammar','override-bad-template.json':'template-grammar','titlebar-twice.json':'single-title-bar','duplicate-id.json':'duplicate-ids','overlapping-cells.json':'overlapping-cells','cell-outside-grid.json':'cell-outside-grid','2016-items.json':'item-total','duplicate-key.json':'duplicate-keys','depth-17.json':'parser-depth','deep-nesting.json':'parser-depth','size-just-over-2mib.json':'byte-cap','nul-in-label.json':'nul-or-encoding','invalid-utf8.json':'nul-or-encoding','lone-surrogate.json':'nul-or-encoding','utf16.json':'nul-or-encoding','element-overlaps-item.json':'overlapping-cells','element-overlaps-element.json':'overlapping-cells','element-outside-grid.json':'cell-outside-grid','element-duplicate-id.json':'duplicate-ids','card-tap-undeclared.json':'card-capability-ref','card-opendrawer-undeclared.json':'card-capability-ref','card-readout-requires-4.json':'card-readout','card-thresholds-from.json':'card-readout','appwidget-overlap.json':'overlapping-cells','appwidget-outside-grid.json':'cell-outside-grid'}
for e in man:
    r=RULES.get(e['file'].split('/')[1])
    if r: e['kotlinOnly']=r; e['layer']='kotlin-only'
json.dump(man,open('test-fixtures/configs/manifest.json','w'),indent=2,ensure_ascii=False); open('test-fixtures/configs/manifest.json','a').write('\n')
