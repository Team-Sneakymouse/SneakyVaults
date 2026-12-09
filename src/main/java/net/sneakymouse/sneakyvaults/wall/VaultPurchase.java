package net.sneakymouse.sneakyvaults.wall;

import com.sneakyeconomy.api.Account;
import com.sneakyeconomy.api.Charge;
import com.sneakyeconomy.api.Counter;
import com.sneakyeconomy.api.Entry;
import com.sneakyeconomy.api.Posted;
import com.sneakyeconomy.api.money.Money;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * How a vault at the vault wall is paid for, over the economy's {@link Counter}. Plain Java (players are UUIDs), so
 * the rule runs in tests against a stand-in for the economy. Server thread.
 * <p>
 * The price is paid from carried cash first, then the wallet of the character the player wears, into
 * {@code world/sneakyvaults:vault} (it leaves the game). The bank does not pay. The vault is granted only once the
 * charge went through; if granting fails, the charge is refunded.
 */
final class VaultPurchase {

    static final String REASON = "sneakyvaults:vault";
    static final String REFUND = "sneakyvaults:vault-refund";
    static final Account SINK = Account.world(REASON);

    private VaultPurchase() {}

    /** What became of buying a vault. */
    sealed interface Outcome {
        /** Paid and granted. */
        record Bought() implements Outcome {}

        /** Not enough between carried cash and the wallet: nothing taken, nothing granted. */
        record Short(Money missing) implements Outcome {}

        /** They had enough but the economy refused the transfer: nothing taken, nothing granted. */
        record Refused(Posted why) implements Outcome {}

        /** The player wears no character (why: what the counter threw): nothing taken, nothing granted. */
        record NoCharacter(IllegalStateException why) implements Outcome {}

        /** The economy threw (not enabled, or anything else): nothing taken, nothing granted. */
        record Failed(RuntimeException error) implements Outcome {}

        /**
         * Paid, but granting failed (error: what it threw, or null): the payment is being given back. refund is empty
         * for a price of zero (nothing was taken).
         */
        record NotGranted(Optional<CompletableFuture<Posted>> refund, @Nullable RuntimeException error) implements Outcome {}
    }

    /**
     * The player pays the price; grant runs only if they did, and says whether the vault is now theirs. economy is read
     * here, so an economy that isn't enabled is {@link Outcome.Failed}.
     */
    static Outcome buy(Supplier<Counter> economy, UUID player, Money price, BooleanSupplier grant) {
        Counter counter;
        try {
            counter = economy.get();
        } catch(RuntimeException e) {
            return new Outcome.Failed(e);
        }
        Counter.Paid paid;
        try {
            paid = counter.charge(Charge.of(player, price, SINK, REASON));
        } catch(IllegalStateException e) { // the counter's answer for a player who wears no character
            return new Outcome.NoCharacter(e);
        } catch(RuntimeException e) {
            return new Outcome.Failed(e);
        }
        if(paid.refused().isPresent()) return new Outcome.Refused(paid.refused().get());
        if(!paid.paid()) return new Outcome.Short(paid.missing());
        RuntimeException error = null;
        boolean granted;
        try {
            granted = grant.getAsBoolean();
        } catch(RuntimeException e) {
            granted = false;
            error = e;
        }
        if(granted) return new Outcome.Bought();
        return new Outcome.NotGranted(paid.entry().map(entry -> refund(counter, entry)), error);
    }

    private static CompletableFuture<Posted> refund(Counter counter, Entry entry) {
        try {
            return counter.refund(entry, REFUND);
        } catch(RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
