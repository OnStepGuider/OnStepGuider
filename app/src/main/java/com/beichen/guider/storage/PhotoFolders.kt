package com.beichen.guider.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** 保留真实打开方式。文档 URI 的显示名不可当作文件系统路径。 */
internal class PhonePhoto private constructor(
    val path: String,
    val name: String,
    val size: Long,
    private val local: File?,
    private val resolver: ContentResolver?,
    private val document: Uri?,
) {
    val uri: Uri get() = document ?: Uri.fromFile(checkNotNull(local))
    fun open(): InputStream = local?.inputStream() ?: checkNotNull(resolver?.openInputStream(uri)) { "无法读取照片" }

    companion object {
        fun local(file: File) = PhonePhoto(file.absolutePath, file.name, file.length(), file, null, null)
        fun document(resolver: ContentResolver, uri: Uri, folder: String, name: String, size: Long) =
            PhonePhoto("$folder/$name", name, size, null, resolver, uri)
    }
}

/** 拍摄开始前取得的目标快照。后续写入不再读取用户当前选择。以下方法均在 IO 线程运行。 */
internal class PhotoFolder(private val resolver: ContentResolver, val tree: Uri, val label: String) {
    val root: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    fun checkWritable(): String = try {
        val cols = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        resolver.query(root, cols, null, null, null)?.use { row ->
            check(row.moveToFirst() && row.getString(1) == Document.MIME_TYPE_DIR &&
                row.getInt(2) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
            row.getString(0)?.takeIf { it.isNotBlank() } ?: "照片目录"
        } ?: error("目录不可用")
    } catch (e: Exception) {
        throw IllegalStateException("保存目录不可写，请在「保存目录」重新选择文件夹或接回存储设备", e)
    }

    fun save(name: String, mime: String, write: (OutputStream) -> Unit): PhonePhoto {
        require(name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != "..")
        val uri = try {
            checkNotNull(DocumentsContract.createDocument(resolver, root, mime, name))
        } catch (e: Exception) {
            throw IllegalStateException("无法在 $label 创建文件，请检查目录授权和存储空间", e)
        }
        var complete = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val output = checkNotNull(resolver.openOutputStream(uri, "w"))
            DigestOutputStream(output, digest).buffered(65536).use(write)
            val expected = digest.digest()
            val count = checkNotNull(resolver.openInputStream(uri)).use { verifyPhoto(it, expected) }
            complete = true
            // 提供方在发生同名冲突时可自动重命名，显示实际名称。
            val actual = runCatching {
                resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: name
            return PhonePhoto.document(resolver, uri, label, actual, count)
        } catch (e: Exception) {
            throw IllegalStateException("写入或校验 $label 失败，请核对存储设备和剩余空间", e)
        } finally {
            if (!complete) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        }
    }

    fun images(): List<PhonePhoto> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE)
        return checkNotNull(resolver.query(children, cols, null, null, null)).use { row ->
            val images = mutableListOf<Pair<Long, PhonePhoto>>()
            while (row.moveToNext()) {
                val name = row.getString(1) ?: continue
                if (row.getString(4) == Document.MIME_TYPE_DIR || !canPreviewPhoto(name)) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, row.getString(0))
                images += row.getLong(3) to PhonePhoto.document(resolver, uri, label, name, row.getLong(2))
            }
            images.sortedByDescending { it.first }.map { it.second }
        }
    }
}

internal fun canPreviewPhoto(name: String) =
    name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

internal fun verifyPhoto(input: InputStream, expected: ByteArray): Long {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var size = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        check(count > 0)
        digest.update(buffer, 0, count)
        size += count
    }
    check(size > 0 && digest.digest().contentEquals(expected)) { "照片校验失败" }
    return size
}

// 旧版三个槽位即使未设置也可见。额外槽位以目录记录为准，删除中间的槽位不重排其他编号。
private val initialSlots = 1..3

