package io.freefall.app.ui

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.freefall.app.R

// ------------------------------------------------------------------ tokens

class Palette(
    val bg: Color, val surface: Color, val surfaceHi: Color, val hairline: Color,
    val text: Color, val text2: Color, val text3: Color,
    val accent: Color, val onAccent: Color, val good: Color, val warn: Color, val bad: Color,
    val segTrack: Color, val segOn: Color,
    val dark: Boolean,
)

val DarkPalette = Palette(
    bg = Color(0xFF000000), surface = Color(0xFF111114), surfaceHi = Color(0xFF1B1B20), hairline = Color(0x1FFFFFFF),
    text = Color(0xFFF5F5F7), text2 = Color(0xFF9A9AA1), text3 = Color(0xFF636368),
    accent = Color(0xFF0A84FF), onAccent = Color.White, good = Color(0xFF30D158), warn = Color(0xFFFFD60A), bad = Color(0xFFFF453A),
    segTrack = Color(0xFF1C1C1E), segOn = Color(0xFF3A3A3C), dark = true,
)
val LightPalette = Palette(
    bg = Color(0xFFF2F2F7), surface = Color(0xFFFFFFFF), surfaceHi = Color(0xFFE5E5EA), hairline = Color(0x1F000000),
    text = Color(0xFF000000), text2 = Color(0xFF6C6C70), text3 = Color(0xFFAEAEB2),
    accent = Color(0xFF007AFF), onAccent = Color.White, good = Color(0xFF248A3D), warn = Color(0xFFB25000), bad = Color(0xFFD70015),
    segTrack = Color(0xFFE3E3E8), segOn = Color(0xFFFFFFFF), dark = false,
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }
val LocalReduceMotion = staticCompositionLocalOf { false }
val pal: Palette @Composable get() = LocalPalette.current

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold),
)

object Type {
    val largeTitle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.8).sp)
    val title = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.5).sp)
    val headline = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp)
    val body = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = (-0.15).sp)
    val callout = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = (-0.1).sp)
    val caption = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
}

object Space { val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp; val xxl = 32.dp }

@Composable
fun FreefallTheme(dark: Boolean, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val reduce = remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    CompositionLocalProvider(LocalPalette provides if (dark) DarkPalette else LightPalette, LocalReduceMotion provides reduce, content = content)
}

// ------------------------------------------------------------------ interaction helpers

@Composable
fun Modifier.pressable(
    description: String? = null, role: Role = Role.Button, enabled: Boolean = true, haptic: Boolean = true, onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "press")
    val feel = LocalHapticFeedback.current
    return this
        .scale(scale)
        .alpha(if (enabled) 1f else 0.4f)
        .semantics { this.role = role; description?.let { contentDescription = it } }
        .clickable(interactionSource = source, indication = null, enabled = enabled) {
            if (haptic) feel.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
}

// ------------------------------------------------------------------ components

enum class ButtonStyle { Primary, Secondary, Destructive }

@Composable
fun PillButton(text: String, style: ButtonStyle = ButtonStyle.Primary, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = pal
    val (bg, fg) = when (style) {
        ButtonStyle.Primary -> p.accent to p.onAccent
        ButtonStyle.Secondary -> p.surfaceHi to p.text
        ButtonStyle.Destructive -> p.bad.copy(alpha = if (p.dark) 0.18f else 0.12f) to p.bad
    }
    Box(
        modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp)).background(bg).pressable(text, enabled = enabled, onClick = onClick).padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, Type.headline.copy(color = fg)) }
}

@Composable
fun Text(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified, maxLines: Int = Int.MAX_VALUE) {
    androidx.compose.foundation.text.BasicText(
        text, modifier, style = if (color == Color.Unspecified) style.copy(color = if (style.color == Color.Unspecified) pal.text else style.color) else style.copy(color = color),
        maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(pal.surface).border(0.5.dp, pal.hairline, shape)) { content() }
}

