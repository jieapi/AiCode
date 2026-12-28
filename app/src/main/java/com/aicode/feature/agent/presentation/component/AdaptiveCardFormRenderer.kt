package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.semanticColors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.runtime.compositionLocalOf
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.AppTextField
import com.aicode.feature.agent.domain.provider.model.ActionSubmitElement
import com.aicode.feature.agent.domain.provider.model.InputListElement
import com.aicode.feature.agent.domain.provider.model.InputSelectElement
import com.aicode.feature.agent.domain.provider.model.InputTextElement
import com.aicode.feature.agent.domain.provider.model.InputToggleElement
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Play
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Trash2
import compose.icons.FeatherIcons
import com.aicode.core.ui.AppIcon

internal val LocalCardFormState = compositionLocalOf<MutableMap<String, Any>?> { null }
internal val LocalCardOnSubmit = compositionLocalOf<((String, String?, Map<String, Any>) -> Unit)?> { null }

@Composable
internal fun RenderInputText(
    element: InputTextElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    val currentVal = formState?.get(element.id)?.toString() ?: element.defaultValue
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (element.label.isNotBlank()) {
            Text(
                text = element.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        AppTextField(
            value = currentVal,
            onValueChange = { newVal -> formState?.set(element.id, newVal) },
            placeholder = element.placeholder.ifBlank { null },
            singleLine = !element.multiline,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun RenderInputSelect(
    element: InputSelectElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    val currentVal = formState?.get(element.id)?.toString() ?: element.defaultValue
    var expanded by remember { mutableStateOf(false) }
    val currentChoice = element.choices.firstOrNull { it.value == currentVal } ?: element.choices.firstOrNull()
    val displayTitle = currentChoice?.title ?: currentVal

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = element.label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                AppIcon(
                    imageVector = FeatherIcons.ChevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(MaterialTheme.semanticColors.cardSurface)
            ) {
                element.choices.forEach { choice ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = choice.title,
                                color = if (choice.value == currentVal) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (choice.value == currentVal) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        onClick = {
                            formState?.set(element.id, choice.value)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun RenderInputToggle(
    element: InputToggleElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    val currentVal = (formState?.get(element.id) as? Boolean) ?: element.defaultValue
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = element.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            element.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        AppSwitch(
            checked = currentVal,
            onCheckedChange = { formState?.set(element.id, it) }
        )
    }
}

@Composable
internal fun RenderInputList(
    element: InputListElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    @Suppress("UNCHECKED_CAST")
    val list = (formState?.get(element.id) as? List<String>) ?: element.defaultValues
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (element.label.isNotBlank()) {
            Text(
                text = element.label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        list.forEachIndexed { index, param ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AppTextField(
                    value = param,
                    onValueChange = { newVal ->
                        val updated = list.toMutableList()
                        updated[index] = newVal
                        formState?.set(element.id, updated)
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = element.placeholder.ifBlank {
                        stringResource(R.string.card_form_param_placeholder)
                    }
                )
                IconButton(
                    onClick = {
                        val updated = list.toMutableList()
                        updated.removeAt(index)
                        formState?.set(element.id, updated)
                    }
                ) {
                    AppIcon(
                        imageVector = FeatherIcons.Trash2,
                        contentDescription = stringResource(R.string.common_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .clickable {
                    val updated = list.toMutableList()
                    updated.add("")
                    formState?.set(element.id, updated)
                }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AppIcon(
                imageVector = FeatherIcons.Plus,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = stringResource(R.string.card_form_add_param),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
internal fun RenderActionSubmit(
    element: ActionSubmitElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    val onSubmit = LocalCardOnSubmit.current
    Button(
        onClick = {
            onSubmit?.invoke(element.id, element.commandTemplate, formState?.toMap() ?: emptyMap())
        },
        shape = RoundedCornerShape(Radius.mdLarge),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppIcon(
                imageVector = FeatherIcons.Play,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = element.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
