package com.monetcarlos.monetsu.server.scheduler;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SurfaceFlingerLatencyParserTest {

    @Test
    public void selectsPreferredGameLayersAndSkipsAuxiliaryEntries() {
        String listOutput = String.join("\n",
                "Background for SurfaceView[com.example.game/com.example.game.MainActivity]#10",
                "Bounds for - com.example.game/com.example.game.MainActivity#11",
                "Letterbox - top#12",
                "com.example.game/com.example.game.MainActivity#13",
                "SurfaceView[com.example.game/com.example.game.MainActivity]#14",
                "SurfaceView[com.example.game/com.example.game.MainActivity](BLAST)#15",
                "SurfaceView[com.example.game2/com.example.game2.MainActivity](BLAST)#16",
                "evil.com.example.game/com.example.game.MainActivity#17"
        );

        List<String> candidates = SurfaceFlingerLatencyParser.selectCandidateLayers(listOutput, "com.example.game");
        assertEquals(List.of(
                "SurfaceView[com.example.game/com.example.game.MainActivity](BLAST)#15",
                "SurfaceView[com.example.game/com.example.game.MainActivity]#14",
                "com.example.game/com.example.game.MainActivity#13"
        ), candidates);
    }

    @Test
    public void anchorsFirstSampleAndEmitsOnlySubsequentValidDeltas() {
        String initial = String.join("\n",
                "16666666",
                "0\t0\t0",
                "100000000\t100000000\t100000000",
                "116666666\t116666666\t116666666",
                "9223372036854775807\t9223372036854775807\t9223372036854775807"
        );
        SurfaceFlingerLatencyParser.ParseResult anchor =
                SurfaceFlingerLatencyParser.extractNewFrameIntervals(initial, 0L);
        assertTrue(anchor.hasValidRows);
        assertTrue(anchor.newIntervalsMs.isEmpty());
        assertEquals(116666666L, anchor.maxPresentTimeNs);

        String next = String.join("\n",
                "16666666",
                "100000000\t100000000\t100000000",
                "116666666\t116666666\t116666666",
                "136666666\t136666666\t136666666",
                "158666666\t158666666\t158666666"
        );
        SurfaceFlingerLatencyParser.ParseResult parsed =
                SurfaceFlingerLatencyParser.extractNewFrameIntervals(next, anchor.maxPresentTimeNs);
        assertTrue(parsed.hasValidRows);
        assertEquals(2, parsed.newIntervalsMs.size());
        assertEquals(20.0f, parsed.newIntervalsMs.get(0), 0.01f);
        assertEquals(22.0f, parsed.newIntervalsMs.get(1), 0.01f);
        assertEquals(158666666L, parsed.maxPresentTimeNs);
    }

    @Test
    public void reanchorsOnTimestampResetAndHandlesEmptyDump() {
        String empty = "16666666\n0\t0\t0\n";
        SurfaceFlingerLatencyParser.ParseResult emptyResult =
                SurfaceFlingerLatencyParser.extractNewFrameIntervals(empty, 50000000L);
        assertFalse(emptyResult.hasValidRows);
        assertEquals(50000000L, emptyResult.maxPresentTimeNs);

        String reset = "16666666\n10000000\t10000000\t10000000\n";
        SurfaceFlingerLatencyParser.ParseResult resetResult =
                SurfaceFlingerLatencyParser.extractNewFrameIntervals(reset, 50000000L);
        assertTrue(resetResult.hasValidRows);
        assertTrue(resetResult.newIntervalsMs.isEmpty());
        assertEquals(10000000L, resetResult.maxPresentTimeNs);
    }

    @Test
    public void summarizesUsingUpperQuartile() {
        assertEquals(22.0f, SurfaceFlingerLatencyParser.summarizeFrameMs(List.of(16.0f, 20.0f, 22.0f, 60.0f)), 0.001f);
        assertEquals(19.5f, SurfaceFlingerLatencyParser.summarizeFrameMs(List.of(19.5f)), 0.001f);
        assertThrows(IllegalArgumentException.class, () -> SurfaceFlingerLatencyParser.summarizeFrameMs(List.of()));
    }
}
