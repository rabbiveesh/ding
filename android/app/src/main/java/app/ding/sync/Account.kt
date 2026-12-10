package app.ding.sync

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import app.ding.DingApp
import app.ding.R
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await

/** Who is signed in for sync: a Google account, through Firebase Auth. */
object Account {
    /** The signed-in user, if any (none before the phone's first unlock). */
    fun current(context: Context): FirebaseUser? = if (CloudSetup.ready(context)) Firebase.auth.currentUser else null

    /** The signed-in user, again whenever someone signs in or out. */
    fun changes(context: Context): Flow<FirebaseUser?> {
        if (!CloudSetup.ready(context)) return flowOf(null)
        return callbackFlow {
            val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { trySend(it.currentUser) }
            Firebase.auth.addAuthStateListener(listener)
            awaitClose { Firebase.auth.removeAuthStateListener(listener) }
        }
    }

    /** What happened when the user tried to sign in. */
    sealed interface SignIn {
        data object Done : SignIn

        data object Cancelled : SignIn

        data class Failed(val message: Int) : SignIn
    }

    /** Asks the user to pick a Google account (Credential Manager), then signs in with it. */
    suspend fun signIn(activity: Activity): SignIn {
        if (!CloudSetup.ready(activity)) return SignIn.Failed(R.string.sign_in_failed)
        val option = GetSignInWithGoogleOption.Builder(activity.getString(R.string.default_web_client_id)).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        return try {
            val credential = CredentialManager.create(activity).getCredential(activity, request).credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return SignIn.Failed(R.string.sign_in_failed)
            }
            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
            SyncSchedule.now(activity)
            SignIn.Done
        } catch (_: GetCredentialCancellationException) {
            SignIn.Cancelled
        } catch (_: GetCredentialException) {
            SignIn.Failed(R.string.sign_in_failed)
        } catch (_: FirebaseException) {
            SignIn.Failed(R.string.sign_in_offline)
        }
    }

    /** Signs out. What is on this phone stays; it stops syncing until someone signs in again. */
    fun signOut(context: Context) {
        if (CloudSetup.ready(context)) Firebase.auth.signOut()
        Households.cache(context, emptyList())
        (context.applicationContext as DingApp).run {
            viewAs(null, emptyList())
            tookIn()
        }
    }
}
