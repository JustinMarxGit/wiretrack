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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Photos and videos waiting to reach the server. They run in the app's own scope, so leaving a
 * screen doesn't stop them, one at a time so a weak signal isn't split between files. Photos are
 * shrunk on the phone first (long side 2560 px), which makes uploads on site much faster.
 *
 * The queue is kept on disk: each picked file is copied into the app's own storage straight away (a gallery pick
 * can't be read again once the app is closed), and the list is saved. If Android closes the app, UploadWorker
 * finishes them in the background; opening the app again carries on too.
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
        /** The copy in the app's own storage (null while it's being made) */
        val src: String? = null,
        val mime: String? = null,
        /** The server won't take it (not a photo, the ticket is gone): only sent again when asked to */
        val refused: Boolean = false,
        val account: String? = null,
    )

    @Serializable
    private data class Saved(val id: String, val owner: String, val target: String, val src: String, val video: Boolean,
                             val mime: String? = null, val error: String? = null, val refused: Boolean = false,
                             val account: String? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val dir = File(context.filesDir, "uploads").apply { mkdirs() }
    private val saved = File(dir, "queue.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    /** Bumped when an upload finishes, so open ticket screens reload. */
    private val _finished = MutableStateFlow(0)
    val finished: StateFlow<Int> = _finished.asStateFlow()

    /** Files of someone who was signed in here before: kept for them, not shown, not sent. */
    private var held: List<Item> = emptyList()

    init {
        resume()
    }

    /** Carries on with what was still waiting: when the app was last closed, or when this person's session ended. */
    @Synchronized
    fun resume() {
        val account = api.account
        val restored = runCatching { json.decodeFromString<List<Saved>>(saved.readText()) }.getOrDefault(emptyList())
            .filter { File(it.src).exists() }
            .map { Item(it.id, it.owner, it.target, Uri.fromFile(File(it.src)), it.video, error = it.error, src = it.src,
                mime = it.mime, refused = it.refused, account = it.account ?: account) }
        val (mine, others) = restored.partition { it.account == null || it.account == account }
        held = others
        val known = _items.value.map { it.id }.toSet()
        _items.update { list ->
            list.map { it.copy(account = it.account ?: account) }.filter { it.account == null || it.account == account } +
                mine.filter { it.id !in known }
        }
        if (account == null) return
        save()  // photos from before 0.14 now say whose they are
        val waiting = _items.value.filter { it.src != null && !it.refused }
        waiting.forEach { run(it) }
        if (waiting.isNotEmpty()) UploadWorker.start(context)
    }

    fun add(ticketId: String, uri: Uri, video: Boolean) = add(ticketId, "/api/tickets/$ticketId/media", uri, video)

    fun addToItem(itemId: String, uri: Uri, video: Boolean) = add(itemId, "/api/items/$itemId/media", uri, video)

    private fun add(ownerId: String, target: String, uri: Uri, video: Boolean) {
        val item = Item(UUID.randomUUID().toString(), ownerId, target, uri, video, account = api.account)
        _items.update { it + item }
        scope.launch {
            // Copied now, while the app may still read it
            try {
                val mime = context.contentResolver.getType(uri)
                val src = File(dir, "${item.id}.src")
                copy(uri, src)
                set(item.id) { it.copy(uri = Uri.fromFile(src), src = src.path, mime = mime) }
                save()
                UploadWorker.start(context)
                _items.value.firstOrNull { it.id == item.id }?.let { run(it) }
            } catch (e: Exception) {
                set(item.id) { it.copy(error = e.friendly()) }
            }
        }
    }

    fun retry(id: String) {
        val item = _items.value.firstOrNull { it.id == id } ?: return
        if (item.src == null) return  // still being copied, or the copy failed: nothing to send
        set(id) { it.copy(error = null, progress = 0f, refused = false) }
        run(item)
    }

    /** Back online: everything that failed goes again. */
    fun retryFailed() = _items.value.filter { it.error != null && !it.refused }.forEach { retry(it.id) }

    fun dismiss(id: String) {
        _items.value.firstOrNull { it.id == id }?.src?.let { File(it).delete() }
        _items.update { list -> list.filterNot { it.id == id } }
        save()
    }

    /** Waits until nothing is uploading; true if everything went (nothing left with an error). */
    suspend fun drain(): Boolean {
        while (_items.value.any { it.error == null && !it.done }) kotlinx.coroutines.delay(1000)
        return _items.value.all { it.refused }
    }

    /** The session ended: nothing is sent until someone signs in, but the photos stay. */
    fun pause() = UploadWorker.stop(context)

    /** Signed out on purpose: this person's queue and its copies go ([everyone]: a wiped phone). */
    fun clear(everyone: Boolean = false) {
        val gone = _items.value + if (everyone) held else emptyList()
        _items.value = emptyList()
        if (everyone) {
            held = emptyList()
            dir.listFiles()?.forEach { it.delete() }
        } else {
            gone.forEach { File(dir, "${it.id}.src").delete() }
            save()
        }
        UploadWorker.stop(context)
    }

    @Synchronized
    private fun save() {
        val list = (_items.value + held).mapNotNull { i ->
            i.src?.let { Saved(i.id, i.ticketId, i.target, it, i.video, i.mime, i.error, i.refused, i.account) }
        }
        runCatching {
            val tmp = File(dir, "queue.json.tmp")
            tmp.writeText(json.encodeToString(list))
            tmp.renameTo(saved)
        }
    }

    private fun set(id: String, change: (Item) -> Item) =
        _items.update { list -> list.map { if (it.id == id) change(it) else it } }

    private fun run(item: Item) = scope.launch {
        lock.withLock {
            val now = _items.value.firstOrNull { it.id == item.id } ?: return@withLock  // dismissed, or already sent
            if (now.refused || now.done) return@withLock
            if (api.account == null) return@withLock set(item.id) { it.copy(error = "Waiting for you to sign in.") }
            if (api.offline?.pendingFor(item.ticketId, "ticket")?.isNotEmpty() == true) {
                return@withLock set(item.id) { it.copy(error = "Waiting for the new ticket to be sent first.") }
            }
            val work = File(context.cacheDir, "upload").apply { mkdirs() }
            val main = File(work, "${item.id}.${if (item.video) "mp4" else "jpg"}")
            val thumb = File(work, "${item.id}-thumb.jpg")
            try {
                val fields = mutableMapOf<String, String>()
                val type: String
                if (item.video) {
                    copy(item.uri, main)
                    type = item.mime ?: "video/mp4"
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
                item.src?.let { File(it).delete() }
                save()
            } catch (e: Exception) {
                val refused = e is ApiException && !Refusal.passes(e.status, e.code)
                set(item.id) { it.copy(error = e.friendly(), refused = refused) }
                save()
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

/**
 * Finishes uploads when the app isn't open (or was closed by Android). It waits for a connection, sends what's in
 * the queue, and tries again later if something couldn't go.
 */
class UploadWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as io.github.justinmarxgit.wiretrack.WireTrackApp
        if (!app.session.state.value.signedIn) return Result.success()
        app.uploads.retryFailed()
        return if (app.uploads.drain()) Result.success() else Result.retry()
    }

    companion object {
        fun start(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 1, java.util.concurrent.TimeUnit.MINUTES)
                .build()
            androidx.work.WorkManager.getInstance(context)
                .enqueueUniqueWork("uploads", androidx.work.ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) = androidx.work.WorkManager.getInstance(context).cancelUniqueWork("uploads")
    }
}
