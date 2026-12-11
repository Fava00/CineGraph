@file:Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")

package com.martonegyed.core

expect object AppLogger {
    fun exception(tag: String, throwable: Throwable, message: String? = null)
}