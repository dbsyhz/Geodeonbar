import hashlib
import io
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

WIKI_APIS = [
    ("wiki.gg", "https://limbuscompany.wiki.gg/api.php"),
    ("fandom", "https://limbuscompany.fandom.com/api.php"),
]
PACKS_JSON_PATH = Path("app/src/main/assets/LimbusOverlay/packs.json")
ICONS_DIR = Path("app/src/main/assets/LimbusOverlay/icons")
PACK_ICONS_DIR = Path("app/src/main/assets/LimbusOverlay/pack_icons")

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
)

# 한국어 테마팩 이름 -> 영문 위키 파일명 매칭 후보 (File:<Name>_Theme_Pack.png)
KO_TO_EN_PACKS = {
    "속하지 못하는": ["The Outcast"],
    "공장 자동화": ["Automated Factory"],
    "사랑할 수 없는": ["The Unloving"],
    "신앙과 침식": ["Faith & Erosion", "Faith and Erosion"],
    "마주하지 않는": ["The Unconfronting"],
    "낙화": ["Falling Flowers", "Falling Petals", "Fallen Petals", "Wilting Flowers", "Scattered Petals", "Blossoming", "Dongbaek", "Flower"],
    "변하지 않는": ["The Unchanging"],
    "기어오는 심연": ["Creeping Abyss", "Crawling Abyss", "The Crawling Abyss"],
    "악으로 규정되는": ["The Evil Defining"],
    "저택의 부산물": ["Dregs of the Manor"],
    "어느 세계": ["A Certain World"],
    "마음이 어긋나는": ["The Heartbreaking"],
    "다시 열린 라만차랜드": ["La Manchaland Reopened", "Reopened La Manchaland", "La Mancha Land Reopened", "La Manchaland"],
    "끝나지 않는 행렬": ["Unending March", "Endless March", "March Without End", "Never-Ending March", "Procession", "Parade"],
    "꿈이 끝나는": ["The Dream Ending"],
    "사대 가문과 욕망": ["Four Houses", "Great Houses", "Houses and", "Ambition", "Greed", "Hongyuan"],
    "바라볼 수밖에 없는": ["The Surrendered Witnessing"],
    "현혹, 방황, 불신": ["Deception", "Temptation", "Illusion", "Doubt", "Mistrust", "Misdirection", "Dazzled"],
    "교본": ["Textbook", "Manual", "Primer"],
    "검과 작품": ["Blade and Artwork", "Sword and Work"],
    "끊어지지 않는": ["The Unsevering"],
    "오픈런": ["Storefront Campout", "Open Run"],
    "번잡한 색채": ["Cluttered Colors", "Bustling Colors", "Riotous Colors", "Noisy Colors", "Colors", "Color"],
    "보존의 신념": ["Creed of Preservation", "Conviction of Preservation", "Preservation"],
    "탐식의 재림": ["Readvent of Gluttony", "Advent of Gluttony", "Second Coming of Gluttony"],
    "헬스치킨": ["Hell's Chicken", "Hells Chicken"],
    "우.미.다": ["S.E.A.", "S.E.A", "SEA"],
    "20번구의 기적": ["Miracle in District 20"],
    "육참골단": ["Yield My Flesh to Claim Their Bones"],
    "시간살인시간": ["Timekilling Time"],
    "워프특급 살인사건": ["Murder on the WARP Express"],
    "자색 정오의 시련": ["The Noon of Violet", "Noon of Violet"],
    "1호선": ["Line 1"],
    "2호선": ["Line 2"],
    "3호선": ["Line 3"],
    "4호선 - 제 3 구간": ["Line 4 - Section 3", "Line 4 Section 3", "Line 4: Section 3"],
    "4호선 - 제 4 구간": ["Line 4 - Section 4", "Line 4 Section 4", "Line 4: Section 4"],
    "20번구의 기적 BokGak": ["Miracle in District 20 BokGak", "Miracle in District 20"],
    "탄환이 찍은 마침표": ["Full-Stop to Life", "Full-Stop Office", "Full Stop"],
    "LCB 정기검진": ["LCB Regular Check-up", "LCB Regular Checkup"],
    "육참골단 BokGak": ["Yield My Flesh to Claim Their Bones BokGak", "Yield My Flesh to Claim Their Bones"],
    "심야청소": ["Nocturnal Sweeping"],
    "5호선": ["Line 5"],
    "증오와 절망": ["Hatred and Despair", "Love and Hate"],
    "시간살인시간 BokGak": ["Timekilling Time BokGak", "Timekilling Time"],
    "절차탁춘": ["Spring Cultivation", "Cultivation"],
    "워프특급 살인사건 BokGak": ["Murder on the WARP Express BokGak", "Murder on the WARP Express"],
    "호박색 어스름의 시련": ["The Dusk of Amber", "Dusk of Amber"],
    "LCB 정기검진 BokGak": ["LCB Regular Check-up BokGak", "LCB Regular Check-up"],
    "타래 엮기": ["Weaving Skeins", "Weaving Threads", "Spinning Threads", "Skein", "Thread"],
    "심야청소 BokGak": ["Nocturnal Sweeping BokGak", "Nocturnal Sweeping"],
    "경험기억": ["Mnestic Experience"],
    "새벽 뒤 꿰뚫어 오는 쐐기": ["Wedge Piercing Beyond Dawn", "Dawn of", "Wedge"],
    "해방된 분노": ["Unbound Wrath", "Unleashed Wrath", "Liberated Wrath", "Wrath"],
    "옭아매는 색욕": ["Shackling Lust", "Fettering Lust", "Snaring Lust", "Binding Lust", "Ensnaring Lust", "Tightening Lust", "Lust"],
    "멎어버린 나태": ["Stopped Sloth", "Ceased Sloth", "Still Sloth", "Stagnant Sloth", "Halted Sloth", "Sloth"],
    "넘쳐흐른 탐식": ["Brimming Gluttony", "Spilling Gluttony", "Overflowing Gluttony", "Gluttony"],
    "가라앉은 우울": ["Sunk Gloom", "Sunken Gloom", "Submerged Gloom", "Drowned Gloom", "Gloom"],
    "허세짙은 오만": ["Boastful Pride", "Vain Pride", "Pompous Pride"],
    "독선적인 오만": ["Self-Righteous Pride", "Selfish Pride", "Righteous Pride", "Dogmatic Pride", "Arrogant Pride", "Pride"],
    "처량한 질투": ["Pathetic Envy", "Pitiful Envy", "Wretched Envy"],
    "화왕지절": ["Season of the Flame", "Blazing Flame"],
    "침잠쇄도": ["Sinking Deluge"],
    "영겁의 굴레": ["Bridle of Infinity", "Eternal Cycle"],
    "우.미.다 게.판": ["S.E.A. C.R", "S.E.A. Crab", "S.E.A."],
    "코드 퍼플": ["Code Purple"],
    "무게를 진 자들": ["Those Who Bear the Weight", "Weight"],
    "1호선 : 광기": ["Line 1: Madness", "Line 1 Madness", "Line 1"],
    "축복의 카니발": ["Carnival of Blessings", "Blessed Carnival", "Carnival"],
    "페어리테일": ["Fairytale", "Fairy Tale"],
    "핏물진 비린내": ["Blood-soaked", "Bloodstained", "Reek", "Scent of Blood", "Metallic", "Fishy", "Blood"],
    "즉결처형의 시간": ["Summary Judgment", "Hour of Execution", "Time of Execution", "Immediate Execution", "Judgment", "Execution"],
    "라만차랜드의 주인": ["Master of La Manchaland", "Owner of La Manchaland"],
    "삽시호": ["Chachihu", "Sapsiho"],
    "한 봄 밤의 꿈 2": ["A Spring Night's Dream 2", "Spring Night's Dream"],
    "잊혀진 자들": ["The Forgotten"],
    "카지노 푸어": ["Flat-broke Gamblers", "Flat-Broke Gamblers"],
    "못과 망치": ["Nagel und Hammer"],
    "둥지, 공방, 기술": ["Nest, Workshop, and Technology", "Nest, Workshop, Technology", "Nests, Workshops, and Technology"],
    "흘리는 것들": ["Tearful Things", "Things Shed"],
    "레이크 월드": ["Lake World"],
    "베어낼 것": ["To Be Cleaved", "Slash"],
    "꿰뚫을 것": ["To Be Pierced", "Pierce"],
    "바스라질 것": ["To Be Crushed", "Blunt"],
    "가르고 베는 이들": ["Slicers & Dicers", "Cleavers and Slicers"],
    "꿰고 뚫는 이들": ["Piercers & Penetrators", "Piercers and Impalers"],
    "부수고 깨뜨릴 이들": ["Crushers and Breakers", "Those Who Crush", "To Be Crushed"],
    "감정에 짓눌리는 것": ["Emotional Repression", "Crushed by Emotion", "Overwhelmed by Emotion"],
    "감정에 홀리는 것": ["Emotional Seduction", "Emotional Bewitchment"],
    "감정 앞에 게으른 것": ["Emotional Indolence", "Emotional Sloth", "Emotional Laziness", "Lazy Before Emotion"],
    "감정에 굶주린 것": ["Emotional Craving", "Emotional Starvation"],
    "감정에 침수된 것": ["Emotional Flood", "Emotional Submersion", "Submerged in Emotion"],
    "감정에 복종한 것": ["Emotional Subservience", "Emotional Subjugation"],
    "감정으로 평가된 것": ["Emotional Judgment", "Emotional Evaluation", "Emotional Appraisal", "Judged by Emotion"],
    "억눌린 분노": ["Repressed Wrath", "Suppressed Wrath"],
    "빠져드는 색욕": ["Addicting Lust", "Alluring Lust", "Sinking Lust"],
    "헛도는 나태": ["Treadwheel Sloth", "Idling Sloth"],
    "먹어치운 탐식": ["Excessive Gluttony", "Devouring Gluttony"],
    "전락하는 우울": ["Degraded Gloom", "Falling Gloom"],
    "초라한 질투": ["Insignificant Envy", "Shabby Envy"],
    "타오르는 일렁임": ["Burning Haze", "Burning Shimmer"],
    "새어나온 적혈": ["Trickled Sanguine Blood", "Oozing Crimson", "Leaking Crimson"],
    "어지러운 파동": ["Dizzying Tremor", "Dizzying Waves"],
    "부서뜨리는 외력": ["Shattering Force", "External Force"],
    "잠겨드는 아림": ["Sinking Pang", "Submerging Ache"],
    "내쉬어진 한숨": ["Deep Sigh", "Exhaled Sigh"],
    "차오르는 동력": ["Surging Power", "Rising Power"],
    "시산혈해": ["Mountain of Corpses", "Sea of Blood"],
    "이상진역": ["Abnormal Tremor", "Seismic"],
    "파죽지세": ["Unrelenting Might", "Unstoppable Force"],
    "순환호흡": ["Poised Breathing", "Cyclic Breathing"],
    "벽력섬전": ["Thunderbolt", "Lightning"],
    "N사 신 구인회": ["New League of Nine", "N Corp. New League"],
    "개화하는 녹림": ["Efflorescing Greenery", "Blooming Green Forest"],
    "3호선 - 종착역": ["Line 3 - Terminus", "Line 3 Terminus", "Line 3"],
    "끝도 없이 막힌 길": ["Impenetrable Path", "Endless Dead End"],
    "혈귀가 되지 못한 자들": ["Those Who Failed to Become Bloodfiends", "Bloodfiend"],
    "아름다운 목소리": ["Beautiful Voice"],
    "녹빛 여명의 시련": ["The Dawn of Green", "Dawn of Green"],
    "어느 도서관의 어떤 책 속으로": ["Into a Certain Book", "Library"],
}


