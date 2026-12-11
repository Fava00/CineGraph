package com.martonegyed.presentation.components.common

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun AppSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    onSubmit: (() -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    leadingIcon: @Composable () -> Unit = { Icon(Icons.Default.Search, contentDescription = null) },
    trailingAction: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
        leadingIcon = leadingIcon,
        trailingIcon = if (value.isNotEmpty() || trailingAction != null) {
            {
                Row {
                    if (value.isNotEmpty()) {
                        IconButton(onClick = { onValueChange("") }, enabled = enabled) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                    trailingAction?.invoke()
                }
            }
        } else null,
        supportingText = supportingText,
        keyboardOptions = keyboardOptions,
        keyboardActions = onSubmit?.let { KeyboardActions(onSearch = { it() }, onDone = { it() }) }
            ?: KeyboardActions.Default
    )
}
