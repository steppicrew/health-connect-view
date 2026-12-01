package de.steppicrew.healthconnectview.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.steppicrew.healthconnectview.R
import de.steppicrew.healthconnectview.health.RateLimit
import de.steppicrew.healthconnectview.ui.UiState

/**
 * A screen's failed read: Health Connect's quota explained where that was the reason, its own
 * message otherwise.
 */
@Composable
fun ErrorView(error: UiState.Error, icon: ImageVector, modifier: Modifier = Modifier) {
    if (error.rateLimited) {
        MessageView(
            icon = Icons.Default.HourglassTop,
            title = stringResource(R.string.rate_limit_title),
            body = stringResource(R.string.rate_limit_body) + "\n\n" + stringResource(
                R.string.rate_limit_settings_hint,
                stringResource(R.string.settings_keep_days),
                stringResource(R.string.settings_fewer_reads),
            ),
            modifier = modifier,
        )
    } else {
        MessageView(
            icon = icon,
            title = stringResource(R.string.detail_error_title),
            body = error.message,
            modifier = modifier,
        )
    }
}

/** Whether Health Connect refused one of this app's requests for its quota a short while ago. */
@Composable
fun recentlyRateLimited(): Boolean {
    val at by RateLimit.lastRefusedAt.collectAsState()
    return RateLimit.recentlyRefused(at)
}

/**
 * Above a list where some entries could not be read, when Health Connect's quota is why: one
 * explanation for all of them, rather than "Couldn't load" on each with no reason given.
 */
@Composable
fun RateLimitNotice(modifier: Modifier = Modifier) {
    val titleStyle = MaterialTheme.typography.titleSmall
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.padding(16.dp),
        ) {
            Icon(
                imageVector = Icons.Default.HourglassTop,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .padding(top = firstLineInset(titleStyle, NOTICE_ICON.dp), end = 12.dp)
                    .size(NOTICE_ICON.dp),
            )
            Column {
                Text(
                    text = stringResource(R.string.rate_limit_title),
                    style = titleStyle,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = stringResource(R.string.rate_limit_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 4.dp),
                )
                // Where to make it happen less: the two settings that ask less often.
                Text(
                    text = stringResource(
                        R.string.rate_limit_settings_hint,
                        stringResource(R.string.settings_keep_days),
                        stringResource(R.string.settings_fewer_reads),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

private const val NOTICE_ICON = 20
