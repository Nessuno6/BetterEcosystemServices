package com.deangelis.notificationsync

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes paired Better Ecosystem Services devices' shared storage as a standard Android SAF
 * [DocumentsProvider], enabling Wayfinder (and Android system file pickers) to browse, preview,
 * copy, move, rename, and delete files across paired devices over BES's AES-256-GCM LAN tunnel.
 *
 * Document ID format:
 *  - `<peerId>`                         → device root (lists storage volumes)
 *  - `<peerId>/<volumeId>`              → storage volume root (e.g. `abcd/primary`)
 *  - `<peerId>/<volumeId>/<rel/path>`   → remote directory or file
 */
class BesStorageDocumentsProvider : DocumentsProvider() {
    companion object {
        private const val TAG = "BesDocsProvider"
        const val AUTHORITY = "com.deangelis.betterecosystemservices.documents"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )
    }

    private val closeThread = HandlerThread("bes-docs-close").apply { start() }
    private val closeHandler by lazy { Handler(closeThread.looper) }

    override fun onCreate(): Boolean {
        context?.let {
            PluginManager.refresh(it)
            SyncEngine.start(it)
        }
        return true
    }

    private fun pluginReady(): Boolean {
        val ctx = context ?: return false
        PluginManager.refresh(ctx)
        return PluginManager.isInstalled(Service.Files)
    }

    private fun parseDocId(docId: String): Pair<String, String> {
        val clean = docId.trim('/')
        val slash = clean.indexOf('/')
        return if (slash < 0) clean to "" else clean.substring(0, slash) to clean.substring(slash + 1)
    }

    private fun clientFor(peerId: String): FileClient {
        val peerName = SyncEngine.peers.value[peerId]?.name ?: peerId
        return FileShare.openBlocking(peerId, peerName)
            ?: throw FileNotFoundException("Device $peerName is not reachable for storage sharing")
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(cols)
        if (!pluginReady()) return cursor
        val peers = SyncEngine.peers.value.values.filter { it.active && FileShare.canReach(it.id) }
        for (p in peers) {
            cursor.newRow().apply {
                add(Root.COLUMN_ROOT_ID, p.id)
                add(Root.COLUMN_DOCUMENT_ID, p.id)
                add(Root.COLUMN_TITLE, p.name)
                add(Root.COLUMN_SUMMARY, "Better Ecosystem Services")
                add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
                add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                add(Root.COLUMN_MIME_TYPES, "*/*")
            }
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(cols)
        if (!pluginReady()) return cursor
        val (peerId, remotePath) = parseDocId(documentId)
        val peerName = SyncEngine.peers.value[peerId]?.name ?: peerId
        if (remotePath.isEmpty()) {
            addRow(cursor, documentId, peerName, Document.MIME_TYPE_DIR, 0L, 0L, isDir = true, canModify = false)
            return cursor
        }
        val slash = remotePath.lastIndexOf('/')
        if (slash < 0) {
            addRow(cursor, documentId, if (remotePath == "primary") "Internal storage" else remotePath, Document.MIME_TYPE_DIR, 0L, 0L, isDir = true, canModify = false)
            return cursor
        }
        val parentPath = remotePath.substring(0, slash)
        val name = remotePath.substring(slash + 1)
        val entry = runCatching { clientFor(peerId).list(parentPath).firstOrNull { it.name == name } }.getOrNull()
        if (entry != null) {
            addRow(
                cursor,
                documentId,
                entry.name,
                if (entry.dir) Document.MIME_TYPE_DIR else guessMime(entry.name),
                entry.size,
                entry.mtime,
                isDir = entry.dir,
                canModify = true,
            )
        } else {
            addRow(cursor, documentId, name, Document.MIME_TYPE_DIR, 0L, 0L, isDir = true, canModify = true)
        }
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(cols)
        if (!pluginReady()) return cursor
        val (peerId, remotePath) = parseDocId(parentDocumentId)
        val client = runCatching { clientFor(peerId) }.getOrNull() ?: return cursor
        if (remotePath.isEmpty()) {
            val roots = runCatching { client.roots() }.getOrElse {
                Log.w(TAG, "roots failed for $peerId", it)
                emptyList()
            }
            for (r in roots) {
                addRow(cursor, "$peerId/${r.id}", r.name, Document.MIME_TYPE_DIR, 0L, 0L, isDir = true, canModify = false)
            }
        } else {
            val entries = runCatching { client.list(remotePath) }.getOrElse {
                Log.w(TAG, "list failed for $remotePath", it)
                emptyList()
            }
            for (e in entries) {
                val childId = "$peerId/$remotePath/${e.name}"
                addRow(
                    cursor,
                    childId,
                    e.name,
                    if (e.dir) Document.MIME_TYPE_DIR else guessMime(e.name),
                    e.size,
                    e.mtime,
                    isDir = e.dir,
                    canModify = true,
                )
            }
        }
        return cursor
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (!pluginReady()) throw FileNotFoundException("Storage plugin not installed")
        val ctx = context ?: throw FileNotFoundException("No context")
        val (peerId, remotePath) = parseDocId(documentId)
        if (remotePath.isEmpty()) throw FileNotFoundException("Cannot open device root")
        val client = clientFor(peerId)
        val cacheDir = File(ctx.cacheDir, "saf").apply { mkdirs() }
        val tmp = File(cacheDir, "${documentId.hashCode()}_${System.nanoTime()}.tmp")
        val isWrite = mode.contains('w')
        return if (!isWrite) {
            try {
                tmp.outputStream().use { out -> client.download(remotePath, out) { _, _ -> } }
                ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY, closeHandler) {
                    tmp.delete()
                }
            } catch (e: Exception) {
                tmp.delete()
                throw FileNotFoundException(e.message ?: "Download failed")
            }
        } else {
            tmp.createNewFile()
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_WRITE, closeHandler) { err ->
                try {
                    if (err == null && tmp.exists()) {
                        tmp.inputStream().use { input ->
                            client.upload(remotePath, tmp.length(), input) { _, _ -> }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Upload on close failed for $remotePath", e)
                } finally {
                    tmp.delete()
                }
            }
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (!pluginReady()) throw FileNotFoundException("Storage plugin not installed")
        val (peerId, parentPath) = parseDocId(parentDocumentId)
        if (parentPath.isEmpty()) throw FileNotFoundException("Select a volume first")
        val client = clientFor(peerId)
        val targetPath = "$parentPath/$displayName"
        if (mimeType == Document.MIME_TYPE_DIR) {
            client.mkdir(targetPath)
        } else {
            client.upload(targetPath, 0L, ByteArrayInputStream(ByteArray(0))) { _, _ -> }
        }
        return "$peerId/$targetPath"
    }

    override fun deleteDocument(documentId: String) {
        if (!pluginReady()) throw FileNotFoundException("Storage plugin not installed")
        val (peerId, remotePath) = parseDocId(documentId)
        if (remotePath.isEmpty()) throw FileNotFoundException("Cannot delete root")
        clientFor(peerId).delete(remotePath)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (!pluginReady()) throw FileNotFoundException("Storage plugin not installed")
        val (peerId, remotePath) = parseDocId(documentId)
        val parent = remotePath.substringBeforeLast('/', "")
        if (parent.isEmpty()) throw FileNotFoundException("Cannot rename volume")
        clientFor(peerId).rename(remotePath, displayName)
        return "$peerId/$parent/$displayName"
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val p = parentDocumentId.trimEnd('/')
        val d = documentId.trimEnd('/')
        return d == p || d.startsWith("$p/")
    }

    private fun addRow(
        cursor: MatrixCursor,
        docId: String,
        name: String,
        mime: String,
        size: Long,
        mtime: Long,
        isDir: Boolean,
        canModify: Boolean,
    ) {
        var flags = 0
        if (isDir) {
            if (canModify) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
            else flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else {
            flags = flags or Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docId)
            add(Document.COLUMN_DISPLAY_NAME, name)
            add(Document.COLUMN_MIME_TYPE, mime)
            add(Document.COLUMN_SIZE, size)
            add(Document.COLUMN_LAST_MODIFIED, mtime)
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    private fun guessMime(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
}
