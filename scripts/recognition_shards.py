"""인식 성적표를 여러 에뮬레이터에 나눠 돌리고 하나로 합친다(.github/workflows/recognition-test.yml).

  python scripts/recognition_shards.py plan  <labels.json> --cases "048,067" --shards 0
  python scripts/recognition_shards.py merge <labels.json> <조각 폴더> --cases "048,067" --baseline <speed_baseline.json>

- plan: 장면을 걸리는 시간이 비슷하게 나눠 [{"id": 1, "cases": "파일,파일"}] 을 찍는다.
  --shards 0 이면 장면 수에 맞춰 정한다(한 대에 2분 반쯤, 많아야 6대).
- merge: 조각마다 나온 report.json 을 모아 성적표(마크다운)를 찍는다. 빠지거나 겹친 장면이
  있으면 성적표에 적고 1 로 끝난다. 한 대가 안 켜진 것을 통과로 보면 안 되기 때문이다.
"""
import argparse
import json
import sys
from pathlib import Path

MAX_SHARDS = 6
TARGET_SEC = 150
# 화면 종류마다 에뮬레이터에서 한 장에 걸린 초(2026-12-24 실측). 없는 종류는 7초로 본다.
SECONDS = {"none": 26, "pack_select": 20, "observe": 17, "reward": 11.5, "event_reward": 9.5, "acquire": 4.4,
           "loading": 4.6, "other": 5, "run_clear": 5, "node": 5, "owned_popup": 5}

LABEL = {
    "screen": "화면 판정", "screen_not": "엉뚱한 화면 아님", "floor": "층", "pack": "현재 팩",
    "packs": "팩 선택 칸", "pack_missed": "다 읽은 팩 화면을 다시 안 읽음", "acquire": "획득 기프트 맞힘", "acquire_exact": "획득 이름 똑같이 읽음",
    "acquire_none": "획득 아닌데 안 잡음", "acquire_extra": "엉뚱한 기프트 안 섞임",
    "owned_include": "보유 목록에서 찾음", "owned_exclude": "보유 목록 오대조 없음",
}


def pick(labels: Path, cases: str) -> list[dict]:
    """cases(파일 이름 앞부분, 쉼표나 빈칸)에 맞는 장면. 비었으면 전부."""
    only = [c for c in cases.replace(",", " ").split() if c]
    rows = json.loads(labels.read_text(encoding="utf-8"))["cases"]
    return [r for r in rows if not only or any(r["file"].startswith(p) for p in only)]


