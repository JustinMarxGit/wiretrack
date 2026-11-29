package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.justinmarxgit.wiretrack.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub releases for a newer WireTrack app and installs it through Android's installer
 * (which only accepts it when it's signed with the same key). Test builds are GitHub
 * pre-releases; people on a test build are offered newer test builds too.
 */
class AppUpdates(private val context: Context) {
    @Serializable
    data class Asset(val name: String, @SerialName("browser_download_url") val url: String, val size: Long = 0)

    @Serializable
    data class Release(
        @SerialName("tag_name") val tag: String,
        val name: String = "",
        val body: String = "",
        val prerelease: Boolean = false,
        val draft: Boolean = false,
        val assets: List<Asset> = emptyList(),
    ) {
        val apk get() = assets.firstOrNull { it.name.endsWith(".apk") }
        val versionCode get() = versionCodeOf(tag)
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)

    val enabled get() = BuildConfig.SELF_UPDATE

    var includeTestBuilds: Boolean
        get() = prefs.getBoolean("test_builds", BuildConfig.VERSION_NAME.contains("alpha") || BuildConfig.VERSION_NAME.contains("beta"))
        set(value) = prefs.edit().putBoolean("test_builds", value).apply()

    /** A newer release with an APK, or null when this is the newest. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://api.github.com/repos/${BuildConfig.REPO}/releases?per_page=20")
            .header("Accept", "application/vnd.github+json").build()
        val releases = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("GitHub answered ${r.code}.")
            json.decodeFromString<List<Release>>(r.body.string())
        }
        prefs.edit().putLong("checked_at", System.currentTimeMillis()).apply()
        releases.filter { !it.draft && it.apk != null && (includeTestBuilds || !it.prerelease) }
            .maxByOrNull { it.versionCode }
            ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
    }

    val checkedAt get() = prefs.getLong("checked_at", 0)

    /** Downloads the APK, then opens Android's install screen. */
    suspend fun install(release: Release, progress: (Float) -> Unit) {
        val apk = release.apk ?: throw IllegalStateException("That release has no app file.")
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val out = File(dir, apk.name)
            http.newCall(Request.Builder().url(apk.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("The download failed (${r.code}).")
                val total = r.body.contentLength().takeIf { it > 0 } ?: apk.size.coerceAtLeast(1)
                var done = 0L
                r.body.byteStream().use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            progress(done.toFloat() / total)
                        }
                    }
                }
            }
            out
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    companion object {
        /** "v0.2.0-alpha2" → 200002, "v0.2.0" → 200099, "v1.0.0-beta3" → 10000003. Matches build.gradle.kts. */
        fun versionCodeOf(tag: String): Int {
            val m = Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-(?:alpha|beta|rc)(\d+))?""").find(tag) ?: return 0
            val (major, minor, patch, build) = m.destructured
            return major.toInt() * 10_000_000 + minor.toInt() * 100_000 + patch.toInt() * 1_000 + (build.toIntOrNull() ?: 99)
        }
    }
}
