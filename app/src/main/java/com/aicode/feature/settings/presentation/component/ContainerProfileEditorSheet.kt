package com.aicode.feature.settings.presentation.component

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.SegmentedTabs
import com.aicode.core.ui.rememberSheetFlingFix
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.execution.domain.ContainerRuntime
import com.aicode.feature.execution.domain.RootfsSource
import com.aicode.feature.execution.domain.ExecutionMode
import com.aicode.feature.execution.domain.DEFAULT_REMOTE_WORKSPACE_ROOT
import com.aicode.feature.workspace.domain.model.RemoteConnection
import com.aicode.feature.workspace.domain.model.RemoteProtocol
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.RefreshCw
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 添加/编辑镜像的 ModalBottomSheet：顶部标签切换本地镜像 / 远程 SSH（仅添加时可选，编辑时锁定——
 * 模式创建后不可改，本地切远程会丢本地 rootfs，换模式只能新建）。
 * 本地镜像分支：名称、shell 路径、额外绑定、额外参数、选 tar.gz 文件。
 * 远程 SSH 分支：名称、下拉选工作区已配置的 SFTP 通道、远程工作区路径。
 * 编辑内置 Alpine 时镜像来源保持内置（可选导入新文件覆盖，导入后转为自定义容器）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileEditSheet(
    initial: ContainerProfile?,
    defaultContainerId: String = ContainerProfile.BUILTIN_ID,
    remoteConnections: List<RemoteConnection>,
    onDismiss: () -> Unit,
    onReset: (() -> Unit)? = null,
    onConfirm: (ContainerProfile, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    val flingFix = rememberSheetFlingFix(sheetState)
    val localScrollState = rememberScrollState()
    val remoteScrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    // SFTP 通道才适合 SSH exec（FTP/LOCAL 不走 sshj）
    val sshConnections = remoteConnections.filter { it.protocol == RemoteProtocol.SFTP }
    // 编辑内置 Alpine 时保持 Asset 来源（可选导入覆盖）
    val initialAsset = initial?.rootfsSource as? RootfsSource.Asset

    var mode by remember { mutableStateOf(initial?.mode ?: ExecutionMode.LOCAL_PROOT) }
    var name by remember { mutableStateOf(initial?.name ?: "") }
    // 是否设为默认容器（仅本地镜像生效；默认容器是远程模式下本地 MCP 等服务的运行容器）
    var setAsDefault by remember { mutableStateOf(initial?.id == defaultContainerId) }
    var useTawcroot by remember {
        mutableStateOf(initial?.runtime == ContainerRuntime.TAWCROOT)
    }
    val tawcrootSupported = remember {
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
            android.os.Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
    }
    // 本地镜像字段
    var shellPath by remember { mutableStateOf(initial?.shellPath ?: "/bin/sh") }
    val bindingsList = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            addAll(initial?.extraBindings?.map { b ->
                val parts = b.split(":", limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else b to ""
            } ?: emptyList())
        }
    }
    val argsList = remember {
        mutableStateListOf<String>().apply { addAll(initial?.extraArgs ?: emptyList()) }
    }
    val envList = remember {
        mutableStateListOf<Pair<String, String>>().apply {
            addAll(initial?.env?.toList() ?: emptyList())
        }
    }
    val initialUri = (initial?.rootfsSource as? RootfsSource.LocalFile)?.uri
    var pickedUri by remember { mutableStateOf(initialUri) }
    var pickedName by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    LaunchedEffect(pickedUri) {
        pickedName = pickedUri?.let { queryImageDisplayName(context, it) }
    }
    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) pickedUri = uri.toString() }
    // 远程 SSH 字段
    val initialSsh = (initial?.rootfsSource as? RootfsSource.RemoteSsh)
    var selectedConnId by remember { mutableStateOf(initialSsh?.connectionId ?: sshConnections.firstOrNull()?.id ?: "") }
    var remotePath by remember { mutableStateOf(initialSsh?.remoteWorkspacePath ?: "") }
    var connExpanded by remember { mutableStateOf(false) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets(0.dp) },
        dialogMaxWidth = 600.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.85f)
                .imePadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 顶部：居中标题 + 右上角重置（编辑态）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.size(36.dp))
                Text(
                    text = if (initial == null) stringResource(R.string.container_add_image) else stringResource(R.string.container_edit_image),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
                if (initial != null && onReset != null) {
                    IconButton(
                        onClick = onReset,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            FeatherIcons.RefreshCw,
                            contentDescription = stringResource(R.string.container_reset),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.size(36.dp))
                }
            }

            // 本地镜像 / 远程 SSH 切换：与侧边栏共用同一份滑块分段控件。
            // 仅添加时可选；编辑时锁定——模式一旦创建不可改（本地切远程会丢本地 rootfs），换模式只能新建。
            val modes = listOf(ExecutionMode.LOCAL_PROOT, ExecutionMode.REMOTE_SSH)
            SegmentedTabs(
                selected = modes.indexOf(mode).coerceAtLeast(0),
                labels = listOf(
                    stringResource(R.string.container_local_image),
                    stringResource(R.string.container_remote_ssh)
                ),
                onSelect = { mode = modes[it] },
                enabled = initial == null
            )

            // 中间可滚动表单区域：通过 weight(1f) 撑满剩余高度，杜绝左右 tab 切换时高度跳动
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(flingFix)
            ) {
                if (mode == ExecutionMode.LOCAL_PROOT) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(localScrollState),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ContainerField(
                            value = name,
                            onValueChange = { name = it },
                            label = stringResource(R.string.common_name)
                        )

                        ContainerField(
                            value = shellPath,
                            onValueChange = { shellPath = it },
                            label = stringResource(R.string.container_shell_path)
                        )

                        MountListEditor(
                            title = stringResource(R.string.container_extra_bindings),
                            items = bindingsList,
                            emptyText = stringResource(R.string.container_no_bindings),
                            addText = stringResource(R.string.container_add_binding)
                        )

                        StringListEditor(
                            title = stringResource(R.string.container_extra_proot_args),
                            items = argsList,
                            itemLabel = stringResource(R.string.container_arg_value),
                            itemHint = "-k",
                            emptyText = stringResource(R.string.container_no_args),
                            addText = stringResource(R.string.container_add_arg)
                        )

                        PairListEditor(
                            title = stringResource(R.string.container_env_vars),
                            items = envList,
                            keyLabel = stringResource(R.string.container_env_name),
                            keyHint = "MY_VAR",
                            valueLabel = stringResource(R.string.container_env_value),
                            valueHint = "value",
                            emptyText = stringResource(R.string.container_no_env_vars),
                            addText = stringResource(R.string.container_add_env_var)
                        )

                        // 内置镜像固定为内置来源，不支持导入覆盖，隐藏文件选择
                        if (initial?.rootfsSource !is RootfsSource.Asset) {
                            Spacer(modifier = Modifier.size(Spacing.xs))
                            Surface(
                                onClick = { pickLauncher.launch(arrayOf("*/*")) },
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        FeatherIcons.HardDrive,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = pickedName
                                            ?: if (pickedUri != null) stringResource(R.string.container_file_selected)
                                            else stringResource(R.string.container_select_image_file),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // 实验性运行时开关：仅 Android 10+ 64 位设备可开启；若已有配置开启过也展示以便关闭回退 PRoot
                        if (tawcrootSupported || useTawcroot) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.container_experimental_tawcroot),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(R.string.container_experimental_tawcroot_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                                AppSwitch(
                                    checked = useTawcroot,
                                    onCheckedChange = { useTawcroot = it }
                                )
                            }
                        }

                        // 设为默认容器：远程工作区模式下本地 MCP 等服务的运行容器
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.container_set_as_default),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.container_default_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                            AppSwitch(
                                checked = setAsDefault,
                                onCheckedChange = { setAsDefault = it }
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(remoteScrollState),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ContainerField(
                            value = name,
                            onValueChange = { name = it },
                            label = stringResource(R.string.common_name)
                        )

                        ExposedDropdownMenuBox(
                            expanded = connExpanded,
                            onExpandedChange = { connExpanded = !connExpanded }
                        ) {
                            val selectedName = sshConnections.firstOrNull { it.id == selectedConnId }?.name
                                ?: stringResource(R.string.container_select_ssh_channel)
                            ContainerField(
                                value = selectedName,
                                onValueChange = {},
                                readOnly = true,
                                label = stringResource(R.string.container_ssh_channel),
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = connExpanded) },
                                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            )
                            ExposedDropdownMenu(
                                expanded = connExpanded,
                                onDismissRequest = { connExpanded = false }
                            ) {
                                if (sshConnections.isEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.container_no_sftp_channel)) },
                                        onClick = { connExpanded = false }
                                    )
                                } else {
                                    sshConnections.forEach { conn ->
                                        DropdownMenuItem(
                                            text = { Text("${conn.name} (${conn.host}:${conn.port})") },
                                            onClick = {
                                                selectedConnId = conn.id
                                                if (remotePath.isBlank()) {
                                                    remotePath = DEFAULT_REMOTE_WORKSPACE_ROOT
                                                }
                                                connExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        ContainerField(
                            value = remotePath,
                            onValueChange = { remotePath = it },
                            label = stringResource(R.string.container_remote_workspace_path),
                            placeholder = DEFAULT_REMOTE_WORKSPACE_ROOT
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.size(Spacing.xs))
            Button(
                onClick = {
                    importing = true
                    scope.launch {
                        val finalUri = pickedUri?.let { uri ->
                            withContext(Dispatchers.IO) { copyImageToPrivate(context, uri, initial?.id) }
                                ?: pickedUri
                        } ?: pickedUri
                        importing = false
                        val profile = buildProfile(
                            initial = initial,
                            mode = mode,
                            name = name,
                            shellPath = shellPath,
                            bindings = bindingsList
                                .filter { it.first.isNotBlank() && it.second.isNotBlank() }
                                .map { (local, container) -> "${local.trim()}:${container.trim()}" },
                            args = argsList.map { it.trim() }.filter { it.isNotEmpty() },
                            env = envList
                                .map { it.first.trim() to it.second }
                                .filter { it.first.isNotEmpty() }
                                .toMap(),
                            pickedUri = finalUri,
                            selectedConnId = selectedConnId,
                            remotePath = remotePath,
                            runtime = if (useTawcroot) ContainerRuntime.TAWCROOT else ContainerRuntime.PROOT
                        )
                        if (profile != null) {
                            onConfirm(profile, setAsDefault && profile.mode == ExecutionMode.LOCAL_PROOT)
                        }
                    }
                },
                enabled = !importing && canConfirm(mode, pickedUri, initialAsset, selectedConnId, sshConnections),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(FeatherIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(
                        when {
                            importing -> R.string.container_importing
                            initial == null -> R.string.common_add
                            else -> R.string.common_save
                        }
                    ),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

/**
 * 据表单状态构造 ContainerProfile；校验不通过返回 null（按钮已 disabled，此处再兜底）。
 * 本地镜像：选了文件 → 导入的自定义容器（isBuiltin=false）；未选文件且原为内置 → 保持内置 Asset 来源（isBuiltin=true）。
 */
private fun buildProfile(
    initial: ContainerProfile?,
    mode: ExecutionMode,
    name: String,
    shellPath: String,
    bindings: List<String>,
    args: List<String>,
    env: Map<String, String>,
    pickedUri: String?,
    selectedConnId: String,
    remotePath: String,
    runtime: ContainerRuntime = ContainerRuntime.PROOT
): ContainerProfile? {
    return when (mode) {
        ExecutionMode.LOCAL_PROOT -> {
            val assetSource = initial?.rootfsSource as? RootfsSource.Asset
            val rootfsSource = if (pickedUri != null) RootfsSource.LocalFile(pickedUri) else assetSource ?: return null
            ContainerProfile(
                id = "", // 由调用方覆写
                name = name,
                rootfsSource = rootfsSource,
                shellPath = shellPath.ifBlank { null },
                extraBindings = bindings,
                // 本地导入镜像默认注入 proot 参数；与用户手动添加走同一路径（extraArgs），拼接位置一致。
                extraArgs = if (args.isEmpty() && rootfsSource is RootfsSource.LocalFile)
                    ContainerProfile.DEFAULT_PROOT_ARGS else args,
                env = env,
                isBuiltin = rootfsSource is RootfsSource.Asset,
                mode = ExecutionMode.LOCAL_PROOT,
                runtime = runtime
            )
        }

        ExecutionMode.REMOTE_SSH -> {
            if (selectedConnId.isBlank()) return null
            ContainerProfile(
                id = "", // 由调用方覆写
                name = name,
                rootfsSource = RootfsSource.RemoteSsh(selectedConnId, remotePath),
                shellPath = null,
                isBuiltin = false,
                mode = ExecutionMode.REMOTE_SSH
            )
        }
    }
}

/** 保存按钮可用条件：本地镜像需选了文件（编辑内置时保持内置也可保存），远程 SSH 需选了通道。 */
private fun canConfirm(
    mode: ExecutionMode,
    pickedUri: String?,
    initialAsset: RootfsSource.Asset?,
    selectedConnId: String,
    sshConnections: List<RemoteConnection>
): Boolean = when (mode) {
    ExecutionMode.LOCAL_PROOT -> pickedUri != null || initialAsset != null
    ExecutionMode.REMOTE_SSH -> sshConnections.isNotEmpty() && selectedConnId.isNotBlank()
}

/**
 * 把所选镜像文件复制一份到 App 私有目录（rootfs_images/）保存副本，返回副本 file uri；
 * 已是 file uri（私有副本或历史数据）时不复制直接返回原值；复制失败返回 null（调用方回退原 uri）。
 */
private fun copyImageToPrivate(context: Context, uriString: String, profileId: String?): String? {
    if (uriString.startsWith("file://")) return uriString
    val uri = Uri.parse(uriString)
    return runCatching {
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.let { ".$it" } ?: ""
        val destDir = File(context.filesDir, "rootfs_images").apply { mkdirs() }
        val dest = File(destDir, "import_${profileId ?: System.currentTimeMillis()}$ext")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        Uri.fromFile(dest).toString()
    }.getOrNull()
}

/** 查询所选镜像文件的显示名：content uri 用 OpenableColumns，file uri 回退路径末段。 */
private fun queryImageDisplayName(context: Context, uriString: String): String? {
    val uri = Uri.parse(uriString)
    if (uri.scheme == "content") {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
    }
    return uri.lastPathSegment
}
