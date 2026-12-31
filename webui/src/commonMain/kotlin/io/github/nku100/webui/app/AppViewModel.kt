package io.github.nku100.webui.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.nku100.webui.data.configuredPackages
import io.github.nku100.webui.data.recoverDriverDownloads
import io.github.nku100.webui.platform.readSystemGpuInfo
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppViewModel : ViewModel() {
    val container: AppContainer = AppContainer.create(viewModelScope)

    internal val systemGpuInfo = viewModelScope.async(start = CoroutineStart.LAZY) {
        container.moduleController.state.first { it.rootEnvironment?.available == true }
        readSystemGpuInfo()
    }

    init {
        viewModelScope.launch {
            container.moduleController.state
                .map { it.config }
                .distinctUntilChanged()
                .collect { config ->
                    container.appsController.updateProfilePackages(
                        config.targetPackages,
                        config.configuredPackages(),
                    )
                    container.driversController.updateFromConfig(config)
                }
        }
        container.moduleController.load()
        container.appsController.load()
        container.driversController.load()
        viewModelScope.launch { recoverDriverDownloads() }
    }
}
