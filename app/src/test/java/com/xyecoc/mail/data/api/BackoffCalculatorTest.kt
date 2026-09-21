package com.xyecoc.mail.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffCalculatorTest {

    private val calculator = BackoffCalculator(
        initialDelayMs = 1000L,
        factor = 2.0,
        maxDelayMs = 30000L,
        jitterFactor = 0.5
    )

    @Test
    fun testBaseDelayExponentialProgression() {
        assertEquals(1000L, calculator.getBaseDelay(0))
        assertEquals(2000L, calculator.getBaseDelay(1))
        assertEquals(4000L, calculator.getBaseDelay(2))
        assertEquals(8000L, calculator.getBaseDelay(3))
        assertEquals(16000L, calculator.getBaseDelay(4))
        assertEquals(30000L, calculator.getBaseDelay(5)) // Capped at maxDelayMs (32000 -> 30000)
        assertEquals(30000L, calculator.getBaseDelay(6)) // Capped
        assertEquals(30000L, calculator.getBaseDelay(10)) // Capped
    }

    @Test
    fun testNegativeOrZeroAttemptDefaultsToInitialDelay() {
        assertEquals(1000L, calculator.getBaseDelay(-1))
        assertEquals(1000L, calculator.getBaseDelay(0))
    }

    @Test
    fun testDelayWithJitterBounds() {
        for (attempt in 0..10) {
            val base = calculator.getBaseDelay(attempt)
            for (i in 0..100) {
                val delay = calculator.getDelayWithJitter(attempt)
                assertTrue("Delay ($delay) must be >= 500", delay >= 500L)
                assertTrue("Delay ($delay) must be <= 30000", delay <= 30000L)
            }
        }
    }

    @Test
    fun testDeterministicJitterCalculation() {
        // Attempt 0: base = 1000, jitterRange = 500
        // random = 0.0 -> offset = -500 -> result = 500
        val minJitter = calculator.getDelayWithJitter(0, randomSupplier = { 0.0 })
        assertEquals(500L, minJitter)

        // random = 0.5 -> offset = 0 -> result = 1000
        val midJitter = calculator.getDelayWithJitter(0, randomSupplier = { 0.5 })
        assertEquals(1000L, midJitter)

        // random = 1.0 -> offset = +500 -> result = 1500
        val maxJitter = calculator.getDelayWithJitter(0, randomSupplier = { 1.0 })
        assertEquals(1500L, maxJitter)

        // Attempt 2: base = 4000, jitterRange = 2000
        val midAttempt2 = calculator.getDelayWithJitter(2, randomSupplier = { 0.5 })
        assertEquals(4000L, midAttempt2)

        val minAttempt2 = calculator.getDelayWithJitter(2, randomSupplier = { 0.0 })
        assertEquals(2000L, minAttempt2)

        val maxAttempt2 = calculator.getDelayWithJitter(2, randomSupplier = { 1.0 })
        assertEquals(6000L, maxAttempt2)
    }

    @Test
    fun testCapAtMaxDelayEvenWithPositiveJitter() {
        // Attempt 5: base = 30000, jitterRange = 15000
        // With random = 1.0, 30000 + 15000 = 45000, must be coerced to 30000
        val capped = calculator.getDelayWithJitter(5, randomSupplier = { 1.0 })
        assertEquals(30000L, capped)
    }
}
