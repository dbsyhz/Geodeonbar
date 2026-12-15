"""앱이 쓰는 기프트 이름 전체 목록 gift_names.json 을 만든다.

획득 팝업에서 읽은 이름을 테마팩 고유 기프트(packs.json)에서 못 찾으면 이 목록에서
찾아 기록에 남긴다. data/gift_names_ko.json(게임 id → 이름)에 관측 기프트
(observation.json)를 더한다. 내용이 바뀌면 version 을 1 올린다(앱은 version 이
높을 때만 바꿔 쓴다).

새 기프트를 넣었으면 main 에 올리기 전에 돌린다. validate_assets.py 가 확인한다.
"""

import json
from pathlib import Path

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
OUT = ASSET_DIR / "gift_names.json"


def build_names() -> dict:
    names = dict(json.loads(Path("data/gift_names_ko.json").read_text(encoding="utf-8"))["names"])
    obs = json.loads((ASSET_DIR / "observation.json").read_text(encoding="utf-8-sig"))
    for g in obs.get("gifts", []):
        gid, name = str(g.get("id", "")), g.get("name", "")
        if gid.isdigit() and name:
            names[gid] = name
    return dict(sorted(names.items(), key=lambda kv: int(kv[0])))


if __name__ == "__main__":
    names = build_names()
    old = json.loads(OUT.read_text(encoding="utf-8")) if OUT.exists() else {"version": 0, "names": {}}
    version = old.get("version", 0) + (1 if old.get("names") != names else 0)
    OUT.write_text(json.dumps({"version": version, "names": names}, ensure_ascii=False, indent=1) + "\n",
                   encoding="utf-8")
    print(f"{OUT}: {len(names)} gifts, version {version}")
