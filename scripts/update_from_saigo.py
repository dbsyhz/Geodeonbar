"""한국 도감 사이트(최애의 관리자)에서 새로 추가된 기프트·테마팩을 받아 온다.

https://saigo-no-dante.com/ko/mirror-dungeon 페이지는 화면을 그릴 때 E.G.O 기프트 표와
테마팩 표를 페이지 안(Next.js 의 self.__next_f 조각)에 실어 보낸다. 쿠키 없는 GET 한 번으로
둘 다 들어온다. 이 스크립트는 그 페이지를 한 번만 받는다.

하는 일
1. data/gift_names_ko.json(게임 id -> 한국어 이름)을 새로 쓴다. 관측 목록 수집이 쓴다.
2. packs.json 에 없는 테마팩을 끝에 덧붙인다. 층(노말/하드), 테마팩 한정 기프트를
   사이트 표에서 옮긴다. 층 정보가 없는 팩은 건너뛴다.
   - 끝에만 붙인다. PC판 짧은 공유 코드(GDS)가 팩 순서 번호를 쓰기 때문이다.
   - 이미 있는 팩은 건드리지 않는다. 다른 점은 --report 로 보고만 한다.
3. 새로 붙인 팩과 기프트의 그림이 없으면 사이트 원본 그림을 한 번 받아 저장소에 둔다.
   앱은 늘 이 저장소에서 그림을 받아 가므로 사용자 수와 상관없이 사이트로는 요청이 가지 않는다.

받기나 읽기에 실패하면 아무것도 바꾸지 않고 경고만 남긴다.
"""

import hashlib
import io
import json
import re
import sys
import time
import urllib.request
from datetime import date
from pathlib import Path

PAGE_URL = "https://saigo-no-dante.com/ko/mirror-dungeon"
USER_AGENT = "Geodeonbar-DataBot/1.0 (+https://github.com/dbsyhz/Geodeonbar)"
ALLOWED_IMAGE_PREFIX = "https://lpgqcleszdlldneiwgep.supabase.co/storage/v1/object/public/limbus-assets/"

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
PACKS_PATH = ASSET_DIR / "packs.json"
ICONS_DIR = ASSET_DIR / "icons"
PACK_ICONS_DIR = ASSET_DIR / "pack_icons"
KO_NAMES_PATH = Path("data/gift_names_ko.json")

MIN_GIFTS = 300
MIN_THEMES = 100
GIFT_ICON_SIZE = 128
PACK_IMAGE_SIZE = (195, 360)

PUSH_RE = re.compile(r'self\.__next_f\.push\(\[1,("(?:[^"\\]|\\.)*")\]\)')


def warn(msg: str):
    print(f"::warning::{msg}")


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read()


def norm(text: str) -> str:
    return re.sub(r"""[\s·•.,:;'"!?()\[\]\-_&]+""", "", text or "").lower()


