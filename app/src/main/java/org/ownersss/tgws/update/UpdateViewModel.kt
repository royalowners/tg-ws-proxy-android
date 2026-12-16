package org.ownersss.tgws.update

import androidx.annotation.MainThread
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

    @MainThread
    fun check() {
        if (mutable.value == UpdateState.Checking) return
        mutable.value = UpdateState.Checking
        viewModelScope.launch {
            mutable.value = checker(BuildConfig.VERSION_NAME)
        }
    }
}
