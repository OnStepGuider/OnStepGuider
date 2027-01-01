package com.beichen.guider.observing

/** 按当前窗口判断，分屏、折叠和外接屏都不靠具体机型。手选布局优先，导览始终用原页面。 */
internal enum class WorkspaceMode {
    AUTO, OVERVIEW, GUIDE;

    fun showBoard(widthDp: Int, heightDp: Int, touring: Boolean): Boolean =
        !touring && when (this) {
            AUTO -> minOf(widthDp, heightDp) >= 600
            OVERVIEW -> true
            GUIDE -> false
        }
}
