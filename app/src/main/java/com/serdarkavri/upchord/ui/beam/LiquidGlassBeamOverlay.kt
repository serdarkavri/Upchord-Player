package com.serdarkavri.upchord.ui.beam

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.playback.beam.BeamPacket
import com.serdarkavri.upchord.playback.beam.UpChordBeamManager
import com.serdarkavri.upchord.playback.beam.UpChordBeamState
import kotlinx.coroutines.delay

private const val LIQUID_GLASS_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float iAccent;

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(iResolution, float2(1.0));
    float2 p = float2((uv.x - 0.5) * 2.0, uv.y);

    // Liquid mercury/glass wave expanding from the top contact point
    float dist = length(float2(p.x * 0.72, p.y * 1.15));
    float ripple = sin(dist * 11.0 - iTime * 4.2) * 0.5 + 0.5;
    float swirl = sin(p.x * 5.0 + iTime * 2.1) * cos(p.y * 4.0 - iTime * 1.6);

    float3 c1 = mix(float3(0.18, 0.74, 1.0), float3(0.22, 0.92, 0.58), iAccent);
    float3 c2 = mix(float3(0.62, 0.42, 1.0), float3(0.16, 0.78, 0.88), iAccent);
    float3 c3 = float3(0.95, 0.98, 1.0);

    float3 base = mix(c1, c2, clamp(uv.x + swirl * 0.25, 0.0, 1.0));
    float specular = pow(clamp(1.0 - dist * 1.15 + ripple * 0.22, 0.0, 1.0), 2.4);
    float3 col = mix(base * 0.36, c3, specular * 0.45);

    // Bright glass rim along the top contact arc
    float topGlow = exp(-uv.y * 5.5) * (0.45 + 0.35 * ripple);
    col += c3 * topGlow * 0.35;

    return half4(col, 0.88);
}
"""

/**
 * Top-edge Liquid Glass overlay for UpChord NFC Tap-to-Share:
 * - On the **Sender** phone: pulses a liquid glass contact wave at the top edge until delivered.
 * - On the **Receiver** phone: blooms a translucent AGSL Liquid Glass card from the top contact
 *   point with the incoming song's cover art, timestamp / local file badge, and 1-tap Play.
 */
@Composable
fun LiquidGlassBeamOverlay(
    onAcceptIncoming: (BeamPacket) -> Unit,
) {
    val sending by UpChordBeamState.sendingTrack.collectAsState()
    val delivered by UpChordBeamState.sendDelivered.collectAsState()
    val incoming by UpChordBeamState.incomingTrack.collectAsState()
    val progress by UpChordBeamState.downloadProgress.collectAsState()

    LaunchedEffect(delivered) {
        if (delivered) {
            delay(1_800L)
            UpChordBeamManager.stopSending()
        }
    }

    val infinite = rememberInfiniteTransition(label = "liquidGlassBeam")
    val time by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 62.83185f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shaderTime",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        // ---- Sender top-edge liquid glass contact wave ----
        AnimatedVisibility(
            visible = sending != null && incoming == null,
            enter = slideInVertically(
                animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
                initialOffsetY = { -it },
            ) + scaleIn(
                initialScale = 0.72f,
                transformOrigin = TransformOrigin(0.5f, 0f),
            ) + fadeIn(tween(220)),
            exit = slideOutVertically(
                animationSpec = tween(240, easing = FastOutSlowInEasing),
                targetOffsetY = { -it },
            ) + fadeOut(tween(200)),
        ) {
            sending?.let { packet ->
                LiquidGlassCard(
                    time = time,
                    accentSuccess = delivered,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (delivered) Icons.Rounded.CheckCircle else Icons.Rounded.Waves,
                                contentDescription = null,
                                tint = if (delivered) Color(0xFF69F0AE) else Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    if (delivered) R.string.nfc_beam_sent else R.string.nfc_beam_sending_title,
                                ),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (delivered) {
                                    packet.title
                                } else {
                                    stringResource(R.string.nfc_beam_sending_subtitle, packet.title)
                                },
                                color = Color.White.copy(alpha = 0.84f),
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                                .clickable { UpChordBeamManager.stopSending() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close),
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        // ---- Receiver Liquid Glass incoming music droplet card ----
        AnimatedVisibility(
            visible = incoming != null,
            enter = slideInVertically(
                animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
                initialOffsetY = { -it },
            ) + scaleIn(
                animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
                initialScale = 0.55f,
                transformOrigin = TransformOrigin(0.5f, 0f),
            ) + fadeIn(tween(220)),
            exit = slideOutVertically(
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                targetOffsetY = { -it },
            ) + scaleOut(
                targetScale = 0.82f,
                transformOrigin = TransformOrigin(0.5f, 0f),
            ) + fadeOut(tween(180)),
        ) {
            incoming?.let { packet ->
                LiquidGlassCard(
                    time = time,
                    accentSuccess = false,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (packet.artworkUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = packet.artworkUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.nfc_beam_received_badge),
                                    color = Color(0xFFB3E5FC),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                Text(
                                    text = packet.title,
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = buildString {
                                    append(packet.artist)
                                    if (packet.isLocalFile) {
                                        if (isNotEmpty()) append(" · ")
                                        append("Wi-Fi P2P")
                                    } else if (packet.positionMs > 1_000L) {
                                        if (isNotEmpty()) append(" · ")
                                        val sec = packet.positionMs / 1000L
                                        append("${sec / 60}:${"%02d".format(sec % 60)}")
                                    }
                                }
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        color = Color.White.copy(alpha = 0.80f),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (progress != null) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { progress ?: 0f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape),
                                color = Color.White,
                                trackColor = Color.White.copy(alpha = 0.22f),
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .clickable { UpChordBeamState.dismissIncoming() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.close),
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1.4f)
                                    .height(40.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable(enabled = progress == null) { onAcceptIncoming(packet) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = Color(0xFF0A0F1A),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.nfc_beam_play_now),
                                        color = Color(0xFF0A0F1A),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidGlassCard(
    time: Float,
    accentSuccess: Boolean,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_GLASS_AGSL) }.getOrNull()
        } else {
            null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .drawBehind {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                    shader.setFloatUniform("iResolution", size.width, size.height)
                    shader.setFloatUniform("iTime", time)
                    shader.setFloatUniform("iAccent", if (accentSuccess) 1f else 0f)
                    drawRect(brush = ShaderBrush(shader))
                } else {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = if (accentSuccess) {
                                listOf(Color(0xE00D3B2E), Color(0xE0134E4A))
                            } else {
                                listOf(Color(0xE0102A43), Color(0xE0241A47))
                            },
                        ),
                    )
                }
                // Dark readability veil inside the glass body
                drawRect(Color.Black.copy(alpha = 0.28f))
            }
            .border(
                BorderStroke(
                    width = 1.25.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.62f),
                            Color.White.copy(alpha = 0.18f),
                        ),
                    ),
                ),
                shape = shape,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        content()
    }
}
