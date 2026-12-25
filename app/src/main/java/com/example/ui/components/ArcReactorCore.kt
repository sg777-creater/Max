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
                        accent.copy(alpha = 0.28f + smoothedLevel * 0.26f),
                        accent.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = baseRadius * 0.96f
                ),
                radius = baseRadius * 0.96f,
                center = center
            )

            // 3D rotating Fibonacci dotted particle sphere (reactive to live voice level)
            val sphereRadius = baseRadius * (0.72f + smoothedLevel * 0.14f) * (0.96f + (pulse - 0.92f) * 0.5f)
            val yaw = (outerRotation * PI / 180.0)
            val cosY = cos(yaw).toFloat()
            val sinY = sin(yaw).toFloat()
            val tilt = 0.34f
            val cosT = cos(tilt)
            val sinT = sin(tilt)
            val dotCount = 220
            val goldenAngle = 2.3999632f

            for (i in 0 until dotCount) {
                val y0 = 1f - (i.toFloat() / (dotCount - 1)) * 2f
                val ringR = kotlin.math.sqrt((1f - y0 * y0).coerceAtLeast(0f))
                val theta = goldenAngle * i
                val x0 = cos(theta) * ringR
                val z0 = sin(theta) * ringR

                // Rotate around Y axis
                val x1 = x0 * cosY + z0 * sinY
                val z1 = -x0 * sinY + z0 * cosY
                // Subtle X tilt for 3D depth
                val y2 = y0 * cosT - z1 * sinT
                val z2 = y0 * sinT + z1 * cosT

                val depth = ((z2 + 1f) * 0.5f).coerceIn(0f, 1f)
                val ripple = if (smoothedLevel > 0.05f) {
                    1f + sin(theta * 3f + outerRotation * 0.15f) * smoothedLevel * 0.08f
                } else {
                    1f
                }
                val px = center.x + x1 * sphereRadius * ripple
                val py = center.y + y2 * sphereRadius * ripple
                val dotSize = (1.1f + depth * 2.1f + smoothedLevel * 0.9f).dp.toPx() * 0.58f
                val dotAlpha = (0.14f + depth * 0.80f).coerceIn(0f, 0.96f)

                drawCircle(
                    color = accent.copy(alpha = dotAlpha),
                    radius = dotSize,
                    center = Offset(px, py)
                )
            }

            // Outer precision tick ring
            val tickRadius = baseRadius * 0.92f
            rotate(degrees = outerRotation * 0.28f, pivot = center) {
                val ticks = 48
                for (i in 0 until ticks) {
                    val angleRad = (i * (360f / ticks)) * (PI / 180.0)
                    val isMajor = i % 4 == 0
                    val innerR = tickRadius - (if (isMajor) 8.dp.toPx() else 3.dp.toPx())
                    val start = Offset(
                        center.x + (cos(angleRad) * innerR).toFloat(),
                        center.y + (sin(angleRad) * innerR).toFloat()
                    )
                    val end = Offset(
                        center.x + (cos(angleRad) * tickRadius).toFloat(),
                        center.y + (sin(angleRad) * tickRadius).toFloat()
                    )
                    drawLine(
                        color = accent.copy(alpha = if (isMajor) 0.52f else 0.16f),
                        start = start,
                        end = end,
                        strokeWidth = if (isMajor) 1.6.dp.toPx() else 0.9.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            // Subtle inner core ring for touch anchor
            val coreRingR = baseRadius * 0.34f + smoothedLevel * baseRadius * 0.05f
            drawCircle(
                color = colorScheme.surface.copy(alpha = 0.72f),
                radius = coreRingR,
                center = center
            )
            drawCircle(
                color = accent.copy(alpha = 0.65f),
                radius = coreRingR,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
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