internal fun photoSlotIds(keys: Set<String>): List<Int> {
    val ids = initialSlots.toMutableSet()
    for (key in keys) {
        if (!key.startsWith("tree_")) continue
        val id = key.substringAfter('_').toIntOrNull() ?: continue
        if (id > 0 && key == "tree_$id") ids.add(id)
    }
    return ids.sorted()
}

internal fun nextPhotoSlot(ids: List<Int>): Int {
    var next = initialSlots.last + 1
    for (id in ids) {
        if (id > next) break
        if (id == next) next++
    }
    return next
}

/** 默认位置继续由各驱动管理。自选位置只保存 SAF 授权和显示名称，不迁移或删除既有照片。 */
internal object PhotoFolders {
    private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    const val ACTIVE = "active"
    fun prefs(context: Context) = context.getSharedPreferences("main_photo_folders", Context.MODE_PRIVATE)
    fun slots(context: Context) = photoSlotIds(prefs(context).all.keys)
    fun active(context: Context) = prefs(context).getInt(ACTIVE, 0)
    fun get(context: Context, slot: Int): PhotoFolder? {
        if (slot <= 0) return null
        val prefs = prefs(context)
        val tree = prefs.getString("tree_$slot", null) ?: return null
        val label = prefs.getString("label_$slot", null) ?: "槽位 $slot"
        return PhotoFolder(context.contentResolver, tree.toUri(), label)
    }
    fun current(context: Context): PhotoFolder? {
        val slot = active(context)
        if (slot == 0) return null
        return checkNotNull(get(context, slot)) { "保存目录已失效，请重新选择文件夹" }
    }

    // 只从 IO 线程更改槽位，等设置落盘后再返回界面或释放旧目录的授权。
    @Synchronized
    fun select(context: Context, slot: Int) {
        if (slot != 0) checkNotNull(get(context, slot)) { "请先选择文件夹" }.checkWritable()
        prefs(context).edit(commit = true) { putInt(ACTIVE, slot) }
    }

    /** 新增时收到系统选择结果后才分配编号。取消、重复或授权失败均不占用槽位。 */
    @Synchronized
    fun bind(context: Context, slot: Int?, tree: Uri) {
        val ids = slots(context)
        val target = slot ?: nextPhotoSlot(ids)
        require((slot == null || slot in ids) && tree.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(tree))
        val resolver = context.contentResolver
        val previous = get(context, target)?.tree
        val name = PhotoFolder(resolver, tree, "").checkWritable()
        val label = folderLabel(tree.authority, DocumentsContract.getTreeDocumentId(tree), name)
        val existing = ids.firstOrNull { it != target && get(context, it)?.tree == tree }
        check(existing == null) { "这个目录已在槽位 $existing，请直接选择该槽位" }
        try {
            resolver.takePersistableUriPermission(tree, FLAGS)
        } catch (e: SecurityException) {
            throw IllegalStateException("无法保留读写权限，请选择支持长期授权的文件夹", e)
        }
        prefs(context).edit(commit = true) {
            putString("tree_$target", tree.toString())
            putString("label_$target", label)
            putInt(ACTIVE, target)
        }
        if (previous != null && previous != tree) release(context, previous)
    }

    @Synchronized
    fun forget(context: Context, slot: Int) {
        val previous = get(context, slot) ?: return
        prefs(context).edit(commit = true) {
            remove("tree_$slot")
            remove("label_$slot")
            if (active(context) == slot) putInt(ACTIVE, 0)
        }
        release(context, previous.tree)
    }

    private fun release(context: Context, tree: Uri) {
        if (slots(context).none { get(context, it)?.tree == tree }) {
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, FLAGS) }
        }
    }
}

internal fun folderLabel(authority: String?, id: String, name: String): String {
    if (authority != "com.android.externalstorage.documents" || ':' !in id) return name
    val volume = id.substringBefore(':').let { if (it == "primary") "内部存储" else it }
    return listOf(volume, id.substringAfter(':')).filter { it.isNotBlank() }.joinToString("/")
}
