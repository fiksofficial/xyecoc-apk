package com.xyecoc.mail.data.api

import kotlin.math.pow

class BackoffCalculator(
    val initialDelayMs: Long = 1000L,
    val factor: Double = 2.0,
    val maxDelayMs: Long = 30000L,
    val jitterFactor: Double = 0.5
) {
    fun getBaseDelay(attempt: Int): Long {
        if (attempt <= 0) return initialDelayMs
        val exponential = initialDelayMs * factor.pow(attempt.toDouble())
        return if (exponential >= maxDelayMs || exponential < 0 || exponential.isInfinite() || exponential.isNaN()) {
            maxDelayMs
        } else {
            exponential.toLong().coerceAtMost(maxDelayMs)
        }
    }

    fun getDelayWithJitter(attempt: Int, randomSupplier: () -> Double = { Math.random() }): Long {
        val base = getBaseDelay(attempt)
        val jitterRange = (base * jitterFactor).toLong()
        val random = randomSupplier()
        val offset = ((random * 2.0 - 1.0) * jitterRange).toLong()
        val result = base + offset
        val minDelay = (initialDelayMs * (1.0 - jitterFactor)).toLong().coerceAtLeast(100L)
        return result.coerceIn(minDelay, maxDelayMs)
    }
}
