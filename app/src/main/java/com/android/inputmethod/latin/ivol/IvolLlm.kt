package com.android.inputmethod.latin.ivol

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Native side of one model build; each implementation has its own library. */
internal interface LlmBridge {
    val lib: String
    fun nativeLoad(path: String, libDir: String, threads: Int, ctxTokens: Int): Long
    fun nativeGenerate(handle: Long, prompt: ByteArray): ByteArray?
    fun nativeSetCancel(cancel: Boolean)
    fun nativeFree(handle: Long)
}

/** Official llama.cpp. */
internal object LlmFull : LlmBridge {
    override val lib = "ivol_llm"
    external override fun nativeLoad(path: String, libDir: String, threads: Int, ctxTokens: Int): Long
    external override fun nativeGenerate(handle: Long, prompt: ByteArray): ByteArray?
    external override fun nativeSetCancel(cancel: Boolean)
    external override fun nativeFree(handle: Long)
}

/** llama.cpp with the 2-bit kernels of PR #19357. */
internal object LlmLight : LlmBridge {
    override val lib = "ivol_llm_light"
    external override fun nativeLoad(path: String, libDir: String, threads: Int, ctxTokens: Int): Long
    external override fun nativeGenerate(handle: Long, prompt: ByteArray): ByteArray?
    external override fun nativeSetCancel(cancel: Boolean)
    external override fun nativeFree(handle: Long)
}

/**
 * IVOL: optional on-device translation model, Tencent Hy-MT2 1.8B on llama.cpp, in two builds:
 * full (Q4_K_M) and light (2-bit, for weaker phones). Only one build is kept on the phone:
 * choosing one deletes the other. Until the chosen one is installed, ML Kit does the translation.
 * The model stays in memory after a translation and is unloaded after [IDLE_RELEASE_MS].
 */
object IvolLlm {
    private const val TAG = "IvolLlm"

    class Model internal constructor(
        val id: String, val title: String, val info: String,
        val size: Long, internal val file: String, internal val sha256: String,
        internal val url: String, internal val bridge: LlmBridge,
    )

    @JvmField val MODELS = listOf(
        Model("hymt2", "Hy-MT2 1.8B", "Самая точная · ~1,2 ГБ памяти",
            1_133_080_448L, "Hy-MT2-1.8B-Q4_K_M.gguf",
            "dc5f44fcf1fa496ee7ad725982c0c8c553a4de00259b53af84c4b89fb0c06699",
            "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/resolve/6c541cd9ceb0f6ae60efb2c29fb597a498203db1/",
            LlmFull),
        Model("hymt2_light", "Hy-MT2 1.8B Lite", "Для телефонов послабее · ~0,7 ГБ памяти",
            600_534_880L, "Hy-MT2-1.8B-2Bit.gguf",
            "dcc33bbae9b28d923c8c76a64f6157840841d26f8774f3dfd770d5fabeeb1cd7",
            "https://huggingface.co/tencent/Hy-MT2-1.8B-2Bit-GGUF/resolve/10cc66c60cb75a65f7aae63990db318fdcad9ca0/",
            LlmLight),
    )

    private const val PREF_ENGINE = "engine"
    private const val ENGINE_GOOGLE = "google"

    private const val THREADS = 4
    private const val CTX_TOKENS = 4096
    private const val CHUNK_CHARS = 2000
    private const val IDLE_RELEASE_MS = 10 * 60 * 1000L
    private const val DOWNLOAD_ATTEMPTS = 5

