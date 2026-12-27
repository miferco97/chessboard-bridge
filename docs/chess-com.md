# How the app works with chess.com

[Back to the README](../README.md)

This page is for a reader at chess.com. It describes version 0.1.3. The app works only with the Chessnut Move, and is tested with the firmware `ChessMove_1.0.39`. It is not approved by chess.com and has no connection to it.

## The way of a move

1. The user moves a piece by hand on the real board.
2. The board reports the new position over Bluetooth.
3. The app compares it with the legal moves in the position on the page. When one legal move fits and the pieces have stood still for a moment, this is the move of the user. The moment is 0.8 s at first, and the user can change it. It gives time to slide or adjust a piece.
4. The app plays this move on the page.
5. When the page shows a new position, motors set the pieces on the board.

The app has no chess engine and does not rate positions or moves. It makes a list of the legal moves only to recognise moves.

## What the script on the page does

The app shows the website in an Android WebView. [`adapter.js`](../app/src/main/assets/adapter.js) is the only code that knows the page. It works only on `https://www.chess.com` and only in the main frame. It looks at the board every 0.3 s and after the events of the board.

| Use | Function or element of the page |
|---|---|
| Position | `getFEN()` |
| Colour of the user | `getPlayingAs()` |
| Direction of the board | `getOptions().flipped` |
| End of the game | `getPositionInfo().gameOver` |
| Mode | `getMode().name`, and the path of the address |
| Changes | `on(...)` for `Move`, `Undo`, `Load`, `ResetGame`, `ModeChanged` and `UpdateOptions` |
| Move of the user | `move({from, to, promotion, animate: false, userGenerated: true})` |
| Second try, only when the page still shows the old position after 2.5 s | `pointerdown` and `pointerup` on the two squares. For a promotion, `move(...)` again |
| Solved puzzle and next puzzle | the buttons below a puzzle. The app presses "next" only when the setting "Go on to the next puzzle" is on |

`userGenerated: true` is true in fact: the move comes from the hand of the user. Without it, the page shows the move, but the move does not reach the other side.

The script also writes the function names of the board object into the log on the device, once for each type of page. They show what changed when something stops working.

It sends no requests of its own to chess.com and uses no chess.com API. It does not read the login, the chat, ratings or data of other players. It does not change the look of the page, hide advertisements or block anything.

Links to other sites open in the browser of the device.

## Games against people

The app sends the board moves of the user to these games too. The setting "Play against people from the board" is on at first, and the user can switch it off. On the way to the first game against a person, a notice says that the board moves go to chess.com, that they cannot be undone, and how to switch this off. It comes until the user accepts it. The first start says that chess.com has not approved the app and could restrict the account. The text of the setting says that the moves cannot be undone, that chess.com has not approved the app, and that it could restrict the account.

Two parts of the app check the setting before each move: the game rules in [`GameCore.kt`](../core/src/main/kotlin/app/chessboardbridge/core/GameCore.kt) and the script on the page. These rules also hold:

- A move counts only when the board was equal to the page before it. A piece that the motors moved, or that got stuck, does not become a move.
- In a game of other people the app sends nothing, because the page gives the user no colour.
- On a page that the script does not know, the app sends nothing.
- Each move is sent once, with at most one more try.

The tests in [`BridgeTest.kt`](../core/src/test/kotlin/app/chessboardbridge/core/BridgeTest.kt) cover these rules, for example `peopleGameNeverSendsWhenSwitchedOff`, `gameOfOtherPeopleGetsNoMove` and `positionMadeByTheMotorsIsNoUserMove`. The test `wholeGamesWithFaults` plays whole random games with faults, such as a lost connection or a stuck piece, and checks that no move is lost, repeated or invented.

## How to recognise the app

| Sign | Value |
|---|---|
| `X-Requested-With` header | `app.chessboardbridge`, sent by the Android WebView |
| User agent | the standard one of the WebView, with the mark `wv`. The app does not change it |
| `window.chessboardBridgeInfo` | `name`, `version` and `source`, the address of this repository |
| `window.chessboardBridge` | the channel for messages between the page and the app |

Android decides whether it sends the header. The two page objects do not depend on that.

## Connected Board

The app uses the board on the page because the official Connected Board interface is only for approved applications. The author plans to ask chess.com for this access.

| Requirement | Version 0.1.3 |
|---|---|
| WebView of chess.com that the user can use | Yes. This is the main screen of the app |
| WebSocket server that talks to chess.com | No |
| Login with OAuth | No. The user logs in on the normal chess.com page |
