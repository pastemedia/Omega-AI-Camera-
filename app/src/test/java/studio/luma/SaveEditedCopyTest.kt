package studio.luma

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore.Images.Media
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SaveEditedCopyTest {
    @get:Rule val folder = TemporaryFolder()

    private val mono = Look(strength = 0f, filter = PhotoFilter.MONO, filterStrength = 1f)

    private fun jpeg(name: String, color: Int): File {
        val file = folder.newFile(name)
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
        bitmap.recycle()
        return file
    }

    @Test fun publishesMonochromeJpegFromDisplayedCopyAndPreservesThePair() {
        val app = RuntimeEnvironment.getApplication()
        val store = shadowOf(app.contentResolver)
        // The shadow increments its insert counter before returning a new URI.
        store.setNextDatabaseIdForInserts(40)
        val output = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, 41)
        val stream = ByteArrayOutputStream()
        store.registerOutputStream(output, stream)

        val camera = jpeg("original.jpg", Color.BLUE)
        val displayed = jpeg("previous.jpg", Color.GREEN)
        val dng = folder.newFile("sensor.dng").apply { writeBytes(byteArrayOf(73, 73, 42, 0)) }
        val before = listOf(camera, displayed, dng).associateWith { it.readBytes() }
        fun content(file: File) = Uri.parse("content://luma.test/${file.name}")
        before.forEach { (file, bytes) -> store.registerInputStream(content(file), bytes.inputStream()) }
        val capture = CaptureNote("Capture", "Pro mode")
        val shot = Shot(content(camera), content(displayed), "Saved", raw = content(dng),
            decisions = listOf(capture, CaptureNote("Review edit", "Earlier edit")))

        val edited = saveEditedCopy(app, shot, shot.result, mono)

        assertEquals(output, edited.result)
        assertEquals("Edited", edited.label)
        assertEquals(shot.original, edited.original)
        assertEquals(shot.raw, edited.raw)
        before.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        val insert = store.insertStatements.single()
        assertEquals(Media.EXTERNAL_CONTENT_URI, insert.uri)
        assertEquals("image/jpeg", insert.contentValues.getAsString(Media.MIME_TYPE))
        assertEquals("DCIM/Luma", insert.contentValues.getAsString(Media.RELATIVE_PATH))
        assertTrue(insert.contentValues.getAsString(Media.DISPLAY_NAME).endsWith("_edit.jpg"))
        assertEquals(1, insert.contentValues.getAsInteger(Media.IS_PENDING).toInt())
        val publish = store.updateStatements.single()
        assertEquals(output, publish.uri)
        assertEquals(0, publish.contentValues.getAsInteger(Media.IS_PENDING).toInt())
        assertTrue(store.deleteStatements.isEmpty())

        val encoded = stream.toByteArray()
        val info = BitmapFactory.Options()
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size, info))
        assertEquals("image/jpeg", info.outMimeType)
        assertEquals(120, decoded.width)
        assertEquals(80, decoded.height)
        val gray = decoded.getPixel(60, 40)
        // Green converts to a much brighter gray than the blue camera original.
        assertTrue(Color.green(gray) in 140..165)
        assertEquals(Color.green(gray).toDouble(), Color.red(gray).toDouble(), 2.0)
        assertEquals(Color.green(gray).toDouble(), Color.blue(gray).toDouble(), 2.0)
        decoded.recycle()

        assertEquals(listOf("Capture", "Review edit", "Filter", "Edited result"), edited.decisions.map { it.title })
        assertEquals(capture, edited.decisions.first())
        assertTrue(edited.decisions[1].detail.contains("displayed copy"))
        assertTrue(edited.decisions[2].detail.contains("Mono at 100%"))
    }

    @Test fun noEditsDoNotWriteAnotherImage() {
        val app = RuntimeEnvironment.getApplication()
        val store = shadowOf(app.contentResolver)
        val uri = Uri.fromFile(jpeg("camera.jpg", Color.RED))
        val shot = Shot(uri, uri, "Saved")
        val result = saveEditedCopy(app, shot, uri, Look(strength = 0f))
        assertEquals(shot.copy(message = "No edits selected"), result)
        assertTrue(store.statements.isEmpty())
    }

    @Test fun rejectsRawAndUnrelatedSourcesBeforeWriting() {
        val app = RuntimeEnvironment.getApplication()
        val store = shadowOf(app.contentResolver)
        val dng = Uri.fromFile(folder.newFile("sensor.dng"))
        val rawOnly = Shot(dng, dng, "DNG saved", raw = dng)
        val other = Uri.fromFile(jpeg("unrelated.jpg", Color.YELLOW))
        assertThrows(IllegalArgumentException::class.java) { saveEditedCopy(app, rawOnly, dng, mono) }
        assertThrows(IllegalArgumentException::class.java) { saveEditedCopy(app, rawOnly, other, mono) }
        assertTrue(store.statements.isEmpty())
    }
}
