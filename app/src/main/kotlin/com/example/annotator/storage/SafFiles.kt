package com.example.annotator.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Low level SAF helpers: find-or-create documents by path segment, atomic text writes. */
object SafFiles {

    private const val DIR_MIME = DocumentsContract.Document.MIME_TYPE_DIR
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    /**
     * Whether [treeUri]'s root document can still be queried: false once the user revokes the
     * grant, or the folder it pointed to is deleted. Used by the Home screen to drop stale
     * "recent folders" entries. A folder that still exists but has no `.annotator/` yet (never
     * opened, or freshly recreated with the same name at the same path -- path based providers
     * like local/SD storage reuse the same document id in that case) counts as reachable.
     *
     * Only meaningful for a provider where "the query failed" reliably means "the folder is
     * gone" -- see [isLocalProvider]. A network backed provider can fail this query while the
     * folder is perfectly fine (offline, provider app not running yet), so callers must gate
     * any automatic removal on that check too, not call this alone.
     */
    fun treeRootExists(context: Context, treeUri: Uri): Boolean {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } ?: false
        } catch (e: SecurityException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * True for local/SD-card storage, the one provider Android backs directly by the
     * filesystem with no network involved -- a failed [treeRootExists] there means the folder
     * really is gone, safe to auto-remove from "recent folders". Everything else (Drive,
     * Dropbox, OneDrive, MTP, ...) can go transiently unreachable for reasons that have nothing
     * to do with whether the folder still exists, so those entries must never be auto-pruned on
     * a failed check -- only the user opening it and hitting "Lost access to this folder"
     * (SPEC section 8) should ever remove one.
     *
     * Pure string parsing, deliberately not [Uri.getAuthority], so it stays testable on a plain
     * JVM without needing a real or stubbed `android.net.Uri`.
     */
    fun isLocalProvider(uriString: String): Boolean = authorityOf(uriString) == EXTERNAL_STORAGE_AUTHORITY

    internal fun authorityOf(uriString: String): String? {
        val afterScheme = uriString.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        return afterScheme.substringBefore("/").ifEmpty { null }
    }

    fun findChild(context: Context, treeUri: Uri, parentDocId: String, name: String): Pair<String, String>? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIdx) == name) {
                    return cursor.getString(idIdx) to cursor.getString(mimeIdx)
                }
            }
        }
        return null
    }

    fun findOrCreateDir(context: Context, treeUri: Uri, parentDocId: String, name: String): String {
        findChild(context, treeUri, parentDocId, name)?.let { (id, mime) ->
            if (mime == DIR_MIME) return id
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        return DocumentsContract.createDocument(context.contentResolver, parentUri, DIR_MIME, name)?.let {
            DocumentsContract.getDocumentId(it)
        } ?: error("could not create directory '$name'")
    }

    /** Creates nested directories for each segment of [relativeDirPath] ("a/b/c"), returns the leaf doc id. */
    fun ensureDirPath(context: Context, treeUri: Uri, rootDocId: String, relativeDirPath: String): String {
        var current = rootDocId
        if (relativeDirPath.isEmpty()) return current
        for (segment in relativeDirPath.split("/")) {
            if (segment.isEmpty()) continue
            current = findOrCreateDir(context, treeUri, current, segment)
        }
        return current
    }

    /**
     * Creates an empty `.nomedia` marker in the tree root, if one doesn't already exist, so
     * the dataset's thousands of images stop showing up in the system Gallery and other apps'
     * image pickers/share sheets. Not a label file and not written to `.annotator/`, but the
     * CLAUDE.md "never write outside .annotator/export" rule is about protecting the user's
     * original annotations -- an empty marker file is harmless and the exception is intentional.
     */
    fun ensureNoMediaMarker(context: Context, treeUri: Uri, rootDocId: String) {
        findChild(context, treeUri, rootDocId, ".nomedia") ?: run {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            DocumentsContract.createDocument(context.contentResolver, parentUri, "application/octet-stream", ".nomedia")
        }
    }

    fun findOrCreateFile(context: Context, treeUri: Uri, parentDocId: String, name: String, mime: String = "application/json"): String {
        findChild(context, treeUri, parentDocId, name)?.let { (id, _) -> return id }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        return DocumentsContract.createDocument(context.contentResolver, parentUri, mime, name)?.let {
            DocumentsContract.getDocumentId(it)
        } ?: error("could not create file '$name'")
    }

    fun readText(context: Context, treeUri: Uri, documentId: String): String? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
    }

    /**
     * Writes [text] to `<name>.tmp` then renames over [name] (SPEC section 7): a crash never
     * leaves a half written file. Falls back to writing the target directly if the provider
     * doesn't support rename.
     */
    fun writeTextAtomic(context: Context, treeUri: Uri, parentDocId: String, name: String, text: String) {
        val tmpName = "$name.tmp"
        // mime must not match a known extension here: some providers rename the document to
        // append the extension for the declared mime type (e.g. "foo.json.tmp" -> "foo.json.tmp.json"),
        // which then gets picked up by tools that glob "*.json" if a crash leaves the tmp file behind.
        val tmpUri = resolveTmpUri(context, treeUri, parentDocId, tmpName)
        context.contentResolver.openOutputStream(tmpUri, "wt")?.use { it.write(text.toByteArray()) }

        try {
            findChild(context, treeUri, parentDocId, name)?.let { (existingId, _) ->
                val existingUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
                DocumentsContract.deleteDocument(context.contentResolver, existingUri)
            }
            val renamed = DocumentsContract.renameDocument(context.contentResolver, tmpUri, name)
            if (renamed == null) {
                writeDirect(context, treeUri, parentDocId, name, text)
                DocumentsContract.deleteDocument(context.contentResolver, tmpUri)
            }
        } catch (e: IOException) {
            writeDirect(context, treeUri, parentDocId, name, text)
        }
    }

    /**
     * Samsung's storage provider directory listing has been seen lagging in both directions
     * under rapid successive writes to the same tree: a query can report a name as present when
     * it was already deleted/renamed by an earlier write (opening that stale id then throws), or
     * as absent when it's already physically there (creating it fresh then throws "Failed to
     * touch", i.e. EEXIST) -- and the thrown exception type differs case to case
     * (IllegalArgumentException, IllegalStateException), so catching a specific type isn't
     * reliable. Try the create first since that's the common case; on any failure, fall back to
     * querying for the document that must then already exist and reuse its id.
     */
    private fun resolveTmpUri(context: Context, treeUri: Uri, parentDocId: String, tmpName: String): Uri {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        return try {
            DocumentsContract.createDocument(context.contentResolver, parentUri, "application/octet-stream", tmpName)
                ?: error("could not create file '$tmpName'")
        } catch (e: Exception) {
            val (existingId, _) = findChild(context, treeUri, parentDocId, tmpName) ?: throw e
            DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
        }
    }

    private fun writeDirect(context: Context, treeUri: Uri, parentDocId: String, name: String, text: String) {
        val docId = findOrCreateFile(context, treeUri, parentDocId, name)
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
    }

    fun openOutputStream(context: Context, treeUri: Uri, docId: String): OutputStream? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return context.contentResolver.openOutputStream(uri, "wt")
    }

    fun openInputStream(context: Context, treeUri: Uri, docId: String): InputStream? {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return context.contentResolver.openInputStream(uri)
    }

    /** Every file under [dirDocId], recursively, as (path relative to it) to document id. */
    fun listFilesRecursive(context: Context, treeUri: Uri, dirDocId: String, prefix: String = ""): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idIdx)
                val name = cursor.getString(nameIdx)
                val mime = cursor.getString(mimeIdx)
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                if (mime == DIR_MIME) {
                    result += listFilesRecursive(context, treeUri, id, path)
                } else {
                    result += path to id
                }
            }
        }
        return result
    }
}
