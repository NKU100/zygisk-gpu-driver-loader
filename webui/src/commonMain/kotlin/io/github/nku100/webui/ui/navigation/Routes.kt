package io.github.nku100.webui.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Type-safe navigation keys for Navigation 3.
 * KMP-compatible — no Parcelable dependency.
 */
sealed interface Route : NavKey {
    @Serializable
    data object Main : Route

    @Serializable
    data object Logs : Route

    @Serializable
    data object About : Route

    @Serializable
    data class Document(val path: String) : Route

    @Serializable
    data object DriverRepositories : Route

    @Serializable
    data class DriverReleases(val repository: String) : Route

    @Serializable
    data class DriverReleaseNotes(val repository: String, val releaseId: Long) : Route

    @Serializable
    data class DriverApps(val driverId: String) : Route

    @Serializable
    data object ThemeSettings : Route

    @Serializable
    data class AppProfile(val packageName: String) : Route
}
