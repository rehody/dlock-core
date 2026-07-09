package io.github.rehody.dlock.configs

import io.github.rehody.dlock.exceptions.LockConfigurationException
import java.util.regex.Pattern

@ConsistentCopyVisibility
data class LockNamespace private constructor(
    val value: String
) {
    companion object {
        private val VALID_NAMESPACE: Pattern = Pattern.compile("^[a-z0-9]+(?:[._-][a-z0-9]+)*$")

        fun of(value: String): LockNamespace {
            return LockNamespace(normalize(value))
        }

        private fun normalize(value: String): String {
            val normalized = value.trim().lowercase().ifBlank {
                throw LockConfigurationException("Lock namespace must not be blank")

            }

            return if (VALID_NAMESPACE.matcher(normalized).matches()) {
                normalized
            } else {
                throw LockConfigurationException(
                    "Lock namespace must match pattern ${VALID_NAMESPACE.pattern()}"
                )
            }
        }
    }
}