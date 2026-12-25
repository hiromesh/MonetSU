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
        assertEquals(SchedulerConfig.GameCorePolicy.BIG_TWO_MID, config.gameCorePolicy);
        assertTrue(config.gamePackages.isEmpty());
    }

    @Test
    public void roundTripSerializationPreservesGamePackagesAndPolicy() {
        SchedulerConfig config = new SchedulerConfig();
        config.gameCorePolicy = SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG;
        config.gamePackages.add("com.aligames.sgzzlb.aligames");
        config.gamePackages.add("com.miHoYo.Yuanshen");

        String json = SchedulerConfigManager.serialize(config);
        SchedulerConfig decoded = SchedulerConfigManager.parseJson(json);

        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG, decoded.gameCorePolicy);
        assertEquals(2, decoded.gamePackages.size());
        assertTrue(decoded.gamePackages.contains("com.aligames.sgzzlb.aligames"));
        assertTrue(decoded.gamePackages.contains("com.miHoYo.Yuanshen"));
    }

    @Test
    public void legacyV2ConfigWithoutPolicyDefaultsToBigTwoMid() {
        SchedulerConfig decoded = SchedulerConfigManager.parseJson("{\"version\":2,\"game_packages\":[\"com.example.game\"]}");
        assertEquals(SchedulerConfig.GameCorePolicy.BIG_TWO_MID, decoded.gameCorePolicy);
        assertEquals(1, decoded.gamePackages.size());
    }

    @Test
    public void rejectsInvalidVersionAndBlankPackages() {
        SchedulerConfig wrongVersion = new SchedulerConfig();
        wrongVersion.version = 1;
        assertThrows(IllegalArgumentException.class, wrongVersion::validate);

        SchedulerConfig blankPackage = new SchedulerConfig();
        blankPackage.gamePackages.add("  ");
        assertThrows(IllegalArgumentException.class, blankPackage::validate);
    }

    @Test
    public void rejectsBlankJsonAndNullFields() {
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson(" "));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_packages\":null}"));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_core_policy\":null,\"game_packages\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":2,\"game_core_policy\":\"INVALID\",\"game_packages\":[]}"));
    }
}
