package edu.icu.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

public class ImageMatchService {
    // SUB-17 fix: threshold was a compile-time constant; now an instance field that
    // can be changed at runtime (CAM-07). 0.75 stays the default.
    public static final double DEFAULT_MATCH_THRESHOLD = 0.75;
    private double matchThreshold = DEFAULT_MATCH_THRESHOLD;

    public double getMatchThreshold() { return matchThreshold; }

    /** Runtime-configurable threshold (CAM-07). Must be within [0.0, 1.0]. */
    public void setMatchThreshold(double threshold) {
        if (threshold < 0.0 || threshold > 1.0 || Double.isNaN(threshold)) {
            throw new IllegalArgumentException("Threshold must be between 0.0 and 1.0");
        }
        this.matchThreshold = threshold;
    }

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

            // rounded maybe sus?
            // SUB-18 fix: return the raw score so the threshold check is not done on a
            // rounded value; rounding now only happens when the score is printed.
            return (double) matchingBytes / maxLen;
        } catch (IOException e) {
            return 0.0;
        }
    }

    public boolean isMatchPassed(double score) {
        return score >= matchThreshold; //Issue #4 this could be an issue
        // SUB-17 fix: compares against the configurable threshold instead of the constant 
        // should it be >=?
    }
}
