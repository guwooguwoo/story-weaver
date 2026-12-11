package com.storyweaver.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import com.getcapacitor.BridgeActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : BridgeActivity() {
    private val prefsName = "storyweaver_saf_prefs"
    private val keyTreeUri = "saved_tree_uri"
    private var pendingCallbackId: String? = null

    private val openTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val callbackId = pendingCallbackId
        pendingCallbackId = null

        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
            getSharedPreferences(prefsName, MODE_PRIVATE)
                .edit()
                .putString(keyTreeUri, uri.toString())
                .apply()

            val doc = DocumentFile.fromTreeUri(this, uri)
            val displayName = doc?.name ?: "선택된 안드로이드 폴더"
            notifyWebResult(
                callbackId = callbackId,
                ok = true,
                payloadJson = JSONObject().apply {
                    put("uri", uri.toString())
                    put("name", displayName)
                }
            )
        } else {
            notifyWebResult(
                callbackId = callbackId,
                ok = false,
                error = "cancelled"
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bridge.webView.post {
            bridge.webView.addJavascriptInterface(SafJsInterface(), "AndroidSafBridge")
        }
    }

    private fun notifyWebResult(
        callbackId: String?,
        ok: Boolean,
        payloadJson: JSONObject? = null,
        error: String? = null
    ) {
        if (callbackId.isNullOrBlank()) return
        val resultObj = JSONObject().apply {
            put("callbackId", callbackId)
            put("ok", ok)
            if (payloadJson != null) put("data", payloadJson)
            if (error != null) put("error", error)
        }
        val jsLiteral = JSONObject.quote(resultObj.toString())
        bridge.webView.post {
            bridge.webView.evaluateJavascript(
                "window.__onAndroidSafResult && window.__onAndroidSafResult($jsLiteral);",
                null
            )
        }
    }

    inner class SafJsInterface {
        @JavascriptInterface
        fun pickDirectory(): String {
            runOnUiThread {
                openTreeLauncher.launch(null)
            }
            val savedUri = getSharedPreferences(prefsName, MODE_PRIVATE)
                .getString(keyTreeUri, "") ?: ""
            return JSONObject().apply {
                put("uri", savedUri)
                put("name", "선택된 안드로이드 폴더")
            }.toString()
        }

        @JavascriptInterface
        fun pickDirectoryAsync(callbackId: String) {
            pendingCallbackId = callbackId
            runOnUiThread {
                openTreeLauncher.launch(null)
            }
        }

        @JavascriptInterface
        fun writeBackupTree(treeUriStr: String, entriesJson: String): Boolean {
            val rootUri = Uri.parse(treeUriStr)
            val rootDoc = DocumentFile.fromTreeUri(this@MainActivity, rootUri) ?: return false
            val entries = JSONArray(entriesJson)

            for (i in 0 until entries.length()) {
                val item = entries.getJSONObject(i)
                val relPath = item.optString("relPath", "")
                val base64Data = item.optString("base64Data", "")
                val mimeType = item.optString("mimeType", "application/octet-stream")
                if (relPath.isBlank()) continue

                val parts = relPath.split("/").filter { it.isNotBlank() }
                if (parts.isEmpty()) continue

                var currentDir = rootDoc
                for (pIndex in 0 until parts.size - 1) {
                    val folderName = parts[pIndex]
                    currentDir = currentDir.findFile(folderName)
                        ?: currentDir.createDirectory(folderName)
                        ?: return false
                }

                val fileName = parts.last()
                currentDir.findFile(fileName)?.delete()
                val created = currentDir.createFile(mimeType, fileName) ?: return false
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                contentResolver.openOutputStream(created.uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: return false
            }
            return true
        }

        @JavascriptInterface
        fun readBackupTree(treeUriStr: String): String {
            val rootUri = Uri.parse(treeUriStr)
            val rootDoc = DocumentFile.fromTreeUri(this@MainActivity, rootUri)
            val filesObj = JSONObject()
            if (rootDoc != null && rootDoc.exists()) {
                collectFilesRecursive(rootDoc, "", filesObj)
            }
            return JSONObject().apply {
                put("files", filesObj)
            }.toString()
        }

        private fun collectFilesRecursive(dir: DocumentFile, prefix: String, outFiles: JSONObject) {
            for (child in dir.listFiles()) {
                val childName = child.name ?: continue
                val rel = if (prefix.isEmpty()) childName else "$prefix/$childName"
                if (child.isDirectory) {
                    collectFilesRecursive(child, rel, outFiles)
                } else if (child.isFile) {
                    contentResolver.openInputStream(child.uri)?.use { input ->
                        val bytes = input.readBytes()
                        outFiles.put(rel, Base64.encodeToString(bytes, Base64.NO_WRAP))
                    }
                }
            }
        }
    }
}