def safe_filename(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


def short_id(prefix: str, name: str) -> str:
    """packs.json 의 기존 규칙: 접두어 + sha1(이름) 앞 8자리"""
    return prefix + hashlib.sha1(name.encode("utf-8")).hexdigest()[:8]


def extract_tables(html: str):
    """페이지에 실린 조각을 이어 붙여 gifts, themes 배열을 꺼낸다."""
    payload = "".join(json.loads(m.group(1)) for m in PUSH_RE.finditer(html))
    decoder = json.JSONDecoder()

    def array_after(key: str):
        m = re.search(rf'"{key}":\s*\[', payload)
        if not m:
            return None
        value, _ = decoder.raw_decode(payload, m.end() - 1)
        return value

    return array_after("gifts"), array_after("themes")


def floors_of(floor_info):
    """사이트 표기 -> (노말 층, 하드 층). 평행중첩 = 하드 6~10층, 익스트림 = 하드 11~15층."""
    if not isinstance(floor_info, dict):
        return None
    normal = sorted({int(f) for f in floor_info.get("노말", []) or []})
    hard = {int(f) for f in floor_info.get("하드", []) or []}
    if floor_info.get("평행중첩"):
        hard.update(range(6, 11))
    if floor_info.get("익스트림"):
        hard.update(range(11, 16))
    if not normal and not hard:
        return None
    return normal, sorted(hard)


def save_image(url: str, out: Path, size, cover: bool) -> bool:
    from PIL import Image

    if not url or not url.startswith(ALLOWED_IMAGE_PREFIX):
        return False
    try:
        img = Image.open(io.BytesIO(fetch(url))).convert("RGBA")
    except Exception as e:
        print(f"  image failed: {url}: {e}")
        return False
    if cover:
        # 팩 그림: 기존 표지와 같은 195x360 으로 가운데를 잘라 채운다
        tw, th = size
        scale = max(tw / img.width, th / img.height)
        img = img.resize((max(tw, round(img.width * scale)), max(th, round(img.height * scale))),
                         Image.Resampling.LANCZOS)
        left = (img.width - tw) // 2
        top = (img.height - th) // 2
        img = img.crop((left, top, left + tw, top + th))
    else:
        img.thumbnail(size, Image.Resampling.LANCZOS)
    out.parent.mkdir(parents=True, exist_ok=True)
    img.save(out, format="PNG", optimize=True)
    time.sleep(0.5)
    return True


def main():
    report = "--report" in sys.argv
    try:
        html = fetch(PAGE_URL).decode("utf-8")
        gifts, themes = extract_tables(html)
    except Exception as e:
        warn(f"도감 사이트를 읽지 못했습니다: {e}")
        return
    if not isinstance(gifts, list) or len(gifts) < MIN_GIFTS:
        warn(f"도감 사이트 기프트 표가 비정상입니다({len(gifts or [])}개). 반영하지 않습니다.")
        return
    if not isinstance(themes, list) or len(themes) < MIN_THEMES:
        warn(f"도감 사이트 테마팩 표가 비정상입니다({len(themes or [])}개). 반영하지 않습니다.")
        return

    by_game_id = {g["game_id"]: g for g in gifts if isinstance(g.get("game_id"), int) and g.get("name")}
    print(f"Saigo: gifts={len(by_game_id)} themes={len(themes)}")

    # 1) 한국어 이름표
    names = {str(k): v["name"].strip() for k, v in sorted(by_game_id.items())}
    old_names = json.loads(KO_NAMES_PATH.read_text(encoding="utf-8")) if KO_NAMES_PATH.exists() else {}
    if old_names.get("names") != names and not report:
        KO_NAMES_PATH.parent.mkdir(parents=True, exist_ok=True)
        doc = {
            "source": PAGE_URL,
            "fetched": date.today().isoformat(),
            "note": old_names.get("note", "게임 id -> 한국어 이름. scripts/update_from_saigo.py 가 갱신한다."),
            "names": names,
        }
        KO_NAMES_PATH.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        added = len(set(names) - set(old_names.get("names", {})))
        print(f"Updated {KO_NAMES_PATH}: {len(names)} names (+{added})")

    # 2) 새 테마팩
    config = json.loads(PACKS_PATH.read_text(encoding="utf-8"))
    packs = config.get("packs", [])
    known = {}
    gift_by_name = {}
    for p in packs:
        for n in [p.get("pack_name", "")] + list(p.get("aliases") or []):
            known[norm(n)] = p
        for g in p.get("gifts", []):
            gift_by_name.setdefault(norm(g.get("name", "")), g)

    new_packs, skipped, diffs = [], [], []
    for t in themes:
        name = (t.get("name") or "").strip()
        if not name:
            continue
        floors = floors_of(t.get("floor_info"))
        gift_ids = list(dict.fromkeys(
            [i for i in (t.get("specific_ego_gift_ids") or []) + (t.get("fixed_reward_gift_ids") or [])
             if i in by_game_id]
        ))
        existing = known.get(norm(name))
        if existing:
            if floors and (floors[0] != existing.get("floors_normal") or floors[1] != existing.get("floors_hard")):
                diffs.append(f"{name}: 층 {existing.get('floors_normal')}/{existing.get('floors_hard')} vs 사이트 {floors[0]}/{floors[1]}")
            ours = sorted(norm(g["name"]) for g in existing.get("gifts", []))
            theirs = sorted(norm(by_game_id[i]["name"]) for i in gift_ids)
            if ours != theirs:
                diffs.append(f"{name}: 한정 기프트 {len(ours)}개 vs 사이트 {len(theirs)}개")
            continue
        if floors is None:
            skipped.append(name)
            continue
        if t.get("is_hidden"):
            # 이벤트성 숨은 팩은 게임 층 표에 없어 기존 데이터에도 넣지 않았다
            skipped.append(f"{name}(숨은 팩)")
            continue

        pack_gifts = []
        for gid in gift_ids:
            g = by_game_id[gid]
            gname = g["name"].strip()
            reuse = gift_by_name.get(norm(gname))
            if reuse:
                pack_gifts.append(dict(reuse))
                continue
            entry = {
                "id": short_id("gift_", gname),
                "name": gname,
                "aliases": [gname.replace(" ", "")] if " " in gname else [],
                "icon": f"icons/{safe_filename(gname)}.png",
            }
            gift_by_name[norm(gname)] = entry
            pack_gifts.append(entry)
            if not report and not (ASSET_DIR / entry["icon"]).exists():
                save_image(g.get("image_url", ""), ASSET_DIR / entry["icon"], (GIFT_ICON_SIZE, GIFT_ICON_SIZE), cover=False)

        pack = {
            "pack_id": short_id("pack_", name),
            "pack_name": name,
            "aliases": [name.replace(" ", "")] if " " in name else [],
            "floors": sorted(set(floors[0]) | set(floors[1])),
            "gifts": pack_gifts,
            "pack_image": f"pack_icons/{safe_filename(name)}.png",
            "floors_normal": floors[0],
            "floors_hard": floors[1],
            "floors_source": "saigo-no-dante.com",
        }
        if not report and not (ASSET_DIR / pack["pack_image"]).exists():
            save_image(t.get("image_url", ""), ASSET_DIR / pack["pack_image"], PACK_IMAGE_SIZE, cover=True)
        new_packs.append(pack)
        known[norm(name)] = pack

    for d in diffs:
        print(f"  다름: {d}")
    if skipped:
        print(f"  층 정보가 없어 건너뜀: {', '.join(skipped)}")
    print(f"New packs: {len(new_packs)} {[p['pack_name'] for p in new_packs]}")

    if new_packs and not report:
        config["packs"] = packs + new_packs   # 끝에만 붙인다(GDS 순서 번호 보존)
        config["version"] = int(config.get("version", 0)) + 1
        PACKS_PATH.write_text(json.dumps(config, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"Updated packs.json v{config['version']}: +{len(new_packs)} packs")


if __name__ == "__main__":
    main()
