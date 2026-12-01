import io
import json
import re
import sys
import time
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

SOURCES = [
    (
        "나무위키(테마팩 전용 기프트)",
        "https://namu.wiki/w/Limbus%20Company/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84/E.G.O%20%EA%B8%B0%ED%94%84%ED%8A%B8/%ED%8A%B9%EC%A0%95%20%ED%85%8C%EB%A7%88%ED%8C%A9%20%EC%A0%84%EC%9A%A9%20%EA%B8%B0%ED%94%84%ED%8A%B8",
    ),
    (
        "나무위키(E.G.O 기프트 전체)",
        "https://namu.wiki/w/Limbus%20Company/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84/E.G.O%20%EA%B8%B0%ED%94%84%ED%8A%B8",
    ),
    (
        "LimbusTrack(테마팩)",
        "https://limbustrack.com/ko/theme-packs",
    ),
]


def resolve_paths():
    here = Path(__file__).resolve().parent
    repo_assets = here.parent.parent / "app" / "src" / "main" / "assets" / "LimbusOverlay"
    if (repo_assets / "packs.json").exists():
        return repo_assets / "packs.json", repo_assets / "icons"
    return here / "packs.json", here / "icons"


def safe_filename(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


def load_gifts(packs_json: Path):
    data = json.loads(packs_json.read_text(encoding="utf-8"))
    gifts = {}
    for pack in data.get("packs", []):
        for gift in pack.get("gifts", []):
            name = gift.get("name", "").strip()
            if name and name not in gifts:
                icon_rel = gift.get("icon") or f"icons/{safe_filename(name)}.png"
                filename = Path(icon_rel).name
                gifts[name] = safe_filename(filename[:-4]) + ".png" if filename.endswith(".png") else safe_filename(name) + ".png"
    return gifts


JS_SCAN = """(targetNames) => {
    function norm(s) {
        return (s || '').replace(/[\\s·•.,:;'"!?()\\[\\]\\-_]/g, '').toLowerCase();
    }
    // 접힌 문단/아코디언 열기
    document.querySelectorAll('details:not([open])').forEach(d => d.setAttribute('open', ''));
    document.querySelectorAll('.wiki-folding').forEach(el => {
        el.querySelectorAll('dd, .wiki-folding-content').forEach(c => { c.style.display = 'block'; });
    });

    const normMap = {};
    for (const n of targetNames) {
        normMap[norm(n)] = n;
    }

    const imgs = document.querySelectorAll('img');
    const results = {};
    for (const img of imgs) {
        let rawUrl = img.getAttribute('data-src') || img.getAttribute('data-original') || img.currentSrc || img.src || '';
        if (!rawUrl || rawUrl.startsWith('data:')) continue;
        if (rawUrl.startsWith('//')) rawUrl = 'https:' + rawUrl;
        if (rawUrl.includes('namu.wiki') && !rawUrl.includes('i.namu.wiki')) continue;
        if (img.naturalWidth > 0 && img.naturalWidth < 20) continue;

        const alt = img.getAttribute('alt') || img.getAttribute('title') || '';
        const cleanAlt = alt
            .replace(/\\.(png|webp|jpg|jpeg)$/i, '')
            .replace(/^림버스\\s*컴퍼니[\\s_]*/i, '')
            .replace(/^림버스[\\s_]*/i, '')
            .replace(/(아이콘|icon)$/i, '');
        const nAlt = norm(cleanAlt);

        let matched = normMap[nAlt];

        if (!matched) {
            for (const k in normMap) {
                if (k.length >= 2 && nAlt && (nAlt === k || nAlt.includes(k))) {
                    matched = normMap[k];
                    break;
                }
            }
        }

        if (!matched) {
            const container = img.closest('td, tr, li, div');
            const boxText = norm(container ? container.innerText : (img.parentElement ? img.parentElement.innerText : ''));
            if (boxText) {
                let bestLen = 0;
                for (const k in normMap) {
                    if (k.length >= 2 && boxText.includes(k) && k.length > bestLen) {
                        matched = normMap[k];
                        bestLen = k.length;
                    }
                }
            }
        }

        if (matched && !results[matched]) {
            results[matched] = rawUrl;
        }
    }
    return results;
}"""


def main():
    packs_json, icons_dir = resolve_paths()
    if not packs_json.exists():
        print(f"[오류] packs.json을 찾을 수 없습니다: {packs_json}")
        sys.exit(1)

    icons_dir.mkdir(parents=True, exist_ok=True)
    gift_file_map = load_gifts(packs_json)
    all_names = list(gift_file_map.keys())
    print(f"대상 기프트: {len(all_names)}개")
    print(f"저장 폴더: {icons_dir}")

    with sync_playwright() as p:
        print("\nMicrosoft Edge를 실행합니다. Cloudflare 보안 확인이 뜨면 브라우저에서 통과해 주세요...")
        browser = p.chromium.launch(channel="msedge", headless=False)
        context = browser.new_context(viewport={"width": 1400, "height": 900})
        page = context.new_page()

        saved = 0
        skipped = 0
        failed = 0

        for label, src_url in SOURCES:
            missing_names = [n for n in all_names if not (icons_dir / gift_file_map[n]).exists()]
            if not missing_names:
                break

            print(f"\n[{label}] 페이지 열기 (남은 기프트 {len(missing_names)}개)...")
            page.goto(src_url, wait_until="domcontentloaded", timeout=60000)

            for _ in range(120):
                try:
                    ready = page.evaluate(
                        """() => {
                            const txt = document.body ? document.body.innerText : '';
                            const imgs = document.querySelectorAll('img').length;
                            return imgs > 15 && !txt.includes('Checking your browser');
                        }"""
                    )
                    if ready:
                        break
                except Exception:
                    pass
                time.sleep(1)

            total_h = page.evaluate("() => document.body.scrollHeight") or 15000
            for y in range(0, total_h + 800, 650):
                page.evaluate(f"window.scrollTo(0, {y})")
                time.sleep(0.12)
            time.sleep(1.2)

            found = page.evaluate(JS_SCAN, missing_names)
            print(f"[{label}] 매칭됨: {len(found)}개")

            for idx, (name, url) in enumerate(found.items(), 1):
                out_path = icons_dir / gift_file_map[name]
                if out_path.exists() and out_path.stat().st_size > 100:
                    skipped += 1
                    continue

                try:
                    referer = "https://namu.wiki/" if "namu.wiki" in url else "https://limbustrack.com/"
                    resp = context.request.get(
                        url,
                        headers={"Referer": referer},
                        timeout=15000,
                    )
                    if not resp.ok:
                        failed += 1
                        continue

                    img = Image.open(io.BytesIO(resp.body())).convert("RGBA")
                    img.thumbnail((128, 128), Image.Resampling.LANCZOS)
                    img.save(out_path, format="PNG", optimize=True)
                    saved += 1
                except Exception as e:
                    failed += 1
                    print(f"오류 ({name}): {e}")

        browser.close()

    missing = [n for n in all_names if not (icons_dir / gift_file_map[n]).exists()]
    print("\n=== 완료 ===")
    print(f"이번에 저장: {saved}개 | 기존 보유: {len(all_names) - len(missing) - saved}개 | 미수집: {len(missing)}개")
    if missing:
        print("미수집 목록:", ", ".join(missing))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        import traceback
        traceback.print_exc()
        input("\n[오류 발생] 창을 닫으려면 엔터를 누르세요...")
