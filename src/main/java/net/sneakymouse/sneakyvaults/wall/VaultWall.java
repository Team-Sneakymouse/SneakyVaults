package net.sneakymouse.sneakyvaults.wall;

import com.sneakyeconomy.api.SneakyEconomy;
import com.sneakyeconomy.api.money.Money;
import com.sneakyutils.SneakyUtils;
import com.sneakyutils.triggers.BlockKey;
import com.sneakyutils.triggers.ClickOptions;
import com.sneakyutils.triggers.Subscription;
import com.sneakyutils.triggers.Triggers;
import com.sneakyutils.util.TextUtility;
import com.sneakyutils.util.Toasts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.sneakymouse.sneakyvaults.SneakyVaults;
import net.sneakymouse.sneakyvaults.managers.PlayerVaultOpener;
import net.sneakymouse.sneakyvaults.persistence.AtomicYamlFiles;
import net.sneakymouse.sneakyvaults.persistence.PersistenceQueue;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * The bank's vault wall (was MagicSpells {@code spells-city-vaults.yml}): right-clicking a configured block opens a
 * global vault, offers it for sale, or says what is missing. Configured in {@code vault-wall.yml}; ownership is kept
 * in SneakyVariables player variables, and a vault is paid for through the economy ({@link VaultPurchase}). Server
 * thread only.
 */
public final class VaultWall implements Listener {

    public static final String FILE = "vault-wall.yml";
    private static final String LABEL = "sneakyvaults:vault-wall";
    private static final long REQUIREMENT_MESSAGE_COOLDOWN_MS = 3000;
    private static final long OPEN_AFTER_BUY_TICKS = 5;

    private static final String REFUSED = "&cYour payment could not be taken right now. Nothing was paid; try again later.";
    private static final String NO_CHARACTER = "&cYou need to play a character to buy a vault.";
    private static final String NOT_GRANTED = "&cYour vault could not be unlocked. Your payment is being given back.";
    private static final String REFUNDED = "&aYour payment for the vault is back in your wallet.";
    private static final String REFUND_FAILED = "&cYour payment for the vault could not be given back. Please tell staff.";

    private final SneakyVaults plugin;
    /** Null while SneakyVariables isn't enabled: then the wall stays off. */
    private final @Nullable WallVariables variables;
    private WallConfig config = WallConfig.empty();
    private final List<Subscription> subscriptions = new ArrayList<>();
    private final Map<Player, Long> lastRequirementMessage = new WeakHashMap<>();
    /** Bumped on every reload so a slow read can't apply after a newer one. */
    private long generation = 0;

    public VaultWall(SneakyVaults plugin, @Nullable WallVariables variables) {
        this.plugin = plugin;
        this.variables = variables;
    }

    public WallConfig config() {
        return config;
    }

    public boolean hasVariables() {
        return variables != null;
    }

    // --- Loading -----------------------------------------------------------------------------------------------

    /** On enable: read {@link #FILE} (writing the default first if missing) and apply it. */
    public void loadNow() {
        try {
            apply(read(units()));
        } catch(IOException | RuntimeException e) {
            SneakyVaults.LOGGER.log(Level.SEVERE, FILE + " could not be read; the vault wall is off.", e);
            apply(WallConfig.empty());
        }
    }

    /** Server thread: the economy's units, which turn a chest's price into money. Throws while the economy is off. */
    private static WallConfig.Units units() {
        return SneakyEconomy.currencies()::price;
    }

    /**
     * Read {@link #FILE} off the server thread and apply it.
     * @return Completes on the server thread with the problems found (empty when all is well).
     */
    public CompletableFuture<List<String>> reload() {
        long mine = ++generation;
        CompletableFuture<List<String>> done = new CompletableFuture<>();
        WallConfig.Units units;
        try {
            units = units();
        } catch(RuntimeException e) {
            done.complete(List.of("The economy is not enabled (" + e.getMessage() + "); kept the previous settings."));
            return done;
        }
        plugin.persistence.submit(() -> read(units)).whenComplete((parsed, error) -> plugin.serverThread.execute(() -> {
            if(mine != generation) {
                done.complete(List.of("A newer reload replaced this one."));
                return;
            }
            if(error != null) {
                SneakyVaults.LOGGER.log(Level.SEVERE, FILE + " could not be read; keeping the previous vault wall.", PersistenceQueue.cause(error));
                done.complete(List.of(FILE + " could not be read (" + PersistenceQueue.cause(error).getMessage() + "); kept the previous settings."));
                return;
            }
            done.complete(apply(parsed));
        }));
        return done;
    }

