package net.trihardgaming.fuellog.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
fun ScreenHeader(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        Text(
            title.uppercase(Locale.US),
            color = Amber,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.6.sp
        )
        if (subtitle != null) {
            Text(subtitle, color = TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Surface1)
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
fun StatCard(label: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Surface1)
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(label.uppercase(Locale.US), color = TextDim, fontSize = 10.sp, letterSpacing = 1.sp)
            Text(value, color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (sub != null) Text(sub, color = TextDim, fontSize = 11.sp)
        }
    }
}

@Composable
fun KeyValueRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = TextMain) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextDim, fontSize = 13.sp)
        Text(value, color = valueColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun Sparkline(values: List<Double>, modifier: Modifier = Modifier) {
    Canvas(modifier.height(36.dp).fillMaxWidth()) {
        if (values.size < 2) return@Canvas
        val min = values.min()
        val max = values.max()
        val span = (max - min).coerceAtLeast(0.5)
        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * stepX
            val y = size.height - ((v - min) / span * size.height * 0.85f).toFloat() - size.height * 0.05f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Teal, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        // last point marker
        val lastX = (values.size - 1) * stepX
        val lastY = size.height - ((values.last() - min) / span * size.height * 0.85f).toFloat() - size.height * 0.05f
        drawCircle(Amber, radius = 3.dp.toPx(), center = Offset(lastX, lastY))
    }
}

@Composable
fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Amber else Surface2)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text,
            color = if (selected) androidx.compose.ui.graphics.Color.Black else TextDim,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
fun Hint(text: String) {
    Text(
        text,
        color = TextDim,
        fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
        textAlign = TextAlign.Center
    )
}

@Composable
fun Divider() {
    Canvas(Modifier.fillMaxWidth().height(1.dp).padding(vertical = 0.dp)) {
        drawRect(color = androidx.compose.ui.graphics.Color(0xFF232A33), size = size)
    }
}
