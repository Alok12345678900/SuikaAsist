package com.lanqi.weiassist.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lanqi.weiassist.AppViewModel
import com.lanqi.weiassist.R
import com.lanqi.weiassist.agent.Connectors

/**
 * Settings → Connectors: sign in to Google Drive, YouTube, Canva, Pinterest and more, so the assistant can use them
 * for the user (see Connectors). Each row opens to the service's own steps: its client ID, and Sign in.
 */
@Composable
fun ConnectorsSection(vm: AppViewModel) {
    val list by vm.connectorList.collectAsStateWithLifecycle()
    Text(
        stringResource(R.string.connectors_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
    )
    Group {
        list.forEachIndexed { i, st ->
            if (i > 0) GroupDivider()
            ConnectorRow(vm, st)
        }
    }
}

@Composable
private fun ConnectorRow(vm: AppViewModel, st: Connectors.Status) {
    val ctx = LocalContext.current
    val d = st.def
    var open by rememberSaveable(d.id) { mutableStateOf(false) }
    val error = st.error
    GroupRow(
        title = d.name,
        description = when {
            error != null -> error
            st.waiting -> stringResource(R.string.connector_waiting)
            st.connected -> stringResource(R.string.connector_connected)
            else -> stringResource(R.string.connector_not_connected)
        },
        descriptionColor = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = { open = !open },
        trailing = {
            if (st.connected) AppIcon(R.drawable.ic_check_circle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        },
    )
    if (!open) return
    Column(Modifier.fillMaxWidth().padding(GroupContentPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (d.isApiKey) {
            var key by remember(d.id) { mutableStateOf("") }
            OutlinedTextField(
                key, { key = it }, label = { Text(stringResource(R.string.connector_api_key)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                supportingText = if (st.hasKey) ({ Text(stringResource(R.string.connector_secret_saved)) }) else null,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveConnectorKey(d.id, key); key = "" }, enabled = key.isNotBlank()) { Text(stringResource(R.string.connector_save)) }
                if (st.connected) OutlinedButton(onClick = { vm.disconnectConnector(d.id) }) { Text(stringResource(R.string.connector_disconnect)) }
            }
        } else {
            Text(stringResource(R.string.connector_redirect_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(Connectors.REDIRECT, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
            if (d.consoleUrl.isNotBlank()) {
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(d.consoleUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text(stringResource(R.string.connector_open_console)) }
            }
            if (!d.verified) Text(stringResource(R.string.connector_unverified), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            var clientId by remember(d.id, st.clientId) { mutableStateOf(st.clientId) }
            var secret by remember(d.id) { mutableStateOf("") }
            OutlinedTextField(clientId, { clientId = it }, label = { Text(stringResource(R.string.connector_client_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (d.needsSecret) {
                OutlinedTextField(
                    secret, { secret = it }, label = { Text(stringResource(R.string.connector_client_secret)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    supportingText = if (st.hasSecret) ({ Text(stringResource(R.string.connector_secret_saved)) }) else null,
                )
            }
            val ready = clientId.isNotBlank() && (!d.needsSecret || secret.isNotBlank() || st.hasSecret)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.saveConnectorCredentials(d.id, clientId, secret); secret = ""; vm.connectConnector(d.id) },
                    enabled = ready && !st.waiting,
                ) { Text(stringResource(R.string.connector_sign_in)) }
                OutlinedButton(onClick = { vm.saveConnectorCredentials(d.id, clientId, secret); secret = "" }, enabled = ready) { Text(stringResource(R.string.connector_save)) }
                if (st.connected) TextButton(onClick = { vm.disconnectConnector(d.id) }) { Text(stringResource(R.string.connector_disconnect)) }
            }
            if (st.waiting || error != null) {
                var pasted by remember(d.id) { mutableStateOf("") }
                OutlinedTextField(pasted, { pasted = it }, label = { Text(stringResource(R.string.connector_paste)) }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { vm.finishConnector(d.id, pasted); pasted = "" }, enabled = pasted.isNotBlank()) { Text(stringResource(R.string.connector_finish)) }
            }
        }
    }
}
