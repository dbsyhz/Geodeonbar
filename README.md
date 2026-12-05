# 거던바 (림버스 거울 던전 에고기프트 오버레이)

갤럭시 S26 울트라(고해상도 QHD+ · 펀치홀)를 포함해 다양한 화면 비율(16:9, 19.5:9, 20:9, 21:9, 태블릿, 폴더블)에서 UI 깨짐 없이 동작하도록 설계된 안드로이드 Kotlin 오버레이 프로젝트입니다.

## 핵심 기능
- **완전 자동 인식 (MediaProjection + ML Kit 한글 OCR)**:
  - `E.G.O 기프트 관측` 화면 우측 `선택한 E.G.O 기프트` 3칸을 읽어 시작 기프트를 미리 등록
  - 던전 맵 좌측 상단 `N층 탐사 중` + `테마팩 이름`을 읽어 층 이동 시 자동으로 아이콘 목록 갱신
  - `E.G.O 기프트를 획득했습니다.` 팝업을 감지해 전역 보유 목록에 추가하고 즉시 빨간색 표시
- **S26 울트라 및 전 기종 UI 오류 방지 (`ScreenLayoutCalculator.kt`)**:
  - `WindowMetrics` + `displayCutout()` 안전 영역을 반영해 가로 회전(좌/우) 시 카메라 펀치홀을 자동 회피
  - Unity 16:9 높이 기준 참조 폭(`height * 16 / 9`)으로 OCR 영역을 계산해 해상도·화면비가 달라도 동일하게 인식
  - 화면 높이의 7.2% 비율(`26dp ~ 48dp` 클램프)로 아이콘 크기를 자동 조절해 거슬리지 않게 유지
- **캡처 범위 선택 (Android 14 이상)**: 시작할 때 시스템 선택기에서 `전체 화면`과 `단일 앱`
  중 하나를 고를 수 있습니다. 단일 앱을 고르면 림버스 컴퍼니 창만 캡처하고, 다른 앱으로
  전환하면 오버레이가 자동으로 사라집니다. Android 13 이하는 전체 화면만 지원합니다.
- **클릭 투과 오버레이**: `FLAG_NOT_TOUCHABLE` 적용으로 오버레이 위를 터치해도 게임 조작을 방해하지 않음
- **패치 시 코드 수정 없이 데이터 추가**: 기기 내 `Android/data/com.limbus.giftoverlay/files/LimbusOverlay/` 폴더의 `packs.json`과 `icons/` 폴더에 파일만 추가한 뒤 앱에서 `JSON 다시 로드` 클릭

## 빌드 및 설치 방법 (Android Studio)
1. 저장소를 클론한 뒤 **Android Studio (Ladybug 이상 권장)**에서 저장소 루트 폴더 열기
2. Gradle 동기화 완료 후 상단 메뉴 `Build > Build Bundle(s) / APK(s) > Build APK(s)` 실행
3. 갤럭시 S26 울트라를 USB로 연결(개발자 옵션 > USB 디버깅 허용)하거나 생성된 `app-debug.apk`를 폰으로 옮겨 설치
4. 앱 실행 후 **1. 다른 앱 위에 표시 권한 허용** → **2. 오버레이 및 자동 인식 시작** → 림버스 컴퍼니 실행

## 나무위키 데이터·아이콘 추가 방법
- 참고 문서:
  - [Limbus Company/거울 던전/E.G.O 기프트/특정 테마팩 전용 기프트](https://namu.wiki/w/Limbus%20Company/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84/E.G.O%20%EA%B8%B0%ED%94%84%ED%8A%B8/%ED%8A%B9%EC%A0%95%20%ED%85%8C%EB%A7%88%ED%8C%A9%20%EC%A0%84%EC%9A%A9%20%EA%B8%B0%ED%94%84%ED%8A%B8)
  - [Limbus Company/거울 던전/거울 던전 7](https://namu.wiki/w/Limbus%20Company/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84%207)
- 나무위키에서 저장한 아이콘 이미지(PNG)를 `LimbusOverlay/icons/` 폴더에 넣고, `LimbusOverlay/packs.json`에 `pack_name`과 `gifts` 항목을 추가하면 앱 재빌드 없이 바로 적용됩니다.
- 아이콘 PNG 파일이 아직 없더라도 앱이 깨지지 않고 기프트 이름 앞 3글자 배지로 자동 대체 표시됩니다.
