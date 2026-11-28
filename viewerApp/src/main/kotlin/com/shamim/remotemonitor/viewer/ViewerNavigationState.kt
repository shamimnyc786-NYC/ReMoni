package com.shamim.remotemonitor.viewer

internal enum class ViewerDestination {
    HOST_DASHBOARD,
    TELEMETRY,
    ZONES,
    DEVICES,
    SETTINGS,
    HOST_DETAILS,
    MOTION_ALERTS,
    LIVE_CAPTIONS,
    LANDSCAPE_SPLIT_VIEW,
    TRANSCRIPTION_SETTINGS,
    FORENSIC_RECORDINGS,
    ADVANCED_TOOLS,
}

/** Immutable navigation history; never owns the viewer connection or any service. */
internal class ViewerNavigationState private constructor(
    val stack: List<ViewerDestination>,
) {
    constructor() : this(listOf(ViewerDestination.HOST_DASHBOARD))

    val current: ViewerDestination get() = stack.last()

    fun open(destination: ViewerDestination): ViewerNavigationState =
        if (current == destination) this else ViewerNavigationState(stack + destination)

    fun selectTopLevel(destination: ViewerDestination): ViewerNavigationState {
        if (current == destination || (stack.size > 1 && stack[1] == destination)) return this
        return if (destination == ViewerDestination.HOST_DASHBOARD) ViewerNavigationState()
        else ViewerNavigationState(listOf(ViewerDestination.HOST_DASHBOARD, destination))
    }

    fun back(): ViewerNavigationState =
        if (stack.size <= 1) this else ViewerNavigationState(stack.dropLast(1))

    companion object {
        fun restore(names: List<String>): ViewerNavigationState {
            val restored = names.mapNotNull { name ->
                ViewerDestination.entries.firstOrNull { it.name == name }
            }
            return ViewerNavigationState(
                if (restored.firstOrNull() == ViewerDestination.HOST_DASHBOARD) restored
                else listOf(ViewerDestination.HOST_DASHBOARD) + restored,
            )
        }
    }
}
