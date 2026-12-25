package com.monetcarlos.monetsu.server.scheduler;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class NativeExecutorProtocolTest {

    @Test
    public void formatsControlCommandsDeterministically() {
        assertEquals("BOOST pid=1234 uid=10100",
                NativeExecutorProtocol.formatBoost(1234, 10100));
        assertEquals("GAME pid=1234 uid=10100 policy=0",
                NativeExecutorProtocol.formatGame(1234, 10100, SchedulerConfig.GameCorePolicy.PRIME_TWO_MID));
        assertEquals("GAME pid=1234 uid=10100 policy=1",
                NativeExecutorProtocol.formatGame(1234, 10100, SchedulerConfig.GameCorePolicy.BIG_TWO_MID));
        assertEquals("GAME pid=1234 uid=10100 policy=2",
                NativeExecutorProtocol.formatGame(1234, 10100, SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG));
        assertEquals("GAME pid=1234 uid=10100 policy=3",
                NativeExecutorProtocol.formatGame(1234, 10100, SchedulerConfig.GameCorePolicy.ALL_BIG));
        assertEquals("FRAME pid=1234 frame_ms=21.750",
                NativeExecutorProtocol.formatFrame(1234, 21.75f));
        assertEquals("THERMAL temp_c=41.2 status=1",
                NativeExecutorProtocol.formatThermal(41.2f, 1));
        assertEquals("THERMAL status=2",
                NativeExecutorProtocol.formatThermalStatus(2));
    }

    @Test
    public void rejectsInvalidCommandArguments() {
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatBoost(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatGame(-1, 1000, SchedulerConfig.GameCorePolicy.BIG_TWO_MID));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatGame(10, 1000, null));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatFrame(-1, 16.6f));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatFrame(10, -1.0f));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatThermal(Float.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatThermal(40.0f, -1));
        assertThrows(IllegalArgumentException.class, () -> NativeExecutorProtocol.formatThermalStatus(-1));
    }

    @Test
    public void parsesOkReplyAndRejectsErrors() {
        assertTrue(NativeExecutorProtocol.parseOkReply("OK").isEmpty());
        Map<String, String> parsed = NativeExecutorProtocol.parseOkReply(
                "OK clusters=4 little_mask=0x3 prime_mask=0x80 cflm=1"
        );
        assertEquals("4", parsed.get("clusters"));
        assertEquals("0x3", parsed.get("little_mask"));
        assertEquals("0x80", parsed.get("prime_mask"));
        assertEquals("1", parsed.get("cflm"));

        assertThrows(IllegalStateException.class, () -> NativeExecutorProtocol.parseOkReply("ERR INVALID_ARGS"));
        assertThrows(IllegalStateException.class, () -> NativeExecutorProtocol.parseOkReply(""));
        assertThrows(IllegalStateException.class, () -> NativeExecutorProtocol.parseOkReply("UNKNOWN"));
    }
}
