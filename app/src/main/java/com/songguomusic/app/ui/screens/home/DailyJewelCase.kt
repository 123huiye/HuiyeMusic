package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.ArtworkImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** The printed booklet and molded cover share their hinge, with separate physical depths. */
@Composable
internal fun DailyJewelCase(song: Song, caseWidth: Dp, projection: DailyCdProjection) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawCdLidWalls(projection, foreground = false)
            // The paper is 1.2 mm thick and retained behind the lid's clear face.
            drawCdQuad(projection, listOf(CdPoint(18.5f, 2.5f, 2.3f), CdPoint(138.5f, 2.5f, 2.3f),
                CdPoint(138.5f, 122.5f, 2.3f), CdPoint(18.5f, 122.5f, 2.3f)), Color(0xFFC6C3B9), true)
            for (edge in listOf(2.5f, 122.5f)) {
                drawCdQuad(projection, listOf(CdPoint(18.5f, edge, 2.3f), CdPoint(138.5f, edge, 2.3f),
                    CdPoint(138.5f, edge, 3.5f), CdPoint(18.5f, edge, 3.5f)), Color(0xFFDAD6CB), true)
            }
            drawCdQuad(projection, listOf(CdPoint(138.5f, 2.5f, 2.3f), CdPoint(138.5f, 122.5f, 2.3f),
                CdPoint(138.5f, 122.5f, 3.5f), CdPoint(138.5f, 2.5f, 3.5f)), Color(0xFFB1AEA5), true)
        }
        ArtworkImage(
            uri = song.albumArtUri,
            modifier = Modifier.size(caseWidth * (120f / 142f)).drawWithContent {
                val matrix = cdPlaneMatrix(projection, 18.5f, 2.5f, 120f, 120f, 3.5f, true,
                    size.width, size.height)
                withTransform({ transform(matrix) }) { this@drawWithContent.drawContent() }
            },
            cornerRadius = 0.dp,
            fallbackSeed = song.albumId,
        )
        Canvas(Modifier.fillMaxSize()) { drawCdLid(projection) }
    }
}

private fun DrawScope.drawCdLid(projection: DailyCdProjection) {
    drawCdLidWalls(projection, foreground = true)
    val normal = projection.normal(CdPoint(0f, 0f, 1f), true)
    val grazing = (1f - abs(normal.z)).coerceIn(0f, 1f)
    withCdPlane(projection, 5.2f, true) {
        drawRect(Color.White.copy(alpha = .012f + grazing.pow(3) * .05f),
            Offset(14f, 0f), Size(128f, 125f))
        // A fixed upper-left light reflects as a soft strip over the transmitting surface.
        val reflectionX = 92f + normal.x * 85f
        drawRect(Brush.linearGradient(colorStops = arrayOf(
            0f to Color.Transparent, .42f to Color.Transparent,
            .49f to Color.White.copy(alpha = .018f + grazing * .035f),
            .53f to Color.White.copy(alpha = .055f + grazing * .055f),
            .57f to Color.White.copy(alpha = .018f), .66f to Color.Transparent, 1f to Color.Transparent,
        ), start = Offset(reflectionX - 100f, -12f), end = Offset(reflectionX + 70f, 125f)),
            Offset(14f, 0f), Size(128f, 125f))
        // Light concentrates in thin cut edges. The wall faces transmit their surroundings.
        drawLine(Color.White.copy(alpha = .46f), Offset(15f, .35f), Offset(140.8f, .35f), .22f)
        drawLine(Color.Black.copy(alpha = .23f), Offset(15f, 123.65f), Offset(140.5f, 123.65f), .18f)
        drawLine(Color.White.copy(alpha = .56f), Offset(15f, 124.65f), Offset(140.8f, 124.65f), .24f)
        drawLine(Color.White.copy(alpha = .35f), Offset(141.65f, 1f), Offset(141.65f, 53.5f), .22f)
        drawLine(Color.White.copy(alpha = .35f), Offset(141.65f, 71.5f), Offset(141.65f, 124f), .22f)
        drawLine(Color.White.copy(alpha = .22f), Offset(14.3f, 1f), Offset(14.3f, 124f), .20f)
    }
    withCdPlane(projection, 3.9f, true) {
        drawLine(Color.White.copy(alpha = .10f), Offset(15.5f, 1.3f), Offset(140.5f, 1.3f), .16f)
        drawLine(Color.White.copy(alpha = .06f), Offset(140.7f, 2f), Offset(140.7f, 52f), .14f)
    }
    withCdPlane(projection, 3.8f, true) {
        for (x in listOf(35f, 105f)) {
            for (top in listOf(true, false)) {
                val y = if (top) 1.2f else 123.8f
                val direction = if (top) 1f else -1f
                val tab = Path().apply {
                    moveTo(x - 4f, y)
                    lineTo(x + 4f, y)
                    cubicTo(x + 4f, y + 3.5f * direction, x - 4f, y + 3.5f * direction, x - 4f, y)
                    close()
                }
                drawPath(tab, Color.Black.copy(alpha = .10f), style = Stroke(.55f))
                drawPath(tab, Color.White.copy(alpha = .045f))
                drawPath(tab, Color.White.copy(alpha = .42f), style = Stroke(.18f))
            }
        }
    }
}

