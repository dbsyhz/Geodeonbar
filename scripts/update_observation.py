"""관측 E.G.O 기프트 목록(observation.json)을 만들고 아이콘을 채운다.

출처
- 관측 테이블, 기프트 등급, 영어 이름: LEAGUE-OF-NINE/openlethe 의 게임 정적 데이터
- 한국어 이름, 키워드 이름: LocalizeLimbusCompany/LocalizeLimbusCompany 의 KR 폴더
  (중국어 번역 프로젝트가 대조용으로 올려두는 게임 원문). 여기 없는 이름은
  data/gift_names_ko.json(한국 도감 사이트에서 읽어 둔 표)으로 채운다.
- 아이콘: 영문 위키(wiki.gg, fandom)의 MediaWiki API

두 저장소는 git 으로 필요한 파일만 받는다(얕은 복제 + sparse checkout).
가져오기에 실패하면 observation.json 을 건드리지 않고 경고만 남긴다.
이미 설치된 예전 앱은 이 파일을 읽지 않으므로 packs.json 과 따로 둔다.
"""

import io
import json
import re
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
from pathlib import Path

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
OBS_PATH = ASSET_DIR / "observation.json"
PACKS_PATH = ASSET_DIR / "packs.json"
ICONS_DIR = ASSET_DIR / "icons"
KO_NAMES_PATH = Path("data/gift_names_ko.json")

OPENLETHE = "https://github.com/LEAGUE-OF-NINE/openlethe"
OL_STATIC = "src/OpenLethe.Resources/StaticData/static-data"
OL_EN = "src/OpenLethe.Resources/Localize/en"
LLC = "https://github.com/LocalizeLimbusCompany/LocalizeLimbusCompany"

WIKI_APIS = [
    ("wiki.gg", "https://limbuscompany.wiki.gg/api.php"),
    ("fandom", "https://limbuscompany.fandom.com/api.php"),
]
USER_AGENT = "Geodeonbar-DataBot/1.0 (+https://github.com/dbsyhz/Geodeonbar)"

# 관측 목록이 이보다 작으면 원본이 깨진 것으로 보고 쓰지 않는다.
MIN_GIFTS = 150
# 지난 버전보다 이만큼 넘게 줄면 쓰지 않는다.
MAX_SHRINK = 0.2
# 한 번에 받을 아이콘 수 상한. 위키에 부담을 주지 않도록 나눠 받는다.
MAX_ICONS_PER_RUN = 400


def warn(msg: str):
    print(f"::warning::{msg}")


def sparse_clone(url: str, patterns: list[str], dest: Path) -> str:
    """필요한 경로만 받는다. 받은 커밋 해시를 돌려준다."""
    run = lambda *a, cwd=None: subprocess.run(a, cwd=cwd, check=True, capture_output=True, text=True)
    run("git", "clone", "--depth", "1", "--filter=blob:none", "--no-checkout", url, str(dest))
    run("git", "sparse-checkout", "init", "--no-cone", cwd=dest)
    run("git", "sparse-checkout", "set", "--no-cone", *patterns, cwd=dest)
    run("git", "checkout", cwd=dest)
    return run("git", "rev-parse", "HEAD", cwd=dest).stdout.strip()


def load_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


HANGUL = re.compile(r"[\uac00-\ud7a3]")


def names_from(paths, english=False) -> dict[int, str]:
    """dataList 의 id -> name. 거울던전 파일을 먼저 본다.

    영어 쪽은 번역이 안 된 채 한국어가 남아 있는 파일이 있어서(EN_EGOgift.json 등)
    한글이 섞인 이름은 버린다.
    """
    out: dict[int, str] = {}
    for p in sorted(paths, key=lambda p: ("MirrorDungeon" not in p.name, p.name)):
        try:
            data = load_json(p)
        except Exception:
            continue
        for d in data.get("dataList", []):
            name = (d.get("name") or "").strip()
            if english and HANGUL.search(name):
                continue
            if isinstance(d.get("id"), int) and name:
                out.setdefault(d["id"], name)
    return out


def norm(text: str) -> str:
    return re.sub(r"""[\s·•.,:;'"!?()\[\]\-_&]+""", "", text or "").lower()


def pick_latest_table(folder: Path):
    """mdN 숫자가 가장 큰 관측 테이블과 그 안의 가장 최신 시즌을 고른다."""
    files = []
    for f in folder.glob("*.json"):
        m = re.search(r"md(\d+)", f.stem)
        if m:
            files.append((int(m.group(1)), f))
    if not files:
        return None, None
    _, path = max(files)
    rows = load_json(path).get("list", [])
    if not rows:
        return None, None
    return path, max(rows, key=lambda r: r.get("mirrordungeonId", 0))


