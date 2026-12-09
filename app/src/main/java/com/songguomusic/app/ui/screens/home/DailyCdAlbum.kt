package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.songguomusic.app.data.model.Song
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Every rigid part uses millimetres and a single perspective camera, including the artwork. */
@Composable
internal fun DailyCdAlbum(song: Song, caseWidth: Dp, opening: Float, yaw: Float, pitch: Float,
    roll: Float, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    val width = with(LocalDensity.current) { caseWidth.toPx() }
    val projection = remember(width, yaw, pitch, roll, opening) {
        DailyCdProjection(width, width * (125f / 142f), yaw, pitch, roll, opening)
    }
    Box(modifier.clickable(onClick = onSelect)) {
        Canvas(Modifier.fillMaxSize()) { drawCdBase(projection, opening) }
        DailyJewelCase(song, caseWidth, projection)
    }
}

private fun DrawScope.drawCdBase(projection: DailyCdProjection, opening: Float) {
    withCdPlane(projection, -5.2f) {
        drawRoundRect(Color.White.copy(alpha = .03f), Offset.Zero, Size(142f, 125f), CornerRadius(.7f))
    }
    drawCdBaseWalls(projection, foreground = false)
    withCdPlane(projection, -.7f) {
        drawRoundRect(Brush.linearGradient(listOf(Color(0xFF303133), Color(0xFF202123), Color(0xFF292A2C)),
            Offset(15f, 0f), Offset(141f, 125f)), Offset(14.8f, 1.5f), Size(125.7f, 122f), CornerRadius(.7f))
        drawRoundRect(Color(0xFF1D1E20), Offset(1.5f, 1.5f), Size(12.8f, 122f), CornerRadius(.4f))
        val center = Offset(78f, 62.5f)
        drawCircle(Color(0xFF101113), 61.2f, center)
        drawCircle(Color.White.copy(alpha = .13f), 61.15f, center, style = Stroke(.24f))
        drawCircle(Color.Black.copy(alpha = .55f), 60.75f, center, style = Stroke(.7f))
        for (x in listOf(22.7f, 133.3f)) {
            for (y in listOf(7.4f, 117.6f)) {
                drawRoundRect(Color.Black.copy(alpha = .27f), Offset(x - 2.6f, y - 1.9f),
                    Size(5.2f, 3.8f), CornerRadius(.45f))
                drawLine(Color.White.copy(alpha = .08f), Offset(x - 2.5f, y + 1.9f),
                    Offset(x + 2.5f, y + 1.9f), .18f)
            }
        }
        for (y in listOf(2.8f, 122.2f)) {
            for (x in listOf(36f, 120f)) {
                drawArc(Color.Black.copy(alpha = .38f), if (y < 60f) 0f else 180f, 180f, false,
                    Offset(x - 4.5f, y - 2.6f), Size(9f, 5.2f), style = Stroke(.65f))
            }
        }
        for (rib in 0 until 6) {
            val x = 2.6f + rib * 2f
            drawLine(Color.Black.copy(alpha = .36f), Offset(x + .4f, 2.4f), Offset(x + .4f, 122.6f), .55f)
            drawLine(Color.White.copy(alpha = .11f), Offset(x, 2.4f), Offset(x, 122.6f), .2f)
        }
    }
    withCdPlane(projection, -.25f) { drawCircle(Color(0xFF909597), 60f, Offset(78f, 62.5f)) }
    withCdPlane(projection, .95f) { drawCdReadingSide(projection) }
    drawCdLidShadow(projection, opening)
    // Its 4.2 mm height starts in the recessed tray, leaving clearance under the booklet.
    withCdPlane(projection, 2.0f) { drawCdHub() }
    drawCdBaseWalls(projection, foreground = true)
    withCdPlane(projection, 0f) {
        drawLine(Color.White.copy(alpha = .38f), Offset(.8f, .65f), Offset(141.1f, .65f), .2f)
        drawLine(Color.White.copy(alpha = .28f), Offset(.8f, 124.35f), Offset(141.1f, 124.35f), .2f)
        drawLine(Color.White.copy(alpha = .22f), Offset(141.35f, 1f), Offset(141.35f, 124f), .2f)
        drawLine(Color.Black.copy(alpha = .26f), Offset(140.8f, 53.5f), Offset(140.8f, 71.5f), .6f)
    }
    drawCdHingePin(projection, .3f)
    drawCdHingePin(projection, 122.2f)
}

