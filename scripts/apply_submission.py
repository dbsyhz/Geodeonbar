"""입력 폼에서 보낸 것 하나(schema 2)를 data/ 세 파일과 그림 폴더에 한 번에 넣는다.

  python scripts/apply_submission.py <보낸것.json> --assets <그림 폴더> [--saigo <saigo 폴더>] [--dry-run]

- <보낸것.json>: 폼 db 의 submissions 문서 data 그대로(kind "batch", schema 2).
- --assets: 폼이 올린 그림(icon_asset / pack_image_asset 의 id)을 받아 둔 폴더. 파일 이름이
  id 로 시작하면 된다(read_asset 으로 받은 그대로 두면 된다).
- --saigo: Saigo Snapshot 을 받은 폴더(gifts.json, icons/). 게임 번호·영문명·등급·키워드가
  비어 있는 기프트를 이름으로 찾아 채우고, 아이콘을 안 올린 새 기프트의 그림을 가져온다.
- --dry-run: 무엇을 바꿀지만 찍고 쓰지 않는다.

하는 일
1. 기프트: data/gifts.json 에 있으면 고친 칸만 바꾸고, 없으면 게임 번호 자리에 새 줄을 넣는다.
   팩에 들어가는 기프트에는 pack_key(gift_ + sha1(이름) 앞 8자리)와 별칭을 붙인다(있으면 그대로).
   올린 아이콘은 긴 변 128px PNG 로 icons/<이름>.png(팩 기프트) 또는 icons/egogift_<번호>.png.
2. 팩: 새 팩은 data/packs.json 맨 끝에 붙이고 팩 그림을 높이 360px 로 맞춰 pack_icons/ 에 둔다.
   폼에서 '히든' 을 체크했으면 "hidden": true 를 적는다(앱의 루트 프리셋 목록에만 안 나온다).
   이미 있는 팩이면 기프트 번호만 더한다. 장을 골랐으면 PackChapters.kt 표에도 넣는다(릴리스 필요).
3. 관측: 관측창에 띄울 기프트는 observation.json 의 gifts 와 키워드 묶음에 더한다. 시즌도 바꾼다.
4. 마지막에 scripts/build_data.py 를 돌린다. 모순이 있으면 거기서 멈춘다.
"""
import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
from build_data import dump_rows  # noqa: E402

DATA = ROOT / "data"
ASSETS = ROOT / "app/src/main/assets/LimbusOverlay"
CHAPTERS_KT = ROOT / "app/src/main/java/com/limbus/giftoverlay/PackChapters.kt"

KW_KO = ["공통", "화상", "출혈", "진동", "파열", "침잠", "호흡", "충전", "참격", "관통", "타격"]
KW_EN = {"공통": "None", "화상": "Combustion", "출혈": "Laceration", "진동": "Vibration", "파열": "Burst",
         "침잠": "Sinking", "호흡": "Breath", "충전": "Charge", "참격": "Slash", "관통": "Penetrate", "타격": "Hit"}
SAIGO_KW = {"None": "공통", "Combustion": "화상", "Laceration": "출혈", "Vibration": "진동", "Burst": "파열",
            "Sinking": "침잠", "Breath": "호흡", "Charge": "충전", "Slash": "참격", "Penetrate": "관통", "Hit": "타격"}


class Stop(Exception):
    pass


def norm(s: str) -> str:
    return re.sub(r"\s+", "", s)


def stripped(s: str) -> str:
    return re.sub(r"[\s\W_]+", "", s)


def pack_aliases(name: str) -> list[str]:
    """띄어쓰기를 뺀 이름, 복각팩이면 '<원본> 복각' 도."""
    out = [name.replace(" ", "")] if " " in name else []
    if name.endswith(" BokGak"):
        out.append(name[: -len(" BokGak")] + " 복각")
    return out