def tier_of(tags) -> int | None:
    for t in tags or []:
        m = re.fullmatch(r"TIER_(\d)", t)
        if m:
            return int(m.group(1))
    return None


def build(work: Path):
    ol = work / "openlethe"
    llc = work / "llc"
    ol_rev = sparse_clone(OPENLETHE, [
        f"/{OL_STATIC}/mirror-dungeon-egogift-observation-data/",
        f"/{OL_STATIC}/ego-gift-mirrordungeon/",
        f"/{OL_EN}/EN_EGOgift*",
    ], ol)
    llc_rev = sparse_clone(LLC, ["/KR/EGOgift*", "/KR/EgoGiftCategory.json"], llc)

    table_path, season = pick_latest_table(ol / OL_STATIC / "mirror-dungeon-egogift-observation-data")
    if season is None:
        warn("관측 테이블을 찾지 못했습니다")
        return None

    gift_rows = {}
    for f in (ol / OL_STATIC / "ego-gift-mirrordungeon").glob("*.json"):
        for row in load_json(f).get("list", []):
            if isinstance(row.get("id"), int):
                gift_rows.setdefault(row["id"], row)

    en = names_from((ol / OL_EN).glob("EN_EGOgift*.json"), english=True)
    ko = names_from((llc / "KR").glob("EGOgift*.json"))
    # 번역 프로젝트 KR 원문은 2026-08 이후 갱신이 멈췄다. 거기 없는 이름은
    # 한국 도감 사이트에서 읽어 둔 표(data/gift_names_ko.json)로 채운다.
    if KO_NAMES_PATH.exists():
        extra = load_json(KO_NAMES_PATH).get("names", {})
        for k, v in extra.items():
            if k.isdigit() and v and int(k) not in ko:
                ko[int(k)] = v
    labels = {}
    cat = llc / "KR" / "EgoGiftCategory.json"
    if cat.exists():
        labels = {d["id"]: d["name"] for d in load_json(cat).get("dataList", []) if d.get("id")}

    # packs.json 에 이미 있는 기프트는 그 아이콘 파일과 id 를 그대로 쓴다.
    pack_gifts = {}
    if PACKS_PATH.exists():
        for pack in load_json(PACKS_PATH).get("packs", []):
            for g in pack.get("gifts", []):
                for n in [g.get("name", "")] + list(g.get("aliases") or []):
                    pack_gifts.setdefault(norm(n), g)

    groups, gifts, seen = [], [], set()
    for grp in season.get("observationEgoGiftDataList", []):
        key = grp.get("uiKeyword") or grp.get("egogiftKeyword") or "None"
        ids = [i for i in grp.get("egogiftIdList", []) if isinstance(i, int)]
        groups.append({"keyword": key, "label": labels.get(key, key), "gifts": [str(i) for i in ids]})
        for gid in ids:
            if gid in seen:
                continue
            seen.add(gid)
            name_ko, name_en = ko.get(gid), en.get(gid)
            linked = pack_gifts.get(norm(name_ko)) if name_ko else None
            entry = {
                "id": str(gid),
                "name": name_ko or name_en or str(gid),
                "name_en": name_en or "",
                "tier": tier_of(gift_rows.get(gid, {}).get("tag")),
                "icon": (linked or {}).get("icon") or f"icons/egogift_{gid}.png",
            }
            if not name_ko:
                entry["name_missing_ko"] = True
            if linked:
                entry["pack_gift_id"] = linked.get("id")
            gifts.append(entry)

    costs = [c.get("starlightCost") for c in sorted(
        season.get("observationEgoGiftCostDataList", []), key=lambda c: c.get("egogiftCount", 0))]

    return {
        "season": season.get("mirrordungeonId"),
        "max_select": len(costs) or 3,
        "starlight_costs": costs,
        "groups": groups,
        "gifts": gifts,
        "sources": {
            "table": f"{OPENLETHE}/blob/{ol_rev}/{table_path.relative_to(ol).as_posix()}",
            "names_en": f"{OPENLETHE}/tree/{ol_rev}/{OL_EN}",
            "names_ko": f"{LLC}/tree/{llc_rev}/KR",
        },
    }


def fetch(url: str, as_json=False):
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=20) as resp:
        body = resp.read()
    return json.loads(body.decode("utf-8")) if as_json else body


