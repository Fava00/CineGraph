package com.martonegyed.data.remote.account

import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.model.PendingListPublication
import com.martonegyed.domain.model.SharedListSnapshot
import com.martonegyed.domain.model.SharedListSummary
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal class SharedCustomListsRemote(private val services: AccountServices, private val owner: LibraryOwner) {
    private fun sessionOwner(): String {
        val id = (owner as? LibraryOwner.Account)?.userId
        if (id == null || !services.isConfigured || services.client.auth.currentUserOrNull()?.id != id) {
            throw SyncSessionUnavailableException()
        }
        return id
    }

    suspend fun publish(pending: PendingListPublication): Long {
        val ownerId = sessionOwner()
        val revision = services.client.postgrest.rpc("save_shared_custom_list", buildJsonObject {
            put("p_owner_id", ownerId)
            put("p_id", pending.id)
            put("p_revision", pending.revision)
            put("p_audience", pending.audience.wire)
            put("p_snapshot", pending.snapshot?.let { Json.encodeToJsonElement(it) } ?: JsonNull)
        }).decodeAs<Long>()
        sessionOwner()
        return revision
    }

    suspend fun lists(ownerId: String, after: String? = null): List<SharedListSummary> {
        sessionOwner()
        val rows = try {
            services.client.postgrest.rpc("list_shared_custom_lists", buildJsonObject {
                put("p_owner_id", ownerId)
                put("p_after", after)
            }).decodeList<SharedListSummary>()
        } catch (failure: PostgrestRestException) {
            if (failure.code == "PGRST202") emptyList() else throw failure
        }
        sessionOwner()
        return rows
    }

    suspend fun list(ownerId: String, id: String): SharedListSnapshot? {
        sessionOwner()
        val list = services.client.postgrest.rpc("get_shared_custom_list", buildJsonObject {
            put("p_owner_id", ownerId)
            put("p_id", id)
        }).decodeAs<SharedListSnapshot?>()
        sessionOwner()
        return list
    }
}
