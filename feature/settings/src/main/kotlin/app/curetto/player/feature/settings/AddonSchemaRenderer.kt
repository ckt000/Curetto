package app.curetto.player.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.byValue
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.curetto.addon.api.ActionButton
import app.curetto.addon.api.ActionTrigger
import app.curetto.addon.api.AddonCardSection
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonEffect
import app.curetto.addon.api.AddonLogItem
import app.curetto.addon.api.AddonTone
import app.curetto.addon.api.AddonTrigger
import app.curetto.addon.api.AddonUiElement
import app.curetto.addon.api.Banner
import app.curetto.addon.api.ChoiceChips
import app.curetto.addon.api.ConfirmDialog
import app.curetto.addon.api.CopyableField
import app.curetto.addon.api.EffectTrigger
import app.curetto.addon.api.FooterLines
import app.curetto.addon.api.LogList
import app.curetto.addon.api.StatusRow
import app.curetto.addon.api.TextInputDialog

private const val SENSITIVE_PREVIEW_MAX_LINES = 3

/** Bounds applied to an add-on supplied schema before any of it is rendered. */
internal const val MAX_TOP_LEVEL_SECTIONS = 64
private const val MAX_SECTION_ELEMENTS = 64
private const val MAX_NESTING_DEPTH = 4
private const val MAX_LOG_ENTRIES = 100
private const val MAX_CHIP_OPTIONS = 64
private const val MAX_FOOTER_LINES = 32
private const val MAX_RENDERED_STRING_LENGTH = 512

/** Clamps one add-on supplied string so a single element cannot flood the composition. */
private fun String.clampedForRender(): String {
    if (length <= MAX_RENDERED_STRING_LENGTH) return this
    var end = MAX_RENDERED_STRING_LENGTH - 1
    if (this[end - 1].isHighSurrogate()) end -= 1
    return substring(0, end) + "…"
}

internal data class KeyedElement(val stableKey: String, val element: AddonUiElement)

internal fun keyElements(elements: List<AddonUiElement>): List<KeyedElement> {
    val occurrences = HashMap<String, Int>()
    return elements.map { element ->
        val base = element.stableKeyBase()
        val occurrence = occurrences.getOrDefault(base, 0)
        occurrences[base] = occurrence + 1
        KeyedElement(stableKey = "$base#$occurrence", element = element)
    }
}

private fun AddonUiElement.stableKeyBase(): String = when (this) {
    is AddonCardSection -> "card:${testTag ?: title}"
    is StatusRow -> "status:${testTag ?: label}"
    is Banner -> "banner:${testTag ?: trigger?.keyFragment() ?: tone.name}"
    is ActionButton -> "button:${testTag ?: trigger.keyFragment()}"
    is ChoiceChips -> "chips:${testTag ?: actionId}"
    is TextInputDialog -> "input:${testTag ?: actionId}"
    is ConfirmDialog -> "confirm:${testTag ?: actionId}"
    is CopyableField -> "copy:${testTag ?: label}"
    is LogList -> "logs:${testTag ?: title.orEmpty()}"
    is FooterLines -> "footer:${testTag ?: "lines"}"
}

private fun AddonTrigger.keyFragment(): String = when (this) {
    is ActionTrigger -> "action:$actionId"
    is EffectTrigger -> "effect:${effect::class.simpleName.orEmpty()}"
}

@Composable
internal fun RenderAddonElement(
    element: AddonUiElement,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit,
    onEffect: (AddonEffect) -> Unit,
    onCopy: (CopyableField) -> Unit,
    depth: Int = 0
) {
    when (element) {
        is AddonCardSection -> AddonCardSectionView(
            element = element,
            depth = depth,
            isActionInFlight = isActionInFlight,
            onAction = onAction,
            onEffect = onEffect,
            onCopy = onCopy
        )
        is StatusRow -> StatusRowView(element)
        is Banner -> BannerView(element, isActionInFlight, onAction, onEffect)
        is ActionButton -> ActionButtonView(element, isActionInFlight, onAction, onEffect)
        is ChoiceChips -> ChoiceChipsView(element, isActionInFlight, onAction)
        is TextInputDialog -> TextInputDialogView(element, isActionInFlight, onAction)
        is ConfirmDialog -> ConfirmDialogView(element, isActionInFlight, onAction)
        is CopyableField -> CopyableFieldView(element, onCopy)
        is LogList -> LogListView(element, isActionInFlight, onAction)
        is FooterLines -> FooterLinesView(element)
    }
}

private fun dispatchTrigger(
    trigger: AddonTrigger,
    onAction: (String, String?) -> Unit,
    onEffect: (AddonEffect) -> Unit
) {
    when (trigger) {
        is ActionTrigger -> onAction(trigger.actionId, trigger.input)
        is EffectTrigger -> onEffect(trigger.effect)
    }
}

