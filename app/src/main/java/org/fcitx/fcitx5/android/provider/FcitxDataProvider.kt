/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.provider

import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import org.fcitx.fcitx5.android.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal class DataProviderSandbox(rawBaseDir: File) {

    val baseDir: File = rawBaseDir.canonicalFile
    private val parentDir: File = baseDir.parentFile
        ?: throw IllegalArgumentException("Provider baseDir must have a parent directory")
    val docIdPrefix: String = "${parentDir.path}${File.separator}"
    val rootDocId: String = docIdOf(baseDir)

    fun isInsideSandbox(canonicalFile: File): Boolean {
        val basePath = baseDir.path
        val targetPath = canonicalFile.path
        return targetPath == basePath ||
            (targetPath.length > basePath.length &&
                targetPath.startsWith(basePath) &&
                targetPath[basePath.length] == File.separatorChar)
    }

    fun isRestrictedDisplayName(name: String): Boolean {
        val lower = name.lowercase()
        return lower in RESTRICTED_DIR_NAMES ||
            lower.endsWith(RESTRICTED_BACKUP_EXT) ||
            lower == "clbdb" ||
            lower.startsWith("clbdb-") ||
            lower == "secure_clbdb" ||
            lower.startsWith("secure_clbdb-") ||
            lower == "ai_memory.enc" ||
            lower.startsWith("ai_memory.") ||
            lower.endsWith(".fcai")
    }

    fun isRestrictedPath(canonicalFile: File): Boolean {
        if (!isInsideSandbox(canonicalFile)) return true
        if (canonicalFile == baseDir) return false
        val relPath = canonicalFile.relativeTo(baseDir).path
        if (relPath.isEmpty()) return false
        return relPath
            .split('/', '\\')
            .any { segment -> segment.isNotEmpty() && isRestrictedDisplayName(segment) }
    }

    fun isVisibleEntry(file: File): Boolean {
        val canonical = try {
            file.canonicalFile
        } catch (_: IOException) {
            return false
        }
        return isInsideSandbox(canonical) && !isRestrictedPath(canonical)
    }

    fun sanitizeDisplayName(displayName: String): String {
        if (displayName.isBlank() ||
            '\u0000' in displayName ||
            displayName == "." ||
            displayName == ".." ||
            '/' in displayName ||
            '\\' in displayName
        ) {
            throw SecurityException("Invalid document display name")
        }
        if (isRestrictedDisplayName(displayName)) {
            throw SecurityException("Access to restricted document name is denied")
        }
        return displayName
    }

    @Throws(FileNotFoundException::class)
    fun resolveDocId(docId: String): File {
        if (docId.isBlank() || '\u0000' in docId) {
            throw SecurityException("Invalid documentId")
        }
        val canonical = try {
            File(docIdPrefix, docId).canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Failed to resolve canonical document path", e)
        }
        if (!isInsideSandbox(canonical)) {
            throw SecurityException("Document path escapes provider root")
        }
        if (isRestrictedPath(canonical)) {
            throw FileNotFoundException("Document not found")
        }
        return canonical
    }

    fun docIdOf(file: File): String {
        val canonical = try {
            file.canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Failed to canonicalize file path", e)
        }
        if (!isInsideSandbox(canonical)) {
            throw SecurityException("File path escapes provider root")
        }
        return canonical.path.removePrefix(docIdPrefix)
    }

    fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = runCatching { resolveDocId(parentDocumentId) }.getOrNull() ?: return false
        val child = runCatching { resolveDocId(documentId) }.getOrNull() ?: return false
        val parentPath = parent.path
        val childPath = child.path
        return childPath == parentPath ||
            (childPath.length > parentPath.length &&
                childPath.startsWith(parentPath) &&
                childPath[parentPath.length] == File.separatorChar)
    }

    @Throws(FileNotFoundException::class)
    fun createTargetFile(parentDocumentId: String, displayName: String): File {
        val safeName = sanitizeDisplayName(displayName)
        val parent = resolveDocId(parentDocumentId)
        if (!parent.isDirectory) {
            throw FileNotFoundException("Parent document is not a directory")
        }
        var candidate = resolveVerifiedChild(parent, safeName)
        var noConflictId = 2
        while (candidate.exists()) {
            val numberedName = buildConflictDisplayName(safeName, noConflictId)
            candidate = resolveVerifiedChild(parent, numberedName)
            noConflictId += 1
        }
        return candidate
    }

    fun resolveRenameTarget(oldFile: File, displayName: String): File {
        if (oldFile == baseDir) {
            throw SecurityException("Cannot rename provider root")
        }
        val safeName = sanitizeDisplayName(displayName)
        val parent = oldFile.parentFile
            ?: throw SecurityException("Target document has no parent directory")
        return resolveVerifiedChild(parent, safeName)
    }

    fun copyVisibleTree(sourceDir: File, targetDir: File): Boolean {
        if (!isVisibleEntry(sourceDir)) return false
        if (!targetDir.exists() && !targetDir.mkdirs()) return false
        sourceDir.listFiles()?.forEach { child ->
            if (!isVisibleEntry(child)) return@forEach
            val canonicalChild = child.canonicalFile
            val destChild = resolveVerifiedChild(targetDir, canonicalChild.name)
            if (canonicalChild.isDirectory) {
                if (!copyVisibleTree(canonicalChild, destChild)) return false
            } else if (canonicalChild.isFile) {
                canonicalChild.copyTo(destChild, overwrite = false)
            }
        }
        return true
    }

    private fun resolveVerifiedChild(parent: File, childName: String): File {
        sanitizeDisplayName(childName)
        val canonical = try {
            parent.resolve(childName).canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Failed to canonicalize target path", e)
        }
        if (!isInsideSandbox(canonical) || canonical == baseDir || isRestrictedPath(canonical)) {
            throw SecurityException("Target path escapes sandbox or targets restricted location")
        }
        if (canonical.parentFile != parent) {
            throw SecurityException("Target path must remain direct child of parent directory")
        }
        return canonical
    }

    private fun buildConflictDisplayName(baseName: String, index: Int): String =
        "$baseName ($index)"

    companion object {
        private val RESTRICTED_DIR_NAMES = setOf(
            "secure-exports",
            "secure_clipboard_exports"
        )
        private const val RESTRICTED_BACKUP_EXT = ".fcsc"
    }
}

