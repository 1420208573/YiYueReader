package com.yiyue.reader.backend.db.room

import com.yiyue.reader.backend.db.AppJson
import com.yiyue.reader.domain.model.ChapterPreReadResult
import com.yiyue.reader.domain.model.Gender
import com.yiyue.reader.domain.model.GlossaryCategory
import com.yiyue.reader.domain.model.GlossaryEntry
import com.yiyue.reader.domain.model.PreReadTermCandidate
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * 基于 Room DAO + `kotlinx.serialization` 的词典、章节级术语与预读缓存持久层。
 */
class GlossaryDataStore(
    private val roomDb: YiYueRoomDatabase,
) {
    private val glossaryDao: GlossaryDao get() = roomDb.glossaryDao()

    @Serializable
    private data class ChapterTermDto(
        val id: String = "",
        val original: String = "",
        val translation: String = "",
        val category: String = GlossaryCategory.WORLDVIEW.name,
        val gender: String? = null,
        val note: String = "",
    )

    @Serializable
    private data class PreReadTermDto(
        val original: String = "",
        val contextualMeaning: String = "",
        val literalTrap: String = "",
        val explanation: String = "",
        val category: String = GlossaryCategory.IDIOM.name,
        val sampleQuote: String = "",
    )

    companion object {
        const val CHAPTER_TERMS_KEY_PREFIX = "chapter_terms:"

        fun chapterTermsMetaKey(bookId: String, chapterIndex: Int): String =
            "$CHAPTER_TERMS_KEY_PREFIX$bookId:$chapterIndex"

        fun encodeChapterTermsJson(terms: List<GlossaryEntry>): String {
            val dtos = terms.mapNotNull { t ->
                val orig = t.original.trim()
                val trans = t.translation.trim()
                if (orig.isEmpty() || trans.isEmpty()) {
                    null
                } else {
                    ChapterTermDto(
                        id = t.id,
                        original = orig,
                        translation = trans,
                        category = t.category.name,
                        gender = t.gender?.name,
                        note = t.note.trim(),
                    )
                }
            }
            return AppJson.compact.encodeToString(dtos)
        }

        fun decodeChapterTermsJson(bookId: String, rawJson: String?): List<GlossaryEntry> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val dtos = runCatching { AppJson.lenient.decodeFromString<List<ChapterTermDto>>(rawJson) }
                .getOrNull() ?: return emptyList()
            val seen = mutableSetOf<String>()
            return buildList {
                for (item in dtos) {
                    val orig = item.original.trim()
                    val trans = item.translation.trim()
                    if (orig.isEmpty() || trans.isEmpty() || !seen.add(orig.lowercase())) continue
                    val cat = runCatching {
                        GlossaryCategory.valueOf(item.category.uppercase())
                    }.getOrDefault(GlossaryCategory.WORLDVIEW)
                    val gender = item.gender?.takeIf { it.isNotBlank() }?.let { g ->
                        runCatching { Gender.valueOf(g.uppercase()) }.getOrNull()
                    }
                    add(
                        GlossaryEntry(
                            id = item.id.ifBlank { "ch-${UUID.randomUUID()}" },
                            bookId = bookId,
                            original = orig,
                            translation = trans,
                            category = cat,
                            gender = gender,
                            note = item.note.trim(),
                            autoAdded = false,
                        ),
                    )
                }
            }
        }
    }

    fun listGlossary(bookId: String): List<GlossaryEntry> =
        glossaryDao.listGlossary(bookId).map { it.toDomain() }

    fun listAllPublicGlossaryWithMeta(): List<Triple<GlossaryEntry, String, String>> =
        glossaryDao.listAllPublicGlossaryWithMeta().map { row ->
            val entry = GlossaryEntry(
                id = row.id,
                bookId = row.bookId,
                original = row.original,
                translation = row.translation,
                category = runCatching { GlossaryCategory.valueOf(row.category) }.getOrDefault(GlossaryCategory.CHARACTER),
                gender = row.gender?.let { g -> runCatching { Gender.valueOf(g) }.getOrNull() },
                note = row.note,
                autoAdded = row.autoAdded == 1,
            )
            Triple(entry, row.sourceUrl, row.titleOriginal)
        }

    fun findGlossaryEntry(bookId: String, original: String): GlossaryEntry? =
        glossaryDao.findGlossaryEntry(bookId, original)?.toDomain()

    fun upsertGlossary(entry: GlossaryEntry) {
        roomDb.runInTransaction {
            val existing = glossaryDao.findGlossaryEntry(entry.bookId, entry.original)
            val idToUse = existing?.id ?: entry.id
            glossaryDao.upsertGlossary(GlossaryEntity.fromDomain(entry, idOverride = idToUse))
        }
    }

    fun upsertGlossaryBatch(entries: List<GlossaryEntry>) {
        if (entries.isEmpty()) return
        roomDb.runInTransaction {
            val existingByBook = HashMap<String, MutableMap<String, GlossaryEntry>>()
            val toWrite = mutableListOf<GlossaryEntity>()
            for (entry in entries) {
                val cleanOrig = entry.original.trim()
                val cleanTrans = entry.translation.trim()
                if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) continue
                val existingMap = existingByBook.getOrPut(entry.bookId) {
                    glossaryDao.listGlossary(entry.bookId)
                        .associate { it.original.lowercase() to it.toDomain() }
                        .toMutableMap()
                }
                val lower = cleanOrig.lowercase()
                val prev = existingMap[lower]
                val idToUse = prev?.id ?: entry.id
                val mergedGender = entry.gender ?: prev?.gender
                val mergedNote = entry.note.ifBlank { prev?.note.orEmpty() }
                val merged = entry.copy(
                    id = idToUse,
                    original = cleanOrig,
                    translation = cleanTrans,
                    gender = mergedGender,
                    note = mergedNote,
                )
                toWrite.add(GlossaryEntity.fromDomain(merged))
                existingMap[lower] = merged
            }
            if (toWrite.isNotEmpty()) {
                glossaryDao.upsertGlossaryList(toWrite)
            }
        }
    }

    fun deleteGlossary(entryId: String) {
        glossaryDao.deleteGlossary(entryId)
    }

    fun deleteChapterTermsForBook(bookId: String) {
        glossaryDao.deleteMetaLike("$CHAPTER_TERMS_KEY_PREFIX$bookId:%")
    }

    fun getChapterScopedTerms(bookId: String, chapterIndex: Int): List<GlossaryEntry> =
        decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(chapterTermsMetaKey(bookId, chapterIndex)))

    fun saveChapterScopedTerms(bookId: String, chapterIndex: Int, newTerms: List<GlossaryEntry>) {
        val validIncoming = newTerms.mapNotNull { t ->
            val orig = t.original.trim()
            val trans = t.translation.trim()
            if (orig.isEmpty() || trans.isEmpty()) {
                null
            } else {
                t.copy(bookId = bookId, original = orig, translation = trans, note = t.note.trim())
            }
        }
        if (validIncoming.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val merged = (validIncoming + current).distinctBy { it.original.lowercase() }
            glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(merged)))
        }
    }

    fun deleteChapterScopedTerm(bookId: String, chapterIndex: Int, original: String) {
        val cleanOrig = original.trim()
        if (cleanOrig.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                glossaryDao.deleteMeta(key)
            } else {
                glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(remaining)))
            }
        }
    }

    fun promoteChapterTermToBookGlossary(bookId: String, chapterIndex: Int, entry: GlossaryEntry) {
        val cleanOrig = entry.original.trim()
        val cleanTrans = entry.translation.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return
        val key = chapterTermsMetaKey(bookId, chapterIndex)
        roomDb.runInTransaction {
            val existing = glossaryDao.findGlossaryEntry(bookId, cleanOrig)?.toDomain()
            val idToUse = existing?.id ?: UUID.randomUUID().toString()
            val merged = GlossaryEntry(
                id = idToUse,
                bookId = bookId,
                original = cleanOrig,
                translation = cleanTrans,
                category = entry.category,
                gender = entry.gender ?: existing?.gender,
                note = entry.note.trim().ifBlank { existing?.note.orEmpty() },
                autoAdded = false,
            )
            glossaryDao.upsertGlossary(GlossaryEntity.fromDomain(merged))

            val current = decodeChapterTermsJson(bookId, glossaryDao.getMetaValue(key))
            val remaining = current.filterNot { it.original.equals(cleanOrig, ignoreCase = true) }
            if (remaining.isEmpty()) {
                glossaryDao.deleteMeta(key)
            } else {
                glossaryDao.upsertMeta(AppMetaEntity(key, encodeChapterTermsJson(remaining)))
            }
        }
    }

    fun getPreReadCache(bookId: String, chapterIndex: Int): ChapterPreReadResult? {
        val row = glossaryDao.getPreReadCache(bookId, chapterIndex) ?: return null
        return runCatching {
            val dtos = AppJson.lenient.decodeFromString<List<PreReadTermDto>>(row.termsJson)
            val terms = dtos.mapNotNull { item ->
                val orig = item.original.trim()
                val meaning = item.contextualMeaning.trim()
                if (orig.isEmpty() || meaning.isEmpty()) {
                    null
                } else {
                    val cat = runCatching {
                        GlossaryCategory.valueOf(item.category.uppercase())
                    }.getOrDefault(GlossaryCategory.IDIOM)
                    PreReadTermCandidate(
                        original = orig,
                        contextualMeaning = meaning,
                        literalTrap = item.literalTrap,
                        explanation = item.explanation,
                        category = cat,
                        sampleQuote = item.sampleQuote,
                    )
                }
            }
            ChapterPreReadResult(terms = terms, worldviewDelta = row.worldviewDelta)
        }.getOrNull()
    }

    fun savePreReadCache(bookId: String, chapterIndex: Int, result: ChapterPreReadResult) {
        savePreReadCacheBatch(bookId, mapOf(chapterIndex to result))
    }

    fun savePreReadCacheBatch(bookId: String, entries: Map<Int, ChapterPreReadResult>) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        val list = entries.map { (chapterIndex, result) ->
            val dtos = result.terms.map { t ->
                PreReadTermDto(
                    original = t.original,
                    contextualMeaning = t.contextualMeaning,
                    literalTrap = t.literalTrap,
                    explanation = t.explanation,
                    category = t.category.name,
                    sampleQuote = t.sampleQuote,
                )
            }
            ChapterPreReadEntity(
                bookId = bookId,
                chapterIndex = chapterIndex,
                termsJson = AppJson.compact.encodeToString(dtos),
                worldviewDelta = result.worldviewDelta,
                updatedAt = now,
            )
        }
        glossaryDao.upsertPreReadCacheList(list)
    }

    fun clearPreReadWorldviewDelta(bookId: String) {
        glossaryDao.clearPreReadWorldviewDelta(bookId)
    }
}
