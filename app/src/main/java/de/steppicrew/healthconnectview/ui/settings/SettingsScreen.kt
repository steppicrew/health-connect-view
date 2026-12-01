package de.steppicrew.healthconnectview.ui.settings

import de.steppicrew.healthconnectview.registry.Formatting
import de.steppicrew.healthconnectview.health.MaxRule
import de.steppicrew.healthconnectview.health.predictedMaxHeartRate
import de.steppicrew.healthconnectview.settings.Settings
import de.steppicrew.healthconnectview.ui.components.firstLineInset
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import de.steppicrew.healthconnectview.ui.components.firstLineTextInset
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.LaunchedEffect
import java.time.LocalDate
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.steppicrew.healthconnectview.R
import androidx.activity.compose.LocalActivity
import de.steppicrew.healthconnectview.billing.AppEntitlements
import de.steppicrew.healthconnectview.billing.ProState
import de.steppicrew.healthconnectview.registry.RecordRegistry
import de.steppicrew.healthconnectview.settings.ThemeChoice
import de.steppicrew.healthconnectview.settings.GlucoseChoice
import de.steppicrew.healthconnectview.settings.UnitChoice
import de.steppicrew.healthconnectview.ui.components.OnResume
import de.steppicrew.healthconnectview.util.appLabelFor
import de.steppicrew.healthconnectview.util.catching

