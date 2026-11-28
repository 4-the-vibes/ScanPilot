package com.scanpilot.core.elm

open class ElmException(message: String) : Exception(message)

/** No '>' prompt within the timeout. */
class ElmTimeoutException(val command: String, partial: String) :
    ElmException("Adapter did not answer '$command' in time${if (partial.isNotBlank()) " (got: ${partial.trim()})" else ""}")

/** Adapter replied "?" — command not understood / not supported by this chip (common on clones). */
class ElmUnsupportedCommandException(val command: String) :
    ElmException("Adapter does not support '$command' (replied '?'). Many cheap clones lack newer AT commands.")

/** Bus level problems: CAN ERROR, BUS ERROR, UNABLE TO CONNECT, BUS INIT: ERROR ... */
class ElmBusException(val command: String, val reply: String) :
    ElmException("Bus error for '$command': $reply")

/** Nothing on the bus answered. */
class ElmNoDataException(val command: String) : ElmException("No data for '$command'")
