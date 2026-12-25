package com.fanqie.media.crowd
import java.io.File
import org.json.JSONObject
class CrowdQueue(private val file: File, private val maxSamples: Int = MAX_SAMPLES) {
    private val lock = Any()
    private var loaded = false
    private val samples = ArrayList<CrowdSample>()
    fun record(sourceId: String, ok: Boolean, measuredMs: Long, tsSec: Long): CrowdSample? {
        if (sourceId.isBlank()) return null
        val sample = CrowdSample(sourceId = sourceId, latencyMs = CrowdSamplePolicy.latencyFor(ok, measuredMs), ts = tsSec, ok = ok)
        synchronized(lock) {
            ensureLoaded()
            samples += sample
            while (samples.size > maxSamples) samples.removeAt(0)
            persistLocked()
        }
        return sample
    }
    fun size(): Int = synchronized(lock) { ensureLoaded(); samples.size }
    fun peek(limit: Int): List<CrowdSample> = synchronized(lock) { ensureLoaded(); if (limit <= 0) emptyList() else samples.take(limit) }
    fun ack(count: Int): Int = synchronized(lock) {
        ensureLoaded()
        val drop = count.coerceIn(0, samples.size)
        if (drop > 0) { samples.subList(0, drop).clear(); persistLocked() }
        drop
    }
    fun snapshot(): List<CrowdSample> = synchronized(lock) { ensureLoaded(); samples.toList() }
    fun clear() = synchronized(lock) {
        ensureLoaded()
        samples.clear()
        persistLocked()
    }
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val text = runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line -> parseLine(line)?.let(samples::add)
            }
        while (samples.size > maxSamples) samples.removeAt(0)
    }
    private fun parseLine(line: String): CrowdSample? = runCatching {
        val json = JSONObject(line)
        val sourceId = json.optString("sourceId").trim()
        val latency = json.optLong("latencyMs", -1L)
        val ts = json.optLong("ts", -1L)
        if (sourceId.isEmpty() || sourceId.length > MAX_SOURCE_ID_LEN) return null
        if (latency !in CrowdSamplePolicy.MIN_LATENCY_MS..CrowdSamplePolicy.MAX_LATENCY_MS) { return null }
        if (ts <= 0L) return null
        CrowdSample(sourceId, latency, ts)
    }.getOrNull()
    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(samples.joinToString("\n", postfix = if (samples.isEmpty()) "" else "\n") { sample -> JSONObject().put("sourceId", sample.sourceId)
                    .put("latencyMs", sample.latencyMs).put("ts", sample.ts).toString()
            })
            if (!temp.renameTo(file)) { file.writeText(temp.readText()); temp.delete() }
        }
    }
    companion object { const val MAX_SAMPLES = 500; const val MAX_SOURCE_ID_LEN = 128 }
}
