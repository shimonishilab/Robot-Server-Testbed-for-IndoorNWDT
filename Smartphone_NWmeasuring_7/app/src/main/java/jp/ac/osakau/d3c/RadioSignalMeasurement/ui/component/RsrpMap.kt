package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import jp.ac.osakau.d3c.RadioSignalMeasurement.estimate.SiteEstimate
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One measured sample, taken from the SignalStrength path:
 *  - [lteRsrp]  LTE RSRP (dBm); kept for the NR/RSRP read-outs.
 *  - [nrRsrp]   NR SS-RSRP (dBm), drives the triangle colour when NR is present.
 *  - [hasNr]    true when an NR entry exists this tick (EN-DC) → draw the triangle.
 *  - [ta]       serving LTE Timing Advance; drives the circle colour (distance band
 *               to the anchor). Null when the modem doesn't report it.
 */
data class GpsRsrpPoint(
    val lat: Double,
    val lon: Double,
    val lteRsrp: Int?,
    val nrRsrp: Int?,
    val hasNr: Boolean,
    val ta: Int? = null,
)

/**
 * Equirectangular approximation of the distance between two coordinates in
 * metres — good enough for the few-metre dedupe used by the realtime track.
 */
fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
    return r * sqrt(dLat * dLat + dLon * dLon)
}

/** Same ramp as the HTML visualizer: green @ -80 dBm → red @ -120 dBm. */
private fun rsrpColor(rsrp: Int?): Int {
    if (rsrp == null) return Color.rgb(0x58, 0xa6, 0xff) // blue when unknown
    val t = ((rsrp + 80) / -40.0).coerceIn(0.0, 1.0)
    return Color.rgb((255 * t).toInt(), (255 * (1 - t)).toInt(), 0)
}

/**
 * Discrete colour per LTE Timing-Advance value (distance band to the anchor):
 * 0 = closest (green) → larger = farther (amber, orange, magenta). Matches the
 * TA palette used in the offline explainer. Blue when TA is unavailable.
 */
private val TA_COLORS = intArrayOf(
    Color.rgb(0x2c, 0xa2, 0x5f), // TA 0  green
    Color.rgb(0xd9, 0xa3, 0x00), // TA 1  amber
    Color.rgb(0xd7, 0x49, 0x1f), // TA 2  orange-red
    Color.rgb(0xc0, 0x24, 0x9c), // TA 3+ magenta
)
private fun taColor(ta: Int?): Int {
    if (ta == null) return Color.rgb(0x9e, 0x9e, 0x9e) // grey when TA unavailable
    return TA_COLORS[ta.coerceIn(0, TA_COLORS.size - 1)]
}

/**
 * Single overlay that draws the whole track in one pass — far cheaper than one
 * osmdroid Marker per sample. Holds a live reference to the points list, so a
 * mapView.invalidate() after appending a point redraws without rebuilding.
 */
