package io.github.rehody.dlock

import io.github.rehody.dlock.configs.LockNamespace
import io.github.rehody.dlock.configs.LockProperties
import io.github.rehody.dlock.exceptions.LockConfigurationException
import io.github.rehody.dlock.exceptions.LockInterruptedException
import io.github.rehody.dlock.exceptions.LockTimeoutException
import io.mockk.Runs
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.future.await
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.redisson.api.RFuture
import org.redisson.api.RLock
import org.redisson.api.RedissonClient
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RedissonLockExecutorTest {

    private val redissonClient: RedissonClient = mockk()
    private val properties: LockProperties = mockk()
    private val lock: RLock = mockk()
    private val namespace: LockNamespace = mockk()

    private lateinit var executor: RedissonLockExecutor

    @BeforeEach
    fun setUp() {
        // Given
        every { properties.keyPrefix } returns "dlock"
        every { properties.defaultWaitTime } returns Duration.ofSeconds(5)
        every { properties.defaultLeaseTime } returns Duration.ofSeconds(10)

        every { namespace.value } returns "test-ns"
        every { redissonClient.getLock(any<String>()) } returns lock

        executor = RedissonLockExecutor(redissonClient, properties)
    }

    @AfterEach
    fun tearDown() {
        clearAllMocks()
    }

    @Nested
    inner class ValidationTests {

        @Test
        fun `should throw LockConfigurationException when waitTime is negative`() {
            // Given
            val negativeWaitTime = Duration.ofSeconds(-1)

            // When & Then
            val exception = assertThrows<LockConfigurationException> {
                executor.withLock(namespace, "valid-key", negativeWaitTime, Duration.ofSeconds(1)) {}
            }
            assertEquals("waitTime must not be negative", exception.message)
        }

        @Test
        fun `should throw LockConfigurationException when leaseTime is negative or zero`() {
            // Given
            val invalidLeaseTime = Duration.ofSeconds(0)

            // When & Then
            val exception = assertThrows<LockConfigurationException> {
                executor.withLock(namespace, "valid-key", Duration.ofSeconds(1), invalidLeaseTime) {}
            }
            assertEquals("leaseTime must be positive", exception.message)
        }

        @Test
        fun `should throw LockConfigurationException when key is blank`() {
            // Given
            val blankKey = "   "

            // When & Then
            val exception = assertThrows<LockConfigurationException> {
                executor.withLock(namespace, blankKey, Duration.ofSeconds(1), Duration.ofSeconds(1)) {}
            }
            assertEquals("Lock key must not be blank", exception.message)
        }
    }

    @Nested
    inner class SyncLockTests {

        @Test
        fun `should acquire lock, execute action and release lock when parameters are valid`() {
            // Given
            var actionExecuted = false
            every { lock.tryLock(any(), any(), any()) } returns true
            every { lock.isHeldByCurrentThread } returns true
            every { lock.unlock() } just Runs

            // When
            val result = executor.withLock(namespace, "my-key", Duration.ofSeconds(2), Duration.ofSeconds(5)) {
                actionExecuted = true
                "Success"
            }

            // Then
            assertTrue(actionExecuted)
            assertEquals("Success", result)

            verify(exactly = 1) { redissonClient.getLock("dlock:test-ns:my-key") }
            verify(exactly = 1) { lock.tryLock(2000L, 5000L, TimeUnit.MILLISECONDS) }
            verify(exactly = 1) { lock.unlock() }
        }

        @Test
        fun `should call tryLock without leaseTime when leaseTime is null`() {
            // Given
            every { lock.tryLock(any(), any()) } returns true
            every { lock.isHeldByCurrentThread } returns true
            every { lock.unlock() } just Runs

            // When
            executor.withLock(namespace, "my-key", Duration.ofSeconds(2), null) {}

            // Then
            verify(exactly = 1) { lock.tryLock(2000L, TimeUnit.MILLISECONDS) }
        }

        @Test
        fun `should use default properties when timing params are not provided`() {
            // Given
            every { lock.tryLock(any(), any(), any()) } returns true
            every { lock.isHeldByCurrentThread } returns true
            every { lock.unlock() } just Runs

            // When
            val syncAction: () -> Unit = {}
            executor.withLock(namespace, "my-key", action = syncAction)

            // Then
            // Проверяем, что использовались значения по умолчанию из свойств (5 сек ожидание, 10 сек удержание)
            verify(exactly = 1) { lock.tryLock(5000L, 10000L, TimeUnit.MILLISECONDS) }
        }

        @Test
        fun `should throw LockTimeoutException when lock cannot be acquired`() {
            // Given
            every { lock.tryLock(any(), any(), any()) } returns false

            // When & Then
            val exception = assertThrows<LockTimeoutException> {
                executor.withLock(namespace, "my-key", Duration.ofSeconds(1), Duration.ofSeconds(1)) {}
            }
            assertEquals("Lock acquiring timeout for key 'dlock:test-ns:my-key'", exception.message)
            verify(exactly = 0) { lock.unlock() }
        }

        @Test
        fun `should unlock even if action throws exception`() {
            // Given
            every { lock.tryLock(any(), any(), any()) } returns true
            every { lock.isHeldByCurrentThread } returns true
            every { lock.unlock() } just Runs

            // When & Then
            assertThrows<RuntimeException> {
                executor.withLock(namespace, "my-key", Duration.ofSeconds(1), Duration.ofSeconds(1)) {
                    throw RuntimeException("Action failed")
                }
            }

            verify(exactly = 1) { lock.unlock() }
        }

        @Test
        fun `should catch InterruptedException, interrupt thread and throw LockInterruptedException`() {
            // Given
            every { lock.tryLock(any(), any(), any()) } throws InterruptedException()

            // When & Then
            val exception = assertThrows<LockInterruptedException> {
                executor.withLock(namespace, "my-key", Duration.ofSeconds(1), Duration.ofSeconds(1)) {}
            }
            assertEquals("Lock interrupted for key 'dlock:test-ns:my-key'", exception.message)
            assertTrue(Thread.currentThread().isInterrupted)

            // Очищаем флаг interrupt, чтобы не сломать другие тесты
            Thread.interrupted()
        }
    }

    @Nested
    inner class AsyncLockTests {

        @BeforeEach
        fun setupCoroutineMocks() {
            // Мокаем extension function await() из kotlinx-coroutines-future
            mockkStatic("kotlinx.coroutines.future.FutureKt")
        }

        @AfterEach
        fun tearDownCoroutineMocks() {
            unmockkStatic("kotlinx.coroutines.future.FutureKt")
        }

        @Test
        fun `should acquire async lock, execute action and release async lock`() = runTest {
            // Given
            var actionExecuted = false

            val acquireFuture = mockk<RFuture<Boolean>>()
            val releaseFuture = mockk<RFuture<Void>>()

            every { lock.tryLockAsync(any(), any(), any(), any()) } returns acquireFuture
            every { lock.unlockAsync(any<Long>()) } returns releaseFuture

            coEvery { acquireFuture.await() } returns true
            coEvery { releaseFuture.await() } returns mockk()

            // When
            val asyncAction: suspend () -> String = {
                actionExecuted = true
                "AsyncSuccess"
            }
            val result = executor.withLock(namespace, "async-key", action = asyncAction)

            // Then
            assertTrue(actionExecuted)
            assertEquals("AsyncSuccess", result)

            verify(exactly = 1) {
                // defaultLeaseTime = 10000ms
                lock.tryLockAsync(5000L, 10000L, TimeUnit.MILLISECONDS, any<Long>())
            }
            verify(exactly = 1) { lock.unlockAsync(any<Long>()) }
        }

        @Test
        fun `should pass -1 for leaseTime in tryLockAsync if defaultLeaseTime is null`() = runTest {
            // Given
            every { properties.defaultLeaseTime } returns null

            val acquireFuture = mockk<RFuture<Boolean>>()
            val releaseFuture = mockk<RFuture<Void>>()

            every { lock.tryLockAsync(any(), any(), any(), any()) } returns acquireFuture
            every { lock.unlockAsync(any<Long>()) } returns releaseFuture

            coEvery { acquireFuture.await() } returns true
            coEvery { releaseFuture.await() } returns mockk()

            // When
            val asyncAction: suspend () -> Unit = {}
            executor.withLock(namespace, "async-key", action = asyncAction)

            // Then
            verify(exactly = 1) {
                lock.tryLockAsync(5000L, -1L, TimeUnit.MILLISECONDS, any<Long>())
            }
        }

        @Test
        fun `should throw LockTimeoutException when async lock cannot be acquired`() = runTest {
            // Given
            val acquireFuture = mockk<RFuture<Boolean>>()
            every { lock.tryLockAsync(any(), any(), any(), any()) } returns acquireFuture
            coEvery { acquireFuture.await() } returns false

            // When & Then
            val asyncAction: suspend () -> Unit = {}
            val exception = assertFailsWith<LockTimeoutException> {
                executor.withLock(namespace, "async-key", action = asyncAction)
            }

            assertEquals("Lock acquiring timeout for key 'dlock:test-ns:async-key'", exception.message)
            verify(exactly = 0) { lock.unlockAsync(any<Long>()) }
        }
    }
}