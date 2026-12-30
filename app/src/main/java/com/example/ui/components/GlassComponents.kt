package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AppDestination
import com.example.ui.theme.AuroraCyan
import com.example.ui.theme.AuroraDeepBlue
import com.example.ui.theme.AuroraMagenta
import com.example.ui.theme.AuroraViolet
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.GlassRimBottom
import com.example.ui.theme.GlassRimCyan
import com.example.ui.theme.GlassRimTop
import com.example.ui.theme.GlassWhiteBottom
import com.example.ui.theme.GlassWhiteTop
import com.example.ui.theme.ObsidianCanvas

/**
 * Full-bleed luminous aurora mesh backdrop inspired by iPhone 18 Liquid Glass.
 * Translucent glass panels float above these soft radial light refractions.
 */
@Composable
fun LiquidGlassBackdrop(
    darkTheme: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (darkTheme) ObsidianCanvas else Color(0xFFEAF2FF))
            .drawBehind {
                val w = size.width
                val h = size.height
                if (darkTheme) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0xFF060C1D), Color(0xFF040711), Color(0xFF070516))
                        )
                    )
                    // Top-left ice-cyan glass caustic
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(AuroraCyan.copy(alpha = 0.42f), Color.Transparent),
                            center = Offset(w * 0.12f, h * 0.08f),
                            radius = w * 0.85f
                        ),
                        center = Offset(w * 0.12f, h * 0.08f),
                        radius = w * 0.85f
                    )
                    // Top-right royal violet refraction
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(AuroraViolet.copy(alpha = 0.40f), Color.Transparent),
                            center = Offset(w * 0.92f, h * 0.18f),
                            radius = w * 0.78f
                        ),
                        center = Offset(w * 0.92f, h * 0.18f),
                        radius = w * 0.78f
                    )
                    // Mid-screen deep sapphire lift
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(AuroraDeepBlue.copy(alpha = 0.55f), Color.Transparent),
                            center = Offset(w * 0.50f, h * 0.54f),
                            radius = w * 0.95f
                        ),
                        center = Offset(w * 0.50f, h * 0.54f),
                        radius = w * 0.95f
                    )
                    // Bottom magenta-cyan liquid glow behind floating pill bar
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(AuroraMagenta.copy(alpha = 0.25f), Color.Transparent),
                            center = Offset(w * 0.22f, h * 0.92f),
                            radius = w * 0.70f
                        ),
                        center = Offset(w * 0.22f, h * 0.92f),
                        radius = w * 0.70f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(CyanPrimary.copy(alpha = 0.20f), Color.Transparent),
                            center = Offset(w * 0.82f, h * 0.90f),
                            radius = w * 0.65f
                        ),
                        center = Offset(w * 0.82f, h * 0.90f),
                        radius = w * 0.65f
                    )
                } else {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x6638BDF8), Color.Transparent),
                            center = Offset(w * 0.15f, h * 0.10f),
                            radius = w * 0.85f
                        ),
                        center = Offset(w * 0.15f, h * 0.10f),
                        radius = w * 0.85f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x558B5CF6), Color.Transparent),
                            center = Offset(w * 0.88f, h * 0.24f),
                            radius = w * 0.75f
                        ),
                        center = Offset(w * 0.88f, h * 0.24f),
                        radius = w * 0.75f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x4406B6D4), Color.Transparent),
                            center = Offset(w * 0.70f, h * 0.90f),
                            radius = w * 0.75f
                        ),
                        center = Offset(w * 0.70f, h * 0.90f),
                        radius = w * 0.75f
                    )
                }
            },
        content = content
    )
}

/**
 * Reusable iPhone 18 Liquid Glass panel with specular rim gradient and top sheen.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    tintColor: Color = Color.Transparent,
    content: @Composable BoxScope.() -> Unit
) {
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            GlassRimTop,
            if (tintColor != Color.Transparent) tintColor.copy(alpha = 0.50f) else GlassRimCyan,
            GlassRimBottom
        )
    )
    val fillBrush = Brush.verticalGradient(
        colors = listOf(
            GlassWhiteTop.copy(alpha = 0.22f),
            GlassWhiteBottom.copy(alpha = 0.07f)
        )
    )
    Surface(
        modifier = modifier,
        shape = shape,
        color = Color(0x940B1324),
        border = BorderStroke(1.dp, rimBrush),
        tonalElevation = 0.dp,
        shadowElevation = 10.dp
    ) {
        Box(
            modifier = Modifier
                .background(fillBrush)
                .then(
                    if (tintColor != Color.Transparent) {
                        Modifier.background(
                            Brush.radialGradient(
                                colors = listOf(tintColor.copy(alpha = 0.24f), Color.Transparent),
                                radius = 560f
                            )
                        )
                    } else {
                        Modifier
                    }
                ),
            content = content
        )
    }
}

@Composable
fun GlassPillBadge(
    text: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    leadingDot: Boolean = false
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = accentColor.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.42f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingDot) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Floating iPhone 18 Liquid Glass Pill Bottom Navigation Bar.
 * Respects WindowInsets.navigationBars and guarantees >= 48.dp touch targets.
 */
@Composable
fun LiquidGlassBottomBar(
    destinations: List<AppDestination>,
    currentDestination: AppDestination,
    iconFor: (AppDestination, Boolean) -> ImageVector,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(999.dp),
            color = Color(0xBD0A1324),
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0x88FFFFFF),
                        Color(0x4D5CE1FF),
                        Color(0x28FFFFFF)
                    )
                )
            ),
            shadowElevation = 20.dp
        ) {
            Row(
                modifier = Modifier
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0x2EFFFFFF), Color(0x0AFFFFFF))
                        )
                    )
                    .padding(horizontal = 5.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                destinations.forEach { dest ->
                    val selected = currentDestination == dest
                    val scale by animateFloatAsState(
                        targetValue = if (selected) 1.04f else 1f,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "nav_scale"
                    )
                    val pillColor by animateColorAsState(
                        targetValue = if (selected) Color(0x3D5CE1FF) else Color.Transparent,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "nav_pill"
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) Color(0xFFE8FAFF) else Color(0xFF94A3B8),
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "nav_fg"
                    )

                    val compactLabel = when {
                        dest == AppDestination.VPN && destinations.size >= 6 -> "VPN"
                        else -> dest.label
                    }

                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .scale(scale)
                            .clip(RoundedCornerShape(999.dp))
                            .background(pillColor)
                            .then(
                                if (selected) {
                                    Modifier.background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color(0x36FFFFFF), Color.Transparent)
                                        )
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable(
                                interactionSource = interaction,
                                indication = ripple(bounded = true, color = CyanPrimary),
                                onClick = { onSelect(dest) }
                            )
                            .testTag("nav_${dest.route}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = iconFor(dest, selected),
                                    contentDescription = dest.label,
                                    tint = contentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                                if (selected && dest == AppDestination.AGENT) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF34D399))
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = compactLabel,
                                color = contentColor,
                                fontSize = if (destinations.size >= 6) 9.sp else 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
