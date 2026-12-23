package com.advancedvirtualspace

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.advancedvirtualspace.data.database.VirtualSpaceDatabase
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstanceDaoInstrumentedTest {

    private lateinit var db: VirtualSpaceDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, VirtualSpaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun insertAndQueryInstance() = runTest {
        val dao = db.instanceDao()
        val instance = InstanceEntity(
            instanceId = "test-uuid-1",
            appId = "com.test.app",
            appName = "Test App",
            displayName = "Clone 1"
        )
        val id = dao.insertInstance(instance)
        assertTrue(id > 0)

        val fetched = dao.getInstanceById("test-uuid-1")
        assertNotNull(fetched)
        assertEquals("Clone 1", fetched?.displayName)
        assertEquals(InstanceState.IDLE, fetched?.state)
    }

    @Test
    fun deleteInstanceRemovesRow() = runTest {
        val dao = db.instanceDao()
        dao.insertInstance(
            InstanceEntity(
                instanceId = "test-uuid-2",
                appId = "com.test.app",
                appName = "Test App",
                displayName = "Clone 2"
            )
        )
        dao.deleteInstanceById("test-uuid-2")
        assertNull(dao.getInstanceById("test-uuid-2"))
    }

    @Test
    fun instanceCountPerApp() = runTest {
        val dao = db.instanceDao()
        dao.insertInstance(
            InstanceEntity(
                instanceId = "test-uuid-3",
                appId = "com.test.app",
                appName = "Test App",
                displayName = "Clone 3"
            )
        )
        dao.insertInstance(
            InstanceEntity(
                instanceId = "test-uuid-4",
                appId = "com.test.app",
                appName = "Test App",
                displayName = "Clone 4"
            )
        )
        dao.insertInstance(
            InstanceEntity(
                instanceId = "test-uuid-5",
                appId = "com.other.app",
                appName = "Other App",
                displayName = "Other Clone"
            )
        )

        assertEquals(2, dao.getInstanceCountByAppId("com.test.app"))
        assertEquals(1, dao.getInstanceCountByAppId("com.other.app"))
        assertEquals(3, dao.getTotalInstanceCount())
    }

    @Test
    fun appPersistenceRoundTrip() = runTest {
        val dao = db.appDao()
        val app = AppEntity(
            packageName = "com.test.app",
            appName = "Test App",
            versionName = "1.0",
            versionCode = 1L
        )
        dao.insertApp(app)

        val fetched = dao.getAppByPackageName("com.test.app")
        assertNotNull(fetched)
        assertEquals("Test App", fetched?.appName)
        assertEquals(1, dao.getTotalAppCount())
    }
}