class FcitxDataProvider : DocumentsProvider() {

    companion object {
        private const val MIME_TYPE_WILDCARD = "*/*"
        private const val MIME_TYPE_TEXT = "text/plain"
        private const val MIME_TYPE_BIN = "application/octet-stream"

        private val TEXT_EXTENSIONS = arrayOf(
            "conf",
            "mb",
            "lua",
            "yml",
            "yaml"
        )

        // path relative to baseDir that should be recognize as text files
        private val TEXT_FILES = arrayOf(
            "config/config",
            "config/profile",
            "data/punctuation/punc.mb.zh_CN",
            "data/punctuation/punc.mb.zh_HK",
            "data/punctuation/punc.mb.zh_TW"
        )

        // The default columns to return information about a root if no specific
        // columns are requested in a query.
        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_MIME_TYPES,
        )

        // The default columns to return information about a document if no specific
        // columns are requested in a query.
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )

        private const val SEARCH_RESULTS_LIMIT = 50
    }

    private lateinit var sandbox: DataProviderSandbox
    private lateinit var textFilePaths: Set<String>

    private val File.docId: String
        get() = sandbox.docIdOf(this)

    private fun fileFromDocId(docId: String): File = sandbox.resolveDocId(docId)

    override fun onCreate(): Boolean {
        val rawBaseDir = context!!.getExternalFilesDir(null) ?: return false
        sandbox = DataProviderSandbox(rawBaseDir)
        textFilePaths = TEXT_FILES
            .map { sandbox.baseDir.resolve(it).canonicalPath }
            .toSet()
        return true
    }

    override fun queryRoots(projection: Array<String>?) =
        MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION).apply {
            newRow().apply {
                add(Root.COLUMN_ROOT_ID, sandbox.rootDocId)
                add(
                    Root.COLUMN_FLAGS,
                    Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_SEARCH or Root.FLAG_SUPPORTS_IS_CHILD
                )
                add(Root.COLUMN_ICON, R.mipmap.app_icon)
                add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name))
                add(Root.COLUMN_DOCUMENT_ID, sandbox.rootDocId)
                add(Root.COLUMN_MIME_TYPES, MIME_TYPE_WILDCARD)
            }
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
            newRowFromFile(fileFromDocId(documentId))
        }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?
    ) = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
        fileFromDocId(parentDocumentId).listFiles()?.forEach { child ->
            if (sandbox.isVisibleEntry(child)) {
                newRowFromFile(child.canonicalFile)
            }
        }
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        return ParcelFileDescriptor.open(
            fileFromDocId(documentId),
            ParcelFileDescriptor.parseMode(mode)
        )
    }

    @Throws(FileNotFoundException::class)
    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point,
        signal: CancellationSignal?
    ): AssetFileDescriptor {
        val file = fileFromDocId(documentId)
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0, file.length())
    }

    @Throws(FileNotFoundException::class)
    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        val newFile = createAbstractFile(parentDocumentId, displayName)
        try {
            val ok = if (mimeType == Document.MIME_TYPE_DIR) {
                newFile.mkdir()
            } else {
                newFile.createNewFile()
            }
            if (!ok) {
                throw FileNotFoundException("createDocument failed")
            }
        } catch (e: IOException) {
            throw FileNotFoundException("createDocument failed")
        }
        return newFile.docId
    }

    @Throws(FileNotFoundException::class)
    override fun deleteDocument(documentId: String) {
        val target = fileFromDocId(documentId)
        if (target == sandbox.baseDir) {
            throw SecurityException("Cannot delete provider root")
        }
        val ok = if (target.isDirectory) {
            target.deleteRecursively()
        } else {
            target.delete()
        }
        if (!ok) {
            throw FileNotFoundException("deleteDocument failed")
        }
    }

    override fun getDocumentType(documentId: String): String {
        return fileFromDocId(documentId).mimeType
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return sandbox.isChildDocument(parentDocumentId, documentId)
    }

    @Throws(FileNotFoundException::class)
    override fun copyDocument(sourceDocumentId: String, targetParentDocumentId: String): String {
        val oldFile = fileFromDocId(sourceDocumentId)
        if (oldFile == sandbox.baseDir) {
            throw SecurityException("Cannot copy provider root")
        }
        val newFile = createAbstractFile(targetParentDocumentId, oldFile.name)
        try {
            val ok = if (oldFile.isDirectory) {
                sandbox.copyVisibleTree(oldFile, newFile)
            } else {
                oldFile.copyTo(newFile).exists()
            }
            if (!ok) {
                throw FileNotFoundException("copyDocument failed")
            }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (_: Exception) {
            throw FileNotFoundException("copyDocument failed")
        }
        return newFile.docId
    }

    @Throws(FileNotFoundException::class)
    override fun renameDocument(documentId: String, displayName: String): String {
        val oldFile = fileFromDocId(documentId)
        val newFile = sandbox.resolveRenameTarget(oldFile, displayName)
        if (newFile.exists()) {
            throw FileNotFoundException("renameDocument failed: target exists")
        }
        if (!oldFile.renameTo(newFile)) {
            throw FileNotFoundException("renameDocument failed")
        }
        return newFile.docId
    }

    @Throws(FileNotFoundException::class)
    override fun moveDocument(
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String
    ): String {
        val oldFile = fileFromDocId(sourceDocumentId)
        if (oldFile == sandbox.baseDir) {
            throw SecurityException("Cannot move provider root")
        }
        val expectedParent = fileFromDocId(sourceParentDocumentId)
        if (oldFile.parentFile != expectedParent) {
            throw SecurityException("Source parent mismatch")
        }
        val newFile = createAbstractFile(targetParentDocumentId, oldFile.name)
        if (!oldFile.renameTo(newFile)) {
            throw FileNotFoundException("moveDocument failed")
        }
        return newFile.docId
    }

    @Throws(FileNotFoundException::class)
    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<String>?
    ) = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
        val q = query.lowercase()
        val searchRoot = fileFromDocId(rootId)
        searchRoot.walkTopDown()
            .onEnter { dir -> sandbox.isVisibleEntry(dir) }
            .filter { file ->
                file != searchRoot &&
                    sandbox.isVisibleEntry(file) &&
                    file.name.lowercase().contains(q)
            }
            .take(SEARCH_RESULTS_LIMIT)
            .forEach { newRowFromFile(it.canonicalFile) }
    }

    private val File.mimeType: String
        get() = when {
            isDirectory -> Document.MIME_TYPE_DIR
            TEXT_EXTENSIONS.contains(extension) -> MIME_TYPE_TEXT
            textFilePaths.contains(canonicalPath) -> MIME_TYPE_TEXT
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: MIME_TYPE_BIN
        }

    private fun createAbstractFile(parentDocumentId: String, displayName: String): File =
        sandbox.createTargetFile(parentDocumentId, displayName)

    @Throws(FileNotFoundException::class)
    private fun MatrixCursor.newRowFromFile(file: File) {
        if (!file.exists()) {
            throw FileNotFoundException("Document not found")
        }

        val mimeType = file.mimeType
        var flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) Document.FLAG_SUPPORTS_COPY else 0
        if (file.canWrite()) {
            flags = flags or if (file.isDirectory) {
                Document.FLAG_DIR_SUPPORTS_CREATE
            } else {
                Document.FLAG_SUPPORTS_WRITE
            }
        }
        if (file != sandbox.baseDir && file.parentFile?.canWrite() == true) {
            flags = flags or
                    Document.FLAG_SUPPORTS_DELETE or
                    Document.FLAG_SUPPORTS_RENAME
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                flags = flags or Document.FLAG_SUPPORTS_MOVE
            }
        }
        if (mimeType.startsWith("image/")) {
            flags = flags or Document.FLAG_SUPPORTS_THUMBNAIL
        }

        newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, file.docId)
            add(Document.COLUMN_MIME_TYPE, mimeType)
            add(Document.COLUMN_DISPLAY_NAME, file.name)
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
            add(Document.COLUMN_SIZE, file.length())
        }
    }
}
