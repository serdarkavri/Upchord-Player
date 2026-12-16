package com.serdarkavri.upchord.ui.performance

import android.content.Context
import android.util.Log
import androidx.profileinstaller.ProfileInstaller
import com.serdarkavri.upchord.ui.player.warmAgslMeshShader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

enum class BaselineProfileStatus {
    IDLE,
    RUNNING,
    APPLIED,
    UNAVAILABLE,
}

/**
 * Installs the bundled ART baseline profile via [ProfileInstaller] (essential
 * for sideloaded APKs that bypass Play Store cloud profiles) and optionally
 * pre-compiles the AGSL mesh shader program off the UI thread.
 */
object BaselineProfileOptimizer {
    private const val TAG = "BaselineProfileOpt"

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "upchord-profile-opt").apply { isDaemon = true }
    }

    private val _status = MutableStateFlow(BaselineProfileStatus.IDLE)
    val status: StateFlow<BaselineProfileStatus> = _status.asStateFlow()

    fun applyAsync(context: Context, warmShaders: Boolean = false) {
        val appContext = context.applicationContext
        _status.value = BaselineProfileStatus.RUNNING
        executor.execute {
            if (warmShaders) {
                runCatching { warmAgslMeshShader() }
            }
            runCatching {
                ProfileInstaller.writeProfile(
                    appContext,
                    executor,
                    object : ProfileInstaller.DiagnosticsCallback {
                        override fun onDiagnosticReceived(code: Int, data: Any?) = Unit

                        override fun onResultReceived(code: Int, data: Any?) {
                            _status.value = when (code) {
                                ProfileInstaller.RESULT_INSTALL_SUCCESS,
                                ProfileInstaller.RESULT_ALREADY_INSTALLED,
                                -> BaselineProfileStatus.APPLIED
                                else -> BaselineProfileStatus.UNAVAILABLE
                            }
                            Log.d(TAG, "ProfileInstaller result=$code")
                        }
                    },
                )
            }.onFailure { err ->
                Log.w(TAG, "ProfileInstaller failed", err)
                _status.value = BaselineProfileStatus.UNAVAILABLE
            }
        }
    }
}
