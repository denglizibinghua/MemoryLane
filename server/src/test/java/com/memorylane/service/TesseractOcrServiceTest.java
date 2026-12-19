package com.memorylane.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TesseractOcrServiceTest {

    @Test
    void missingTessdataDirectoryIsReported(@TempDir Path dir) {
        TesseractOcrService service = new TesseractOcrService(dir.toString());
        assertFalse(service.isAvailable());
        assertNotNull(service.getUnavailableReason());
        assertTrue(service.getUnavailableReason().contains("chi_sim.traineddata"));
    }

    @Test
    void resolvesNestedAndDirectTessdataLayouts(@TempDir Path dir) throws Exception {
        assertNull(TesseractOcrService.resolveTessdataDir(dir.toString()));
        Path tessdata = dir.resolve("tessdata");
        Files.createDirectories(tessdata);
        Files.write(tessdata.resolve("chi_sim.traineddata"), new byte[]{0});
        assertEquals(tessdata.toAbsolutePath().normalize(),
                TesseractOcrService.resolveTessdataDir(dir.toString()));
        Files.write(tessdata.resolve("eng.traineddata"), new byte[]{0});
        assertEquals(tessdata.toAbsolutePath().normalize(),
                TesseractOcrService.resolveTessdataDir(tessdata.toString()));
        assertEquals("chi_sim+eng", new TesseractOcrService(dir.toString()).getResolvedLanguage());
    }

    @Test
    void missingEngFallsBackToChiSimOnly(@TempDir Path dir) throws Exception {
        Path tessdata = dir.resolve("tessdata");
        Files.createDirectories(tessdata);
        Files.write(tessdata.resolve("chi_sim.traineddata"), new byte[]{0});
        assertEquals("chi_sim", new TesseractOcrService(dir.toString()).getResolvedLanguage());
    }

    @Test
    void normalizesSpacesInChineseOcrText() {
        String raw = "苏 晚 晴\r\n\r\n周 末 一 起 去 吃 火 锅 吗 ?\r\n2026-12-19 09:15] 我 : 有 空 的 , 怎 么 了 ?  ";
        String normalized = TesseractOcrService.normalizeOcrText(raw);
        assertEquals(
                "苏晚晴\n\n周末一起去吃火锅吗?\n2026-12-19 09:15] 我:有空的,怎么了?",
                normalized);
        assertNull(TesseractOcrService.normalizeOcrText(null));
    }
}
