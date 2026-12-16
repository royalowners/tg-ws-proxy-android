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

    @MainThread
    fun check(context: Context? = null, automatic: Boolean = false) {
        if (mutable.value == UpdateState.Checking || mutable.value is UpdateState.Downloading) return
        val app = context?.applicationContext
        val prefs = app?.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (automatic && now - (prefs?.getLong("last", 0) ?: 0) in 0 until 6 * 3600000L) return
        mutable.value = UpdateState.Checking
        viewModelScope.launch {
            val result = checker(BuildConfig.VERSION_NAME)
            if (result is UpdateState.Available && app != null) {
                mutable.value = UpdateState.Downloading(result.tag)
                try {
                    val file = withContext(Dispatchers.IO) { prepareUpdate(app, result) }
                    ready.send(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    mutable.value = result.copy(failed = true)
                    return@launch
                }
            }
            if (result is UpdateState.Current || result is UpdateState.Available) {
                prefs?.edit { putLong("last", now) }
            }
            mutable.value = result
        }
    }
}
