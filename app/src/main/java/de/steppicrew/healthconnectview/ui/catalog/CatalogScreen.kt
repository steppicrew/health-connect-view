package de.steppicrew.healthconnectview.ui.catalog

import de.steppicrew.healthconnectview.ui.components.firstLineInset
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarViewMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.LocalActivity
import de.steppicrew.healthconnectview.billing.AppEntitlements
import de.steppicrew.healthconnectview.billing.Feature
import de.steppicrew.healthconnectview.R
import de.steppicrew.healthconnectview.ui.components.CategoryHeader
import de.steppicrew.healthconnectview.health.Availability
import de.steppicrew.healthconnectview.registry.Category
import de.steppicrew.healthconnectview.registry.RecordRegistry
import de.steppicrew.healthconnectview.registry.RecordTypeSpec
import de.steppicrew.healthconnectview.ui.components.LoadingView
import de.steppicrew.healthconnectview.ui.components.OnResume
import de.steppicrew.healthconnectview.ui.components.MessageView
import de.steppicrew.healthconnectview.ui.components.RateLimitNotice
import de.steppicrew.healthconnectview.ui.components.recentlyRateLimited

/**
 * Every supported type is listed, always — including ones with no data and ones the user has
 * not granted. Hiding them would make the app's coverage invisible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(
    viewModel: CatalogViewModel,
    onOpenType: (String) -> Unit,
    onOpenCycles: () -> Unit,
    onOpenPermissions: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** What moved this week across every type; Pro. */
    onOpenInsights: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val limited = recentlyRateLimited()
    val activity = LocalActivity.current
    val pro by AppEntitlements.current.pro.collectAsStateWithLifecycle()

    OnResume { viewModel.refresh() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenPermissions) {
                        // Not a gear: the dashboard's gear opens the settings, and two gears
                        // leading to different places read as one.
                        Icon(
                            imageVector = Icons.Default.HealthAndSafety,
                            contentDescription = stringResource(R.string.permissions_title),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> LoadingView(Modifier.padding(padding))

            state.availability != Availability.Available -> MessageView(
                icon = Icons.Default.CloudOff,
                title = stringResource(R.string.availability_missing_title),
                body = stringResource(R.string.availability_missing_body),
                modifier = Modifier.padding(padding),
            )

            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                // One reason for every "Couldn't load" below, where Health Connect's quota is it.
                if (state.status.containsValue(TypeStatus.FAILED) && limited) {
                    item(key = "rate_limit") {
                        RateLimitNotice(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
                // Across every type, so it leads the list of them rather than sitting in one.
                item(key = "insights") {
                    val unlocked = pro.allows(Feature.INSIGHTS)
                    InsightsRow(unlocked) { if (unlocked) onOpenInsights() else activity?.let(AppEntitlements.current::buy) }
                }
                RecordRegistry.byCategory.forEach { (category, specs) ->
                    item(key = "header_${category.name}") { CategoryHeader(category) }
                    // The cycle types mean little one at a time; the overview is how they are
                    // read together, so it leads the category rather than hiding in a type.
                    if (category == Category.CYCLE) {
                        item(key = "cycle_overview") { CycleOverviewRow(onClick = onOpenCycles) }
                    }
                    items(specs, key = { it.type.simpleName.orEmpty() }) { spec ->
                        TypeRow(
                            spec = spec,
                            status = state.statusOf(spec),
                            onClick = { onOpenType(spec.type.simpleName.orEmpty()) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InsightsRow(unlocked: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Default.Insights,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = firstLineInset(MaterialTheme.typography.bodyLarge, 20.dp))
                .size(20.dp),
        )
        Column(Modifier.padding(start = 12.dp)) {
            val title = stringResource(R.string.insights_title)
            Text(
                text = if (unlocked) title else stringResource(R.string.export_premium, title),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(R.string.insights_open_body),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CycleOverviewRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Default.CalendarViewMonth,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = firstLineInset(MaterialTheme.typography.bodyLarge, 20.dp))
                .size(20.dp),
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                text = stringResource(R.string.cycle_open),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(R.string.cycle_open_body),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TypeRow(
    spec: RecordTypeSpec<*>,
    status: TypeStatus,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val (icon, tint, description) = when (status) {
            TypeStatus.HAS_DATA -> Triple(
                Icons.Default.CheckCircle,
                MaterialTheme.colorScheme.primary,
                R.string.status_has_data,
            )
            TypeStatus.NO_DATA -> Triple(
                Icons.Default.RemoveCircleOutline,
                MaterialTheme.colorScheme.onSurfaceVariant,
                R.string.status_no_data,
            )
            TypeStatus.NOT_GRANTED -> Triple(
                Icons.Default.Lock,
                MaterialTheme.colorScheme.onSurfaceVariant,
                R.string.status_not_granted,
            )
            TypeStatus.CHECKING -> Triple(
                null,
                MaterialTheme.colorScheme.onSurfaceVariant,
                R.string.tile_loading,
            )
            TypeStatus.FAILED -> Triple(
                Icons.Default.ErrorOutline,
                MaterialTheme.colorScheme.onSurfaceVariant,
                R.string.tile_failed,
            )
        }

        if (icon == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .padding(2.dp)
                    // The line under the name already says it is loading.
                    .clearAndSetSemantics {},
                strokeWidth = 2.dp,
                color = tint,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = stringResource(description),
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                text = stringResource(spec.displayNameRes),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(description),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
