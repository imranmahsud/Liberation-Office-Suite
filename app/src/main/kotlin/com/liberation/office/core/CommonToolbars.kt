package com.liberation.office.core

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.StayCurrentPortrait
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AutoRotatePill(
    autoRotateEnabled: Boolean,
    isLandscapeNow: Boolean,
    onToggleAutoRotate: () -> Unit,
    onFlipLockedOrientation: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(16.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggleAutoRotate)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (autoRotateEnabled) Icons.Default.ScreenRotation else Icons.Default.ScreenLockRotation,
                contentDescription = "Auto Rotate",
                tint = if (autoRotateEnabled) Color(0xFF38BDF8) else Color(0xFFFBBF24),
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (autoRotateEnabled) "Auto" else "Locked",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
        if (!autoRotateEnabled) {
            IconButton(
                onClick = onFlipLockedOrientation,
                modifier = Modifier.size(26.dp)
            ) {
                Icon(
                    imageVector = if (isLandscapeNow) Icons.Default.StayCurrentPortrait else Icons.Default.StayCurrentLandscape,
                    contentDescription = "Flip Orientation",
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
fun UndoRedoButtons(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Undo,
                contentDescription = "Undo",
                tint = if (canUndo) Color.White else Color(0xFF475569),
                modifier = Modifier.size(18.dp)
            )
        }
        IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Redo,
                contentDescription = "Redo",
                tint = if (canRedo) Color.White else Color(0xFF475569),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun PageFormatBadge(
    pageSetup: PageSetupSpec,
    zoomPercent: Int,
    onClick: () -> Unit
) {
    val orientLabel = if (pageSetup.orientation == PageOrientation.PORTRAIT) "Portrait" else "Landscape"
    Surface(
        onClick = onClick,
        color = Color(0xFF1E293B),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF334155))
    ) {
        Text(
            text = "${pageSetup.preset.name} $orientLabel • ${zoomPercent}%",
            color = Color(0xFFCBD5E1),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

val STANDARD_OFFICE_COLORS = listOf(
    0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF1E293B.toInt(), 0xFF475569.toInt(),
    0xFFDC2626.toInt(), 0xFFEA580C.toInt(), 0xFFD97706.toInt(), 0xFF16A34A.toInt(),
    0xFF0D9488.toInt(), 0xFF2563EB.toInt(), 0xFF4F46E5.toInt(), 0xFF9333EA.toInt(),
    0xFFFEE2E2.toInt(), 0xFFFEF3C7.toInt(), 0xFFDCFCE7.toInt(), 0xFFDBEAFE.toInt()
)

val STANDARD_OFFICE_FONTS = listOf(
    "Calibri", "Arial", "Times New Roman", "Georgia", "Verdana", "Courier New", "Segoe UI"
)

@Composable
fun ColorPaletteRow(
    selectedColorArgb: Int?,
    onSelectColor: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (argb in STANDARD_OFFICE_COLORS) {
            val selected = selectedColorArgb == argb
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(
                        width = if (selected) 2.5.dp else 1.dp,
                        color = if (selected) Color(0xFF38BDF8) else Color(0xFF64748B),
                        shape = CircleShape
                    )
                    .clickable { onSelectColor(argb) }
            )
        }
    }
}

@Composable
fun PageSetupDialog(
    initialSetup: PageSetupSpec,
    allowSlidePresets: Boolean = false,
    onDismiss: () -> Unit,
    onApply: (PageSetupSpec) -> Unit
) {
    var preset by remember { mutableStateOf(initialSetup.preset) }
    var orientation by remember { mutableStateOf(initialSetup.orientation) }
    var marginStyle by remember { mutableStateOf("Normal") }

    val availablePresets = if (allowSlidePresets) {
        listOf(
            PaperSizePreset.A4,
            PaperSizePreset.WIDESCREEN_16_9,
            PaperSizePreset.STANDARD_4_3,
            PaperSizePreset.LETTER
        )
    } else {
        listOf(
            PaperSizePreset.A4,
            PaperSizePreset.LETTER,
            PaperSizePreset.LEGAL,
            PaperSizePreset.A3,
            PaperSizePreset.A5
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Page Setup (Fixed Document Layout)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Layout is locked to physical paper dimensions and never reflowed for phone screens.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LiberationColors.TextSecondary
                )
                Text("Paper Size", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (p in availablePresets) {
                        FilterChip(
                            selected = preset == p,
                            onClick = { preset = p },
                            label = { Text(p.displayName, fontSize = 11.sp) }
                        )
                    }
                }
                Text("Orientation", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = orientation == PageOrientation.PORTRAIT,
                        onClick = { orientation = PageOrientation.PORTRAIT },
                        label = { Text("Portrait") }
                    )
                    FilterChip(
                        selected = orientation == PageOrientation.LANDSCAPE,
                        onClick = { orientation = PageOrientation.LANDSCAPE },
                        label = { Text("Landscape") }
                    )
                }
                if (!allowSlidePresets) {
                    Text("Margins", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (label in listOf("Normal", "Narrow")) {
                            FilterChip(
                                selected = marginStyle == label,
                                onClick = { marginStyle = label },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val base = initialSetup.withPreset(preset, orientation)
                val margins = when {
                    allowSlidePresets -> MarginsPt.ZERO
                    marginStyle == "Narrow" -> MarginsPt.NARROW_HALF_INCH
                    else -> MarginsPt.NORMAL_1_INCH
                }
                onApply(base.copy(margins = margins))
            }) {
                Text("Apply")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Compact collapsible chrome header shared across Tabulator, Worder, and Presenter.
 * Uses WindowInsets.safeDrawing for top+horizontal so content NEVER overlaps status bars
 * or landscape navigation bars, and collapses options into an expandable drawer.
 */
@Composable
fun CollapsibleTopChrome(
    title: String,
    accentColor: Color,
    pillText: String,
    isToolsExpanded: Boolean,
    onBackToHub: () -> Unit,
    onPillClick: () -> Unit,
    onToggleTools: () -> Unit,
    onCollapseToFullscreen: () -> Unit,
    quickActions: @Composable RowScope.() -> Unit = {},
    collapsibleContent: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LiberationColors.SlateSurface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackToHub, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.GridView, contentDescription = "Hub", tint = accentColor, modifier = Modifier.size(18.dp))
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            )
            Surface(
                onClick = onPillClick,
                color = accentColor.copy(alpha = 0.22f),
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = 0.75f))
            ) {
                Text(
                    text = pillText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            quickActions()
            Surface(
                onClick = onToggleTools,
                color = if (isToolsExpanded) accentColor.copy(alpha = 0.28f) else Color(0xFF1E293B),
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isToolsExpanded) accentColor else Color(0xFF334155)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Tools",
                        tint = if (isToolsExpanded) accentColor else Color(0xFFCBD5E1),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        imageVector = if (isToolsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            IconButton(onClick = onCollapseToFullscreen, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Default.Fullscreen,
                    contentDescription = "Fullscreen",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = isToolsExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = collapsibleContent
            )
        }
    }
}

@Composable
fun FloatingRestoreChromePill(
    pillText: String,
    accentColor: Color,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onRestore,
        color = Color(0xCC0F172A),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = 0.7f)),
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(Icons.Default.FullscreenExit, contentDescription = "Show Bar", tint = accentColor, modifier = Modifier.size(15.dp))
            Text(pillText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
fun ChromeToolChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) accentColor.copy(alpha = 0.25f) else Color(0xFF1E293B),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (selected) accentColor else Color(0xFF334155)
        )
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}
