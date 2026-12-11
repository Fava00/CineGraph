package com.martonegyed.presentation.account

internal enum class ProfileCheckFailure { SESSION, CONNECTION, SERVER, ACCESS, RATE_LIMIT, UNKNOWN }

internal fun classifyProfileFailure(error: Exception): ProfileCheckFailure = when (classifySyncFailure(SyncCallException(SyncStep.CHECK, error)).kind) {
    SyncFailureKind.SESSION -> ProfileCheckFailure.SESSION
    SyncFailureKind.CONNECTION -> ProfileCheckFailure.CONNECTION
    SyncFailureKind.SERVER -> ProfileCheckFailure.SERVER
    SyncFailureKind.ACCESS -> ProfileCheckFailure.ACCESS
    SyncFailureKind.RATE_LIMIT -> ProfileCheckFailure.RATE_LIMIT
    else -> ProfileCheckFailure.UNKNOWN
}

internal fun profileCheckMessage(failure: ProfileCheckFailure): String = when (failure) {
    ProfileCheckFailure.SESSION -> "Your session has expired or could not be verified. Sign in again to continue. Your local libraries remain on this device."
    ProfileCheckFailure.CONNECTION -> "Couldn't reach your profile. Check your internet connection and try again."
    ProfileCheckFailure.SERVER -> "The profile service is temporarily unavailable. Try again later."
    ProfileCheckFailure.ACCESS -> "The server did not allow access to your profile. Sign in again or contact the app owner."
    ProfileCheckFailure.RATE_LIMIT -> "Too many profile requests. Wait a little and try again."
    ProfileCheckFailure.UNKNOWN -> "Couldn't check your profile. Try again; if it continues, contact the app owner."
}
