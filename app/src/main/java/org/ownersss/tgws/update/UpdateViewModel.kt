package org.ownersss.tgws.update

import android.content.Context
import androidx.annotation.MainThread
import androidx.core.content.edit
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.ownersss.tgws.BuildConfig

internal class UpdateViewModel(
    private val checker: suspend (String) -> UpdateState = GitHubReleases()::check
) : ViewModel() {
    private val mutable = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = mutable.asStateFlow()

    private val ready = Channel<File>(Channel.CONFLATED)
    val installs = ready.receiveAsFlow()

    private val automaticDownloads = MutableStateFlow(false)
    val autoUpdate = automaticDownloads.asStateFlow()

    @MainThread
    fun setAutoUpdate(context: Context, enabled: Boolean) {
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit {
            putBoolean("autoUpdate", enabled)
            if (enabled) remove("pending")
        }
        automaticDownloads.value = enabled
        if (enabled) download(context.applicationContext)
    }

    @MainThread
    fun check(context: Context? = null, automatic: Boolean = false) {
        if (mutable.value == UpdateState.Checking || mutable.value is UpdateState.Downloading) return
        val app = context?.applicationContext
        val prefs = app?.getSharedPreferences("updates", Context.MODE_PRIVATE)
        automaticDownloads.value = prefs?.getBoolean("autoUpdate", false) ?: false
        val now = System.currentTimeMillis()
        val last = prefs?.getLong("last", 0) ?: 0
        // Restore pending manual offers after a process restart with fresh release metadata.
        val restore = mutable.value == UpdateState.Idle && prefs?.getBoolean("pending", false) == true
        if (automatic && !restore && now - last in 0 until 6 * 3600000L) return
        mutable.value = UpdateState.Checking
        viewModelScope.launch {
            val result = checker(BuildConfig.VERSION_NAME)
            mutable.value = result
            if (result is UpdateState.Current || result is UpdateState.Available) {
                prefs?.edit {
                    putLong("last", now)
                    putBoolean("pending", result is UpdateState.Available && !automaticDownloads.value)
                }
            }
            if (app != null && automaticDownloads.value) download(app)
        }
    }

    @MainThread
    fun download(context: Context) {
        val result = mutable.value as? UpdateState.Available ?: return
        if (result.digest == null) return
        mutable.value = UpdateState.Downloading(result.tag)
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { prepareUpdate(context, result) }
                ready.send(file)
                mutable.value = result.copy(failed = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.value = result.copy(failed = true)
            }
        }
    }
}