def safe_filename(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


def norm(text: str) -> str:
    return re.sub(r"""[\s·•.,:;'"!?()\[\]\-_&]+""", "", text or "").lower()


def fetch_json(url: str, pw_context=None):
    # 1차: 빠른 urllib 직접 호출
    try:
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
        with urllib.request.urlopen(req, timeout=20) as resp:
            if resp.status == 200:
                return json.loads(resp.read().decode("utf-8"))
    except Exception:
        pass
    # 2차: Playwright Chromium 세션으로 호출 (TLS/헤더 호환)
    if pw_context is not None:
        try:
            resp = pw_context.request.get(url, timeout=25000)
            if resp.ok:
                return resp.json()
        except Exception:
            pass
    return None


def fetch_binary(url: str, pw_context=None):
    try:
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=20) as resp:
            if resp.status == 200:
                return resp.read()
    except Exception:
        pass
    if pw_context is not None:
        try:
            resp = pw_context.request.get(url, timeout=25000)
            if resp.ok:
                return resp.body()
        except Exception:
            pass
    return None


def index_wiki_theme_pack_images(label: str, api_base: str, pw_context=None):
    """MediaWiki API로 *_Theme_Pack.png 파일 목록과 직접 이미지 URL을 모두 인덱싱합니다."""
    indexed = {}  # normalized_stem -> (original_title, url)

    # 1) 파일 네임스페이스(6) 검색: "Theme Pack"
    gsroffset = 0
    for _ in range(12):
        params = urllib.parse.urlencode({
            "action": "query",
            "format": "json",
            "generator": "search",
            "gsrnamespace": "6",
            "gsrsearch": "Theme Pack",
            "gsrlimit": "50",
            "gsroffset": str(gsroffset),
            "prop": "imageinfo",
            "iiprop": "url|size",
        })
        data = fetch_json(f"{api_base}?{params}", pw_context)
        if not data:
            break
        pages = data.get("query", {}).get("pages", {})
        for page in pages.values():
            title = page.get("title", "")
            infos = page.get("imageinfo") or []
            if not infos:
                continue
            url = infos[0].get("url", "")
            if not url or not re.search(r"theme[_\s-]*pack", title, re.I):
                continue
            # "File:Automated Factory Theme Pack.png" -> "Automated Factory"
            stem = re.sub(r"^File:", "", title, flags=re.I)
            stem = re.sub(r"\.(png|webp|jpg|jpeg)$", "", stem, flags=re.I)
            clean_stem = re.sub(r"[_\s-]*theme[_\s-]*pack.*$", "", stem, flags=re.I).strip()
            key = norm(clean_stem)
            if key and key not in indexed:
                indexed[key] = (title, url)

        cont = data.get("continue", {}).get("gsroffset")
        if cont is None:
            break
        gsroffset = int(cont)

    # 2) 대표 테마팩 목록 페이지에 첨부된 이미지도 추가 수집
    for list_title in ["List of Floor Themes", "List of Theme Packs", "Mirror Dungeon/Theme Packs"]:
        params = urllib.parse.urlencode({
            "action": "query",
            "format": "json",
            "titles": list_title,
            "generator": "images",
            "gimlimit": "500",
            "prop": "imageinfo",
            "iiprop": "url|size",
        })
        data = fetch_json(f"{api_base}?{params}", pw_context)
        if not data:
            continue
        for page in data.get("query", {}).get("pages", {}).values():
            title = page.get("title", "")
            infos = page.get("imageinfo") or []
            if not infos:
                continue
            url = infos[0].get("url", "")
            if not url or not re.search(r"theme[_\s-]*pack", title, re.I):
                continue
            stem = re.sub(r"^File:", "", title, flags=re.I)
            stem = re.sub(r"\.(png|webp|jpg|jpeg)$", "", stem, flags=re.I)
            clean_stem = re.sub(r"[_\s-]*theme[_\s-]*pack.*$", "", stem, flags=re.I).strip()
            key = norm(clean_stem)
            if key and key not in indexed:
                indexed[key] = (title, url)

    print(f"[{label}] Indexed {len(indexed)} Theme Pack cover images")
    return indexed


