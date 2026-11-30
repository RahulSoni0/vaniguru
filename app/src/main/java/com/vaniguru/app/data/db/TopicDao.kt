package com.vaniguru.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction

/**
 * An abstract class rather than an interface so [replaceAll] can be a real transaction, and so
 * JVM unit tests can subclass it as a fake without a database.
 */
@Dao
abstract class TopicDao {

    /** Every topic in seed order. */
    @Query("SELECT * FROM topics ORDER BY rowid")
    abstract suspend fun getAll(): List<TopicEntity>

    @Query("SELECT * FROM topics WHERE id = :id LIMIT 1")
    abstract suspend fun getById(id: String): TopicEntity?

    @Query("SELECT * FROM topics ORDER BY RANDOM() LIMIT 1")
    abstract suspend fun random(): TopicEntity?

    @Query("SELECT title FROM topics ORDER BY rowid")
    abstract suspend fun titles(): List<String>

    /**
     * Ids of the topics whose title or keywords match one FTS4 term, in seed order.
     *
     * [matchTerm] goes straight into `MATCH`, so it must be a single term produced by
     * [FtsQuerySanitizer]: word characters only, optionally ending in `*` for a prefix match.
     */
    @Query(
        "SELECT topics.id FROM topics " +
            "JOIN topics_fts ON topics.rowid = topics_fts.rowid " +
            "WHERE topics_fts MATCH :matchTerm " +
            "ORDER BY topics.rowid",
    )
    abstract suspend fun searchIds(matchTerm: String): List<String>

    @Insert
    abstract suspend fun insertAll(topics: List<TopicEntity>)

    @Query("DELETE FROM topics")
    abstract suspend fun deleteAll()

    /**
     * Swap the whole pack atomically. Delete-then-insert (not `REPLACE`) so the FTS sync
     * triggers fire for every removed row and the index never keeps stale entries.
     */
    @Transaction
    open suspend fun replaceAll(topics: List<TopicEntity>) {
        deleteAll()
        insertAll(topics)
    }
}
