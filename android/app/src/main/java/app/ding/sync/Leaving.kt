package app.ding.sync

import app.ding.DingApp
import app.ding.OpenedBooks
import app.ding.core.Space
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.firestore

/**
 * Leaves [household]: the sets the user made that are shared there are taken back to
 * private and that is sent while they are still a member, so the other person sees them go;
 * then the user leaves. Blocks; throws what sync or Firestore throw, before leaving.
 */
fun leaveHousehold(app: DingApp, user: FirebaseUser, households: Households, household: Household) {
    (app.books as? OpenedBooks.Ready)?.let { books ->
        books.sets.takeBackOwn(household.id, System.currentTimeMillis().toDouble())
        books.syncer.sync(
            FirestoreCloud(Firebase.firestore, user.uid),
            listOf(Space.User(user.uid), Space.Household(household.id)),
            System.currentTimeMillis().toDouble()
        )
    }
    households.leave(household)
    app.viewAs(user.uid, emptyList())
    app.tookIn()
}
