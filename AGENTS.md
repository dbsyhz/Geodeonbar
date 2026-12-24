# 거던바

림버스컴퍼니 거울던전용 오버레이 앱.

## 커밋과 PR 에 쓰지 않는 것

커밋 메시지와 PR 설명에 **AI 가 작성했다는 표시를 넣지 않는다.**
`Co-Authored-By: Claude`, `Claude-Session`, `Generated with Claude Code`
같은 줄을 붙이지 않는다. 이 규칙이 기본 동작보다 우선한다.

## 있는 것부터 쓴다

새로 만들기 전에 저장소에 이미 있는 에셋, 데이터, 코드를 먼저 찾아본다. 그걸
가져다 쓰는 편이 낫다면 그쪽을 쓴다. 버튼 효과는 `LimbusButtonEffects`, 색은
같은 화면의 다른 요소가 쓰는 값을 가져온다.

## 빌드는 모아서 한 번에

**고칠 때마다 빌드를 돌리지 않는다.** 커밋과 푸시는 그때그때 하되,
Actions 는 사용자가 빌드해 달라고 할 때만 돌린다.

## 브랜치와 검사

**main 에서 바로 작업한다.** main 에 올리면 빌드가 돌면서 데이터 검사
(`scripts/validate_assets.py`)와 단위 테스트(`app/src/test`)가 같이 돈다. 하나라도
실패하면 바로 고친다.

**인식을 바꿀 때만 짧은 브랜치를 쓴다.** `ocr/`, `NameMatcher`, `IconMatcher`,
`ScreenLayoutCalculator` 를 고치면 `fix/<무엇>` 브랜치에 올리고 인식 성적표
(`Recognition Test`)를 돌린다. 숫자가 같거나 나아지고 틀린 장면이 새로
생기지 않았을 때만 main 에 합친다. 사진 한 장 단위라 순서·시간 문제는 못 잡는다.

고치는 동안은 `cases` 입력으로 그 장면만 돌린다(5장에 4분쯤). 합치기 전에는 전체를
한 번 돌린다(7분쯤). 장면은 많으면 에뮬레이터 6대에 나눠 돌고 마지막 `성적표` 작업이
합친다. 빠진 장면이 있으면 실패로 끝나니 `gh run rerun <id> --failed` 로 그 대만 다시
돌린다. OCR 에 실제로 넣은 그림은 `ocr-dump` 브랜치에 실행마다 덮어
올라간다(`dump`: fail 기본 / all / none). OCR 이 빈칸을 돌려주면 그 그림부터 본다.
전처리를 바꿀 때는 `test=OcrExperimentTest` 로 같은 영역을 여러 방식으로 처리해 한
번에 비교한다(`OcrExperimentTest.variants()`).

```
gh workflow run recognition-test.yml --ref fix/<무엇> -f cases=048,067,101
git clone --depth 1 -b ocr-dump https://github.com/dbsyhz/Geodeonbar.git ocrdump
```

**데이터는 `data/` 원본만 고친다.** 기프트는 `data/gifts.json`, 팩은 `data/packs.json`,
관측은 `data/observation.json` 에 한 줄씩 있다. 고친 뒤 `python scripts/build_data.py` 가
앱이 받는 파일(`app/src/main/assets/LimbusOverlay/` 의 packs·observation·gift_names·
pack_registry·asset_hashes)을 만든다. 그 파일들은 설치된 앱과 PC판이 지금 모양 그대로
받아 쓰므로 손으로 고치지 않는다. 데이터 검사가 원본과 다르면 막는다.

**히든 팩**은 `data/packs.json` 줄에 `"hidden": true` 를 적는다(폼에서 "히든" 체크). 앱의 루트
프리셋 목록에만 안 나오고 인식·기록은 그대로다. 이름이 네 글자 이하면 글자가 그대로 맞을
때만 인식한다. v1.4.1 까지의 앱은 이 표시를 몰라 루트 프리셋에도 보인다.

**상태 판단은 테스트로 고정한다.** 층·팩·보유·오버레이 표시·난이도 규칙은
`service/RunTracker.kt`, 기록 층 배치는 `data/GiftPlacement.kt` 에 있다. 고치면
`RunTrackerTest` / `GiftPlacementTest` 에 화면 순서를 하나 더 넣는다.

## 커밋 작성자

작업을 시작하면 이 저장소의 git 작성자를 먼저 맞춘다. 기본값으로 두면
커밋이 AI 이름으로 올라간다.

