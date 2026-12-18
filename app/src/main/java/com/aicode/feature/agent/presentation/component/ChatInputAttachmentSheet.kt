package com.aicode.feature.agent.presentation.component

import androidx.compose.runtime.Composable

/** 附件弹层：点「+」弹出；选任一来源或点外部都先收起弹层，再回调宿主。 */
@Composable
internal fun ChatInputAttachmentSheet(
    visible: Boolean,
    state: ChatInputState,
    actions: ChatInputActions,
    onDismiss: () -> Unit
) {
    if (visible) {
        AttachmentSheet(
            canUploadFiles = state.canUploadFiles && !state.isBusy,
            canUploadImages = state.canUploadImages && !state.isBusy,
            onUploadFile = {
                onDismiss()
                actions.onUploadFile()
            },
            onUploadImage = {
                onDismiss()
                actions.onUploadImage()
            },
            onTakePhoto = {
                onDismiss()
                actions.onTakePhoto()
            },
            onDismiss = onDismiss
        )
    }
}
