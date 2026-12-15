package io.homeassistant.companion.android.onboarding.connection

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.AlertCircleOutline
import io.github.timoptr.mdiicons.generated.CheckCircleOutline
import io.github.timoptr.mdiicons.generated.CircleOutline
import io.github.timoptr.mdiicons.generated.Refresh
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAIconButton
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HAFontSize
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckResult
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckState
import kotlinx.coroutines.launch

private const val FULL_ROTATION_DEGREES = 360f
private const val ROTATION_DURATION_MS = 800

/**
 * Reusable connectivity checks section that displays the results of connectivity checks.
 * Can be embedded in error screens or standalone connectivity check screens.
 *
 * @param connectivityCheckState The current connectivity check state
 * @param onRetryConnectivityCheck Callback when running the checks again is requested
 * @param modifier Optional modifier
 */
@Composable
fun ConnectivityChecksSection(
    connectivityCheckState: ConnectivityCheckState,
    onRetryConnectivityCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
    ) {
        ChecksHeader(
            enabled = connectivityCheckState.isComplete,
            onRetryConnectivityCheck = onRetryConnectivityCheck,
        )

        CheckResultRow(
            label = stringResource(commonR.string.connection_check_dns),
            result = connectivityCheckState.dnsResolution,
        )

        CheckResultRow(
            label = stringResource(commonR.string.connection_check_port),
            result = connectivityCheckState.portReachability,
        )

        CheckResultRow(
            label = stringResource(commonR.string.connection_check_tls),
            result = connectivityCheckState.tlsCertificate,
        )

        CheckResultRow(
            label = stringResource(commonR.string.connection_check_server),
            result = connectivityCheckState.serverConnection,
        )

        CheckResultRow(
            label = stringResource(commonR.string.connection_check_home_assistant),
            result = connectivityCheckState.homeAssistantVerification,
        )

        if (connectivityCheckState.isComplete && !connectivityCheckState.hasFailure) {
            Text(
                text = stringResource(commonR.string.connection_check_all_passed),
                style = HATextStyle.BodyMedium.copy(textAlign = TextAlign.Start),
                color = LocalHAColorScheme.current.colorTextSecondary,
            )
        }
    }
}

@Composable
private fun ChecksHeader(enabled: Boolean, onRetryConnectivityCheck: () -> Unit) {
    val rotation = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(commonR.string.connection_check_title),
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            modifier = Modifier.weight(1f),
        )
        HAIconButton(
            icon = Mdi.Refresh.rememberImageVector(),
            onClick = {
                coroutineScope.launch {
                    rotation.snapTo(0f)
                    rotation.animateTo(FULL_ROTATION_DEGREES, tween(durationMillis = ROTATION_DURATION_MS))
                }
                onRetryConnectivityCheck()
            },
            contentDescription = stringResource(commonR.string.connection_check_run_again),
            enabled = enabled,
            modifier = Modifier
                // Let the tap target overflow vertically so it does not add space around the title
                .height(HADimens.SPACE6)
                .wrapContentHeight(unbounded = true)
                .rotate(rotation.value),
        )
    }
}

