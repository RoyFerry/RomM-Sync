package app.rommsync

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract

/** Folders picked with Android's folder picker, as the file paths the app works with (it has all-files access). */
object Folders {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    /** The path of a folder picked with the system picker, or null for one not on local storage (a cloud drive...). */
    fun pathOf(context: Context, tree: Uri): String? {
        if (tree.authority != EXTERNAL_STORAGE) return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val sm = context.getSystemService(StorageManager::class.java)
        // SD cards and USB drives by their volume id: a FAT serial (7BB6-F2D6), or an NTFS or ext4 one.
        val volumes = runCatching { sm.storageVolumes.mapNotNull { v -> v.uuid?.let { u -> v.directory?.let { u.lowercase() to it.path } } }.toMap() }.getOrDefault(emptyMap())
        return pathOf(id, Environment.getExternalStorageDirectory().path) { volumes[it.lowercase()] }
    }

    /**
     * The path for an external-storage document id: "primary:Games/ROMs" is in [primary]
     * (internal storage), "home:x" in its Documents folder, and any other volume where
     * [volumeDir] says it's mounted. Null for a volume that isn't there, or a path that leaves it.
     */
    fun pathOf(documentId: String, primary: String, volumeDir: (String) -> String? = { null }): String? {
        val volume = documentId.substringBefore(':', "")
        val rel = documentId.substringAfter(':', "").trim('/')
        if (volume.isEmpty()) return null
        val base = when (volume) {
            "primary" -> primary.trimEnd('/')
            "home" -> primary.trimEnd('/') + "/Documents"
            else -> volumeDir(volume)?.trimEnd('/') ?: return null
        }
        if (rel.split('/').any { it == ".." || it == "." }) return null
        return if (rel.isEmpty()) base else "$base/$rel"
    }
}
