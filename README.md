<p align="center">
  <img src="docs/banner.png" alt="ezchess: Stockfish on top of any chess app" width="100%">
</p>

<p align="center">
  <a href="https://github.com/Erennkrb/ezchess/releases/latest"><img src="https://img.shields.io/github/v/release/Erennkrb/ezchess?color=2C8C50&label=download" alt="download"></a>
  <img src="https://img.shields.io/badge/android-10%2B%20%C2%B7%20arm64-3DDC84?logo=android&logoColor=white" alt="Android 10+, arm64">
  <img src="https://img.shields.io/badge/engine-Stockfish-black" alt="Stockfish">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPLv3-blue" alt="GPLv3"></a>
</p>

<p align="center"><b>You play. ezchess watches the board. Stockfish whispers the answer as an arrow.</b></p>

---

## ♞ What is this?

I got tired of typing every move of a game into an engine just to see where it went wrong. Copy the PGN, open an analysis board, set up the position, click through... nah.

So ezchess does it for you. It's a tiny floating knight that sits on top of **any** chess app. It looks at your screen, finds the board, figures out the position, and draws arrows:

- 🟩 **Green arrow:** the best move for you
- 🟥 **Red arrow:** what your opponent will probably play next

No typing, no copy-paste, no internet. Stockfish runs right on your phone.

## 📸 Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/lichess.jpg" width="270"><br><sub>lichess, vs. Stockfish level 8</sub></td>
    <td align="center"><img src="docs/chesscom.jpg" width="270"><br><sub>chess.com, vs. a bot</sub></td>
    <td align="center"><img src="docs/app.jpg" width="270"><br><sub>the whole app. That's it.</sub></td>
  </tr>
</table>

The little pill at the top shows the evaluation, search depth and whose turn it is: `+0.28 d27 your move`.

## 🚀 Get it

> **F-Droid:** submitted and waiting for approval ([merge request](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/61280)). Until then, grab the APK from GitHub.

1. Grab the APK from the [latest release](https://github.com/Erennkrb/ezchess/releases/latest)
2. Install it (your phone will ask you to allow installs from your browser/file manager)
3. Open ezchess → **Start overlay** → allow "display over other apps" and screen sharing
4. Open your chess app. Arrows appear. ✨

**Controls:** tap the knight to pause · drag it anywhere · long-press to stop · tap the score pill if it got whose turn it is wrong.

**Tip:** start a new game once per app or piece style. When ezchess sees the starting position, it learns exactly what your pieces look like.

## 🧠 How it works

No magic, just a bunch of small tricks:

1. **Screen capture.** Android's normal screen-recording API (the one screen recorders use) gives ezchess a few frames per second.
2. **Find the board.** It looks for an 8×8 checkerboard anywhere on screen, even on textured wood, marble or metal themes, and then snaps exactly onto the grid lines.
3. **Read the pieces.** Every square gets cut out, the background removed, and the shape compared against a library of piece sets (learned from all of lichess's sets and chess.com's default one).
4. **Whose turn?** It reads the last-move highlights most apps draw, or compares with the previous position. It also keeps track of castling rights and en passant.
5. **Stockfish thinks.** The real Stockfish, compiled for ARM64 with its neural network, gets a few seconds, and the arrows show up.

The fun part: the arrows never confuse the board reader. ezchess knows exactly which pixels it drew, so it subtracts its own arrows from each screenshot instead of hiding them. That's why nothing flickers. 😌

## ⚖️ Fair play (please read)

ezchess is for **analysis, puzzles, studying and playing against bots**. Do **not** use it in games against real people. That's cheating, it ruins the game for the person on the other side, and every chess site will (rightfully) ban you.

It also mostly can't work there anyway: live games on chess.com block screen capture, so ezchess just sees a black screen.

## 🛠️ Building it yourself

You need the Android SDK + NDK (r27 works) and JDK 17+.

```bash
# 1. compile Stockfish for arm64 and fetch its neural network (~100 MB)
NDK=~/Android/Sdk/ndk/27.2.12479018 ./tools/build_stockfish.sh

# 2. build the app
./gradlew assembleDebug
```

The build script works on Linux, macOS and Windows (Git Bash), and needs `NDK` (or `ANDROID_NDK_HOME`) pointing at your NDK. The APK lands in `app/build/outputs/apk/debug/`.

Run the vision tests with `./gradlew testDebugUnitTest`. They read real screenshots from `app/src/test/resources/shots` and check that every position comes out right.

### Teaching it more boards

The built-in piece library (`app/src/main/assets/piece_library.txt`) is generated, not hand-made:

```bash
# render every lichess piece set + board theme (needs node with @resvg/resvg-js, see the script)
node tools/render_lichess_assets.mjs
# compose starting positions and 120 random test positions as phone-sized screenshots
python tools/compose_boards.py
# learn the library from the starting positions and measure accuracy on the test boards
./gradlew testDebugUnitTest --tests de.ezchess.LibraryTest
```

Right now it finds the board in **124 of 124** test screenshots. Most of the remaining misreads are on heavily textured boards with a piece set it hasn't seen on that board, and they go away once ezchess sees a starting position and learns the set.

## 🚧 Status

It's a hobby project. It works well for me, but it's young:

- ✅ chess.com and lichess, including textured lichess boards and almost all lichess piece sets
- ✅ tested on a Samsung Galaxy (Android 16)
- ⚠️ portrait mode only
- ⚠️ flat 2D boards only (no 3D boards, no photos of real boards)
- ⚠️ arm64 phones only

**Found a board it misreads?** Open an issue with a screenshot. That's honestly the most useful thing you can send. 🙏

## ❤️ Credits & license

- [Stockfish](https://stockfishchess.org), the engine (GPLv3). Huge thanks to everyone who works on it.
- [lichess.org](https://lichess.org) piece sets and boards, used to build the piece library. The app only ships small shape features measured from them, no piece images.

ezchess is licensed under the **GNU GPL v3**, the same as Stockfish. See [LICENSE](LICENSE).

## 📦 Releases of this fork

Bump `versionCode` and `versionName` in `app/build.gradle.kts`, then push tag `v<versionName>`. `.github/workflows/release.yml` builds Stockfish, runs the unit tests, signs with the `RELEASE_*` repository secrets and attaches the APK to a GitHub release, which Obtainium tracks.

The release keystore and its passwords are in `secrets/release.yaml`, encrypted with sops to the maintainer's machine (`.sops.yaml`). Decrypt with `run0 sops-easy -d secrets/release.yaml`. Never commit the decrypted keystore.