private class RsrpOverlay(
    private val points: List<GpsRsrpPoint>,
    private val estimateProvider: () -> SiteEstimate? = { null },
) : Overlay() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.argb(160, 255, 255, 255)
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.argb(150, 0x58, 0xa6, 0xff)
    }
    // Estimated eNB/gNB site, its accuracy circle, and the walk-guidance arrow.
    private val accFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(40, 255, 210, 63)
    }
    private val accRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(210, 255, 210, 63)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f, 5f), 0f)
    }
    private val siteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.rgb(255, 210, 63)
    }
    private val siteRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.BLACK
    }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.argb(235, 40, 170, 255)
        strokeCap = Paint.Cap.ROUND
    }
    private val px = Point()
    private val px2 = Point()
    private val tri = Path()
    private val diamond = Path()

    private fun diamond(x: Float, y: Float, s: Float): Path {
        diamond.reset()
        diamond.moveTo(x, y - s); diamond.lineTo(x + s, y)
        diamond.lineTo(x, y + s); diamond.lineTo(x - s, y); diamond.close()
        return diamond
    }

    /** Draw the estimated site marker, accuracy circle and the walk-guidance arrow. */
    private fun drawEstimate(canvas: Canvas, mapView: MapView) {
        val est = estimateProvider() ?: return
        val proj = mapView.projection
        proj.toPixels(GeoPoint(est.lat, est.lon), px)
        // accuracy circle: pixel radius from a point accuracyM north of the site
        proj.toPixels(GeoPoint(est.lat + est.accuracyM / 111_320.0, est.lon), px2)
        val rPx = hypot((px.x - px2.x).toFloat(), (px.y - px2.y).toFloat())
        if (rPx > 1f) {
            canvas.drawCircle(px.x.toFloat(), px.y.toFloat(), rPx, accFill)
            canvas.drawCircle(px.x.toFloat(), px.y.toFloat(), rPx, accRing)
        }
        // guidance arrow from the user's latest point
        val wb = est.guidance.walkBearingDeg
        val last = points.lastOrNull()
        if (wb != null && last != null) {
            proj.toPixels(GeoPoint(last.lat, last.lon), px2)
            val rad = Math.toRadians(wb)
            val len = 48f
            val ex = px2.x + (sin(rad) * len).toFloat()
            val ey = px2.y - (cos(rad) * len).toFloat()
            canvas.drawLine(px2.x.toFloat(), px2.y.toFloat(), ex, ey, guide)
            // arrowhead
            val ha = Math.toRadians(wb + 150); val hb = Math.toRadians(wb - 150)
            canvas.drawLine(ex, ey, ex + (sin(ha) * 12).toFloat(), ey - (cos(ha) * 12).toFloat(), guide)
            canvas.drawLine(ex, ey, ex + (sin(hb) * 12).toFloat(), ey - (cos(hb) * 12).toFloat(), guide)
        }
        // site diamond on top
        canvas.drawPath(diamond(px.x.toFloat(), px.y.toFloat(), 9f), siteFill)
        canvas.drawPath(diamond(px.x.toFloat(), px.y.toFloat(), 9f), siteRing)
    }

    /** NR triangle, pointing up, centred on (x,y). */
    private fun triangle(x: Float, y: Float, s: Float): Path {
        tri.reset()
        tri.moveTo(x, y - s)
        tri.lineTo(x - s, y + s * 0.7f)
        tri.lineTo(x + s, y + s * 0.7f)
        tri.close()
        return tri
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mapView.projection
        // Snapshot to avoid concurrent mutation while drawing.
        val pts = points.toList()
        // Trail line first, markers on top.
        var hasPrev = false
        var prevX = 0; var prevY = 0
        for (p in pts) {
            proj.toPixels(GeoPoint(p.lat, p.lon), px)
            if (hasPrev) canvas.drawLine(prevX.toFloat(), prevY.toFloat(), px.x.toFloat(), px.y.toFloat(), trail)
            prevX = px.x; prevY = px.y; hasPrev = true
        }
        for (p in pts) {
            proj.toPixels(GeoPoint(p.lat, p.lon), px)
            val x = px.x.toFloat(); val y = px.y.toFloat()
            // LTE circle (colour = serving Timing Advance / distance band).
            fill.color = taColor(p.ta)
            canvas.drawCircle(x, y, 7f, fill)
            canvas.drawCircle(x, y, 7f, ring)
            // NR triangle overlaid at the same position (colour = NR SS-RSRP).
            if (p.hasNr) {
                fill.color = rsrpColor(p.nrRsrp)
                canvas.drawPath(triangle(x, y, 5.5f), fill)
                canvas.drawPath(triangle(x, y, 5.5f), ring)
            }
        }
        drawEstimate(canvas, mapView)
    }
}

/**
 * Tiny legend: marker shapes (circle = LTE, triangle = NR) and the discrete
 * Timing-Advance colour key (TA 0 closest → 3+ farthest) used for the circles.
 */
