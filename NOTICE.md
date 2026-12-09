# 고지

## 비공식 팬 제작 앱

**거던바**는 Limbus Company 의 개발사인 **Project Moon 과 제휴·후원·검수 관계가 없는
비공식 팬 제작 보조 도구**입니다. Limbus Company 와 Project Moon 의 다른 작품에 관한
명칭·상표·이미지·텍스트·게임 데이터의 권리는 모두 Project Moon 에 있습니다.

이 앱은 무료이며, 어떤 형태로도 수익을 얻지 않습니다.

## 이 저장소에 든 두 종류의 자료

### 1. 이 프로젝트가 직접 만든 것

앱의 소스 코드, 화면 구성, 아이콘 대조와 화면 판정 알고리즘, 빌드 스크립트, 문서.

이 부분에 대해서만 `LICENSE` 가 적용됩니다.

### 2. Project Moon 의 저작물

`app/src/main/assets/LimbusOverlay/` 아래의 게임 데이터와 이미지가 여기에 해당합니다.

- `packs.json` — 테마팩과 E.G.O 기프트의 이름·구성
- `icons/` — E.G.O 기프트 아이콘
- `pack_icons/` — 테마팩 표지 이미지
- `observation.json` — 관측 E.G.O 기프트 목록과 이름·등급

`app/src/main/res/drawable-nodpi/sinner_01.webp` ~ `sinner_12.webp` 의 기본 인격
(LCB 수감자) 그림도 같습니다.

이 자료들은 게임에서 가져와 형식만 바꾼 것입니다. **저작권은 Project Moon 에 있으며
`LICENSE` 의 적용 범위에 들어가지 않습니다.** 이 프로젝트는 이 자료들에 대해 어떠한
권리도 주장하지 않고, 재배포나 재사용을 허가할 위치에 있지 않습니다.

앱은 실행 중에 이 저장소에서 위 이미지와 데이터를 내려받습니다. 그 배포의 범위도
위와 같습니다.

## 앱이 하는 일과 하지 않는 일

- 화면을 캡처해 **기기 안에서** 글자를 읽습니다. 글자 인식 모델은 앱에 함께 들어
  있어 네트워크를 쓰지 않습니다.
- 캡처한 화면, 읽은 글자, 플레이 기록 중 **어느 것도 외부로 보내지 않습니다.**
- 게임 파일을 고치거나, 게임에 끼어들거나, 게임과 통신하지 않습니다. 화면에 보이는
  것을 읽어 그 위에 표시만 합니다.

## 문제가 있다고 보시면

저작권자 또는 그 대리인께서 이 저장소의 자료에 문제가 있다고 판단하시면
[이슈](https://github.com/dbsyhz/Geodeonbar/issues)로 알려 주십시오. 확인하는 대로
해당 자료를 내리겠습니다.

이 고지는 법률 자문이 아니며 저작권에 관한 법적 판단을 대신하지 않습니다.

---

# Notice (English)

**Geodeonbar** is an unofficial, fan-made helper app for *Limbus Company*. It is not
affiliated with, endorsed by, or reviewed by **Project Moon**. All rights to
*Limbus Company* — its names, trademarks, images, text, and game data — belong to
Project Moon. The app is free and is not monetized in any way.

This repository holds two kinds of material. The source code, UI, algorithms, build
scripts, and documentation were written by this project, and only those are covered by
`LICENSE`. The game data and images under `app/src/main/assets/LimbusOverlay/`
(`packs.json`, `icons/`, `pack_icons/`) were taken from the game and converted in
format only. Copyright in them belongs to Project Moon, they are **not** covered by
`LICENSE`, and this project claims no rights in them and cannot license their reuse.
The app downloads these files from this repository at runtime; that distribution has
the same status.

The app reads the screen on the device itself, using a text-recognition model bundled
into the app. Nothing it captures, reads, or records is sent anywhere. It does not
modify, hook into, or communicate with the game.

If you are a rights holder or their representative and believe material in this
repository should not be here, please open an
[issue](https://github.com/dbsyhz/Geodeonbar/issues) and it will be removed.

This notice is not legal advice.
