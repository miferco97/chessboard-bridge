# Development

[Back to the README](../README.md)

## Build and install

You need Linux and Docker. The image holds the Android tools and a virtual phone, and takes about 7 GB. The container runs with full rights (`privileged`), because it uses the USB port and the virtual phone.

The container expects the repository in the folder `chessnut_app` of your home folder:

    git clone https://github.com/miferco97/chessboard-bridge.git ~/chessnut_app
    cd ~/chessnut_app

Connect the phone by USB and allow USB debugging. Then:

    ./dev devices   is the phone visible?
    ./dev install   build, install and start

This installs the debug version.

## Commands

    ./dev test      all tests, without a phone
    ./dev devices   is the phone visible?
    ./dev install   build, install and start
    ./dev release   build the release version, not signed
    ./dev log       live log
    ./dev pull      copy the log file of the phone to logs/device.log
    ./dev games 4000  whole random games with faults; run it after a change of the game rules
    ./dev emulator  open a virtual phone on the desktop, then use ./dev install
    ./dev demo      a simulated board for the virtual phone; "./dev demo off" ends it

The virtual phone cannot reach the real board. With `./dev demo` the debug version has a simulated one. The release version does not contain it.
`./dev demo e2e4` plays a move on it, `edge` puts a captured piece on the edge, `good` repairs that, `drop` cuts the connection, `away` switches the board off and `back` switches it on again.

## Structure

| File | Task |
|---|---|
| `core/.../GameCore.kt` | Keeps board and page equal. Its header lists the safety rules |
| `core/.../BoardDriver.kt` | Connects, reconnects, queues the commands |
| `core/.../MoveProtocol.kt` | Bytes of the board |
| `core/.../Places.kt` | Finds pieces that stop the motors |
| `core/.../Notice.kt` | When the red window opens, and when a sound is due |
| `core/.../Chess.kt` | Legal moves |
| `core/.../Text.kt` | Texts of the core in both languages. The other texts are in `res/values` and `res/values-es` |
| `app/src/main/assets/adapter.js` | The only file that knows the chess.com page |
| `app/.../PageLink.kt` | Messages between the app and the page |
| `app/.../AndroidRadio.kt` | Android Bluetooth |
| `app/.../MainActivity.kt` | The screen: the line and chess.com |
| `app/.../BoardPage.kt`, `BoardView.kt` | "Board and settings" and its drawing |
| `app/.../Sounds.kt`, `res/raw` | The two sounds, made for this app |

`core` does not use Android. Its tests play whole games against a simulated board that fails at random.

## When chess.com changes

The app then shows the problem "chess.com has changed". In the log, `missing=[...]` in the line `page:` names the missing functions, and the line `offers:` lists what the page has now. Repair `adapter.js`, then run `./dev test` and `./dev install`.

## When a piece does not move

The app tries up to three times, then lights the squares. In the log, `nothing moved` means that the board refused the command, and `stopped part way` means a blocked piece.

For a legal move, firmware 1.0.39 moves only the pieces of this move. It refuses when any two pieces stand less than about 0.66 square apart (0.60 in a strip), and it refuses again when the command is repeated. For any other change it plans all pieces and also spreads those in the strips. So after the first refusal the app sends the piece of the opponent over a square that it cannot reach, and then to its own (`detour:` in the log). The user can switch this off (`free a stuck board: false` in the log). This does not help when a piece stands over the edge or is missing. The app then names that piece.

## Pictures

The icon in `docs/images` has the shapes and colours of `app/src/main/res/drawable/ic_bridge.xml`. `social-preview.png` is made from `social-preview.svg`.
