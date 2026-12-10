package io.homeassistant.companion.android.vehicle

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.isAutomotive
import io.homeassistant.companion.android.util.vehicle.getHeaderBuilder
import io.homeassistant.companion.android.util.vehicle.startNativeActivity
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val LOGIN_POLL_INTERVAL = 1.seconds

class LoginScreen(context: CarContext, val serverManager: ServerManager) : Screen(context) {
    private var isLoggedIn: Boolean? = null

    init {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                isLoggedIn = null
                invalidate()
                isLoggedIn = checkLoggedIn()
                if (isLoggedIn != true) invalidate()
                while (isLoggedIn != true) {
                    delay(LOGIN_POLL_INTERVAL)
                    isLoggedIn = checkLoggedIn()
                }
                screenManager.pop()
            }
        }
    }

    private suspend fun checkLoggedIn(): Boolean = serverManager.isRegistered() &&
        serverManager.authenticationRepository().getSessionState() == SessionState.CONNECTED

    override fun onGetTemplate(): Template {
        if (isLoggedIn == null) {
            return GridTemplate.Builder()
                .setHeader(carContext.getHeaderBuilder(title = R.string.app_name, action = Action.APP_ICON).build())
                .setLoading(true)
                .build()
        }
        return MessageTemplate.Builder(carContext.getString(R.string.welcome_hass))
            .setIcon(CarIcon.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(if (isAutomotive) R.string.login else R.string.login_on_phone))
                    .setOnClickListener(
                        ParkedOnlyOnClickListener.create {
                            startNativeActivity(carContext)
                        },
                    )
                    .setFlags(Action.FLAG_PRIMARY)
                    .build(),
            )
            .build()
    }

    private val isAutomotive get() = carContext.isAutomotive()
}
