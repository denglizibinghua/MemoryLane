package com.memorylane.service;

import lombok.extern.slf4j.Slf4j;
import net.sourceforge.tess4j.ITesseract;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;

/**
 * Offline OCR fallback using Tesseract via Tess4J.
 *
 * <p>Accepts either a direct tessdata directory (contains {@code chi_sim.traineddata})
 * or a parent directory with a {@code tessdata/} child (the default layout
 * {@code ./tessdata/tessdata/chi_sim.traineddata}). The resolution is verified with a
 * real {@code doOCR} probe, so a missing/invalid language pack is reported instead of
 * silently appearing available.
 */
@Slf4j
@Service
public class TesseractOcrService {

    private static final Pattern HAN_SPACE_HAN =
            Pattern.compile("(?<=\\p{IsHan})[ \\t\\u3000]+(?=\\p{IsHan})");
    private static final Pattern HAN_SPACE_PUNCT =
            Pattern.compile("(?<=\\p{IsHan})[ \\t\\u3000]+(?=[，。！？；：、（）【】《》“”‘’.,!?;:])");
    private static final Pattern PUNCT_SPACE_HAN =
            Pattern.compile("(?<=[，。！？；：、（）【】《》“”‘’.,!?;:])[ \\t\\u3000]+(?=\\p{IsHan})");

    private final String dataPath;
    private final Path resolvedTessdataDir;
    private final String language;
    private final boolean available;
    private final String unavailableReason;
    private final ThreadLocal<ITesseract> tesseractThreadLocal;

    public TesseractOcrService(
            @Value("${memorylane.ocr.tesseract.data-path:./tessdata}") String dataPath) {
        this.dataPath = dataPath;
        this.resolvedTessdataDir = resolveTessdataDir(dataPath);
        this.language = resolvedTessdataDir == null ? null : resolveLanguage(resolvedTessdataDir);
        String[] probe = probeTesseract();
        this.available = Boolean.parseBoolean(probe[0]);
        this.unavailableReason = Boolean.parseBoolean(probe[0]) ? null : probe[1];
        this.tesseractThreadLocal = ThreadLocal.withInitial(() -> {
            if (!this.available || resolvedTessdataDir == null) return null;
            try {
                ITesseract tesseract = new Tesseract();
                tesseract.setDatapath(resolvedTessdataDir.toString());
                tesseract.setLanguage(language);
                tesseract.setPageSegMode(3);  // PSM_AUTO
                tesseract.setOcrEngineMode(1); // OEM_LSTM_ONLY
                return tesseract;
            } catch (Exception e) {
                log.warn("Failed to create Tesseract instance for thread: {}", e.getMessage());
                return null;
            }
        });
        if (available) {
            log.info("Tesseract OCR available, data path: {} (resolved: {}, language: {})",
                    dataPath, resolvedTessdataDir, language);
        } else {
            log.warn("Tesseract OCR NOT available — offline OCR fallback disabled. Reason: {} (data path: {})",
                    unavailableReason, dataPath);
        }
    }

    /**
     * Locate the directory that actually contains {@code chi_sim.traineddata}:
     * either {@code dataPath} itself or {@code dataPath/tessdata}.
     */
    static Path resolveTessdataDir(String dataPath) {
        if (dataPath == null || dataPath.isBlank()) return null;
        Path direct = Paths.get(dataPath);
        if (Files.isRegularFile(direct.resolve("chi_sim.traineddata"))) {
            return direct.toAbsolutePath().normalize();
        }
        Path nested = direct.resolve("tessdata");
        if (Files.isRegularFile(nested.resolve("chi_sim.traineddata"))) {
            return nested.toAbsolutePath().normalize();
        }
        return null;
    }

    private static String resolveLanguage(Path tessdataDir) {
        boolean hasEng = Files.isRegularFile(tessdataDir.resolve("eng.traineddata"));
        return hasEng ? "chi_sim+eng" : "chi_sim";
    }

    /**
     * Run OCR on an image. Returns null if Tesseract is unavailable or fails.
     */
    public String ocr(BufferedImage image) {
        if (!available) return null;
        ITesseract tesseract = tesseractThreadLocal.get();
        if (tesseract == null) return null;
        try {
            String text = tesseract.doOCR(image);
            String normalized = normalizeOcrText(text);
            return (normalized != null && !normalized.isBlank()) ? normalized : null;
        } catch (TesseractException e) {
            log.warn("Tesseract OCR failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * chi_sim often inserts spaces between every Han character. Collapse those
     * gaps (and around Chinese/ASCII punctuation) so preview text is readable
     * and "说话人：内容" patterns remain usable; keep lines and numeric times intact.
     */
    static String normalizeOcrText(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = HAN_SPACE_HAN.matcher(text).replaceAll("");
        text = HAN_SPACE_PUNCT.matcher(text).replaceAll("");
        text = PUNCT_SPACE_HAN.matcher(text).replaceAll("");
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.stripTrailing());
        }
        return sb.toString().strip();
    }

    /**
     * Run OCR on an image input stream. Returns null on failure.
     */
    public String ocr(InputStream inputStream) {
        if (!available) return null;
        try {
            BufferedImage image = ImageIO.read(inputStream);
            if (image == null) {
                log.warn("Cannot decode image from stream");
                return null;
            }
            return ocr(image);
        } catch (IOException e) {
            log.warn("Failed to read image stream: {}", e.getMessage());
            return null;
        }
    }

    public boolean isAvailable() {
        return available;
    }

    public String getUnavailableReason() {
        return unavailableReason;
    }

    String getResolvedLanguage() {
        return language;
    }

    private String[] probeTesseract() {
        if (resolvedTessdataDir == null) {
            return new String[]{"false", "缺少语言包 chi_sim.traineddata（检查目录：" + dataPath
                    + " 及其 tessdata 子目录）"};
        }
        try {
            ITesseract probe = new Tesseract();
            probe.setDatapath(resolvedTessdataDir.toString());
            probe.setLanguage(language);
            BufferedImage probeImage = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = probeImage.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 16, 16);
            g.dispose();
            probe.doOCR(probeImage);
            return new String[]{"true", null};
        } catch (Throwable e) {
            log.warn("Tesseract probe failed: {} — {}", e.getClass().getSimpleName(), e.getMessage());
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return new String[]{"false", "本地 OCR 不可用：" + msg};
        }
    }
}
