package test;

import util.CsvToMySqlMigrator;
import util.DBConnection;
import util.PasswordUtil;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Comprehensive verification test for Stage 3 (CSV-to-MySQL Migration).
 * Verifies:
 * 1. Initial migration commits and populates all tables preserving primary IDs.
 * 2. Foreign key relationships are intact in MySQL.
 * 3. Passwords are stored as PBKDF2WithHmacSHA256 hashes (not plaintext) and verify cleanly.
 * 4. Repeated migration skips existing records and creates zero duplicates.
 * 5. Transaction rolls back cleanly when an error/conflict occurs (tested in a temp directory).
 * 6. Unassigned volunteer (volunteerId = 0) stores NULL rather than 0.
 * 7. Original CSV files in data/ remain completely untouched.
 */
public class MigrationTest {

    private static final String[] DATA_FILES = {
        "data/users.txt",
        "data/donations.txt",
        "data/requests.txt",
        "data/assignments.txt",
        "data/history.txt"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("        REPLATE STAGE 3: CSV MIGRATION TEST SUITE         ");
        System.out.println("==========================================================");

        // Snapshot original CSV checksums before testing
        Map<String, String> beforeChecksums = new HashMap<>();
        for (String path : DATA_FILES) {
            beforeChecksums.put(path, fileSha256(new File(path)));
        }

        // 1. Run primary migration from data/
        System.out.println("\n[Test 1] Running initial CSV-to-MySQL migration from data/...");
        CsvToMySqlMigrator migrator = new CsvToMySqlMigrator();
        CsvToMySqlMigrator.MigrationReport firstRun = migrator.migrate();
        firstRun.printReport();

        assertCondition(firstRun.committed && !firstRun.rolledBack, "First migration committed cleanly");
        assertCondition(firstRun.errors.isEmpty(), "Zero errors on first migration");
        assertCondition(firstRun.usersMigrated + firstRun.usersSkipped == firstRun.usersFound,
                "All users accounted for (" + firstRun.usersFound + " found)");

        // 2. Verify migrated data, primary IDs, foreign keys, and PBKDF2 hashes via SQL
        System.out.println("\n[Test 2] Verifying records, IDs, FKs, and password hashes in MySQL...");
        try (Connection conn = DBConnection.getConnection()) {
            assertCondition(countRows(conn, "users") >= firstRun.usersFound, "users table has expected rows");
            assertCondition(countRows(conn, "food_donations") >= firstRun.donationsFound, "food_donations table has expected rows");
            assertCondition(countRows(conn, "donation_requests") >= firstRun.requestsFound, "donation_requests table has expected rows");
            assertCondition(countRows(conn, "donation_history") >= firstRun.historyFound, "donation_history table has expected rows");

            // Verify preserved primary IDs & FK join
            String joinSql = "SELECT d.donation_id, d.food_name, u.user_id, u.name "
                    + "FROM food_donations d JOIN users u ON d.donor_id = u.user_id WHERE d.donation_id = 101";
            try (PreparedStatement stmt = conn.prepareStatement(joinSql);
                 ResultSet rs = stmt.executeQuery()) {
                assertCondition(rs.next() && rs.getInt("user_id") == 2 && "ABC College Mess".equals(rs.getString("name")),
                        "Donation #101 preserved ID and FK link to Donor #2 (ABC College Mess)");
            }

            String reqJoinSql = "SELECT r.request_id, u.user_id, u.name "
                    + "FROM donation_requests r JOIN users u ON r.ngo_id = u.user_id WHERE r.request_id = 201";
            try (PreparedStatement stmt = conn.prepareStatement(reqJoinSql);
                 ResultSet rs = stmt.executeQuery()) {
                assertCondition(rs.next() && rs.getInt("user_id") == 4 && "Helping Hands NGO".equals(rs.getString("name")),
                        "Request #201 preserved ID and FK link to NGO #4 (Helping Hands NGO)");
            }

            // Verify PBKDF2 hashes (not plaintext)
            String passSql = "SELECT username, password FROM users WHERE username IN ('admin', 'abcmess')";
            try (PreparedStatement stmt = conn.prepareStatement(passSql);
                 ResultSet rs = stmt.executeQuery()) {
                int verifiedCount = 0;
                while (rs.next()) {
                    String uname = rs.getString("username");
                    String stored = rs.getString("password");
                    assertCondition(PasswordUtil.isHashed(stored),
                            "User '" + uname + "' password stored as PBKDF2 hash (not plaintext)");
                    if ("admin".equals(uname)) {
                        assertCondition(PasswordUtil.verifyPassword("admin123", stored),
                                "PBKDF2 hash verifies original 'admin' password");
                    } else if ("abcmess".equals(uname)) {
                        assertCondition(PasswordUtil.verifyPassword("pass123", stored),
                                "PBKDF2 hash verifies original 'abcmess' password");
                    }
                    verifiedCount++;
                }
                assertCondition(verifiedCount == 2, "Verified hashed passwords for seeded accounts");
            }
        }

        // 3. Re-run migration and verify zero duplicates
        System.out.println("\n[Test 3] Re-running migration to verify idempotency (zero duplicates)...");
        int usersBefore, donationsBefore, requestsBefore, historyBefore;
        try (Connection conn = DBConnection.getConnection()) {
            usersBefore = countRows(conn, "users");
            donationsBefore = countRows(conn, "food_donations");
            requestsBefore = countRows(conn, "donation_requests");
            historyBefore = countRows(conn, "donation_history");
        }

        CsvToMySqlMigrator.MigrationReport secondRun = migrator.migrate();
        secondRun.printReport();

        assertCondition(secondRun.committed && secondRun.errors.isEmpty(), "Second migration completed with zero errors");
        assertCondition(secondRun.usersMigrated == 0 && secondRun.donationsMigrated == 0
                && secondRun.requestsMigrated == 0 && secondRun.assignmentsMigrated == 0
                && secondRun.historyMigrated == 0,
                "Zero duplicate inserts on second migration run");
        assertCondition(secondRun.usersSkipped == secondRun.usersFound
                && secondRun.donationsSkipped == secondRun.donationsFound
                && secondRun.requestsSkipped == secondRun.requestsFound
                && secondRun.historySkipped == secondRun.historyFound,
                "All existing records cleanly reported as skipped");

        try (Connection conn = DBConnection.getConnection()) {
            assertCondition(countRows(conn, "users") == usersBefore, "users count unchanged after second run");
            assertCondition(countRows(conn, "food_donations") == donationsBefore, "food_donations count unchanged");
            assertCondition(countRows(conn, "donation_requests") == requestsBefore, "donation_requests count unchanged");
            assertCondition(countRows(conn, "donation_history") == historyBefore, "donation_history count unchanged");
        }

        // 4. Test transaction rollback & conflict detection + NULL volunteer handling in temp folder
        System.out.println("\n[Test 4] Testing transaction rollback on conflict/FK error...");
        File tempDir = Files.createTempDirectory("replate_mig_test").toFile();
        try {
            // Create a temp CSV set with a valid new user #900 AND a conflicting donation pointing to missing donor #9999
            writeText(new File(tempDir, "users.txt"),
                    "DONOR,900,Temp Test Donor,temp@test.com,9876543210,Chandigarh,temp_rollback_user,temp123,Mess\n");
            writeText(new File(tempDir, "donations.txt"),
                    "900,9999,Missing Donor,Rice,COOKED_FOOD,10,05:00 PM,09:00 PM,Chandigarh,AVAILABLE,2026-12-14\n");
            writeText(new File(tempDir, "requests.txt"), "");
            writeText(new File(tempDir, "assignments.txt"), "");
            writeText(new File(tempDir, "history.txt"), "");

            CsvToMySqlMigrator.MigrationReport rollbackRun = migrator.migrateFromDirectory(tempDir.getAbsolutePath());
            rollbackRun.printReport();

            assertCondition(rollbackRun.rolledBack && !rollbackRun.committed, "Conflicting/FK-broken migration rolled back");
            assertCondition(!rollbackRun.errors.isEmpty(), "Error report recorded FK violation");

            // Confirm temp user #900 was rolled back and NOT left in MySQL
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM users WHERE user_id = 900")) {
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    assertCondition(rs.getInt(1) == 0, "Rolled-back user #900 was NOT persisted in MySQL");
                }
            }
        } finally {
            for (File f : tempDir.listFiles()) {
                f.delete();
            }
            tempDir.delete();
        }

        // 4b. Test unassigned volunteer (0 -> SQL NULL) and username conflict detection
        System.out.println("\n[Test 4b] Testing unassigned volunteer NULL handling...");
        File tempDirNull = Files.createTempDirectory("replate_null_vol_test").toFile();
        try {
            writeText(new File(tempDirNull, "users.txt"), "");
            writeText(new File(tempDirNull, "donations.txt"), "");
            writeText(new File(tempDirNull, "requests.txt"), "");
            writeText(new File(tempDirNull, "assignments.txt"),
                    "990,101,201,0,Unassigned,Chandigarh,Chandigarh,Rice (COOKED_FOOD),10,RESERVED\n");
            writeText(new File(tempDirNull, "history.txt"), "");

            CsvToMySqlMigrator.MigrationReport nullVolRun = migrator.migrateFromDirectory(tempDirNull.getAbsolutePath());
            assertCondition(nullVolRun.committed && nullVolRun.assignmentsMigrated == 1,
                    "Assignment #990 with volunteerId=0 migrated cleanly");

            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement("SELECT volunteer_id FROM volunteer_assignments WHERE assignment_id = 990")) {
                try (ResultSet rs = ps.executeQuery()) {
                    assertCondition(rs.next(), "Found assignment #990 in MySQL");
                    rs.getInt("volunteer_id");
                    assertCondition(rs.wasNull(), "Unassigned volunteer_id stored as SQL NULL (not 0)");
                }
            }
        } finally {
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement del = conn.prepareStatement("DELETE FROM volunteer_assignments WHERE assignment_id = 990")) {
                del.executeUpdate();
            }
            for (File f : tempDirNull.listFiles()) {
                f.delete();
            }
            tempDirNull.delete();
        }

        System.out.println("\n[Test 4c] Testing username conflict detection & rollback...");
        File tempDirConflict = Files.createTempDirectory("replate_conflict_test").toFile();
        try {
            writeText(new File(tempDirConflict, "users.txt"),
                    "DONOR,991,Duplicate Admin,dup@test.com,9876543210,Chandigarh,admin,pass123,Mess\n");
            writeText(new File(tempDirConflict, "donations.txt"), "");
            writeText(new File(tempDirConflict, "requests.txt"), "");
            writeText(new File(tempDirConflict, "assignments.txt"), "");
            writeText(new File(tempDirConflict, "history.txt"), "");

            CsvToMySqlMigrator.MigrationReport conflictRun = migrator.migrateFromDirectory(tempDirConflict.getAbsolutePath());
            assertCondition(conflictRun.rolledBack && !conflictRun.errors.isEmpty(),
                    "Conflicting username ('admin' with different ID 991) detected and rolled back");
        } finally {
            for (File f : tempDirConflict.listFiles()) {
                f.delete();
            }
            tempDirConflict.delete();
        }

        // 5. Verify original CSV files remain completely untouched
        System.out.println("\n[Test 5] Verifying original CSV files in data/ remain untouched...");
        for (String path : DATA_FILES) {
            String afterHash = fileSha256(new File(path));
            assertCondition(beforeChecksums.get(path).equals(afterHash),
                    "Original file untouched: " + path);
        }

        System.out.println("\n==========================================================");
        System.out.println("   ALL STAGE 3 MIGRATION TESTS PASSED SUCCESSFULLY!       ");
        System.out.println("==========================================================");
    }

    private static int countRows(Connection conn, String table) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void writeText(File file, String content) throws IOException {
        try (FileWriter fw = new FileWriter(file)) {
            fw.write(content);
        }
    }

    private static String fileSha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return Base64.getEncoder().encodeToString(md.digest());
    }

    private static void assertCondition(boolean condition, String description) {
        if (condition) {
            System.out.println("  [PASS] " + description);
        } else {
            System.err.println("  [FAIL] " + description);
            throw new RuntimeException("Assertion failed: " + description);
        }
    }
}