@Composable
fun Hairline() { Box(Modifier.fillMaxWidth().height(0.5.dp).background(pal.hairline)) }

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), Type.caption.copy(letterSpacing = 0.8.sp), Modifier.padding(start = Space.xs, top = Space.xl, bottom = Space.s), color = pal.text2)
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val p = pal
    val shape = RoundedCornerShape(16.dp)
    Row(modifier.fillMaxWidth().clip(shape).background(p.segTrack).padding(3.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(13.dp))
                    .background(if (on) p.segOn else Color.Transparent)
                    .pressable(label, role = Role.RadioButton) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) { Text(label, Type.callout.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) p.text else p.text2) }
        }
    }
}

@Composable
fun Field(
    value: String, onValue: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, minLines: Int = 1, maxLines: Int = 1,
    secret: Boolean = false, mono: Boolean = false,
) {
    val p = pal
    val style = (if (mono) Type.mono.copy(fontSize = 13.sp) else Type.body).copy(color = p.text)
    BasicTextField(
        value, onValue, modifier.fillMaxWidth(), textStyle = style, cursorBrush = SolidColor(p.accent), minLines = minLines, maxLines = maxLines,
        singleLine = maxLines == 1, visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation('•') else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp)).background(p.surfaceHi).padding(horizontal = Space.l, vertical = 14.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style, color = p.text3)
                inner()
            }
        },
    )
}

@Composable
fun StatusDot(color: Color, size: Dp = 8.dp) { Box(Modifier.size(size).clip(CircleShape).background(color)) }

@Composable
fun Chip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    val p = pal
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp))
            .background(if (selected) p.accent.copy(alpha = 0.16f) else p.surfaceHi)
            .border(0.5.dp, if (selected) p.accent.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(20.dp))
            .pressable(text, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, Type.callout.copy(fontWeight = FontWeight.Medium), color = if (selected) p.accent else p.text) }
}

@Composable
fun CheckRow(done: Boolean, title: String, subtitle: String, onClick: (() -> Unit)?) {
    val p = pal
    val base = Modifier.fillMaxWidth().heightIn(min = 64.dp)
    Row(
        (if (onClick != null && !done) base.pressable(title, onClick = onClick) else base).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(if (done) p.good else Color.Transparent).border(1.5.dp, if (done) p.good else p.text3, CircleShape), contentAlignment = Alignment.Center) {
            if (done) Glyph(Icon.Check, Color.White, 16.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(title, Type.headline, color = if (done) p.text2 else p.text)
            Text(subtitle, Type.callout, color = p.text2)
        }
        if (!done && onClick != null) Glyph(Icon.Chevron, p.text3, 18.dp)
    }
}

// ------------------------------------------------------------------ the orb

enum class OrbMood { Idle, Ready, Working, NeedsOk, Problem, Stopped }

@Composable
fun Orb(mood: OrbMood, modifier: Modifier = Modifier) {
    val p = pal
    val reduce = LocalReduceMotion.current
    val tone = when (mood) {
        OrbMood.Idle, OrbMood.Stopped -> p.text3
        OrbMood.Ready -> p.accent
        OrbMood.Working -> p.accent
        OrbMood.NeedsOk -> p.warn
        OrbMood.Problem -> p.bad
    }
    val spin = !reduce && mood == OrbMood.Working
    val t = rememberInfiniteTransition(label = "orb")
    val breathe by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (mood == OrbMood.Working) 1100 else 3800), RepeatMode.Reverse), label = "breathe")
    val rot by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "rot")
    val k = if (reduce) 0f else breathe
    val level by animateFloatAsState(if (mood == OrbMood.Idle || mood == OrbMood.Stopped) 0.5f else 1f, tween(600), label = "level")
    Canvas(modifier.size(220.dp).semantics { contentDescription = "Freefall status: ${mood.name}" }) {
        val c = center
        val r = size.minDimension / 2f
        val scale = 1f + 0.035f * k
        drawCircle(Brush.radialGradient(listOf(tone.copy(alpha = (0.30f + 0.12f * k) * level), Color.Transparent), c, r), r)
        val body = r * 0.58f * scale
        val hot = Offset(c.x - body * 0.28f, c.y - body * 0.34f)
        drawCircle(
            Brush.radialGradient(
                0f to tone.copy(alpha = 0.95f * level + 0.05f), 0.55f to tone.copy(alpha = 0.55f * level), 1f to tone.copy(alpha = 0.10f * level),
                center = hot, radius = body * 1.45f,
            ),
            body, c,
        )
        drawCircle(Color.White.copy(alpha = 0.16f * level), body * 0.16f, Offset(c.x - body * 0.38f, c.y - body * 0.44f))
        drawCircle(tone.copy(alpha = 0.35f * level), body, c, style = Stroke(1.dp.toPx()))
        if (spin) {
            val ring = body * 1.28f
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, tone, Color.Transparent), c), startAngle = rot, sweepAngle = 140f, useCenter = false,
                topLeft = Offset(c.x - ring, c.y - ring), size = Size(ring * 2, ring * 2), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

