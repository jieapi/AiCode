package com.aicode.feature.workspace.presentation.component

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.presentation.WorkspaceViewModel

internal fun Workspace.displayNameFor(alias: String?): String =
    alias.orEmpty().trim().ifBlank { name }

internal class ExternalWorkspaceAddAction(
    val start: () -> Unit,
    val prompting: State<Boolean>
)

@Composable
internal fun rememberExternalWorkspaceAdd(
    viewModel: WorkspaceViewModel,
    active: Boolean,
    onAdded: (Workspace) -> Unit
): ExternalWorkspaceAddAction {
    val context = LocalContext.current
    val warningDismissed by viewModel.externalWarningDismissed.collectAsStateWithLifecycle()
    val addError by viewModel.addError.collectAsStateWithLifecycle()
    var showWarning by remember { mutableStateOf(false) }
    var dontShowAgain by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val currentOnAdded by rememberUpdatedState(onAdded)

    // 添加外部工作区失败提示：消费后清除，避免重复弹 Toast
    LaunchedEffect(addError, active) {
        if (active && addError != null) {
            Toast.makeText(context, addError, Toast.LENGTH_LONG).show()
            viewModel.consumeAddError()
        }
    }

    LaunchedEffect(active) {
        if (!active) showWarning = false
    }

    // 系统目录选择器：选设备上的目录注册为外部本地工作区
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        picking = false
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.addExternalWorkspace(uri) { created ->
                if (created != null) currentOnAdded(created)
            }
        }
    }

    if (showWarning) {
        AlertDialog(
            onDismissRequest = { showWarning = false },
            title = { Text(stringResource(R.string.workspace_external_warning_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.workspace_external_warning_message))
                    Spacer(Modifier.height(Spacing.sm))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dontShowAgain = !dontShowAgain },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = dontShowAgain,
                            onCheckedChange = { dontShowAgain = it }
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.workspace_external_warning_dont_show_again))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (dontShowAgain) viewModel.setExternalWarningDismissed(true)
                    showWarning = false
                    picking = true
                    folderLauncher.launch(null)
                }) { Text(stringResource(R.string.workspace_external_warning_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { showWarning = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    val prompting = remember { derivedStateOf { showWarning || picking } }
    return ExternalWorkspaceAddAction(
        start = {
            if (warningDismissed) {
                picking = true
                folderLauncher.launch(null)
            } else {
                dontShowAgain = false
                showWarning = true
            }
        },
        prompting = prompting
    )
}
