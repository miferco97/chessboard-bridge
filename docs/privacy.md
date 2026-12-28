# Privacy

[Back to the README](../README.md)

This page describes version 0.1.5. There is no company and no server behind the app.

**The app's own code sends no data over the internet.** It has no account, no analytics, no advertising and no crash reports to the author.

## The chess.com page

The app shows the normal chess.com website. This page uses the internet as in a browser, with its own cookies and advertisements. The privacy policy of chess.com applies to it. You log in on this page. The app does not read your user name or your password.

chess.com can see that you use this app, see [how to recognise it](chess-com.md#how-to-recognise-the-app).

## What stays on the device

All of this is in the private storage of the app:

- the cookies and the data of the chess.com page, with your login
- the address of the last chess.com page, to open the same game again
- your settings
- the Bluetooth address of your board, to find it again and to notice another one
- a technical log of about 2 MB at most. Older lines are deleted

To delete everything, use "Clear storage" for the app in the Android settings, or remove the app.

The app has Android backup switched off. When you move to a new phone, some devices can still copy the data of apps.

## The problem report

The log holds times, positions and moves, the type of the chess.com pages, and the messages, signal and batteries of the board. The report adds the versions of the app, Android and the WebView, and the model and memory of the device. It holds no password and no e-mail address.

The report leaves the device only when you choose Menu, "Problem report", "Send", and then an app to share it with. "Save" writes it into a folder that you choose. If you choose a cloud folder there, that service gets it. The times and positions can show which game you played. Read the report before you put it in a public place.

Android also keeps recent log lines of all apps in its system log. They become part of an Android bug report if you make one.

## Permissions

| Permission | Reason |
|---|---|
| Internet | The chess.com page |
| Nearby devices (Bluetooth) | The board |
| Location, only on Android 11 and older | Android needs it there to find Bluetooth devices. The app does not use the location |
| Notifications | Android shows a notification while the board is connected |
