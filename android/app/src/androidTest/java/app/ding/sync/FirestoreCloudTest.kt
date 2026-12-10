package app.ding.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.core.CloudException
import app.ding.core.Space
import app.ding.core.Syncer
import app.ding.core.TimerBook
import app.ding.data.FileChangeStore
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.memoryCacheSettings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [FirestoreCloud] against the Firebase emulators on the laptop (`cd firebase && npm run
 * emulators`), with the real access rules. Run with `./gradlew connectedDebugAndroidTest`
 * on an Android emulator, which reaches the laptop at 10.0.2.2.
 */
@RunWith(AndroidJUnit4::class)
class FirestoreCloudTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: FirebaseFirestore
    private lateinit var uid: String

    @Before
    fun signIn() {
        val app = FirebaseApp.getApps(context).find { it.name == APP } ?: FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setProjectId(PROJECT)
                .setApplicationId("1:1:android:1")
                .setApiKey("emulator")
                .build(),
            APP
        ).also {
            FirebaseAuth.getInstance(it).useEmulator(HOST, 9099)
            FirebaseFirestore.getInstance(it).apply {
                useEmulator(HOST, 8080)
                firestoreSettings = firestoreSettings { setLocalCacheSettings(memoryCacheSettings {}) }
            }
        }
        db = FirebaseFirestore.getInstance(app)
        val auth = FirebaseAuth.getInstance(app)
        val email = "${UUID.randomUUID()}@example.com"
        uid = Tasks.await(auth.createUserWithEmailAndPassword(email, "password")).user!!.uid
    }

    private fun phone(name: String): Pair<TimerBook, Syncer> {
        val store = FileChangeStore(File(context.cacheDir, "phone-${UUID.randomUUID()}"))
        return TimerBook.open(store, name) to Syncer(store, name)
    }

    private fun mine() = listOf(Space.User(uid))

    @Test
    fun aTimerSavedOnOnePhoneShowsOnTheOtherThroughTheCloud() {
        val (timersA, syncA) = phone("a")
        val (timersB, syncB) = phone("b")
        val eggs = timersA.addTimer("Eggs", 420u, 1.0)

        assertEquals(1u, syncA.sync(FirestoreCloud(db, uid), mine()).pushed)
        assertEquals(1u, syncB.sync(FirestoreCloud(db, uid), mine()).pulled)
        timersB.reload()
        assertEquals(listOf(eggs), timersB.timers())
    }

    @Test
    fun anotherUsersSpaceIsRefused() {
        assertThrows(CloudException.Refused::class.java) {
            FirestoreCloud(db, uid).addBundle(Space.User("someone-else"), "b1", byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun uploadsPastTheHourlyLimitAreRefused() {
        usageIs(bytes = 100, windowStart = Instant.now(), writes = 120)
        assertThrows(CloudException.Refused::class.java) {
            FirestoreCloud(db, uid).addBundle(Space.User(uid), "b1", byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun anHourLaterANewWindowOfUploadsStartsByTheServersClock() {
        usageIs(bytes = 100, windowStart = Instant.now().minusSeconds(2 * 3600), writes = 120)
        val (timers, sync) = phone("a")
        timers.addTimer("Eggs", 420u, 1.0)
        assertEquals(1u, sync.sync(FirestoreCloud(db, uid), mine()).pushed)
        val usage = Tasks.await(db.collection("usage").document(uid).get())
        assertEquals(1L, usage.getLong("writes"))
    }

    /** Sets the user's usage counter directly in the emulator, past the access rules. */
    private fun usageIs(bytes: Long, windowStart: Instant, writes: Long) {
        val url = URL("http://$HOST:8080/v1/projects/$PROJECT/databases/(default)/documents/usage/$uid")
        val body = """
            {"fields": {
              "bytes": {"integerValue": "$bytes"},
              "last": {"stringValue": "seeded"},
              "windowStart": {"timestampValue": "$windowStart"},
              "writes": {"integerValue": "$writes"}
            }}
        """.trimIndent()
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "PATCH"
        connection.setRequestProperty("Authorization", "Bearer owner")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toByteArray()) }
        assertEquals(200, connection.responseCode)
    }

    private companion object {
        const val APP = "emulator"
        const val PROJECT = "demo-ding"
        const val HOST = "10.0.2.2"
    }
}
