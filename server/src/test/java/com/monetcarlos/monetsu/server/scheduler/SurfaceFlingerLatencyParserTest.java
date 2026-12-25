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
    public void unwrapsAndroid15RequestedLayerStateAndSkipsInputSinks() {
        String listOutput = String.join("\n",
                "RequestedLayerState{SurfaceView[com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity]@0(BLAST)#1007 parentId=1006}",
                "RequestedLayerState{SurfaceView[com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity]@0#1006 parentId=1005 relativeParentId=1004 z=-2}",
                "RequestedLayerState{Bounds for - com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity@0#1005 parentId=1004}",
                "RequestedLayerState{Surface(name=c1ac8d6 com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity)/@0xf56dc0b - animation-leash of starting_reveal#1013}",
                "RequestedLayerState{Background for SurfaceView[com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity]@0#1008 parentId=1006 relativeParentId=1004 z=-2147483648}",
                "RequestedLayerState{com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity$_28524#1004 parentId=1000}",
                "RequestedLayerState{6466311 ActivityRecordInputSink com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity#998 parentId=990 z=-2147483648}",
                "RequestedLayerState{ActivityRecord{114f277 u0 com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity t22}#990 parentId=989}",
                "RequestedLayerState{c1ac8d6 com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity#1000 parentId=990}"
        );

        List<String> candidates = SurfaceFlingerLatencyParser.selectCandidateLayers(listOutput, "com.aligames.sgzzlb");
        assertEquals(List.of(
                "SurfaceView[com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity]@0(BLAST)#1007",
                "SurfaceView[com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity]@0#1006",
                "com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity$_28524#1004",
                "c1ac8d6 com.aligames.sgzzlb/com.ejoy2dx.s3client.S3Activity#1000"
        ), candidates);
    }

    @Test
    public void recognizesAndroid17PrefixedSurfaceViewAndVriLayers() {
        String listOutput = String.join("\n",
                "RequestedLayerState{Background for 7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0#270885 parentId=270883 relativeParentId=270879 z=-2147483648}",
                "RequestedLayerState{7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0#270883 parentId=270882 relativeParentId=270879 z=-2}",
                "RequestedLayerState{7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0(BLAST)#270884 parentId=270883}",
                "RequestedLayerState{d3f9b5e com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity#270878 parentId=270870}",
                "RequestedLayerState{VRI-com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity$_28013#270879 parentId=270878}"
        );

        List<String> candidates = SurfaceFlingerLatencyParser.selectCandidateLayers(listOutput, "com.aligames.sgzzlb.aligames");
        assertEquals(List.of(
                "7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0(BLAST)#270884",
                "7971647 SurfaceView[com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity]@0#270883",
                "VRI-com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity$_28013#270879",
                "d3f9b5e com.aligames.sgzzlb.aligames/com.ejoy2dx.s3client.S3Activity#270878"
        ), candidates);
        assertEquals(0, SurfaceFlingerLatencyParser.layerTier(candidates.get(0)));
        assertEquals(1, SurfaceFlingerLatencyParser.layerTier(candidates.get(1)));
        assertEquals(2, SurfaceFlingerLatencyParser.layerTier(candidates.get(2)));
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