@Composable
private fun MapLegend() {
    val shapeColor = ComposeColor(0xFFAAAAAA)
    val ring = ComposeColor.White
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ComposeCanvas(modifier = Modifier.size(11.dp)) {
                val r = size.minDimension / 2f
                drawCircle(shapeColor, radius = r, center = center)
                drawCircle(ring, radius = r, center = center, style = Stroke(1f))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text("LTE", fontSize = 11.sp)
            Spacer(modifier = Modifier.width(14.dp))
            ComposeCanvas(modifier = Modifier.size(11.dp)) {
                val p = ComposePath().apply {
                    moveTo(size.width / 2f, 0f)
                    lineTo(0f, size.height)
                    lineTo(size.width, size.height)
                    close()
                }
                drawPath(p, shapeColor)
                drawPath(p, ring, style = Stroke(1f))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text("NR", fontSize = 11.sp)
        }
        Spacer(modifier = Modifier.height(4.dp))
        // Discrete TA colour key (circle colour). Closer (low TA) = green.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("TA ", fontSize = 10.sp)
            listOf("0" to 0, "1" to 1, "2" to 2, "3+" to 3).forEach { (label, ta) ->
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(ComposeColor(taColor(ta)))
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(label, fontSize = 10.sp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text("(× 78 m)", fontSize = 10.sp)
        }
    }
}

/**
 * Recenter the map on the track, keeping the current zoom. If every point fits
 * in the current viewport the centroid (bounding-box centre) is used; otherwise
 * the map can't show them all at this zoom, so it centres on the latest point.
 */
private fun focusOnTrack(mapView: MapView, points: List<GpsRsrpPoint>) {
    if (points.isEmpty()) return
    val geos = points.map { GeoPoint(it.lat, it.lon) }
    val track = BoundingBox.fromGeoPoints(geos)
    val visible = mapView.boundingBox
    val covers = visible.latitudeSpan >= track.latitudeSpan &&
        visible.longitudeSpanWithDateLine >= track.longitudeSpanWithDateLine
    val center = if (covers) track.centerWithDateLine else geos.last()
    mapView.controller.animateTo(center)
}

/**
 * Realtime OpenStreetMap view of the GPS track coloured by serving-cell RSRP.
 * Finger interaction on the map is disabled; zoom in / out / focus are driven
 * by the buttons below it. Runs entirely on the UI thread; it only observes the
 * accumulated [points] list and never touches the measurement worker.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun RsrpMap(
    points: List<GpsRsrpPoint>,
    estimate: SiteEstimate? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Live holder so the overlay reads the latest estimate without being rebuilt.
    val estimateState = remember { mutableStateOf<SiteEstimate?>(null) }
    estimateState.value = estimate
    val mapView = remember {
        Configuration.getInstance().userAgentValue = context.packageName
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            // Disable all finger control (pan / pinch-zoom / double-tap zoom).
            setMultiTouchControls(false)
            setOnTouchListener { _, _ -> true }
            controller.setZoom(16.0)
            overlays.add(RsrpOverlay(points) { estimateState.value })
        }
    }
    var centered by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDetach()
        }
    }

    Column(modifier = modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp),
            update = { mv ->
                // Centre once on the first valid fix; afterwards the Focus button drives it.
                val last = points.lastOrNull()
                if (last != null && !centered) {
                    mv.controller.setCenter(GeoPoint(last.lat, last.lon))
                    centered = true
                }
                mv.invalidate()
            }
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = { mapView.controller.zoomIn() }, modifier = Modifier.weight(1f)) {
                Text("Zoom in")
            }
            Button(onClick = { mapView.controller.zoomOut() }, modifier = Modifier.weight(1f)) {
                Text("Zoom out")
            }
            Button(onClick = { focusOnTrack(mapView, points) }, modifier = Modifier.weight(1f)) {
                Text("Focus")
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        MapLegend()
    }
}
