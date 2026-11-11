package one.monero.moneroone.ui.screens.send

import io.horizontalsystems.monerokit.model.TransactionInfo
import one.monero.moneroone.core.locale.pluralTr
import one.monero.moneroone.core.locale.tr

/**
 * Why Continue on the Send amount is off: the line under the amount (iOS
 * SendAmountStep.BlockedReason). Null while the amount can go, or is 0.
 */
sealed interface SendBlockedReason {
    /** More than the whole balance. */
    data object AboveAvailable : SendBlockedReason

    /**
     * More than Available, but the balance holds it: part of it is in
     * transactions under 10 confirmations. [minutes] is when they unlock, when known.
     */
    data class Locked(val minutes: Int?) : SendBlockedReason

    /** The line's text, as TalkBack also reads it with the amount. */
    val text: String
        get() = when (this) {
            AboveAvailable -> tr("More than your available balance")
            is Locked -> minutes?.let { pluralTr("Some of this amount unlocks in about %s minutes", it) }
                ?: tr("Some of this amount is still locked")
        }

    companion object {
        /** Confirmations until funds unlock (iOS ConfirmationRing.target). */
        const val UNLOCK_CONFIRMATIONS = 10

        /** Amounts in atomic units. A hardware wallet's balance can read lower than Available for a moment. */
        fun of(amount: Long, unlocked: Long, balance: Long, unlockMinutes: Int?): SendBlockedReason? {
            if (amount <= 0 || amount <= unlocked) return null
            return if (amount > maxOf(balance, unlocked)) AboveAvailable else Locked(unlockMinutes)
        }

        /**
         * About how many minutes until the last locked transaction unlocks: 10
         * confirmations, a block about every 2 minutes. Null when no transaction is locked.
         */
        fun unlockMinutes(transactions: List<TransactionInfo>, daemonHeight: Long?): Int? =
            unlockMinutesOf(transactions.map { Lock(it.confirmations, it.blockheight, it.isPending, it.isFailed) }, daemonHeight)

        /** One transaction's lock: the kit's confirmations, its block (0 while in the pool). */
        data class Lock(val confirmations: Long, val blockHeight: Long, val isPending: Boolean, val isFailed: Boolean)

        fun unlockMinutesOf(locks: List<Lock>, daemonHeight: Long?): Int? =
            locks.mapNotNull { lock ->
                if (lock.isFailed) return@mapNotNull null
                val confirmations = counted(lock, daemonHeight)
                if (confirmations >= UNLOCK_CONFIRMATIONS) null
                else UNLOCK_CONFIRMATIONS - confirmations.coerceAtLeast(0).toInt()
            }.maxOrNull()?.let { it * 2 }

        /**
         * The confirmations counted at [daemonHeight] (iOS MoneroTransaction.counted(at:)): the kit
         * reports the history only when a transaction changes, so a mined transaction with 1 to 9
         * confirmations counts the new blocks too. Others stay as they are.
         */
        private fun counted(lock: Lock, daemonHeight: Long?): Long {
            if (lock.isPending || lock.confirmations !in 1 until UNLOCK_CONFIRMATIONS) return lock.confirmations
            if (lock.blockHeight <= 0 || daemonHeight == null || daemonHeight <= lock.blockHeight) return lock.confirmations
            return daemonHeight - lock.blockHeight
        }
    }
}
