package app.curetto.player.core.datastore

import androidx.datastore.core.DataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class LocalDeviceStateStoreImplTest {
    @Test
    fun getSafTreeUrisReturnsStoredMapping() = runTest {
        val expected = mapOf(
            "Music/" to "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        )
        val store = LocalDeviceStateStoreImpl(
            FakeLocalDeviceStateDataStore(
                MutableStateFlow(LocalDeviceStateData(safTreeUris = expected))
            )
        )

        assertEquals(expected, store.getSafTreeUris())
    }

    @Test
    fun getSafTreeUrisRethrowsIoExceptionInsteadOfReturningEmptyMap() = runTest {
        val expected = IOException("transient read failure")
        val store = LocalDeviceStateStoreImpl(
            FakeLocalDeviceStateDataStore(flow { throw expected })
        )

        try {
            val unused = store.getSafTreeUris()
            fail("Expected IOException but got $unused")
        } catch (thrown: IOException) {
            assertSame(expected, thrown)
        }
    }

    private class FakeLocalDeviceStateDataStore(
        override val data: Flow<LocalDeviceStateData>
    ) : DataStore<LocalDeviceStateData> {
        override suspend fun updateData(
            transform: suspend (t: LocalDeviceStateData) -> LocalDeviceStateData
        ): LocalDeviceStateData = throw UnsupportedOperationException("Not used in test")
    }
}
