# Use

[Back to the README](../README.md)

The app works only with the Chessnut Move. It is tested with the firmware `ChessMove_1.0.39`; "Board and settings" shows the version of your board.

## Start

1. Switch the board on and wait for the solid green light (about 30 s). Close other apps that use the board.
2. Open the app. At the first start it says that you use it at your own risk: press "I accept".
3. Log in to chess.com with your password. Google does not allow its login inside apps.
4. Press Connect. Start a bot game on chess.com.

The app plays your board moves on the page: in bot games, puzzles, lessons, analysis and games against people. If you switch off "Play against people from the board", it only follows a game against a person, and you play your move on the screen. A notice says this before your first game against a person, until you press "I accept".

## The line at the top

It shows what happens now, the connection and the battery of the board:

| Look of the text | Meaning |
|---|---|
| Green | Your move |
| Blue | The board moves pieces. The button Stop is beside it. After Stop, press Continue to go on |
| Dark label | The app reads or sends your move |
| No colour | Nothing to do: the opponent thinks, there is no game, or the app connects again by itself |
| The whole line is red | There is a problem. The line gives its name |

With a problem, a red window with large letters opens over the page. It says what to do, and which piece and which square. When the board can solve the problem itself, for example after a move that is not allowed, the window closes by itself. When you must do something, it stays until that is done. Some windows have a button, for example Retry: the board then puts the pieces back.

Touch the window or its cross to close it. Touch the red line to open it again.

Beside the battery you see "…" for up to 40 seconds after you switch the board on, because the board does not know its battery yet.

You can think with a piece in your hand. After 3 seconds the line says "Finish your move", and only after about 10 seconds the window says that a piece is missing.

## Board and settings

Touch the line at the top to open "Board and settings". (After you closed a red window, the first touch opens that window again.) It shows the real pieces with their batteries and has these settings:

- **Language:** English or Spanish. "Automatic" uses the language of the device. chess.com follows.
- **Play against people from the board:** on at first. Your moves on the board also go to games against people. They cannot be undone, and chess.com could restrict your account, because it has not approved this app. In a game of other people the app never sends a move.
- **Go on to the next puzzle:** off at first. The next puzzle comes 2 seconds after you solve one. After a mistake or a shown solution the puzzle stays.
- **Keep my pieces on my side:** off at first. The motors turn all pieces around when you play Black. Without it, the app follows the pieces as they stand. "Turn the board" turns them once.
- **Two waiting times.** The first values are those of the Chessnut Next app: 0.8 s before a move is sent, and 2 s more before a wrong move is taken back.

## Captured pieces

Captured pieces belong in the strips beside the a-file and the h-file, with some space between them. The motors fetch them from there for a new game.

## Another board

The app remembers your board. When it does not find this board, but another Chessnut Move is near, it asks you before it uses the other one.

## Moves that need care

- **Castling:** move the king first, then the rook. The castling of Chess960 is not recognised.
- **Promotion:** put the new piece on the last rank instead of the pawn: a queen, a rook, a bishop or a knight. While the pawn stands there, the app sends nothing and waits. The board has a spare queen of each colour. For another piece you need one that is off the squares. If there is none, for example for a third rook, play the move on the screen. The pawn then stays and stands for the new piece: move it like a rook. The line at the top says which pawn it is. When a real rook is captured, the board puts it there instead of the pawn. The same happens when your opponent promotes.
- **A move while the motors work:** the motors stop when you move a piece. If your move is clear, the app sends it, and the motors finish afterwards.
- **A piece that the motors have just put down:** if you touch it before the app has seen it there, the motors put it back. Then play the move again.

## What the device needs

- Android 8 or later.
- A recent "Android System WebView" (version 125 or later). With an older one, some small windows of chess.com are outside the screen, for example the one to resign. The app says so.
- On Android 11 and older, Location must be on, because Android then needs it to find Bluetooth devices. The app does not use the location.

## When something fails

- **"Board not found":** switch the board on and wait until its green light stays on. The app then connects by itself.
- **"Bluetooth is off" or "Location is off":** switch it on in the Android settings.
- **"chess.com does not answer":** press "Reload the page" in the window.
- **A piece does not move:** the app tries up to three times. Then the window says what to do, and the board lights the squares.
- **"Stands on the edge" or "is too close":** the board refuses all motions while a captured piece stands in a bad place. Move the piece to the place that the text names. The app then tries again by itself.
- **"chess.com has changed":** the board cannot follow the game until the app gets a repair, see [development](development.md#when-chesscom-changes). You can still play on the screen.
- **Any other case:** use Menu, "Send a problem report". Read [what the report holds](privacy.md#the-problem-report) before you attach it to a public issue.