/**
 * Preferences, and the doors into the settings that belong to Android or Health Connect
 * rather than to this app.
 *
 * Language and data-source priority are deliberately links rather than controls: both are
 * owned by the platform, and a private copy here would drift from what the system actually
 * does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val granted by viewModel.grantedCount.collectAsStateWithLifecycle()
    val writers by viewModel.writers.collectAsStateWithLifecycle()
    val preferredSource by viewModel.preferredSource.collectAsStateWithLifecycle()
    val ownSourceCount by viewModel.ownSourceCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmRevoke by remember { mutableStateOf(false) }
    var editingMaxHeartRate by remember { mutableStateOf(false) }
    var editingBirthYear by remember { mutableStateOf(false) }
    val observedMax by viewModel.observedMax.collectAsStateWithLifecycle()
    val pendingRestore by viewModel.pendingRestore.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.backupEvents.collect { event ->
            snackbar.showSnackbar(
                resources.getString(
                    when (event) {
                        BackupEvent.Exported -> R.string.backup_exported
                        BackupEvent.Restored -> R.string.backup_restored
                        BackupEvent.NotABackup -> R.string.backup_not_a_backup
                        BackupEvent.NewerFormat -> R.string.backup_newer
                        BackupEvent.Failed -> R.string.backup_failed
                    },
                ),
            )
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> uri?.let(viewModel::exportBackup) }
    // Any type, not only JSON: file managers and cloud drives often label a .json as plain text
    // or octet-stream, and a filter that hid the user's own backup would be a dead end. The
    // content is checked when read.
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::readBackup) }

    pendingRestore?.let { backup ->
        AlertDialog(
            onDismissRequest = viewModel::cancelRestore,
            title = { Text(stringResource(R.string.backup_confirm_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.backup_confirm_body,
                        backup.dashboard.tiles.size,
                        backup.dashboard.tiles.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmRestore) {
                    Text(stringResource(R.string.backup_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelRestore) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    val pro by AppEntitlements.current.pro.collectAsStateWithLifecycle()
    // Access can be changed in Health Connect while this screen is backgrounded, and a purchase
    // can be completed or refunded in the Play Store.
    OnResume {
        viewModel.refresh()
        AppEntitlements.current.refresh()
    }

    if (confirmRevoke) {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text(stringResource(R.string.settings_revoke_confirm)) },
            text = { Text(stringResource(R.string.settings_revoke_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRevoke = false
                        viewModel.revokeAll { }
                    },
                ) {
                    Text(stringResource(R.string.settings_revoke))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevoke = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_appearance))

            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.settings_theme),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeChoice.entries.forEach { choice ->
                        FilterChip(
                            selected = settings.theme == choice,
                            onClick = { viewModel.setTheme(choice) },
                            label = { Text(stringResource(choice.labelRes())) },
                        )
                    }
                }
            }

            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.settings_units),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_units_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UnitChoice.entries.forEach { choice ->
                        FilterChip(
                            selected = settings.units == choice,
                            onClick = { viewModel.setUnits(choice) },
                            label = { Text(stringResource(choice.labelRes())) },
                        )
                    }
                }
            }

            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.settings_glucose),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.settings_glucose_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlucoseChoice.entries.forEach { choice ->
                        FilterChip(
                            selected = settings.glucose == choice,
                            onClick = { viewModel.setGlucose(choice) },
                            label = { Text(stringResource(choice.labelRes())) },
                        )
                    }
                }
            }

            SwitchRow(
                title = stringResource(R.string.settings_dynamic_color),
                body = stringResource(R.string.settings_dynamic_color_body),
                checked = settings.dynamicColor,
                onCheckedChange = viewModel::setDynamicColor,
            )

            // Per-app language is an Android 13+ platform feature; below that the app follows
            // the system language and there is nothing to link to.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                LinkRow(
                    title = stringResource(R.string.settings_language),
                    body = stringResource(R.string.settings_language_body),
                    onClick = { context.openAppLanguageSettings() },
                )
            }

            HorizontalDivider()
            SectionHeader(stringResource(R.string.settings_data))

            // This app's own picker comes first: it is the one that actually requests
            // permissions, and on a first run it is the only route to granting anything.
            LinkRow(
                title = stringResource(R.string.settings_choose_data),
                body = pluralStringResource(
                    R.plurals.settings_choose_data_body,
                    RecordRegistry.allReadPermissions.size,
                    RecordRegistry.allReadPermissions.size,
                ),
                onClick = onOpenPermissions,
            )

            LinkRow(
                title = stringResource(R.string.settings_manage_access),
                body = stringResource(R.string.settings_manage_access_body),
                onClick = { context.openHealthConnectSettings() },
            )

            // Offered only once there is a choice to make: with a single writer the preference
            // has no effect, and an empty menu would be a dead end.
            if (writers.size > 1) {
                PreferredSourceRow(
                    writers = writers,
                    preferred = preferredSource,
                    onSelect = viewModel::preferSource,
                )
            }

            // Only while some type has a source of its own: chosen on its screen, it outlasts
            // the default here, and finding each such screen again to undo it is tedious.
            if (ownSourceCount > 0) {
                LinkRow(
                    title = stringResource(R.string.settings_reset_sources),
                    body = stringResource(R.string.settings_reset_sources_body),
                    onClick = viewModel::resetSources,
                )
            }

            // The maximum the limits of active minutes and a workout's zones are shares of. No
            // one rule fits everyone, so each is offered with what it gives today.
            val maxValues = MaxValues(settings, observedMax)
            LinkRow(
                title = stringResource(R.string.settings_max_hr),
                body = stringResource(
                    R.string.settings_max_hr_row,
                    stringResource(settings.maxRule.label),
                    maxValues.text(settings.maxRule),
                ),
                onClick = { editingMaxHeartRate = true },
            )
            if (editingMaxHeartRate) {
                MaxHeartRateDialog(
                    rule = settings.maxRule,
                    set = settings.maxHeartRate,
                    values = maxValues,
                    onDismiss = { editingMaxHeartRate = false },
                    onSave = { rule, bpm ->
                        viewModel.setMaxHeartRate(rule, bpm)
                        editingMaxHeartRate = false
                    },
                )
            }
            LinkRow(
                title = stringResource(R.string.settings_birth_year),
                body = settings.birthYear?.toString() ?: stringResource(R.string.settings_birth_year_none),
                onClick = { editingBirthYear = true },
            )
            if (editingBirthYear) {
                BirthYearDialog(
                    current = settings.birthYear,
                    onDismiss = { editingBirthYear = false },
                    onSave = {
                        viewModel.setBirthYear(it)
                        editingBirthYear = false
                    },
                )
            }

            // Two ways to ask Health Connect less often, for anyone it has started refusing:
            // its quota counts every call, and a dashboard of year goals makes hundreds.
            SwitchRow(
                title = stringResource(R.string.settings_keep_days),
                body = stringResource(R.string.settings_keep_days_body),
                checked = settings.keepPastDays,
                onCheckedChange = viewModel::setKeepPastDays,
            )
            SwitchRow(
                title = stringResource(R.string.settings_fewer_reads),
                body = stringResource(R.string.settings_fewer_reads_body),
                checked = settings.fewerReads,
                onCheckedChange = viewModel::setFewerReads,
            )

            // The overlap winner is Health Connect's own priority list, which is not readable
            // or writable through the Jetpack client -- so this points at it rather than
            // inventing a ranking that would disagree with the platform.
            LinkRow(
                title = stringResource(R.string.settings_app_priority),
                body = stringResource(R.string.settings_app_priority_body),
                onClick = { context.openHealthConnectSettings() },
            )

            if (granted > 0) {
                LinkRow(
                    title = stringResource(R.string.settings_revoke),
                    body = stringResource(R.string.settings_revoke_body),
                    onClick = { confirmRevoke = true },
                    danger = true,
                )
            }

            HorizontalDivider()
            SectionHeader(stringResource(R.string.settings_backup))

            // Free, unlike the health-data export: nothing here is health data, and losing a
            // hand-arranged dashboard on a phone switch is exactly what this prevents.
            LinkRow(
                title = stringResource(R.string.settings_backup_export),
                body = stringResource(R.string.settings_backup_export_body),
                onClick = { exportLauncher.launch("health-connect-view-settings-${LocalDate.now()}.json") },
            )
            LinkRow(
                title = stringResource(R.string.settings_backup_import),
                body = stringResource(R.string.settings_backup_import_body),
                onClick = { importLauncher.launch(arrayOf("*/*")) },
            )

            HorizontalDivider()
            SectionHeader(stringResource(R.string.settings_pro))
            ProRow(pro)

            HorizontalDivider()
            SectionHeader(stringResource(R.string.settings_about))

            LinkRow(
                title = stringResource(R.string.settings_privacy),
                body = null,
                onClick = onOpenPrivacy,
            )
            LinkRow(
                title = stringResource(R.string.settings_source),
                body = SOURCE_URL,
                onClick = { context.openUrl(SOURCE_URL) },
            )

            Text(
                text = stringResource(R.string.settings_version, context.versionName()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/**
 * The maximum heart rate as a number, or left to the data. Only a plausible one is taken: a
 * typo of 1800 would put every workout below the first zone.
 */
/** What each rule for the maximum heart rate gives today, for the row and the dialog. */
private class MaxValues(private val settings: Settings, private val observed: ObservedMax) {
    @Composable
    fun text(rule: MaxRule): String {
        val byAge = settings.birthYear?.let { predictedMaxHeartRate(it) }
        val byData = (observed as? ObservedMax.Known)?.bpm
        val bpm = when (rule) {
            MaxRule.SET -> settings.maxHeartRate
            MaxRule.AGE -> byAge
            MaxRule.DATA -> byData
            MaxRule.HIGHER -> if (observed == ObservedMax.Reading) null else listOfNotNull(byAge, byData).maxOrNull()
        }
        return when {
            bpm != null -> Formatting.number(bpm.toDouble()) + Formatting.UNIT_SPACE + stringResource(R.string.unit_bpm)
            rule == MaxRule.AGE -> stringResource(R.string.settings_max_hr_needs_year)
            rule == MaxRule.SET -> stringResource(R.string.settings_birth_year_none)
            observed == ObservedMax.Reading -> stringResource(R.string.settings_max_hr_reading)
            else -> stringResource(R.string.settings_max_hr_no_data)
        }
    }
}

private val MaxRule.label: Int
    get() = when (this) {
        MaxRule.HIGHER -> R.string.settings_max_hr_higher
        MaxRule.AGE -> R.string.settings_max_hr_age
        MaxRule.DATA -> R.string.settings_max_hr_auto
        MaxRule.SET -> R.string.settings_max_hr_set
    }

private val MaxRule.explanation: Int
    get() = when (this) {
        MaxRule.HIGHER -> R.string.settings_max_hr_higher_body
        MaxRule.AGE -> R.string.settings_max_hr_age_body
        MaxRule.DATA -> R.string.settings_max_hr_data_body
        MaxRule.SET -> R.string.settings_max_hr_set_body
    }

@Composable
private fun MaxHeartRateDialog(
    rule: MaxRule,
    set: Int?,
    values: MaxValues,
    onDismiss: () -> Unit,
    onSave: (MaxRule, Int?) -> Unit,
) {
    var chosen by remember { mutableStateOf(rule) }
    var text by remember { mutableStateOf(set?.toString().orEmpty()) }
    val value = text.toIntOrNull()?.takeIf { it in MAX_HR_RANGE }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_max_hr)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_max_hr_body), style = MaterialTheme.typography.bodyMedium)
                MaxRule.entries.forEach { option ->
                    RuleRow(option, values.text(option), chosen == option) { chosen = option }
                }
                if (chosen == MaxRule.SET) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { input -> text = input.filter(Char::isDigit).take(3) },
                        label = { Text(stringResource(R.string.unit_bpm)) },
                        singleLine = true,
                        isError = text.isNotEmpty() && value == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(chosen, value) }, enabled = chosen != MaxRule.SET || value != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** One rule: its name and what it gives today, and beneath them how it is made. */
