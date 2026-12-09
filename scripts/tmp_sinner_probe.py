import json, urllib.request, urllib.parse
UA = "Geodeonbar-DataBot/1.0 (+https://github.com/dbsyhz/Geodeonbar)"
API = "https://limbuscompany.wiki.gg/api.php"
def q(**p):
    p.update(action="query", format="json")
    u = API + "?" + urllib.parse.urlencode(p)
    with urllib.request.urlopen(urllib.request.Request(u, headers={"User-Agent": UA}), timeout=20) as r:
        return json.loads(r.read())
for t in ["LCB Sinner Yi Sang", "LCB Sinner Faust"]:
    d = q(titles=t, redirects=1, prop="images|pageimages", piprop="original", imlimit=100)
    print("==", t, json.dumps(d, ensure_ascii=False)[:2500])
d = q(list="allimages", aiprefix="LCB Sinner Yi", ailimit=50)
print("== allimages", json.dumps(d, ensure_ascii=False)[:2500])
d = q(list="search", srnamespace=6, srsearch="LCB Sinner Yi Sang", srlimit=30)
print("== search", json.dumps(d, ensure_ascii=False)[:2500])