def file_titles(name_en: str) -> list[str]:
    """위키의 기프트 아이콘 파일 이름 후보. 실제 이름은 "File:<영어 이름> Gift.png" 다."""
    bases = [name_en]
    straight = name_en.replace("\u2019", "'").replace("\u2018", "'")
    if straight != name_en:
        bases.append(straight)
    out = []
    for b in bases:
        b = re.sub(r"[#<>\[\]|{}/:]", "", b).strip()
        out.append(f"File:{b} Gift.png")
    return out


def wiki_icon_urls(api: str, gifts: list[dict]) -> dict[str, str]:
    """영어 이름 -> 아이콘 URL."""
    wanted = {}
    for g in gifts:
        for t in file_titles(g["name_en"]):
            wanted.setdefault(t, g["name_en"])
    params = urllib.parse.urlencode({
        "action": "query", "format": "json", "redirects": "1",
        "titles": "|".join(wanted), "prop": "imageinfo", "iiprop": "url",
    })
    data = fetch(f"{api}?{params}", as_json=True).get("query", {})
    back = {}
    for k in ("normalized", "redirects"):
        for r in data.get(k, []):
            back[r["to"]] = back.get(r["from"], r["from"])
    out = {}
    for page in data.get("pages", {}).values():
        info = page.get("imageinfo") or []
        if not info or not info[0].get("url"):
            continue
        title = back.get(page.get("title", ""), page.get("title", ""))
        name = wanted.get(title)
        if name:
            out.setdefault(name, info[0]["url"])
    return out


def fill_icons(gifts: list[dict]):
    from PIL import Image

    missing = [g for g in gifts if g["name_en"] and not (ASSET_DIR / g["icon"]).exists()]
    if not missing:
        print("Observation icons: all present")
        return
    missing = missing[:MAX_ICONS_PER_RUN]
    print(f"Observation icons missing: {len(missing)}")
    added, failed = 0, []
    for label, api in WIKI_APIS:
        if not missing:
            break
        found = {}
        for i in range(0, len(missing), 20):
            chunk = missing[i:i + 20]
            try:
                found.update(wiki_icon_urls(api, chunk))
            except Exception as e:
                warn(f"[{label}] 아이콘 목록 실패: {e}")
                break
            time.sleep(1)
        rest = []
        for g in missing:
            url = found.get(g["name_en"])
            if not url:
                rest.append(g)
                continue
            try:
                img = Image.open(io.BytesIO(fetch(url))).convert("RGBA")
                img.thumbnail((128, 128), Image.Resampling.LANCZOS)
                out = ASSET_DIR / g["icon"]
                out.parent.mkdir(parents=True, exist_ok=True)
                img.save(out, format="PNG", optimize=True)
                added += 1
            except Exception as e:
                print(f"  [{label}] {g['name_en']}: {e}")
                rest.append(g)
            time.sleep(0.3)
        print(f"[{label}] icons found {len(missing) - len(rest)}")
        missing = rest
    failed = [g["name_en"] for g in missing]
    print(f"Observation icons added: {added}")
    if failed:
        print(f"Observation icons not found ({len(failed)}): {', '.join(failed)}")


def main():
    ICONS_DIR.mkdir(parents=True, exist_ok=True)
    old = load_json(OBS_PATH) if OBS_PATH.exists() else None

    try:
        with tempfile.TemporaryDirectory() as tmp:
            new = build(Path(tmp))
    except Exception as e:
        warn(f"관측 데이터를 받지 못했습니다: {e}")
        return

    if new is None:
        return
    count = len(new["gifts"])
    if count < MIN_GIFTS:
        warn(f"관측 기프트가 {count}개뿐이라 반영하지 않습니다")
        return
    if old and len(old.get("gifts", [])) and count < len(old["gifts"]) * (1 - MAX_SHRINK) \
            and new["season"] == old.get("season"):
        warn(f"관측 기프트가 {len(old['gifts'])} -> {count}개로 크게 줄어 반영하지 않습니다")
        return

    if "--no-icons" not in sys.argv:
        fill_icons(new["gifts"])

    def body(d):
        return {k: v for k, v in (d or {}).items() if k not in ("version", "sources")}

    if old and body(old) == body(new):
        print(f"Observation: no changes (season {new['season']}, {count} gifts)")
        return
    new = {"version": int((old or {}).get("version", 0)) + 1, **new}
    OBS_PATH.write_text(json.dumps(new, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    ko_missing = sum(1 for g in new["gifts"] if g.get("name_missing_ko"))
    print(f"Updated observation.json v{new['version']}: season {new['season']}, "
          f"{count} gifts, {ko_missing} without Korean name")


if __name__ == "__main__":
    main()
