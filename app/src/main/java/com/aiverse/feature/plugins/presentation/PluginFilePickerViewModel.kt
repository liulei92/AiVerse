package com.aiverse.feature.plugins.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.aiverse.feature.plugins.runtime.PluginFilePickerCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** 把 [PluginFilePickerCoordinator] 的待选择请求接到根界面的 Compose 宿主。 */
@HiltViewModel
class PluginFilePickerViewModel @Inject constructor(
    private val coordinator: PluginFilePickerCoordinator
) : ViewModel() {

    val pending: StateFlow<PluginFilePickerCoordinator.Request?> = coordinator.pending

    fun takeForLaunch(id: String): PluginFilePickerCoordinator.Request? = coordinator.takeForLaunch(id)

    fun deliver(uris: List<Uri>) = coordinator.deliver(uris)

    fun fail(code: String, message: String) = coordinator.fail(code, message)
}