// ------------------------------------------------------------------ glyphs (24 x 24 units, drawn, no icon library)

enum class Icon { Mic, Send, Stop, Check, Chevron, Home, Models, Activity, Up, Down, Close, Plus }

@Composable
fun Glyph(kind: Icon, tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val line = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        withTransform({ scale(s, s, Offset.Zero) }) {
            fun poly(vararg pts: Float) {
                val path = Path().apply { moveTo(pts[0], pts[1]); var i = 2; while (i < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 } }
                drawPath(path, tint, style = line)
            }
            when (kind) {
                Icon.Mic -> {
                    drawRoundRect(tint, Offset(9f, 3f), Size(6f, 11f), CornerRadius(3f, 3f), style = line)
                    val arc = Path().apply { moveTo(5.5f, 11f); cubicTo(5.5f, 15.2f, 8.4f, 18f, 12f, 18f); cubicTo(15.6f, 18f, 18.5f, 15.2f, 18.5f, 11f) }
                    drawPath(arc, tint, style = line); poly(12f, 18f, 12f, 21f)
                }
                Icon.Send -> poly(12f, 19f, 12f, 6f, 12f, 6f).also { poly(6.5f, 11.5f, 12f, 6f, 17.5f, 11.5f) }
                Icon.Stop -> drawRoundRect(tint, Offset(6.5f, 6.5f), Size(11f, 11f), CornerRadius(2.5f, 2.5f), style = Fill)
                Icon.Check -> poly(5f, 12.5f, 10f, 17f, 19f, 7f)
                Icon.Chevron -> poly(9f, 6f, 15f, 12f, 9f, 18f)
                Icon.Up -> poly(6f, 14f, 12f, 8f, 18f, 14f)
                Icon.Down -> poly(6f, 10f, 12f, 16f, 18f, 10f)
                Icon.Close -> { poly(7f, 7f, 17f, 17f); poly(17f, 7f, 7f, 17f) }
                Icon.Plus -> { poly(12f, 6f, 12f, 18f); poly(6f, 12f, 18f, 12f) }
                Icon.Home -> { poly(4f, 11f, 12f, 4f, 20f, 11f); poly(6f, 10f, 6f, 20f, 18f, 20f, 18f, 10f) }
                Icon.Models -> {
                    poly(4f, 7f, 20f, 7f); poly(4f, 12f, 20f, 12f); poly(4f, 17f, 20f, 17f)
                    drawCircle(tint, 2.1f, Offset(15f, 7f), style = Fill); drawCircle(tint, 2.1f, Offset(9f, 12f), style = Fill); drawCircle(tint, 2.1f, Offset(14f, 17f), style = Fill)
                }
                Icon.Activity -> poly(3f, 12f, 8f, 12f, 10.5f, 5.5f, 13.5f, 18.5f, 16f, 12f, 21f, 12f)
            }
        }
    }
}

@Composable
fun IconButton(kind: Icon, description: String, tint: Color, background: Color = Color.Transparent, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(background).pressable(description, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Glyph(kind, tint, 22.dp) }
}

@Composable
fun Gap(h: Dp) { Spacer(Modifier.height(h)) }

@Composable
fun HGap(w: Dp) { Spacer(Modifier.width(w)) }
