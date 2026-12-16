package studio.luma

import android.annotation.SuppressLint
import android.content.ContentUris
import android.graphics.ImageFormat
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore.Images.Media
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@SuppressLint("RestrictedApi") // CameraX result constructors used to simulate both callback orders.
@Suppress("DEPRECATION") // Robolectric 4.14 exposes MediaStore writes through its statement lists.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CapturePublicationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = shadowOf(app.contentResolver)
    private val main get() = shadowOf(Looper.getMainLooper())
    private val first = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, 101)
    private val second = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, 102)
    private val output = ByteArrayOutputStream()
    private val other = ByteArrayOutputStream()
    private val outcomes = mutableListOf<Result<Shot>>()
    private val raw = byteArrayOf(73, 73, 42, 0, 1)
    private val jpeg = byteArrayOf(-1, -40, -1, -32, -1, -39)
    private lateinit var dngFile: File
    private lateinit var jpegFile: File
    private lateinit var callback: ImageCapture.OnImageSavedCallback

    private fun prepareStore(firstStream: ByteArrayOutputStream) {
        store.setNextDatabaseIdForInserts(100)
        store.registerOutputStream(first, firstStream)
        store.registerOutputStream(second, other)
    }

    private fun start(firstStream: ByteArrayOutputStream = output) {
        prepareStore(firstStream)
        saveRawPair(app, { it.run() }, false, { outcomes.add(it) }) { a, b, cb ->
            dngFile = checkNotNull(a.file)
            jpegFile = checkNotNull(b.file)
            callback = cb
        }
    }

    private fun deliver(file: File, data: ByteArray, format: Int) {
        file.writeBytes(data)
        callback.onImageSaved(ImageCapture.OutputFileResults(Uri.fromFile(file), format))
    }

    @Test fun jpegFirstPublishesBothUnchangedOnceEvenOnDuplicateCallbacks() {
        start()
        deliver(jpegFile, jpeg, ImageFormat.JPEG)
        deliver(dngFile, raw, ImageFormat.RAW_SENSOR)
        callback.onImageSaved(ImageCapture.OutputFileResults(Uri.fromFile(dngFile), ImageFormat.RAW_SENSOR))
        main.idleFor(181, TimeUnit.SECONDS)
        val shot = outcomes.single().getOrThrow()
        assertEquals(first, shot.original)
        assertEquals(first, shot.result)
        assertEquals(second, shot.raw)
        assertArrayEquals(jpeg, output.toByteArray())
        assertArrayEquals(raw, other.toByteArray())
        assertFalse(jpegFile.exists() || dngFile.exists())
        val rows = store.insertStatements.map { it.contentValues }
        assertEquals(listOf("image/jpeg", "image/x-adobe-dng"), rows.map { it.getAsString(Media.MIME_TYPE) })
        assertTrue(rows[1].getAsString(Media.DISPLAY_NAME).endsWith(".dng"))
        assertTrue(rows.all { it.getAsInteger(Media.IS_PENDING) == 1 })
        assertEquals(listOf(first, second), store.updateStatements.map { it.uri })
        assertTrue(store.updateStatements.all { it.contentValues.getAsInteger(Media.IS_PENDING) == 0 })
        assertTrue(store.deleteStatements.isEmpty())
    }

    @Test fun failedDngWriteOnlyRemovesTheIncompleteRowAndPreservesJpeg() {
        start(object : ByteArrayOutputStream() {
            override fun close() { throw IOException("storage full") }
        })
        deliver(dngFile, raw, ImageFormat.RAW_SENSOR)
        deliver(jpegFile, jpeg, ImageFormat.JPEG)
        main.idle()
        val shot = outcomes.single().getOrThrow()
        assertNull(shot.raw)
        assertEquals(second, shot.original)
        assertArrayEquals(jpeg, other.toByteArray())
        assertEquals(first, store.deleteStatements.single().uri)
        assertEquals(second, store.updateStatements.single().uri)
        assertFalse(dngFile.exists() || jpegFile.exists())
    }

    @Test fun shortReadRollsBackAnOrdinaryCameraOriginal() {
        prepareStore(output)
        jpegFile = File.createTempFile("capture", ".jpg", app.cacheDir)
        // Simulate a file that shrinks between checking its size and opening it.
        val shortened = object : File(jpegFile.path) {
            override fun length() = super.length() + 3
        }
        jpegFile.writeBytes(jpeg)
        try {
            assertThrows(IOException::class.java) {
                app.contentResolver.publishCameraFile("original", shortened)
            }
            assertEquals(first, store.deleteStatements.single().uri)
            assertTrue(store.updateStatements.isEmpty())
            assertArrayEquals(jpeg, jpegFile.readBytes())
        } finally {
            jpegFile.delete()
        }
    }

    @Test fun emptyJpegDoesNotEnterGalleryAndTheDngRemainsAvailable() {
        start()
        deliver(dngFile, raw, ImageFormat.RAW_SENSOR)
        deliver(jpegFile, byteArrayOf(), ImageFormat.JPEG)
        main.idle()
        val shot = outcomes.single().getOrThrow()
        assertEquals(first, shot.raw)
        assertEquals(first, shot.original)
        assertArrayEquals(raw, output.toByteArray())
        assertEquals(1, store.insertStatements.size)
        assertFalse(jpegFile.exists() || dngFile.exists())
    }

    @Test fun lateCompanionAfterErrorIsRetainedWithoutASecondShutterCallback() {
        start()
        deliver(jpegFile, jpeg, ImageFormat.JPEG)
        callback.onError(ImageCaptureException(ImageCapture.ERROR_CAPTURE_FAILED, "failed", null))
        main.idleFor(4, TimeUnit.SECONDS)
        assertEquals(first, outcomes.single().getOrThrow().original)
        deliver(dngFile, raw, ImageFormat.RAW_SENSOR)
        main.idleFor(181, TimeUnit.SECONDS)
        assertEquals(1, outcomes.size)
        assertEquals(second, store.updateStatements.last().uri)
        assertArrayEquals(raw, other.toByteArray())
        assertFalse(dngFile.exists())
    }
}