def safe_file(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip()


def sha8(s: str) -> str:
    return hashlib.sha1(s.encode("utf-8")).hexdigest()[:8]


def read(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def dump_obs(d: dict) -> str:
    lines = ["{"]
    for k, v in d.items():
        if k in ("groups", "gifts"):
            continue
        lines.append(f"  {json.dumps(k, ensure_ascii=False)}: {json.dumps(v, ensure_ascii=False)},")
    lines.append('  "groups": [')
    lines.append(",\n".join(f"    {json.dumps(g, ensure_ascii=False)}" for g in d["groups"]))
    lines.append("  ],")
    lines.append(f'  "gifts": {json.dumps(d["gifts"], ensure_ascii=False)}')
    lines.append("}")
    return "\n".join(lines) + "\n"


def find_asset(folder: Path | None, asset_id: str) -> Path:
    if folder is None:
        raise Stop(f"그림 {asset_id} 를 찾을 폴더(--assets)가 없습니다")
    hits = sorted(p for p in folder.rglob("*") if p.is_file() and asset_id in p.name)
    if not hits:
        raise Stop(f"그림 {asset_id} 가 {folder} 에 없습니다")
    return hits[0]


def save_icon(src: Path, dest: Path):
    im = Image.open(src).convert("RGBA")
    box = im.getbbox()
    if box:
        im = im.crop(box)
    im.thumbnail((128, 128), Image.LANCZOS)
    dest.parent.mkdir(parents=True, exist_ok=True)
    im.save(dest)


def save_pack_image(src: Path, dest: Path):
    im = Image.open(src).convert("RGBA")
    box = im.getbbox()
    if box:
        im = im.crop(box)
    w = max(1, round(im.width * 360 / im.height))
    im.resize((w, 360), Image.LANCZOS).save(dest)


def add_chapter(pack_name: str, chapter: str, log: list, dry: bool):
    src = CHAPTERS_KT.read_text(encoding="utf-8")
    if f'"{pack_name}" to ' in src:
        log.append(f"장 표에 이미 있음: {pack_name}")
        return
    m = re.search(r"(val BY_PACK_NAME: Map<String, String> = mapOf\(.*?)(\n\s*\))", src, re.S)
    if not m:
        raise Stop("PackChapters.kt 의 BY_PACK_NAME 을 못 찾았습니다")
    body = m.group(1).rstrip()
    if not body.endswith(","):
        body += ","
    new = body + f'\n        "{pack_name}" to "{chapter}"' + m.group(2)
    src = src[:m.start()] + new + src[m.end():]
    log.append(f"장 표에 넣음: {pack_name} → {chapter} (앱 코드라 릴리스해야 반영)")
    if not dry:
        CHAPTERS_KT.write_text(src, encoding="utf-8")


def apply(sub: dict, assets: Path | None, saigo: Path | None, dry: bool) -> list[str]:
    if sub.get("kind") != "batch" or sub.get("schema") != 2:
        raise Stop("schema 2 의 batch 가 아닙니다(옛 폼에서 보낸 것은 손으로 넣습니다)")
    gifts_doc = read(DATA / "gifts.json")
    packs_doc = read(DATA / "packs.json")
    obs = read(DATA / "observation.json")
    gifts = gifts_doc["gifts"]
    packs = packs_doc["packs"]
    by_name = {norm(g["name"]): g for g in gifts}
    by_id = {g["id"]: g for g in gifts}
    saigo_rows = {}
    if saigo:
        for r in read(saigo / "gifts.json"):
            saigo_rows[norm(r["name"])] = r
    log: list[str] = []
    copies: list[tuple] = []    # (함수, 원본, 대상)

    # ---- 팩
    pack = sub.get("pack")
    target = None
    if pack and pack.get("mode") == "new":
        name = pack["pack_name"].strip()
        if any(p["pack_name"] == name for p in packs):
            raise Stop(f"팩 {name} 은 이미 있습니다. '이미 있는 팩' 으로 보내야 합니다")
        if not pack.get("pack_image_asset"):
            raise Stop(f"새 팩 {name} 의 팩 그림이 없습니다")
        img = f"pack_icons/{safe_file(name)}.png"
        copies.append((save_pack_image, find_asset(assets, pack["pack_image_asset"]), ASSETS / img))
        target = {
            "pack_id": "pack_" + sha8(name), "pack_name": name,
            "aliases": pack.get("aliases") or pack_aliases(name),
            "floors_normal": sorted(set(pack.get("floors_normal", []))),
            "floors_hard": sorted(set(pack.get("floors_hard", []))),
            "pack_image": img, "gifts": [],
        }
        if pack.get("hidden"):
            target["hidden"] = True
        packs.append(target)
        log.append(f"새 팩: {name} ({target['pack_id']}) 일반 {target['floors_normal']} 하드 {target['floors_hard']}"
                   + (" · 히든(루트 프리셋에 안 나옴)" if pack.get("hidden") else ""))
        # 장은 루트 프리셋 목록에서만 쓴다
        if not pack.get("hidden") and pack.get("chapter") and pack["chapter"] != "기타":
            add_chapter(name, pack["chapter"], log, dry)
    elif pack and pack.get("mode") == "existing":
        target = next((p for p in packs if p["pack_name"] == pack["pack_name"]), None)
        if target is None:
            raise Stop(f"팩 {pack['pack_name']} 이 없습니다")
        if pack.get("pack_image_asset"):
            copies.append((save_pack_image, find_asset(assets, pack["pack_image_asset"]), ASSETS / target["pack_image"]))
            log.append(f"팩 그림 교체: {target['pack_name']}")

    # ---- 기프트
    group_of = {g["keyword"]: g for g in obs["groups"]}
    for s in sub.get("gifts", []):
        name = s["name"].strip()
        if not name:
            continue
        cur = by_name.get(norm(name)) or (by_id.get(str(s.get("id"))) if s.get("id") else None)
        sg = saigo_rows.get(norm(name))
        gid = str(s.get("id") or (cur and cur["id"]) or (sg and sg.get("game_id")) or "")
        if not gid:
            raise Stop(f"{name}: 게임 번호를 못 찾았습니다(--saigo 를 주거나 폼에 번호를 적어 다시 보냅니다)")
        tier = s.get("tier") or (sg and sg.get("grade"))
        kw = s.get("keyword") or (sg and SAIGO_KW.get(sg.get("keyword"), sg.get("keyword")))
        en = s.get("name_en") or (sg and sg.get("name_en")) or ""
        if isinstance(tier, str) and tier.isdigit():
            tier = int(tier)
        if kw and kw not in KW_KO:
            raise Stop(f"{name}: 키워드 {kw} 를 모릅니다")
        in_pack = bool(s.get("in_pack")) and target is not None
        if cur is None:
            if tier is None or not kw:
                raise Stop(f"{name}: 새 기프트인데 등급·키워드가 없습니다")
            row = {"id": gid, "name": name, "name_en": en, "tier": tier, "keyword": kw}
            if in_pack:
                row["pack_key"] = "gift_" + sha8(name)
                row["aliases"] = s.get("aliases") or ([stripped(name)] if stripped(name) != name else [])
                row["icon"] = f"icons/{safe_file(name)}.png"
            else:
                row["icon"] = f"icons/egogift_{gid}.png"
            if gid in by_id:
                raise Stop(f"{name}: 번호 {gid} 는 이미 {by_id[gid]['name']} 가 씁니다")
            pos = next((i for i, g in enumerate(gifts) if g["id"] > gid), len(gifts))
            gifts.insert(pos, row)
            by_name[norm(name)] = row
            by_id[gid] = row
            cur = row
            log.append(f"새 기프트: {gid} {name} ({tier}등급 {kw})")
            if not s.get("icon_asset"):
                if saigo and (saigo / f"icons/egogift_{gid}.png").exists():
                    copies.append((save_icon, saigo / f"icons/egogift_{gid}.png", ASSETS / row["icon"]))
                else:
                    raise Stop(f"{name}: 새 기프트인데 아이콘이 없습니다")
        else:
            changed = []
            for k, v in (("name_en", en), ("tier", tier), ("keyword", kw)):
                if v not in (None, "") and cur.get(k) != v:
                    changed.append(f"{k} {cur.get(k)!r}→{v!r}")
                    cur[k] = v
            if changed:
                log.append(f"기프트 고침: {cur['id']} {cur['name']} · " + ", ".join(changed))
            if in_pack and "pack_key" not in cur:
                cur["pack_key"] = "gift_" + sha8(cur["name"])
                cur.setdefault("aliases", s.get("aliases") or ([stripped(cur["name"])] if stripped(cur["name"]) != cur["name"] else []))
                log.append(f"팩 기프트가 됨: {cur['id']} {cur['name']} ({cur['pack_key']})")
        if s.get("icon_asset"):
            copies.append((save_icon, find_asset(assets, s["icon_asset"]), ASSETS / cur["icon"]))
            log.append(f"아이콘: {cur['name']} → {cur['icon']}")
        if in_pack and cur["id"] not in target["gifts"]:
            target["gifts"].append(cur["id"])
            log.append(f"팩에 넣음: {target['pack_name']} ← {cur['name']}")
        if s.get("observed"):
            if cur["id"] not in obs["gifts"]:
                obs["gifts"].append(cur["id"])
            grp = group_of[KW_EN[cur["keyword"]]]
            for g in obs["groups"]:
                if cur["id"] in g["gifts"] and g is not grp:
                    g["gifts"].remove(cur["id"])
            if cur["id"] not in grp["gifts"]:
                grp["gifts"].append(cur["id"])
                log.append(f"관측에 넣음: {cur['name']} ({grp['label']})")

    if target is not None and pack.get("mode") == "new" and not target["gifts"]:
        log.append(f"주의: 새 팩 {target['pack_name']} 에 기프트가 없습니다")
    if sub.get("season"):
        obs["season"] = int(sub["season"])
        log.append(f"관측 시즌 → {obs['season']}")

    if not dry:
        for fn, src, dest in copies:
            fn(src, dest)
        head = {k: v for k, v in gifts_doc.items() if k != "gifts"}
        (DATA / "gifts.json").write_text(dump_rows(head, "gifts", gifts), encoding="utf-8")
        head = {k: v for k, v in packs_doc.items() if k != "packs"}
        (DATA / "packs.json").write_text(dump_rows(head, "packs", packs), encoding="utf-8")
        (DATA / "observation.json").write_text(dump_obs(obs), encoding="utf-8")
        r = subprocess.run([sys.executable, "scripts/build_data.py"], cwd=ROOT, capture_output=True, text=True)
        log.append(r.stdout.strip() or r.stderr.strip())
        if r.returncode != 0:
            raise Stop("build_data.py 가 멈췄습니다:\n" + r.stderr + r.stdout)
    return log


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("submission")
    ap.add_argument("--assets")
    ap.add_argument("--saigo")
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args()
    sub = read(Path(a.submission))
    sub = sub.get("data", sub)
    try:
        for line in apply(sub, Path(a.assets) if a.assets else None, Path(a.saigo) if a.saigo else None, a.dry_run):
            print("-", line)
    except Stop as e:
        print("멈춤:", e, file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
