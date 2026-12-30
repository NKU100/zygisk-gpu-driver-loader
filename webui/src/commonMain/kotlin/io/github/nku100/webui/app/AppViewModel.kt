package io.github.nku100.webui.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.nku100.webui.data.configuredPackages
import io.github.nku100.webui.data.recoverDriverDownloads
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppViewModel : ViewModel() {
    val container: AppContainer = AppContainer.create(viewModelScope)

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