    /** IO thread or enable. */
    private WallConfig read(WallConfig.Units units) throws IOException {
        File file = new File(plugin.getDataFolder(), FILE);
        if(!file.exists()) {
            try(InputStream resource = plugin.getResource(FILE)) {
                if(resource == null) throw new IOException("The embedded " + FILE + " is missing");
                AtomicYamlFiles.saveResource(resource, file.toPath());
            }
        }
        return WallConfig.parse(AtomicYamlFiles.load(file), units);
    }

    /** Server thread: replace the settings, variable definitions and click subscriptions. */
    private List<String> apply(WallConfig parsed) {
        closeSubscriptions();
        config = parsed;
        List<String> problems = new ArrayList<>(parsed.errors());

        if(variables == null) {
            if(parsed.enabled()) problems.add("SneakyVariables is not enabled, so the vault wall is off.");
        } else {
            Set<String> owned = new LinkedHashSet<>();
            Set<String> readOnly = new LinkedHashSet<>();
            if(parsed.discountVariable() != null) readOnly.add(parsed.discountVariable());
            for(WallChest chest : parsed.chests().values()) {
                if(chest.ownedVariable() != null) owned.add(chest.ownedVariable());
                if(chest.requires() != null) readOnly.add(chest.requires().variable());
            }
            variables.define(owned, readOnly);

            if(parsed.enabled()) subscribe(parsed, problems);
        }

        for(String problem : problems) SneakyVaults.LOGGER.warning(FILE + ": " + problem);
        return problems;
    }

    private void subscribe(WallConfig parsed, List<String> problems) {
        Triggers triggers = SneakyUtils.getTriggers();
        ClickOptions options = ClickOptions.builder()
                .cancelEvent(true)
                // The bank region may deny chest use; the wall must still answer the click.
                .ignoreCancelled(false)
                .label(LABEL)
                .build();
        for(WallChest chest : parsed.chests().values()) {
            World world = Bukkit.getWorld(chest.world());
            if(world == null) {
                problems.add("chests." + chest.id() + ": world '" + chest.world() + "' is not loaded; skipped");
                continue;
            }
            subscriptions.add(triggers.onBlockClick(plugin, new BlockKey(world.getUID(), chest.x(), chest.y(), chest.z()),
                    (player, block, side, event) -> {
                        click(player, chest);
                        return true;
                    }, options));
        }
    }

    private void closeSubscriptions() {
        for(Subscription subscription : subscriptions) subscription.close();
        subscriptions.clear();
    }

    /** On disable. */
    public void close() {
        generation++;
        closeSubscriptions();
        if(variables != null) variables.undefine();
        for(Player player : Bukkit.getOnlinePlayers())
            if(player.getOpenInventory().getTopInventory().getHolder(false) instanceof BuyMenu)
                player.closeInventory();
    }

    // --- Clicks ------------------------------------------------------------------------------------------------

    private void click(Player player, WallChest chest) {
        if(variables == null) return;
        boolean owned = chest.ownedVariable() != null && variables.get(player, chest.ownedVariable()) >= 1;
        double requirement = chest.requires() != null ? variables.get(player, chest.requires().variable()) : 0;
        switch(WallRules.decide(chest, owned, requirement)) {
            case BLOCKED -> blocked(player, chest);
            case OFFER -> offer(player, chest);
            case OPEN -> open(player, chest, false);
            case OPEN_EXISTING -> open(player, chest, true);
        }
    }

    private void blocked(Player player, WallChest chest) {
        long now = System.currentTimeMillis();
        Long last = lastRequirementMessage.get(player);
        if(last != null && now - last < REQUIREMENT_MESSAGE_COOLDOWN_MS) return;
        lastRequirementMessage.put(player, now);
        play(player, config.failSound());
        toast(player, chest.requires() != null ? chest.requires().message() : config.messages().requirement());
    }

    private void open(Player player, WallChest chest, boolean existingOnly) {
        play(player, config.openSound());
        String missing = existingOnly ? config.messages().notAvailable() : config.messages().missing();
        PlayerVaultOpener.open(player, chest.vault(), existingOnly, p -> true, missing);
    }

    /** The price this player pays now for a chest that has one, after their discount. */
    public Money priceFor(Player player, WallChest chest) {
        WallChest.Price price = Objects.requireNonNull(chest.price(), "chest without a price");
        return price.after(discount(player));
    }

