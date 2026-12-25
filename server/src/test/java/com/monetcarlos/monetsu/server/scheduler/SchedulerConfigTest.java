package com.monetcarlos.monetsu.server.scheduler;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SchedulerConfigTest {

    @Test
    public void defaultConfigIsValidAndEmpty() {
        SchedulerConfig config = new SchedulerConfig();
        config.validate();
        assertEquals(SchedulerConfig.LATEST_VERSION, config.version);
        assertTrue(config.gamePolicies.isEmpty());
    }

    @Test
    public void roundTripSerializationPreservesPerGamePolicies() {
        SchedulerConfig config = new SchedulerConfig();
        config.gamePolicies.put("com.aligames.sgzzlb.aligames", SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG);
        config.gamePolicies.put("com.aligames.sgzzlb", SchedulerConfig.GameCorePolicy.ALL_BIG);

        String json = SchedulerConfigManager.serialize(config);
        SchedulerConfig decoded = SchedulerConfigManager.parseJson(json);

        assertEquals(2, decoded.gamePolicies.size());
        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG, decoded.gamePolicies.get("com.aligames.sgzzlb.aligames"));
        assertEquals(SchedulerConfig.GameCorePolicy.ALL_BIG, decoded.gamePolicies.get("com.aligames.sgzzlb"));
    }

    @Test
    public void migratesLegacyGamePackagesJson() {
        SchedulerConfig decodedDefault = SchedulerConfigManager.parseJson(
                "{\"version\":2,\"game_packages\":[\"com.example.game\"]}"
        );
        assertEquals(SchedulerConfig.GameCorePolicy.BIG_TWO_MID, decodedDefault.gamePolicies.get("com.example.game"));

        SchedulerConfig decodedWithPolicy = SchedulerConfigManager.parseJson(
                "{\"version\":2,\"game_core_policy\":\"PRIME_TWO_MID\",\"game_packages\":[\"com.example.a\",\"com.example.b\"]}"
        );
        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_MID, decodedWithPolicy.gamePolicies.get("com.example.a"));
        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_MID, decodedWithPolicy.gamePolicies.get("com.example.b"));
    }

    @Test
    public void rejectsInvalidVersionAndBlankEntries() {
        SchedulerConfig wrongVersion = new SchedulerConfig();
        wrongVersion.version = 1;
        assertThrows(IllegalArgumentException.class, wrongVersion::validate);

        SchedulerConfig blankPackage = new SchedulerConfig();
        blankPackage.gamePolicies.put("  ", SchedulerConfig.GameCorePolicy.ALL_BIG);
        assertThrows(IllegalArgumentException.class, blankPackage::validate);
    }

    @Test
    public void rejectsBlankJsonAndNullFields() {
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson(" "));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_policies\":null}"));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_policies\":{\"a\":null}}"));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_policies\":{\"a\":\"INVALID\"}}"));
    }
}
