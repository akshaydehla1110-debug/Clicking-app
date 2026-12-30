package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.model.AutomationActionType
import com.example.model.AutomationStep
import com.example.model.InspectedElementInfo
import com.example.model.PendingClickConfirmation
import com.example.model.SelectorType
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.CyanOnContainer
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldOnContainer
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.RoseContainer
import com.example.ui.theme.RoseError
import com.example.ui.theme.RoseOnContainer
import com.example.ui.theme.VioletInfo

@Composable
fun AutomationStepCard(
    index: Int,
    totalCount: Int,
    step: AutomationStep,
    isActiveRunningStep: Boolean,
    onMoveStep: (Int, Int) -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

    val badgeColor = when (step.actionType) {
        AutomationActionType.OPEN_PAGE, AutomationActionType.RELOAD_PAGE, AutomationActionType.GO_BACK -> CyanPrimary
        AutomationActionType.CLICK_ELEMENT, AutomationActionType.WAIT_FOR_ELEMENT, AutomationActionType.TEST_AD_SLOT -> EmeraldSuccess
        AutomationActionType.SCROLL_DOWN, AutomationActionType.SCROLL_UP -> VioletInfo
        AutomationActionType.WAIT, AutomationActionType.SCREENSHOT, AutomationActionType.SCAN_ADS -> AmberWarning
        AutomationActionType.CLOSE_SESSION -> RoseError
    }

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(if (isDragging) 10f else 0f)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = if (isDragging) 1.02f else 1f
                scaleY = if (isDragging) 1.02f else 1f
            },
        shape = RoundedCornerShape(20.dp),
        tintColor = if (isActiveRunningStep) EmeraldSuccess else if (isDragging) CyanPrimary else Color.Transparent
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Drag handle (long press + drag up/down to reorder)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .pointerInput(index, totalCount) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    isDragging = true
                                    dragOffsetY = 0f
                                },
                                onDragCancel = {
                                    isDragging = false
                                    dragOffsetY = 0f
                                },
                                onDragEnd = {
                                    isDragging = false
                                    dragOffsetY = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffsetY += dragAmount.y
                                    val thresholdPx = 110f
                                    if (dragOffsetY > thresholdPx && index < totalCount - 1) {
                                        onMoveStep(index, index + 1)
                                        dragOffsetY -= thresholdPx
                                    } else if (dragOffsetY < -thresholdPx && index > 0) {
                                        onMoveStep(index, index - 1)
                                        dragOffsetY += thresholdPx
                                    }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.DragHandle,
                        contentDescription = "Long press and drag to reorder step ${index + 1}",
                        tint = CyanPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Step number badge
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = badgeColor,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = badgeColor.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = step.actionType.shortCode,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = badgeColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = step.label.ifBlank { step.actionType.label },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = buildStepSummary(step),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Step actions row (48.dp touch targets for Move Up/Down, Edit, Duplicate, Delete)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                    Text(
                        text = "Delay: ${step.delayMs}ms",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CyanPrimary
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { if (index > 0) onMoveStep(index, index - 1) },
                        enabled = index > 0,
                        modifier = Modifier.testTag("move_up_step_$index")
                    ) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { if (index < totalCount - 1) onMoveStep(index, index + 1) },
                        enabled = index < totalCount - 1,
                        modifier = Modifier.testTag("move_down_step_$index")
                    ) {
                        Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("edit_step_$index")
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit step", tint = CyanPrimary, modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = onDuplicate,
                        modifier = Modifier.testTag("duplicate_step_$index")
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate step", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_step_$index")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete step", tint = RoseError, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

