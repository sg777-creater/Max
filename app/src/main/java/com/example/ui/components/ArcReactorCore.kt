package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardVoice
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.AssistantPhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ArcReactorCore(
    phase: AssistantPhase,
    audioLevel: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val targetAccent = when (phase) {
        AssistantPhase.LISTENING, AssistantPhase.DICTATING -> colorScheme.secondary
        AssistantPhase.EXECUTING -> colorScheme.tertiary
        AssistantPhase.ERROR -> colorScheme.error
        AssistantPhase.THINKING -> colorScheme.primary
        AssistantPhase.SPEAKING -> colorScheme.primary
        AssistantPhase.STANDBY -> colorScheme.primary
    }
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(260),
        label = "orb_accent"
    )

    val smoothedLevel by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 400f),
        label = "rms_level"
    )

    val spinDuration = when (phase) {
        AssistantPhase.THINKING -> 2200
        AssistantPhase.LISTENING, AssistantPhase.DICTATING -> 5200
        AssistantPhase.SPEAKING -> 3800
        AssistantPhase.EXECUTING -> 2600
        else -> 12000
    }

    val infiniteTransition = rememberInfiniteTransition(label = "arc_transition")
    val outerRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(spinDuration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "outer_rot"
    )
    val innerRotation by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween((spinDuration * 0.72f).toInt().coerceAtLeast(1000), easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inner_rot"
    )
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (phase == AssistantPhase.STANDBY) 2100 else 650,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "core_pulse"
    )

    val backdropAlpha = if (phase == AssistantPhase.STANDBY) 0.42f else 0.62f
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_reactor_backdrop_1798176252788)
    } else {
        null
    }

    Box(
        modifier = modifier
            .size(252.dp)
            .clip(CircleShape),
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = R.drawable.img_reactor_backdrop_1798176252788,
            contentDescription = null,
            placeholder = previewPainter,
            error = previewPainter,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .alpha(backdropAlpha)
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension / 2f
            val levelBoost = smoothedLevel * baseRadius * 0.10f

            // Ambient radial reactor glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.34f + smoothedLevel * 0.22f),
                        accent.copy(alpha = 0.10f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = baseRadius * 0.95f
                ),
                radius = baseRadius * 0.95f,
                center = center
            )

            // Outer precision tick ring
            val tickRadius = baseRadius * 0.89f
            rotate(degrees = outerRotation * 0.35f, pivot = center) {
                val ticks = 48
                for (i in 0 until ticks) {
                    val angleRad = (i * (360f / ticks)) * (PI / 180.0)
                    val isMajor = i % 4 == 0
                    val innerR = tickRadius - (if (isMajor) 10.dp.toPx() else 4.dp.toPx())
                    val start = Offset(
                        center.x + (cos(angleRad) * innerR).toFloat(),
                        center.y + (sin(angleRad) * innerR).toFloat()
                    )
                    val end = Offset(
                        center.x + (cos(angleRad) * tickRadius).toFloat(),
                        center.y + (sin(angleRad) * tickRadius).toFloat()
                    )
                    drawLine(
                        color = accent.copy(alpha = if (isMajor) 0.72f else 0.25f),
                        start = start,
                        end = end,
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            // Counter-rotating arc segments
            val arcOuterRadius = baseRadius * 0.75f + levelBoost * 0.4f
            rotate(degrees = outerRotation, pivot = center) {
                val arcSize = Size(arcOuterRadius * 2f, arcOuterRadius * 2f)
                val topLeft = Offset(center.x - arcOuterRadius, center.y - arcOuterRadius)
                listOf(0f, 120f, 240f).forEach { startAngle ->
                    drawArc(
                        color = accent.copy(alpha = 0.85f),
                        startAngle = startAngle,
                        sweepAngle = 72f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // Inner fast arc ring
            val arcInnerRadius = baseRadius * 0.60f + levelBoost * 0.55f
            rotate(degrees = innerRotation, pivot = center) {
                val arcSize = Size(arcInnerRadius * 2f, arcInnerRadius * 2f)
                val topLeft = Offset(center.x - arcInnerRadius, center.y - arcInnerRadius)
                listOf(25f, 145f, 265f).forEach { startAngle ->
                    drawArc(
                        color = accent.copy(alpha = 0.55f),
                        startAngle = startAngle,
                        sweepAngle = 54f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // Pulsing energy ring
            val energyRadius = baseRadius * 0.43f * pulse + levelBoost
            drawCircle(
                color = accent.copy(alpha = 0.30f),
                radius = energyRadius + 6.dp.toPx(),
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.90f),
                        accent.copy(alpha = 0.25f),
                        colorScheme.surface.copy(alpha = 0.94f)
                    ),
                    center = center,
                    radius = baseRadius * 0.42f
                ),
                radius = baseRadius * 0.42f,
                center = center
            )
            drawCircle(
                color = accent,
                radius = baseRadius * 0.42f,
                center = center,
                style = Stroke(width = 2.5.dp.toPx())
            )
        }

        val actionDesc = when (phase) {
            AssistantPhase.LISTENING, AssistantPhase.DICTATING -> "Stop listening"
            AssistantPhase.SPEAKING -> "Stop speaking"
            else -> "Tap Max AI core to speak"
        }

        Box(
            modifier = Modifier
                .size(116.dp)
                .clip(CircleShape)
                .testTag("arc_reactor_button")
                .semantics { contentDescription = actionDesc }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = accent),
                    role = Role.Button,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            val icon = when (phase) {
                AssistantPhase.LISTENING -> Icons.Rounded.Stop
                AssistantPhase.DICTATING -> Icons.Rounded.KeyboardVoice
                AssistantPhase.THINKING -> Icons.Rounded.AutoAwesome
                AssistantPhase.SPEAKING -> Icons.Rounded.GraphicEq
                AssistantPhase.EXECUTING -> Icons.Rounded.GraphicEq
                AssistantPhase.ERROR -> Icons.Rounded.PriorityHigh
                AssistantPhase.STANDBY -> Icons.Rounded.Mic
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colorScheme.onBackground,
                modifier = Modifier.size(40.dp)
            )
        }
    }
}
