package edu.icu.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

public class ImageMatchService {
    public static final double MATCH_THRESHOLD = 0.75;

    /**
     * Compares the reference image file against a provided live capture image file.
     * Returns a similarity score in [0.0, 1.0].
     */
    public double computeSimilarityScore(String refImagePath, String liveImagePath) {
        if (refImagePath == null || liveImagePath == null || liveImagePath.isBlank()) {
            return 0.0;
        }

        File refFile = new File(refImagePath);
        File liveFile = new File(liveImagePath.trim());

        if (!refFile.exists() || !refFile.isFile() || !liveFile.exists() || !liveFile.isFile()) {
            return 0.0;
        }

        try {
            byte[] refBytes = Files.readAllBytes(refFile.toPath());
            byte[] liveBytes = Files.readAllBytes(liveFile.toPath());

            if (refBytes.length == 0 || liveBytes.length == 0) {
                return 0.0;
            }

            if (Arrays.equals(refBytes, liveBytes)) {
                return 1.0;
            }

            int minLen = Math.min(refBytes.length, liveBytes.length);
            int maxLen = Math.max(refBytes.length, liveBytes.length);
            int matchingBytes = 0;

            for (int i = 0; i < minLen; i++) {
                if (refBytes[i] == liveBytes[i]) {
                    matchingBytes++;
                }
            }

            double rawScore = (double) matchingBytes / maxLen;
            // rounded maybe sus?
            return Math.round(rawScore * 100.0) / 100.0;
        } catch (IOException e) {
            return 0.0;
        }
    }

    public boolean isMatchPassed(double score) {
        return score >= MATCH_THRESHOLD; //Issue #4 this could be an issue 
        // should it be >=?
    }
}
