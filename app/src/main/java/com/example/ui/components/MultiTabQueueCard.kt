package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AutomationProfile
import com.example.model.MultiTabQueueStatusUi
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
fun MultiTabQueueCard(
    queueStatus: MultiTabQueueStatusUi,
    availableProfiles: List<AutomationProfile>,
    activeProfileName: String,
    activeStepsCount: Int,
    loopContinuously: Boolean,
    autoRotateProxyPerTab: Boolean,
    onSaveActiveToQueue: () -> Unit,
    onAddProfileToQueue: (String) -> Unit,
    onRemoveSlot: (Int) -> Unit,
    onMoveSlot: (Int, Int) -> Unit,
    onLoadSlotIntoBuilder: (String) -> Unit,
    onToggleLoop: (Boolean) -> Unit,
    onStartQueue: () -> Unit,
    onPauseQueue: () -> Unit,
    onResumeQueue: () -> Unit,
    onStopQueue: () -> Unit,
    showAddControls: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isRunning = queueStatus.isRunning
    val isPaused = queueStatus.isPaused
    val slots = queueStatus.slots

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        tintColor = if (isRunning) EmeraldSuccess else VioletInfo
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tab,
                        contentDescription = null,
                        tint = VioletInfo,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Multi-Tab Automation Queue (${slots.size}/4+)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Save 2–4 automations; runs #1 → #${slots.size.coerceAtLeast(2)} automatically in separate tabs" +
                                if (autoRotateProxyPerTab) " with rotated proxy per tab." else ".",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isRunning) EmeraldContainer else CyanContainer
                ) {
                    Text(
                        text = when {
                            isPaused -> "PAUSED"
                            isRunning -> "CYCLE #${queueStatus.currentCycleNumber}"
                            else -> "${slots.size} SLOTS"
                        },
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = if (isRunning) EmeraldOnContainer else CyanOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (showAddControls) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onSaveActiveToQueue,
                        enabled = !isRunning && activeStepsCount > 0,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("save_add_to_queue_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.SaveAs, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Save '${activeProfileName.take(14)}' as #${slots.size + 1}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Quick-add chips from already saved profiles
                if (availableProfiles.isNotEmpty() && !isRunning) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Quick-Add Saved Automation to Queue:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            availableProfiles.forEach { prof ->
                                val alreadyQueued = slots.any { it.profileId == prof.id }
                                FilterChip(
                                    selected = alreadyQueued,
                                    onClick = { onAddProfileToQueue(prof.id) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    },
                                    label = { Text("${prof.name} (${prof.steps.size})") },
                                    modifier = Modifier.height(48.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Numbered Queue Slots (#1, #2, #3, #4)
            if (slots.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Queue empty. Record steps for Website #1 above and tap 'Save as #1', then repeat for #2, #3, #4.",
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    slots.forEachIndexed { idx, slot ->
                        val isSlotActive = isRunning && queueStatus.currentSlotIndex == idx
                        val badgeColor = when {
                            isSlotActive -> EmeraldSuccess
                            slot.status == "COMPLETED" -> CyanPrimary
                            slot.status == "FAILED" || slot.status == "TIMED_OUT" -> RoseError
                            else -> VioletInfo
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSlotActive) {
                                EmeraldContainer.copy(alpha = 0.32f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(badgeColor.copy(alpha = 0.22f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "#${slot.slotNumber}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = badgeColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = slot.profileName,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = badgeColor.copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                text = if (isSlotActive) "STEP ${slot.currentStepIndex}/${slot.stepsCount}" else slot.status,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                color = badgeColor,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Text(
                                        text = buildString {
                                            append("${slot.stepsCount} steps · ${slot.targetUrl}")
                                            slot.assignedTabId?.let { append(" · Tab #$it") }
                                            slot.assignedProxy?.let { append(" · $it") }
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (!isRunning) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { onLoadSlotIntoBuilder(slot.profileId) },
                                            modifier = Modifier.testTag("queue_edit_slot_$idx")
                                        ) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "Edit slot ${slot.slotNumber}", tint = CyanPrimary, modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(
                                            onClick = { if (idx > 0) onMoveSlot(idx, idx - 1) },
                                            enabled = idx > 0,
                                            modifier = Modifier.testTag("queue_up_slot_$idx")
                                        ) {
                                            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move slot up", modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(
                                            onClick = { if (idx < slots.lastIndex) onMoveSlot(idx, idx + 1) },
                                            enabled = idx < slots.lastIndex,
                                            modifier = Modifier.testTag("queue_down_slot_$idx")
                                        ) {
                                            Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move slot down", modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(
                                            onClick = { onRemoveSlot(idx) },
                                            modifier = Modifier.testTag("queue_remove_slot_$idx")
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Remove slot ${slot.slotNumber}", tint = RoseError, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Continuous Queue Loop Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Repeat All Tabs Continuously (#1 → #${slots.size.coerceAtLeast(2)} → #1)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (loopContinuously) "Keeps rotating through every tab until STOP" else "Runs #1 → #N once and stops",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = loopContinuously,
                    onCheckedChange = onToggleLoop,
                    enabled = !isRunning,
                    modifier = Modifier.testTag("queue_loop_switch")
                )
            }

            if (isRunning || queueStatus.lastError != null) {
                Text(
                    text = queueStatus.lastError?.let { "Queue note: $it" } ?: queueStatus.currentActionLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = if (queueStatus.lastError != null) AmberWarning else EmeraldSuccess
                )
            }

            // Queue Runner Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isRunning) {
                    Button(
                        onClick = onStartQueue,
                        enabled = slots.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("start_multi_tab_queue_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Run Numbered Tabs (#1→#${slots.size.coerceAtLeast(1)})")
                    }
                } else if (isPaused) {
                    Button(
                        onClick = onResumeQueue,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("resume_multi_tab_queue_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Resume Tabs")
                    }
                } else {
                    FilledTonalButton(
                        onClick = onPauseQueue,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("pause_multi_tab_queue_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Pause Queue")
                    }
                }

                if (isRunning) {
                    Button(
                        onClick = onStopQueue,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoseContainer,
                            contentColor = RoseOnContainer
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("stop_multi_tab_queue_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("STOP")
                    }
                }
            }
        }
    }
}
