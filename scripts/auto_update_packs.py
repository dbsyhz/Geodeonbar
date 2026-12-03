import hashlib
import io
import json
import re
import sys
import time
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

LIMBUSTRACK_URL = "https://limbustrack.com/ko/theme-packs"
PACKS_JSON_PATH = Path("app/src/main/assets/LimbusOverlay/packs.json")
ICONS_DIR = Path("app/src/main/assets/LimbusOverlay/icons")


def safe_filename(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


def norm(text: str) -> str:
    return re.sub(r"""[\s·•.,:;'"!?()\[\]\-_]""", "", text or "").lower()


def stable_id(prefix: str, name: str) -> str:
    digest = hashlib.md5(name.encode("utf-8")).hexdigest()[:8]
    return f"{prefix}_{digest}"


def scrape_limbustrack():
    """limbustrack.com/ko/theme-packs에서 테마팩과 전용 기프트(이름+아이콘 URL)를 수집합니다."""
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 1440, "height": 900})
        page = context.new_page()
        page.goto(LIMBUSTRACK_URL, wait_until="networkidle", timeout=60000)
        time.sleep(2)

        # 지연 로딩 이미지 표시를 위해 스크롤
        total_h = page.evaluate("() => document.body.scrollHeight") or 12000
        for y in range(0, total_h + 1000, 900):
            page.evaluate(f"window.scrollTo(0, {y})")
            time.sleep(0.1)
        time.sleep(1)

        scraped = page.evaluate(
            r"""() => {
                const packs = [];
                const cards = document.querySelectorAll('article, [class*="card"], [class*="pack"], section > div > div');
                const seenPack = new Set();

                for (const card of cards) {
                    const heading = card.querySelector('h2, h3, h4, [class*="title"], [class*="name"]');
                    if (!heading) continue;
                    const packName = (heading.innerText || '').trim().split('\n')[0].trim();
                    if (!packName || packName.length < 2 || packName.length > 40 || seenPack.has(packName)) continue;

                    const cardText = card.innerText || '';
                    const floorMatches = [...cardText.matchAll(/(\d{1,2})\s*층/g)].map(m => parseInt(m[1], 10)).filter(n => n >= 1 && n <= 15);
                    const floors = [...new Set(floorMatches)].sort((a, b) => a - b);

                    const gifts = [];
                    const seenGift = new Set();
                    const imgs = card.querySelectorAll('img');
                    for (const img of imgs) {
                        const src = img.currentSrc || img.src || img.getAttribute('data-src') || '';
                        if (!src || src.startsWith('data:')) continue;
                        const alt = (img.getAttribute('alt') || img.getAttribute('title') || '').trim();
                        if (!alt || alt === packName || alt.length < 2 || alt.length > 40) continue;
                        if (/로고|배너|아이콘|층|난이도|노말|하드|익스트림/i.test(alt)) continue;
                        if (seenGift.has(alt)) continue;
                        seenGift.add(alt);
                        gifts.push({ name: alt, icon_url: src });
                    }

                    if (gifts.length > 0 || floors.length > 0) {
                        seenPack.add(packName);
                        packs.append ? null : packs.push({ pack_name: packName, floors, gifts });
                    }
                }
                return packs;
            }"""
        )

        # 누락 아이콘 다운로드에 사용할 세션 유지
        icon_bytes = {}
        existing_icons = {f.name for f in ICONS_DIR.glob("*.png")} if ICONS_DIR.exists() else set()
        for pack in scraped:
            for g in pack.get("gifts", []):
                fname = f"{safe_filename(g['name'])}.png"
                if fname not in existing_icons and g.get("icon_url") and fname not in icon_bytes:
                    try:
                        resp = context.request.get(g["icon_url"], timeout=15000)
                        if resp.ok:
                            icon_bytes[fname] = resp.body()
                    except Exception:
                        pass

        browser.close()
        return scraped, icon_bytes


def main():
    if not PACKS_JSON_PATH.exists():
        print("packs.json not found")
        sys.exit(1)

    ICONS_DIR.mkdir(parents=True, exist_ok=True)
    data = json.loads(PACKS_JSON_PATH.read_text(encoding="utf-8"))
    existing_packs = data.get("packs", [])
    pack_by_norm = {norm(p["pack_name"]): p for p in existing_packs}

    scraped_packs, icon_bytes = scrape_limbustrack()
    print(f"Scraped {len(scraped_packs)} packs from limbustrack.com")

    changed = False
    added_packs = 0
    added_gifts = 0
    added_icons = 0

    for sp in scraped_packs:
        p_name = sp["pack_name"].strip()
        p_norm = norm(p_name)
        if not p_norm:
            continue

        if p_norm not in pack_by_norm:
            new_pack = {
                "pack_id": stable_id("pack", p_name),
                "pack_name": p_name,
                "aliases": [],
                "floors": sp.get("floors") or [1, 2, 3, 4, 5],
                "gifts": [],
            }
            for g in sp.get("gifts", []):
                g_name = g["name"].strip()
                new_pack["gifts"].append(
                    {
                        "id": stable_id("gift", g_name),
                        "name": g_name,
                        "aliases": [],
                        "tier": 2,
                        "icon": f"icons/{safe_filename(g_name)}.png",
                    }
                )
                added_gifts += 1
            existing_packs.append(new_pack)
            pack_by_norm[p_norm] = new_pack
            added_packs += 1
            changed = True
        else:
            target_pack = pack_by_norm[p_norm]
            existing_gift_norms = {norm(g["name"]) for g in target_pack.get("gifts", [])}
            for g in sp.get("gifts", []):
                g_name = g["name"].strip()
                if norm(g_name) and norm(g_name) not in existing_gift_norms:
                    target_pack.setdefault("gifts", []).append(
                        {
                            "id": stable_id("gift", g_name),
                            "name": g_name,
                            "aliases": [],
                            "tier": 2,
                            "icon": f"icons/{safe_filename(g_name)}.png",
                        }
                    )
                    existing_gift_norms.add(norm(g_name))
                    added_gifts += 1
                    changed = True

    for fname, raw in icon_bytes.items():
        out_path = ICONS_DIR / fname
        if out_path.exists():
            continue
        try:
            img = Image.open(io.BytesIO(raw)).convert("RGBA")
            img.thumbnail((128, 128), Image.Resampling.LANCZOS)
            img.save(out_path, format="PNG", optimize=True)
            added_icons += 1
            changed = True
        except Exception as e:
            print(f"Failed saving icon {fname}: {e}")

    if changed:
        data["version"] = int(data.get("version", 3)) + 1
        PACKS_JSON_PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"Updated packs.json to v{data['version']} (+{added_packs} packs, +{added_gifts} gifts, +{added_icons} icons)")
    else:
        print("No new packs, gifts, or icons found. Everything is up to date.")


if __name__ == "__main__":
    main()
