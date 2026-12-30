package com.anonymous.bleunlock.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import com.anonymous.bleunlock.ui.components.DogasurSheet
import com.anonymous.bleunlock.ui.components.DogasurText
import com.anonymous.bleunlock.ui.components.HairlineInset
import com.anonymous.bleunlock.ui.components.ListGroup
import com.anonymous.bleunlock.ui.components.ListRow
import com.anonymous.bleunlock.ui.components.ValueTone
import com.anonymous.bleunlock.ui.format.formatPercent
import com.anonymous.bleunlock.ui.theme.DogasurColors
import com.anonymous.bleunlock.ui.theme.Spacing
import com.anonymous.bleunlock.ui.theme.Type

private const val NBSP = "\u00A0"

private fun updatedAgo(now: Long, updatedAt: Long): String {
    val seconds = maxOf(0L, (now - updatedAt) / 1000)
    if (seconds < 5) return "Updated just now"
    if (seconds < 60) return "Updated ${seconds}${NBSP}s ago"
    return "Updated ${seconds / 60}${NBSP}min ago"
}

private class DetailRow(val label: String, val value: String, val tone: ValueTone = ValueTone.DEFAULT)
private class DetailSection(val title: String, val rows: List<DetailRow>)

private fun detailSections(t: VehicleTelemetry): List<DetailSection> {
    val pack = buildList {
        t.socPercent?.let { add(DetailRow("Charge", "${formatPercent(it)}%", if (chargeSeverity(t.socPercent) != ChargeSeverity.HEALTHY) ValueTone.DANGER else ValueTone.DEFAULT)) }
        t.packVoltage?.let { add(DetailRow("Voltage", "%.1f${NBSP}V".format(it))) }
        t.packCurrent?.let { add(DetailRow("Current", "%.1f${NBSP}A".format(it))) }
        t.packTempC?.let { add(DetailRow("Temperature", "${Math.round(it)}${NBSP}°C")) }
        t.bmsState?.let { state ->
            add(DetailRow("State", state, if (state == "Fault" || state == "Critical Fault") ValueTone.DANGER else ValueTone.DEFAULT))
        }
        t.thermalRunaway?.let { add(DetailRow("Thermal", if (it) "Fault" else "Normal", if (it) ValueTone.DANGER else ValueTone.DEFAULT)) }
    }
    val motor = buildList {
        t.mcsTempC?.let { add(DetailRow("Temperature", "${Math.round(it)}${NBSP}°C")) }
        t.mcuState?.let { add(DetailRow("State", it, if (it == "Fault") ValueTone.DANGER else ValueTone.DEFAULT)) }
        t.operatingMode?.let { add(DetailRow("Mode", it)) }
    }
    val unit = buildList {
        t.wheelLocked?.let { add(DetailRow("Wheel", if (it) "Locked" else "Unlocked", if (it) ValueTone.WARNING else ValueTone.DEFAULT)) }
        t.ignitionOn?.let { add(DetailRow("Power", if (it) "On" else "Off")) }
        t.internalBatteryV?.let { v ->
            add(DetailRow("Backup battery", "%.2f${NBSP}V".format(v) + if (t.internalCharging == true) " · Charging" else ""))
        }
        t.externalBatteryV?.let { add(DetailRow("Vehicle supply", "%.1f${NBSP}V".format(it))) }
        t.gsmSignal?.let { add(DetailRow("Cellular signal", "$it")) }
    }
    return listOf(DetailSection("Battery pack", pack), DetailSection("Motor controller", motor), DetailSection("Lock unit", unit))
        .filter { it.rows.isNotEmpty() }
}

/** Battery details sheet: pack / motor controller / lock unit groups, omitting what's missing. */
@Composable
fun BatteryDetailsSheet(
    telemetry: VehicleTelemetry?,
    now: Long,
    onClose: () -> Unit,
) {
    DogasurSheet(
        visible = true,
        title = "Battery details",
        subtitle = if (telemetry != null) updatedAgo(now, telemetry.updatedAt) else "Waiting for the bike",
        onClose = onClose,
    ) {
        val sections = telemetry?.let { detailSections(it) } ?: emptyList()
        if (sections.isEmpty()) {
            DogasurText(
                text = "Details appear once the bike reports its status. Stay close to it.",
                size = Type.body,
                color = DogasurColors.TextSecondary,
                modifier = Modifier.padding(vertical = Spacing.lg),
            )
        } else {
            sections.forEach { section ->
                ListGroup(title = section.title) {
                    section.rows.forEachIndexed { index, row ->
                        if (index > 0) HairlineInset(Spacing.md)
                        ListRow(title = row.label, value = row.value, valueTone = row.tone)
                    }
                }
            }
        }
    }
}
