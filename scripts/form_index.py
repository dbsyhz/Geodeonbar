"""입력 폼(claude.ai 아티팩트 '거던바 데이터 입력')이 쓰는 색인과 아이콘 묶음 그림을 만든다.

  python scripts/form_index.py <출력 폴더>

- giftindex.json: 기프트(이름 → 게임 번호·영문명·등급·키워드·든 팩·관측 여부·그림 칸)와
  팩(이름 → 번호·층·기프트·장) 목록. 폼이 이름을 치면 나머지 칸을 채우는 데 쓴다.
- sprite.png: 모든 기프트 아이콘을 64px 칸에 19열로 붙인 그림.
데이터(data/)를 바꾼 뒤 다시 만들어 폼에 올린다.
"""
import json
import re
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets/LimbusOverlay"
TILE, COLS = 64, 19


def norm(s: str) -> str:
    return re.sub(r"\s+", "", s)


def chapters() -> dict:
    src = (ROOT / "app/src/main/java/com/limbus/giftoverlay/PackChapters.kt").read_text(encoding="utf-8")
    order = re.search(r"val ORDER[^=]*=\s*listOf\((.*?)\)", src, re.S).group(1)
    by = dict(re.findall(r'"([^"]+)"\s+to\s+"([^"]+)"', src))
    return {"order": re.findall(r'"([^"]+)"', order), "by_pack": by}


def main(out: Path):
    out.mkdir(parents=True, exist_ok=True)
    gifts = json.loads((ROOT / "data/gifts.json").read_text(encoding="utf-8"))["gifts"]
    packs = json.loads((ROOT / "data/packs.json").read_text(encoding="utf-8"))["packs"]
    obs = json.loads((ROOT / "data/observation.json").read_text(encoding="utf-8"))
    chap = chapters()
    obs_ids = set(obs["gifts"])
    by_id = {g["id"]: g for g in gifts}
    in_packs: dict[str, list[str]] = {}
    for p in packs:
        for gid in p["gifts"]:
            in_packs.setdefault(gid, []).append(p["pack_name"])

    rows = (len(gifts) + COLS - 1) // COLS
    sheet = Image.new("RGBA", (COLS * TILE, rows * TILE), (0, 0, 0, 0))
    index = {}
    for i, g in enumerate(gifts):
        im = Image.open(ASSETS / g["icon"]).convert("RGBA")
        im.thumbnail((TILE, TILE))
        sheet.paste(im, ((i % COLS) * TILE + (TILE - im.width) // 2, (i // COLS) * TILE + (TILE - im.height) // 2))
        index[norm(g["name"])] = {
            "n": g["name"], "id": g["id"], "en": g.get("name_en", ""), "t": g["tier"], "k": g["keyword"],
            "pk": g.get("pack_key"), "ic": g["icon"], "p": in_packs.get(g["id"], []),
            "o": g["id"] in obs_ids, "i": i,
        }
    sheet.save(out / "sprite.png")
    pack_rows = [{
        "n": p["pack_name"], "id": p["pack_id"], "fn": p["floors_normal"], "fh": p["floors_hard"],
        "g": [by_id[x]["name"] for x in p["gifts"]], "c": chap["by_pack"].get(p["pack_name"], "기타"),
        **({"h": True} if p.get("hidden") else {}),
    } for p in packs]
    (out / "giftindex.json").write_text(json.dumps({
        "cols": COLS, "rows": rows, "season": obs["season"], "chapters": chap["order"],
        "gifts": index, "packs": pack_rows,
    }, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"기프트 {len(index)} · 팩 {len(pack_rows)} · 그림 {COLS}x{rows} → {out}")


if __name__ == "__main__":
    main(Path(sys.argv[1] if len(sys.argv) > 1 else "form_out"))
