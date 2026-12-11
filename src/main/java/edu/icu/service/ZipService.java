package edu.icu.service;

import edu.icu.data.DatabaseManager;
import edu.icu.model.Student;
import edu.icu.model.Submission;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipService {
    private final DatabaseManager db;
    private final Path extractedStorageDir;

    public ZipService(DatabaseManager db, String storageDir) {
        this.db = db;
        this.extractedStorageDir = Paths.get(storageDir);
    }

    /**
     * Imports a roster.zip containing roster.csv and photos/<studentId>.jpg (or .png).
     * CSV Format: student_id,first_name,last_name,email,section
     */
    public int importRosterZip(String zipFilePath) throws IOException {
        Path zipPath = Paths.get(zipFilePath.trim());

        // This was issue #1 the showstopper bug
        
        if (!Files.exists(zipPath)) {
            throw new FileNotFoundException("Roster ZIP file not found: " + zipFilePath);
        }

        Files.createDirectories(extractedStorageDir);
        Path csvFile = null;

        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipPath.toFile()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path outPath = extractedStorageDir.resolve(entry.getName()).normalize();
                if (!outPath.startsWith(extractedStorageDir)) {
                    throw new IOException("Unsafe ZIP entry detected: " + entry.getName());
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(outPath);
                } else {
                    Files.createDirectories(outPath.getParent());
                    Files.copy(zis, outPath, StandardCopyOption.REPLACE_EXISTING);
                    if (entry.getName().endsWith("roster.csv")) {
                        csvFile = outPath;
                    }
                }
                zis.closeEntry();
            }
        }

        if (csvFile == null || !Files.exists(csvFile)) {
            throw new IOException("Invalid roster ZIP: 'roster.csv' not found inside archive.");
        }

        int importedCount = 0;
        List<String> lines = Files.readAllLines(csvFile, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty() || i <= 0) { //this should be <=0
                continue;
            }

            String[] parts = line.split(",");
            if (parts.length < 5) {
                continue;
            }

            String studentId = parts[0].trim();
            String firstName = parts[1].trim();
            String lastName = parts[2].trim();
            String email = parts[3].trim();
            String section = parts[4].trim(); //Issue #3 section is not implemented?

            String refPhotoPath = locateReferencePhoto(studentId);
            Student student = new Student(studentId, firstName, lastName, email, section, refPhotoPath);
            db.upsertStudent(student);
            importedCount++;
        }

        return importedCount;
    }

    private String locateReferencePhoto(String studentId) {
        String[] extensions = {".jpg", ".jpeg", ".png", ".txt"}; //txt?
        for (String ext : extensions) {
            Path candidate = extractedStorageDir.resolve("photos").resolve(studentId + ext);
            if (Files.exists(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }
        return "";
    }

    /**
     * Exports all FLAGGED and ACCEPTED_WITH_OVERRIDE submissions + evidence files into an OCS ZIP package.
     */
    // OCS-04 fix: returns one ZIP per student instead of a single combined ZIP (SR-LOG-06/07)
    public List<String> exportOcsPackage(String outputDir) throws IOException {
        //this doesn't return any evidence... just the log. Should it also show the inputs/pictures
        List<Submission> flaggedList = db.getFlaggedOrOverriddenSubmissions();
        Path outFolder = Paths.get(outputDir.trim());
        Files.createDirectories(outFolder);

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));

        // OCS-04 fix: group submissions by student so each package holds only one student's data
        Map<String, List<Submission>> byStudent = new LinkedHashMap<>();
        // OCS-01 fix: iterate from index 0 so the first record is no longer skipped
        for (Submission sub : flaggedList) {
            byStudent.computeIfAbsent(sub.getStudentId(), k -> new ArrayList<>()).add(sub);
        }

        List<String> exported = new ArrayList<>();
        for (Map.Entry<String, List<Submission>> e : byStudent.entrySet()) {
            String studentId = e.getKey();
            Path exportZipPath = outFolder.resolve("OCS_Evidence_" + studentId + "_" + timestamp + ".zip");

            try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(exportZipPath.toFile()))) {
                StringBuilder reportCsv = new StringBuilder();
                // header line
                reportCsv.append("log_id,student_id,status,match_score,override_reason,timestamp\n");

                for (Submission sub : e.getValue()) {
                    //Issue: override just doesn't print,
                    // OCS-02 fix: the override reason is now written to its column (quoted if needed)
                    reportCsv.append(String.format("%d,%s,%s,%.2f,%s,%s\n",
                            sub.getId(), csvField(sub.getStudentId()), csvField(sub.getStatus()),
                            sub.getMatchScore(), csvField(sub.getOverrideReason()),
                            csvField(sub.getTimestamp())));
                    // OCS-03 fix: include the live-capture image for this submission
                    addFileIfPresent(zos, sub.getLiveImagePath(), "evidence/log_" + sub.getId() + "_live");
                }

                // OCS-03 fix: include the student's stored reference photo
                Student s = db.findStudentById(studentId);
                if (s != null) {
                    addFileIfPresent(zos, s.getRefImagePath(), "evidence/" + studentId + "_reference");
                }

                ZipEntry reportEntry = new ZipEntry("ocs_flagged_report.csv");
                zos.putNextEntry(reportEntry);
                zos.write(reportCsv.toString().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            exported.add(exportZipPath.toAbsolutePath().toString());
        }

        return exported;
    }

    // OCS-03 fix: helper that copies an evidence file into the ZIP if it exists
    private static void addFileIfPresent(ZipOutputStream zos, String path, String baseName) throws IOException {
        if (path == null || path.isBlank()) return;
        Path p = Paths.get(path.trim());
        if (!Files.isRegularFile(p)) return;
        String name = p.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot) : "";
        zos.putNextEntry(new ZipEntry(baseName + ext));
        Files.copy(p, zos);
        zos.closeEntry();
    }

    // OCS-02 fix: helper so a reason containing a comma doesn't break the CSV
    /** Quotes a CSV field if it contains a comma, quote or newline. */
    private static String csvField(String v) {
        if (v == null) return "";
        if (v.contains(",") || v.contains("\"") || v.contains("\n")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
