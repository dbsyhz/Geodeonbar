import json, os, urllib.request, urllib.parse
UA = "Geodeonbar-DataBot/1.0 (+https://github.com/dbsyhz/Geodeonbar)"
API = "https://limbuscompany.wiki.gg/api.php"
NAMES = ["Yi Sang","Faust","Don Quixote","Ryōshū","Meursault","Hong Lu","Heathcliff","Ishmael","Rodion","Sinclair","Outis","Gregor"]
def get(u):
    with urllib.request.urlopen(urllib.request.Request(u, headers={"User-Agent": UA}), timeout=30) as r:
        return r.read()
def info(titles):
    p = dict(action="query", format="json", redirects=1, prop="imageinfo", iiprop="url|size", titles="|".join(titles))
    return json.loads(get(API + "?" + urllib.parse.urlencode(p)))["query"]
os.makedirs("tmp_out", exist_ok=True)
kinds = ["", " Profile", " Icon", " Full"]
for i, n in enumerate(NAMES):
    titles = [f"File:LCB Sinner {n}{k}.png" for k in kinds]
    q = info(titles)
    for pg in q.get("pages", {}).values():
        ii = (pg.get("imageinfo") or [{}])[0]
        print(n, "|", pg.get("title"), ii.get("width"), ii.get("height"), ii.get("url"))
        url = ii.get("url")
        if url and (i == 0 or "Profile" in pg["title"] or pg["title"].endswith(f"{n}.png")):
            fn = pg["title"].replace("File:", "").replace(" ", "_")
            open(os.path.join("tmp_out", fn), "wb").write(get(url))