private fun DrawScope.drawCdBaseWalls(projection: DailyCdProjection, foreground: Boolean) {
    fun wall(a: CdPoint, b: CdPoint, c: CdPoint, d: CdPoint, normal: CdPoint) {
        if ((projection.normal(normal).z >= 0f) == foreground) {
            drawCdPlasticWall(projection, a, b, c, d, normal)
        }
    }
    wall(CdPoint(0f, 0f, -5.2f), CdPoint(142f, 0f, -5.2f),
        CdPoint(142f, 0f, 0f), CdPoint(0f, 0f, 0f), CdPoint(0f, -1f, 0f))
    wall(CdPoint(142f, 0f, -5.2f), CdPoint(142f, 125f, -5.2f),
        CdPoint(142f, 125f, 0f), CdPoint(142f, 0f, 0f), CdPoint(1f, 0f, 0f))
    wall(CdPoint(142f, 125f, -5.2f), CdPoint(0f, 125f, -5.2f),
        CdPoint(0f, 125f, 0f), CdPoint(142f, 125f, 0f), CdPoint(0f, 1f, 0f))
    wall(CdPoint(0f, 125f, -5.2f), CdPoint(0f, 0f, -5.2f),
        CdPoint(0f, 0f, 0f), CdPoint(0f, 125f, 0f), CdPoint(-1f, 0f, 0f))
}

private fun DrawScope.drawCdLidShadow(projection: DailyCdProjection, opening: Float) {
    if (opening <= .001f) return
    val angle = -68.0 * opening.coerceIn(0f, 1f) * PI / 180.0
    withCdPlane(projection, 1.05f) {
        clipRect(14.8f, 1.5f, 140.5f, 123.5f) {
            // Integrate a broad softbox. Greater lid height produces a wider penumbra.
            for (lightX in -1..1) {
                for (lightY in -1..1) {
                    val shadow = Path()
                    val corners = listOf(18.5f to 2.5f, 138.5f to 2.5f, 138.5f to 122.5f, 18.5f to 122.5f)
                    corners.forEachIndexed { i, (x, y) ->
                        val dx = x - 12.5f
                        val lidX = 12.5 + dx * cos(angle) + 2.3 * sin(angle)
                        val lidZ = -dx * sin(angle) + 2.3 * cos(angle)
                        val sx = (lidX + lidZ * (.18 + lightX * .32)).toFloat()
                        val sy = (y + lidZ * (.08 + lightY * .32)).toFloat()
                        if (i == 0) shadow.moveTo(sx, sy) else shadow.lineTo(sx, sy)
                    }
                    shadow.close()
                    drawPath(shadow, Color.Black.copy(alpha = .07f * opening.coerceIn(0f, 1f) / 9f))
                }
            }
        }
    }
}

