package com.beichen.guider.polar.astap

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal enum class LibraryState(val usable: Boolean) {
    ABSENT(false), DAMAGED(false), READY(true), RECOVERED(true)
}

// 更新星库 ZIP 时用 tools/astap_checksums.py 重新生成两个摘要。
internal val AstapDatabase.integrity: AstapIntegrity
    get() = when (this) {
        AstapDatabase.D05 -> AstapIntegrity(
            "14bdad5e64baab7655d312de58ae898a341c69f96dc2f8acf2db993e31886ab9",
            "5c5c3d3aa369015d746d3b963bec1b470f81717de092b584ae948e0835b7d148")
        AstapDatabase.D20 -> AstapIntegrity(
            "068644b82299e296a4cb00282ac6ec4ade0d6fc4c259634ec579b8a00be910c7",
            "edddcb68a5c8bae67a95452fc7f1e8d8b5159c826396767a5df819581ede2360")
        AstapDatabase.D50 -> AstapIntegrity(
            "e6a58e9d5158fca8910ebef0a7c1f7472fb782e39d243c22b20a9266370ada57",
            "72ba4b34766d518a7444b0e457f1cfd94e1456029eb15034e3dabe6265fdb3bd")
        AstapDatabase.G05 -> AstapIntegrity(
            "36c35b9b95a5641d6f62cff6165c95bfcdf2ce119bac6acffd70efc845382b88",
            "7d61f851a6d22d0e51279dd4304e3b5d9e1058d6acd66deedbaeefb8026bfabe")
        AstapDatabase.W08 -> AstapIntegrity(
            "93e0c3c80372802b6cd503d740c7407418d9fa54d7afc0145b9707f4cd8bcef7",
            "97d2b26a0cc49e8e5710ca4f11abde76977077646340ddc1c1f9e3f5f3acd391")
    }

/** 摘要取自通过原版 ZIP 校验的分区，按小写文件名排序，忽略标记和说明文件。 */
internal class AstapIntegrity(private val layout: String, private val contents: String) {
    // 调用方在 IO 线程持有安装锁。完整校验可取消，成功前绝不补写标记。
    suspend fun check(
        db: AstapDatabase, directory: File, full: Boolean, progress: (String) -> Unit,
    ): LibraryState {
        if (!directory.exists()) return LibraryState.ABSENT
        val marker = File(directory, db.sha256)
        val files = directory.listFiles() ?: throw IOException("无法读取 ${db.name} 星库目录")
        val tiles = files.filter { db.tile.matches(it.name) }.sortedBy { it.name }
        fun damaged(): LibraryState {
            // 只撤销失效的安装标记。保留原分区，直到新 ZIP 已通过校验并解压成功。
            if (marker.isFile && !marker.delete()) throw IOException("无法更新 ${db.name} 星库状态")
            return LibraryState.DAMAGED
        }
        if (tiles.size != db.count) return damaged()
        val index = MessageDigest.getInstance("SHA-256")
        for (tile in tiles) {
            currentCoroutineContext().ensureActive()
            if (!tile.isFile || tile.length() <= 0) return damaged()
            index.update("${tile.name}${tile.length()}\n".toByteArray(Charsets.US_ASCII))
        }
        if (index.hex() != layout) return damaged()
        if (!full && marker.isFile) return LibraryState.READY

        val buffer = ByteArray(128 * 1024)
        val fileDigest = MessageDigest.getInstance("SHA-256")
        val all = MessageDigest.getInstance("SHA-256")
        var last = -1
        for ((i, tile) in tiles.withIndex()) {
            val percent = 100 * i / tiles.size
            if (last != percent) {
                progress("正在校验本地 ${db.name} 星库 $percent%")
                last = percent
            }
            tile.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    fileDigest.update(buffer, 0, n)
                }
            }
            all.update(tile.name.toByteArray(Charsets.US_ASCII))
            all.update(fileDigest.digest())
        }
        currentCoroutineContext().ensureActive()
        if (all.hex() != contents) return damaged()
        if (marker.isFile) return LibraryState.READY
        if (!marker.createNewFile()) throw IOException("无法恢复 ${db.name} 星库标记")
        return LibraryState.RECOVERED
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
}
