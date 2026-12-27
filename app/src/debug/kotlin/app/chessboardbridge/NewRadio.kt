package app.chessboardbridge

import app.chessboardbridge.core.Journal
import java.io.File

/** With a file "demo" in the app's folder, the debug version uses a simulated board. `./dev demo` creates it. */
fun newRadio(app: App, journal: Journal): DrivenRadio =
    if (File(app.filesDir, "demo").exists()) DemoRadio(app, journal) else AndroidRadio(app, journal)
