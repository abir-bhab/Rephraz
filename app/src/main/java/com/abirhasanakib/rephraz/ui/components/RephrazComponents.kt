// app/src/main/java/com/abirhasanakib/rephraz/ui/components/RephrazComponents.kt
package com.abirhasanakib.rephraz.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles

/**
 * Semantic tone for [RephrazStatusBadge].
 */
enum class BadgeTone {
    MINT,
    WARNING,
    DANGER,
    NEUTRAL
}

/**
 * Primary 4-tab destinations in the Calm Dark bottom navigation bar.
 * Tab order: Home, Commands, Keys, Settings.
 */
enum class RephrazBottomTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("home", "Home", Icons.Filled.Home, Icons.Outlined.Home),
    COMMANDS("commands", "Commands", Icons.Filled.Bolt, Icons.Outlined.Bolt),
    KEYS("keys", "Keys", Icons.Filled.Key, Icons.Outlined.Key),
    SETTINGS("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

/**
 * Calm Dark 24dp card surface with 1dp hairline border and flat tonal layering.
 */
@Composable
fun RephrazCard(
    modifier: Modifier = Modifier,
    containerColor: Color = RephrazColors.SurfaceCard,
    borderColor: Color = RephrazColors.BorderSubtle,
    contentPadding: PaddingValues = PaddingValues(RephrazSpacing.CardPad),
    verticalSpacing: Dp = RephrazSpacing.GutterMd,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(RephrazRadius.Card)
    val border = BorderStroke(1.dp, borderColor)

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            contentColor = RephrazColors.OnSurfaceCard,
            border = border,
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                content = content
            )
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            contentColor = RephrazColors.OnSurfaceCard,
            border = border,
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(verticalSpacing),
                content = content
            )
        }
    }
}

/**
 * Calm Dark 24dp card with zero inner padding for full-bleed divided row lists.
 */
@Composable
fun RephrazDividedCard(
    modifier: Modifier = Modifier,
    containerColor: Color = RephrazColors.SurfaceCard,
    borderColor: Color = RephrazColors.BorderSubtle,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Card),
        color = containerColor,
        contentColor = RephrazColors.OnSurfaceCard,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Column(content = content)
    }
}

/**
 * 1dp hairline divider matching Calm Dark border-subtle.
 */
@Composable
fun RephrazDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = RephrazColors.BorderSubtle
    )
}

/**
 * Single primary off-white pill CTA button (`#F2F2F3` fill, `#0B0B0E` label).
 */
@Composable
fun RephrazPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = RephrazSpacing.GutterXl, vertical = RephrazSpacing.GutterMd)
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = RephrazColors.Primary,
            contentColor = RephrazColors.OnPrimary,
            disabledContainerColor = RephrazColors.Primary.copy(alpha = 0.35f),
            disabledContentColor = RephrazColors.OnPrimary.copy(alpha = 0.7f)
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp
        ),
        contentPadding = contentPadding
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterSm))
        }
        Text(
            text = text,
            style = RephrazTextStyles.LabelLg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Elevated pill secondary button (`#1F1F26` fill, `1dp #26262D` border), or mint-tinted action pill
 * when [mintStyle] is true (used in onboarding setup step cards).
 */
@Composable
fun RephrazSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    mintStyle: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm)
) {
    val containerColor = if (mintStyle) RephrazColors.MintContainer else RephrazColors.SurfaceElevated
    val contentColor = if (mintStyle) RephrazColors.OnMintContainer else RephrazColors.OnSurfaceElevated
    val borderColor = if (mintStyle) RephrazColors.Mint else RephrazColors.BorderSubtle

    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) containerColor else RephrazColors.SurfaceElevated.copy(alpha = 0.5f),
        contentColor = if (enabled) contentColor else RephrazColors.OnSurfaceMuted.copy(alpha = 0.6f),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) borderColor else RephrazColors.BorderSubtle.copy(alpha = 0.5f)
        ),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = RephrazTextStyles.LabelMd,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Calm destructive pill button (`#2A1517` fill, `#E88A8A` label), reserved strictly for Delete/Clear.
 */
@Composable
fun RephrazDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm)
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) RephrazColors.DangerContainer else RephrazColors.DangerContainer.copy(alpha = 0.45f),
        contentColor = if (enabled) RephrazColors.OnDangerContainer else RephrazColors.OnDangerContainer.copy(alpha = 0.5f),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = RephrazTextStyles.LabelMd,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Circular 40dp icon button (used for back navigation on History and Add Snippet).
 */
@Composable
fun RephrazIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = RephrazColors.SurfaceCard,
    contentColor: Color = RephrazColors.OnSurface
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(40.dp),
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Pill status badge for Working, Done, Limit reached, Invalid key, and command tags.
 */