private fun DrawScope.drawCdLidWalls(projection: DailyCdProjection, foreground: Boolean) {
    fun wall(a: CdPoint, b: CdPoint, c: CdPoint, d: CdPoint, normal: CdPoint, thickness: Float = 1.3f) {
        if ((projection.normal(normal, true).z >= 0f) == foreground) {
            drawCdPlasticWall(projection, a, b, c, d, normal, true, thickness)
        }
    }
    wall(CdPoint(14f, 0f, .1f), CdPoint(142f, 0f, .1f),
        CdPoint(142f, 0f, 5.2f), CdPoint(14f, 0f, 5.2f), CdPoint(0f, -1f, 0f))
    wall(CdPoint(142f, 0f, .1f), CdPoint(142f, 125f, .1f),
        CdPoint(142f, 125f, 5.2f), CdPoint(142f, 0f, 5.2f), CdPoint(1f, 0f, 0f))
    wall(CdPoint(142f, 125f, .1f), CdPoint(14f, 125f, .1f),
        CdPoint(14f, 125f, 5.2f), CdPoint(142f, 125f, 5.2f), CdPoint(0f, 1f, 0f))
    for (y in listOf(0f, 125f)) {
        val normalY = if (y == 0f) -1f else 1f
        wall(CdPoint(10.8f, y, -1.3f), CdPoint(16.5f, y, -1.3f),
            CdPoint(16.5f, y, 4.4f), CdPoint(10.8f, y, 4.4f), CdPoint(0f, normalY, 0f), 3.2f)
    }
}

/** Same four-corner homography used by the immersive shelf, applied to actual child content. */
internal fun cdPlaneMatrix(projection: DailyCdProjection, x: Float, y: Float, width: Float,
    height: Float, z: Float, lid: Boolean, sourceWidth: Float, sourceHeight: Float): Matrix {
    val corners = listOf(CdPoint(x, y, z), CdPoint(x + width, y, z),
        CdPoint(x + width, y + height, z), CdPoint(x, y + height, z))
    val target = FloatArray(8)
    corners.forEachIndexed { index, point ->
        val mapped = projection.project(point, lid)
        target[index * 2] = mapped.x
        target[index * 2 + 1] = mapped.y
    }
    val native = android.graphics.Matrix()
    val valid = native.setPolyToPoly(floatArrayOf(0f, 0f, sourceWidth, 0f, sourceWidth, sourceHeight,
        0f, sourceHeight), 0, target, 0, 4)
    val result = Matrix()
    if (valid) {
        val v = FloatArray(9)
        native.getValues(v)
        result[0, 0] = v[0]
        result[1, 0] = v[1]
        result[3, 0] = v[2]
        result[0, 1] = v[3]
        result[1, 1] = v[4]
        result[3, 1] = v[5]
        result[0, 3] = v[6]
        result[1, 3] = v[7]
        result[3, 3] = v[8]
    }
    return result
}

internal fun DrawScope.withCdPlane(projection: DailyCdProjection, z: Float, lid: Boolean = false,
    block: DrawScope.() -> Unit) {
    val matrix = cdPlaneMatrix(projection, 0f, 0f, 142f, 125f, z, lid, 142f, 125f)
    withTransform({ transform(matrix) }, block)
}

internal fun DrawScope.drawCdQuad(projection: DailyCdProjection, vertices: List<CdPoint>,
    color: Color, lid: Boolean = false) {
    drawPath(cdProjectedPath(projection, vertices, lid), color)
}

