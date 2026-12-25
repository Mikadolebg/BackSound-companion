package io.github.mikadolebg.backsoundcompanion

import android.content.Intent

private const val ID = "id"
private const val NAME = "name"
private const val ADDRESS = "address"
private const val PORT = "port"
private const val MICROPHONE = "microphone"

/** The console a screen or the service is started for. */
fun Intent.putConsole(console: Console): Intent = putExtra(ID, console.id)
    .putExtra(NAME, console.name)
    .putExtra(ADDRESS, console.address)
    .putExtra(PORT, console.port)
    .putExtra(MICROPHONE, console.microphone)

fun Intent.console() = Console(
    requireNotNull(getStringExtra(ID)),
    requireNotNull(getStringExtra(NAME)),
    requireNotNull(getStringExtra(ADDRESS)),
    getIntExtra(PORT, 0),
    getBooleanExtra(MICROPHONE, false),
)
