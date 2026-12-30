package org.lizardapps.sat.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Radios
import org.lizardapps.sat.core.Transmitter
import java.math.BigDecimal
import java.util.UUID

private fun toMhz(hz: Long?): String = hz?.let { BigDecimal.valueOf(it, 6).stripTrailingZeros().toPlainString() }.orEmpty()

private fun toHz(mhz: String): Long? =
    mhz.trim().replace(',', '.').toBigDecimalOrNull()?.movePointRight(6)?.toLong()?.takeIf { it in 1..300_000_000_000 }

@Composable
private fun Input(value: String, onChange: (String) -> Unit, @StringRes label: Int, valid: Boolean = true, number: Boolean = false) =
    OutlinedTextField(
        value, onChange, label = { Text(stringResource(label)) }, singleLine = true, isError = !valid,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(),
    )

@Composable
private fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, @StringRes label: Int) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked, onChange)
    }

/** A transmitter written by the user; [transmitter] null for a new one. */
@Composable
fun TransmitterDialog(noradId: Int, transmitter: Transmitter?, onDismiss: () -> Unit) {
    var description by rememberSaveable { mutableStateOf(transmitter?.description.orEmpty()) }
    var downLow by rememberSaveable { mutableStateOf(toMhz(transmitter?.downlinkLow)) }
    var downHigh by rememberSaveable { mutableStateOf(toMhz(transmitter?.downlinkHigh)) }
    var upLow by rememberSaveable { mutableStateOf(toMhz(transmitter?.uplinkLow)) }
    var upHigh by rememberSaveable { mutableStateOf(toMhz(transmitter?.uplinkHigh)) }
    var mode by rememberSaveable { mutableStateOf(transmitter?.mode.orEmpty()) }
    var uplinkMode by rememberSaveable { mutableStateOf(transmitter?.uplinkMode.orEmpty()) }
    var baud by rememberSaveable { mutableStateOf(transmitter?.baud?.toString()?.removeSuffix(".0").orEmpty()) }
    var inverting by rememberSaveable { mutableStateOf(transmitter?.inverting ?: false) }
    var alive by rememberSaveable { mutableStateOf(transmitter?.alive ?: true) }
    fun frequencyOk(text: String) = text.isBlank() || toHz(text) != null
    fun rangeOk(low: String, high: String) =
        frequencyOk(low) && frequencyOk(high) && (high.isBlank() || toHz(low).let { it != null && (toHz(high) ?: 0) >= it })
    val rate = baud.trim().toDoubleOrNull()?.takeIf { it > 0 }
    val valid = description.isNotBlank() && rangeOk(downLow, downHigh) && rangeOk(upLow, upHigh) &&
        (toHz(downLow) != null || toHz(upLow) != null) && (baud.isBlank() || rate != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (transmitter == null) R.string.catalog_tx_new else R.string.catalog_tx_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Input(description, { description = it }, R.string.catalog_tx_description)
                Input(downLow, { downLow = it }, R.string.catalog_tx_down_low, frequencyOk(downLow), number = true)
                Input(downHigh, { downHigh = it }, R.string.catalog_tx_down_high, rangeOk(downLow, downHigh), number = true)
                Input(upLow, { upLow = it }, R.string.catalog_tx_up_low, frequencyOk(upLow), number = true)
                Input(upHigh, { upHigh = it }, R.string.catalog_tx_up_high, rangeOk(upLow, upHigh), number = true)
                Input(mode, { mode = it }, R.string.catalog_tx_mode)
                Input(uplinkMode, { uplinkMode = it }, R.string.catalog_tx_uplink_mode)
                Input(baud, { baud = it }, R.string.catalog_tx_baud, baud.isBlank() || rate != null, number = true)
                Toggle(inverting, { inverting = it }, R.string.catalog_tx_inverting)
                Toggle(alive, { alive = it }, R.string.catalog_tx_alive)
                if (transmitter != null) TextButton(onClick = { Radios.remove(transmitter.id); onDismiss() }) {
                    Text(stringResource(R.string.catalog_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                Radios.save(
                    Transmitter(
                        id = transmitter?.id ?: "manual-${UUID.randomUUID()}", noradId = noradId, description = description.trim(),
                        downlinkLow = toHz(downLow), downlinkHigh = toHz(downHigh), uplinkLow = toHz(upLow), uplinkHigh = toHz(upHigh),
                        mode = mode.trim(), uplinkMode = uplinkMode.trim(), baud = rate, inverting = inverting, alive = alive, manual = true,
                    )
                )
                onDismiss()
            }) { Text(stringResource(R.string.catalog_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_cancel)) } },
    )
}