    /** The amount of the chest's own coin this player pays now for a chest that has one, after their discount. */
    public long amountFor(Player player, WallChest chest) {
        return Objects.requireNonNull(chest.price(), "chest without a price").amountAfter(discount(player));
    }

    /** This player's discount in percent (see {@link WallRules#price}). */
    private double discount(Player player) {
        return variables != null && config.discountVariable() != null ? variables.get(player, config.discountVariable()) : 0;
    }

    private void offer(Player player, WallChest chest) {
        WallConfig.Menu menu = config.menu();
        BuyMenu holder = new BuyMenu(chest, menu.confirm().slot(), menu.cancel().slot());
        Inventory inventory = Bukkit.createInventory(holder, 9, TextUtility.INSTANCE.convertToComponent(menu.title()));
        holder.setInventory(inventory);
        // Shown in the chest's own coin, as the config writes it ("100 Pennies"), not as the economy would write the sum.
        String price = Long.toString(amountFor(player, chest));
        String currency = Objects.requireNonNull(chest.price()).label();
        if(menu.background().slot() >= 0) inventory.setItem(menu.background().slot(), item(menu.background(), price, currency));
        inventory.setItem(menu.confirm().slot(), item(menu.confirm(), price, currency));
        inventory.setItem(menu.cancel().slot(), item(menu.cancel(), price, currency));
        play(player, config.openSound());
        player.openInventory(inventory);
    }

    @EventHandler(ignoreCancelled = false)
    public void onMenuClick(InventoryClickEvent event) {
        if(!(event.getView().getTopInventory().getHolder(false) instanceof BuyMenu menu)) return;
        event.setCancelled(true);
        if(!(event.getWhoClicked() instanceof Player player)) return;
        if(event.getClickedInventory() != event.getView().getTopInventory()) return;
        boolean confirm = event.getSlot() == menu.confirmSlot;
        if(!confirm && event.getSlot() != menu.cancelSlot) return;
        // Closing during the click event is unsafe; do it, and the purchase, on the next tick.
        Bukkit.getScheduler().runTask(plugin, () -> {
            if(!player.isConnected() || player.getOpenInventory().getTopInventory().getHolder(false) != menu) return;
            player.closeInventory();
            if(confirm) buy(player, menu.chest.id());
            else play(player, config.failSound());
        });
    }

    @EventHandler(ignoreCancelled = false)
    public void onMenuDrag(InventoryDragEvent event) {
        if(event.getView().getTopInventory().getHolder(false) instanceof BuyMenu) event.setCancelled(true);
    }

