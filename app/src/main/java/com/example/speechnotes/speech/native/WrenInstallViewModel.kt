package com.example.speechnotes.speech.native

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps a download alive across activity recreation, without holding the activity. */
class WrenInstallViewModel(app: Application) : AndroidViewModel(app) {
    private val parent = app.noBackupFilesDir
    private fun ready() = WrenPackage.installed(parent) && NativeEngine.WREN.installed(parent)
    val downloadBytes get() = NativeEngine.WREN.missingBytes(parent) +
        if (WrenPackage.installed(parent)) 0L else WrenPackage.DOWNLOAD_BYTES
    val installedBytes get() = WrenPackage.installedBytes + NativeEngine.WREN.installedBytes

    var installed by mutableStateOf(ready())
        private set
    var progress by mutableStateOf<Int?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun download() {
        if (progress != null || installed) return
        progress = 0
        failed = false
        viewModelScope.launch {
            failed = runCatching {
                withContext(Dispatchers.IO) {
                    val weightsReady = WrenPackage.installed(parent)
                    NativeEngine.WREN.ensure(parent) { if (weightsReady) progress = it }
                    if (!weightsReady) WrenPackage.download(parent) { progress = it }
                }
            }.isFailure
            installed = ready()
            progress = null
        }
    }

    fun delete() {
        if (progress != null) return
        failed = !WrenPackage.directory(parent).deleteRecursively() || !NativeEngine.WREN.remove(parent)
        installed = ready()
    }
}
