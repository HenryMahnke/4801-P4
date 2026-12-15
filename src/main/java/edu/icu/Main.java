package edu.icu;

import edu.icu.data.DatabaseManager;
import edu.icu.model.Student;
import edu.icu.model.Submission;
import edu.icu.service.ImageMatchService;
import edu.icu.service.ZipService;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Scanner;

public class Main {
    private static final String DB_PATH = "icu.db";
    private static final String STORAGE_DIR = "icu_data";

    public static void main(String[] args) {
        DatabaseManager db = new DatabaseManager(DB_PATH);
        ZipService zipService = new ZipService(db, STORAGE_DIR);
        ImageMatchService matchService = new ImageMatchService();
        Scanner scanner = new Scanner(System.in);

        System.out.println("====================================================");
        System.out.println("   I-C-U Offline Exam Verification Terminal (v0.5)  ");
        System.out.println("====================================================");

        boolean running = true;
        while (running) {
            printMenu();
            System.out.print("Select option: ");
            String choice = scanner.nextLine().trim();

            switch (choice) {
                case "1" -> handleRosterImport(scanner, zipService);
                case "2" -> handleStudentIntake(scanner, db, matchService);
                case "3" -> handleViewLogs(db);
                case "4" -> handleOcsExport(scanner, zipService);
                case "5" -> {
                    running = false;
                    System.out.println("Shutting down I-C-U terminal.");
                }
                case "6" -> handleConfigureThreshold(scanner, matchService); // SUB-17 fix
                default -> System.out.println("Invalid option. Please enter 1-6.");
            }
        }
        scanner.close();
    }

    private static void printMenu() {
        System.out.println("\n--- MAIN MENU ---");
        System.out.println("1. Import Offline Roster ZIP");
        System.out.println("2. Student Lookup & Exam Intake");
        System.out.println("3. View All Session Logs");
        System.out.println("4. Export Flagged Evidence for OCS (ZIP)");
        System.out.println("5. Exit");
        System.out.println("6. Configure Match Threshold"); // SUB-17 fix
    }

    private static void handleRosterImport(Scanner scanner, ZipService zipService) {
        System.out.print("Enter path to roster ZIP file (e.g., sample_usb/roster.zip): ");
        String path = scanner.nextLine();
        try {
            int count = zipService.importRosterZip(path);
            System.out.println("SUCCESS: Imported " + count + " student records into local SQLite database.");
        } catch (Exception e) {
            System.out.println("ERROR importing roster: " + e.getMessage());
        }
    }

