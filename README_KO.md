# fairy-stockfish-janggi

장기(한국 체스) 엔진 도구 모음입니다. 엔진은
[Fairy-Stockfish](https://github.com/fairy-stockfish/Fairy-Stockfish)를 씁니다.
브라우저에서 열리는 **장기판**, 브라우저 안에서만 도는 **자기대국 데이터 공장**,
그리고 휴대폰에서 NNUE 학습 데이터를 뽑는 **안드로이드 앱** 세 가지입니다.

Fairy-Stockfish는 장기를 강하게 두고 장기 NNUE 가중치까지 배포하지만, 그 주변
도구는 거의 영어권이고 서양 체스에 맞춰져 있습니다. 이 프로젝트는 그 반대편,
곧 **한글 기물 표기**로 오프라인에서 대국·분석하고, 도구 설치 없이 장기 NNUE
학습 데이터를 만드는 쪽을 채웁니다.

## 세 가지

| | 실행 환경 | 하는 일 |
| --- | --- | --- |
| **엔진 장기판** (`장기엔진판.html` + `janggi_server.py`) | 데스크톱 브라우저, 윈도우 EXE, 또는 `python` | 한글 표기 장기판, 난이도·사고시간, 기물 배치 편집, 기보, 해시/스레드 설정 |
| **데이터 공장** (`data_factory.html`) | 최신 브라우저 (또는 앱에서 `/data`) | WebAssembly + Web Worker로 엔진끼리 대국, 학습용 데이터로 저장 |
| **안드로이드 앱** (`app/`, 릴리스 v1.5) | 안드로이드 10 이상 ARM64 | 같은 자기대국 공장을 휴대폰에서. ARM64 네이티브 엔진 + 장기 신경망 내장, `.npz` 저장 |

## 장기판

`janggi_server.py`는 **파이썬 표준 라이브러리만** 쓰는 로컬 HTTP 서버입니다.
Fairy-Stockfish 프로세스를 띄워 두고 작은 JSON API(`/api/go`, `/api/stop`,
`/api/poll`, `/api/settings`, `/api/hello`)로 화면에 연결합니다. 화면은 HTML
파일 하나이고, 판·수 생성·한글 표기·기보가 모두 로컬에 있어 빌드도, 외부
자바스크립트도 필요 없습니다.

- 장기 규칙 전체(장군, 외통, 한수쉼)를 다룹니다.
- 초 상차림 / 한 상차림을 골라 시작할 수 있습니다.
- 엔진 난이도와 최강 사고 시간, 이 PC에 맞춘 해시·CPU 스레드 설정.
- 무르기, 힌트, 지금 두기, 판 뒤집기, 기권, 새 대국.
- 기물 배치 편집으로 원하는 국면에서 시작(기물 빼고 시작).
- 한글 기물 표기와 좌표 표기, 복사할 수 있는 기보.
- 평가 막대, 밝은/어두운 테마, 좁은 화면에서 한 줄 배치.

실행:

```
python launcher.py
# 특정 엔진을 지정하려면
python janggi_server.py --engine /path/to/fairy-stockfish
```

스크립트 옆에서 가장 빠른 `fairy-stockfish*` 실행 파일을 찾아(AVX-512 → AVX2 →
범용) `127.0.0.1`의 8765번부터 빈 포트에 붙고 브라우저를 엽니다. 파이썬 3과
장기를 지원하는 Fairy-Stockfish 빌드가 필요하며, 공식
`fairy-stockfish_x86-64` 자산([Fairy-Stockfish-NNUE 릴리스](https://github.com/fairy-stockfish/Fairy-Stockfish-NNUE/releases))에
장기 가중치가 들어 있습니다. 화면 구석의 `데이터 만들기` 버튼이 데이터 공장
(`/data`)을 엽니다. 이 경로에는 COOP/COEP 헤더를 붙여 스레드 WebAssembly가
`SharedArrayBuffer`를 쓸 수 있게 합니다.

## 데이터 공장 (브라우저)

`data_factory.html`은 파일 하나로 완결됩니다. Stockfish WebAssembly 빌드와 장기
NNUE 가중치를 안에 품고, Web Worker에서 엔진을 돌려 무작위 상차림으로
엔진끼리 대국시킵니다. 동시 작업 수, 수마다 읽는 양(노드), 목표 국면 수, 메모리
사용량을 고르면 진행 상황을 보여 주고, 모은 국면을 학습용 파일로 내려받게
합니다.

## 안드로이드 앱

`app/`은 **[v1.5](../../releases/tag/v1.5)**로 배포한 앱입니다. Gradle 없이
평범한 Java로 되어 있고, `app/build.sh`가 aapt2 → javac → d8 → zipalign →
apksigner를 한 번에 돌립니다. 빌드에 필요한 것은 Android SDK(platform 35,
build-tools 35.0.0)뿐입니다. 패키지 `com.minjoon.janggifactory`, versionCode 6,
minSdk 29, arm64-v8a 전용.

장기 신경망을 만드는 데 비싼 쪽은 학습이 아니라 **국면 생산**이고, 밤새 충전해 둔
휴대폰이면 GPU도 PC도 없이 그 일을 할 수 있기 때문에 만들었습니다.

**엔진.** Fairy-Stockfish 커밋 `4e3d014`에
`app/native/fairy-stockfish_v1.5.patch`를 적용했습니다. 장기 신경망을 기본
평가 함수로 내장하고(`EvalFileDefaultName = janggi-9991472750de.nnue`), NNUE
아핀 층을 NEON으로 구현했으며(`USE_NEON_DOTPROD`이면 `sdot` 명령, 결과는 비트
단위로 동일), NNUE 파라미터 할당을 바꿔 엔진 프로세스 하나를 약 430MB에서
약 155MB로 줄였습니다(결과 동일). `libfsk.so`와 `libfskdot.so` 두 가지를 넣고,
앱이 `/proc/cpuinfo`의 `asimddp`를 보고 모든 코어가 지원할 때만 점곱 빌드를
씁니다.

**생성기.** `app/native/gen.cpp`와 `rules.h`는 별도의 네이티브 실행 파일
(`libgen.so`)입니다. 무작위 초/한 상차림에서 한 판을 끝까지 두고, 장기의
무승부 규칙을 적용하고, 초반 캐시(`opening_cache.bin`)를 활용해 `.npz`를
씁니다. `FactoryService`가 포그라운드 서비스 + wake lock으로 이를 돌리며,
한 줄씩 오는 상태(`R` 준비, `G` 한 판, `F` 파일 저장, `E` 오류, `N` 속도,
`U` 신경망 사용, `C`/`H` 캐시, `D` 종료)를 읽어 화면에 보여 주고, 완성된 파일은
MediaStore를 통해 `Download/장기데이터/`로 옮깁니다.

**화면.** v1.5는 나전칠기 장기판 디자인입니다. 진행률이 90개 교차점의 자개 알로
그려지고, 승패 막대와 기록이 함께 나옵니다. `DarkActivity`는 화면을 켠 채
까맣게 만들어, 밝은 화면 때문에 생기는 발열 제한을 피합니다.

**데이터 형식** — `.npz` 하나(NumPy 배열을 담은 zip):

| 배열 | dtype | shape | 의미 |
| --- | --- | --- | --- |
| `boards` | int8 | (N, 90) | 기물 코드, 한 쪽은 3번 비트 |
| `side` | int8 | (N,) | 0 = 초 차례, 1 = 한 차례 |
| `move` | int16 | (N,) | `from * 90 + to` (한수쉼은 `from == to`) |
| `score` | int16 | (N,) | 엔진 점수(센티폰), ±3000으로 자름 |
| `result` | int8 | (N,) | 둘 차례 관점의 +1 / -1 |

읽는 법: `np.load("janggi_....npz")["boards"]`

**빌드.** 엔진과 생성기는 NDK가 필요하고(정확한 명령은
`app/BUILD-NOTES-KO.txt`), APK 자체는 SDK만 있으면 됩니다.

```
cd app
ANDROID_HOME=/path/to/sdk bash build.sh
```

결과는 `app/build/janggi_factory-unsigned.apk`입니다. 배포된 앱을 덮어 설치할 수
있게 서명하려면 같은 키가 필요한데, 그 키는 저장소에 **넣지 않았습니다**. 직접
만든 키를 `JANGGI_KEYSTORE=/path/to/key.jks JANGGI_KEYSTORE_PASSWORD=… bash build.sh`
처럼 넘기면 됩니다.

버전 기록은 `app/BUILD-NOTES-KO.txt`에 있습니다(v1.1 초반 캐시·PGO 엔진, v1.2
dotprod 엔진 자동 선택, v1.3 노드/초 진단, v1.4 검은 화면 모드·신경망 내장(APK
68MB → 13MB), v1.5 나전칠기 화면·아이콘).

## 릴리스

- **v1.5** — `janggi-data-factory-v1.5.apk` (안드로이드, arm64, minSdk 29).
  자체 서명 키로 서명했으므로 설치할 때 "출처를 알 수 없는 앱" 허용이 필요합니다.

## 빌드

**윈도우 패키지** — Actions에서 *Build Windows EXE*를 실행합니다. 빌드 시점에
Fairy-Stockfish 공식 `fairy-stockfish_x86-64` 장기 빌드를 내려받아(저장소에
엔진을 넣어 두지 않음) PyInstaller로 묶고 `JanggiEngine-Windows.zip`을
올립니다. 압축을 풀고 `JanggiEngine.exe`를 실행하면 됩니다. 이 패키지 설명은
`README_KO.txt`에 따로 정리해 두었습니다.

**장기판** — 위 두 줄이면 됩니다. 따로 설치할 것이 없습니다.

## 상태

2026년 11월에 시작한 1인 프로젝트입니다. 앞으로 할 일은 윈도우·macOS·리눅스
데스크톱 패키지를 내려받을 수 있게 만드는 것, 내보낸 자기대국 데이터로 작은 장기
신경망을 학습해 가중치를 공개하는 재현 스크립트, 장기판을 재사용 가능한 모듈로
분리하는 것, 한국 밖 사용자를 위한 영문/좌표 표기 모드입니다. 이슈와 풀
리퀘스트는 환영합니다.

## 출처와 라이선스

이 프로젝트는 **GNU GPL v3**입니다(`LICENSE`). 자체 코드와 함께 Fairy-Stockfish
바이너리, 수정한 Fairy-Stockfish 빌드, Stockfish WebAssembly 빌드를 배포하기
때문입니다.

- [Fairy-Stockfish](https://github.com/fairy-stockfish/Fairy-Stockfish),
  [Fairy-Stockfish-NNUE](https://github.com/fairy-stockfish/Fairy-Stockfish-NNUE)
  — GPL-3.0. 장기 신경망은 `janggi-9991472750de.nnue`.
- [Stockfish](https://github.com/official-stockfish/Stockfish) — GPL-3.0,
  `data_factory.html`에 들어 있는 WebAssembly 빌드의 원본 프로그램입니다.

어떤 파일이 어떤 구성 요소를 담고 있고 그 소스가 어디에 있는지는 `NOTICE`에
정리해 두었습니다.
