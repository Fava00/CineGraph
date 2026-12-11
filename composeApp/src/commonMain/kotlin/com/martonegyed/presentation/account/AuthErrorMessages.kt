package com.martonegyed.presentation.account

import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.exceptions.RestException
import kotlinx.io.IOException

internal enum class AuthAction { SIGN_IN, SIGN_UP, VERIFY, RESEND, REQUEST_RESET, RESET_PASSWORD }

internal fun authErrorMessage(error: Exception, action: AuthAction): String {
    if (error is AuthRestException) {
        val message = when (error.error) {
            "invalid_credentials", "user_not_found" -> if (action == AuthAction.SIGN_IN)
                "Incorrect email or password. Check your details or use Forgot password?" else null
            "email_not_confirmed" -> "Confirm your email before signing in. Check your inbox or use Already signed up? Confirm email."
            "otp_expired" -> "The code is incorrect, expired, or already used. Check it or request a new code."
            "weak_password" -> "That password doesn't meet the account requirements. Try a longer, less common password."
            "same_password" -> "Choose a new password that is different from your current password."
            "email_address_invalid" -> "This email address can't be used. Check it or try a different address."
            "email_address_not_authorized" -> "Email delivery isn't available for this address. Try another address or contact the app owner."
            "email_exists", "user_already_exists" -> if (action == AuthAction.SIGN_UP)
                "An account may already exist for this email. Try signing in or use Forgot password?" else null
            "over_email_send_rate_limit" -> "Too many emails were requested. Wait a while, then try again."
            "over_request_rate_limit" -> "Too many attempts. Wait a few minutes, then try again."
            "signup_disabled" -> "Account creation is unavailable right now. Try again later or contact the app owner."
            "email_provider_disabled" -> "Email sign-in and account creation are unavailable right now. Try again later or contact the app owner."
            "user_banned" -> "This account can't sign in. Contact the app owner for help."
            "request_timeout", "hook_timeout", "hook_timeout_after_retry" -> "The account service took too long to respond. Try again."
            else -> null
        }
        if (message != null) return message
    }
    if (error is RestException) {
        if (error.statusCode == 429) return "Too many attempts. Wait a few minutes, then try again."
        if (error.statusCode in 500..599) return "The account service is temporarily unavailable. Try again later."
    }
    if (error is IOException) return "Couldn't connect to the account service. Check your internet connection and try again."
    return when (action) {
        AuthAction.SIGN_IN -> "Couldn't sign in. Try again; if the problem continues, contact the app owner."
        AuthAction.SIGN_UP -> "Couldn't create your account. Try again; if the problem continues, contact the app owner."
        AuthAction.VERIFY -> "Couldn't confirm your email. Try again; if the problem continues, contact the app owner."
        AuthAction.RESEND -> "Couldn't request a confirmation email. Try again later."
        AuthAction.REQUEST_RESET -> "Couldn't request a password reset. Try again later."
        AuthAction.RESET_PASSWORD -> "Couldn't reset your password. Try again; if the problem continues, contact the app owner."
    }
}
