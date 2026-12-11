package com.martonegyed.data.local.account

import com.martonegyed.domain.model.LibraryOwner

data class SavedLibrary(val owner: LibraryOwner.LocalCopy, val number: Int)

internal class SavedLibraryStore(private val storage: SecureStore) {
    private suspend fun slots() = storage.read("saved-libraries").orEmpty().lines().filter(String::isNotBlank)

    suspend fun read(): List<SavedLibrary> = slots().mapIndexedNotNull { index, id ->
        runCatching { SavedLibrary(LibraryOwner.LocalCopy(id), index + 1) }.getOrNull()
    }.distinctBy { it.owner }

    suspend fun contains(copy: LibraryOwner.LocalCopy) = copy.formerUserId in slots()

    suspend fun remember(copy: LibraryOwner.LocalCopy) {
        val copies = slots()
        if (copy.formerUserId !in copies) {
            storage.write("saved-libraries", (copies + copy.formerUserId).joinToString("\n"))
        }
    }

    suspend fun remove(copy: LibraryOwner.LocalCopy) {
        val copies = slots()
        if (copy.formerUserId in copies) {
            storage.write("saved-libraries", copies.joinToString("\n") { if (it == copy.formerUserId) "-" else it })
        }
    }
}
