package com.allmeyn.player.dsp

import com.allmeyn.player.library.SongHistory
import java.io.File

// Pure Kotlin (no Android): also compiled into the Windows app (desktop/build.gradle.kts, sharedSources).

/**
 * What each output remembers besides its EQ ([OutputEqStore]), in `output_engines.txt`:
 * - the Restoration Engine's settings, if the user switched that on ([enabled], off by default): the
 *   engine's switch and stages, auto settings, Volume, limiter, crossfeed and low-volume listening.
 *   A new output starts with the settings in use when it appears;
 * - the volume music usually plays at there ([usualDb]), which low-volume listening counts from;
 * - its loudness boost ([boost]), whether or not [enabled]. On lines of its own, which older versions skip.
 * Thread-safe; written at once (small, and only when something changed).
 */
class OutputEngineStore(private val file: File) {
    private class Saved(val label: String, val engine: DspParams?, val usualDb: Float?)

    private var loaded = false
    private var on = false
    private val saved = LinkedHashMap<String, Saved>()
    private val boosts = LinkedHashMap<String, Int>()

    val enabled: Boolean get() = synchronized(this) { load(); on }

    /** On: [current] keeps [p] from now. Off: one set of settings for every output again (what was remembered is kept). */
    fun setEnabled(value: Boolean, current: OutputId?, p: DspParams): Unit = synchronized(this) {
        load()
        if (on == value) return
        on = value
        if (value && current != null) put(current, enginePart(p), saved[current.key]?.usualDb)
        write()
    }

    /** The output [id] is in use with [p] (only written when it changed). */
    fun remember(id: OutputId, p: DspParams) {
        synchronized(this) {
            load()
            val e = enginePart(p)
            if (!on || saved[id.key]?.engine == e) return
            put(id, e, saved[id.key]?.usualDb)
            write()
        }
    }

    /** The music now goes to [id]: [p] with that output's boost, and its settings, if it has some and that's switched on. */
    fun switchTo(id: OutputId, now: DspParams): DspParams {
        synchronized(this) {
            load()
            val p = now.copy(boost = boosts[id.key] ?: 0)
            if (!on) return p
            val e = saved[id.key]?.engine
            if (e == null) { remember(id, p); return p }
            return withPart(p, e).sanitized()
        }
    }

    fun usualDb(key: String): Float? = synchronized(this) { load(); saved[key]?.usualDb }

    fun setUsualDb(id: OutputId, db: Float) = synchronized(this) {
        load()
        put(id, saved[id.key]?.engine, db)
        write()
    }

    fun boost(key: String): Int = synchronized(this) { load(); boosts[key] ?: 0 }

    fun setBoost(id: OutputId, level: Int): Unit = synchronized(this) {
        load()
        if ((boosts[id.key] ?: 0) == level) return
        if (level > 0) boosts[id.key] = level else boosts.remove(id.key)
        write()
    }

    private fun put(id: OutputId, engine: DspParams?, usualDb: Float?) { saved[id.key] = Saved(id.label, engine, usualDb) }

    private fun load() {
        if (loaded) return
        loaded = true
        parse(try { file.takeIf { it.isFile }?.readText() } catch (e: Exception) { null } ?: return)
    }

    private fun parse(text: String) {
        val lines = text.replace("\r", "").split('\n')
        if (lines.first() != HEADER) return
        on = "enabled" in lines
        for (line in lines.drop(1)) {
            val f = line.split('\t')
            if (f.size == 3 && f[0] == BOOST) {  // (as the usual volume: one chosen here stays)
                val level = f[2].toIntOrNull()?.takeIf { it in 1..BOOST_LEVELS.lastIndex }
                if (level != null) boosts.putIfAbsent(SongHistory.unescape(f[1]), level)
                continue
            }
            if (f.size != 4) continue
            val key = SongHistory.unescape(f[0])
            // (a usual volume known here stays: it's this device's own)
            val usual = saved[key]?.usualDb ?: f[2].toFloatOrNull()?.takeIf { it.isFinite() }
            saved[key] = Saved(SongHistory.unescape(f[1]), decode(f[3]) ?: saved[key]?.engine, usual)
        }
    }

    /** Everything remembered, as the file holds it (settings export). */
    fun exportText(): String = synchronized(this) { load(); text() }

    /** Settings import: [text]'s outputs replace the same outputs here (others are kept); its on/off too. */
    fun importText(text: String) = synchronized(this) { load(); parse(text); write() }

    private fun text() = buildString {
        append(HEADER).append('\n')
        if (on) append("enabled\n")
        for ((k, s) in saved) {
            append(SongHistory.escape(k)).append('\t').append(SongHistory.escape(s.label)).append('\t')
            append(s.usualDb ?: "-").append('\t').append(s.engine?.let(::encode) ?: "-").append('\n')
        }
        for ((k, level) in boosts) append(BOOST).append('\t').append(SongHistory.escape(k)).append('\t').append(level).append('\n')
    }

    private fun write() {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }  // (Windows won't rename over a file)
        } catch (e: Exception) {
            System.err.println("All-Meyn: couldn't save ${file.name}: $e")
        }
    }

    companion object {
        const val HEADER = "allmeyn-output-engines\t1"
        private const val BOOST = "boost"

        /** [p]'s settings an output remembers; everything else at its default, so they compare. */
        internal fun enginePart(p: DspParams): DspParams = withPart(DspParams(), p)

        internal fun withPart(p: DspParams, e: DspParams): DspParams = p.withEngine(e).copy(
            enabled = e.enabled, autoPerSong = e.autoPerSong, volumeDb = e.volumeDb, limiterOn = e.limiterOn,
            crossfeed = e.crossfeed, lowVolumeOn = e.lowVolumeOn, lowVolumePercent = e.lowVolumePercent,
        )

        internal fun encode(e: DspParams): String = SongSettings.toLine("x", e).substringAfter('\t') +
            ";enabled=${e.enabled};autoPerSong=${e.autoPerSong};volumeDb=${e.volumeDb};limiterOn=${e.limiterOn};crossfeed=${e.crossfeed}" +
            ";lowVolumeOn=${e.lowVolumeOn};lowVolumePercent=${e.lowVolumePercent}"

        /** Null if there's nothing saved; values an older version didn't know are the defaults. */
        internal fun decode(s: String): DspParams? {
            val stages = SongSettings.fromLine("x\t$s")?.second ?: return null
            val m = s.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val d = DspParams()
            fun b(k: String, v: Boolean) = m[k]?.toBooleanStrictOrNull() ?: v
            fun f(k: String, v: Float) = m[k]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: v
            return enginePart(
                stages.copy(
                    enabled = b("enabled", d.enabled), autoPerSong = b("autoPerSong", d.autoPerSong), volumeDb = f("volumeDb", d.volumeDb),
                    limiterOn = b("limiterOn", d.limiterOn), crossfeed = m["crossfeed"]?.toIntOrNull() ?: d.crossfeed,
                    lowVolumeOn = b("lowVolumeOn", d.lowVolumeOn), lowVolumePercent = f("lowVolumePercent", d.lowVolumePercent),
                ).sanitized(),
            )
        }
    }
}
