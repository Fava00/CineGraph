package com.martonegyed.data.repository.library

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.Entries
import com.martonegyed.domain.model.ListAudience
import com.martonegyed.domain.model.PendingListPublication
import com.martonegyed.domain.model.SharedListFilm
import com.martonegyed.domain.model.SharedListSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal const val CUSTOM_LIST_NAME_LIMIT = 60
internal const val CUSTOM_LIST_DESCRIPTION_LIMIT = 500
internal const val CUSTOM_LIST_NOTE_LIMIT = 200
internal val customListNameLineBreaks = Regex("[\\r\\n\\u0085\\u2028\\u2029]+")

internal class LocalCustomLists(private val db: CineGraphDatabase) {
    private val q = db.customListsQueries
    fun observe() = q.lists().asFlow().mapToList(Dispatchers.Default)
    suspend fun entries(id: Long) = withContext(Dispatchers.Default) { q.entries(id).executeAsList() }
    suspend fun search(text: String) = withContext(Dispatchers.Default) { q.findFilms(text.trim()).executeAsList() }

    @OptIn(ExperimentalUuidApi::class)
    suspend fun save(
        id: Long?,
        name: String,
        description: String,
        ranked: Boolean,
        entries: List<Entries>,
        audience: ListAudience = ListAudience.PRIVATE
    ): Long =
        withContext(Dispatchers.Default) {
            db.transactionWithResult {
                val title = name.trim()
                require(title.isNotEmpty()) { "Enter a list name." }
                val all = q.lists().executeAsList()
                val existing = all.firstOrNull { it.id == id }
                require(title.length <= CUSTOM_LIST_NAME_LIMIT || existing?.name == title) {
                    "Use at most $CUSTOM_LIST_NAME_LIMIT characters for the list name."
                }
                require(!customListNameLineBreaks.containsMatchIn(title) || existing?.name == title) {
                    "Use a list name without line breaks."
                }
                val cleanDescription = description.trim()
                require(cleanDescription.length <= CUSTOM_LIST_DESCRIPTION_LIMIT || existing?.description == cleanDescription) {
                    "Use at most $CUSTOM_LIST_DESCRIPTION_LIMIT characters for the list description."
                }
                require(all.none { it.id != id && it.name == title }) { "A list with that name already exists." }
                val listId = if (id == null) {
                    q.insertList(title)
                    db.movieEntityQueries.getLastInsertId().executeAsOne()
                } else {
                    check(existing != null) { "This list is no longer available." }
                    q.renameList(title, id)
                    id
                }
                val previous = q.entries(listId).executeAsList().associateBy { it.movieId }
                entries.forEach { entry ->
                    val note = entry.note.trim()
                    require(note.length <= CUSTOM_LIST_NOTE_LIMIT || previous[entry.movieId]?.note == note) {
                        "Use at most $CUSTOM_LIST_NOTE_LIMIT characters for each film note."
                    }
                }
                q.details(listId, cleanDescription, if (ranked) 1L else 0L)
                q.deleteEntries(listId)
                val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()
                entries.forEachIndexed { index, entry ->
                    q.insertEntry(listId, entry.movieId)
                    q.entryDetails(listId, entry.movieId, (index + 1).toLong(), entry.note.trim(),
                        previous[entry.movieId]?.addedOn ?: today.takeUnless { previous.containsKey(entry.movieId) })
                }
                val sharing = q.sharing(listId).executeAsOneOrNull()
                if (sharing != null || audience != ListAudience.PRIVATE) {
                    q.changeSharing(
                        listId, sharing?.publicationId ?: Uuid.random().toString(), audience.wire,
                        (sharing?.revision ?: 0L) + 1L, sharing?.publishedRevision ?: 0L
                    )
                }
                listId
            }
        }

    suspend fun pendingPublication(listId: Long): PendingListPublication? = withContext(Dispatchers.Default) {
        db.transactionWithResult {
            val sharing = q.sharing(listId).executeAsOneOrNull() ?: return@transactionWithResult null
            if (sharing.publishedRevision == sharing.revision) return@transactionWithResult null
            val audience = ListAudience.fromWire(sharing.audience)
            val snapshot = if (audience == ListAudience.PRIVATE) null else {
                val list = q.lists().executeAsList().first { it.id == listId }
                val films = q.publicationFilms(listId).executeAsList().map {
                    SharedListFilm(it.name, it.year, it.tmdbId?.toLong(), it.posterPath, it.note)
                }
                SharedListSnapshot(list.name, list.description, list.ranked == 1L, films)
            }
            PendingListPublication(sharing.publicationId, sharing.revision, audience, snapshot)
        }
    }

    suspend fun confirmPublication(id: String, revision: Long) = withContext(Dispatchers.Default) {
        q.confirmSharing(revision, id)
    }
}
