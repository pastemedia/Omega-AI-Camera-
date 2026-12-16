package studio.luma

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class ReviewTransformTest {
    private val viewport = IntSize(400,800)
    private val portrait = IntSize(600,1200)
    private val centre = Offset(200f,400f)

    @Test fun zoomKeepsTappedSubjectInPlace() {
        val tap = Offset(125f,175f)
        val moved = ReviewTransform().move(viewport,portrait,tap,Offset.Zero,2.5f)
        assertEquals(tap,centre + (tap-centre)*moved.zoom + moved.pan)
    }

    @Test fun panStopsAtActualPhotoEdgesAndKeepsLetterboxCentered() {
        val wide = IntSize(1200,600)
        val moved = ReviewTransform().move(viewport,wide,centre,Offset(2400f,-3500f),2f)
        assertEquals(200f,moved.pan.x,.01f)
        assertEquals(0f,moved.pan.y,.01f)
    }

    @Test fun pinchCannotLoseTheImage() {
        val moved = ReviewTransform().move(viewport,portrait,centre,Offset(999f,999f),12f)
        assertEquals(6f,moved.zoom,.01f)
        assertEquals(ReviewTransform(),moved.move(viewport,portrait,centre,Offset.Zero,.01f))
        assertEquals(moved,moved.move(viewport,portrait,centre,Offset.Zero,Float.NaN))
        assertEquals(moved,moved.move(IntSize.Zero,portrait,centre,Offset.Zero,2f))
    }

    @Test fun rotationPreservesZoomAndTheSubjectAtTheCentre() {
        val landscape = IntSize(800,400)
        val photo = IntSize(1200,800)
        val before = ReviewTransform().move(viewport,photo,centre,Offset(-90f,50f),4f)
        val rotated = before.resized(viewport,landscape,photo)
        // The fitted image grows from 400 to 600 px wide.
        assertEquals(4f,rotated.zoom,0f)
        assertEquals(-135f,rotated.pan.x,.01f)
        assertEquals(75f,rotated.pan.y,.01f)
        assertEquals(before,rotated.resized(landscape,viewport,photo))
    }

    @Test fun rotationClampsPanWhenTheImageIsNarrowerThanTheNewView() {
        val before = ReviewTransform().move(viewport,portrait,centre,Offset(150f,120f),2f)
        assertEquals(before,before.resized(viewport,IntSize.Zero,portrait))
        val rotated = before.resized(viewport,IntSize(800,400),portrait)
        assertEquals(0f,rotated.pan.x,.01f)
        assertEquals(60f,rotated.pan.y,.01f)
    }
}
