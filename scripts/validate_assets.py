"""packs.json, observation.json 을 main 에 올리기 전에 데이터가 멀쩡한지 확인한다.

설치된 앱은 main 의 packs.json 을 그대로 받아 쓰므로, 여기서 걸러내지 못하면
잘못된 데이터가 그 주에 모든 사용자에게 퍼진다. 문제가 있으면 1 로 끝나서
커밋 단계가 돌지 않게 한다.

- JSON 으로 읽히는지
- 예전 앱이 기대하는 칸이 같은 형식으로 남아 있는지
- 팩, 기프트 수가 지난 커밋보다 크게 줄지 않았는지
- version 이 줄지 않았는지
- asset_hashes.json 이 실제 이미지 파일과 맞는지
- 팩 순서가 지난 커밋 순서를 앞에 그대로 두는지(공유 코드 번호), pack_registry.json 과 같은지
"""

import json
import os
import subprocess
import sys
from pathlib import Path

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
MAX_SHRINK = 0.1
errors: list[str] = []


def fail(msg: str):
    errors.append(msg)
    print(f"::error::{msg}")


# 비교할 지난 커밋. 로컬에서는 HEAD(올리기 전 확인), CI 에서는 VALIDATE_BASE=HEAD~1.
BASE_REF = os.environ.get("VALIDATE_BASE", "HEAD")


def previous(path: Path):
    try:
        raw = subprocess.run(["git", "show", f"{BASE_REF}:{path.as_posix()}"],
                             check=True, capture_output=True).stdout
        return json.loads(raw.decode("utf-8-sig"))
    except Exception:
        return None


