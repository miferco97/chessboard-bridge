# Move Bridge

A small Android app that connects a Chessnut Move board to chess.com.
It opens chess.com in the app, reads the position from the page, moves the pieces, and plays your board moves on the page.

It has no chess engine. It sends moves only in bot games, puzzles, lessons and analysis.
In a game against a person it follows the position, and you play your move on the screen.

This project is not affiliated with Chess.com or Chessnut. chess.com has not approved this app. You use it at your own risk.

## Use

1. Switch the board on and wait for the solid green light (about 30 s). Close other apps that use the board.
2. Open the app and log in to chess.com with your password. Google does not allow its login inside apps.
3. Press Connect. Start a bot game from the menu.

| Colour of the status line | Meaning |
|---|---|
| Green | Board and page are equal |
| Blue | A move is in progress |
| Red | You must do something. The text says which piece and which square |
| Grey | No game, or no connection |

"Board settings" in the menu has two waiting times, the batteries and the firmware version. The first values are those of the Chessnut Next app: 0.8 s before a move is sent, and 2 s more before a wrong move is taken back.

Captured pieces belong in the strips beside the a-file and the h-file, with some space between them. The motors fetch them from there for a new game.

The app detects which way round the pieces stand and follows them. "Turn the board" in the menu turns the pieces around.
With "Match the chess.com orientation" (Menu, Board settings) the motors do this each time the screen turns, for example when you play black.

## Development

Everything runs in Docker. Connect the phone by USB and allow USB debugging.

    ./dev test      all tests, without a phone
    ./dev devices   is the phone visible?
    ./dev install   build, install and start
    ./dev log       live log
    ./dev pull      copy the log file of the phone to logs/device.log
    ./dev emulator  open a virtual phone on the desktop, then use ./dev install

The virtual phone shows the app and chess.com, but it cannot reach the real board.

## Structure

| File | Task |
|---|---|
| `core/.../GameCore.kt` | Keeps board and page equal. Its header lists the safety rules |
| `core/.../BoardDriver.kt` | Connects, reconnects, queues the commands |
| `core/.../MoveProtocol.kt` | Bytes of the board |
| `core/.../Places.kt` | Finds pieces that stop the motors |
| `core/.../Chess.kt` | Legal moves |
| `app/src/main/assets/adapter.js` | The only file that knows the chess.com page |
| `app/.../AndroidRadio.kt` | Android Bluetooth |

`core` does not use Android. Its tests play whole games against a simulated board that fails at random.

## When something fails

- **Red line "chess.com changed":** the text names the missing function. The log line `offers:` lists what the page has now. Repair `adapter.js`, then run `./dev test` and `./dev install`.
- **A piece does not move:** the app tries three times, then lights the squares. In the log, `nothing moved` means that the board refused the command, and `stopped part way` means a blocked piece.
- **"Stands on the edge" or "is too close":** the board refuses all motions while a captured piece stands in a bad place. Move the piece to the place that the text names. The app then tries again by itself.
- **Any other case:** use Menu, Share diagnosis.
