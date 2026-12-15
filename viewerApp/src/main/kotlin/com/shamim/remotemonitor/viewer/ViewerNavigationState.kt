package com.shamim.remotemonitor.viewer

internal enum class ViewerDestination {
    DASHBOARD_HUB,
    LIVE_MONITOR,
    ACTIVITY_FORENSICS,
    UNIFIED_SETTINGS,

    // Retained so saved navigation stacks from previous app versions still restore.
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

    ;

    val canonical: ViewerDestination
        get() = when (this) {
            DASHBOARD_HUB, HOST_DASHBOARD, DEVICES -> DASHBOARD_HUB
            LIVE_MONITOR, LIVE_CAPTIONS, ZONES -> LIVE_MONITOR
            LANDSCAPE_SPLIT_VIEW -> LANDSCAPE_SPLIT_VIEW
            ACTIVITY_FORENSICS, TELEMETRY, HOST_DETAILS, MOTION_ALERTS, FORENSIC_RECORDINGS -> ACTIVITY_FORENSICS
            UNIFIED_SETTINGS, SETTINGS, TRANSCRIPTION_SETTINGS -> UNIFIED_SETTINGS
            ADVANCED_TOOLS -> ADVANCED_TOOLS
        }
}

/** Immutable navigation history; never owns the viewer connection or any service. */
internal class ViewerNavigationState private constructor(
    val stack: List<ViewerDestination>,
) {
    constructor() : this(listOf(ViewerDestination.DASHBOARD_HUB))

    val current: ViewerDestination get() = stack.last().canonical

    fun open(destination: ViewerDestination): ViewerNavigationState {
        val target = destination.canonical
        return if (current == target) this else ViewerNavigationState(stack + target)
    }

    fun selectTopLevel(destination: ViewerDestination): ViewerNavigationState {
        val target = destination.canonical
        if ((current == target) || ((stack.size > 1) && (stack[1].canonical == target))) return this
        return if (target == ViewerDestination.DASHBOARD_HUB) ViewerNavigationState()
        else ViewerNavigationState(listOf(ViewerDestination.DASHBOARD_HUB, target))
    }

    fun back(): ViewerNavigationState =
        if (stack.size <= 1) this else ViewerNavigationState(stack.dropLast(1))

    companion object {
        fun restore(names: List<String>): ViewerNavigationState {
            val restored = names.mapNotNull { name ->
                ViewerDestination.entries.firstOrNull { it.name == name }?.canonical
            }
            return ViewerNavigationState(
                if (restored.firstOrNull() == ViewerDestination.DASHBOARD_HUB) restored
                else listOf(ViewerDestination.DASHBOARD_HUB) + restored,
            )
        }
    }
}
