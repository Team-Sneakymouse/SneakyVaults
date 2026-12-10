package net.sneakymouse.sneakyvaults.wall;

import com.sneakyeconomy.api.Account;
import com.sneakyeconomy.api.Posted;
import com.sneakyeconomy.api.money.Money;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class VaultPurchaseTest {

    private static final UUID KAEL = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID KAELS_CHARACTER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final Account WALLET = Account.wallet(KAELS_CHARACTER);
    private static final Account BANK = Account.bank(KAEL);
    private static final long SILVER = 50;
    private static final long GOLD = 2500;

    private FakeEconomy eco;
    /** The ownership flag the grant sets. */
    private final AtomicBoolean owned = new AtomicBoolean();

    @BeforeEach
    void kaelWearsACharacter() {
        eco = new FakeEconomy();
        eco.wearing.put(KAEL, KAELS_CHARACTER);
        eco.balances.put(BANK, 100 * GOLD);
    }

    private VaultPurchase.Outcome buy(Money price, boolean grantWorks) {
        return VaultPurchase.buy(() -> eco, KAEL, price, () -> {
            owned.set(grantWorks);
            return grantWorks;
        });
    }

    private Money gold(long n) {
        return FakeEconomy.COIN.amount(n * GOLD);
    }

    @Test
    void carriedCashPaysFirstThenTheWalletIntoTheVaultSinkAndTheBankNever() {
        eco.cash.put(KAEL, 2 * GOLD);
        eco.balances.put(WALLET, 10 * GOLD);

        assertInstanceOf(VaultPurchase.Outcome.Bought.class, buy(gold(5), true));

        assertTrue(owned.get());
        assertEquals(0, eco.cash.get(KAEL));
        assertEquals(7 * GOLD, eco.get(WALLET));
        assertEquals(100 * GOLD, eco.get(BANK));
        assertEquals(5 * GOLD, eco.get(Account.world("sneakyvaults:vault")));
        assertEquals("sneakyvaults:vault", eco.charges.getFirst().reason());
        assertTrue(eco.charges.getFirst().first().isEmpty(), "the bank is not named, so it does not pay");
    }

    @Test
    void notEnoughTakesNothingAndGrantsNothing() {
        eco.cash.put(KAEL, 2 * GOLD);
        eco.balances.put(WALLET, 2 * GOLD);

        VaultPurchase.Outcome.Short s = assertInstanceOf(VaultPurchase.Outcome.Short.class, buy(gold(5), true));

        assertEquals(gold(1), s.missing());
        assertEquals(3, s.lines().size()); // what is missing, what they carry and hold, and the bank hint (it holds 100 gold)
        assertFalse(owned.get());
        assertEquals(2 * GOLD, eco.cash.get(KAEL));
        assertEquals(2 * GOLD, eco.get(WALLET));
        assertEquals(0, eco.get(VaultPurchase.SINK));
    }

    @Test
    void aRefusalGrantsNothing() {
        eco.balances.put(WALLET, 10 * GOLD);
        eco.refuse = new Posted.Stopped();

        VaultPurchase.Outcome.Refused r = assertInstanceOf(VaultPurchase.Outcome.Refused.class, buy(gold(5), true));

        assertInstanceOf(Posted.Stopped.class, r.why());
        assertFalse(owned.get());
        assertEquals(10 * GOLD, eco.get(WALLET));
    }

    @Test
    void noCharacterChargesNothingAndGrantsNothing() {
        eco.wearing.clear();
        eco.balances.put(WALLET, 10 * GOLD);

        assertInstanceOf(VaultPurchase.Outcome.NoCharacter.class, buy(gold(5), true));

        assertFalse(owned.get());
        assertEquals(10 * GOLD, eco.get(WALLET));
    }

    @Test
    void anEconomyThatIsNotEnabledGrantsNothing() {
        VaultPurchase.Outcome o = VaultPurchase.buy(() -> { throw new IllegalStateException("the economy is not enabled"); },
                KAEL, gold(5), () -> { owned.set(true); return true; });

        assertInstanceOf(VaultPurchase.Outcome.Failed.class, o);
        assertFalse(owned.get());
    }

    @Test
    void aGrantThatDoesNotTakeGivesThePaymentBack() {
        eco.cash.put(KAEL, 2 * GOLD);
        eco.balances.put(WALLET, 10 * GOLD);

        VaultPurchase.Outcome.NotGranted n = assertInstanceOf(VaultPurchase.Outcome.NotGranted.class, buy(gold(5), false));

        assertTrue(n.refund().orElseThrow().join().ok());
        assertEquals(1, eco.refunds.size());
        assertEquals(0, eco.get(VaultPurchase.SINK));
        assertEquals(12 * GOLD, eco.get(WALLET)); // carried coins come back as wallet money
    }

    @Test
    void aGrantThatThrowsGivesThePaymentBack() {
        eco.balances.put(WALLET, 10 * GOLD);

        VaultPurchase.Outcome o = VaultPurchase.buy(() -> eco, KAEL, gold(5), () -> { throw new IllegalStateException("boom"); });

        VaultPurchase.Outcome.NotGranted n = assertInstanceOf(VaultPurchase.Outcome.NotGranted.class, o);
        assertNotNull(n.error());
        assertTrue(n.refund().orElseThrow().join().ok());
        assertEquals(10 * GOLD, eco.get(WALLET));
    }

    /** The shipped wall, as if it were switched on: Silver 1 costs 25 silver, 22 silver with a 15% discount. */
    @Test
    void theShippedSilverVaultCostsItsCoinWorthAfterTheDiscount() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        try(InputStream in = getClass().getClassLoader().getResourceAsStream(VaultWall.FILE)) {
            yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        yaml.set("enabled", true);
        WallConfig wall = WallConfig.parse(yaml, eco::price);
        assertTrue(wall.enabled());
        WallChest.Price silver1 = wall.chests().get("silver-1").price();
        eco.balances.put(WALLET, 30 * SILVER);

        Money price = silver1.after(15);
        assertInstanceOf(VaultPurchase.Outcome.Bought.class, buy(price, true));

        assertEquals(FakeEconomy.COIN.amount(22 * SILVER), price);
        assertEquals(8 * SILVER, eco.get(WALLET));
        assertEquals(22 * SILVER, eco.get(VaultPurchase.SINK));
    }
}
