@file:OptIn(ExperimentalTime::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.miraclebook

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

const val TIP_LINK = "https://paypal.me/paulmcevoyguitars"
const val TIP_DAYS_BEFORE_FIRST = 5
const val TIP_LATER_DAYS = 60L

/** days = different days a score was opened; stopped = never ask again; laterDay = earliest day to ask again. */
@Serializable
data class TipState(val days: List<Long> = emptyList(), val stopped: Boolean = false, val laterDay: Long = 0) {
    fun used(today: Long) = if (today in days || days.size >= TIP_DAYS_BEFORE_FIRST) this else copy(days = days + today)
    fun due(today: Long) = !stopped && days.size >= TIP_DAYS_BEFORE_FIRST && today >= laterDay
}

fun today(): Long = Clock.System.now().epochSeconds / 86_400

/** Kept in its own file so it is shared by all databases and not touched by backup restore. */
fun loadTip(platform: Platform): TipState =
    platform.readText("tip.json")?.let { runCatching { json.decodeFromString<TipState>(it) }.getOrNull() } ?: TipState()

fun saveTip(platform: Platform, t: TipState) = platform.writeText("tip.json", json.encodeToString(t))

@Composable
fun TipCard(modifier: Modifier, onTip: (String) -> Unit, onLater: () -> Unit, onNever: () -> Unit) {
    ElevatedCard(modifier.padding(12.dp).widthIn(max = 340.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("MiracleBook is free, and made by one guitar maker. If it's helping your playing, you can leave a tip.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(5, 10, 20).forEach { a -> OutlinedButton(onClick = { onTip("$TIP_LINK/${a}USD") }) { Text("$$a") } }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { onTip(TIP_LINK) }) { Text("Leave a tip") }
                TextButton(onClick = onLater) { Text("Maybe later") }
                TextButton(onClick = onNever) { Text("Don't ask again") }
            }
        }
    }
}
