package com.veera.tamilplayer

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * API-key-free Tamil subtitle translation using Google ML Kit on-device models.
 * The first use downloads the required language model; later translations run on-device,
 * including offline. Calls are serialized to avoid duplicate model downloads and device load.
 */
object Translator {
    @Volatile var lastErr: String = ""
    @Volatile var src: String = "en"
    @Volatile var onNote: ((String) -> Unit)? = null

    const val BATCH_LINES = 12
    private const val BATCH_CHARS = 1400
    private const val TARGET = TranslateLanguage.TAMIL

    private val lock = Mutex()
    private val clients = HashMap<String, com.google.mlkit.nl.translate.Translator>()
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }

    private fun note(message: String) {
        try { onNote?.invoke(message) } catch (_: Exception) { }
    }

    private fun cleanLanguageTag(tag: String): String {
        val value = tag.trim().lowercase().replace('_', '-')
        return when (value) {
            "zh-cn", "zh-tw", "zh-hans", "zh-hant" -> "zh"
            "pt-br", "pt-pt" -> "pt"
            "iw" -> "he"
            else -> value
        }
    }

    private suspend fun resolveSource(text: String): String {
        val requested = cleanLanguageTag(src)
        if (requested != "auto" && requested != "und" && requested.isNotBlank()) {
            TranslateLanguage.fromLanguageTag(requested)?.let { return it }
        }
        note("மொழியைக் கண்டறிகிறது…")
        val detected = try { Tasks.await(languageIdentifier.identifyLanguage(text)) }
            catch (_: Exception) { "und" }
        return TranslateLanguage.fromLanguageTag(detected) ?: TranslateLanguage.ENGLISH
    }

    private fun clientFor(source: String): com.google.mlkit.nl.translate.Translator {
        val key = "$source->$TARGET"
        return clients.getOrPut(key) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(source)
                .setTargetLanguage(TARGET)
                .build()
            Translation.getClient(options)
        }
    }

    /** Translate each subtitle cue independently so timestamps and cue boundaries stay intact. */
    suspend fun translateBatch(lines: List<String>): List<String> = lock.withLock {
        if (lines.isEmpty()) return@withLock emptyList()
        val cleaned = lines.map { it.replace(Regex("\\s+"), " ").trim() }
        val sample = cleaned.filter { it.isNotBlank() }.take(5).joinToString(" ")
        if (sample.isBlank()) return@withLock lines.map { it }

        val source = resolveSource(sample)
        if (source == TARGET) return@withLock lines
        val translator = clientFor(source)

        note("முதல் முறை என்றால் மொழி மாடல் download ஆகும்…")
        try {
            // No API key. Model download is needed once per source language; afterwards it is local.
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { note("மொழி மாடல் தயார்") }
                .addOnFailureListener { }
                .let { com.google.android.gms.tasks.Tasks.await(it) }

            note("📱 Offline Tamil translation…")
            val output = ArrayList<String>(lines.size)
            for ((index, line) in lines.withIndex()) {
                if (line.isBlank()) {
                    output.add(line)
                } else {
                    output.add(Tasks.await(translator.translate(cleaned[index])).trim())
                }
            }
            lastErr = ""
            output
        } catch (e: Exception) {
            lastErr = e.cause?.message ?: e.message ?: "On-device translation failed"
            throw IOException(lastErr, e)
        }
    }

    fun close() {
        clients.values.forEach { try { it.close() } catch (_: Exception) { } }
        clients.clear()
    }

    /** Group cue indexes into modest batches for predictable memory and UI updates. */
    fun <T> chunk(items: List<T>, size: (T) -> Int): List<List<T>> {
        val out = ArrayList<List<T>>()
        var current = ArrayList<T>()
        var chars = 0
        for (item in items) {
            val count = size(item)
            if (current.isNotEmpty() && (current.size >= BATCH_LINES || chars + count > BATCH_CHARS)) {
                out.add(current)
                current = ArrayList()
                chars = 0
            }
            current.add(item)
            chars += count
        }
        if (current.isNotEmpty()) out.add(current)
        return out
    }
}
