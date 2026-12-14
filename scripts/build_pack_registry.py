"""팩 번호표 pack_registry.json 을 packs.json 순서로 다시 만든다.

공유 코드(안드로이드 GDB3, PC판 GDB2)는 팩을 이 번호로 적는다. 이미 퍼진 코드가
같은 팩을 가리키려면 번호가 바뀌면 안 되므로, 새 팩은 packs.json 맨 뒤에만 붙인다.
PC판(mango-star697/limbusmirrorbar)의 sync.py 가 이 파일을 받아 번호표를 늘린다.

새 팩을 넣은 뒤 main 에 올리기 전에 돌린다. validate_assets.py 가 확인한다.
"""

import json
from pathlib import Path

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
OUT = ASSET_DIR / "pack_registry.json"


def build() -> dict:
    packs = json.loads((ASSET_DIR / "packs.json").read_text(encoding="utf-8-sig"))["packs"]
    return {"order": [p["pack_id"] for p in packs]}


if __name__ == "__main__":
    OUT.write_text(json.dumps(build(), ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{OUT}: {len(build()['order'])} packs")
