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

A hint has a brown window. It tells you about a piece that can stop the board later, and you can go on with your move. The window closes by itself after 10 seconds, and the line keeps the hint, for example "Your move. Move the black pawn beside h1 away from the edge.":

- A captured piece stands on the edge. It stops the motors sooner or later.
- A piece has left the board for more than 10 seconds. The motors need it for a new game.

When you must move a piece, the four squares beside it blink red on the board until the piece stands well.

There is a soft sound for a hint and another one for a problem, once each. While the board frees itself, you hear the soft one. While the board connects for the first time there is no sound. "Board and settings" can switch off the hints and the sounds.

Beside the battery you see "…" for up to 40 seconds after you switch the board on, because the board does not know its battery yet.

You can think with a piece in your hand. After 3 seconds the line says "Finish your move", and only after about 10 seconds the window says that a piece is missing.

## Board and settings

Touch the line at the top to open "Board and settings". (After you closed a red window, the first touch opens that window again.) It shows the real pieces with their batteries and has these settings:

- **Language:** English or Spanish. "Automatic" uses the language of the device. chess.com follows.
- **Play against people from the board:** on at first. Your moves on the board also go to games against people. They cannot be undone, and chess.com could restrict your account, because it has not approved this app. In a game of other people the app never sends a move.
- **Go on to the next puzzle:** off at first. The next puzzle comes 2 seconds after you solve one. After a mistake or a shown solution the puzzle stays.
- **Keep my pieces on my side:** off at first. The motors turn all pieces around when you play Black. Without it, the app follows the pieces as they stand. "Turn the board" turns them once.
- **Try to free a stuck board automatically:** on at first. When other pieces stand too close together, the board refuses a move. It then takes the piece over another square first, and the others move apart, while all squares are red. Nothing is sent to chess.com for this. When it is off, the red window tells you at once which piece to move.
- **Red lights on the board for problems:** on at first. The whole board is red while it frees itself, and the squares beside a badly placed piece blink. When it is off, you see problems only on the screen. The green lights of the last move stay.
- **Hints about badly placed pieces:** on at first. When it is off, you still see the reason when the board gets stuck.
- **Sounds for hints and problems:** on at first. The sounds of chess.com stay as they are.
- **Two waiting times.** The first values are those of the Chessnut Next app: 0.8 s before a move is sent, and 2 s more before a wrong move is taken back.

## Captured pieces

Captured pieces belong in the strips beside the a-file and the h-file. The motors fetch them from there for a new game. Three habits keep the board moving:

- Leave some space between the pieces.
- Keep them away from the edge, most of all in the corners near you.
- Leave no piece on the table.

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
- **A piece of the opponent first goes to a wrong square:** the board did not want to make the move, because other pieces stand too close together. The app then sends the piece over another square, and the board moves the others apart. Meanwhile all squares are red, and a window says "The board is freeing itself". Do not touch the pieces. After some seconds the piece stands on its own square, and the board shows the last move in green again. "Try to free a stuck board automatically" in "Board and settings" switches this off.
- **A piece does not move:** the app tries up to three times. Then the window says what to do, and the board lights the squares.
- **"The board is stuck" with a text about the strips:** the board refuses all motions while captured pieces stand in a bad place. It does not help to finish the move by hand, because the next one gets stuck too. Do what the text says. The app then tries again by itself. The text names one piece:
  1. A piece that stands on the edge.
  2. Without such a piece, one that is too close to another piece.
- **"chess.com has changed":** the board cannot follow the game until the app gets a repair, see [development](development.md#when-chesscom-changes). You can still play on the screen.
- **Any other case:** use Menu, "Problem report". You can save it as a file on this device, or send it with another app. Read [what the report holds](privacy.md#the-problem-report) before you attach it to a public issue.
