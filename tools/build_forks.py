#!/usr/bin/env python3
"""
找出國道、快速道路、市區高架與匝道的所有分岔，整理成 app/src/main/assets/forks.txt（前方道路圖用）。
同時產生 docs/forks_missing.csv：缺路名、需要人工補的分岔。人工補正寫在 data/raw/fork_fix.csv。

一行一個分岔（同一分岔有兩條來路時分兩行），以 tab 分欄：
  代號  旗標(1 國道 2 橋段 4 來路是匝道)  目前道路  車道標記  來路線形(遠到近)  岔路1  岔路2 ...
岔路：種類(M 主線／R 匝道);路名;比對用別名(/ 分隔);出口編號;線形
線形：起點緯度,經度 Δ緯度,經度 ...（1e-5 度）
"""
import collections, csv, json, math, os, re
from build_express import load, simplify, EXP, RAW, ROOT

OUT = os.path.join(ROOT, "app", "src", "main", "assets", "forks.txt")
MISS = os.path.join(ROOT, "docs", "forks_missing.csv")
FIX = os.path.join(RAW, "fork_fix.csv")
LOOK = "請看路標"
SHORT = [("五股楊梅高架道路", "五楊高架"), ("汐止五股高架道路", "汐五高架"), ("中山高汐止五股高架橋", "汐五高架"),
         ("中山高速公路", "中山高"), ("福爾摩沙高速公路", "福高")]


def nd(p): return round(p[0] * 1e5), round(p[1] * 1e5)
def dist(a, b): return math.hypot((a[0] - b[0]) * 1.1132, (a[1] - b[1]) * 1.1132 * math.cos(math.radians(a[0] / 1e5)))
def brg(a, b): return math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0] / 1e5)), b[0] - a[0])) % 360
def adiff(a, b): return abs((a - b + 180) % 360 - 180)


class Edge:
    __slots__ = ("g", "kind", "tags", "len", "rev")
    def __init__(s, g, kind, tags, rev):
        s.g, s.kind, s.tags, s.rev = g, kind, tags, rev
        s.len = sum(dist(a, b) for a, b in zip(g, g[1:]))
    a = property(lambda s: s.g[0]); b = property(lambda s: s.g[-1])
    def head(s, m=25):                                  # 起點往前 m 公尺的方向
        d = 0
        for p, q in zip(s.g, s.g[1:]):
            d += dist(p, q)
            if d >= m: break
        return brg(s.g[0], q)
    def tail(s, m=25):
        d = 0
        for q, p in zip(s.g[::-1], s.g[::-1][1:]):
            d += dist(p, q)
            if d >= m: break
        return brg(p, s.g[-1])


def ways():
    """(線形, 種類, 標記)：F 國道、X 快速道路與市區高架、M 其他高架、R 匝道"""
    known, seen = set(), set()
    def put(g):
        g = [nd(p) for p in g]; known.update(g); seen.add((g[0], g[-1])); return g
    def snap(p):                    # osm_roads.txt 只有 6 位小數，再四捨五入可能差 1，對回原本的節點
        p = nd(p)
        if p in known: return p
        return next((q for dy in (0, -1, 1) for dx in (0, -1, 1) for q in [(p[0] + dy, p[1] + dx)] if q in known), p)
    for w, g, fwy in load():
        yield put(g), "F" if fwy else "X", w["tags"]
    for w in json.load(open(os.path.join(RAW, "osm_links.json"), encoding="utf-8"))["elements"]:
        if w["type"] != "way": continue
        yield put([(q["lat"], q["lon"]) for q in w["geometry"]]), "R", w["tags"]
    for l in open(os.path.join(RAW, "osm_roads.txt"), encoding="utf-8"):
        kind, one, name, g = l.rstrip("\n").split("\t")
        if kind == "G": continue
        g = [snap(tuple(map(float, p.split(",")))) for p in g.split(" ")]
        k = (g[0], g[-1])
        if k in seen or k[::-1] in seen: continue
        yield g, "R" if kind == "R" else "M", {"name": name, "oneway": "yes" if one == "1" else "no"}


