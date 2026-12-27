package com.sahl.maps.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local SQLite + FTS5 search index backing [SavedPlacesStore] full-text search across
 * `name`, `customName`, `address`, `note`, and `favoriteCategory`.
 *
 * Gracefully falls back to LIKE queries against the metadata table if an OEM or test
 * SQLite build omits the FTS5 virtual table module.
 */
class SavedPlacesSearchIndex(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    data class Entry(
        val docKey: String,
        val place: PlaceResult
    )

    @Volatile
    private var fts5Available: Boolean? = null

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_META (
                doc_key TEXT PRIMARY KEY,
                place_id TEXT NOT NULL,
                name TEXT NOT NULL,
                custom_name TEXT NOT NULL,
                address TEXT NOT NULL,
                note TEXT NOT NULL,
                favorite_category TEXT NOT NULL
            )
            """.trimIndent()
        )
        fts5Available = ensureFts5Table(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        runCatching { db.execSQL("DROP TABLE IF EXISTS $TABLE_FTS") }
        runCatching { db.execSQL("DROP TABLE IF EXISTS $TABLE_META") }
        onCreate(db)
    }

    private fun ensureFts5Table(db: SQLiteDatabase): Boolean {
        return try {
            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_FTS USING fts5(
                    doc_key UNINDEXED,
                    name,
                    custom_name,
                    address,
                    note,
                    favorite_category
                )
                """.trimIndent()
            )
            true
        } catch (_: SQLiteException) {
            false
        }
    }

    private fun hasFts5(db: SQLiteDatabase): Boolean {
        fts5Available?.let { return it }
        val ok = ensureFts5Table(db)
        fts5Available = ok
        return ok
    }

    fun replaceAll(entries: List<Entry>) {
        val db = writableDatabase
        val useFts5 = hasFts5(db)
        db.beginTransaction()
        try {
            db.delete(TABLE_META, null, null)
            if (useFts5) {
                db.delete(TABLE_FTS, null, null)
            }
            for (entry in entries) {
                val p = entry.place
                val normName = SearchCoordinateHelper.normalizePlaceName(p.name)
                val normCustom = SearchCoordinateHelper.normalizePlaceName(p.customName.orEmpty())
                val normAddr = SearchCoordinateHelper.normalizePlaceName(p.address)
                val normNote = SearchCoordinateHelper.normalizePlaceName(p.note.orEmpty())
                val normCat = SearchCoordinateHelper.normalizePlaceName(p.favoriteCategory)

                val metaValues = ContentValues().apply {
                    put("doc_key", entry.docKey)
                    put("place_id", p.id)
                    put("name", normName)
                    put("custom_name", normCustom)
                    put("address", normAddr)
                    put("note", normNote)
                    put("favorite_category", normCat)
                }
                db.insertWithOnConflict(
                    TABLE_META,
                    null,
                    metaValues,
                    SQLiteDatabase.CONFLICT_REPLACE
                )

                if (useFts5) {
                    val ftsValues = ContentValues().apply {
                        put("doc_key", entry.docKey)
                        put("name", normName)
                        put("custom_name", normCustom)
                        put("address", normAddr)
                        put("note", normNote)
                        put("favorite_category", normCat)
                    }
                    db.insert(TABLE_FTS, null, ftsValues)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun searchDocKeys(rawQuery: String, limit: Int = 20): List<String> {
        val normQuery = SearchCoordinateHelper.normalizePlaceName(rawQuery)
        if (normQuery.length < 2) return emptyList()
        val tokens = normQuery.split(' ')
            .map { sanitizeToken(it) }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val safeLimit = limit.coerceIn(1, 200)
        val db = readableDatabase
        val out = ArrayList<String>()
        if (hasFts5(db)) {
            val ftsMatch = buildFtsMatchQuery(tokens)
            val ftsResults = runCatching {
                val hits = ArrayList<String>()
                db.rawQuery(
                    "SELECT doc_key FROM $TABLE_FTS WHERE $TABLE_FTS MATCH ? ORDER BY rank LIMIT ?",
                    arrayOf(ftsMatch, safeLimit.toString())
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        hits.add(cursor.getString(0))
                    }
                }
                hits
            }.getOrNull()
            if (ftsResults != null) {
                out.addAll(ftsResults)
            }
        } else {
            // Fallback LIKE search when FTS5 module is unavailable
            val whereClauses = tokens.joinToString(" AND ") {
                "(name LIKE ? OR custom_name LIKE ? OR address LIKE ? OR note LIKE ? OR favorite_category LIKE ?)"
            }
            val args = ArrayList<String>(tokens.size * 5 + 1)
            for (token in tokens) {
                val like = "%$token%"
                repeat(5) { args.add(like) }
            }
            args.add(safeLimit.toString())

            db.rawQuery(
                "SELECT doc_key FROM $TABLE_META WHERE $whereClauses LIMIT ?",
                args.toTypedArray()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    out.add(cursor.getString(0))
                }
            }
        }
        if (out.size >= safeLimit) return out

        // Typo-tolerant & Arabic<->English transliteration fallback when exact/prefix yields few hits
        val existingKeys = out.toHashSet()
        val fuzzyHits = ArrayList<Pair<String, Int>>()
        db.rawQuery(
            "SELECT doc_key, name, custom_name, address, note, favorite_category FROM $TABLE_META",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val docKey = cursor.getString(0)
                if (docKey in existingKeys) continue
                val best = maxOf(
                    SearchCoordinateHelper.fuzzyScore(normQuery, cursor.getString(1)),
                    SearchCoordinateHelper.fuzzyScore(normQuery, cursor.getString(2)),
                    SearchCoordinateHelper.fuzzyScore(normQuery, cursor.getString(3)),
                    SearchCoordinateHelper.fuzzyScore(normQuery, cursor.getString(4)),
                    SearchCoordinateHelper.fuzzyScore(normQuery, cursor.getString(5))
                )
                if (best >= MIN_FUZZY_SCORE) {
                    fuzzyHits.add(docKey to best)
                }
            }
        }
        if (fuzzyHits.isNotEmpty()) {
            fuzzyHits.sortedByDescending { it.second }
                .take(safeLimit - out.size)
                .forEach { out.add(it.first) }
        }
        return out
    }

    companion object {
        private const val DB_NAME = "sahl_maps_places_fts.db"
        private const val DB_VERSION = 1
        private const val TABLE_META = "saved_places_meta"
        private const val TABLE_FTS = "saved_places_fts"
        private const val MIN_FUZZY_SCORE = 54

        internal fun sanitizeToken(token: String): String =
            token.filter { it.isLetterOrDigit() || it == '_' }

        internal fun buildFtsMatchQuery(tokens: List<String>): String =
            tokens.joinToString(" AND ") { "\"$it\"*" }
    }
}