@Composable
private fun AddonCardSectionView(
    element: AddonCardSection,
    depth: Int,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit,
    onEffect: (AddonEffect) -> Unit,
    onCopy: (CopyableField) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = element.title.clampedForRender(),
                style = MaterialTheme.typography.titleMedium
            )
            element.subtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                Text(
                    text = subtitle.clampedForRender(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (depth < MAX_NESTING_DEPTH) {
                keyElements(element.elements.take(MAX_SECTION_ELEMENTS)).forEach { keyed ->
                    key(keyed.stableKey) {
                        RenderAddonElement(
                            element = keyed.element,
                            depth = depth + 1,
                            isActionInFlight = isActionInFlight,
                            onAction = onAction,
                            onEffect = onEffect,
                            onCopy = onCopy
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRowView(element: StatusRow) {
    val valueColor = when (element.tone) {
        AddonTone.ERROR -> MaterialTheme.colorScheme.error
        AddonTone.WARNING -> MaterialTheme.colorScheme.tertiary
        AddonTone.PRIMARY, AddonTone.SUCCESS -> MaterialTheme.colorScheme.primary
        AddonTone.INFO -> MaterialTheme.colorScheme.secondary
        AddonTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (element.label.isNotBlank()) {
            Text(
                text = element.label.clampedForRender(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = element.value.clampedForRender(),
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor
        )
    }
}

@Composable
private fun BannerView(
    element: Banner,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit,
    onEffect: (AddonEffect) -> Unit
) {
    val containerColor = when (element.tone) {
        AddonTone.ERROR -> MaterialTheme.colorScheme.errorContainer
        AddonTone.WARNING -> MaterialTheme.colorScheme.tertiaryContainer
        AddonTone.PRIMARY, AddonTone.INFO -> MaterialTheme.colorScheme.primaryContainer
        AddonTone.SUCCESS -> MaterialTheme.colorScheme.secondaryContainer
        AddonTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (element.tone) {
        AddonTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        AddonTone.WARNING -> MaterialTheme.colorScheme.onTertiaryContainer
        AddonTone.PRIMARY, AddonTone.INFO -> MaterialTheme.colorScheme.onPrimaryContainer
        AddonTone.SUCCESS -> MaterialTheme.colorScheme.onSecondaryContainer
        AddonTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = element.text.clampedForRender(),
                style = MaterialTheme.typography.bodySmall
            )
            val label = element.actionLabel
            val trigger = element.trigger
            if (label != null && trigger != null) {
                val actionDisabled = trigger is ActionTrigger && isActionInFlight
                TextButton(
                    onClick = { dispatchTrigger(trigger, onAction, onEffect) },
                    enabled = !actionDisabled
                ) {
                    Text(text = label.clampedForRender())
                }
            }
        }
    }
}

@Composable
private fun ActionButtonView(
    element: ActionButton,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit,
    onEffect: (AddonEffect) -> Unit
) {
    val onClick: () -> Unit = { dispatchTrigger(element.trigger, onAction, onEffect) }
    val enabled = element.enabled && !(element.trigger is ActionTrigger && isActionInFlight)
    val buttonModifier = Modifier
        .fillMaxWidth()
        .optionalTestTag(element.testTag)
    if (element.primary) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = buttonModifier
        ) {
            Text(text = element.label.clampedForRender())
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = buttonModifier
        ) {
            Text(text = element.label.clampedForRender())
        }
    }
}

@Composable
private fun ChoiceChipsView(
    element: ChoiceChips,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (element.label.isNotBlank()) {
            Text(
                text = element.label.clampedForRender(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            element.options.take(MAX_CHIP_OPTIONS).forEach { option ->
                FilterChip(
                    selected = option.id == element.selectedId,
                    onClick = {
                        onAction(
                            element.actionId,
                            AddonCodec.encodeSingleValueInput(option.id)
                        )
                    },
                    label = { Text(text = option.label.clampedForRender()) },
                    enabled = element.enabled && !isActionInFlight,
                    modifier = Modifier.optionalTestTag(option.testTag)
                )
            }
        }
    }
}

@Composable
private fun TextInputDialogView(
    element: TextInputDialog,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit
) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val inputState = rememberTextFieldState(element.initialValue.clampedForRender())
    val input = inputState.text.toString()
    val minValue = element.minValue ?: Int.MIN_VALUE
    val maxValue = element.maxValue ?: Int.MAX_VALUE
    // Applied to user edits only, exactly like the previous onValueChange guard: resetting the
    // field from the trigger button bypasses it.
    val numericFilter = remember(element.numeric, minValue) {
        if (element.numeric) {
            InputTransformation.byValue { _, proposed ->
                filterNumericInput(proposed.toString(), allowNegative = minValue < 0)
            }
        } else {
            null
        }
    }
    OutlinedButton(
        onClick = {
            inputState.setTextAndPlaceCursorAtEnd(element.initialValue.clampedForRender())
            showDialog = true
        },
        enabled = element.enabled && !isActionInFlight,
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Text(text = element.triggerLabel.clampedForRender())
    }
    if (showDialog) {
        val valid = if (element.numeric) {
            validateIntInRange(input, minValue, maxValue)
        } else {
            validateNonEmpty(input)
        }
        val showError = input.isNotEmpty() && !valid
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(text = element.title.clampedForRender()) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    element.message?.let { message ->
                        Text(
                            text = message.clampedForRender(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        state = inputState,
                        label = { Text(text = element.fieldLabel.clampedForRender()) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        isError = showError,
                        inputTransformation = numericFilter,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (element.numeric && minValue >= 0) {
                                KeyboardType.Number
                            } else {
                                KeyboardType.Text
                            }
                        )
                    )
                    val errorMessage = element.errorMessage
                    if (showError && errorMessage != null) {
                        Text(
                            text = errorMessage.clampedForRender(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAction(element.actionId, AddonCodec.encodeSingleValueInput(input))
                        showDialog = false
                    },
                    enabled = element.enabled && valid && !isActionInFlight
                ) {
                    Text(text = element.confirmLabel.clampedForRender())
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = element.dismissLabel.clampedForRender())
                }
            }
        )
    }
}

@Composable
private fun ConfirmDialogView(
    element: ConfirmDialog,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit
) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { showDialog = true },
        enabled = element.enabled && !isActionInFlight,
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Text(text = element.triggerLabel.clampedForRender())
    }
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(text = element.title.clampedForRender()) },
            text = { Text(text = element.message.clampedForRender()) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAction(element.actionId, null)
                        showDialog = false
                    },
                    enabled = element.enabled && !isActionInFlight,
                    colors = if (element.destructive) {
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    } else {
                        ButtonDefaults.textButtonColors()
                    }
                ) {
                    Text(text = element.confirmLabel.clampedForRender())
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = element.dismissLabel.clampedForRender())
                }
            }
        )
    }
}

