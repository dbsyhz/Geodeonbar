# 거던바 인식 테스트 자료

`Recognition Test` 워크플로가 이 브랜치를 `app/src/androidTest/assets/testdata/` 에 받아서 쓴다.

- `images/` : 게임 스크린샷. 파일 이름은 `번호_종류_기기.jpg`
- `labels.json` : 장면마다의 정답

## labels.json 항목

| 키 | 뜻 |
|---|---|
| `screen` | 맞는 화면 종류 목록 (ScreenAnalyzer.ScreenKind 이름) |
| `screen_not` | 나오면 안 되는 화면 종류 |
| `floor`, `pack` | 지도·노드 화면에서 읽어야 할 층과 팩 이름 |
| `packs` | 팩 선택 화면에 보이는 팩 이름 전부 |
| `acquire` | 획득 팝업의 기프트 이름. 빈 문자열이면 아무것도 잡으면 안 되는 장면. 팩 전용이 아닌 기프트도 "안 잡아야 정답" 으로 친다 |
| `owned_include` | 보유 목록에서 반드시 찾아야 할 기프트 (위에 이름이 크게 뜬 것) |
| `ctx_floor`, `ctx_pack` | 그 장면에서 앱이 알고 있었을 층과 팩. 분석기에 상태로 넣어 준다 |
| `in_dungeon` | 던전 안 장면인지. 기본 true. 관측·덱 편성·별의 가호처럼 판 시작 전 장면은 false |

## 자료 추가

스크린샷을 `images/` 에 넣고 `labels.json` 의 `cases` 에 항목을 더한 뒤 이 브랜치에 커밋한다.