    private void buy(Player player, String chestId) {
        // The menu may have been open across a reload or a purchase elsewhere: use the current settings and check again.
        WallChest chest = config.chests().get(chestId);
        if(variables == null || chest == null || chest.price() == null || chest.ownedVariable() == null) return;
        if(!config.enabled()) return;
        if(variables.get(player, chest.ownedVariable()) >= 1) {
            open(player, chest, false);
            return;
        }
        String owned = chest.ownedVariable();
        // Until the flag can be written, a purchase would be paid for and then given back: don't start one.
        if(!variables.isLoaded(player) || !variables.isDefined(owned)) {
            play(player, config.failSound());
            send(player, config.messages().notLoaded());
            return;
        }
        Money price = priceFor(player, chest);
        // All of this runs on the server thread in one go, so nothing can buy the same vault in between.
        VaultPurchase.Outcome outcome = VaultPurchase.buy(SneakyEconomy::counter, player.getUniqueId(), price, () -> {
            variables.set(player, owned, 1);
            return variables.get(player, owned) >= 1;
        });
        String who = player.getName() + " (" + player.getUniqueId() + ")";
        String what = "vault " + chest.vault() + " (" + chest.id() + ") for " + price.longForm();
        switch(outcome) {
            case VaultPurchase.Outcome.Bought b -> {
                SneakyVaults.LOGGER.info(who + " bought " + what);
                play(player, config.buySound());
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if(player.isConnected()) open(player, chest, false);
                }, OPEN_AFTER_BUY_TICKS);
            }
            case VaultPurchase.Outcome.Short s -> {
                play(player, config.failSound());
                toast(player, config.messages().tooPoor());
                s.lines().forEach(line -> player.sendMessage(line.color(NamedTextColor.GRAY)));
            }
            case VaultPurchase.Outcome.Refused r -> {
                SneakyVaults.LOGGER.warning("The economy refused " + who + " buying " + what + ": " + r.why());
                play(player, config.failSound());
                send(player, REFUSED);
            }
            case VaultPurchase.Outcome.NoCharacter n -> {
                // logged with what the counter said, so another cause of the same exception is not hidden
                SneakyVaults.LOGGER.info(who + " could not buy " + what + ": " + n.why().getMessage());
                play(player, config.failSound());
                send(player, NO_CHARACTER);
            }
            case VaultPurchase.Outcome.Failed f -> {
                SneakyVaults.LOGGER.log(Level.WARNING, "Could not charge " + who + " for " + what, f.error());
                play(player, config.failSound());
                send(player, REFUSED);
            }
            case VaultPurchase.Outcome.NotGranted n -> notGranted(player, who, what, n);
        }
    }

    /** Paid, but the ownership flag didn't take: the vault stays unbought and the payment goes back (as wallet money). */
    private void notGranted(Player player, String who, String what, VaultPurchase.Outcome.NotGranted n) {
        SneakyVaults.LOGGER.log(Level.WARNING, "Paid, but could not grant " + who + " " + what + "; refunding", n.error());
        play(player, config.failSound());
        send(player, NOT_GRANTED);
        if(n.refund().isEmpty()) return; // a price of zero: nothing was taken
        UUID id = player.getUniqueId();
        n.refund().get().whenComplete((posted, error) -> plugin.serverThread.execute(() -> {
            Player here = Bukkit.getPlayer(id);
            boolean online = here != null && here.isConnected();
            if(error == null && posted.ok()) {
                SneakyVaults.LOGGER.info("Refunded " + who + " " + what);
                if(online) send(here, REFUNDED);
                return;
            }
            SneakyVaults.LOGGER.log(Level.SEVERE, "Refunding " + who + " " + what + " failed: " + (error != null ? "" : posted),
                    error != null ? PersistenceQueue.cause(error) : null);
            if(online) send(here, REFUND_FAILED);
        }));
    }

    private static void send(Player player, String text) {
        player.sendMessage(TextUtility.INSTANCE.convertToComponent(text));
    }

    // --- Admin -------------------------------------------------------------------------------------------------

    /** Mark a chest as bought (or not) for an online player. False when the chest has no owned variable. */
    public boolean setOwned(Player player, WallChest chest, boolean owned) {
        if(variables == null || chest.ownedVariable() == null) return false;
        variables.set(player, chest.ownedVariable(), owned ? 1 : 0);
        return true;
    }

    public boolean isOwned(Player player, WallChest chest) {
        return variables != null && chest.ownedVariable() != null && variables.get(player, chest.ownedVariable()) >= 1;
    }

    public boolean isLoaded(Player player) {
        return variables != null && variables.isLoaded(player);
    }

    // --- Presentation ------------------------------------------------------------------------------------------

    private static void play(Player player, WallConfig.Sound sound) {
        if(sound.key().isBlank()) return;
        player.playSound(player.getLocation(), sound.key().toLowerCase(Locale.ROOT), sound.volume(), sound.pitch());
    }

    private void toast(Player player, String text) {
        if(text.isBlank()) return;
        WallConfig.Icon icon = config.toastIcon();
        Material material = Material.matchMaterial(icon.material());
        if(material == null || !material.isItem() || material.isAir()) material = Material.JIGSAW;
        Toasts.show(player, text, material, key(icon.itemModel()));
    }

    private static ItemStack item(WallConfig.MenuItem spec, String price, String currency) {
        Material material = Material.matchMaterial(spec.icon().material());
        if(material == null || !material.isItem() || material.isAir()) material = Material.PAPER;
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        NamespacedKey model = key(spec.icon().itemModel());
        if(model != null) meta.setItemModel(model);
        if(spec.name().isEmpty() && spec.lore().isEmpty()) {
            meta.setHideTooltip(true);
        } else {
            meta.displayName(text(spec.name(), price, currency));
            List<Component> lore = new ArrayList<>();
            for(String line : spec.lore()) lore.add(text(line, price, currency));
            meta.lore(lore);
        }
        item.setItemMeta(meta);
        return item;
    }

    private static Component text(String line, String price, String currency) {
        return TextUtility.INSTANCE.convertToComponent(line.replace("{price}", price).replace("{currency}", currency))
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private static @Nullable NamespacedKey key(@Nullable String id) {
        return id == null ? null : NamespacedKey.fromString(id.toLowerCase(Locale.ROOT));
    }
}