@Composable
private fun CheckResultRow(label: String, result: ConnectivityCheckResult) {
    val iconTint by animateColorAsState(
        targetValue = when (result) {
            is ConnectivityCheckResult.Success -> LocalHAColorScheme.current.colorFillPrimaryLoudResting
            is ConnectivityCheckResult.Failure -> LocalHAColorScheme.current.colorOnDangerQuiet
            is ConnectivityCheckResult.NotApplicable,
            is ConnectivityCheckResult.InProgress,
            is ConnectivityCheckResult.Pending,
            -> LocalHAColorScheme.current.colorOnNeutralQuiet
        },
        label = "iconTint",
    )

    val iconModifier = Modifier.size(24.dp)
    val textStyle = HATextStyle.BodyMedium.copy(fontSize = HAFontSize.S)

    Row(
        modifier = Modifier
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = result,
            transitionSpec = {
                fadeIn() togetherWith fadeOut()
            },
            label = "iconAnimation",
        ) { animatedResult ->
            when (animatedResult) {
                is ConnectivityCheckResult.Success -> Icon(
                    imageVector = Mdi.CheckCircleOutline.rememberImageVector(),
                    contentDescription = stringResource(commonR.string.successful),
                    modifier = iconModifier,
                    tint = iconTint,
                )
                is ConnectivityCheckResult.Failure -> Icon(
                    imageVector = Mdi.AlertCircleOutline.rememberImageVector(),
                    contentDescription = stringResource(commonR.string.state_error),
                    modifier = iconModifier,
                    tint = iconTint,
                )
                is ConnectivityCheckResult.NotApplicable -> Icon(
                    imageVector = Mdi.CircleOutline.rememberImageVector(),
                    contentDescription = stringResource(
                        commonR.string.not_applicable_content_description,
                    ),
                    modifier = iconModifier,
                    tint = iconTint,
                )
                is ConnectivityCheckResult.InProgress,
                is ConnectivityCheckResult.Pending,
                -> CircularProgressIndicator(
                    modifier = iconModifier,
                    color = iconTint,
                    strokeWidth = 2.dp,
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = HATextStyle.BodyMedium,
            )

            AnimatedContent(
                targetState = result,
                transitionSpec = {
                    fadeIn() togetherWith fadeOut()
                },
                label = "resultContent",
            ) { animatedResult ->
                Text(
                    text = animatedResult.message(),
                    style = textStyle,
                    color = animatedResult.messageColor(),
                )
            }
        }
    }
}

@Composable
@ReadOnlyComposable
private fun ConnectivityCheckResult.message(): String = when (this) {
    is ConnectivityCheckResult.Success -> details ?: stringResource(messageResId)
    is ConnectivityCheckResult.Failure -> details?.let { stringResource(messageResId, it) }
        ?: stringResource(messageResId)
    is ConnectivityCheckResult.NotApplicable -> stringResource(messageResId)
    ConnectivityCheckResult.InProgress,
    ConnectivityCheckResult.Pending,
    -> stringResource(commonR.string.loading)
}

@Composable
@ReadOnlyComposable
private fun ConnectivityCheckResult.messageColor(): Color = when (this) {
    is ConnectivityCheckResult.Failure -> LocalHAColorScheme.current.colorOnDangerQuiet
    is ConnectivityCheckResult.Success,
    is ConnectivityCheckResult.NotApplicable,
    -> LocalHAColorScheme.current.colorTextSecondary
    ConnectivityCheckResult.InProgress,
    ConnectivityCheckResult.Pending,
    -> LocalHAColorScheme.current.colorOnNeutralQuiet
}

@Preview
@Composable
private fun PreviewConnectivityChecksSection() {
    HAThemeForPreview {
        ConnectivityChecksSection(
            connectivityCheckState = ConnectivityCheckState(),
            onRetryConnectivityCheck = {},
        )
    }
}

@Preview
@Composable
private fun PreviewConnectivityChecksSectionMixed() {
    HAThemeForPreview {
        ConnectivityChecksSection(
            connectivityCheckState = ConnectivityCheckState(
                dnsResolution = ConnectivityCheckResult.Success(commonR.string.connection_check_dns, "192.168.1.10"),
                portReachability = ConnectivityCheckResult.Success(commonR.string.connection_check_port, "80"),
                tlsCertificate = ConnectivityCheckResult.NotApplicable(
                    commonR.string.connection_check_tls_not_applicable,
                ),
                serverConnection = ConnectivityCheckResult.Failure(
                    commonR.string.connection_check_error_http_status,
                    "502",
                ),
                homeAssistantVerification = ConnectivityCheckResult.Failure(
                    commonR.string.connection_check_skipped,
                ),
            ),
            onRetryConnectivityCheck = {},
        )
    }
}