    private static void handleStudentIntake(Scanner scanner, DatabaseManager db, ImageMatchService matchService) {
        System.out.print("Enter ANY single student identifier (ID, First Name, Last Name, or Email): ");
        String query = scanner.nextLine();

        List<Student> matches = db.findStudentsByIdentifier(query);
        if (matches.isEmpty()) {
            System.out.println("NO MATCH: No student found matching '" + query + "'.");
            return;
        }
        // when type in last name, no beans 
        // when type in alice, doesn't prompt to disambiguate
        Student selectedStudent;
        if (matches.size() == 1) {
            selectedStudent = matches.get(0);
            System.out.println("Matched Student: " + selectedStudent);
        } else {
            System.out.println("\nMultiple students matched '" + query + "'. Please disambiguate:");
            for (int i = 0; i < matches.size(); i++) {
                System.out.printf("  [%d] %s%n", i + 1, matches.get(i));
            }
            System.out.print("Select candidate number (1-" + matches.size() + "): ");
            try {
                int selection = Integer.parseInt(scanner.nextLine().trim());
                if (selection < 1 || selection > matches.size()) {
                    System.out.println("Invalid selection. Intake cancelled.");
                    return;
                }
                selectedStudent = matches.get(selection - 1);
            } catch (NumberFormatException e) {
                System.out.println("Invalid number format. Intake cancelled.");
                return;
            }
        }

        System.out.println("Stored Reference Image: " +
                (selectedStudent.getRefImagePath().isEmpty() ? "[NONE]" : selectedStudent.getRefImagePath()));
        // System.out.print("Enter path to live capture image file (or press Enter to skip image): ");
        // String liveImagePath = scanner.nextLine().trim();

        // SUB-07 fix: keep asking for the path until it exists, the operator
        // skips the image (Enter), or the operator answers 'n' to the retry prompt.
        String liveImagePath;
        while (true) {
            System.out.print("Enter path to live capture image file (or press Enter to skip image): ");
            liveImagePath = scanner.nextLine().trim();

            if (liveImagePath.isEmpty() || Files.exists(Paths.get(liveImagePath))) {
                break;
            }

            String retry;
            while (true) {
                System.out.print("Image file not found. Would you like to retry entering the path? (y/n): ");
                retry = scanner.nextLine().trim().toLowerCase();
                if (retry.equals("y") || retry.equals("n")) {
                    break;
                }
                System.out.println("Invalid input. Please enter 'y' or 'n'.");
            }

            if (retry.equals("n")) {
                return; // abandon intake
            }
            // retry == "y": loop around and prompt for the path again
        }

        // if (!liveImagePath.isEmpty() && !Files.exists(Paths.get(liveImagePath))) {
        //     System.out.print("Image file not found. Would you like to retry entering the path? (y/n): ");
        //     String retry = scanner.nextLine().trim().toLowerCase();
        //     if (retry.equals("y")) {
        //         // Issue # 7, retries never work, likely a change case to add retry
        //         System.out.println("Retry unavailable in current session. Exiting intake...");
        //     }
        //     return;
        // }

        // SUB-15 fix: a student already accepted in this session is privately flagged
        // as a duplicate and routed to review instead of being accepted again (SR-VER-07)
        if (db.hasAcceptedSubmission(selectedStudent.getStudentId())) {
            double dupScore = matchService.computeSimilarityScore(selectedStudent.getRefImagePath(), liveImagePath);
            int logId = db.logSubmission(selectedStudent.getStudentId(), "FLAGGED", dupScore,
                    "Duplicate submission: student already accepted in this session", liveImagePath);
            System.out.println("DUPLICATE -> Student already accepted. Submission flagged for review (Log #" + logId + ").");
            return;
        }

        double score = matchService.computeSimilarityScore(selectedStudent.getRefImagePath(), liveImagePath);
        System.out.printf("Computed Image Similarity Score: %.2f (Threshold: %.2f)%n",
                score, matchService.getMatchThreshold()); // SUB-17 fix: show the current threshold

        if (matchService.isMatchPassed(score)) {
            int logId = db.logSubmission(selectedStudent.getStudentId(), "ACCEPTED", score, null, liveImagePath);
            System.out.println("VERIFICATION PASSED -> Submission ACCEPTED (Log #" + logId + ").");
        } else {
            System.out.println("VERIFICATION FLAGGED -> Score below threshold (" + matchService.getMatchThreshold() + ").");
            // System.out.print("Do you want to perform a Manual Override? (y/n): ");
            // String overrideChoice = scanner.nextLine().trim().toLowerCase();

            // SUB-06 fix: accept only y or n (case-insensitive); re-prompt otherwise.
            String overrideChoice;
            while (true) {
                System.out.print("Do you want to perform a Manual Override? (y/n): ");
                overrideChoice = scanner.nextLine().trim().toLowerCase();
                if (overrideChoice.equals("y") || overrideChoice.equals("n")) {
                    break;
                }
                System.out.println("Invalid input. Please enter 'y' or 'n'.");
            }

            if (overrideChoice.equals("y")) {
                String reason = ""; 
                while (reason.length() == 0){
                    System.out.print("Enter mandatory override justification reason: ");
                    reason = scanner.nextLine().trim();
                    if (reason.length() == 0){
                        System.out.println("Reason cannot be empty");
                    }
                } //should there be a way to exit once you've commited to y in future?
                
                int logId = db.logSubmission(selectedStudent.getStudentId(), "ACCEPTED_WITH_OVERRIDE", score, reason, liveImagePath);
                System.out.println("OVERRIDE LOGGED -> Submission ACCEPTED_WITH_OVERRIDE (Log #" + logId + ").");
            } else {
                //issue #6? potentially, if you don't answer no it still defaults to the no case, instead of having invalid input
                int logId = db.logSubmission(selectedStudent.getStudentId(), "FLAGGED", score, "Operator declined override", liveImagePath);
                System.out.println("SUBMISSION FLAGGED -> Logged for OCS review (Log #" + logId + ").");
            }
        }
    }

    // SUB-17 fix: menu option 6 lets the operator change the match threshold mid-session (CAM-07)
    private static void handleConfigureThreshold(Scanner scanner, ImageMatchService matchService) {
        System.out.println("Current match threshold: " + matchService.getMatchThreshold());
        System.out.print("Enter new threshold between 0.0 and 1.0 (or press Enter to keep): ");
        String in = scanner.nextLine().trim();
        if (in.isEmpty()) return;
        try {
            matchService.setMatchThreshold(Double.parseDouble(in));
            System.out.println("Match threshold set to " + matchService.getMatchThreshold() + ".");
        } catch (IllegalArgumentException e) {
            System.out.println("Invalid threshold. Value unchanged.");
        }
    }

    private static void handleViewLogs(DatabaseManager db) {
        List<Submission> logs = db.getAllSubmissions();
        if (logs.isEmpty()) {
            System.out.println("No submissions logged yet.");
            return;
        }
        System.out.println("\n--- SESSION AUDIT LOGS ---");
        for (Submission log : logs) {
            System.out.println(log);
        }
    }

    private static void handleOcsExport(Scanner scanner, ZipService zipService) {
        System.out.print("Enter output directory for OCS export ZIP (e.g., ocs_exports): ");
        String outDir = scanner.nextLine();
        if (outDir.isBlank()) {
            outDir = "ocs_exports";
        }
        try {
            // OCS-04 fix: export now produces one package per student
            List<String> exported = zipService.exportOcsPackage(outDir);
            if (exported.isEmpty()) {
                System.out.println("No flagged or overridden submissions to export.");
            } else {
                System.out.println("SUCCESS: Exported " + exported.size() + " OCS evidence package(s):");
                for (String f : exported) System.out.println("  " + f);
            }
        } catch (Exception e) {
            System.out.println("ERROR exporting OCS package: " + e.getMessage());
        }
    }
}