/** Neutral silver matrix band, with diffraction confined to the recorded data area. */
private fun DrawScope.drawCdReadingSide(projection: DailyCdProjection) {
    val center = Offset(78f, 62.5f)
    val normal = projection.normal(CdPoint(0f, 0f, 1f))
    val lightAngle = 24f + normal.x * 70f + normal.y * 35f
    drawPath(cdAnnulus(center, 58f, 60f), Color(0xFFB8BDBE).copy(alpha = .82f))
    drawPath(cdAnnulus(center, 7.5f, 16.5f), Brush.linearGradient(listOf(
        Color(0xFF737879).copy(alpha = .56f), Color(0xFFCAD0D0).copy(alpha = .62f),
        Color(0xFF5D6365).copy(alpha = .58f)), center - Offset(17f, 15f), center + Offset(17f, 15f)))
    drawPath(cdAnnulus(center, 16.5f, 23f), Brush.linearGradient(listOf(Color(0xFF969B9D),
        Color(0xFFE8EAEB), Color(0xFF9AA0A3)), center - Offset(20f, 18f), center + Offset(20f, 18f)))
    clipPath(cdAnnulus(center, 23f, 58f)) {
        rotate(lightAngle, center) {
            drawCircle(Brush.sweepGradient(colorStops = arrayOf(
                0f to Color(0xFFCCD0D2), .10f to Color(0xFFE4E6E5), .18f to Color(0xFFF0F0E9),
                .25f to Color(0xFFADB2B5), .31f to Color(0xFF8C9298), .39f to Color(0xFFBDC3C7),
                .5f to Color(0xFFE2E5E6), .60f to Color(0xFFF3F2EA), .69f to Color(0xFFB1B7BB),
                .76f to Color(0xFF91989E), .84f to Color(0xFFB5BDC2), 1f to Color(0xFFCCD0D2),
            ), center), 58f, center)
            drawCircle(Brush.sweepGradient(colorStops = arrayOf(
                0f to Color.Transparent, .07f to Color.Transparent,
                .105f to Color(0xFFBDA9DA).copy(alpha = .45f), .135f to Color(0xFF9CD7EB).copy(alpha = .46f),
                .165f to Color(0xFFB3E0C3).copy(alpha = .35f), .195f to Color(0xFFF0DBAC).copy(alpha = .42f),
                .23f to Color(0xFFE6B9C4).copy(alpha = .30f), .28f to Color.Transparent,
                .55f to Color.Transparent, .605f to Color(0xFFC4AFDE).copy(alpha = .43f),
                .635f to Color(0xFFA1D2E9).copy(alpha = .46f), .665f to Color(0xFFB0DECB).copy(alpha = .36f),
                .695f to Color(0xFFECD9AE).copy(alpha = .41f), .73f to Color(0xFFE3BAC7).copy(alpha = .3f),
                .78f to Color.Transparent, 1f to Color.Transparent,
            ), center), 58f, center)
        }
        for (ring in 0 until 18) {
            drawCircle(Color.White.copy(alpha = .025f), 24f + ring * 1.85f, center, style = Stroke(.06f))
        }
    }
    drawCircle(Color.White.copy(alpha = .44f), 59.45f, center, style = Stroke(.22f))
    drawCircle(Color.Black.copy(alpha = .30f), 58f, center, style = Stroke(.12f))
    drawCircle(Color.White.copy(alpha = .38f), 11.5f, center, style = Stroke(.20f))
    drawCircle(Color.Black.copy(alpha = .24f), 16.5f, center, style = Stroke(.15f))
    drawCircle(Color(0xFF161719), 7.5f, center)
}

private fun DrawScope.drawCdHub() {
    val center = Offset(78f, 62.5f)
    drawCircle(Color.Black.copy(alpha = .65f), 7.6f, center + Offset(.3f, .45f))
    for (tooth in 0 until 12) {
        rotate(tooth * 30f, center) {
            val toothPath = Path().apply {
                moveTo(center.x - .7f, center.y - 3f)
                lineTo(center.x - 1.3f, center.y - 6.5f)
                quadraticTo(center.x, center.y - 7.9f, center.x + 1.3f, center.y - 6.5f)
                lineTo(center.x + .7f, center.y - 3f)
                close()
            }
            drawPath(toothPath, Brush.linearGradient(listOf(Color(0xFF414448), Color(0xFF242629)),
                center - Offset(1f, 7f), center + Offset(1f, -2f)))
            drawArc(Color.White.copy(alpha = .28f), 230f, 80f, false,
                Offset(center.x - 1.1f, center.y - 7.3f), Size(2.2f, 1.7f), style = Stroke(.19f))
        }
    }
    drawCircle(Color(0xFF242629), 2.5f, center)
    drawCircle(Color.White.copy(alpha = .12f), 2.5f, center, style = Stroke(.16f))
}

private fun cdAnnulus(center: Offset, inner: Float, outer: Float) = Path().apply {
    fillType = PathFillType.EvenOdd
    addOval(Rect(center - Offset(outer, outer), Size(outer * 2f, outer * 2f)))
    addOval(Rect(center - Offset(inner, inner), Size(inner * 2f, inner * 2f)))
}
