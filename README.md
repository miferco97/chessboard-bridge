<p align="center"><img src="docs/images/icon.svg" width="112" height="112" alt=""></p>
<h1 align="center">Chessboard Bridge</h1>
<p align="center">
  Move a real piece on your chessboard, and the app plays the same move on the chess.com page.<br>
  <sub>Unofficial Android app. Works with the Chessnut Move board. Version 0.1.1, English and Spanish.</sub>
</p>

> [!IMPORTANT]
> This is an independent personal project of [miferco97](https://github.com/miferco97). It has no connection to Chess.com or to the maker of the board. chess.com has not approved this app. You use it at your own risk: see [Responsibility](#responsibility).

<p align="center"><img src="docs/images/how-it-works.svg" width="880" alt="You move a piece by hand on your board. The app recognises the move over Bluetooth and plays it on the normal chess.com page. chess.com answers, and motors move the pieces of the opponent on your board."></p>

## Why this app

It is made for older people who bought the board to play on a real chessboard on their own, with chess.com, and who do not know much about technology. In the author's experience, the apps that exist today are too complex for them and not robust enough, and do not say clearly what to do when something fails. This app makes it as simple as possible: one line on the screen says what happens now, and after a problem a window in large letters says what to do.

## What the app does

The board is a Bluetooth chessboard whose pieces move by motors. The app opens the normal chess.com website and keeps the board and the page equal:

- You move a piece by hand on the board. The app plays the same move on the page.
- The opponent moves on the page. Motors make the same move on the board.

This works in bot games, puzzles, lessons and analysis. In a game against a person, the app at first only follows the position, and you play your move on the screen. The setting "Play against people from the board" sends your board moves to these games too. It is off until the user switches it on.

## What it does not do

- **No chess engine, no hints, no move suggestions.** The app knows the rules of chess only to see whether your move is legal.
- **No automatic play.** Each move that it sends was made by hand on the board. A piece that the motors moved does not count as a move.
- **No hidden identity.** chess.com can see which app this is.
- **No server of its own, no account, no analytics.**

## What it does on the chess.com page

One script, [`adapter.js`](app/src/main/assets/adapter.js), works on pages of `https://www.chess.com`. It uses the board that the page already shows.

- **It reads** the position with `getFEN()`, the colour of the user, the direction of the board, the end of the game, the type of the page, and whether a puzzle is solved.
- **It plays** the move of the user with `move({from, to, promotion, animate: false, userGenerated: true})`. If the page does not take the move, it tries once more with a touch on the two squares.
- **It presses** one button: the next puzzle, 2 s after the user solved one. This is a setting, off at first.
- **It never** sends requests of its own to chess.com, and never reads the login, the chat or the data of other players.

chess.com can recognise the app by:

- the package name `app.chessboardbridge`, which the Android WebView sends in the `X-Requested-With` header of the page requests
- the mark `wv` in the user agent, as in every app that shows a web page
- the page objects `chessboardBridge` (messages to the app) and `chessboardBridgeInfo` (name, version and address of this repository)

The details, the protections for games against people, and the state of the Connected Board requirements are in [docs/chess-com.md](docs/chess-com.md).

## Privacy

- The app's own code sends nothing over the internet. Only the chess.com page does, as in a browser.
- You log in on the chess.com page. The app does not read your user name or your password.
- The settings, the login of the page and a technical log stay on your device.
- The log leaves the device only when you share a problem report yourself.

More in [docs/privacy.md](docs/privacy.md).

## Use

You need the board and a phone or tablet with Android 8 or later. Download the APK from [Releases](https://github.com/miferco97/chessboard-bridge/releases) and open it on the device, or [build the app](docs/development.md) yourself.

1. Switch the board on and wait for the solid green light (about 30 s). Close other apps that use the board.
2. Open the app and log in to chess.com with your password. Google does not allow its login inside apps.
3. Press Connect. Start a bot game on chess.com.

The line at the top shows what happens now. Touch it to open "Board and settings":

<p align="center"><img src="docs/images/board-and-settings.png" width="880" alt="The page Board and settings: a drawing of the real pieces with a battery ring around each one, and the settings beside it. Play against people from the board is off."></p>
<p align="center"><sub>"Board and settings" on a tablet, with a simulated board.</sub></p>

The settings, castling, promotion and help with problems are in [docs/use.md](docs/use.md).

## Responsibility

You use this app at your own risk. It comes without any warranty. As far as the law allows, the author is not liable for damage or loss that comes from its use or misuse. This includes:

- **Your chess.com account:** a warning, a restriction, a closed account, a lost game or lost rating points.
- **Your devices:** the board, its pieces and motors, and your phone or tablet.

You are responsible for following the rules of chess.com, above all in games against people. Do not use this app, or a changed version of it, to cheat.

## Development

The app is written in Kotlin and has two parts. `core` holds the board protocol and the game rules, without Android. `app` holds the screen, the Bluetooth link and the script for the page. The tests play whole random games against a simulated board that fails at random.

Commands, structure and repairs are in [docs/development.md](docs/development.md).

## Contact

For questions, problems and requests from chess.com, open an [issue](https://github.com/miferco97/chessboard-bridge/issues).

## Licence

[MIT](LICENSE). Copyright (c) 2026 miferco97.