def build_edges():
    raw = list(ways())
    use = collections.Counter(p for g, _, _ in raw for p in set(g))
    for g, _, _ in raw: use[g[0]] += 1; use[g[-1]] += 1
    edges = []
    for g, k, t in raw:
        g = [p for i, p in enumerate(g) if i == 0 or p != g[i - 1]]
        cut = [0] + [i for i in range(1, len(g) - 1) if use[g[i]] > 1] + [len(g) - 1]
        one = t.get("oneway"); implied = t.get("highway") in ("motorway", "motorway_link") and one != "no"
        for a, b in zip(cut, cut[1:]):
            if b <= a: continue
            s = g[a:b + 1]
            if one == "-1": edges.append(Edge(s[::-1], k, t, False)); continue
            edges.append(Edge(s, k, t, False))
            if not (one in ("yes", "true", "1") or implied): edges.append(Edge(s[::-1], k, t, True))
    return edges


def main_kind(e): return e.kind in "FXM"


def road_name(t, kind):
    """道路本身的名稱"""
    ref = t.get("ref", "").split(";")[0].strip()
    m = EXP.match(ref)
    if kind == "F" and ref: return f"國道{ref}號" if not ref.endswith("甲") else f"國道{ref}"
    if m: return f"台{m[1]}{m[2] or ''}線"
    return short(t.get("name:zh") or t.get("name", ""))


def short(s):
    for a, b in SHORT: s = s.replace(a, b)
    return s


def strip(s): return re.sub(r"(系統)?交流道$", lambda m: "系統" if m[1] else "", s.strip())


def dests(v): return [x.strip().replace(" ", "") for x in v.replace("；", ";").split(";") if x.strip()]


def join(d):
    d = [re.sub(r"\((?![東西南北]\))[^)]*\)", "", x) for x in d]
    d = [x for x in d if x]
    return "" if not d else d[0] if len(d) == 1 or len(d[0]) + len(d[1]) > 6 else d[0] + "・" + d[1]


