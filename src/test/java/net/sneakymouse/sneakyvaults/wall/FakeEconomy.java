package net.sneakymouse.sneakyvaults.wall;

import com.sneakyeconomy.api.Account;
import com.sneakyeconomy.api.Charge;
import com.sneakyeconomy.api.Counter;
import com.sneakyeconomy.api.Entry;
import com.sneakyeconomy.api.Posted;
import com.sneakyeconomy.api.Transfer;
import com.sneakyeconomy.api.money.CashItem;
import com.sneakyeconomy.api.money.Currencies;
import com.sneakyeconomy.api.money.Currency;
import com.sneakyeconomy.api.money.Money;
import com.sneakyeconomy.api.money.Scope;
import com.sneakyeconomy.api.money.Unit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * A small in-memory stand-in for the economy's {@link Counter} and {@link Currencies}, with what the vault purchase
 * relies on: a charge takes the accounts it names, then carried cash, then the wallet of the worn character, and the
 * bank only when named; all or nothing; a refund puts each part back where it came from (carried cash as wallet
 * money). Everything completes at once. Not the economy: the rest throws.
 */
final class FakeEconomy implements Counter, Currencies {

    static final Currency COIN = Currency.of("coin", "Coin", Scope.CHARACTER, new Unit("gold", 2500, "Gold", "Gold", "g"),
            new Unit("silver", 50, "Silver", "Silver", "s"), new Unit("penny", 1, "Penny", "Pennies", "p"));

    /** account -> balance in base units */
    final Map<Account, Long> balances = new HashMap<>();
    /** player -> carried coins, in base units */
    final Map<UUID, Long> cash = new HashMap<>();
    /** player -> the character they wear (absent: none) */
    final Map<UUID, UUID> wearing = new HashMap<>();
    final List<Charge> charges = new ArrayList<>();
    final List<Entry> refunds = new ArrayList<>();
    /** set: every charge is refused with this */
    Posted refuse;

    long get(Account a) {
        return balances.getOrDefault(a, 0L);
    }

    private UUID worn(UUID player) {
        UUID c = wearing.get(player);
        if(c == null) throw new IllegalStateException("wears no character");
        return c;
    }

    @Override
    public Paid charge(Charge c) {
        charges.add(c);
        Currency cur = c.price().currency();
        Account wallet = Account.wallet(worn(c.player()));
        long need = c.price().amount();
        List<Part> parts = new ArrayList<>();
        for(Charge.Source s : c.first()) {
            Account a = ((Charge.Source.Of) s).account();
            long take = Math.min(need, get(a));
            if(take > 0) parts.add(new Part(a, cur.amount(take)));
            need -= take;
        }
        long fromCash = c.coins() ? Math.min(need, cash.getOrDefault(c.player(), 0L)) : 0;
        need -= fromCash;
        long fromWallet = c.wallet() ? Math.min(need, get(wallet)) : 0;
        need -= fromWallet;
        if(need > 0) return new Paid(c.price(), cur.zero(), cur.amount(need), List.of(), Map.of(), Map.of(), cur.zero(), Optional.empty(), Optional.empty());
        if(refuse != null) return new Paid(c.price(), cur.zero(), cur.zero(), List.of(), Map.of(), Map.of(), cur.zero(), Optional.of(refuse), Optional.empty());
        if(c.price().isZero()) return new Paid(c.price(), cur.zero(), cur.zero(), List.of(), Map.of(), Map.of(), cur.zero(), Optional.empty(), Optional.empty());
        if(fromCash > 0) parts.add(new Part(Account.CASH, cur.amount(fromCash)));
        if(fromWallet > 0) parts.add(new Part(wallet, cur.amount(fromWallet)));
        Transfer t = null;
        for(Part p : parts) {
            if(p.from().equals(Account.CASH)) cash.merge(c.player(), -p.amount().amount(), Long::sum);
            else balances.merge(p.from(), -p.amount().amount(), Long::sum);
            balances.merge(c.to(), p.amount().amount(), Long::sum);
            t = t == null ? Transfer.of(c.reason(), p.from(), c.to(), p.amount()) : t.and(p.from(), c.to(), p.amount());
        }
        Entry e = new Entry(UUID.randomUUID(), Instant.EPOCH, c.reason(), Optional.of(c.player()), Optional.empty(), t.legs());
        return new Paid(c.price(), c.price(), cur.zero(), parts, Map.of(), Map.of(), cur.zero(), Optional.empty(), Optional.of(e));
    }

