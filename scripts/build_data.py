"""data/ 원본 세 파일로 앱이 받는 데이터 파일을 전부 만든다.

손으로 고치는 것은 data/ 의 세 파일뿐이다.
- data/gifts.json        기프트마다 한 줄. 게임 번호, 이름, 영문명, 등급, 키워드,
                         테마팩 기프트면 옛 번호(pack_key)와 별칭, 아이콘
- data/packs.json        팩마다 한 줄. 순서가 곧 공유 코드 번호다. 기프트는 게임 번호만
- data/observation.json  관측 시즌·비용·키워드 묶음, 관측 기프트 게임 번호

만드는 파일(app/src/main/assets/LimbusOverlay/). 설치된 앱과 PC판이 지금 모양 그대로
받아 쓰므로 모양을 바꾸지 않는다.
- packs.json         팩마다 기프트를 {id: 옛 번호, name, aliases, icon} 로 펼친다
- observation.json   관측 기프트를 {id, name, name_en, tier, icon, pack_gift_id} 로 펼친다
- gift_names.json    게임 번호 → 이름 전체, 키워드(공통 빼고)
- pack_registry.json 팩 순서 번호표(PC판이 받는다)
- asset_hashes.json  아이콘·팩 그림 해시

내용이 바뀐 파일만 version 을 1 올린다. 원본에 모순(없는 번호, 겹치는 이름, 없는
그림 등)이 있으면 아무것도 쓰지 않고 1 로 끝난다.

    python scripts/build_data.py          만들어 쓴다
    python scripts/build_data.py --check  쓰지 않고 지금 파일이 원본과 같은지만 본다
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_asset_hashes  # noqa: E402

DATA = Path("data")
ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")


# ------------------------------------------------------------------ 원본 쓰기 모양

def dump_rows(head: dict, key: str, rows: list) -> str:
    """{...머리 칸..., key: [한 줄에 하나씩]} 모양. 손으로 고치고 diff 보기 쉽게."""
    lines = ["{"]
    for k, v in head.items():
        lines.append(f"  {json.dumps(k, ensure_ascii=False)}: {json.dumps(v, ensure_ascii=False)},")
    lines.append(f"  {json.dumps(key)}: [")
    body = [f"    {json.dumps(r, ensure_ascii=False)}" for r in rows]
    lines.append(",\n".join(body))
    lines.append("  ]")
    lines.append("}")
    return "\n".join(lines) + "\n"


def read(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


# ------------------------------------------------------------------ 만들기

class DataError(Exception):
    pass


def build_all() -> dict[str, str]:
    """만들 파일 이름 → 내용(문자열). version 은 아직 0."""
    gifts_doc = read(DATA / "gifts.json")
    packs_doc = read(DATA / "packs.json")
    obs_doc = read(DATA / "observation.json")
    problems: list[str] = []

    gifts = {}
    names = {}
    keys = {}
    for g in gifts_doc["gifts"]:
        gid = g["id"]
        if gid in gifts:
            problems.append(f"기프트 번호 {gid} 가 두 번 있습니다")
        gifts[gid] = g
        if g["name"] in names:
            problems.append(f"기프트 이름 '{g['name']}' 이 {names[g['name']]}, {gid} 두 번호에 있습니다")
        names[g["name"]] = gid
        if "pack_key" in g:
            if g["pack_key"] in keys:
                problems.append(f"옛 번호 {g['pack_key']} 가 {keys[g['pack_key']]}, {gid} 에 겹칩니다")
            keys[g["pack_key"]] = gid
        for icon in {g["icon"], g.get("obs_icon", g["icon"])}:
            if not (ASSET_DIR / icon).exists():
                problems.append(f"{gid} {g['name']}: 그림 {icon} 이 없습니다")

    # packs.json
    out_packs = []
    for p in packs_doc["packs"]:
        expanded = []
        short = {}
        for gid in p["gifts"]:
            g = gifts.get(gid)
            if g is None:
                problems.append(f"{p['pack_name']}: 기프트 번호 {gid} 가 gifts.json 에 없습니다")
                continue
            if "pack_key" not in g:
                problems.append(f"{p['pack_name']}: {gid} {g['name']} 에 pack_key 가 없습니다")
                continue
            # 공유 코드 GDB3 는 옛 번호 16진수 앞 4자리로 기프트를 적는다
            k4 = g["pack_key"][5:9]
            if k4 in short:
                problems.append(f"{p['pack_name']}: {short[k4]}, {g['name']} 의 공유 코드 번호가 겹칩니다")
            short[k4] = g["name"]
            expanded.append({"id": g["pack_key"], "name": g["name"],
                             "aliases": g.get("aliases", []), "icon": g["icon"]})
        if not (ASSET_DIR / p["pack_image"]).exists():
            problems.append(f"{p['pack_name']}: 팩 그림 {p['pack_image']} 이 없습니다")
        out_packs.append({
            "pack_id": p["pack_id"],
            "pack_name": p["pack_name"],
            "aliases": p["aliases"],
            "floors": sorted(set(p["floors_normal"]) | set(p["floors_hard"])),
            "gifts": expanded,
            "pack_image": p["pack_image"],
            "floors_normal": p["floors_normal"],
            "floors_hard": p["floors_hard"],
            # 히든 팩: 앱의 루트 프리셋 목록에만 안 나온다. 히든일 때만 적는다.
            **({"hidden": True} if p.get("hidden") else {}),
        })
    pack_ids = [p["pack_id"] for p in out_packs]
    if len(set(pack_ids)) != len(pack_ids):
        problems.append("pack_id 가 겹칩니다")
    packs_json = {"version": 0, "source": packs_doc["source"], "packs": out_packs,
                  "floors_source": packs_doc["floors_source"]}

    # observation.json
    out_obs = []
    for gid in obs_doc["gifts"]:
        g = gifts.get(gid)
        if g is None:
            problems.append(f"관측 기프트 {gid} 가 gifts.json 에 없습니다")
            continue
        # obs_icon: 관측창이 팩과 다른 그림 파일을 쓰는 몇 개(9308~9313). 그림 정리(2단계) 때 없앤다
        row = {"id": gid, "name": g["name"], "name_en": g["name_en"], "tier": g["tier"],
               "icon": g.get("obs_icon", g["icon"])}
        if "pack_key" in g:
            row["pack_gift_id"] = g["pack_key"]
        out_obs.append(row)
    obs_ids = set(obs_doc["gifts"])
    for grp in obs_doc["groups"]:
        stray = [i for i in grp["gifts"] if i not in obs_ids]
        if stray:
            problems.append(f"관측 {grp['keyword']} 묶음에 관측 목록에 없는 기프트: {stray}")
    obs_json = {"version": 0, "season": obs_doc["season"], "max_select": obs_doc["max_select"],
                "starlight_costs": obs_doc["starlight_costs"], "groups": obs_doc["groups"],
                "gifts": out_obs, "sources": obs_doc["sources"]}

    if problems:
        raise DataError("\n".join(problems))

    # 키워드: 기프트 틀 오른쪽 아래 마크용. '공통' 은 마크가 없으니 뺀다.
    names_json = {"version": 0, "names": {gid: gifts[gid]["name"] for gid in sorted(gifts, key=int)},
                  "keywords": {gid: gifts[gid]["keyword"] for gid in sorted(gifts, key=int)
                               if gifts[gid].get("keyword") and gifts[gid]["keyword"] != "공통"},
                  # 등급: 기프트 틀 왼쪽 위 숫자용. 글자로 적는다("1"~"5", "EX").
                  "tiers": {gid: str(gifts[gid]["tier"]) for gid in sorted(gifts, key=int)
                            if gifts[gid].get("tier") is not None}}
    registry = {"order": pack_ids}
    return {
        "packs.json": json.dumps(packs_json, ensure_ascii=False, indent=2),
        "observation.json": json.dumps(obs_json, ensure_ascii=False, indent=2),
        "gift_names.json": json.dumps(names_json, ensure_ascii=False, indent=1) + "\n",
        "pack_registry.json": json.dumps(registry, ensure_ascii=False, indent=1) + "\n",
    }


def with_version(name: str, text: str) -> str:
    """지금 파일과 내용(version 빼고)이 같으면 그 version, 다르면 +1 을 넣는다."""
    doc = json.loads(text)
    if "version" not in doc:
        return text
    path = ASSET_DIR / name
    old = read(path) if path.exists() else {}
    old_version = old.get("version", 0)
    same = {k: v for k, v in old.items() if k != "version"} == {k: v for k, v in doc.items() if k != "version"}
    version = old_version if same else old_version + 1
    return text.replace('"version": 0', f'"version": {version}', 1)


def main():
    check = "--check" in sys.argv
    try:
        files = {n: with_version(n, t) for n, t in build_all().items()}
    except DataError as e:
        for line in str(e).splitlines():
            print(f"::error::{line}")
        sys.exit(1)
    hashes = build_asset_hashes.build()
    files["asset_hashes.json"] = json.dumps(hashes, ensure_ascii=False, indent=1) + "\n"

    stale = []
    for name, text in files.items():
        path = ASSET_DIR / name
        now = path.read_text(encoding="utf-8") if path.exists() else None
        if now != text:
            stale.append(name)
            if not check:
                path.write_text(text, encoding="utf-8")
    if check:
        if stale:
            print(f"::error::data/ 원본과 다른 파일: {', '.join(stale)}. python scripts/build_data.py 를 돌리세요")
            sys.exit(1)
        print("Generated files OK")
    else:
        print(f"바뀐 파일: {', '.join(stale) if stale else '없음'}")


if __name__ == "__main__":
    main()
