package app.ding.unlock

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import app.ding.core.syncUnlockOffer
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

/**
 * A stand-in for Google Play in a try-out build, so the purchase and unlock can be tried
 * before Ding is on Play: buying charges nothing and is kept on this phone, as Play would
 * keep it for its account. The cloud records the unlock as from the `try-out` store.
 */
class TryOutUnlockStore(context: Context) : UnlockStore {
    private val prefs = context.applicationContext.getSharedPreferences("try-out-store", Context.MODE_PRIVATE)

    override val name = "try-out"

    override suspend fun bought() = prefs.getBoolean(BOUGHT, false)

    override suspend fun price(): String {
        val offer = syncUnlockOffer()
        val currency = Currency.getInstance(offer.tryOutCurrency)
        return NumberFormat.getCurrencyInstance().apply { this.currency = currency }
            .format(BigDecimal.valueOf(offer.tryOutPriceMinor.toLong(), currency.defaultFractionDigits))
    }

    override suspend fun buy(activity: Activity): UnlockStore.Bought {
        prefs.edit { putBoolean(BOUGHT, true) }
        return UnlockStore.Bought.Done
    }

    private companion object {
        const val BOUGHT = "household_sync"
    }
}