def main():
    E = build_edges()
    out_, in_ = collections.defaultdict(list), collections.defaultdict(list)
    for e in E: out_[e.a].append(e); in_[e.b].append(e)
    exits = {}
    for n in json.load(open(os.path.join(RAW, "osm_links.json"), encoding="utf-8"))["elements"]:
        if n["type"] == "node" and n["tags"].get("ref"): exits[nd((n["lat"], n["lon"]))] = n["tags"]["ref"].split(";")[0]
    fixes = []
    if os.path.exists(FIX):
        for r in csv.reader(open(FIX, encoding="utf-8-sig")):
            try: fixes.append((nd((float(r[0]), float(r[1]))), r[2].split("|")))
            except (ValueError, IndexError): continue

    def twin(a, b): return a.g == b.g[::-1]
    def onward(e, lim=75): return [o for o in out_[e.b] if not twin(e, o) and adiff(e.tail(), o.head()) < lim]
    def is_fork(e): return len(onward(e)) >= 2

    def back(e, want):
        """從路段 e 的終點往回走；回傳線形（遠到近）、經過的路段（近到遠）、到前一分岔的距離"""
        path, w, L, prev, used = list(e.g), [e], e.len, None, {id(e)}
        while L < want:
            c = w[-1]
            cand = [(adiff(i.tail(), c.head()), i) for i in in_[c.a] if not twin(i, c) and id(i) not in used]
            cand = [(round(d / 10), 0 if main_kind(i) else 1, d, i) for d, i in cand if d <= 40]
            if not cand: break
            i = min(cand, key=lambda x: x[:3])[3]
            if prev is None and is_fork(i): prev = L
            path = i.g[:-1] + path; w.append(i); L += i.len; used.add(id(i))
        return path, w, prev

    def ahead(e, want):
        path, w, L, used = list(e.g), [e], e.len, {id(e)}
        while L < want:
            c = w[-1]; o = [x for x in onward(c, 70) if id(x) not in used]
            if not o: break
            x = min(o, key=lambda x: adiff(c.tail(), x.head()))
            path += x.g[1:]; w.append(x); L += x.len; used.add(id(x))
        return path, w

    def compass(e, far):
        """順著走 far 公尺後的大方向；東西和南北差不多時不說，免得和路標講的不同"""
        g, _ = ahead(e, far)
        y, x = (g[-1][0] - g[0][0]) * 1.1132, (g[-1][1] - g[0][1]) * 1.01
        ref = e.tags.get("ref", "").split(";")[0]
        if e.kind == "F" and ref in ("1", "3", "5"):        # 南北向的國道只說北、南；走東西向的路段不說
            return "" if abs(y) < 250 or abs(y) < 0.5 * abs(x) else "往北" if y > 0 else "往南"
        if e.kind == "F" and ref in ("2", "4", "6", "8", "10"):
            return "" if abs(x) < 250 or abs(x) < 0.5 * abs(y) else "往東" if x > 0 else "往西"
        if max(abs(x), abs(y)) < 250 or min(abs(x), abs(y)) > 0.7 * max(abs(x), abs(y)): return ""
        return ("往北" if y > 0 else "往南") if abs(y) > abs(x) else ("往東" if x > 0 else "往西")

    def leads_to(e, way=False):
        """匝道一路沒有其他分岔、最後接上哪條主線（由線形得知，不是猜的）；way=True 時加上方向"""
        L, c, used = e.len, e, {id(e)}
        while L < 2500:
            o = onward(c)
            if len(o) != 1 or id(o[0]) in used: return None
            c = o[0]; used.add(id(c)); L += c.len
            if main_kind(c): return (road_name(c.tags, c.kind) or None) if not way else compass(c, 5000)
        return None

    ends = {}
    f = os.path.join(RAW, "ramp_ends.txt")
    if os.path.exists(f):
        for l in open(f, encoding="utf-8"):
            k, *v = l.rstrip("\n").split("\t")
            ends[nd(tuple(map(float, k.split(","))))] = [(x.rsplit(":", 1)[0], int(x.rsplit(":", 1)[1])) for x in v]

    def street(e, way=False):
        """匝道盡頭接到的平面道路；接到不只一條路時，只有正前方那條明確才算"""
        L, c, used = e.len, e, {id(e)}
        while L < 2500:
            o = onward(c)
            if len(o) > 1: return None
            if not o: break
            if id(o[0]) in used or main_kind(o[0]): return None
            c = o[0]; used.add(id(c)); L += c.len
        v = ends.get(c.b)
        if not v: return None
        names = {n for n, _ in v}
        if way:                                               # 只能往一個方向走時才說方向
            hs = [h for _, h in v if adiff(h, c.tail()) < 120]
            if len(hs) != 1 or len(names) != 1: return ""
            q = (hs[0] + 45) % 90 - 45
            return "" if abs(q) > 35 else ("往北", "往東", "往南", "往西")[round(hs[0] / 90) % 4]
        if len(names) == 1: return next(iter(names))
        fwd = {n for n, h in v if adiff(h, c.tail()) <= 35}
        return next(iter(fwd)) if len(fwd) == 1 else None

    def reach(e):
        """這條岔路後面還會再分岔時，列出 2 公里內最後能到的所有地方；有任何一條查不到就放棄"""
        got, todo, seen = [], [(e, 0)], set()
        while todo:
            c, L = todo.pop(0)
            if id(c) in seen: continue
            seen.add(id(c)); L += c.len
            if main_kind(c): n = road_name(c.tags, c.kind)
            elif c.tags.get("destination"): n = join(dests(c.tags["destination"]))
            else:
                o = onward(c)
                if o and L < 2000: todo += [(x, L) for x in o]; continue
                v = {q for q, _ in ends.get(c.b, [])}
                n = next(iter(v)) if len(v) == 1 else ""
            if not n: return []
            if n not in got: got.append(n)
        return got

    # 和主線相連的匝道才算；一般路口的右轉專用道不要
    link = set(); q = [e for e in E if main_kind(e)]
    for nxt in (lambda e: out_[e.b], lambda e: in_[e.a]):
        seen = set(); todo = list(q)
        while todo:
            for i in nxt(todo.pop()):
                if not main_kind(i) and id(i) not in seen: seen.add(id(i)); todo.append(i)
        link |= seen

    rows, miss, st = [], [], collections.Counter()
    for e in E:
        br = onward(e)
        if len(br) < 2: continue
        # 同一條岔路重複出現（資料重疊）只留一條
        uniq = {}
        for b in br: uniq.setdefault((b.g[1]), b)
        br = list(uniq.values())
        if len(br) < 2 or len(br) > 4: continue
        path, w, prev = back(e, 900)
        if not main_kind(e):
            if id(e) not in link or sum(dist(a, b) for a, b in zip(path, path[1:])) < 120: continue
            if any(sum(x.len for x in ahead(b, 100)[1]) < 60 for b in br): continue
        # 只留 1300 公尺，夠用就好
        L = 0
        for i in range(len(path) - 1, 0, -1):
            L += dist(path[i - 1], path[i])
            if L > 1300: path = path[i - 1:]; break
        node, h = e.b, e.tail()
        def local(p):
            r = math.radians(brg(node, p) - h); d = dist(node, p); return d * math.sin(r), d * math.cos(r)
        def side(b):
            g, _ = ahead(b, 300); L = 0
            for p, q in zip(g, g[1:]):
                s = dist(p, q)
                if L + s >= 120:
                    t = (120 - L) / s; x0, x1 = local(p)[0], local(q)[0]; return x0 + (x1 - x0) * t
                L += s
            return local(g[-1])[0]
        br.sort(key=side)
        # 車道標記：往回 400 公尺，碰到前一個分岔就停
        lanes, dl, L = "", "", 0
        for i in w:
            if L > 0 and is_fork(i): break
            v = i.tags.get("turn:lanes", "") if not i.rev else ""
            if "left" in v or "right" in v:
                lanes = v; dl = i.tags.get("destination:lanes", ""); break
            L += i.len
            if L > 400: break
        # 每條岔路的名稱
        fix = next((f for p, f in fixes if dist(p, node) <= 15 and len(f) == len(br)), None)
        from_main = main_kind(e)
        by_lane = [None] * len(br)
        if dl and len(br) == 2 and len(dl.split("|")) == len(lanes.split("|")):
            tl, dv = lanes.split("|"), dl.split("|")
            hasR = any("right" in x for x in tl)
            sd = [1 if ("right" in x if hasR else "left" not in x) else 0 for x in tl]
            if sd == sorted(sd) and len(set(sd)) == 2:
                for k in (0, 1):
                    s = {dv[i] for i in range(len(tl)) if sd[i] == k and dv[i]}
                    if len(s) == 1: by_lane[k] = join(dests(next(iter(s))))
        here = "" if from_main else strip(short(e.tags.get("name:zh") or e.tags.get("name", "")))
        names, alts, exno = [], [], []
        for k, b in enumerate(br):
            t = b.tags; _, aw = ahead(b, 300)
            own = road_name(t, b.kind) if main_kind(b) else ""
            inter = strip(short(t.get("name:zh") or t.get("name", ""))) if not main_kind(b) else ""
            d = join(dests(t.get("destination", "")))
            if not d and not main_kind(b):
                for x in aw[1:]:                                  # 往前同一條匝道上才標的
                    if main_kind(x) or len(onward(aw[aw.index(x) - 1])) > 1: break
                    if x.tags.get("destination"): d = join(dests(x.tags["destination"])); break
            to = None if main_kind(b) else leads_to(b) or street(b)
            no = exits.get(node, "") if from_main and not main_kind(b) else ""
            if fix: n = fix[k].strip()
            elif main_kind(b): n = own or d
            # 從主線下交流道：路標上最大的是交流道名稱，配出口編號最好認
            elif from_main: n = inter or d or (by_lane[k] or "") or (to or "")
            # 已經在大湳的匝道上，岔路牌再寫「大湳」沒有意義
            else: n = d or (by_lane[k] or "") or (to or "") or (inter if inter != here else "")
            names.append(n); exno.append(no)
            a = set(dests(t.get("destination", "").replace("、", ";"))) | {own, inter, to or "", by_lane[k] or ""} | {t.get("name", ""), t.get("name:zh", "")}
            for r in t.get("destination:ref", "").split(";"):
                if EXP.match(r.strip()): a.add("台" + r.strip().lstrip("台") + "線")
            alts.append(sorted(x for x in a if x))
        # 名稱相同：主線改用道路名，匝道改用其他有根據的名稱；仍相同就請駕駛看路標
        if len(set(names)) < len(names) and not fix:
            was = list(names)
            for k, b in enumerate(br):
                if was.count(was[k]) > 1 and main_kind(b):
                    alt = short(b.tags.get("name:zh") or b.tags.get("name", "")); names[k] = alt if alt != was[k] else ""
            was = list(names)                                 # 還是同名：接同一條路的不同方向
            if len(was) == 2 and was[0] == was[1] and not any(main_kind(b) for b in br):
                pair = []
                for b in br:
                    t = leads_to(b)
                    pair.append(f"{t} {leads_to(b, True)}" if t and leads_to(b, True) else f"{street(b)} {street(b, True)}" if not t and street(b) and street(b, True) else "")
                if all(pair) and pair[0] != pair[1]: names = pair
        if len(set(names)) < len(names) and not fix and not any(main_kind(b) for b in br):
            far = [reach(b) for b in br]                      # 後面還會再分：寫出各自能到哪裡
            if all(0 < len(x) <= 2 for x in far) and len({frozenset(x) for x in far}) == len(br):
                names = ["・".join(x) for x in far]
                for a, x in zip(alts, far): a.extend(y for y in x if y not in a)
        names = [n if re.search("[\u4e00-\u9fff]", n) else "" for n in names]
        cnt = collections.Counter(names)
        names = [LOOK if not n or cnt[n] > 1 else n for n in names]
        cur = road_name(e.tags, e.kind) if from_main else strip(short(e.tags.get("name:zh") or e.tags.get("name", "")))
        if from_main and e.kind == "F":
            nm_ = short(e.tags.get("name:zh") or e.tags.get("name", ""))
            if nm_ in ("五楊高架", "汐五高架"): cur = (cur + " " + nm_).strip()
        if names.count(LOOK): miss.append((node, h, cur, names))
        st["主線" if from_main else "匝道"] += 1
        if LOOK not in names: st[("主線" if from_main else "匝道") + "名稱齊全"] += 1
        if "left" in lanes or "right" in lanes: st[("主線" if from_main else "匝道") + "有車道"] += 1

        def enc(g, tol):
            s = [nd(p) for p in simplify([(a / 1e5, b / 1e5) for a, b in g], tol)]
            return " ".join([f"{s[0][0]},{s[0][1]}"] + [f"{q[0]-p[0]},{q[1]-p[1]}" for p, q in zip(s, s[1:])])
        fl = (1 if e.kind == "F" else 0) | (2 if e.tags.get("bridge", "no") != "no" else 0) | (0 if from_main else 4)
        brs = [";".join(["M" if main_kind(b) else "R", names[k], "/".join(alts[k]).replace(";", " "), exno[k], enc(ahead(b, 340)[0], 1.5)]) for k, b in enumerate(br)]
        rows.append((node, h, "\t".join([f"{node[0]},{node[1]},{round(h)}", str(fl), cur, lanes, enc(path, 2.5)] + brs), names, lanes, cur))
    rows.sort(key=lambda r: (r[0], r[1]))
    os.makedirs(os.path.dirname(MISS), exist_ok=True)
    open(OUT, "w", encoding="utf-8").write("\n".join(r[2] for r in rows) + "\n")
    with open(MISS, "w", encoding="utf-8-sig", newline="") as f:
        c = csv.writer(f); c.writerow(["緯度", "經度", "左到右名稱（用|分隔）", "備註", "行進方位", "Google 地圖"])
        for n, h, cur, nm in sorted(miss, key=lambda x: (x[2], x[0])):
            c.writerow([n[0] / 1e5, n[1] / 1e5, "|".join("" if x == LOOK else x for x in nm), cur, round(h), f"https://www.google.com/maps?q={n[0]/1e5},{n[1]/1e5}"])
    print(len(rows), "個分岔", dict(st), os.path.getsize(OUT) // 1024, "KB，缺名稱", len(miss))
    return rows


if __name__ == "__main__":
    main()
