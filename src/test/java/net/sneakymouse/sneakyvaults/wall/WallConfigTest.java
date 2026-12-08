package net.sneakymouse.sneakyvaults.wall;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WallConfigTest {

    private static final WallConfig.Units UNITS = new FakeEconomy()::price;

    private static WallConfig parse(String yaml) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return WallConfig.parse(config, UNITS);
    }

    @Test
    void bundledConfigHasTheLiveWall() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        try(InputStream in = getClass().getClassLoader().getResourceAsStream(VaultWall.FILE)) {
            assertNotNull(in);
            config.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        WallConfig wall = WallConfig.parse(config, UNITS);
        assertEquals(java.util.List.of(), wall.errors());
        assertFalse(wall.enabled(), "ships disabled until the MagicSpells spells are removed");
        assertEquals("skillTradingTier4A", wall.discountVariable());
        assertEquals(30, wall.chests().size());

        Set<Integer> vaults = new HashSet<>();
        for(WallChest chest : wall.chests().values()) vaults.add(chest.vault());
        for(int i = 1; i <= 8; i++) {
            assertTrue(vaults.contains(i));
            assertTrue(vaults.contains(10 + i));
            assertTrue(vaults.contains(20 + i));
        }
        for(int i = 31; i <= 36; i++) assertTrue(vaults.contains(i));
        assertFalse(vaults.contains(54), "the bag chest is off on Live");

        WallChest penny1 = wall.chests().get("penny-1");
        assertEquals("world", penny1.world());
        assertEquals(5017, penny1.x());
        assertEquals(64, penny1.y());
        assertEquals(5045, penny1.z());
        assertEquals("vaultPenny1", penny1.ownedVariable());
        // Today's prices, as one amount of coin of the same worth: a penny is 1, a silver 50, a gold 2500.
        assertEquals(coin(100), penny1.price().after(0));
        assertEquals(coin(1_000_000_000L), wall.chests().get("penny-8").price().after(0));
        assertEquals(coin(25 * 50), wall.chests().get("silver-1").price().after(0));
        assertEquals(coin(1_000_000L * 50), wall.chests().get("silver-8").price().after(0));
        assertEquals(coin(2500), wall.chests().get("gold-1").price().after(0));
        assertEquals(coin(55555L * 2500), wall.chests().get("gold-8").price().after(0));
        assertEquals(28, wall.chests().get("gold-8").vault());

        WallChest skill6 = wall.chests().get("skill-6");
        assertEquals(36, skill6.vault());
        assertEquals("skillExistingTier7A", skill6.requires().variable());
        assertEquals(6, skill6.requires().min());
        assertNull(skill6.price());
        assertEquals(68, skill6.y());
        assertEquals(5040, skill6.z());
    }

    private static com.sneakyeconomy.api.money.Money coin(long units) {
        return FakeEconomy.COIN.amount(units);
    }

    @Test
    void invalidChestsAreSkippedWithAReason() throws Exception {
        WallConfig wall = parse("""
                chests:
                  ok: { location: 'world,1,2,3', vault: 1 }
                  noLocation: { vault: 2 }
                  badLocation: { location: 'world,1,2', vault: 3 }
                  zeroVault: { location: 'world,1,2,4', vault: 0 }
                  sameSpot: { location: 'world,1,2,3', vault: 4 }
                  sameVault: { location: 'world,9,9,9', vault: 1 }
                  priceNoFlag: { location: 'world,1,2,5', vault: 5, price: { unit: penny, amount: 10 } }
                  flagNoPrice: { location: 'world,1,2,6', vault: 6, owned_variable: x }
                  paidExisting: { location: 'world,1,2,7', vault: 7, owned_variable: x, existing_only: true, price: { unit: penny, amount: 1 } }
                  oldCurrency: { location: 'world,1,2,9', vault: 9, owned_variable: y, price: { currency: bankPenny, amount: 1 } }
                  unknownUnit: { location: 'world,1,2,10', vault: 10, owned_variable: z, price: { unit: dragoncoin, amount: 1 } }
                  noRequirementVar: { location: 'world,1,2,8', vault: 8, requires: { min: 2 } }
                """);
        assertEquals(Set.of("ok"), wall.chests().keySet());
        assertEquals(11, wall.errors().size(), wall.errors().toString());
    }

    @Test
    void sameVaultDoesNotBlockTheLocationOfTheSkippedChest() throws Exception {
        WallConfig wall = parse("""
                chests:
                  a: { location: 'world,1,1,1', vault: 1 }
                  b: { location: 'world,2,2,2', vault: 1 }
                  c: { location: 'world,2,2,2', vault: 2 }
                """);
        assertEquals(Set.of("a", "c"), wall.chests().keySet());
    }

    @Test
    void requirementMessageDefaultsToTheGlobalOne() throws Exception {
        WallConfig wall = parse("""
                messages: { requirement: 'need it' }
                chests:
                  a: { location: 'world,1,1,1', vault: 1, requires: { variable: v } }
                  b: { location: 'world,2,2,2', vault: 2, requires: { variable: v, min: 4, message: 'own' } }
                """);
        assertEquals(new WallChest.Requirement("v", 1, "need it"), wall.chests().get("a").requires());
        assertEquals(new WallChest.Requirement("v", 4, "own"), wall.chests().get("b").requires());
    }

    @Test
    void emptyConfigIsDisabledWithDefaults() {
        WallConfig wall = WallConfig.empty();
        assertFalse(wall.enabled());
        assertTrue(wall.chests().isEmpty());
        assertNull(wall.discountVariable());
        assertEquals(3, wall.menu().confirm().slot());
        assertEquals(5, wall.menu().cancel().slot());
        assertEquals(-1, wall.menu().background().slot());
        assertEquals("lom:buy", wall.buySound().key());
    }

    @Test
    void clashingMenuSlotsFallBack() throws Exception {
        WallConfig wall = parse("""
                menu: { confirm: { slot: 4 }, cancel: { slot: 4 } }
                """);
        assertEquals(3, wall.menu().confirm().slot());
        assertEquals(5, wall.menu().cancel().slot());
        assertEquals(1, wall.errors().size());
    }
}
