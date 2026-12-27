# Chessboard Bridge

A small unofficial Android app that connects a Chessnut Move board to chess.com.
It opens chess.com in the app, reads the position from the page, moves the pieces, and plays your board moves on the page.

It has no chess engine and suggests no moves. It sends only the moves that you make on the board.
It does this in bot games, puzzles, lessons and analysis. In a game against a person it only follows the position, and you play your move on the screen, unless you switch on "Play against people from the board".

This project is not affiliated with Chess.com or Chessnut. chess.com has not approved this app. You use it at your own risk.

## Use

1. Switch the board on and wait for the solid green light (about 30 s). Close other apps that use the board.
2. Open the app and log in to chess.com with your password. Google does not allow its login inside apps.
3. Press Connect. Start a bot game on chess.com.

The line at the top shows what happens now, the connection and the battery of the board:

| Look of the text | Meaning |
|---|---|
| Green | Your move |
| Blue | The board moves pieces. The Stop button is beside it |
| Dark label | The app reads or sends your move |
| No colour | Nothing to do: the opponent thinks, no game, or no connection |
| The whole line is red | You must do something. The text says which piece and which square |

Touch the line to open "Board and settings". It shows the real pieces with their batteries and has these settings:

- Language: English or Spanish. "Automatic" uses the language of the device. chess.com follows.
- "Play against people from the board": off at first. Your moves on the board then also go to games against people. They cannot be undone, and chess.com could restrict your account, because it has not approved this app. In a game of other people the app never sends a move.
- "Keep my pieces on my side": the motors turn all pieces around when you play Black. Without it, the app follows the pieces as they stand. "Turn the board" turns them once.
- Two waiting times. The first values are those of the Chessnut Next app: 0.8 s before a move is sent, and 2 s more before a wrong move is taken back.

Captured pieces belong in the strips beside the a-file and the h-file, with some space between them. The motors fetch them from there for a new game.

Moves that need care:

- Castling: move the king first, then the rook. The castling of Chess960 is not recognised.
- Promotion: a pawn that stands on the last rank for 1.5 s becomes a queen. For another piece, put that piece on the square instead of the pawn.
- If you touch a piece that the motors have just put down, before the app has seen it there, the motors put it back. Then play the move again.

The device needs a recent "Android System WebView" (version 125 or later). With an older one, some small windows of chess.com are outside the screen, for example the one to resign. The app says so.
On Android 11 and older, Location must be on, because Android then needs it to find Bluetooth devices. The app does not use the location.

## How chess.com can recognise the app

The app does not hide itself. chess.com can see:

- the package name `app.chessboardbridge`, which Android sends in the `X-Requested-With` header of the page requests
- the mark `wv` in the user agent, as in every app that shows a web page
- the page objects `chessboardBridge` (messages to the app) and `chessboardBridgeInfo` (name, version and address of this repository)

It reads the position with `getFEN()` of the board on the page and plays with `move({from, to, promotion, animate: false, userGenerated: true})`. If the page does not take the move, it tries once more with a touch on the two squares.

## Development

Everything runs in Docker. Connect the phone by USB and allow USB debugging.

    ./dev test      all tests, without a phone
    ./dev devices   is the phone visible?
    ./dev install   build, install and start
    ./dev log       live log
    ./dev pull      copy the log file of the phone to logs/device.log
    ./dev games 4000  whole random games with faults; run it after a change of the game rules
    ./dev emulator  open a virtual phone on the desktop, then use ./dev install
    ./dev demo      a simulated board for the virtual phone; "./dev demo off" ends it

The virtual phone cannot reach the real board. With `./dev demo` the debug version has a simulated one.
`./dev demo e2e4` plays a move on it, `edge` puts a captured piece on the edge, `good` repairs that, and `drop` cuts the connection.

## Structure

| File | Task |
|---|---|
| `core/.../GameCore.kt` | Keeps board and page equal. Its header lists the safety rules |
| `core/.../BoardDriver.kt` | Connects, reconnects, queues the commands |
| `core/.../MoveProtocol.kt` | Bytes of the board |
| `core/.../Places.kt` | Finds pieces that stop the motors |
| `core/.../Chess.kt` | Legal moves |
| `core/.../Text.kt` | Texts of the core in both languages. The other texts are in `res/values` and `res/values-es` |
| `app/src/main/assets/adapter.js` | The only file that knows the chess.com page |
| `app/.../AndroidRadio.kt` | Android Bluetooth |
| `app/.../MainActivity.kt` | The screen: the line and chess.com |
| `app/.../BoardPage.kt`, `BoardView.kt` | "Board and settings" and its drawing |

`core` does not use Android. Its tests play whole games against a simulated board that fails at random.

## When something fails

- **Red line "chess.com has changed":** the text names the missing function. The log line `offers:` lists what the page has now. Repair `adapter.js`, then run `./dev test` and `./dev install`.
- **A piece does not move:** the app tries three times, then lights the squares. In the log, `nothing moved` means that the board refused the command, and `stopped part way` means a blocked piece.
- **"Stands on the edge" or "is too close":** the board refuses all motions while a captured piece stands in a bad place. Move the piece to the place that the text names. The app then tries again by itself.
- **Any other case:** use Menu, "Send a problem report".