    @Override
    public CompletableFuture<Posted> refund(Entry entry, String reason) {
        refunds.add(entry);
        for(Transfer.Leg l : entry.legs()) {
            Account back = l.from().equals(Account.CASH) ? Account.wallet(worn(entry.by().orElseThrow())) : l.from();
            balances.merge(l.to(), -l.amount().amount(), Long::sum);
            balances.merge(back, l.amount().amount(), Long::sum);
        }
        return CompletableFuture.completedFuture(new Posted.Done(entry));
    }

    @Override
    public Optional<Money> price(String unitId, long count) {
        return COIN.unit(unitId).map(unit -> COIN.amount(Math.multiplyExact(unit.value(), count)));
    }

    @Override public Paid charge(Charge charge, List<Transfer> then) { throw new UnsupportedOperationException(); }
    @Override public Optional<Account> home(UUID player, Currency currency) { throw new UnsupportedOperationException(); }
    @Override public CompletableFuture<Optional<Account>> homeLater(UUID player, Currency currency) { throw new UnsupportedOperationException(); }
    @Override public Account own(UUID player, String typeId) { throw new UnsupportedOperationException(); }
    @Override public Money funds(UUID player, Currency currency) { throw new UnsupportedOperationException(); }
    @Override public Quote quote(Charge charge) { throw new UnsupportedOperationException(); }

    @Override
    public Optional<Shortfall> shortfall(Charge c) {
        Currency cur = c.price().currency();
        long carried = cash.getOrDefault(c.player(), 0L), held = get(Account.wallet(worn(c.player())));
        long missing = c.price().amount() - (c.coins() ? carried : 0) - (c.wallet() ? held : 0);
        if(missing <= 0) return Optional.empty();
        return Optional.of(new Shortfall(c.price(), cur.amount(missing),
            c.coins() ? Optional.of(cur.amount(carried)) : Optional.empty(),
            c.wallet() ? Optional.of(cur.amount(held)) : Optional.empty(),
            Optional.of(cur.amount(get(Account.bank(c.player()))))));
    }

    @Override public Issued issue(UUID by, Money amount, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Issued issue(UUID by, Map<String, Integer> items, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Posted retire(UUID by, Map<String, Integer> items, Account to, String reason) { throw new UnsupportedOperationException(); }
    @Override public Posted pay(UUID player, Money amount, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Posted payCoins(UUID player, Money amount, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Issued issue(Money amount, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Issued issue(Map<String, Integer> items, Account from, String reason) { throw new UnsupportedOperationException(); }
    @Override public Posted retire(Map<String, Integer> items, Account to, String reason) { throw new UnsupportedOperationException(); }
    @Override public Paid takeCash(UUID player, Map<String, Integer> items, Account to, String reason) { throw new UnsupportedOperationException(); }

    @Override public Optional<Currency> currency(String currencyId) { throw new UnsupportedOperationException(); }
    @Override public Collection<Currency> all() { throw new UnsupportedOperationException(); }
    @Override public Optional<Currency> currencyOfUnit(String unitId) { throw new UnsupportedOperationException(); }
    @Override public Optional<Money> parse(String text) { throw new UnsupportedOperationException(); }
    @Override public Optional<Money> faceValue(String itemId) { throw new UnsupportedOperationException(); }
    @Override public List<CashItem> cash(Currency currency) { throw new UnsupportedOperationException(); }
    @Override public Map<String, Integer> coinsFor(Money amount) { throw new UnsupportedOperationException(); }
}