@Composable
private fun RuleRow(rule: MaxRule, value: String, selected: Boolean, onClick: () -> Unit) {
    val style = MaterialTheme.typography.bodyLarge
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 4.dp),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(top = firstLineInset(style, TOGGLE_SIZE.dp)))
        Column(Modifier.padding(start = 12.dp, top = firstLineTextInset(style, TOGGLE_SIZE.dp))) {
            Text(stringResource(R.string.settings_max_hr_row, stringResource(rule.label), value), style = style)
            Text(
                stringResource(rule.explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BirthYearDialog(current: Int?, onDismiss: () -> Unit, onSave: (Int?) -> Unit) {
    var text by remember { mutableStateOf(current?.toString().orEmpty()) }
    val thisYear = LocalDate.now().year
    val value = text.toIntOrNull()?.takeIf { it in thisYear - OLDEST..thisYear - YOUNGEST }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_birth_year)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_birth_year_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text,
                    onValueChange = { input -> text = input.filter(Char::isDigit).take(4) },
                    label = { Text(stringResource(R.string.settings_birth_year)) },
                    singleLine = true,
                    isError = text.length == 4 && value == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value) }, enabled = value != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            Row {
                if (current != null) {
                    TextButton(onClick = { onSave(null) }) { Text(stringResource(R.string.settings_birth_year_remove)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}

/** Ages the formula was fitted over, roughly; outside them a year is more likely a typo. */
private const val OLDEST = 100
private const val YOUNGEST = 10

private const val TOGGLE_SIZE = 24

/** Beats per minute a maximum heart rate can plausibly be. */
private val MAX_HR_RANGE = 100..230

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun SwitchRow(
    title: String,
    body: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // The switch on the title's line, not centred on the explanation beneath; it is taller
        // than a line, so the text moves down to meet it.
        Column(Modifier.weight(1f).padding(end = 12.dp, top = firstLineTextInset(MaterialTheme.typography.bodyLarge, SWITCH_HEIGHT.dp))) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            body?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Picks the app shown where a tile has no per-type choice of its own.
 *
 * Deliberately not called a priority: it cannot change which record wins where two overlap --
 * that is Health Connect's own list, which this app cannot write. It selects whose data is
 * displayed, so the number shown becomes that app's figure rather than the deduplicated one,
 * and the row says so.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreferredSourceRow(
    writers: List<String>,
    preferred: String?,
    onSelect: (String?) -> Unit,
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val allSources = stringResource(R.string.settings_preferred_source_all)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_preferred_source),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = preferred?.let { context.appLabelFor(it) } ?: allSources,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.settings_preferred_source_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(allSources) },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            writers.forEach { writer ->
                DropdownMenuItem(
                    text = { Text(context.appLabelFor(writer)) },
                    onClick = {
                        onSelect(writer)
                        expanded = false
                    },
                )
            }
        }
    }
}

/**
 * The Pro unlock: bought, waiting on a slow payment, on offer, or out of reach.
 *
 * The price is Play's own string for the user's country; without one there is nothing to buy,
 * so the row offers a retry rather than a button that cannot start a purchase.
 */
@Composable
private fun ProRow(pro: ProState) {
    val activity = LocalActivity.current
    when {
        pro.owned -> LinkRow(
            title = stringResource(R.string.pro_owned),
            body = stringResource(R.string.pro_owned_body),
            onClick = null,
        )
        pro.pending -> LinkRow(
            title = stringResource(R.string.pro_pending),
            body = stringResource(R.string.pro_pending_body),
            onClick = null,
        )
        pro.price != null -> LinkRow(
            title = stringResource(R.string.pro_buy, pro.price),
            body = stringResource(R.string.pro_body),
            onClick = { activity?.let(AppEntitlements.current::buy) },
        )
        else -> LinkRow(
            title = stringResource(R.string.settings_pro),
            body = stringResource(R.string.pro_unavailable_body),
            onClick = AppEntitlements.current::refresh,
        )
    }
}

@Composable
private fun LinkRow(
    title: String,
    body: String?,
    onClick: (() -> Unit)?,
    danger: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        body?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun UnitChoice.labelRes(): Int = when (this) {
    UnitChoice.SYSTEM -> R.string.settings_units_system
    UnitChoice.METRIC -> R.string.settings_units_metric
    UnitChoice.IMPERIAL -> R.string.settings_units_imperial
}

private fun GlucoseChoice.labelRes(): Int = when (this) {
    GlucoseChoice.SYSTEM -> R.string.settings_units_system
    GlucoseChoice.MMOL_PER_L -> R.string.unit_mmoll
    GlucoseChoice.MG_PER_DL -> R.string.unit_mgdl
}

private fun ThemeChoice.labelRes(): Int = when (this) {
    ThemeChoice.SYSTEM -> R.string.settings_theme_system
    ThemeChoice.LIGHT -> R.string.settings_theme_light
    ThemeChoice.DARK -> R.string.settings_theme_dark
}

/**
 * Opens Android's per-app language screen for this app.
 *
 * Falls back to the app's own settings page: the per-app language screen is not guaranteed to
 * exist on every device even at API 33, and a dead button is worse than a general one.
 */
private fun Context.openAppLanguageSettings() {
    // The literal rather than Settings.ACTION_APP_LOCALE_SETTINGS: the constant is inlined at
    // compile time, so referencing it trips minSdk lint even behind a version check. The
    // action string itself is stable platform API.
    val specific = Intent(ACTION_APP_LOCALE_SETTINGS)
        .setData("package:$packageName".toUri())
    val fallback = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData("package:$packageName".toUri())
    startActivitySafely(specific, fallback)
}

private fun Context.openHealthConnectSettings() {
    startActivitySafely(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
}

/**
 * Version from the package manager rather than BuildConfig, which is not generated for this
 * module -- enabling it for a single string would add a build feature for no other reason.
 */
private fun Context.versionName(): String =
    catching { packageManager.getPackageInfo(packageName, 0).versionName }
        .getOrNull()
        .orEmpty()

private fun Context.openUrl(url: String) {
    startActivitySafely(Intent(Intent.ACTION_VIEW, url.toUri()))
}

/**
 * Tries each intent in turn. Every target here belongs to another app that may be absent,
 * disabled, or differently named by an OEM, so an unhandled intent must not crash the app.
 */
private fun Context.startActivitySafely(vararg intents: Intent) {
    intents.forEach { intent ->
        if (catching { startActivity(intent) }.isSuccess) return
    }
}

private const val ACTION_APP_LOCALE_SETTINGS = "android.settings.APP_LOCALE_SETTINGS"

private const val SOURCE_URL = "https://github.com/steppicrew/health-connect-view"

/**
 * A switch's height in the row: its 48 dp touch target, with the 32 dp track in the middle.
 * Measured against the track alone, the title sat 8 dp above it.
 */
private const val SWITCH_HEIGHT = 48
