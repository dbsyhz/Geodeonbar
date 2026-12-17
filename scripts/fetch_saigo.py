"""한국 도감 사이트(최애의 관리자)의 기프트·테마팩 표를 그대로 받아 둔다.

https://saigo-no-dante.com/ko/mirror-dungeon 페이지는 화면을 그릴 때 E.G.O 기프트 표와
테마팩 표를 페이지 안(Next.js 의 self.__next_f 조각)에 실어 보낸다. 쿠키 없는 GET 한 번으로
둘 다 들어온다.

앱 데이터(app/src/main/assets)는 건드리지 않는다. 받은 것을 출력 폴더에만 쓰고, 앱에
넣을지는 사람이 보고 정한다. 손으로 누를 때만 도는 saigo-snapshot 워크플로가 쓴다.

출력 폴더(기본 saigo-snapshot/)
- gifts.json   사이트 기프트 표 원본(필드 그대로), game_id 순
- themes.json  사이트 테마팩 표 원본(필드 그대로)
- icons/egogift_<game_id>.png   모든 기프트 그림(128px 안쪽으로 줄임)
- pack_icons/<이름>.png          앱 packs.json 에 없는 테마팩 표지(195x360)
- summary.md   개수, 필드 이름, 앱 데이터와 다른 점

그림은 사이트 그림 저장소 주소만 받는다. 요청 사이에 0.3초 쉰다.
"""

import io
import json
import re
import sys
import time
import urllib.request
from collections import Counter
from datetime import date
from pathlib import Path

PAGE_URL = "https://saigo-no-dante.com/ko/mirror-dungeon"
USER_AGENT = "Geodeonbar-DataBot/1.0 (+https://github.com/dbsyhz/Geodeonbar)"
ALLOWED_IMAGE_PREFIX = "https://lpgqcleszdlldneiwgep.supabase.co/storage/v1/object/public/limbus-assets/"

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
MIN_GIFTS = 300
MIN_THEMES = 100
GIFT_ICON_SIZE = 128
PACK_IMAGE_SIZE = (195, 360)

PUSH_RE = re.compile(r'self\.__next_f\.push\(\[1,("(?:[^"\\]|\\.)*")\]\)')


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read()


def norm(text: str) -> str:
    return re.sub(r"""[\s·•.,:;'"!?()\[\]\-_&]+""", "", text or "").lower()