@Composable
fun RephrazStatusBadge(
    text: String,
    tone: BadgeTone,
    modifier: Modifier = Modifier,
    monospace: Boolean = false
) {
    val bgColor = when (tone) {
        BadgeTone.MINT -> RephrazColors.MintContainer
        BadgeTone.WARNING -> RephrazColors.WarningContainer
        BadgeTone.DANGER -> RephrazColors.DangerContainer
        BadgeTone.NEUTRAL -> RephrazColors.SurfaceElevated
    }
    val fgColor = when (tone) {
        BadgeTone.MINT -> RephrazColors.OnMintContainer
        BadgeTone.WARNING -> RephrazColors.OnWarningContainer
        BadgeTone.DANGER -> RephrazColors.OnDangerContainer
        BadgeTone.NEUTRAL -> RephrazColors.OnSurfaceMuted
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = bgColor,
        contentColor = fgColor,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Text(
            text = text,
            style = if (monospace) RephrazTextStyles.MonoSm else RephrazTextStyles.LabelSm,
            color = fgColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

/**
 * Selectable filter/option pill chip (used for Speed Mode pills and Snippet Category filters).
 */
@Composable
fun RephrazPillChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.MintContainer else RephrazColors.SurfaceElevated,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pillBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.OnMintContainer else RephrazColors.OnSurfaceMuted,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pillFg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.Mint else RephrazColors.BorderSubtle,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pillBorder"
    )

    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.padding(horizontal = RephrazSpacing.GutterMd, vertical = RephrazSpacing.GutterSm),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = RephrazTextStyles.LabelMd,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Equal-width segmented pill bar (used on Commands: Commands | Snippets | Playground).
 * Taller tactile pill segments (Item 23) spanning full width in equal parts.
 */
@Composable
fun RephrazSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        color = RephrazColors.SurfaceCard,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) RephrazColors.MintContainer else Color.Transparent,
                    animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                    label = "segBg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) RephrazColors.OnMintContainer else RephrazColors.OnSurfaceMuted,
                    animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                    label = "segText"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(bgColor)
                        .clickable { onSelect(index) }
                        .padding(vertical = 11.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = RephrazTextStyles.LabelMd,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Calm Dark 16dp text input field with optional label, monospace mode, password masking,
 * helper caption, inline error message, and optional explicit tap callback ([onFieldTap]).
 */
@Composable
fun RephrazTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    helperText: String? = null,
    errorText: String? = null,
    monospace: Boolean = false,
    isPassword: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
    fieldTestTag: String? = null,
    onFieldTap: (() -> Unit)? = null
) {
    var passwordVisible by remember { mutableStateOf(false) }
    val textStyle = if (monospace) RephrazTextStyles.MonoMd else RephrazTextStyles.BodyMd
    val interactionSource = remember { MutableInteractionSource() }

    if (onFieldTap != null) {
        LaunchedEffect(interactionSource, onFieldTap) {
            interactionSource.interactions.collect { interaction ->
                if (interaction is PressInteraction.Release) {
                    onFieldTap()
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
    ) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )
        }

        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fieldTestTag != null) Modifier.testTag(fieldTestTag) else Modifier),
            enabled = enabled,
            interactionSource = interactionSource,
            textStyle = textStyle.copy(color = RephrazColors.OnSurface),
            placeholder = placeholder?.let { hint ->
                {
                    Text(
                        text = hint,
                        style = textStyle,
                        color = RephrazColors.OnSurfaceMuted.copy(alpha = 0.7f)
                    )
                }
            },
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            isError = errorText != null,
            visualTransformation = if (isPassword && !passwordVisible) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            trailingIcon = when {
                trailingContent != null -> trailingContent
                isPassword -> {
                    {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (passwordVisible) "Hide key" else "Show key",
                                tint = RephrazColors.OnSurfaceMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                else -> null
            },
            shape = RoundedCornerShape(RephrazRadius.Md),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = RephrazColors.SurfaceElevated,
                unfocusedContainerColor = RephrazColors.SurfaceElevated,
                disabledContainerColor = RephrazColors.SurfaceElevated.copy(alpha = 0.5f),
                errorContainerColor = RephrazColors.SurfaceElevated,
                focusedBorderColor = RephrazColors.Mint,
                unfocusedBorderColor = RephrazColors.BorderSubtle,
                disabledBorderColor = RephrazColors.BorderSubtle.copy(alpha = 0.5f),
                errorBorderColor = RephrazColors.Danger,
                cursorColor = RephrazColors.Mint,
                focusedTextColor = RephrazColors.OnSurface,
                unfocusedTextColor = RephrazColors.OnSurface
            )
        )

        if (errorText != null) {
            Text(
                text = errorText,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.Danger
            )
        } else if (!helperText.isNullOrBlank()) {
            Text(
                text = helperText,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }
    }
}

/**
 * Slim Calm Dark search bar (`42dp` height, `SurfaceCard` fill, leading search icon, Item 22).
 */
@Composable
fun RephrazSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) RephrazColors.Mint else RephrazColors.BorderSubtle,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "searchBorder"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp),
        shape = RoundedCornerShape(RephrazRadius.Md),
        color = RephrazColors.SurfaceCard,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.size(18.dp)
            )

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isFocused = it.isFocused },
                    singleLine = true,
                    textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                    cursorBrush = SolidColor(RephrazColors.Mint)
                )
            }

            if (value.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable { onValueChange("") }
                )
            }
        }
    }
}

/**
 * Calm Dark pill toggle switch (`48dp x 28dp`) with optional title & description row.
 */
