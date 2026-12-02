package com.nuvio.app.features.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.core.network.CloudflareDns
import com.nuvio.app.core.network.DnsDiagnostic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDnsSettings(
    isTablet: Boolean,
    diagnostics: StateFlow<DnsDiagnostic.Snapshot> = AppDns.diagnostic,
    runDiagnostic: () -> Unit = AppDns::test,
) {
    val requested by AppDns.requestedCloudflare.collectAsStateWithLifecycle()
    val active = AppDns.activeCloudflare
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val saveError = stringResource(Res.string.dns_save_error)
    var saving by remember { mutableStateOf(false) }
    var showDiagnostic by rememberSaveable { mutableStateOf(false) }
    val activeMode = stringResource(if (active) Res.string.dns_mode_cloudflare else Res.string.dns_mode_system)
    val modeInfo = if (requested != active) {
        stringResource(Res.string.dns_active_pending, activeMode)
    } else {
        stringResource(Res.string.dns_active_mode, activeMode)
    }

    SettingsGroup(isTablet = isTablet) {
        SettingsSwitchRow(
            title = stringResource(Res.string.dns_cloudflare),
            description = modeInfo,
            checked = requested,
            enabled = !saving,
            isTablet = isTablet,
            onCheckedChange = { enabled ->
                if (!saving) {
                    saving = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) { AppDns.setCloudflarePreference(enabled) }
                            if (!saved) Toast.makeText(context, saveError, Toast.LENGTH_SHORT).show()
                        } finally {
                            saving = false
                        }
                    }
                }
            },
        )
        SettingsGroupDivider(isTablet = isTablet)
        SettingsNavigationRow(
            title = stringResource(Res.string.dns_test_title),
            description = stringResource(Res.string.dns_test_domain, CloudflareDns.PROBE_HOST),
            isTablet = isTablet,
            onClick = {
                showDiagnostic = true
                runDiagnostic()
            },
        )
    }
    if (showDiagnostic) {
        DnsDiagnosticDialog(
            activeMode = activeMode,
            restartPending = requested != active,
            diagnostics = diagnostics,
            onRetry = runDiagnostic,
            onClose = { showDiagnostic = false },
        )
    }
}

@Composable
private fun DnsDiagnosticDialog(
    activeMode: String,
    restartPending: Boolean,
    diagnostics: StateFlow<DnsDiagnostic.Snapshot>,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val snapshot by diagnostics.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.dns_test_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(Res.string.dns_test_domain, CloudflareDns.PROBE_HOST))
                Text(stringResource(Res.string.dns_test_mode, activeMode))
                if (restartPending) Text(stringResource(Res.string.dns_test_pending))
                when (snapshot.phase) {
                    DnsDiagnostic.Phase.IDLE, DnsDiagnostic.Phase.RUNNING -> {
                        Text(stringResource(Res.string.dns_test_running))
                        if (snapshot.attempt > 0) Text(stringResource(Res.string.dns_test_attempt, snapshot.attempt))
                    }
                    DnsDiagnostic.Phase.NETWORK_CHANGED -> Text(stringResource(Res.string.dns_test_network_changed))
                    DnsDiagnostic.Phase.DONE -> {
                        val result = snapshot.result
                        val outcome = when (DnsDiagnostic.outcome(result)) {
                            DnsDiagnostic.Outcome.WORKING -> Res.string.dns_test_working
                            DnsDiagnostic.Outcome.PARTIAL -> Res.string.dns_test_partial
                            DnsDiagnostic.Outcome.NO_ADDRESSES -> Res.string.dns_test_no_addresses
                            DnsDiagnostic.Outcome.NO_RESPONSE -> Res.string.dns_test_no_response
                        }
                        Text(stringResource(outcome), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(Res.string.dns_test_attempt_duration, snapshot.attempt, result.elapsedMs))
                        DnsQueryResult(stringResource(Res.string.dns_test_ipv4), result.a)
                        DnsQueryResult(stringResource(Res.string.dns_test_ipv6), result.aaaa)
                    }
                }
                Text(stringResource(Res.string.dns_test_scope))
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(Res.string.dns_test_close)) }
        },
        dismissButton = {
            TextButton(onClick = onRetry, enabled = !snapshot.inProgress) {
                Text(stringResource(Res.string.dns_test_retry))
            }
        },
    )
}

@Composable
private fun DnsQueryResult(type: String, report: CloudflareDns.QueryReport) {
    val route = report.route
    val server = route?.let { CloudflareDns.ENDPOINTS[it] }.orEmpty()
    val routeLabel = if (route != null && route > 0) {
        stringResource(Res.string.dns_query_alternate_route, server)
    } else {
        server
    }
    val label = when (report.status) {
        CloudflareDns.QueryStatus.ADDRESSES ->
            stringResource(Res.string.dns_query_addresses, type, routeLabel, report.elapsedMs)
        CloudflareDns.QueryStatus.NO_ADDRESSES ->
            stringResource(Res.string.dns_query_no_addresses, type, routeLabel, report.elapsedMs)
        CloudflareDns.QueryStatus.TIMEOUT ->
            stringResource(Res.string.dns_query_timeout, type, report.elapsedMs)
        CloudflareDns.QueryStatus.NO_RESPONSE ->
            stringResource(Res.string.dns_query_no_response, type, report.elapsedMs)
    }
    Text(label)
}
