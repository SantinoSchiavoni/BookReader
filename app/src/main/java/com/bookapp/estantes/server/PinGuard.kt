package com.bookapp.estantes.server

import java.security.SecureRandom

/** PIN de 4 dígitos; después de [maxFailures] errores rechaza todo. Sin clases de Android. */
class PinGuard(
    val pin: String = "%04d".format(java.util.Locale.ROOT, SecureRandom().nextInt(10_000)),
    private val maxFailures: Int = 10,
) {
    enum class Result { OK, WRONG, LOCKED }

    private var failures = 0

    @Synchronized
    fun check(candidate: String?): Result = when {
        failures >= maxFailures -> Result.LOCKED
        candidate == pin -> Result.OK
        else -> {
            if (!candidate.isNullOrEmpty()) failures++
            Result.WRONG
        }
    }
}
