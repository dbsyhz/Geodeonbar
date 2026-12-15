"""아이콘·팩 이미지의 해시 목록(asset_hashes.json)을 다시 만든다.

앱은 동기화할 때 이 목록을 받아 기기에 있는 그림과 해시를 비교하고, 다르면
새로 받는다. 이름은 그대로 두고 그림만 바꿔도 퍼지게 하려는 것이다.
scripts/build_data.py 가 같이 돌린다(이것만 따로 돌려도 된다). validate_assets.py 가
목록이 실제 파일과 다르면 막는다.

해시는 SHA-256 의 앞 16자(16진수)다. 앱의 PackRepository.hashHex 와 같아야 한다.
"""

import hashlib
import json
from pathlib import Path

ASSET_DIR = Path("app/src/main/assets/LimbusOverlay")
OUT = ASSET_DIR / "asset_hashes.json"
FOLDERS = ("icons", "pack_icons")
EXTS = {".png", ".webp", ".jpg"}


def file_hash(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()[:16]


def build() -> dict:
    files = {}
    for folder in FOLDERS:
        for p in sorted((ASSET_DIR / folder).iterdir()):
            if p.is_file() and p.suffix.lower() in EXTS:
                files[f"{folder}/{p.name}"] = file_hash(p)
    return {"algo": "sha256-16", "files": files}


def main():
    doc = build()
    OUT.write_text(json.dumps(doc, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"Wrote {OUT} ({len(doc['files'])} files)")


if __name__ == "__main__":
    main()
