package app.curetto.player.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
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
    onCopy: (CopyableField) -> Unit
) {
    when (element) {
        is AddonCardSection -> AddonCardSectionView(
            element = element,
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
                text = element.title,
                style = MaterialTheme.typography.titleMedium
            )
            element.subtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            keyElements(element.elements).forEach { keyed ->
                key(keyed.stableKey) {
                    RenderAddonElement(
                        element = keyed.element,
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
                text = element.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = element.value,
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
                text = element.text,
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
                    Text(text = label)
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
            Text(text = element.label)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = buttonModifier
        ) {
            Text(text = element.label)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
                text = element.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            element.options.forEach { option ->
                FilterChip(
                    selected = option.id == element.selectedId,
                    onClick = {
                        onAction(
                            element.actionId,
                            AddonCodec.encodeSingleValueInput(option.id)
                        )
                    },
                    label = { Text(text = option.label) },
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
    var input by rememberSaveable { mutableStateOf(element.initialValue) }
    val minValue = element.minValue ?: Int.MIN_VALUE
    val maxValue = element.maxValue ?: Int.MAX_VALUE
    OutlinedButton(
        onClick = {
            input = element.initialValue
            showDialog = true
        },
        enabled = element.enabled && !isActionInFlight,
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Text(text = element.triggerLabel)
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
            title = { Text(text = element.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    element.message?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        value = input,
                        onValueChange = { value ->
                            input = if (element.numeric) {
                                filterNumericInput(value, allowNegative = minValue < 0)
                            } else {
                                value
                            }
                        },
                        label = { Text(text = element.fieldLabel) },
                        singleLine = true,
                        isError = showError,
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
                            text = errorMessage,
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
                    enabled = valid && !isActionInFlight
                ) {
                    Text(text = element.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = element.dismissLabel)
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
        Text(text = element.triggerLabel)
    }
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(text = element.title) },
            text = { Text(text = element.message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAction(element.actionId, null)
                        showDialog = false
                    },
                    enabled = !isActionInFlight,
                    colors = if (element.destructive) {
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    } else {
                        ButtonDefaults.textButtonColors()
                    }
                ) {
                    Text(text = element.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = element.dismissLabel)
                }
            }
        )
    }
}

@Composable
private fun CopyableFieldView(element: CopyableField, onCopy: (CopyableField) -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .optionalTestTag(element.testTag)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = element.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = element.value,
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
                enabled = element.enabled && element.value.isNotEmpty()
            ) {
                Text(text = element.copyLabel)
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
                        text = title,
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
                        Text(text = clearLabel)
                    }
                }
            }
        }
        if (element.entries.isEmpty()) {
            Text(
                text = element.emptyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            element.entries.forEach { entry ->
                LogEntryRow(entry = entry)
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
                    text = entry.title,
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
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = entry.summary,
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
        element.lines.forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun Modifier.optionalTestTag(tag: String?): Modifier =
    if (tag == null) this else testTag(tag)
