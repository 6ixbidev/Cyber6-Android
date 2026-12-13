package com.cyber6.client

/**
 * Build-time constants. The public source ships an empty
 * [BUILTIN_SUB_URL]; release packaging injects the real value from a
 * local, git-ignored config so it never lands in the repository.
 */
object BuildConfig {
    const val BUILTIN_SUB_URL: String = ""
}
