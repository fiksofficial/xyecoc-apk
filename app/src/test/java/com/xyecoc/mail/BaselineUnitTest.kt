package com.xyecoc.mail

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline test to verify testing infrastructure:
 * 1. JUnit 4 execution
 * 2. Kotlin Coroutines runTest execution
 * 3. MockK mocking and verification
 */
class BaselineUnitTest {

    interface Greeter {
        fun greet(name: String): String
    }

    @Test
    fun testJUnitAssertions() {
        val result = 2 + 2
        assertEquals(4, result)
        assertTrue(result > 0)
    }

    @Test
    fun testCoroutinesRunTest() = runTest {
        val deferredValue = 42
        assertEquals(42, deferredValue)
    }

    @Test
    fun testMockK() {
        val greeter = mockk<Greeter>()
        every { greeter.greet("Xyecoc") } returns "Hello, Xyecoc!"

        val response = greeter.greet("Xyecoc")
        assertEquals("Hello, Xyecoc!", response)
        verify(exactly = 1) { greeter.greet("Xyecoc") }
    }
}