    /** Languages of the model (ML Kit code -> English name for the prompt). */
    private val LANGS = mapOf(
        "ar" to "Arabic", "bn" to "Bengali", "cs" to "Czech", "de" to "German", "en" to "English",
        "es" to "Spanish", "fa" to "Persian", "fr" to "French", "gu" to "Gujarati", "he" to "Hebrew",
        "hi" to "Hindi", "id" to "Indonesian", "it" to "Italian", "ja" to "Japanese", "ko" to "Korean",
        "mr" to "Marathi", "ms" to "Malay", "nl" to "Dutch", "pl" to "Polish", "pt" to "Portuguese",
        "ru" to "Russian", "ta" to "Tamil", "te" to "Telugu", "th" to "Thai", "tl" to "Filipino",
        "tr" to "Turkish", "uk" to "Ukrainian", "ur" to "Urdu", "vi" to "Vietnamese", "zh" to "Chinese",
    )

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "IvolLlmWorker") }
    private val downloader = Executors.newSingleThreadExecutor { Thread(it, "IvolLlmDownload") }
    private var handle = 0L // worker only
    private var loaded: Model? = null // worker only: model of [handle]
    private val libs = java.util.concurrent.CopyOnWriteArraySet<LlmBridge>() // loaded libraries
    @Volatile private var generation = 0 // incremented on release: older jobs stop

    /** Model being downloaded now, null if none. */
    @Volatile var downloadingId: String? = null
        private set
    @Volatile private var downloadToken = 0 // incremented when a download is started or replaced
    @Volatile var downloadProgress = 0
        private set
    /** Settings screen refresh callback, main thread. */
    @JvmStatic var settingsListener: Runnable? = null

    private val idleRelease = Runnable { worker.execute { unload() } }

    // ---------------- choice ----------------

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("ivol_translate", Context.MODE_PRIVATE)

    /** Chosen model, or null when ML Kit translates. */
    fun selected(ctx: Context): Model? {
        val id = prefs(ctx).getString(PREF_ENGINE, ENGINE_GOOGLE)
        return MODELS.firstOrNull { it.id == id }
    }

    /** The light build is compiled for CPUs with the dot product instructions (ARMv8.2+). */
    private val hasDotProd by lazy {
        runCatching { File("/proc/cpuinfo").readText().contains("asimddp") }.getOrDefault(false)
    }
    fun isSupported(m: Model) = m.bridge !== LlmLight || hasDotProd

    /** Use [m], or ML Kit when null. Choosing a model downloads it and deletes the other one. */
    fun select(ctx: Context, m: Model?) {
        val app = ctx.applicationContext
        if (selected(app) != m) release()
        prefs(app).edit().putString(PREF_ENGINE, m?.id ?: ENGINE_GOOGLE).apply()
        if (m != null) {
            MODELS.filter { it !== m }.forEach { removeFiles(app, it) }
            if (!isInstalled(app, m)) download(app, m)
        }
        notifyChanged()
    }

    /** True when a translation into [to] has to go through the chosen model. */
    fun handles(ctx: Context, to: String): Boolean {
        val m = selected(ctx) ?: return false
        return to in LANGS && isSupported(m) && isInstalled(ctx, m)
    }

    // ---------------- files ----------------

    private fun modelFile(ctx: Context, m: Model) = File(ctx.filesDir, "hymt2/${m.file}")
    private fun partFile(ctx: Context, m: Model) = File(ctx.filesDir, "hymt2/${m.file}.part")

    /** The final name appears only after the checksum was verified. */
    fun isInstalled(ctx: Context, m: Model) = modelFile(ctx, m).exists()
    fun usedBytes(ctx: Context, m: Model) = modelFile(ctx, m).length() + partFile(ctx, m).length()

    /** Delete [m] on the user's request; ML Kit translates if it was the chosen one. */
    fun delete(ctx: Context, m: Model) {
        val app = ctx.applicationContext
        if (selected(app) == m) select(app, null)
        removeFiles(app, m)
    }

    /** Stops the download of [m] and deletes its files, after the jobs that still use them. */
    private fun removeFiles(app: Context, m: Model) {
        if (downloadingId == m.id) { downloadToken++; downloadingId = null }
        downloader.execute {
            partFile(app, m).delete()
            worker.execute {
                // Chosen again in the meantime: the file is needed.
                if (selected(app) != m) {
                    if (loaded == m) unload()
                    modelFile(app, m).delete()
                }
                notifyChanged()
            }
        }
    }

    private fun download(app: Context, m: Model) {
        if (downloadingId == m.id) return
        // The other model is being deleted, its space becomes free.
        val freed = MODELS.filter { it !== m }.sumOf { usedBytes(app, it) }
        val need = m.size - partFile(app, m).length() + 100_000_000
        if (app.filesDir.usableSpace + freed < need) {
            toast(app, "Мало места для ${m.title}: нужно ${GigaAmVoice.mb(need)}")
            return
        }
        val token = ++downloadToken
        downloadingId = m.id
        downloadProgress = 0
        notifyChanged()
        downloader.execute {
            var ok = false
            for (attempt in 1..DOWNLOAD_ATTEMPTS) {
                if (token != downloadToken) break
                try {
                    fetch(app, m, token)
                    ok = true
                    break
                } catch (e: Throwable) {
                    Log.e(TAG, "download attempt $attempt failed", e)
                    if (attempt < DOWNLOAD_ATTEMPTS && token == downloadToken) SystemClock.sleep(3000L * attempt)
                }
            }
            if (token == downloadToken) {
                downloadingId = null
                toast(app, if (ok) "${m.title} скачана" else "Не удалось скачать ${m.title}")
            }
            notifyChanged()
        }
    }

    private fun fetch(ctx: Context, m: Model, token: Int) {
        if (isInstalled(ctx, m)) return
        val part = partFile(ctx, m)
        part.parentFile!!.mkdirs()
        if (part.length() > m.size) part.delete()
        var have = part.length()
        if (have < m.size) {
            val conn = URL(m.url + m.file).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            try {
                val code = conn.responseCode
                if (code == 200) have = 0 else if (code != 206) throw IOException("HTTP $code")
                conn.inputStream.use { input ->
                    FileOutputStream(part, have > 0).use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            if (token != downloadToken) throw IOException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            have += n
                            val p = (have * 100 / m.size).toInt()
                            if (p != downloadProgress && token == downloadToken) { downloadProgress = p; notifyChanged() }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
        if (part.length() != m.size) throw IOException("incomplete: ${part.length()} of ${m.size}")
        if (sha256(part) != m.sha256) { part.delete(); throw IOException("sha256 mismatch") }
        if (!part.renameTo(modelFile(ctx, m))) throw IOException("rename failed")
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 17)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---------------- translation ----------------

    /** Translates [text] into [to]; [done] gets the result or null on failure, on the main thread. */
    fun translate(ctx: Context, text: String, to: String, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        val g = generation
        main.removeCallbacks(idleRelease)
        worker.execute {
            val t0 = SystemClock.elapsedRealtime()
            val result = try {
                val bridge = ensureLoaded(app)
                bridge.nativeSetCancel(false)
                val t1 = SystemClock.elapsedRealtime()
                val out = StringBuilder()
                for (c in chunks(text)) {
                    if (g != generation) throw IOException("cancelled")
                    val core = c.trim()
                    if (core.isEmpty()) { out.append(c); continue }
                    out.append(c.takeWhile { it.isWhitespace() })
                    out.append(generate(bridge, core, LANGS.getValue(to)))
                    out.append(c.takeLastWhile { it.isWhitespace() })
                }
                Log.i(TAG, "${text.length} chars -> $to: load ${t1 - t0} ms, " +
                    "translate ${SystemClock.elapsedRealtime() - t1} ms")
                out.toString()
            } catch (e: Throwable) {
                Log.e(TAG, "translate failed", e)
                null
            }
            main.post {
                main.removeCallbacks(idleRelease)
                main.postDelayed(idleRelease, IDLE_RELEASE_MS)
                done(result)
            }
        }
    }

    /** Stop the current translation and free the memory. */
    @JvmStatic fun release() {
        generation++
        libs.forEach { it.nativeSetCancel(true) }
        main.removeCallbacks(idleRelease)
        worker.execute { unload() }
    }

    private fun generate(bridge: LlmBridge, text: String, lang: String): String {
        // Prompt from the model card in the model's chat format; the tokenizer adds the BOS token.
        val prompt = "<｜hy_User｜>Translate the following text into $lang. Note that you should " +
            "only output the translated result without any additional explanation:\n\n$text<｜hy_Assistant｜>"
        val bytes = bridge.nativeGenerate(handle, prompt.toByteArray(Charsets.UTF_8))
            ?: throw IOException("generation failed")
        return String(bytes, Charsets.UTF_8).trim().ifEmpty { throw IOException("empty result") }
    }

    /** Long text goes in parts, cut at a line end, else a sentence end, else a space. */
    private fun chunks(text: String): List<String> {
        val out = ArrayList<String>()
        var pos = 0
        while (pos < text.length) {
            var end = minOf(pos + CHUNK_CHARS, text.length)
            if (end < text.length) {
                val min = pos + CHUNK_CHARS / 2
                val cut = listOf("\n", ". ", " ").firstNotNullOfOrNull { sep ->
                    text.lastIndexOf(sep, end - sep.length).takeIf { it >= min }?.plus(sep.length)
                }
                if (cut != null) end = cut else if (text[end - 1].isHighSurrogate()) end--
            }
            out.add(text.substring(pos, end))
            pos = end
        }
        return out
    }

    private fun ensureLoaded(ctx: Context): LlmBridge {
        val m = selected(ctx) ?: throw IOException("no model chosen")
        if (loaded == m) return m.bridge
        unload()
        if (libs.none { it === m.bridge }) { System.loadLibrary(m.bridge.lib); libs.add(m.bridge) }
        handle = m.bridge.nativeLoad(modelFile(ctx, m).absolutePath, ctx.applicationInfo.nativeLibraryDir,
            THREADS, CTX_TOKENS)
        if (handle == 0L) throw IOException("model load failed")
        loaded = m
        return m.bridge
    }

    private fun unload() {
        val m = loaded ?: return
        m.bridge.nativeFree(handle)
        handle = 0L
        loaded = null
        Log.i(TAG, "${m.id} unloaded")
    }

    private fun notifyChanged() { main.post { settingsListener?.run() } }

    private fun toast(ctx: Context, text: String) {
        val app = ctx.applicationContext
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
    }
}
