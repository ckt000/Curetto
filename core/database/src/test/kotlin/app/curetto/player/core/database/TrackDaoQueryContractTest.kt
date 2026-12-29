package app.curetto.player.core.database

import app.curetto.player.core.database.dao.TrackDao
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class TrackDaoQueryContractTest {
    @Test
    fun generatedTrackDaoImplDoesNotTrackJsonEachAsTable() {
        val classStream = TrackDao::class.java.getResourceAsStream("TrackDao_Impl.class")
        assertNotNull("Expected Room-generated TrackDao_Impl.class on test classpath", classStream)
        val bytecodeText = classStream!!.use { stream ->
            String(stream.readBytes(), Charsets.ISO_8859_1)
        }
        assertFalse(
            "TrackDao_Impl must not reference json_each (Room 3 tracks it as a table name)",
            bytecodeText.contains("json_each")
        )
    }
}
