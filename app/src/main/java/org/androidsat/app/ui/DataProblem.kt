package org.androidsat.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.androidsat.app.R
import org.androidsat.app.appScope
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Source

/** Missing or old orbit data: a sentence and the button that fixes it. The catalogue keeps its own limit of downloads. */
@Composable
internal fun DataProblem(missing: Boolean, modifier: Modifier = Modifier) {
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    var answer by remember { mutableStateOf<String?>(null) }
    val busy = catalog.updating.isNotEmpty()
    val failed = catalog.sources.firstOrNull { it.enabled && it.error != null }?.error
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(if (missing) R.string.data_missing else R.string.data_stale), color = MaterialTheme.colorScheme.secondary,
            style = MaterialTheme.typography.bodyMedium)
        (answer ?: failed)?.let { Text(stringResource(R.string.data_failed, it), style = MaterialTheme.typography.bodySmall) }
        Button({
            answer = null
            appScope.launch {
                answer = Catalog.now.sources.filter { it.enabled && it.kind == Source.Kind.URL }.map { Catalog.update(it.id, force = true) }
                    .firstOrNull { it != null }
            }
        }, enabled = !busy) { Text(stringResource(if (busy) R.string.data_downloading else R.string.data_download)) }
    }
}
