package com.beichen.guider.camera.astro

enum class AstroRole { GUIDE, MAIN }

/** Main thread only. A single USB attachment may arrive through a scan, broadcast and launch intent. */
internal class AstroRoles<T>(private val id: (T) -> Int) {
    private val seen = mutableSetOf<Int>()
    private val pending = linkedMapOf<Int, T>()
    var active: T? = null
        private set
    val next get() = if (active == null) pending.values.firstOrNull() else null
    val busy get() = active != null || pending.isNotEmpty()

    fun offer(device: T, manual: Boolean = false) {
        val key = id(device)
        if (!seen.add(key) && !manual) return
        if (active?.let(id) != key && key !in pending) pending[key] = device
    }

    fun begin(device: T): Boolean {
        if (next !== device) return false
        pending.remove(id(device))
        active = device
        return true
    }

    fun finish() { active = null }

    fun reenumerated(ready: T) {
        active?.let { seen.remove(id(it)) }
        seen.add(id(ready))
        pending.remove(id(ready))
        active = ready
    }

    fun detach(key: Int): Boolean {
        pending.remove(key)
        return seen.remove(key)
    }

    fun known(key: Int) = key in seen
}