def safe_filename(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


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
    time.sleep(0.3)
    return True


SITE_ORIGIN = "https://saigo-no-dante.com"
ASSET_RE = re.compile(
    r'(https://lpgqcleszdlldneiwgep\.supabase\.co/storage/v1/object/public/limbus-assets/[^"\'\\\s)]+'
    r'|(?<=["\'(])/[A-Za-z0-9_\-./%]+\.(?:png|webp|svg|jpg))'
)
MAX_SITE_ASSETS = 400
MAX_JS_CHUNKS = 80


def save_site_assets(html: str, out_dir: Path, skip: set) -> list[str]:
    """
    기프트·테마팩 그림이 아닌 사이트 그림(키워드·속성 마크 등)을 원본 그대로 받는다.
    어떤 그림이 키워드 마크인지 미리 모르므로 주소 목록(asset_urls.txt)과 함께 남긴다.
    """
    payload = html + "".join(json.loads(m.group(1)) for m in PUSH_RE.finditer(html))
    # 키워드 도감 페이지에 키워드(상태 효과) 마크 그림이 있다.
    try:
        kw_html = fetch(SITE_ORIGIN + "/ko/keywords").decode("utf-8", "replace")
        payload += "\n" + kw_html + "".join(json.loads(m.group(1)) for m in PUSH_RE.finditer(kw_html))
    except Exception as e:
        print(f"  keywords page failed: {e}")
    # 키워드 마크처럼 화면 코드(JS 조각) 안에만 적힌 그림 주소도 있다. 조각을 읽어 함께 찾는다.
    for chunk in sorted(set(re.findall(r'/_next/static/chunks/[A-Za-z0-9_\-./]+\.js', html)))[:MAX_JS_CHUNKS]:
        try:
            payload += "\n" + fetch(SITE_ORIGIN + chunk).decode("utf-8", "replace")
        except Exception as e:
            print(f"  chunk failed: {chunk}: {e}")
    urls = []
    for m in ASSET_RE.finditer(payload):
        u = m.group(0).split("?")[0]
        if u.startswith("/"):
            if u.startswith("/_next/"):
                continue
            u = SITE_ORIGIN + u
        if u in skip or "egogift" in u.lower() or "/icons/events/" in u or u in urls:
            continue
        urls.append(u)
    urls = urls[:MAX_SITE_ASSETS]
    # 주소를 조합해 쓰는 그림(예: `/assets/.../${이름}.webp`)은 위에서 못 잡는다. 조각을 남겨 둔다.
    frags = sorted(set(re.findall(r'[`"\'][^`"\'\n]{0,40}/assets/[^`"\'\n]{0,80}[`"\']', payload)))
    # 키워드 이름(영문)이 든 짧은 문자열. 키워드 마크 그림 이름을 찾는 데 쓴다.
    kw = r'(?:burn|bleed|tremor|rupture|sinking|poise|charge|slash|pierce|blunt|keyword)'
    frags += sorted(set(re.findall(r'[`"\'][^`"\'\n]{0,60}' + kw + r'[^`"\'\n]{0,60}[`"\']', payload, re.I)))[:400]
    (out_dir / "asset_fragments.txt").write_text("\n".join(frags[:900]) + "\n", encoding="utf-8")
    saved = []
    for u in urls:
        name = safe_filename(u.split("limbus-assets/")[-1] if "limbus-assets/" in u else u[len(SITE_ORIGIN) + 1:])
        name = name.replace("/", "__")
        try:
            data = fetch(u)
        except Exception as e:
            print(f"  asset failed: {u}: {e}")
            continue
        dst = out_dir / "site_assets" / name
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(data)
        saved.append(u)
        time.sleep(0.2)
    (out_dir / "asset_urls.txt").write_text("\n".join(urls) + "\n", encoding="utf-8")
    return saved


def field_summary(rows) -> list[str]:
    """필드마다 채워진 수와 값 예시"""
    seen = Counter()
    example = {}
    for r in rows:
        for k, v in r.items():
            if v not in (None, "", [], {}):
                seen[k] += 1
                example.setdefault(k, v)
    out = []
    for k, n in seen.most_common():
        ex = json.dumps(example[k], ensure_ascii=False)
        out.append(f"- `{k}` {n}/{len(rows)} 예) {ex[:120]}")
    return out


def main():
    out_dir = Path(sys.argv[1] if len(sys.argv) > 1 else "saigo-snapshot")
    html = fetch(PAGE_URL).decode("utf-8")
    gifts, themes = extract_tables(html)
    if not isinstance(gifts, list) or len(gifts) < MIN_GIFTS:
        sys.exit(f"기프트 표가 비정상입니다({len(gifts or [])}개)")
    if not isinstance(themes, list) or len(themes) < MIN_THEMES:
        sys.exit(f"테마팩 표가 비정상입니다({len(themes or [])}개)")

    gifts = sorted(gifts, key=lambda g: (not isinstance(g.get("game_id"), int), g.get("game_id") or 0))
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "gifts.json").write_text(json.dumps(gifts, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    (out_dir / "themes.json").write_text(json.dumps(themes, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"gifts={len(gifts)} themes={len(themes)}")

    # 기프트 그림 전부
    icon_ok = icon_fail = 0
    for g in gifts:
        gid = g.get("game_id")
        if not isinstance(gid, int):
            continue
        if save_image(g.get("image_url", ""), out_dir / "icons" / f"egogift_{gid}.png",
                      (GIFT_ICON_SIZE, GIFT_ICON_SIZE), cover=False):
            icon_ok += 1
        else:
            icon_fail += 1
    print(f"gift icons ok={icon_ok} fail={icon_fail}")

    # 앱과 비교
    packs = json.loads((ASSET_DIR / "packs.json").read_text(encoding="utf-8"))["packs"]
    known_packs = {norm(n) for p in packs for n in [p["pack_name"]] + list(p.get("aliases") or [])}
    app_names = json.loads((ASSET_DIR / "gift_names.json").read_text(encoding="utf-8"))["names"]
    site_ids = {str(g["game_id"]) for g in gifts if isinstance(g.get("game_id"), int)}

    new_themes = [t for t in themes if t.get("name") and norm(t["name"]) not in known_packs]
    for t in new_themes:
        save_image(t.get("image_url", ""), out_dir / "pack_icons" / f"{safe_filename(t['name'].strip())}.png",
                   PACK_IMAGE_SIZE, cover=True)

    skip = {g.get("image_url", "").split("?")[0] for g in gifts} | {t.get("image_url", "").split("?")[0] for t in themes}
    site_assets = save_site_assets(html, out_dir, skip)
    print(f"site assets={len(site_assets)}")

    new_gifts = sorted(site_ids - set(app_names), key=int)
    gone_gifts = sorted(set(app_names) - site_ids, key=int)
    by_id = {str(g["game_id"]): g for g in gifts if isinstance(g.get("game_id"), int)}
    renamed = [(i, app_names[i], by_id[i]["name"]) for i in sorted(site_ids & set(app_names), key=int)
               if norm(app_names[i]) != norm(by_id[i].get("name", ""))]

    lines = [
        "# 도감 사이트 받은 것", "",
        f"- 받은 날: {date.today().isoformat()}  출처: {PAGE_URL}",
        f"- 기프트 {len(gifts)}개 (게임 번호 있는 것 {len(site_ids)}), 그림 {icon_ok}개 받음, {icon_fail}개 실패",
        f"- 테마팩 {len(themes)}개, 앱에 없는 팩 {len(new_themes)}개",
        f"- 그 밖의 사이트 그림 {len(site_assets)}개 (site_assets/, asset_urls.txt)", "",
        f"## 앱에 없는 기프트 {len(new_gifts)}개", "",
        *[f"- {i} {by_id[i].get('name')}" for i in new_gifts], "",
        f"## 사이트에 없는 앱 기프트 {len(gone_gifts)}개", "",
        *[f"- {i} {app_names[i]}" for i in gone_gifts], "",
        f"## 이름이 다른 기프트 {len(renamed)}개 (앱 → 사이트)", "",
        *[f"- {i} {a} → {b}" for i, a, b in renamed], "",
        f"## 앱에 없는 테마팩 {len(new_themes)}개", "",
        *[f"- {t.get('name')}" for t in new_themes], "",
        "## 기프트 필드", "", *field_summary(gifts), "",
        "## 테마팩 필드", "", *field_summary(themes), "",
    ]
    (out_dir / "summary.md").write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines[:8]))


if __name__ == "__main__":
    main()