@Composable
private fun CopyableFieldView(element: CopyableField, onCopy: (CopyableField) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = element.label.clampedForRender(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = element.value.clampedForRender(),
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (element.sensitive) {
                    SENSITIVE_PREVIEW_MAX_LINES
                } else {
                    Int.MAX_VALUE
                },
                overflow = if (element.sensitive) {
                    TextOverflow.Ellipsis
                } else {
                    TextOverflow.Clip
                }
            )
            OutlinedButton(
                onClick = { onCopy(element) },
                enabled = element.enabled && element.value.isNotEmpty(),
                modifier = Modifier.optionalTestTag(element.testTag)
            ) {
                Text(text = element.copyLabel.clampedForRender())
            }
        }
    }
}

@Composable
private fun LogListView(
    element: LogList,
    isActionInFlight: Boolean,
    onAction: (String, String?) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val title = element.title
        val clearLabel = element.clearLabel
        val clearActionId = element.clearActionId
        if (title != null || (clearLabel != null && clearActionId != null)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (title != null) {
                    Text(
                        text = title.clampedForRender(),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (clearLabel != null && clearActionId != null) {
                    TextButton(
                        onClick = { onAction(clearActionId, null) },
                        enabled = element.enabled && !isActionInFlight
                    ) {
                        Text(text = clearLabel.clampedForRender())
                    }
                }
            }
        }
        if (element.entries.isEmpty()) {
            Text(
                text = element.emptyText.clampedForRender(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val cappedEntries = element.entries.take(MAX_LOG_ENTRIES)
            val keyedLogs = remember(cappedEntries) {
                val seen = HashMap<String, Int>()
                cappedEntries.map { entry ->
                    val base = "${entry.timestampMs}:${entry.title}:${entry.summary}"
                    val occurrence = seen.getOrDefault(base, 0)
                    seen[base] = occurrence + 1
                    "$base#$occurrence" to entry
                }
            }
            keyedLogs.forEach { (stableKey, entry) ->
                key(stableKey) {
                    LogEntryRow(entry = entry)
                }
            }
        }
    }
}

@Composable
private fun LogEntryRow(entry: AddonLogItem) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = formatLogTime(entry.timestampMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = entry.title.clampedForRender(),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (entry.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                entry.badgeText?.let { badge ->
                    Text(
                        text = badge.clampedForRender(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = entry.summary.clampedForRender(),
                style = MaterialTheme.typography.bodySmall,
                color = if (entry.isError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FooterLinesView(element: FooterLines) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .optionalTestTag(element.testTag),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        element.lines.take(MAX_FOOTER_LINES).forEach { line ->
            Text(
                text = line.clampedForRender(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun Modifier.optionalTestTag(tag: String?): Modifier =
    if (tag == null) this else testTag(tag)
