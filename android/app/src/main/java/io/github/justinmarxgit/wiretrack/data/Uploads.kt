package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Photos and videos waiting to reach the server. They run in the app's own scope, so leaving a
 * screen doesn't stop them, one at a time so a weak signal isn't split between files. Photos are
 * shrunk on the phone first (long side 2560 px), which makes uploads on site much faster.
 * (The offline milestone moves this queue to disk so it survives the app being closed.)
 */
class Uploads(private val context: Context, private val api: Api) {
    data class Item(
        val id: String,
        /** The ticket or inventory item it belongs to (screens show their own uploads) */
        val ticketId: String,
        /** Where it's sent: /api/tickets/{id}/media or /api/items/{id}/media */
        val target: String,
        val uri: Uri,
        val video: Boolean,
        val progress: Float = 0f,
        val error: String? = null,
        val done: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    /** Bumped when an upload finishes, so open ticket screens reload. */
    private val _finished = MutableStateFlow(0)
    val finished: StateFlow<Int> = _finished.asStateFlow()

    fun add(ticketId: String, uri: Uri, video: Boolean) = add(ticketId, "/api/tickets/$ticketId/media", uri, video)

    fun addToItem(itemId: String, uri: Uri, video: Boolean) = add(itemId, "/api/items/$itemId/media", uri, video)

    private fun add(ownerId: String, target: String, uri: Uri, video: Boolean) {
        val item = Item(UUID.randomUUID().toString(), ownerId, target, uri, video)
        _items.update { it + item }
        run(item)
    }

    fun retry(id: String) {
        val item = _items.value.firstOrNull { it.id == id } ?: return
        set(id) { it.copy(error = null, progress = 0f) }
        run(item)
    }

    /** Back online: everything that failed goes again. */
    fun retryFailed() = _items.value.filter { it.error != null }.forEach { retry(it.id) }

    fun dismiss(id: String) = _items.update { list -> list.filterNot { it.id == id } }

    private fun set(id: String, change: (Item) -> Item) =
        _items.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun run(item: Item) = scope.launch {
        lock.withLock {
            val work = File(context.cacheDir, "upload").apply { mkdirs() }
            val main = File(work, "${item.id}.${if (item.video) "mp4" else "jpg"}")
            val thumb = File(work, "${item.id}-thumb.jpg")
            try {
                val fields = mutableMapOf<String, String>()
                val type: String
                if (item.video) {
                    copy(item.uri, main)
                    type = context.contentResolver.getType(item.uri) ?: "video/mp4"
                    videoDetails(main, thumb, fields)
                } else {
                    shrinkPhoto(item.uri, main, thumb, fields)
                    type = "image/jpeg"
                }
                api.uploadMedia(item.target, item.id, main, type, thumb.takeIf { it.exists() }, fields) { p ->
                    set(item.id) { it.copy(progress = p) }
                }
                set(item.id) { it.copy(done = true, progress = 1f) }
                _finished.update { it + 1 }
                _items.update { list -> list.filterNot { it.id == item.id } }
            } catch (e: Exception) {
                set(item.id) { it.copy(error = e.friendly()) }
            } finally {
                main.delete()
                thumb.delete()
            }
        }
    }

    private fun copy(uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Can't read that file." }
            dest.outputStream().use { input.copyTo(it) }
        }
    }

    private fun shrinkPhoto(uri: Uri, dest: File, thumb: File, fields: MutableMap<String, String>) {
        val original = File(dest.parentFile, dest.name + ".orig")
        try {
            copy(uri, original)
            val exif = ExifInterface(original)
            exif.dateTimeOriginal()?.let { fields["taken_at"] = it }
            exif.latLong?.let { fields["latitude"] = it[0].toString(); fields["longitude"] = it[1].toString() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(original.path, bounds)
            // Long, narrow pictures (PDF snips, screenshots) keep more pixels, or their text can't be read
            val tall = maxOf(bounds.outWidth, bounds.outHeight) > 2 * minOf(bounds.outWidth, bounds.outHeight)
            val side = if (tall) tallSide(bounds.outWidth, bounds.outHeight) else MAX_SIDE
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
            val decoded = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalStateException("That photo can't be read.")
            val upright = rotate(decoded, exif.rotationDegrees)
            val big = scaleDown(upright, side)
            dest.outputStream().use { big.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            thumb.outputStream().use { scaleDown(big, THUMB_SIDE).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } finally {
            original.delete()
        }
    }

    private fun videoDetails(file: File, thumb: File, fields: MutableMap<String, String>) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.let { fields["duration_ms"] = it }
            r.getFrameAtTime(0)?.let { frame ->
                thumb.outputStream().use { scaleDown(frame, THUMB_SIDE).compress(Bitmap.CompressFormat.JPEG, 80, it) }
            }
        } catch (e: Exception) {
            // No thumbnail; the video still uploads
        } finally {
            r.release()
        }
    }

    private fun rotate(b: Bitmap, degrees: Int): Bitmap =
        if (degrees == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

    /** The long side that keeps a tall picture within TALL_PIXELS (and TALL_SIDE). */
    private fun tallSide(w: Int, h: Int): Int {
        val longest = maxOf(w, h).toDouble(); val shortest = minOf(w, h).coerceAtLeast(1).toDouble()
        return minOf(Math.sqrt(TALL_PIXELS * longest / shortest), TALL_SIDE.toDouble()).toInt().coerceAtLeast(MAX_SIDE)
    }

    private fun scaleDown(b: Bitmap, side: Int): Bitmap {
        val longest = maxOf(b.width, b.height)
        if (longest <= side) return b
        val f = side.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
    }

    private fun ExifInterface.dateTimeOriginal(): String? {
        val raw = getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: return null
        return try {
            val parsed = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw) ?: return null
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(parsed)
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        const val MAX_SIDE = 2560
        const val TALL_PIXELS = 12_000_000.0
        const val TALL_SIDE = 16_000
        const val THUMB_SIDE = 480
    }
}
