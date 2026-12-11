package com.martonegyed.data.remote.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class AccountProfile(
    @SerialName("owner_id") val ownerId: String,
    val username: String? = null,
    @SerialName("avatar_id") val avatarId: String = "default",
    val visibility: String = "private",
    val version: Long = 1,
    @SerialName("deleted_at") val deletedAt: String? = null
)

object ProfileRules {
    private val reserved = setOf("admin", "administrator", "support", "help", "official", "moderator", "mod", "cinegraph", "cinegraph_support", "cinegraph_admin")
    private val pattern = Regex("^[a-z0-9_]+(\\.[a-z0-9_]+)*$")
    fun validUsername(value: String): Boolean = value.length in 3..20 && pattern.matches(value) && value !in reserved
}

class ProfileRemote(private val client: SupabaseClient, private val ownerId: String) {
    private fun checkOwner() {
        check(client.auth.currentUserOrNull()?.id == ownerId) { "The account session changed." }
    }

    suspend fun get(): AccountProfile? {
        checkOwner()
        val profile = client.postgrest.from("profiles").select(Columns.list("owner_id", "username", "avatar_id", "visibility", "version", "deleted_at")) {
            filter { eq("owner_id", ownerId) }
        }.decodeSingleOrNull<AccountProfile>()
        checkOwner()
        require(profile == null || profile.ownerId == ownerId)
        return profile
    }

    suspend fun usernameAvailable(username: String): Boolean {
        require(ProfileRules.validUsername(username))
        checkOwner()
        val available = client.postgrest.rpc("profile_username_available", buildJsonObject { put("p_username", username) }).decodeAs<Boolean>()
        checkOwner()
        return available
    }

    suspend fun setup(username: String, avatarId: String, visibility: String): AccountProfile {
        require(ProfileRules.validUsername(username))
        require(avatarId in setOf("default", "film", "ticket", "star", "popcorn"))
        require(visibility in setOf("private", "public"))
        checkOwner()
        val profile = client.postgrest.rpc("setup_profile", buildJsonObject {
            put("p_username", username)
            put("p_avatar_id", avatarId)
            put("p_visibility", visibility)
        }).decodeAs<AccountProfile>()
        checkOwner()
        require(profile.ownerId == ownerId && profile.username == username && profile.deletedAt == null)
        return profile
    }

    suspend fun updateSettings(avatarId: String, visibility: String): AccountProfile {
        require(avatarId in setOf("default", "film", "ticket", "star", "popcorn"))
        require(visibility in setOf("private", "public"))
        checkOwner()
        val profile = client.postgrest.rpc("update_profile_settings", buildJsonObject {
            put("p_avatar_id", avatarId)
            put("p_visibility", visibility)
        }).decodeAs<AccountProfile>()
        checkOwner()
        require(profile.ownerId == ownerId && profile.avatarId == avatarId && profile.visibility == visibility)
        return profile
    }
}
