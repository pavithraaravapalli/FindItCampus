package com.lpu.finditcampus.core.validation

import com.lpu.finditcampus.BuildConfig

object LpuEmailValidator {

    /**
     * Set of permitted email domains. Configurable at runtime by administrators/remote config.
     * These domains represent candidate university email domains.
     */
    private val allowedDomains: MutableSet<String> = mutableSetOf(
        "lpu.in",
        "lpu.co.in",
        "lovelyuniversity.in",
        "gmail.com"
    )

    /**
     * Development testing configuration.
     * CRITICAL SECURITY PRINCIPLE: This testing whitelist CANNOT be activated in release/production builds.
     */
    private var isDevTestingActive: Boolean = false
    private val devTestWhitelist: MutableSet<String> = mutableSetOf()

    /**
     * Configure candidate domains dynamically without rebuilding.
     */
    fun setAllowedDomains(domains: Collection<String>) {
        allowedDomains.clear()
        allowedDomains.addAll(domains.map { it.trim().lowercase().removePrefix("@") })
    }

    fun getAllowedDomains(): Set<String> = allowedDomains.toSet()

    /**
     * Enable development test accounts. Only allowed when BuildConfig.DEBUG is true.
     * Guaranteed zero bypass in production.
     */
    fun enableDevTesting(testEmails: Collection<String>): Boolean {
        if (!BuildConfig.DEBUG) {
            // Hard blocked in production
            isDevTestingActive = false
            devTestWhitelist.clear()
            return false
        }
        isDevTestingActive = true
        devTestWhitelist.clear()
        devTestWhitelist.addAll(testEmails.map { it.trim().lowercase() })
        return true
    }

    fun disableDevTesting() {
        isDevTestingActive = false
        devTestWhitelist.clear()
    }

    fun isDevTestingEnabled(): Boolean = BuildConfig.DEBUG && isDevTestingActive

    /**
     * Validates standard RFC-compliant email syntax.
     */
    fun isValidEmailFormat(email: String): Boolean {
        val trimmed = email.trim()
        if (trimmed.isEmpty()) return false
        val emailRegex = "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\$".toRegex()
        return emailRegex.matches(trimmed)
    }

    /**
     * Validates whether an email belongs to an allowed university domain or an active dev test account.
     */
    fun isPermittedStudentEmail(email: String): Boolean {
        val trimmed = email.trim().lowercase()
        if (!isValidEmailFormat(trimmed)) return false

        // Check dev test accounts ONLY in debug builds
        if (BuildConfig.DEBUG && isDevTestingActive && devTestWhitelist.contains(trimmed)) {
            return true
        }

        val domain = trimmed.substringAfter('@', "")
        if (domain.isEmpty()) return false

        return allowedDomains.any { allowed ->
            domain == allowed || domain.endsWith(".$allowed")
        }
    }
}
