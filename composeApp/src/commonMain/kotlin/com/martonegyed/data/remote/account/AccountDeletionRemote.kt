package com.martonegyed.data.remote.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.ktor.client.request.bearerAuth
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

sealed interface AccountDeletionResult {
    data object Deleted : AccountDeletionResult
    data object InvalidPassword : AccountDeletionResult
    data object SignInRequired : AccountDeletionResult
    data object RateLimited : AccountDeletionResult
    data object OutcomeUnknown : AccountDeletionResult
}

internal enum class AccountDeletionStatus { DELETED, NOT_DELETED, UNKNOWN }

class AccountDeletionRemote(private val client: SupabaseClient, private val ownerId: String) {
    internal suspend fun available(): Boolean {
        val session = client.auth.currentSessionOrNull()
        if (session?.user?.id != ownerId) return false
        return coroutineScope {
            val deletion = async { hasCapability("delete-account", session.accessToken) }
            val recovery = async { hasCapability("account-deletion-status", null) }
            deletion.await() && recovery.await()
        }
    }

    private suspend fun hasCapability(function: String, token: String?): Boolean = try {
        val response = client.httpClient.get("${client.supabaseHttpUrl}/functions/v1/$function") {
            if (token != null) bearerAuth(token)
        }
        response.status.value == 200 &&
            Json.parseToJsonElement(response.bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content == "deletion_recovery_v1"
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    internal suspend fun sessionAccountStatus(): AccountDeletionStatus {
        val session = client.auth.currentSessionOrNull()
        if (session?.user?.id != ownerId) return AccountDeletionStatus.UNKNOWN
        return try {
            if (client.auth.retrieveUser(session.accessToken).id == ownerId) AccountDeletionStatus.NOT_DELETED
            else AccountDeletionStatus.UNKNOWN
        } catch (error: CancellationException) {
            throw error
        } catch (error: AuthRestException) {
            if (error.statusCode in setOf(403, 404) && error.error == "user_not_found") AccountDeletionStatus.DELETED
            else AccountDeletionStatus.UNKNOWN
        } catch (_: Exception) {
            AccountDeletionStatus.UNKNOWN
        }
    }
    suspend fun delete(password: String, recoverySecret: String): AccountDeletionResult {
        val session = client.auth.currentSessionOrNull()
        if (session?.user?.id != ownerId) return AccountDeletionResult.SignInRequired
        return try {
            val response = client.httpClient.postJson(
                "${client.supabaseHttpUrl}/functions/v1/delete-account",
                buildJsonObject {
                    put("password", password)
                    put("secret", recoverySecret)
                }
            ) { bearerAuth(session.accessToken) }
            val code = runCatching {
                Json.parseToJsonElement(response.bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content
            }.getOrNull()
            when {
                response.status.value == 200 && code == "deleted" -> AccountDeletionResult.Deleted
                response.status.value == 403 && code == "invalid_password" -> AccountDeletionResult.InvalidPassword
                response.status.value == 401 -> AccountDeletionResult.SignInRequired
                response.status.value == 429 -> AccountDeletionResult.RateLimited
                else -> AccountDeletionResult.OutcomeUnknown
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AccountDeletionResult.OutcomeUnknown
        }
    }

    internal suspend fun status(recoverySecret: String): AccountDeletionStatus =
        statusFromCode(checkCredential(recoverySecret))

    internal suspend fun deviceStatus(secret: String): AccountDeletionStatus =
        statusFromCode(checkCredential(secret, "device_status"))

    internal suspend fun registerDevice(secret: String): Boolean {
        val session = client.auth.currentSessionOrNull()
        if (session?.user?.id != ownerId) return false
        return checkCredential(secret, "device_register", session.accessToken) == "device_registered"
    }

    internal suspend fun revokeDevice(secret: String) {
        checkCredential(secret, "device_revoke")
    }

    private fun statusFromCode(code: String?): AccountDeletionStatus = when (code) {
        "deleted" -> AccountDeletionStatus.DELETED
        "not_deleted" -> AccountDeletionStatus.NOT_DELETED
        else -> AccountDeletionStatus.UNKNOWN
    }

    private suspend fun checkCredential(secret: String, operation: String? = null, accessToken: String? = null): String? {
        return try {
            val response = client.httpClient.postJson(
                "${client.supabaseHttpUrl}/functions/v1/account-deletion-status",
                buildJsonObject {
                    put("secret", secret)
                    put("owner_id", ownerId)
                    if (operation != null) put("operation", operation)
                }
            ) { if (accessToken != null) bearerAuth(accessToken) }
            if (response.status.value != 200) return null
            Json.parseToJsonElement(response.bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
}
