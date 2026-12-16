package com.nuvio.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.features.profiles.ProfileRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal fun formatBytes(value: Long): String {
    val locale = Locale.forLanguageTag("pt-BR")
    return when {
        value >= 1_000_000_000 -> String.format(locale, "%.2f GB", value / 1e9)
        value >= 1_000_000 -> String.format(locale, "%.2f MB", value / 1e6)
        value >= 1_000 -> String.format(locale, "%.1f kB", value / 1e3)
        else -> "$value B"
    }
}

private fun String.brDate() = split("-").reversed().joinToString("/")
private fun Volume.label() = if (!known) "Sem medição" else formatBytes(total) +
    if (gap || rx == null || tx == null) " · Parcial" else ""

@Composable
private fun VolumeDetails(volume: Volume) {
    Text(volume.label(), style = MaterialTheme.typography.headlineSmall)
    if (volume.known) {
        Text("Recebido ${volume.rx?.let(::formatBytes) ?: "indisponível"} · Envio ${volume.tx?.let(::formatBytes) ?: "indisponível"}")
        Text("Wi-Fi ${formatBytes(volume.wifi)} · Dados móveis ${formatBytes(volume.mobile)} · Rede indeterminada ${formatBytes(volume.unknown)}",
            style = MaterialTheme.typography.bodySmall)
    }
    if (volume.gap) Text("Há lacunas ou intervalos com divisão aproximada.")
}

@Composable
private fun UsageChart(days: Map<String, Volume>, start: String, end: String, daily: Boolean) {
    val ranges = remember(start, end, daily) {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cursor = Calendar.getInstance().apply { time = requireNotNull(format.parse(start)) }
        buildList {
            while (format.format(cursor.time) <= end) {
                val first = format.format(cursor.time)
                if (!daily) cursor.set(Calendar.DATE, cursor.getActualMaximum(Calendar.DATE))
                add(first to minOf(format.format(cursor.time), end))
                cursor.add(Calendar.DATE, 1)
            }
        }
    }
    val bars = ranges.map { days.sumPeriod(it.first, it.second) }
    val peak = maxOf(1L, bars.maxOf { it.total })
    var selected by rememberSaveable(start, end, daily) { mutableIntStateOf(ranges.lastIndex) }
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.Bottom) {
        bars.forEachIndexed { index, bar ->
            val (first, last) = ranges[index]
            val description = "${first.brDate()} a ${last.brDate()} · ${bar.label()}"
            Column(Modifier.width(if (daily) 48.dp else 76.dp).heightIn(min = 112.dp)
                .clickable { selected = index }.semantics { contentDescription = description },
                verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                if (bar.known) Box(Modifier.width(26.dp).height((3 + 80f * bar.total / peak).dp)
                    .background(if (selected == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        MaterialTheme.shapes.small))
                else Text("–")
                Text(if (daily) first.takeLast(2) else first.brDate().drop(3), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    val (first, last) = ranges[selected.coerceIn(ranges.indices)]
    Text("${first.brDate()} a ${last.brDate()} · ${bars[selected.coerceIn(bars.indices)].label()}")
}

@Composable
internal fun UsagePanel(close: () -> Unit) {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
    val owner = remember(auth, profiles.activeProfile) { playbackOwner() }
    val ledger by MobileUsage.data.collectAsStateWithLifecycle()
    val unavailable by MobileUsage.storageUnavailable.collectAsStateWithLifecycle()
    val profile = ledger.profile(owner)
    var byProfile by rememberSaveable { mutableStateOf(false) }
    var period by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable(owner) { mutableStateOf("") }
    var confirm by remember(owner) { mutableStateOf("") }
    val today = civilDay(System.currentTimeMillis())
    val start = periodStart(today, period)
    val days = if (byProfile) profile.days.mapValues { it.value.values.fold(Volume(), Volume::plus) } else ledger.app
    val since = if (byProfile) profile.since else ledger.since
    val actions = mapOf("history" to "Limpar os dez itens deste perfil", "profile" to "Apagar o consumo deste perfil",
        "app" to "Reiniciar a medição do aplicativo em todos os perfis")
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = close) { Text("Voltar") }
                Text("Consumo de internet", style = MaterialTheme.typography.headlineSmall)
                if (unavailable) Text("Medição parcial. Não foi possível salvar os últimos dados.",
                    color = MaterialTheme.colorScheme.error)
                listOf("Aplicativo neste celular", "Reproduções deste perfil").forEachIndexed { index, name ->
                    FilterChip(selected = byProfile == (index == 1), onClick = { byProfile = index == 1 },
                        label = { Text(name) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Semana", "12 meses", "Este ano").forEachIndexed { index, label ->
                        FilterChip(selected = period == index, onClick = { period = index }, label = { Text(label) })
                    }
                }
                Text("${start.brDate()} a ${today.brDate()}")
                if (since != null && since > start) Text("Dados desde ${since.brDate()}")
                VolumeDetails(days.sumPeriod(start, today))
                if (!byProfile && ledger.undated.known) {
                    Text("Sem data precisa · ${ledger.undated.label()} · fora dos períodos")
                }
                if (byProfile && profile.interrupted) {
                    Text("Medição parcial. O aplicativo foi interrompido e pode haver dados sem registro.")
                }
                UsageChart(days, start, today, period == 0)
                if (byProfile) {
                    listOf("Filmes", "Episódios", "Canais").forEach { kind ->
                        val part = profile.days.mapValues { it.value[kind] ?: Volume() }.sumPeriod(start, today)
                        Text("$kind · ${part.label()}")
                    }
                    Text("Sem início confirmado · ${profile.pending.sumPeriod(start, today).label()}")
                    Text("Dados de mídia observados no player. Envio HTTP, torrents simultâneos, pré-carga, reprodutores externos e algumas rotas nativas têm cobertura limitada.")
                } else {
                    Text("Estimativa do Android para esta instalação. Inclui capas, catálogos, tentativas e possível tráfego local ou de VPN. Não some ao consumo por perfil.")
                }
                HorizontalDivider()
                Text("Últimos 10 conteúdos deste perfil", style = MaterialTheme.typography.titleMedium)
                if (profile.history.isEmpty()) Text("Nenhuma reprodução confirmada")
                profile.history.forEach { item ->
                    Card(onClick = { expanded = if (expanded == item.session) "" else item.session },
                        modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(item.title)
                            Text(item.volume.label())
                            if (expanded == item.session) {
                                Text("${civilDay(item.started).brDate()} · ${item.source}")
                                Text("Assistido · ${item.watched / 60000} min ${item.watched / 1000 % 60} s")
                                VolumeDetails(item.volume)
                            }
                        }
                    }
                }
                actions.forEach { (id, label) -> TextButton(onClick = { confirm = id }) { Text(label) } }
            }
        }
        if (confirm.isNotEmpty()) AlertDialog(onDismissRequest = { confirm = "" },
            title = { Text("${actions[confirm]}?") },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = { MobileUsage.clear(owner, confirm); confirm = "" }) { Text("Confirmar") } })
    }
}
