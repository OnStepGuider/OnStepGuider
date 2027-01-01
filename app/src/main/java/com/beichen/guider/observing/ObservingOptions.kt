package com.beichen.guider.observing

import com.beichen.guider.dslr.RawStretch

/** 应用级偏好。设备档案、临时切换导星页和断开相机均不改动它们。 */
internal data class ObservingOptions(
    val liveUpdates: Boolean = true,
    val autoPip: Boolean = false,
    val thermal: ThermalMode = ThermalMode.AUTO,
    val workspace: WorkspaceMode = WorkspaceMode.AUTO,
    val stretch: RawStretch = RawStretch(),
)
