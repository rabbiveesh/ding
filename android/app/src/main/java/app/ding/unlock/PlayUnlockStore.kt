package app.ding.unlock

import android.app.Activity
import android.content.Context
import app.ding.R
import app.ding.core.syncUnlockOffer
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.CompletableDeferred

/** The household sync unlock as a one-time product on Google Play (Play Billing Library). */
class PlayUnlockStore private constructor(context: Context) : UnlockStore {
    override val name = "play"

    private val productId = syncUnlockOffer().productId

    /** The purchase flow under way, waiting for Play's answer. */
    @Volatile private var buying: CompletableDeferred<Pair<BillingResult, List<Purchase>?>>? = null

    private val client = BillingClient.newBuilder(context.applicationContext)
        .setListener { result, purchases -> buying?.complete(result to purchases) }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    /** Connects to Play if not connected yet; false if Play can't be reached. */
    private suspend fun connected(): Boolean {
        if (client.isReady) return true
        val setup = CompletableDeferred<BillingResult>()
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                setup.complete(result)
            }

            // Play reconnects by itself (enableAutoServiceReconnection).
            override fun onBillingServiceDisconnected() = Unit
        })
        return setup.await().responseCode == BillingResponseCode.OK
    }

    override suspend fun bought(): Boolean {
        if (!connected()) throw UnlockStore.Unreachable()
        val result = client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(ProductType.INAPP).build()
        )
        if (result.billingResult.responseCode != BillingResponseCode.OK) throw UnlockStore.Unreachable()
        return result.purchasesList.any { owns(it) }
    }

    override suspend fun price(): String? = details()?.oneTimePurchaseOfferDetails?.formattedPrice

    override suspend fun buy(activity: Activity): UnlockStore.Bought {
        val details = details() ?: return UnlockStore.Bought.Failed(R.string.unlock_store_unavailable)
        val answer = CompletableDeferred<Pair<BillingResult, List<Purchase>?>>().also { buying = it }
        val launched = client.launchBillingFlow(
            activity,
            BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(
                    listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build())
                )
                .build()
        )
        if (launched.responseCode != BillingResponseCode.OK) {
            buying = null
            return failed(launched)
        }
        val (result, purchases) = answer.await()
        buying = null
        return when {
            result.responseCode == BillingResponseCode.USER_CANCELED -> UnlockStore.Bought.Cancelled
            // Bought before (on another phone with this Play account): restoring it is enough.
            result.responseCode == BillingResponseCode.ITEM_ALREADY_OWNED -> UnlockStore.Bought.Done
            result.responseCode != BillingResponseCode.OK -> failed(result)
            purchases.orEmpty().any { owns(it) } -> UnlockStore.Bought.Done
            purchases.orEmpty().any { it.purchaseState == Purchase.PurchaseState.PENDING } -> UnlockStore.Bought.Pending
            else -> UnlockStore.Bought.Failed(R.string.unlock_failed)
        }
    }

    /**
     * Whether [purchase] is a paid household sync unlock. A paid one not yet acknowledged
     * is acknowledged here, since Play refunds purchases left unacknowledged for three days.
     */
    private suspend fun owns(purchase: Purchase): Boolean {
        val paid = purchase.purchaseState == Purchase.PurchaseState.PURCHASED &&
            purchase.productsList.any { it.productId == productId }
        if (paid && !purchase.isAcknowledged) {
            client.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
            )
        }
        return paid
    }

    private suspend fun details(): ProductDetails? {
        if (!connected()) return null
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(productId)
            .setProductType(ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        val result = client.queryProductDetails(params)
        return result.productDetailsList.orEmpty().firstOrNull()
    }

    private fun failed(result: BillingResult) = UnlockStore.Bought.Failed(
        when (result.responseCode) {
            BillingResponseCode.SERVICE_UNAVAILABLE,
            BillingResponseCode.NETWORK_ERROR,
            BillingResponseCode.SERVICE_DISCONNECTED -> R.string.unlock_offline
            BillingResponseCode.BILLING_UNAVAILABLE,
            BillingResponseCode.ITEM_UNAVAILABLE -> R.string.unlock_store_unavailable
            else -> R.string.unlock_failed
        }
    )

    companion object {
        @Volatile private var instance: PlayUnlockStore? = null

        /** One connection to Play for the whole app. */
        fun get(context: Context): PlayUnlockStore =
            instance ?: synchronized(this) { instance ?: PlayUnlockStore(context).also { instance = it } }
    }
}