def plan(rows: list[dict], shards: int) -> list[dict]:
    # 같은 사진을 두 가지 정답으로 쓰는 장면이 있다(덱 편성: 판 전 / 판 중). 시험은 파일 이름으로
    # 고르므로 같은 사진은 한 대에 묶는다.
    cost: dict[str, float] = {}
    for r in rows:
        cost[r["file"]] = cost.get(r["file"], 0) + SECONDS.get(r["kind"], 7)
    files = list(cost)
    if shards <= 0:
        shards = -(-sum(cost.values()) // TARGET_SEC)
    n = int(max(1, min(shards, MAX_SHARDS, len(files))))
    bins = [[0.0, []] for _ in range(n)]
    # 오래 걸리는 장면부터, 지금 가장 덜 찬 대에 넣는다
    for i in sorted(range(len(files)), key=lambda i: -cost[files[i]]):
        b = min(bins, key=lambda b: b[0])
        b[0] += cost[files[i]]
        b[1].append(i)
    # 한 대 안에서는 원래 순서대로 돌린다
    return [{"id": k + 1, "cases": ",".join(files[i] for i in sorted(b[1]))} for k, b in enumerate(bins)]


def pct(vals) -> str:
    vals = list(vals)
    ok = sum(map(bool, vals))
    return f"{ok * 100 // len(vals)}% ({ok}/{len(vals)})" if vals else "-"


def avg(vals) -> float:
    vals = list(vals)
    return sum(vals) / len(vals) if vals else 0.0


def merge(rows: list[dict], folder: Path, baseline: dict, subset: str) -> tuple[str, bool]:
    key = lambda c: (c["file"], c["kind"])
    got: dict[tuple, dict] = {}
    twice = []
    times = []
    for f in sorted(folder.rglob("report.json")):
        cases = json.loads(f.read_text(encoding="utf-8"))["cases"]
        times.append(sum(c["ms"] for c in cases) / 60000)
        for c in cases:
            if key(c) in got:
                twice.append(c["file"])
            got[key(c)] = c
    missing = [r["file"] for r in rows if key(r) not in got]
    res = [got[key(r)] for r in rows if key(r) in got]
    out = ["# 인식 성적표", ""]
    if missing:
        out += [f"> **장면 {len(missing)}장이 안 돌았습니다. 이 성적표로 합치지 말 것.** 실패한 조각만 다시 돌립니다"
                f"(`gh run rerun <id> --failed`): {', '.join(missing)}", ""]
    if twice:
        out += [f"> 두 번 돈 장면: {', '.join(twice)}", ""]
    if subset.strip():
        out += [f"> 일부 장면만 돌림: {subset}. 전체 정답률과 비교하지 말 것.", ""]
    if not res:
        return "\n".join(out + ["결과가 없습니다."]), False

    checks = [v for r in res for v in r["checks"].values()]
    out += [f"- 장면 {len(res)}장, 검사 {len(checks)}개, 통과 {pct(checks)}",
            f"- 에뮬레이터 {len(times)}대, 읽은 시간 {' / '.join(f'{t:.1f}분' for t in times)}",
            f"- 한 장 분석 시간: 평균 {int(avg(r['ms'] for r in res))}ms, 최대 {max(r['ms'] for r in res)}ms", "",
            "## 검사별", "", "| 검사 | 전체 | 폰 | 폴드 |", "|---|---|---|---|"]
    for k in dict.fromkeys(k for r in res for k in r["checks"]):
        cell = lambda dev: pct(r["checks"][k] for r in res if k in r["checks"] and dev in (None, r["device"]))
        out.append(f"| {LABEL.get(k, k)} | {cell(None)} | {cell('phone')} | {cell('fold')} |")
    kinds = {k: [r for r in res if r["kind"] == k] for k in sorted({r["kind"] for r in res})}
    out += ["", "## 화면 종류별 (모든 검사 통과한 장면)", "", "| 종류 | 통과 |", "|---|---|"]
    out += [f"| {k} | {pct(all(r['checks'].values()) for r in v)} |" for k, v in kinds.items()]

    # 속도. 에뮬레이터 시간은 휴대폰과 수십 배 달라 참고만 한다. 기기와 상관없는 두 가지를 본다:
    # 장면당 OCR 횟수(휴대폰에서 시간의 대부분), 획득을 한 번 읽기로 확정한 비율(아니면 한 장을 더 기다린다).
    base = baseline.get("kinds", {})
    acq = kinds.get("acquire", [])
    one = [r["one_read"] for r in acq if r.get("one_read") is not None]
    out += ["", "## 속도", ""]
    if acq:
        b = base.get("acquire", {}).get("ocr")
        out += [f"- 획득 팝업 장면당 OCR: 평균 {avg(r['ocr'] for r in acq):.1f}번" + (f" (기준 {b:.1f})" if b else "")
                + f", 최대 {max(r['ocr'] for r in acq)}번",
                f"- 획득을 한 번 읽기로 확정: {pct(one)}"
                + (f" (기준 {baseline['one_read_pct']}%)" if "one_read_pct" in baseline else ""), ""]
    out += ["| 종류 | 장면 | OCR 평균 | 기준 | 에뮬레이터 ms |", "|---|---|---|---|---|"]
    for k, v in kinds.items():
        b = base.get(k, {}).get("ocr")
        out.append(f"| {k} | {len(v)} | {avg(r['ocr'] for r in v):.1f} | {'-' if b is None else f'{b:.1f}'}"
                   f" | {int(avg(r['ms'] for r in v))} |")
    # 기준을 새로 잡을 때 이 줄을 testdata/speed_baseline.json 으로 옮긴다
    out += ["", "SPEED_JSON " + json.dumps({
        "kinds": {k: {"ocr": int(avg(r["ocr"] for r in v) * 10) / 10, "n": len(v)} for k, v in kinds.items()},
        "one_read_pct": sum(one) * 100 // len(one) if one else 0}, separators=(",", ":")), ""]
    fails = [r for r in res if not all(r["checks"].values())]
    out += ["## 틀린 장면", ""] + ([f"- `{r['file']}` {r['detail']}" for r in fails] or ["없음"])
    return "\n".join(out), not missing and not twice


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("what", choices=["plan", "merge"])
    ap.add_argument("labels", type=Path)
    ap.add_argument("folder", type=Path, nargs="?")
    ap.add_argument("--cases", default="")
    ap.add_argument("--shards", type=int, default=0)
    ap.add_argument("--baseline", type=Path)
    a = ap.parse_args()
    rows = pick(a.labels, a.cases)
    if not rows:
        sys.exit(f"맞는 장면이 없습니다: {a.cases}")
    if a.what == "plan":
        print(json.dumps(plan(rows, a.shards), ensure_ascii=False))
        return
    base = json.loads(a.baseline.read_text(encoding="utf-8")) if a.baseline and a.baseline.exists() else {}
    text, ok = merge(rows, a.folder, base, a.cases)
    print(text)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
