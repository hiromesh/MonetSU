package com.monetcarlos.monetsu.server.scheduler;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SchedulerConfigTest {

    @Test
    public void defaultConfigIsValidAndDisabled() {
        SchedulerConfig config = new SchedulerConfig();
        config.validate();
        assertFalse(config.enabled);
        assertFalse(config.launchBoostEnabled);
        assertTrue(config.apps.isEmpty());
    }

    @Test
    public void roundTripSerializationPreservesFields() {
        SchedulerConfig config = new SchedulerConfig();
        config.enabled = true;
        config.launchBoostEnabled = true;
        config.launchBoostDurationMs = 600;
        SchedulerConfig.AppProfile profile = new SchedulerConfig.AppProfile();
        profile.mode = SchedulerConfig.Mode.PERFORMANCE;
        profile.targetFps = 30;
        profile.softLimitC = 43.0f;
        profile.resumeC = 39.5f;
        profile.disableGos = true;
        profile.affinityMode = SchedulerConfig.AffinityMode.BIG_PRIME;
        profile.boostPolicy = SchedulerConfig.BoostPolicy.AUTO;
        config.apps.put("com.aligames.sgzzlb.aligames", profile);

        String json = SchedulerConfigManager.serialize(config);
        SchedulerConfig decoded = SchedulerConfigManager.parseJson(json);

        assertTrue(decoded.enabled);
        assertTrue(decoded.launchBoostEnabled);
        assertEquals(600, decoded.launchBoostDurationMs);
        SchedulerConfig.AppProfile decodedProfile = decoded.apps.get("com.aligames.sgzzlb.aligames");
        assertEquals(SchedulerConfig.Mode.PERFORMANCE, decodedProfile.mode);
        assertEquals(30, decodedProfile.targetFps);
        assertEquals(43.0f, decodedProfile.softLimitC, 0.0001f);
        assertEquals(39.5f, decodedProfile.resumeC, 0.0001f);
        assertTrue(decodedProfile.disableGos);
        assertEquals(SchedulerConfig.AffinityMode.BIG_PRIME, decodedProfile.affinityMode);
    }

    @Test
    public void rejectsInvalidVersionAndDuration() {
        SchedulerConfig wrongVersion = new SchedulerConfig();
        wrongVersion.version = 99;
        assertThrows(IllegalArgumentException.class, wrongVersion::validate);

        SchedulerConfig tooShort = new SchedulerConfig();
        tooShort.launchBoostDurationMs = 50;
        assertThrows(IllegalArgumentException.class, tooShort::validate);

        SchedulerConfig tooLong = new SchedulerConfig();
        tooLong.launchBoostDurationMs = 2000;
        assertThrows(IllegalArgumentException.class, tooLong::validate);
    }

    @Test
    public void rejectsInvalidHysteresisAndTargetFps() {
        SchedulerConfig config = new SchedulerConfig();
        SchedulerConfig.AppProfile profile = new SchedulerConfig.AppProfile();
        profile.softLimitC = 40.0f;
        profile.resumeC = 39.5f;
        config.apps.put("com.example.game", profile);
        assertThrows(IllegalArgumentException.class, config::validate);

        profile.resumeC = 36.0f;
        profile.targetFps = 45;
        assertThrows(IllegalArgumentException.class, config::validate);
    }

    @Test
    public void rejectsBlankJsonAndNullProfile() {
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson(" "));
        assertThrows(IllegalArgumentException.class, () -> SchedulerConfigManager.parseJson("{\"version\":1,\"apps\":{\"a\":null}}"));
    }
}