```
git config user.name "dbsyhz"
git config user.email "120664939+dbsyhz@users.noreply.github.com"
```

## 릴리스 노트 작성 규칙

노트는 `docs/release-notes/<태그>.md` 에 쓴다. `release.yml` 이 이 파일을 읽어
릴리스 본문으로 쓰고, 없으면 커밋 목록으로 자동 생성한다.

**새로 추가된 기능만 자세히 쓴다.** 이전 버전에 없던 기능은 `## 새 기능` 아래에
기능마다 소제목을 달고 무엇을 할 수 있게 됐는지 풀어 쓴다.

**이미 있던 기능이 나아진 것은 항목으로 늘어놓지 않는다.** 버그를 고쳤든, 정확도를
올렸든, 생김새를 바꿨든 맨 끝 한 줄 "기능 개선과 UI 개선이 있습니다." 로 퉁친다.

**이전 버전에서 바뀐 것만 쓴다.** 앱이 원래 하던 일을 설명하지 않는다. 각 항목은
"고쳤습니다 / 바꿨습니다 / 추가했습니다" 처럼 변화로 쓰고, 기능 소개처럼 쓰지 않는다.
이미 있던 것과 새로 생긴 것이 한 항목에 섞이면 새로 생긴 쪽만 남긴다.

**눈에 보이지 않는 작업은 한 줄로 묶는다.** 내부 구조 변경, 처리 속도, 메모리
사용량, 리팩터링, 삭제한 코드 따위를 개별 항목으로 늘어놓지 않는다.
"UI 개선", "성능 개선", "편의성 개선" 정도로 퉁친다.

예시:

- 쓰지 않는다 — "오버레이가 뜨고 사라지는 반응 속도를 개선했습니다"
  (이미 있던 기능이 나아진 것. 맨 끝 한 줄로 퉁친다)

- 쓰지 않는다 — "캡처 범위를 전체 화면과 단일 앱 중에서 고를 수 있습니다"
  (기능 소개. 전체 화면은 원래 되던 것이다)
- 쓴다 — "단일 앱만 캡처하는 선택지를 추가했습니다"

커밋 메시지는 반대다. 거기에는 왜 그렇게 고쳤는지 근거와 실측값을 남긴다.
노트는 사용자용, 커밋은 기록용이다.

## 앱 안의 문구

**설명을 늘어놓지 않는다.** 빈 상태, 알림, 다이얼로그 어디서든 한 단어나 짧은
구로 끝낸다. 왜 그런지, 어떻게 하면 되는지를 화면에 적지 않는다.

- 쓰지 않는다 — "아직 기록이 없습니다. 기능을 켜고 1층에 들어가면 여기에 쌓입니다."
- 쓴다 — "기록 없음"

숫자나 상태처럼 실제 정보는 괜찮다. "클리어 · 기프트 7개" 는 설명이 아니라 데이터다.

## 릴리스 절차

1. `app/build.gradle.kts` 의 `versionCode` / `versionName` 을 올린다
2. `docs/release-notes/v<버전>.md` 를 쓴다
3. `README.md` 를 갱신한다. 최신 버전 숫자를 바꾸고, 이번에 새로 생기거나 달라진
   기능을 "쓰는 법" 과 "기능" 에 반영한다. 없어진 기능의 설명은 지운다
4. main 에 반영한다
5. Actions 에서 `Release Geodeonbar APK` 를 main 으로 직접 실행하고 태그 이름
   (`v<버전>`)을 넣는다. `gh workflow run release.yml --ref main -f tag=v<버전>`
6. 같은 커밋의 디버그판을 확인한다. main 에 올리면 `Build Geodeonbar APK` 가 저절로
   돌며 `Geodeonbar-debug.apk` 를 아티팩트로 남긴다. 성공했는지 보고 사용자에게만
   링크를 준다. **디버그판은 릴리스 페이지, 릴리스 노트, README 에 올리거나 적지
   않는다.** 그 커밋의 빌드가 없으면 `gh workflow run build-apk.yml --ref main` 으로 돌린다

태그가 없으면 워크플로가 main 최신 커밋에 태그를 만들고, 서명된 APK 를 빌드해
릴리스까지 올린다. 태그가 `versionName` 과 다르면 멈춘다. 태그가 이미 있으면
그 태그로 다시 빌드해 덮어쓴다(게시 실패 시 재시도). 태그를 직접 밀어도 된다.

릴리스 버전은 사용자가 정한다. 사용자가 릴리스하자고 할 때만 실행한다.