@Composable
fun RephrazToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) RephrazColors.Mint else RephrazColors.SurfaceElevated,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "toggleTrack"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) RephrazColors.OnMint else RephrazColors.OnSurfaceMuted,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "toggleThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 3.dp,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "toggleThumbOffset"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .semantics { role = Role.Switch },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Text(
                text = title,
                style = RephrazTextStyles.BodyLg,
                color = if (enabled) RephrazColors.OnSurface else RephrazColors.OnSurfaceMuted
            )
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted
                )
            }
        }

        Box(
            modifier = Modifier
                .width(48.dp)
                .height(28.dp)
                .clip(CircleShape)
                .background(trackColor)
                .then(
                    if (!checked) {
                        Modifier.border(1.dp, RephrazColors.BorderSubtle, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

/**
 * Section heading (`title-md`) with optional muted subtitle and trailing slot.
 */
@Composable
fun RephrazSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleColor: Color = RephrazColors.OnSurface,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Text(
                text = title,
                style = RephrazTextStyles.TitleMd,
                color = titleColor
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
            trailing()
        }
    }
}

/**
 * Top screen header (`headline-lg`) with optional circular back button and optional subtitle.
 */
@Composable
fun RephrazScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null
) {
    if (onBack != null) {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            RephrazIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Go back",
                onClick = onBack
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                Text(
                    text = title,
                    style = RephrazTextStyles.HeadlineLg,
                    color = RephrazColors.OnSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Text(
                text = title,
                style = RephrazTextStyles.HeadlineLg,
                color = RephrazColors.OnSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurfaceMuted
                )
            }
        }
    }
}

/**
 * Centered calm empty-state card with optional muted icon, one-line copy, and single action button.
 */
@Composable
fun RephrazEmptyState(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    secondaryNote: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    usePrimaryButton: Boolean = true
) {
    RephrazCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = RephrazSpacing.CardPad, vertical = RephrazSpacing.GutterXl),
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.size(32.dp)
                )
            }
            Text(
                text = message,
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurfaceMuted,
                textAlign = TextAlign.Center
            )
            if (!secondaryNote.isNullOrBlank()) {
                Text(
                    text = secondaryNote,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center
                )
            }
            if (actionLabel != null && onAction != null) {
                if (usePrimaryButton) {
                    RephrazPrimaryButton(text = actionLabel, onClick = onAction)
                } else {
                    RephrazSecondaryButton(text = actionLabel, onClick = onAction)
                }
            }
        }
    }
}

/**
 * Amber attention pill button (`#E8B86D` fill, `#2E1500` text), reserved strictly for attention
 * actions such as Setup Incomplete on Home Screen 30.
 */
@Composable
fun RephrazAmberButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm)
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) RephrazColors.Warning else RephrazColors.Warning.copy(alpha = 0.45f),
        contentColor = RephrazColors.OnWarning,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.padding(contentPadding),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnWarning,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Inline delete Undo bar (`#1F1F26` fill, 1dp `#26262D` border, mint Undo action) matching Screen 27.
 */
@Composable
fun RephrazUndoBar(
    message: String,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Card),
        color = RephrazColors.SurfaceElevated,
        contentColor = RephrazColors.OnSurface,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
            Text(
                text = "Undo",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Mint,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onUndo)
                    .padding(horizontal = RephrazSpacing.GutterXs, vertical = 2.dp)
            )
        }
    }
}

/**
 * Floating Command Error card matching Screen 28 (`#17171C` card, 1dp `#E88A8A` at 50% border,
 * soft-red error icon and copy, no Apply/Cancel buttons).
 */
@Composable
fun CommandErrorCard(
    message: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Card),
        color = RephrazColors.SurfaceCard,
        contentColor = RephrazColors.Danger,
        border = BorderStroke(1.dp, RephrazColors.Danger.copy(alpha = 0.5f)),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = RephrazSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            Icon(
                imageVector = Icons.Rounded.Error,
                contentDescription = null,
                tint = RephrazColors.Danger,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = message,
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.Danger,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * Fixed 4-tab Calm Dark bottom navigation bar (`Home`, `Commands`, `Keys`, `Settings`).
 * Flat `#0B0B0E` surface with `1dp #26262D` top hairline and `#8FE3C0` active tint.
 */
@Composable
fun RephrazBottomBar(
    currentRoute: String?,
    onSelectTab: (RephrazBottomTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(RephrazColors.Surface)
            .navigationBarsPadding()
    ) {
        RephrazDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterMd, vertical = RephrazSpacing.GutterSm),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RephrazBottomTab.entries.forEach { tab ->
                val isSelected = currentRoute == tab.route ||
                    (currentRoute == "history" && tab == RephrazBottomTab.HOME)
                val tint by animateColorAsState(
                    targetValue = if (isSelected) RephrazColors.Mint else RephrazColors.OnSurfaceMuted,
                    animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                    label = "navTabTint"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(RephrazRadius.Default))
                        .clickable { onSelectTab(tab) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Icon(
                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = tab.label,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = tab.label,
                        style = RephrazTextStyles.LabelSm,
                        color = tint,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
