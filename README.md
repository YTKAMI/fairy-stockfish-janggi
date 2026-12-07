# fairy-stockfish-janggi

Janggi (Korean chess) engine tooling built on
[Fairy-Stockfish](https://github.com/fairy-stockfish/Fairy-Stockfish): a board
that runs in your browser and talks to a local engine process, a self-play data
factory that runs entirely inside a browser, and an Android app that generates
NNUE training data on the phone itself.

Fairy-Stockfish ships strong Janggi play — including Janggi NNUE weights — but
almost all of the tooling around it is English-first and shaped around Western
chess. This project is the missing Korean-notation, no-toolchain side of that:
play and analyse a game offline, set up a position, and generate the training
data a Janggi network needs, without a GPU box or a build environment.

## Three parts

| | Runs on | What it does |
| --- | --- | --- |
| **Engine board** (`장기엔진판.html` + `janggi_server.py`) | Desktop browser, Windows EXE, or plain `python` | Full Janggi board with Korean notation, engine levels, position setup, move log, hash/thread settings |
| **Data factory** (`data_factory.html`) | Any modern browser, or `/data` in the board app | Engine-vs-engine self-play in WebAssembly + Web Workers, exported as binary training data |
| **Android app** (`app/`) | Android 8.0+ on ARM64 | The same self-play factory running on-device with a native ARM64 engine and Janggi NNUE built in, exporting `.npz` datasets |

## The board

`janggi_server.py` is a small local HTTP server written with the Python standard
library only. It starts a Fairy-Stockfish process, keeps it warm, and exposes it
to the page through a tiny JSON API (`/api/go`, `/api/stop`, `/api/poll`,
`/api/settings`, `/api/hello`). The page itself is one HTML file: the board,
move generation, Korean notation and the move log are all local, with no build
step and no external JavaScript.

What you get in the board:

- Full Janggi rules, including check, mate and the pass move (한수쉼).
- Both opening setups are selectable (초 상차림 / 한 상차림).
- Engine level and thinking time; hash and CPU threads sized to the machine.
- Undo, hint, play the engine's move now, flip the board, resign, new game.
- A position editor, so you can start from any placement you set up
  (기물 빼고 시작).
- Korean piece notation with a coordinate alternative, and a move log you can
  copy out.
- Evaluation bar, light and dark themes, and a one-column layout on a phone.

Run it:

```
python launcher.py
# or point it at a specific engine
python janggi_server.py --engine /path/to/fairy-stockfish
```

The server picks the fastest `fairy-stockfish*` executable it finds next to the
script (AVX-512 → AVX2 → generic), binds `127.0.0.1` on the first free port from
8765, and opens your browser. Needs Python 3 and a Fairy-Stockfish build that
supports Janggi; the official `fairy-stockfish_x86-64` assets from
[Fairy-Stockfish-NNUE releases](https://github.com/fairy-stockfish/Fairy-Stockfish-NNUE/releases)
include the Janggi weights. The `데이터 만들기` button in the corner opens the
data factory at `/data`; the server sets COOP/COEP headers there so the threaded
WebAssembly engine has `SharedArrayBuffer` available.

## The data factory (browser)

`data_factory.html` is a single self-contained file: it embeds a Stockfish
WebAssembly build and the Janggi NNUE weights, runs engines in Web Workers, and
plays engine-vs-engine games from randomised opening setups. You choose how many
workers, how many nodes per move, the target number of positions and how much
memory to use; it shows progress as games finish, and writes the collected
positions out as a file you can move to the machine that trains.

## The Android app

`app/` is a native Kotlin app (package `com.kami.jangginative`, app name
`장기 데이터 공장`, minSdk 26, `arm64-v8a` only). It exists because the expensive
part of building a Janggi network is not training — it is producing positions,
and a phone that is plugged in overnight can do that without a GPU or a PC.

- **Engine:** built from Fairy-Stockfish source with the Android NDK
  (`ARCH=armv8 COMP=ndk OS=Android largeboards=yes nnue=yes`) with the Janggi
  net compiled in as the default eval, then shipped inside the APK as
  `libfairy-stockfish.so` in `jniLibs/arm64-v8a` and executed from the app's
  native library directory.
- **Self-play:** each worker owns its own engine process and plays complete
  games from a randomly chosen 초/한 setup out of the four standard layouts.
  Legal moves come from `go perft 1`, check from `d`, and Janggi's draw rules are
  adjudicated (consecutive passes, 200 moves without a capture while not in
  check, move limit) with material deciding the result; immediate two-piece
  repetition is avoided, and mate ends the game.
- **Output:** when a worker has 2,000 positions buffered it writes one `.npz`
  (zip of NumPy `.npy` arrays) to
  `Android/data/com.kami.jangginative/files/JanggiNPZ/`:

  | Array | dtype | shape | Meaning |
  | --- | --- | --- | --- |
  | `boards` | int8 | (N, 90) | piece codes, side bit 3 set for Han |
  | `side` | int8 | (N,) | 0 = Cho to move, 1 = Han to move |
  | `move` | int16 | (N,) | `from * 90 + to` (pass is `from == to`) |
  | `score` | int16 | (N,) | engine score in centipawns, clamped to ±3000 |
  | `result` | int8 | (N,) | +1 / -1 from the side to move's point of view |

  Loading them is one line: `np.load("janggi_....npz")["boards"]`.
- **Long runs:** a foreground service with a wake lock keeps the run alive with
  the screen off, the notification shows progress, and there are pause/resume
  controls. Worker count is capped by CPU count and by the selected hash budget,
  and the app backs off when the device reports thermal pressure.

## Building

**Windows package** — run the *Build Windows EXE* workflow (Actions → Run
workflow). It downloads the current official `fairy-stockfish_x86-64` Janggi
build from upstream at build time (no engine binary is vendored into the
package), bundles it with PyInstaller, and uploads `JanggiEngine-Windows.zip`.
Unzip and run `JanggiEngine.exe`. `README_KO.txt` covers this package in Korean.

**Android APK** — run the *Build Janggi Android APK* workflow. It installs NDK
27, builds the ARM64 engine from Fairy-Stockfish source with the Janggi net
compiled in, and uploads `JanggiNative-Android-ARM64` (`app-debug.apk`). To build
locally you need JDK 17, the Android SDK (platform 35, build-tools 35.0.0) and
the NDK, plus the engine `.so` in `app/src/main/jniLibs/arm64-v8a/`.

**Board from source** — see the two commands above; nothing else to install.

## Status

A small, single-maintainer project, started in November 2026. What is next:
prebuilt releases for Windows, macOS and Linux; a reproducible script that
trains a small Janggi network from exported self-play data and publishes the
weights; splitting the board into a reusable module so other variant interfaces
can use it; and an English/coordinate notation mode for players outside Korea.
Issues and pull requests are welcome.

## Credits and license

This project is licensed under the **GNU GPL v3** (see `LICENSE`), because it
distributes a Fairy-Stockfish binary and a Stockfish WebAssembly build alongside
its own code.

- [Fairy-Stockfish](https://github.com/fairy-stockfish/Fairy-Stockfish) and
  [Fairy-Stockfish-NNUE](https://github.com/fairy-stockfish/Fairy-Stockfish-NNUE)
  — GPL-3.0. The Janggi net is `janggi-9991472750de.nnue`.
- [Stockfish](https://github.com/official-stockfish/Stockfish) — GPL-3.0, the
  program behind the WebAssembly build embedded in `data_factory.html`.

See `NOTICE` for which file carries which component and where its source lives.