def current(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except Exception as e:
        fail(f"{path.name} 를 읽을 수 없습니다: {e}")
        return None


def is_int_list(v):
    return isinstance(v, list) and all(isinstance(x, int) for x in v)


def check_count(name, label, old, new):
    if old and new < old * (1 - MAX_SHRINK):
        fail(f"{name}: {label} 수가 {old} -> {new} 로 크게 줄었습니다")


def check_version(name, old_doc, new_doc):
    if old_doc and new_doc.get("version", 0) < old_doc.get("version", 0):
        fail(f"{name}: version 이 {old_doc.get('version')} -> {new_doc.get('version')} 로 내려갔습니다")


def check_packs():
    path = ASSET_DIR / "packs.json"
    doc = current(path)
    if doc is None:
        return
    if not isinstance(doc.get("version"), int):
        fail("packs.json: version 이 숫자가 아닙니다")
    packs = doc.get("packs")
    if not isinstance(packs, list) or not packs:
        fail("packs.json: packs 가 비었습니다")
        return
    gifts = 0
    for i, p in enumerate(packs):
        where = f"packs.json: {p.get('pack_name', i)}"
        for key in ("pack_id", "pack_name"):
            if not isinstance(p.get(key), str) or not p[key]:
                fail(f"{where}: {key} 가 없습니다")
        for key in ("floors", "floors_normal", "floors_hard"):
            if key in p and not is_int_list(p[key]):
                fail(f"{where}: {key} 가 숫자 목록이 아닙니다")
        if not isinstance(p.get("gifts", []), list):
            fail(f"{where}: gifts 가 목록이 아닙니다")
            continue
        for g in p.get("gifts", []):
            gifts += 1
            if not isinstance(g.get("id"), str) or not isinstance(g.get("name"), str) or not g["name"]:
                fail(f"{where}: id 나 name 이 없는 기프트가 있습니다")
            if "icon" in g and not isinstance(g["icon"], str):
                fail(f"{where}: {g.get('name')} 의 icon 이 문자열이 아닙니다")
    old = previous(path)
    if old:
        check_version("packs.json", old, doc)
        check_count("packs.json", "팩", len(old.get("packs", [])), len(packs))
        check_count("packs.json", "기프트",
                    sum(len(p.get("gifts", [])) for p in old.get("packs", [])), gifts)


def check_observation():
    path = ASSET_DIR / "observation.json"
    if not path.exists():
        return
    doc = current(path)
    if doc is None:
        return
    gifts = doc.get("gifts")
    if not isinstance(gifts, list) or not gifts:
        fail("observation.json: gifts 가 비었습니다")
        return
    ids = set()
    for g in gifts:
        if not isinstance(g.get("id"), str) or not isinstance(g.get("name"), str) or not g["name"]:
            fail("observation.json: id 나 name 이 없는 기프트가 있습니다")
        ids.add(g.get("id"))
    for grp in doc.get("groups", []):
        stray = [i for i in grp.get("gifts", []) if i not in ids]
        if stray:
            fail(f"observation.json: {grp.get('keyword')} 묶음에 목록에 없는 기프트 {len(stray)}개")
    if not is_int_list(doc.get("starlight_costs", [])):
        fail("observation.json: starlight_costs 가 숫자 목록이 아닙니다")
    old = previous(path)
    if old:
        check_version("observation.json", old, doc)
        if old.get("season") == doc.get("season"):
            check_count("observation.json", "기프트", len(old.get("gifts", [])), len(gifts))


def check_asset_hashes():
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from build_asset_hashes import OUT, build
    if not OUT.exists():
        fail("asset_hashes.json 이 없습니다. python scripts/build_asset_hashes.py 를 돌리세요")
        return
    doc = current(OUT)
    if doc is None:
        return
    want = build()["files"]
    have = doc.get("files", {})
    if have != want:
        diff = sorted(set(want.items()) ^ set(have.items()))
        names = sorted({k for k, _ in diff})
        fail(f"asset_hashes.json 이 이미지와 다릅니다({len(names)}개: {', '.join(names[:5])}). "
             "python scripts/build_asset_hashes.py 를 돌리세요")


def check_pack_order():
    """공유 코드는 팩을 packs.json 순서 번호로 적는다. 순서가 바뀌면 퍼진 코드가 엉뚱한 팩이 된다."""
    path = ASSET_DIR / "packs.json"
    doc = current(path)
    if doc is None:
        return
    ids = [p.get("pack_id") for p in doc.get("packs", [])]
    old = previous(path)
    if old:
        old_ids = [p.get("pack_id") for p in old.get("packs", [])]
        if ids[:len(old_ids)] != old_ids:
            at = next(i for i, (a, b) in enumerate(zip(old_ids, ids + [None] * len(old_ids))) if a != b)
            fail(f"packs.json: 팩 순서가 {at}번째부터 바뀌었습니다. 새 팩은 맨 뒤에만 붙이고 "
                 "기존 팩을 지우거나 옮기지 마세요(공유 코드 번호가 어긋납니다)")
    reg_path = ASSET_DIR / "pack_registry.json"
    if not reg_path.exists():
        fail("pack_registry.json 이 없습니다. python scripts/build_pack_registry.py 를 돌리세요")
        return
    reg = current(reg_path)
    if reg is None:
        return
    if reg.get("order") != ids:
        fail("pack_registry.json 이 packs.json 순서와 다릅니다. python scripts/build_pack_registry.py 를 돌리세요")


def check_gift_names():
    """gift_names.json 이 build_gift_names.py 결과와 같아야 한다."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("bgn", Path(__file__).with_name("build_gift_names.py"))
    bgn = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(bgn)
    path = ASSET_DIR / "gift_names.json"
    doc = current(path) if path.exists() else None
    if doc is None:
        fail("gift_names.json 이 없습니다. python scripts/build_gift_names.py 를 돌리세요")
        return
    if doc.get("names") != bgn.build_names():
        fail("gift_names.json 이 data/gift_names_ko.json·observation.json 과 다릅니다. "
             "python scripts/build_gift_names.py 를 돌리세요")
    old = previous(path)
    if old and old.get("names") != doc.get("names") and doc.get("version", 0) <= old.get("version", 0):
        fail("gift_names.json: 내용이 바뀌었는데 version 이 그대로입니다")


def main():
    check_packs()
    check_pack_order()
    check_gift_names()
    check_observation()
    check_asset_hashes()
    if errors:
        print(f"{len(errors)} problem(s); nothing will be committed.")
        sys.exit(1)
    print("Assets OK")


if __name__ == "__main__":
    main()
