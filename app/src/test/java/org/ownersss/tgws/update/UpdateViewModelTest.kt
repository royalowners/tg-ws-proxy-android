package org.ownersss.tgws.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.ownersss.tgws.BuildConfig

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {
    @Test fun manualChecksIgnoreRepeatedTapsAndAllowRetry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val versions = mutableListOf<String>()
            val model = UpdateViewModel { installed ->
                versions.add(installed)
                if (versions.size == 1) UpdateState.Error else UpdateState.Current(installed)
            }
            runCurrent()
            assertEquals(UpdateState.Idle, model.state.value)
            assertEquals(0, versions.size)

            model.check()
            model.check()
            assertEquals(UpdateState.Checking, model.state.value)
            runCurrent()
            assertEquals(listOf(BuildConfig.VERSION_NAME), versions)
            assertEquals(UpdateState.Error, model.state.value)

            model.check()
            runCurrent()
            assertEquals(2, versions.size)
            assertEquals(UpdateState.Current(BuildConfig.VERSION_NAME), model.state.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
