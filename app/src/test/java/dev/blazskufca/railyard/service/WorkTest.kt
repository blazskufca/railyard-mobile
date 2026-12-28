package dev.blazskufca.railyard.service

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkTest {
    @Test
    fun `only what the user asked for keeps the phone awake`() {
        val task = listOf("Downloading Debian")
        assertEquals(false, Work(keepAwake = true).needsCpu)
        assertEquals(false, Work(kernels = 1).needsCpu)
        assertEquals(true, Work(kernels = 1, keepAwake = true).needsCpu)
        assertEquals(true, Work(tasks = task).needsCpu)
        assertEquals(listOf(false, true, true), listOf(Work(), Work(kernels = 1), Work(tasks = task)).map { it.isAny })
    }
}
