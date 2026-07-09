package io.github.rehody.dlock.configs

import io.github.rehody.dlock.exceptions.LockConfigurationException
import java.time.Duration

@ConsistentCopyVisibility
data class LockProperties private constructor(
    val keyPrefix: String,
    val defaultWaitTime: Duration,
    val defaultLeaseTime: Duration?
) {

    companion object {
        private val DEFAULT_WAIT_TIME = Duration.ofSeconds(3)

        operator fun invoke(
            keyPrefix: String,
            defaultWaitTime: Duration? = null,
            defaultLeaseTime: Duration? = null
        ): LockProperties {
            return LockProperties(
                keyPrefix = normalizeKeyPrefix(keyPrefix),
                defaultWaitTime = defaultWaitTime ?: DEFAULT_WAIT_TIME,
                defaultLeaseTime = defaultLeaseTime
            )
        }

        private fun normalizeKeyPrefix(keyPrefix: String): String {
            val normalizedPrefix = keyPrefix.trim().ifBlank {
                throw LockConfigurationException("Key prefix must not be blank")
            }

            return if (normalizedPrefix.endsWith(":")) {
                normalizedPrefix.dropLast(1)
            } else {
                normalizedPrefix
            }
        }
    }
}