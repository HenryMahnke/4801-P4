package edu.icu.data;

import edu.icu.model.Student;
import edu.icu.model.Submission;

import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class DatabaseManager {
    private final String dbUrl;

    public DatabaseManager(String dbFilePath) {
        this.dbUrl = "jdbc:sqlite:" + dbFilePath;
        initDatabase();
    }

    private void initDatabase() {
        String createStudentsTable = """
            CREATE TABLE IF NOT EXISTS students (
                student_id TEXT PRIMARY KEY,
                first_name TEXT NOT NULL,
                last_name TEXT NOT NULL,
                email TEXT NOT NULL,
                section TEXT NOT NULL,
                ref_image_path TEXT
            );
            """;

        String createSubmissionsTable = """
            CREATE TABLE IF NOT EXISTS submissions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                student_id TEXT NOT NULL,
                status TEXT NOT NULL,
                match_score REAL NOT NULL,
                override_reason TEXT,
                live_image_path TEXT,
                timestamp TEXT NOT NULL,
                FOREIGN KEY (student_id) REFERENCES students(student_id)
            );
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement()) {
            stmt.execute(createStudentsTable);
            stmt.execute(createSubmissionsTable);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to initialize SQLite database: " + e.getMessage(), e);
        }
    }

    public void upsertStudent(Student student) {
        String sql = """
            INSERT INTO students (student_id, first_name, last_name, email, section, ref_image_path)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(student_id) DO UPDATE SET
                first_name = excluded.first_name,
                last_name = excluded.last_name,
                email = excluded.email,
                section = excluded.section,
                ref_image_path = excluded.ref_image_path;
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, student.getStudentId());
            pstmt.setString(2, student.getFirstName());
            pstmt.setString(3, student.getLastName());
            pstmt.setString(4, student.getEmail());
            pstmt.setString(5, student.getSection());
            pstmt.setString(6, student.getRefImagePath());
            pstmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Error saving student record: " + e.getMessage(), e);
        }
    }

    /**
     * Universal Single-Attribute Lookup: matches Student ID, First Name, Last Name, or Email.
     */
    public List<Student> findStudentsByIdentifier(String query) {
        List<Student> results = new ArrayList<>();
        String trimmed = (query == null) ? "" : query.trim();

        // String sql = """
        //     SELECT student_id, first_name, last_name, email, section, ref_image_path
        //     FROM students
        //     WHERE LOWER(student_id) = LOWER(?)
        //        OR LOWER(first_name) = LOWER(?)
        //        OR last_name = ? 
        //        OR LOWER(email) = LOWER(?)
        //     LIMIT 1;
        //     """;
        //     //last name = ? should be lower
        //     // //limit 1 so disambiguation menu can never appear!
        
        // SUB-09/SUB-11: no LIMIT, so every match is returned and Main can offer disambiguation.
        // SUB-10: every column is compared with LOWER() (last name was case-sensitive).
        // SUB-21: substring match (LIKE '%...%') instead of exact equality.
        // Exact matches sort first so a full ID/name/email still lists at the top.
        String sql = """
            SELECT student_id, first_name, last_name, email, section, ref_image_path
            FROM students
            WHERE LOWER(student_id) LIKE ? ESCAPE '\\'
               OR LOWER(first_name) LIKE ? ESCAPE '\\'
               OR LOWER(last_name) LIKE ? ESCAPE '\\'
               OR LOWER(email) LIKE ? ESCAPE '\\'
            ORDER BY
                CASE WHEN LOWER(student_id) = LOWER(?)
                       OR LOWER(first_name) = LOWER(?)
                       OR LOWER(last_name) = LOWER(?)
                       OR LOWER(email) = LOWER(?)
                     THEN 0 ELSE 1 END,
                student_id;
            """;

        if (trimmed.isEmpty()) {
            return results;
        }

        String escaped = trimmed
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        String pattern = "%" + escaped + "%";

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, pattern);
            pstmt.setString(2, pattern);
            pstmt.setString(3, pattern);
            pstmt.setString(4, pattern);
            pstmt.setString(5, trimmed);
            pstmt.setString(6, trimmed);
            pstmt.setString(7, trimmed);
            pstmt.setString(8, trimmed);

        // try (Connection conn = DriverManager.getConnection(dbUrl);
        //      PreparedStatement pstmt = conn.prepareStatement(sql)) {
        //     pstmt.setString(1, trimmed);
        //     pstmt.setString(2, trimmed);
        //     pstmt.setString(3, trimmed);
        //     pstmt.setString(4, trimmed);

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    results.add(new Student(
                            rs.getString("student_id"),
                            rs.getString("first_name"),
                            rs.getString("last_name"),
                            rs.getString("email"),
                            rs.getString("section"),
                            rs.getString("ref_image_path")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error querying student records: " + e.getMessage(), e);
        }

        return results;
    }

    // OCS-03 fix: exact lookup by ID so the export can include the student's reference photo
    /** Exact lookup by student ID; null if not on the roster. */
    public Student findStudentById(String studentId) {
        String sql = "SELECT student_id, first_name, last_name, email, section, ref_image_path FROM students WHERE student_id = ?;";
        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, studentId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new Student(rs.getString("student_id"), rs.getString("first_name"),
                            rs.getString("last_name"), rs.getString("email"),
                            rs.getString("section"), rs.getString("ref_image_path"));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error querying student: " + e.getMessage(), e);
        }
        return null;
    }

    // SUB-15 fix: lets intake detect a student who was already accepted
    /** True if the student already has an accepted submission (SR-VER-07). */
    public boolean hasAcceptedSubmission(String studentId) {
        String sql = "SELECT 1 FROM submissions WHERE student_id = ? AND status IN ('ACCEPTED','ACCEPTED_WITH_OVERRIDE') LIMIT 1;";
        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, studentId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error checking prior submissions: " + e.getMessage(), e);
        }
    }

    public int logSubmission(String studentId, String status, double matchScore,
                             String overrideReason, String liveImagePath) {
        String sql = """
            INSERT INTO submissions (student_id, status, match_score, override_reason, live_image_path, timestamp)
            VALUES (?, ?, ?, ?, ?, ?);
            """;
        String now = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);

        try (Connection conn = DriverManager.getConnection(dbUrl);
             PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, studentId);
            pstmt.setString(2, status);
            pstmt.setDouble(3, matchScore);
            pstmt.setString(4, overrideReason);
            pstmt.setString(5, liveImagePath);
            pstmt.setString(6, now);
            pstmt.executeUpdate();

            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getInt(1);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error logging submission: " + e.getMessage(), e);
        }
        return -1;
    }

    public List<Submission> getAllSubmissions() {
        List<Submission> list = new ArrayList<>();
        String sql = "SELECT id, student_id, status, match_score, override_reason, live_image_path, timestamp FROM submissions ORDER BY id ASC;";

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                list.add(new Submission(
                        rs.getInt("id"),
                        rs.getString("student_id"),
                        rs.getString("status"),
                        rs.getDouble("match_score"),
                        rs.getString("override_reason"),
                        rs.getString("live_image_path"),
                        rs.getString("timestamp")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error fetching submissions: " + e.getMessage(), e);
        }
        return list;
    }

    public List<Submission> getFlaggedOrOverriddenSubmissions() {
        List<Submission> list = new ArrayList<>();
        String sql = """
            SELECT id, student_id, status, match_score, override_reason, live_image_path, timestamp
            FROM submissions
            WHERE status IN ('FLAGGED', 'ACCEPTED_WITH_OVERRIDE')
            ORDER BY id ASC;
            """;

        try (Connection conn = DriverManager.getConnection(dbUrl);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                list.add(new Submission(
                        rs.getInt("id"),
                        rs.getString("student_id"),
                        rs.getString("status"),
                        rs.getDouble("match_score"),
                        rs.getString("override_reason"),
                        rs.getString("live_image_path"),
                        rs.getString("timestamp")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Error fetching flagged submissions: " + e.getMessage(), e);
        }
        return list;
    }
}
