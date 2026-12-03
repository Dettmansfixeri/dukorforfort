package se.dettmansfixeri.dukorforfort

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Vad som var fel när man tryckte Markera. Plats för sex. */
enum class MarkKind(val label: String) {
    SPEED("Fel hastighet"),
    PLACE("Fel plats för skylten"),
    EXIT("Avfart"),
    MISSING("Skylt saknas"),
    TEMP("Tillfällig skylt / vägarbete"),
    OTHER("Annat"),
}

private val Panel = Color(0xFF1E1E1E)
private val Tile = Color(0xFF333333)
private val SignRed = Color(0xFFE53935)

/**
 * Rutan efter Markera: sex stora knappar med bild. "Fel plats för skylten" byts mot
 * "Skylten står HÄR" (tryck när du passerar den riktiga skylten) och "Hann inte".
 */
@Composable
fun MarkPicker() {
    val picker by EventLog.picker.collectAsStateWithLifecycle()
    val left by EventLog.countdown.collectAsStateWithLifecycle()
    if (picker == EventLog.Picker.NONE) return
    Dialog(onDismissRequest = { EventLog.closePicker() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(16.dp)).background(Panel).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (picker == EventLog.Picker.CHOOSE) {
                Text("Vad var fel?" + if (left > 0) "  ($left s)" else "", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                MarkKind.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { k -> KindButton(k, Modifier.weight(1f)) }
                    }
                }
            } else {
                Text("Tryck när du passerar den riktiga skylten", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    color = Color.White, textAlign = TextAlign.Center)
                BigButton("Skylten står HÄR", Color(0xFF1565C0), Modifier.fillMaxWidth().height(160.dp)) { EventLog.placeHere() }
                BigButton("Hann inte", Tile, Modifier.fillMaxWidth().height(80.dp)) { EventLog.closePicker() }
            }
        }
    }
}

@Composable
private fun BigButton(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(color).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
    }
}

@Composable
private fun KindButton(k: MarkKind, modifier: Modifier) {
    Column(
        modifier.height(150.dp).clip(RoundedCornerShape(14.dp)).background(Tile).clickable { EventLog.choose(k) }.padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) { Picture(k) }
        Text(k.label, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center, lineHeight = 18.sp)
    }
}

/** Bilden på knappen. */
@Composable
private fun Picture(k: MarkKind) {
    val ctx = LocalContext.current
    fun sign(limit: Int?, px: Int) = SignPainter.signBitmap(ctx, limit, px).asImageBitmap()
    when (k) {
        // Skylt med överstruken siffra.
        MarkKind.SPEED -> {
            val bmp = remember { sign(70, 200) }
            Box(Modifier.size(84.dp)) {
                Image(bmp, null, Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize()) {
                    drawLine(SignRed, Offset(size.width * 0.12f, size.height * 0.88f), Offset(size.width * 0.88f, size.height * 0.12f),
                        strokeWidth = size.width * 0.1f, cap = StrokeCap.Round)
                }
            }
        }
        // Liten skylt och en pil framåt: skylten borde stått längre fram.
        MarkKind.PLACE -> {
            val bmp = remember { sign(50, 140) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(bmp, null, Modifier.size(50.dp))
                Canvas(Modifier.size(34.dp)) {
                    val y = size.height / 2
                    drawLine(Color.White, Offset(0f, y), Offset(size.width * 0.9f, y), strokeWidth = size.width * 0.14f, cap = StrokeCap.Round)
                    drawLine(Color.White, Offset(size.width * 0.55f, y - size.height * 0.3f), Offset(size.width * 0.9f, y), strokeWidth = size.width * 0.14f, cap = StrokeCap.Round)
                    drawLine(Color.White, Offset(size.width * 0.55f, y + size.height * 0.3f), Offset(size.width * 0.9f, y), strokeWidth = size.width * 0.14f, cap = StrokeCap.Round)
                }
            }
        }
        // Väg som delar sig: rakt fram är rätt, avfarten åt höger.
        MarkKind.EXIT -> Canvas(Modifier.size(84.dp)) {
            val w = size.width; val h = size.height
            val road = Color(0xFF8A8A8A)
            drawLine(road, Offset(w * 0.4f, h), Offset(w * 0.4f, 0f), strokeWidth = w * 0.24f)
            drawLine(road, Offset(w * 0.4f, h * 0.6f), Offset(w * 0.92f, h * 0.1f), strokeWidth = w * 0.18f)
            drawLine(Color.White, Offset(w * 0.4f, h * 0.95f), Offset(w * 0.4f, h * 0.12f), strokeWidth = w * 0.06f, cap = StrokeCap.Round)
            val p = Path().apply { moveTo(w * 0.4f, 0f); lineTo(w * 0.28f, h * 0.18f); lineTo(w * 0.52f, h * 0.18f); close() }
            drawPath(p, Color.White)
        }
        // Tom skylt med frågetecken.
        MarkKind.MISSING -> Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color.White, radius = size.minDimension / 2)
                drawCircle(SignRed, radius = size.minDimension / 2 - size.minDimension * 0.06f, style = Stroke(size.minDimension * 0.12f))
            }
            Text("?", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.Black)
        }
        // Gul varningstriangel: vägarbete.
        MarkKind.TEMP -> Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val t = Path().apply { moveTo(w / 2, h * 0.08f); lineTo(w * 0.96f, h * 0.9f); lineTo(w * 0.04f, h * 0.9f); close() }
                drawPath(t, Color(0xFFFFC800))
                drawPath(t, SignRed, style = Stroke(w * 0.08f))
            }
            Text("!", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.Black, modifier = Modifier.padding(top = 14.dp))
        }
        MarkKind.OTHER -> Text("…", fontSize = 56.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}