private fun cdProjectedPath(projection: DailyCdProjection, vertices: List<CdPoint>, lid: Boolean): Path =
    Path().apply {
        vertices.forEachIndexed { index, point ->
            val p = projection.project(point, lid)
            if (index == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
        }
        close()
    }

internal fun DrawScope.drawCdPlasticWall(projection: DailyCdProjection, a: CdPoint, b: CdPoint,
    c: CdPoint, d: CdPoint, normal: CdPoint, lid: Boolean = false, thickness: Float = 1.3f) {
    val n = projection.normal(normal, lid)
    val grazing = (1f - abs(n.z)).coerceIn(0f, 1f)
    val path = cdProjectedPath(projection, listOf(a, b, c, d), lid)
    val start = projection.project(a, lid).let { Offset(it.x, it.y) }
    val end = projection.project(c, lid).let { Offset(it.x, it.y) }
    drawPath(path, Brush.linearGradient(listOf(Color.White.copy(alpha = .035f + grazing * .045f),
        Color(0xFFC8D2DC).copy(alpha = .012f), Color.White.copy(alpha = .075f + grazing * .045f)), start, end))
    fun inner(p: CdPoint) = CdPoint(p.x - normal.x * thickness,
        p.y - normal.y * thickness, p.z - normal.z * thickness)
    val innerPath = cdProjectedPath(projection, listOf(inner(a), inner(b), inner(c), inner(d)), lid)
    drawPath(innerPath, Color.White.copy(alpha = .015f))
    drawCdQuad(projection, listOf(d, c, inner(c), inner(d)), Color.White.copy(alpha = .07f), lid)
    drawCdQuad(projection, listOf(a, b, inner(b), inner(a)), Color.White.copy(alpha = .035f), lid)
    val mm = size.width / 142f
    drawPath(path, Color.Black.copy(alpha = .18f), style = Stroke(mm * .23f))
    drawPath(innerPath, Color.White.copy(alpha = .065f), style = Stroke(mm * .12f))
    for ((from, to) in listOf(a to b, d to c)) {
        val p = projection.project(from, lid)
        val q = projection.project(to, lid)
        drawLine(Color.White.copy(alpha = .24f + grazing * .2f), Offset(p.x, p.y), Offset(q.x, q.y), mm * .16f)
    }
}

/** A 2.2 mm pivot is a short cylinder on the Y axis shared by both hinge ears. */
internal fun DrawScope.drawCdHingePin(projection: DailyCdProjection, y: Float) {
    val segments = (0 until 16).map { index ->
        val a = index * PI / 8.0
        val b = (index + 1) * PI / 8.0
        listOf(CdPoint(12.5f + cos(a).toFloat() * 1.1f, y, sin(a).toFloat() * 1.1f),
            CdPoint(12.5f + cos(b).toFloat() * 1.1f, y, sin(b).toFloat() * 1.1f),
            CdPoint(12.5f + cos(b).toFloat() * 1.1f, y + 2.5f, sin(b).toFloat() * 1.1f),
            CdPoint(12.5f + cos(a).toFloat() * 1.1f, y + 2.5f, sin(a).toFloat() * 1.1f))
    }.sortedBy { face -> face.sumOf { projection.cameraPoint(it).z.toDouble() } }
    for (face in segments) {
        val light = ((face[0].z + face[1].z) / 2.2f + 1f) * .5f
        drawCdQuad(projection, face, Color(0xFF3D4246).copy(alpha = .7f + light * .25f))
    }
}

@Composable
internal fun DailyShelfContactShadow(caseWidthPx: Float, caseHeightPx: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (!caseWidthPx.isFinite() || !caseHeightPx.isFinite() ||
            caseWidthPx < 1f || caseHeightPx < 1f || size.minDimension <= 0f) return@Canvas
        val shadowWidth = caseWidthPx * .96f
        val shadowHeight = caseHeightPx * .10f
        withTransform({
            translate(size.width * .5f + caseWidthPx * .04f, size.height * .5f + caseHeightPx * .55f)
            scale(1f, shadowHeight / shadowWidth, Offset.Zero)
        }) {
            drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = .38f),
                Color.Black.copy(alpha = .13f), Color.Transparent), center = Offset.Zero,
                radius = shadowWidth * .5f), shadowWidth * .5f, Offset.Zero)
        }
    }
}
