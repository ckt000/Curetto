package app.curetto.player.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.curetto.addon.api.AddonEffect
import app.curetto.addon.api.AddonStatus
import app.curetto.addon.api.LaunchAddonPermissionActivity
import app.curetto.addon.api.OpenAppDetails
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.theme.LocalMiniPlayerPadding
import app.curetto.player.core.model.InstalledAddon
import app.curetto.player.feature.settings.navigation.AddonDetailKey
import kotlinx.coroutines.launch

/** Generic host screen that renders one add-on's status and declarative UI schema. */
@Composable
fun AddonDetailScreen(
    packageName: String,
    addonId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val detailKey = remember(packageName, addonId) { AddonDetailKey(packageName, addonId) }
    val viewModel: AddonDetailViewModel =
        hiltViewModel<AddonDetailViewModel, AddonDetailViewModel.Factory>(
            key = "$packageName:$addonId",
            creationCallback = { factory -> factory.create(detailKey) }
        )
    val addon by viewModel.addon.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val remainingMs by viewModel.remainingMs.collectAsStateWithLifecycle()
    val isActionInFlight by viewModel.isActionInFlight.collectAsStateWithLifecycle()
    val currentContext by rememberUpdatedState(LocalContext.current)
    val currentResources by rememberUpdatedState(LocalResources.current)
    val currentPermissionActivity by rememberUpdatedState(
        addon?.descriptor?.permissionActivityClassName
    )
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResume()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        viewModel.onPause()
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            // Each event runs on its own coroutine: a snackbar suspends until it is dismissed,
            // so effects such as a service start must not queue behind it.
            launch {
                when (event) {
                    is AddonDetailEvent.Effect -> executeAddonEffect(
                        effect = event.effect,
                        context = currentContext,
                        resources = currentResources,
                        packageName = packageName,
                        allowedPermissionActivityClassName = currentPermissionActivity,
                        snackbarHostState = snackbarHostState,
                        onStartService = viewModel::startService
                    )
                    is AddonDetailEvent.Message -> {
                        val text = when {
                            event.detail != null ->
                                currentResources.getString(event.messageRes, event.detail)
                            event.messageRes == R.string.addon_action_failed ->
                                currentResources.getString(
                                    event.messageRes,
                                    currentResources.getString(R.string.unknown_error)
                                )
                            else -> currentResources.getString(event.messageRes)
                        }
                        snackbarHostState.showSnackbar(
                            AddonSnackbarVisuals(message = text, isError = true)
                        )
                    }
                }
            }
        }
    }

    val onEffect: (AddonEffect) -> Unit = { effect ->
        scope.launch {
            executeAddonEffect(
                effect = effect,
                context = currentContext,
                resources = currentResources,
                packageName = packageName,
                allowedPermissionActivityClassName = currentPermissionActivity,
                snackbarHostState = snackbarHostState,
                onStartService = viewModel::startService
            )
        }
    }
    val onAction: (String, String?) -> Unit = { actionId, input ->
        viewModel.performAction(actionId, input)
    }
    val onCopy: (app.curetto.addon.api.CopyableField) -> Unit = { field ->
        copyToClipboard(currentContext, field.label, field.value, field.sensitive)
        scope.launch {
            snackbarHostState.showSnackbar(
                currentResources.getString(R.string.addon_copied, field.copyLabel)
            )
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = addon?.descriptor?.name?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.addon_detail_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(DesignR.drawable.ic_arrow_back),
                            contentDescription = stringResource(DesignR.string.action_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { AddonSnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val currentAddon = addon
            if (currentAddon == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.addon_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                val schema = status?.schema ?: currentAddon.status?.schema
                val keyedElements = remember(schema) {
                    if (schema == null) {
                        emptyList()
                    } else {
                        keyElements(schema.sections.take(MAX_TOP_LEVEL_SECTIONS))
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 720.dp),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = LocalMiniPlayerPadding.current + 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        AddonHeader(
                            addon = currentAddon,
                            status = status,
                            remainingMs = remainingMs
                        )
                    }
                    if (currentAddon.isForceStopped || !currentAddon.isAvailable) {
                        item {
                            ForceStoppedWarning(
                                permissionActivityClassName = currentAddon.descriptor
                                    .permissionActivityClassName
                                    ?.takeIf { it.isNotBlank() },
                                onActivate = { className ->
                                    onEffect(
                                        LaunchAddonPermissionActivity(
                                            activityClassName = className
                                        )
                                    )
                                },
                                onOpenAppDetails = { onEffect(OpenAppDetails) }
                            )
                        }
                    }
                    items(
                        items = keyedElements,
                        key = { keyed -> keyed.stableKey }
                    ) { keyed ->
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
}

@Composable
private fun AddonSnackbarHost(hostState: SnackbarHostState) {
    SnackbarHost(
        hostState = hostState,
        modifier = Modifier.padding(bottom = LocalMiniPlayerPadding.current)
    ) { data ->
        val isError = (data.visuals as? AddonSnackbarVisuals)?.isError == true
        Snackbar(
            snackbarData = data,
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.inverseSurface
            },
            contentColor = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.inverseOnSurface
            }
        )
    }
}

@Composable
private fun AddonHeader(addon: InstalledAddon, status: AddonStatus?, remainingMs: Long?) {
    val descriptor = addon.descriptor
    val statusText = status?.badgeText?.takeIf { it.isNotBlank() }
        ?: status?.statusLabel?.takeIf { it.isNotBlank() }
    val forceStopped = addon.isForceStopped || !addon.isAvailable
    val countdownText = if (status?.isRunning == true && remainingMs != null) {
        stringResource(R.string.addon_auto_stop_countdown, formatCountdown(remainingMs))
    } else {
        null
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("addon_header")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = descriptor.name,
                style = MaterialTheme.typography.titleLarge
            )
            if (descriptor.summary.isNotBlank()) {
                Text(
                    text = descriptor.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = packageAndVersion(addon.packageName, descriptor.version),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (statusText != null || countdownText != null || forceStopped) {
                HeaderBadges(
                    statusText = statusText,
                    countdownText = countdownText,
                    forceStopped = forceStopped
                )
            }
        }
    }
}

@Composable
private fun HeaderBadges(
    statusText: String?,
    countdownText: String?,
    forceStopped: Boolean
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (statusText != null) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (countdownText != null) {
            Text(
                text = countdownText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (forceStopped) {
            Text(
                text = stringResource(R.string.addon_badge_force_stopped),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun ForceStoppedWarning(
    permissionActivityClassName: String?,
    onActivate: (String) -> Unit,
    onOpenAppDetails: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("addon_force_stopped_warning")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.addon_force_stopped_warning),
                style = MaterialTheme.typography.bodySmall
            )
            if (permissionActivityClassName != null) {
                Button(onClick = { onActivate(permissionActivityClassName) }) {
                    Text(text = stringResource(R.string.addon_activate_addon))
                }
                OutlinedButton(onClick = onOpenAppDetails) {
                    Text(text = stringResource(R.string.addon_open_app_details))
                }
            } else {
                Button(onClick = onOpenAppDetails) {
                    Text(text = stringResource(R.string.addon_open_app_details))
                }
            }
        }
    }
}

private fun packageAndVersion(packageName: String, version: String): String =
    if (version.isBlank()) packageName else "$packageName · $version"