private fun buildStepSummary(step: AutomationStep): String = when (step.actionType) {
    AutomationActionType.OPEN_PAGE ->
        "URL: ${step.url.ifBlank { "(profile URL)" }} · Timeout ${step.timeoutSeconds}s · WaitLoad=${step.waitUntilLoaded}"
    AutomationActionType.WAIT ->
        "Wait ${step.delayMs}ms (${String.format("%.1f", step.delayMs / 1000.0)}s)"
    AutomationActionType.SCROLL_DOWN ->
        "Scroll ↓ ${step.scrollDistancePx}px${if (step.scrollTargetY > 0) " → Y=${step.scrollTargetY}px" else ""} · Speed ${step.scrollSpeedMs}ms"
    AutomationActionType.SCROLL_UP ->
        "Scroll ↑ ${step.scrollDistancePx}px${if (step.scrollTargetY > 0) " → Y=${step.scrollTargetY}px" else ""} · Speed ${step.scrollSpeedMs}ms"
    AutomationActionType.CLICK_ELEMENT ->
        "${step.selectorType.name}: ${step.selectorValue.ifBlank { "(missing)" }} · Timeout ${step.timeoutSeconds}s${if (step.confirmClick) " · Confirm" else ""}"
    AutomationActionType.GO_BACK ->
        "Navigate WebView back"
    AutomationActionType.RELOAD_PAGE ->
        "Reload page · Timeout ${step.timeoutSeconds}s"
    AutomationActionType.CLOSE_SESSION ->
        "Close active WebView safely"
    AutomationActionType.WAIT_FOR_ELEMENT ->
        "Wait visible ${step.selectorType.name}: ${step.selectorValue.ifBlank { "(missing)" }} (${step.timeoutSeconds}s)"
    AutomationActionType.SCREENSHOT ->
        "Capture PNG: ${step.screenshotLabel}"
    AutomationActionType.SCAN_ADS ->
        "Scan visible ad containers, coordinates & links · Timeout ${step.timeoutSeconds}s"
    AutomationActionType.TEST_AD_SLOT ->
        "Safe Ad Test [${step.selectorType.name}: ${step.selectorValue.ifBlank { "Auto Slot" }}] · Timeout ${step.timeoutSeconds}s"
}

