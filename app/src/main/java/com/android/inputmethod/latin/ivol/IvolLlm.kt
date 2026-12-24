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

/**
 * IVOL: optional on-device translation model, Tencent Hy-MT2 1.8B (Q4_K_M) on llama.cpp.
 * Chosen and downloaded in the settings; until it is installed, ML Kit does the translation.
 * The model stays in memory after a translation and is unloaded after [IDLE_RELEASE_MS].
 */
object IvolLlm {
    private const val TAG = "IvolLlm"
    const val TITLE = "Hy-MT2 1.8B (Tencent)"
    const val SIZE = 1_133_080_448L
    private const val FILE = "Hy-MT2-1.8B-Q4_K_M.gguf"
    private const val SHA256 = "dc5f44fcf1fa496ee7ad725982c0c8c553a4de00259b53af84c4b89fb0c06699"
    private const val URL_MODEL = "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/resolve/" +
        "6c541cd9ceb0f6ae60efb2c29fb597a498203db1/$FILE"

    private const val PREF_ENGINE = "engine"
    private const val ENGINE_GOOGLE = "google"
    private const val ENGINE_HYMT2 = "hymt2"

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
    private var handle = 0L // worker only
    @Volatile private var libLoaded = false
    @Volatile private var generation = 0 // incremented on release: older jobs stop

    @Volatile var downloading = false
        private set
    @Volatile var downloadProgress = 0
        private set
    /** Settings screen refresh callback, main thread. */
    @JvmStatic var settingsListener: Runnable? = null

    private val idleRelease = Runnable { worker.execute { unload() } }

    // ---------------- choice ----------------

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("ivol_translate", Context.MODE_PRIVATE)

    fun isSelected(ctx: Context) = prefs(ctx).getString(PREF_ENGINE, ENGINE_GOOGLE) == ENGINE_HYMT2

    /** Use Hy-MT2 ([on]) or ML Kit. Choosing Hy-MT2 downloads it when it is missing. */
    fun select(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putString(PREF_ENGINE, if (on) ENGINE_HYMT2 else ENGINE_GOOGLE).apply()
        if (on && !isInstalled(ctx)) download(ctx)
        if (!on) release()
        notifyChanged()
    }

    /** True when a translation into [to] has to go through this model. */
    fun handles(ctx: Context, to: String) = to in LANGS && isSelected(ctx) && isInstalled(ctx)

    // ---------------- files ----------------

    private fun modelFile(ctx: Context) = File(ctx.filesDir, "hymt2/$FILE")
    private fun partFile(ctx: Context) = File(ctx.filesDir, "hymt2/$FILE.part")

    /** The final name appears only after the checksum was verified. */
    fun isInstalled(ctx: Context) = modelFile(ctx).exists()
    fun usedBytes(ctx: Context) = modelFile(ctx).length() + partFile(ctx).length()

    fun delete(ctx: Context) {
        if (downloading) { toast(ctx, "Модель сейчас скачивается: $downloadProgress%"); return }
        val app = ctx.applicationContext
        select(app, false)
        worker.execute {
            unload()
            modelFile(app).delete()
            partFile(app).delete()
            notifyChanged()
        }
    }

    fun download(ctx: Context) {
        if (downloading) return
        val app = ctx.applicationContext
        val need = SIZE - partFile(app).length() + 100_000_000
        if (app.filesDir.usableSpace < need) {
            toast(app, "Мало места для $TITLE: нужно ещё ${GigaAmVoice.mb(need)}")
            return
        }
        downloading = true
        downloadProgress = 0
        notifyChanged()
        Thread({
            var ok = false
            for (attempt in 1..DOWNLOAD_ATTEMPTS) {
                try {
                    fetch(app)
                    ok = true
                    break
                } catch (e: Throwable) {
                    Log.e(TAG, "download attempt $attempt failed", e)
                    if (attempt < DOWNLOAD_ATTEMPTS) SystemClock.sleep(3000L * attempt)
                }
            }
            downloading = false
            notifyChanged()
            toast(app, if (ok) "$TITLE скачана" else "Не удалось скачать $TITLE")
        }, "IvolLlmDownload").start()
    }

    private fun fetch(ctx: Context) {
        val part = partFile(ctx)
        part.parentFile!!.mkdirs()
        if (part.length() > SIZE) part.delete()
        var have = part.length()
        if (have < SIZE) {
            val conn = URL(URL_MODEL).openConnection() as HttpURLConnection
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
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            have += n
                            val p = (have * 100 / SIZE).toInt()
                            if (p != downloadProgress) { downloadProgress = p; notifyChanged() }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
        if (part.length() != SIZE) throw IOException("incomplete: ${part.length()} of $SIZE")
        if (sha256(part) != SHA256) { part.delete(); throw IOException("sha256 mismatch") }
        if (!part.renameTo(modelFile(ctx))) throw IOException("rename failed")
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
                ensureLoaded(app)
                nativeSetCancel(false)
                val t1 = SystemClock.elapsedRealtime()
                val out = StringBuilder()
                for (c in chunks(text)) {
                    if (g != generation) throw IOException("cancelled")
                    val core = c.trim()
                    if (core.isEmpty()) { out.append(c); continue }
                    out.append(c.takeWhile { it.isWhitespace() })
                    out.append(generate(core, LANGS.getValue(to)))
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
        if (libLoaded) nativeSetCancel(true)
        main.removeCallbacks(idleRelease)
        worker.execute { unload() }
    }

    private fun generate(text: String, lang: String): String {
        // Prompt from the model card in the model's chat format; the tokenizer adds the BOS token.
        val prompt = "<｜hy_User｜>Translate the following text into $lang. Note that you should " +
            "only output the translated result without any additional explanation:\n\n$text<｜hy_Assistant｜>"
        val bytes = nativeGenerate(handle, prompt.toByteArray(Charsets.UTF_8))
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

    private fun ensureLoaded(ctx: Context) {
        if (handle != 0L) return
        if (!libLoaded) { System.loadLibrary("ivol_llm"); libLoaded = true }
        handle = nativeLoad(modelFile(ctx).absolutePath, ctx.applicationInfo.nativeLibraryDir,
            THREADS, CTX_TOKENS)
        if (handle == 0L) throw IOException("model load failed")
    }

    private fun unload() {
        if (handle == 0L) return
        nativeFree(handle)
        handle = 0L
        Log.i(TAG, "model unloaded")
    }

    private fun notifyChanged() { main.post { settingsListener?.run() } }

    private fun toast(ctx: Context, text: String) {
        val app = ctx.applicationContext
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
    }

    @JvmStatic private external fun nativeLoad(path: String, libDir: String, threads: Int, ctxTokens: Int): Long
    @JvmStatic private external fun nativeGenerate(handle: Long, prompt: ByteArray): ByteArray?
    @JvmStatic private external fun nativeSetCancel(cancel: Boolean)
    @JvmStatic private external fun nativeFree(handle: Long)
}
