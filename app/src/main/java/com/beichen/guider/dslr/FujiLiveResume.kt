package com.beichen.guider.dslr

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** 一次单拍或一整组连拍共用一份取景恢复记录。只认原来的 USB 会话。 */
internal class FujiLiveResume<S : Any>(private val owner: S?) {
    val showPhoto get() = owner == null
    private var confirmed = false

    suspend fun shot(capture: suspend () -> DslrShot): DslrShot {
        // 在张间停止可以恢复，但不能把上一张成功当作当前快门已关闭、照片已保存。
        confirmed = false
        val result = capture()
        confirmed = result == DslrShot.SUCCESS && currentCoroutineContext().isActive
        return result
    }

    fun take(current: S?, framePending: Boolean): S? {
        val resume = confirmed && current === owner && !framePending
        confirmed = false
        return if (resume) owner else null
    }
}
