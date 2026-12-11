package app.ding.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ding.core.CloudException
import app.ding.core.Kind
import app.ding.core.SetBook
import app.ding.core.Sharing
import app.ding.core.Sound
import app.ding.core.Space
import app.ding.core.Syncer
import app.ding.core.TimerBook
import app.ding.core.Vibration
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
        auth = FirebaseAuth.getInstance(app)
        uid = signUp().first
    }

    private lateinit var auth: FirebaseAuth

    /** Signs in as a new user; their uid and email. */
    private fun signUp(): Pair<String, String> {
        val email = "${UUID.randomUUID()}@example.com"
        return Tasks.await(auth.createUserWithEmailAndPassword(email, "password")).user!!.uid to email
    }

    /** One phone: its books, and its sync. */
    private class Phone(name: String, dir: File) {
        val store = FileChangeStore(dir)
        val sharing: Sharing = Sharing.open(store, name)
        val timers: TimerBook = TimerBook.open(store, name, sharing)
        val sets: SetBook = SetBook.open(sharing, timers)
        val syncer = Syncer(store, name)

        fun reload() {
            timers.reload()
            sets.reload()
        }
    }

    private fun newPhone(name: String) = Phone(name, File(context.cacheDir, "phone-${UUID.randomUUID()}"))

    private fun phone(name: String): Pair<TimerBook, Syncer> = newPhone(name).let { it.timers to it.syncer }

    private fun mine() = listOf(Space.User(uid))

    @Test
    fun aTimerSavedOnOnePhoneShowsOnTheOtherThroughTheCloud() {
        val (timersA, syncA) = phone("a")
        val (timersB, syncB) = phone("b")
        val eggs = timersA.addTimer("Eggs", 420u, null, 1.0)

        assertEquals(1u, syncA.sync(FirestoreCloud(db, uid), mine(), 0.0).pushed)
        assertEquals(1u, syncB.sync(FirestoreCloud(db, uid), mine(), 0.0).pulled)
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
        timers.addTimer("Eggs", 420u, null, 1.0)
        assertEquals(1u, sync.sync(FirestoreCloud(db, uid), mine(), 0.0).pushed)
        val usage = Tasks.await(db.collection("usage").document(uid).get())
        assertEquals(1L, usage.getLong("writes"))
    }

    @Test
    fun aSetSharedWithTheHouseholdReachesTheOtherPersonThroughTheCloud() {
        val aliceAccount = signUp()
        val bobAccount = signUp()

        // Alice invites Bob and shares a set.
        Tasks.await(auth.signInWithEmailAndPassword(aliceAccount.second, "password"))
        Households(db, aliceAccount.first, aliceAccount.second).invite(bobAccount.second)
        val household = Households(db, aliceAccount.first, aliceAccount.second).mine().single().id
        val alicePhone = newPhone("alice-phone")
        val baking = alicePhone.sets.addSet("Baking", Sound.PhoneAlarm, Vibration.STANDARD, 1.0)
        alicePhone.sets.share(baking.id, household, 2.0)
        val bread = alicePhone.timers.addTimer("Bread", 1800u, null, 3.0)
        alicePhone.timers.editTimer(bread.copy(setId = baking.id), 4.0)
        alicePhone.timers.addTimer("Private", 60u, null, 5.0)
        val aliceSpaces = listOf(Space.User(aliceAccount.first), Space.Household(household))
        alicePhone.sharing.viewAs(aliceAccount.first, listOf(household), 6.0)
        alicePhone.syncer.sync(FirestoreCloud(db, aliceAccount.first), aliceSpaces, 0.0)

        // Bob joins and syncs.
        Tasks.await(auth.signInWithEmailAndPassword(bobAccount.second, "password"))
        val bobHouseholds = Households(db, bobAccount.first, bobAccount.second)
        bobHouseholds.join(bobHouseholds.invited()!!)
        val bobPhone = newPhone("bob-phone")
        bobPhone.sharing.viewAs(bobAccount.first, listOf(household), 1.0)
        val bobSpaces = listOf(Space.User(bobAccount.first), Space.Household(household))
        bobPhone.syncer.sync(FirestoreCloud(db, bobAccount.first), bobSpaces, 0.0)
        bobPhone.reload()
        bobPhone.sharing.viewAs(bobAccount.first, listOf(household), 2.0)

        assertEquals(listOf("Baking"), bobPhone.sets.sets().map { it.name })
        assertEquals(listOf("Bread"), bobPhone.timers.timers().map { it.name })
        assertEquals(listOf(bread.id), bobPhone.sharing.takeNews(Kind.TIMERS))
    }

    @Test
    fun aSoundsAudioGoesUpInPiecesAndComesBackWhole() {
        val cloud = FirestoreCloud(db, uid)
        cloud.addPiece(Space.User(uid), "abc", 0u, 2u, byteArrayOf(1, 2))
        cloud.addPiece(Space.User(uid), "abc", 1u, 2u, byteArrayOf(3))
        val pieces = cloud.pieces(Space.User(uid), "abc")!!
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3)), pieces.map { it.toList() })
        assertEquals(null, cloud.pieces(Space.User(uid), "missing"))
        assertThrows(CloudException.Refused::class.java) {
            cloud.addPiece(Space.User("someone-else"), "abc", 0u, 1u, byteArrayOf(1))
        }
    }

    @Test
    fun aUserWhoAlreadySyncsInvitesSomeoneAndSeesTheInviteWaiting() {
        // Already syncing: the usage counter has bytes in the current window.
        val (timers, sync) = phone("a")
        timers.addTimer("Eggs", 420u, null, 1.0)
        sync.sync(FirestoreCloud(db, uid), mine(), 0.0)
        val email = auth.currentUser!!.email!!
        val households = Households(db, uid, email)

        households.invite("Someone.Else@Example.com")

        val household = households.mine().single()
        assertEquals(listOf(uid), household.emails.keys.toList())
        assertEquals("someone.else@example.com", households.sent()!!.email)
        assertEquals(null, households.invited())
    }

    @Test
    fun someoneWhoInvitedFirstCanStillJoinAndEndsUpInOneHousehold() {
        val alice = signUp()
        val bob = signUp()
        // Bob invited someone first, so he has a household of his own, alone.
        Households(db, bob.first, bob.second).invite("someone@example.com")
        Tasks.await(auth.signInWithEmailAndPassword(alice.second, "password"))
        Households(db, alice.first, alice.second).invite(bob.second)
        val aliceHousehold = Households(db, alice.first, alice.second).mine().single().id

        Tasks.await(auth.signInWithEmailAndPassword(bob.second, "password"))
        val bobs = Households(db, bob.first, bob.second)
        bobs.join(bobs.invited()!!)

        assertEquals(listOf(aliceHousehold), bobs.mine().map { it.id })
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
