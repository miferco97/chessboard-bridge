package app.chessboardbridge

import app.chessboardbridge.core.Journal

fun newRadio(app: App, journal: Journal): DrivenRadio = AndroidRadio(app, journal)