def match_pack_to_wiki_url(pack_name: str, wiki_index: dict):
    candidates = KO_TO_EN_PACKS.get(pack_name, [])
    # 정확 일치 우선
    for en in candidates:
        k = norm(en)
        if k in wiki_index:
            return wiki_index[k][1]
    # 부분 포함(긴 키 우선)
    for en in candidates:
        k = norm(en)
        if len(k) < 4:
            continue
        for wk, (_, url) in wiki_index.items():
            if k in wk or wk in k:
                return url
    return None


def main():
    if not PACKS_JSON_PATH.exists():
        print("packs.json not found")
        sys.exit(1)

    ICONS_DIR.mkdir(parents=True, exist_ok=True)
    PACK_ICONS_DIR.mkdir(parents=True, exist_ok=True)
    data = json.loads(PACKS_JSON_PATH.read_text(encoding="utf-8"))
    existing_packs = data.get("packs", [])

    force_refresh = {"오픈런", "가르고 베는 이들", "꿰고 뚫는 이들", "화왕지절", "우.미.다 게.판"}
    existing_pack_icons = {f.name for f in PACK_ICONS_DIR.glob("*.png")}
    missing_packs = [
        p for p in existing_packs
        if f"{safe_filename(p['pack_name'])}.png" not in existing_pack_icons
        or p["pack_name"] in force_refresh
    ]
    print(f"Packs total: {len(existing_packs)} | Missing pack_icons: {len(missing_packs)}")

    added_pack_icons = 0
    changed = False

    if missing_packs:
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            pw_context = browser.new_context(viewport={"width": 1440, "height": 900}, user_agent=USER_AGENT)

            combined_index = {}
            for label, api_base in WIKI_APIS:
                idx = index_wiki_theme_pack_images(label, api_base, pw_context)
                for k, v in idx.items():
                    if k not in combined_index:
                        combined_index[k] = v

            print(f"[Combined Wiki Index] Total unique Theme Pack images available: {len(combined_index)}")

            unmatched = []
            for pack in missing_packs:
                pname = pack["pack_name"]
                url = match_pack_to_wiki_url(pname, combined_index)
                if not url:
                    unmatched.append(pname)
                    continue
                out_path = PACK_ICONS_DIR / f"{safe_filename(pname)}.png"
                raw = fetch_binary(url, pw_context)
                if not raw:
                    print(f"  [FAIL] Download failed for {pname}: {url}")
                    continue
                try:
                    img = Image.open(io.BytesIO(raw)).convert("RGBA")
                    if img.width < 40 or img.height < 40:
                        continue
                    img.thumbnail((240, 360), Image.Resampling.LANCZOS)
                    img.save(out_path, format="PNG", optimize=True)
                    added_pack_icons += 1
                    changed = True
                    print(f"  [OK] {pname} -> {out_path.name}")
                except Exception as e:
                    print(f"  [WARN] Save failed for {pname}: {e}")

            used_urls = set()
            for pack in existing_packs:
                u = match_pack_to_wiki_url(pack["pack_name"], combined_index)
                if u:
                    used_urls.add(u)
            unused_wiki = [title for title, u in combined_index.values() if u not in used_urls]
            if unmatched:
                print(f"Unmatched packs ({len(unmatched)}): {', '.join(unmatched)}")
            if unused_wiki:
                print(f"Unused wiki Theme Pack files ({len(unused_wiki)}):")
                for i in range(0, len(unused_wiki), 8):
                    print("  " + ", ".join(unused_wiki[i:i+8]))


            browser.close()

    saved_pack_files = {f.name for f in PACK_ICONS_DIR.glob("*.png")}
    saved_gift_files = {f.name for f in ICONS_DIR.glob("*.png")}
    total_unique_gifts = len({g["name"] for p in existing_packs for g in p.get("gifts", [])})

    for p in existing_packs:
        expected = f"{safe_filename(p['pack_name'])}.png"
        if expected in saved_pack_files and p.get("pack_image") != f"pack_icons/{expected}":
            p["pack_image"] = f"pack_icons/{expected}"
            changed = True

    if changed:
        data["version"] = int(data.get("version", 4)) + 1
        PACKS_JSON_PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        print(
            f"Updated packs.json to v{data['version']} (+{added_pack_icons} pack_icons) | "
            f"Total: icons={len(saved_gift_files)}/{total_unique_gifts}, pack_icons={len(saved_pack_files)}/{len(existing_packs)}"
        )
    else:
        print(
            f"No changes. Total: icons={len(saved_gift_files)}/{total_unique_gifts}, "
            f"pack_icons={len(saved_pack_files)}/{len(existing_packs)}"
        )


if __name__ == "__main__":
    main()