@Composable
fun ActionEditorDialog(
    initialStep: AutomationStep?,
    defaultUrl: String,
    inspectedElement: InspectedElementInfo?,
    onOpenInspector: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (AutomationStep) -> Unit
) {
    var actionType by remember { mutableStateOf(initialStep?.actionType ?: AutomationActionType.OPEN_PAGE) }
    var label by remember { mutableStateOf(initialStep?.label ?: AutomationActionType.OPEN_PAGE.label) }
    var url by remember { mutableStateOf(initialStep?.url?.ifBlank { defaultUrl } ?: defaultUrl) }
    var timeoutSec by remember { mutableStateOf((initialStep?.timeoutSeconds ?: 15).toString()) }
    var waitUntilLoaded by remember { mutableStateOf(initialStep?.waitUntilLoaded ?: true) }
    var delayMs by remember { mutableStateOf((initialStep?.delayMs ?: 800L).toString()) }
    var scrollDist by remember { mutableStateOf((initialStep?.scrollDistancePx ?: 500).toString()) }
    var scrollTargetY by remember { mutableStateOf((initialStep?.scrollTargetY ?: 0).toString()) }
    var scrollSpeed by remember { mutableStateOf((initialStep?.scrollSpeedMs ?: 450).toString()) }
    var selectorType by remember { mutableStateOf(initialStep?.selectorType ?: SelectorType.CSS) }
    var selectorValue by remember { mutableStateOf(initialStep?.selectorValue ?: "") }
    var confirmClick by remember { mutableStateOf(initialStep?.confirmClick ?: false) }
    var screenshotLabel by remember { mutableStateOf(initialStep?.screenshotLabel ?: "qa_snap") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialStep == null) "Add QA Action" else "Edit QA Action",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Action Type", style = MaterialTheme.typography.labelMedium, color = CyanPrimary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AutomationActionType.entries.forEach { type ->
                        FilterChip(
                            selected = actionType == type,
                            onClick = {
                                actionType = type
                                if (initialStep == null) label = type.label
                            },
                            label = { Text(type.label) },
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }

                Text(
                    text = actionType.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Step Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                when (actionType) {
                    AutomationActionType.OPEN_PAGE -> {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("Target Website URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                        OutlinedTextField(
                            value = timeoutSec,
                            onValueChange = { timeoutSec = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("Page Load Timeout (sec)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Wait until page loaded", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = waitUntilLoaded, onCheckedChange = { waitUntilLoaded = it })
                        }
                    }

                    AutomationActionType.SCROLL_DOWN, AutomationActionType.SCROLL_UP -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = scrollDist,
                                onValueChange = { scrollDist = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text("Distance (px)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = scrollTargetY,
                                onValueChange = { scrollTargetY = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text("Target Y (px)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = scrollSpeed,
                                onValueChange = { scrollSpeed = it.filter { c -> c.isDigit() }.take(4) },
                                label = { Text("Speed (ms)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    AutomationActionType.CLICK_ELEMENT, AutomationActionType.WAIT_FOR_ELEMENT -> {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SelectorType.entries.forEach { st ->
                                FilterChip(
                                    selected = selectorType == st,
                                    onClick = { selectorType = st },
                                    label = { Text(st.label) },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = selectorValue,
                            onValueChange = { selectorValue = it },
                            label = { Text("Selector (${selectorType.label})") },
                            placeholder = {
                                Text(
                                    when (selectorType) {
                                        SelectorType.CSS -> "#submit-btn or .nav-link"
                                        SelectorType.ID -> "inspect-1"
                                        SelectorType.XPATH -> "//button[@id='inspect-1']"
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (inspectedElement != null && !inspectedElement.isBlockedAdElement) {
                                OutlinedButton(
                                    onClick = {
                                        selectorValue = when (selectorType) {
                                            SelectorType.ID -> inspectedElement.elementId.ifBlank { inspectedElement.cssSelector }
                                            SelectorType.CSS -> inspectedElement.cssSelector
                                            SelectorType.XPATH -> inspectedElement.xpath
                                        }
                                    },
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Use Picked Element", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenInspector()
                                },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Inspect", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        OutlinedTextField(
                            value = timeoutSec,
                            onValueChange = { timeoutSec = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("Element Timeout (sec)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (actionType == AutomationActionType.CLICK_ELEMENT) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Prompt click confirmation", style = MaterialTheme.typography.bodySmall)
                                Switch(checked = confirmClick, onCheckedChange = { confirmClick = it })
                            }
                        }
                    }

                    AutomationActionType.TEST_AD_SLOT -> {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SelectorType.entries.forEach { st ->
                                FilterChip(
                                    selected = selectorType == st,
                                    onClick = { selectorType = st },
                                    label = { Text(st.label) },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = selectorValue,
                            onValueChange = { selectorValue = it },
                            label = { Text("Ad Slot Selector (optional for auto-detect)") },
                            placeholder = { Text("#inspect-1 or [data-mock-ad='true'] a") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )

                        Text(
                            text = "Runs real click verification on sandbox/staging placements only; live third-party ads are checked safely without generating artificial clicks.",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldSuccess
                        )

                        OutlinedTextField(
                            value = timeoutSec,
                            onValueChange = { timeoutSec = it.filter { c -> c.isDigit() }.take(3) },
                            label = { Text("Slot Timeout (sec)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Prompt ad-test confirmation", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = confirmClick, onCheckedChange = { confirmClick = it })
                        }
                    }

                    AutomationActionType.RELOAD_PAGE, AutomationActionType.SCAN_ADS -> {
                        OutlinedTextField(
                            value = timeoutSec,
                            onValueChange = { timeoutSec = it.filter { c -> c.isDigit() }.take(3) },
                            label = {
                                Text(
                                    if (actionType == AutomationActionType.SCAN_ADS) "Scan Timeout (sec)"
                                    else "Reload Timeout (sec)"
                                )
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    AutomationActionType.SCREENSHOT -> {
                        OutlinedTextField(
                            value = screenshotLabel,
                            onValueChange = { screenshotLabel = it },
                            label = { Text("Screenshot File Label") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    AutomationActionType.WAIT, AutomationActionType.GO_BACK, AutomationActionType.CLOSE_SESSION -> Unit
                }

                // Configurable Delay (every action supports delay!)
                OutlinedTextField(
                    value = delayMs,
                    onValueChange = { delayMs = it.filter { c -> c.isDigit() }.take(5) },
                    label = {
                        Text(
                            if (actionType == AutomationActionType.WAIT) "Wait Duration (ms)"
                            else "Post-Action Delay (ms)"
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(300L to "0.3s", 1000L to "1s", 2500L to "2.5s", 5000L to "5s").forEach { (ms, lbl) ->
                        FilterChip(
                            selected = delayMs.toLongOrNull() == ms,
                            onClick = { delayMs = ms.toString() },
                            label = { Text(lbl) },
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val saved = AutomationStep(
                        id = initialStep?.id ?: java.util.UUID.randomUUID().toString(),
                        actionType = actionType,
                        label = label.trim().ifBlank { actionType.label },
                        url = url.trim(),
                        timeoutSeconds = (timeoutSec.toIntOrNull() ?: 15).coerceIn(2, 120),
                        waitUntilLoaded = waitUntilLoaded,
                        delayMs = (delayMs.toLongOrNull() ?: 800L).coerceIn(0L, 60_000L),
                        scrollDistancePx = (scrollDist.toIntOrNull() ?: 500).coerceIn(20, 15000),
                        scrollTargetY = (scrollTargetY.toIntOrNull() ?: 0).coerceIn(0, 50000),
                        scrollSpeedMs = (scrollSpeed.toIntOrNull() ?: 450).coerceIn(100, 3000),
                        selectorType = selectorType,
                        selectorValue = selectorValue.trim(),
                        confirmClick = confirmClick,
                        screenshotLabel = screenshotLabel.trim().ifBlank { "qa_snap" }
                    )
                    onSave(saved)
                },
                modifier = Modifier.height(48.dp)
            ) {
                Text("Save Action")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun ElementInspectorCard(
    info: InspectedElementInfo,
    onSaveStep: (AutomationActionType, SelectorType, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var chosenSelector by remember(info.capturedAtMs) {
        mutableStateOf(
            if (info.elementId.isNotBlank()) SelectorType.ID else SelectorType.CSS
        )
    }

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = if (info.isBlockedAdElement) RoseError else EmeraldSuccess
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = CyanPrimary, modifier = Modifier.size(18.dp))
                    Text("Inspected Element", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (info.isVisible) EmeraldContainer else RoseContainer
                ) {
                    Text(
                        text = if (info.isVisible) "VISIBLE" else "HIDDEN",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (info.isVisible) EmeraldOnContainer else RoseOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            InspectorField("Tag", "<${info.tagName.lowercase()}>")
            InspectorField("Element ID", info.elementId.ifBlank { "(none)" })
            InspectorField("CSS Selector", info.cssSelector.ifBlank { "(none)" })
            InspectorField("XPath", info.xpath.ifBlank { "(none)" })
            InspectorField("Text Content", info.textContent.ifBlank { "(empty)" })

            if (info.isBlockedAdElement) {
                Text(
                    text = "Ad Guard Notice: This element appears to belong to a third-party ad container and cannot be saved for automated clicks.",
                    style = MaterialTheme.typography.labelSmall,
                    color = RoseError
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SelectorType.entries.forEach { st ->
                        FilterChip(
                            selected = chosenSelector == st,
                            onClick = { chosenSelector = st },
                            label = { Text(st.label) },
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveStep(AutomationActionType.CLICK_ELEMENT, chosenSelector, false) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save Click Step", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { onSaveStep(AutomationActionType.WAIT_FOR_ELEMENT, chosenSelector, false) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save Wait Step", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorField(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(92.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = CyanPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun ClickConfirmationDialog(
    pending: PendingClickConfirmation,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Confirm QA Element Click") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Step #${pending.stepIndex} requests click confirmation on your test page:",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = pending.selectorLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = CyanPrimary
                )
                Text(
                    text = pending.targetUrl,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, modifier = Modifier.height(48.dp)) {
                Text("Confirm Click")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.height(48.dp)) {
                Text("Cancel Step")
            }
        }
    )
}

@Composable
fun ScreenshotPreviewDialog(
    path: String,
    onDismiss: () -> Unit
) {
    val bitmap = remember(path) { runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Captured QA Screenshot") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Captured QA screenshot",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                } else {
                    Text("Screenshot file could not be decoded ($path).", color = RoseError)
                }
                Text(
                    text = path.substringAfterLast('/'),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Close")
            }
        }
    )
}
