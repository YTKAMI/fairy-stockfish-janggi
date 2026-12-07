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
| **Data factory** (`data_factory.html`) | Any modern browser, or `/data` in the board app | Engine-vs-engine self-play in WebAssembly + Web Workers, exported as training data |
| **Android app** (`app/`, release v1.5) | Android 10+ on ARM64 | The same self-play factory on-device: native ARM64 engine with the Janggi net built in, writing `.npz` datasets |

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

`app/` is the app released as **[v1.5](../../releases/tag/v1.5)**. It is plain
Java with no Gradle: `app/build.sh` runs aapt2 → javac → d8 → zipalign →
apksigner, so the whole build is a shell script and the Android SDK
(platform 35, build-tools 35.0.0). Package `com.minjoon.janggifactory`,
versionCode 6, minSdk 29, arm64-v8a only.

It exists because the expensive part of building a Janggi network is not
training — it is producing positions, and a phone that is plugged in overnight
can do that without a GPU or a PC.

**Engine.** Fairy-Stockfish at commit `4e3d014` with
`app/native/fairy-stockfish_v1.5.patch` applied: the Janggi net compiled in as
the default eval (`EvalFileDefaultName = janggi-9991472750de.nnue`), a NEON
implementation of the NNUE affine layer with an `sdot` variant behind
`USE_NEON_DOTPROD` (bit-identical results), and a change to the NNUE parameter
allocation that takes one engine process from about 430 MB to about 155 MB
without changing results. Two builds ship — `libfsk.so` and `libfskdot.so` —
and the app reads `/proc/cpuinfo` for `asimddp`, using the dot-product build only
when every core supports it.

**Generator.** `app/native/gen.cpp` with `rules.h` is a separate native binary
(`libgen.so`): it plays full games from randomised 초/한 setups, adjudicates
Janggi's draw rules, keeps an opening cache (`opening_cache.bin`), and writes
`.npz` files. `FactoryService` runs it as a foreground service with a wake lock,
streams its line protocol (`R` ready, `G` game, `F` file written, `E` error,
`N` speed sample, `U` net in use, `C`/`H` cache, `D` done), and publishes the
finished files to `Download/장기데이터/` through MediaStore.

**Screen.** v1.5 uses a 나전칠기 (mother-of-pearl) board design: progress is drawn
as shell stones on the 90 intersections, with win bars and a session log.
`DarkActivity` dims the screen while keeping the CPU running, which avoids the
panel-driven throttling that slows a long run.

**Data format** — one `.npz` (a zip of NumPy arrays):

| Array | dtype | shape | Meaning |
| --- | --- | --- | --- |
| `boards` | int8 | (N, 90) | piece codes, side bit 3 set for Han |
| `side` | int8 | (N,) | 0 = Cho to move, 1 = Han to move |
| `move` | int16 | (N,) | `from * 90 + to` (pass is `from == to`) |
| `score` | int16 | (N,) | engine score in centipawns, clamped to ±3000 |
| `result` | int8 | (N,) | +1 / -1 from the side to move's point of view |

Loading them is one line: `np.load("janggi_....npz")["boards"]`.

**Building it.** The engine and generator need the NDK (the exact commands are
in `app/BUILD-NOTES-KO.txt`); the APK itself needs only the SDK:

```
cd app
ANDROID_HOME=/path/to/sdk bash build.sh
```

That produces `app/build/janggi_factory-unsigned.apk`. Signing a build that can
replace the released one needs the same key, which is deliberately **not** in
this repository — pass your own with
`JANGGI_KEYSTORE=/path/to/key.jks JANGGI_KEYSTORE_PASSWORD=… bash build.sh`.

Version history (v1.1 opening cache and PGO engine · v1.2 dotprod engine with
auto-selection · v1.3 node/s diagnostics · v1.4 dark mode and embedded net,
APK 68 MB → 13 MB · v1.5 new mother-of-pearl screen and icon) is kept in
`app/BUILD-NOTES-KO.txt`.

## Releases

- **v1.5** — `janggi-data-factory-v1.5.apk` (Android, arm64, minSdk 29). Signed
  with a self-signed key: allow installation from unknown sources.

## Building

**Windows package** — run the *Build Windows EXE* workflow (Actions → Run
workflow). It downloads the current official `fairy-stockfish_x86-64` Janggi
build from upstream at build time (no engine binary is vendored into the
package), bundles it with PyInstaller, and uploads `JanggiEngine-Windows.zip`.
Unzip and run `JanggiEngine.exe`. `README_KO.txt` covers this package in Korean.

**Board from source** — see the two commands above; nothing else to install.

## Status

A small, single-maintainer project, started in November 2026. What is next:
desktop packages for Windows, macOS and Linux as downloads; a reproducible
script that trains a small Janggi network from exported self-play data and
publishes the weights; splitting the board into a reusable module so other
variant interfaces can use it; and an English/coordinate notation mode for
players outside Korea. Issues and pull requests are welcome.

## Credits and license

This project is licensed under the **GNU GPL v3** (see `LICENSE`), because it
distributes a Fairy-Stockfish binary, a patched Fairy-Stockfish build and a
Stockfish WebAssembly build alongside its own code.

- [Fairy-Stockfish](https://github.com/fairy-stockfish/Fairy-Stockfish) and
  [Fairy-Stockfish-NNUE](https://github.com/fairy-stockfish/Fairy-Stockfish-NNUE)
  — GPL-3.0. The Janggi net is `janggi-9991472750de.nnue`.
- [Stockfish](https://github.com/official-stockfish/Stockfish) — GPL-3.0, the
  program behind the WebAssembly build embedded in `data_factory.html`.

See `NOTICE` for which file carries which component and where its source lives.
