# Use

[Back to the README](../README.md)

## Start

1. Switch the board on and wait for the solid green light (about 30 s). Close other apps that use the board.
2. Open the app and log in to chess.com with your password. Google does not allow its login inside apps.
3. Press Connect. Start a bot game on chess.com.

In bot games, puzzles, lessons and analysis the app plays your board moves on the page. In a game against a person it only follows the position, and you play your move on the screen, unless you switch on "Play against people from the board".

## The line at the top

It shows what happens now, the connection and the battery of the board:

| Look of the text | Meaning |
|---|---|
| Green | Your move |
| Blue | The board moves pieces. The Stop button is beside it |
| Dark label | The app reads or sends your move |
| No colour | Nothing to do: the opponent thinks, no game, or no connection |
| The whole line is red | There is a problem. The line gives its name |

With a problem, a red window with large letters opens over the page. It says what to do, and which piece and which square. When the board can solve the problem itself, for example after a move that is not allowed, the window closes by itself. When you must do something, it stays until that is done. If it must put pieces back, the button Retry is in it.

Touch the window or its cross to close it. Then the button Retry is in the line at the top. "Board and settings" still shows the whole text.

## Board and settings

Touch the line at the top to open "Board and settings". It shows the real pieces with their batteries and has these settings:

- **Language:** English or Spanish. "Automatic" uses the language of the device. chess.com follows.
- **Play against people from the board:** off at first. Your moves on the board then also go to games against people. They cannot be undone, and chess.com could restrict your account, because it has not approved this app. In a game of other people the app never sends a move.
- **Go on to the next puzzle:** off at first. The next puzzle comes 2 seconds after you solve one. After a mistake or a shown solution the puzzle stays.
- **Keep my pieces on my side:** off at first. The motors turn all pieces around when you play Black. Without it, the app follows the pieces as they stand. "Turn the board" turns them once.
- **Two waiting times.** The first values are those of the Chessnut Next app: 0.8 s before a move is sent, and 2 s more before a wrong move is taken back.

## Captured pieces

Captured pieces belong in the strips beside the a-file and the h-file, with some space between them. The motors fetch them from there for a new game.

## Another board

The app remembers your board. When it does not find this board, but another Chessnut Move is near, it asks you before it uses the other one.

## Moves that need care

- **Castling:** move the king first, then the rook. The castling of Chess960 is not recognised.
- **Promotion:** a pawn that stands on the last rank for 1.5 s becomes a queen. For another piece, put that piece on the square instead of the pawn.
- **A move while the motors work:** the motors stop when you move a piece. If your move is clear, the app sends it, and the motors finish afterwards.
- **A piece that the motors have just put down:** if you touch it before the app has seen it there, the motors put it back. Then play the move again.

## What the device needs

- Android 8 or later.
- A recent "Android System WebView" (version 125 or later). With an older one, some small windows of chess.com are outside the screen, for example the one to resign. The app says so.
- On Android 11 and older, Location must be on, because Android then needs it to find Bluetooth devices. The app does not use the location.

## When something fails

- **A piece does not move:** the app tries three times, then lights the squares.
- **"Stands on the edge" or "is too close":** the board refuses all motions while a captured piece stands in a bad place. Move the piece to the place that the text names. The app then tries again by itself.
- **Red line "chess.com has changed":** the app needs a repair, see [development](development.md#when-chesscom-changes).
- **Any other case:** use Menu, "Send a problem report". Read [what the report holds](privacy.md#the-problem-report) before you attach it to a public issue.
