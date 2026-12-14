package util;

import model.DonationStatus;
import model.FoodCategory;
import model.RequestPriority;
import model.UserRole;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Dedicated CSV-to-MySQL migration utility for RePlate.
 * Migrates data/*.txt into replate_db in foreign-key dependency order inside a single transaction,
 * preserving primary IDs, hashing user passwords with PBKDF2WithHmacSHA256, and preventing duplicates.
 * Original CSV files are never modified or deleted.
 */
public class CsvToMySqlMigrator {

    private static final String DEFAULT_DATA_DIR = "data";

    /**
     * Structured report summarizing the migration run.
     */
    public static class MigrationReport {
        public int usersFound, usersMigrated, usersSkipped;
        public int donationsFound, donationsMigrated, donationsSkipped;
        public int requestsFound, requestsMigrated, requestsSkipped;
        public int assignmentsFound, assignmentsMigrated, assignmentsSkipped;
        public int historyFound, historyMigrated, historySkipped;

        public boolean committed = false;
        public boolean rolledBack = false;
        public final List<String> skippedReasons = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();

        public void printReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("\n========================================================\n");
            sb.append("           CSV-TO-MYSQL MIGRATION REPORT                \n");
            sb.append("========================================================\n");
            sb.append(String.format("%-24s %7s %10s %9s\n", "Table / File", "Found", "Migrated", "Skipped"));
            sb.append("--------------------------------------------------------\n");
            sb.append(String.format("%-24s %7d %10d %9d\n", "users (users.txt)", usersFound, usersMigrated, usersSkipped));
            sb.append(String.format("%-24s %7d %10d %9d\n", "food_donations", donationsFound, donationsMigrated, donationsSkipped));
            sb.append(String.format("%-24s %7d %10d %9d\n", "donation_requests", requestsFound, requestsMigrated, requestsSkipped));
            sb.append(String.format("%-24s %7d %10d %9d\n", "volunteer_assignments", assignmentsFound, assignmentsMigrated, assignmentsSkipped));
            sb.append(String.format("%-24s %7d %10d %9d\n", "donation_history", historyFound, historyMigrated, historySkipped));
            sb.append("--------------------------------------------------------\n");
            sb.append("Transaction Status : ");
            if (committed) {
                sb.append("COMMITTED SUCCESSFULLY\n");
            } else if (rolledBack) {
                sb.append("ROLLED BACK (NO CHANGES APPLIED)\n");
            } else {
                sb.append("NOT COMMITTED\n");
            }

            if (!skippedReasons.isEmpty()) {
                sb.append("\nSkipped Records Details:\n");
                for (String reason : skippedReasons) {
                    sb.append(" - ").append(reason).append("\n");
                }
            }

            if (!errors.isEmpty()) {
                sb.append("\nErrors / Conflicts Detected:\n");
                for (String err : errors) {
                    sb.append(" [ERROR] ").append(err).append("\n");
                }
            }
            sb.append("========================================================\n");
            System.out.print(sb.toString());
        }
    }

    public MigrationReport migrate() {
        return migrateFromDirectory(DEFAULT_DATA_DIR);
    }

    public MigrationReport migrateFromDirectory(String dataDir) {
        MigrationReport report = new MigrationReport();

        try (Connection conn = DBConnection.getConnection()) {
            // Ensure tracking table exists before starting transaction (DDL auto-commits in MySQL)
            ensureMigrationTrackingTable(conn);

            conn.setAutoCommit(false);
            try {
                migrateUsers(conn, new File(dataDir, "users.txt"), report);
                migrateDonations(conn, new File(dataDir, "donations.txt"), report);
                migrateRequests(conn, new File(dataDir, "requests.txt"), report);
                migrateAssignments(conn, new File(dataDir, "assignments.txt"), report);
                migrateHistory(conn, new File(dataDir, "history.txt"), report);

                if (!report.errors.isEmpty()) {
                    conn.rollback();
                    report.rolledBack = true;
                    report.usersMigrated = 0;
                    report.donationsMigrated = 0;
                    report.requestsMigrated = 0;
                    report.assignmentsMigrated = 0;
                    report.historyMigrated = 0;
                } else {
                    conn.commit();
                    report.committed = true;
                }
            } catch (Exception e) {
                try {
                    conn.rollback();
                    report.rolledBack = true;
                } catch (SQLException rbEx) {
                    report.errors.add("Rollback failed: " + rbEx.getMessage());
                }
                report.usersMigrated = 0;
                report.donationsMigrated = 0;
                report.requestsMigrated = 0;
                report.assignmentsMigrated = 0;
                report.historyMigrated = 0;
                report.errors.add("Migration aborted and rolled back: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            report.errors.add("Database connection failed: " + e.getMessage());
        }

        return report;
    }

    private void ensureMigrationTrackingTable(Connection conn) throws SQLException {
        String sql = "CREATE TABLE IF NOT EXISTS migration_log ("
                + "log_id INT AUTO_INCREMENT PRIMARY KEY, "
                + "source_file VARCHAR(50) NOT NULL, "
                + "line_number INT NOT NULL, "
                + "record_hash VARCHAR(64) NOT NULL, "
                + "migrated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "UNIQUE KEY uq_source_line (source_file, line_number)"
                + ")";
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    // ==========================================
    // 1. USERS MIGRATION
    // ==========================================

    private void migrateUsers(Connection conn, File file, MigrationReport report) throws IOException, SQLException {
        if (!file.exists()) {
            report.errors.add("Missing file: " + file.getPath());
            return;
        }

        String checkIdSql = "SELECT role, username FROM users WHERE user_id = ?";
        String checkUsernameSql = "SELECT user_id FROM users WHERE LOWER(username) = LOWER(?)";
        String insertSql = "INSERT INTO users (user_id, role, name, email, phone, address, username, password, "
                + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (BufferedReader reader = new BufferedReader(new FileReader(file));
             PreparedStatement checkIdStmt = conn.prepareStatement(checkIdSql);
             PreparedStatement checkUserStmt = conn.prepareStatement(checkUsernameSql);
             PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {

            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                report.usersFound++;

                List<String> parts = parseCsvLine(trimmed);
                if (parts.size() < 8) {
                    report.errors.add("users.txt line " + lineNum + ": Expected at least 8 fields, found " + parts.size());
                    continue;
                }

                String roleStr = unescape(parts.get(0)).toUpperCase();
                UserRole role;
                int userId;
                try {
                    role = UserRole.valueOf(roleStr);
                    userId = Integer.parseInt(parts.get(1).trim());
                } catch (IllegalArgumentException e) {
                    report.errors.add("users.txt line " + lineNum + ": Invalid role or user_id (" + e.getMessage() + ")");
                    continue;
                }

                String name = unescape(parts.get(2));
                String email = unescape(parts.get(3));
                String phone = unescape(parts.get(4));
                String address = unescape(parts.get(5));
                String username = unescape(parts.get(6));
                String rawPassword = unescape(parts.get(7));

                if (username.isEmpty() || rawPassword.isEmpty()) {
                    report.errors.add("users.txt line " + lineNum + ": Missing username or password for user_id " + userId);
                    continue;
                }

                // Conflict & Duplicate Detection
                checkIdStmt.setInt(1, userId);
                try (ResultSet rs = checkIdStmt.executeQuery()) {
                    if (rs.next()) {
                        String existingRole = rs.getString("role");
                        String existingUsername = rs.getString("username");
                        if (existingUsername.equalsIgnoreCase(username) && existingRole.equalsIgnoreCase(role.name())) {
                            report.usersSkipped++;
                            report.skippedReasons.add("users.txt line " + lineNum + ": User ID " + userId + " (" + username + ") already migrated.");
                            continue;
                        } else {
                            report.errors.add("Conflict in users.txt line " + lineNum + ": User ID " + userId
                                    + " already exists in DB with username '" + existingUsername + "' and role " + existingRole);
                            continue;
                        }
                    }
                }

                checkUserStmt.setString(1, username);
                try (ResultSet rs = checkUserStmt.executeQuery()) {
                    if (rs.next()) {
                        int existingId = rs.getInt("user_id");
                        report.errors.add("Conflict in users.txt line " + lineNum + ": Username '" + username
                                + "' already belongs to existing user_id " + existingId);
                        continue;
                    }
                }

                // Hash plaintext password (never print password or hash)
                String hashedPassword = PasswordUtil.isHashed(rawPassword)
                        ? rawPassword
                        : PasswordUtil.hashPassword(rawPassword);

                String orgType = null;
                String regNo = null;
                Integer peopleServed = null;
                String vehicle = null;
                Boolean isAvailable = Boolean.TRUE;
                String adminCode = null;

                switch (role) {
                    case DONOR:
                        if (parts.size() < 9) {
                            report.errors.add("users.txt line " + lineNum + ": DONOR record missing organizationType");
                            continue;
                        }
                        orgType = unescape(parts.get(8));
                        break;
                    case NGO:
                        if (parts.size() < 10) {
                            report.errors.add("users.txt line " + lineNum + ": NGO record missing registrationNumber or peopleServedCount");
                            continue;
                        }
                        regNo = unescape(parts.get(8));
                        try {
                            peopleServed = Integer.parseInt(parts.get(9).trim());
                        } catch (NumberFormatException e) {
                            report.errors.add("users.txt line " + lineNum + ": Invalid peopleServedCount");
                            continue;
                        }
                        break;
                    case VOLUNTEER:
                        if (parts.size() < 10) {
                            report.errors.add("users.txt line " + lineNum + ": VOLUNTEER record missing vehicleType or isAvailable");
                            continue;
                        }
                        vehicle = unescape(parts.get(8));
                        isAvailable = Boolean.parseBoolean(parts.get(9).trim());
                        break;
                    case ADMIN:
                        if (parts.size() < 9) {
                            report.errors.add("users.txt line " + lineNum + ": ADMIN record missing adminCode");
                            continue;
                        }
                        adminCode = unescape(parts.get(8));
                        break;
                }

                insertStmt.setInt(1, userId);
                insertStmt.setString(2, role.name());
                insertStmt.setString(3, name);
                insertStmt.setString(4, email);
                insertStmt.setString(5, phone);
                insertStmt.setString(6, address);
                insertStmt.setString(7, username);
                insertStmt.setString(8, hashedPassword);

                setNullableString(insertStmt, 9, orgType);
                setNullableString(insertStmt, 10, regNo);
                if (peopleServed != null) {
                    insertStmt.setInt(11, peopleServed);
                } else {
                    insertStmt.setNull(11, Types.INTEGER);
                }
                setNullableString(insertStmt, 12, vehicle);
                insertStmt.setBoolean(13, isAvailable);
                setNullableString(insertStmt, 14, adminCode);

                insertStmt.executeUpdate();
                report.usersMigrated++;
            }
        }
    }

    // ==========================================
    // 2. FOOD DONATIONS MIGRATION
    // ==========================================

    private void migrateDonations(Connection conn, File file, MigrationReport report) throws IOException, SQLException {
        if (!file.exists()) {
            report.errors.add("Missing file: " + file.getPath());
            return;
        }

        String checkIdSql = "SELECT donor_id, food_name FROM food_donations WHERE donation_id = ?";
        String checkDonorSql = "SELECT role FROM users WHERE user_id = ?";
        String insertSql = "INSERT INTO food_donations (donation_id, donor_id, donor_name, food_name, category, "
                + "is_perishable, quantity, preparation_time, expiry_time, location, status, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (BufferedReader reader = new BufferedReader(new FileReader(file));
             PreparedStatement checkIdStmt = conn.prepareStatement(checkIdSql);
             PreparedStatement checkDonorStmt = conn.prepareStatement(checkDonorSql);
             PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {

            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                report.donationsFound++;

                List<String> p = parseCsvLine(trimmed);
                if (p.size() < 11) {
                    report.errors.add("donations.txt line " + lineNum + ": Expected 11 fields, found " + p.size());
                    continue;
                }

                int donationId;
                int donorId;
                FoodCategory category;
                int quantity;
                DonationStatus status;
                try {
                    donationId = Integer.parseInt(p.get(0).trim());
                    donorId = Integer.parseInt(p.get(1).trim());
                    category = FoodCategory.valueOf(p.get(4).trim());
                    quantity = Integer.parseInt(p.get(5).trim());
                    status = DonationStatus.valueOf(p.get(9).trim());
                } catch (IllegalArgumentException e) {
                    report.errors.add("donations.txt line " + lineNum + ": Invalid numeric or enum field (" + e.getMessage() + ")");
                    continue;
                }

                String donorName = unescape(p.get(2));
                String foodName = unescape(p.get(3));
                String prepTime = unescape(p.get(6));
                String expTime = unescape(p.get(7));
                String location = unescape(p.get(8));
                String createdAt = unescape(p.get(10));

                // Check FK: donor exists
                checkDonorStmt.setInt(1, donorId);
                try (ResultSet rs = checkDonorStmt.executeQuery()) {
                    if (!rs.next()) {
                        report.errors.add("donations.txt line " + lineNum + ": Foreign key error - donor_id " + donorId + " does not exist in users.");
                        continue;
                    }
                }

                // Check existing ID / conflict
                checkIdStmt.setInt(1, donationId);
                try (ResultSet rs = checkIdStmt.executeQuery()) {
                    if (rs.next()) {
                        int existingDonorId = rs.getInt("donor_id");
                        String existingFood = rs.getString("food_name");
                        if (existingDonorId == donorId && existingFood.equalsIgnoreCase(foodName)) {
                            report.donationsSkipped++;
                            report.skippedReasons.add("donations.txt line " + lineNum + ": Donation ID " + donationId + " (" + foodName + ") already migrated.");
                            continue;
                        } else {
                            report.errors.add("Conflict in donations.txt line " + lineNum + ": Donation ID " + donationId
                                    + " already exists with donor_id=" + existingDonorId + ", food_name='" + existingFood + "'");
                            continue;
                        }
                    }
                }

                insertStmt.setInt(1, donationId);
                insertStmt.setInt(2, donorId);
                insertStmt.setString(3, donorName);
                insertStmt.setString(4, foodName);
                insertStmt.setString(5, category.name());
                insertStmt.setBoolean(6, true);
                insertStmt.setInt(7, quantity);
                insertStmt.setString(8, prepTime);
                insertStmt.setString(9, expTime);
                insertStmt.setString(10, location);
                insertStmt.setString(11, status.name());
                insertStmt.setString(12, createdAt);

                insertStmt.executeUpdate();
                report.donationsMigrated++;
            }
        }
    }

    // ==========================================
    // 3. DONATION REQUESTS MIGRATION
    // ==========================================

    private void migrateRequests(Connection conn, File file, MigrationReport report) throws IOException, SQLException {
        if (!file.exists()) {
            report.errors.add("Missing file: " + file.getPath());
            return;
        }

        String checkIdSql = "SELECT ngo_id, category, request_date FROM donation_requests WHERE request_id = ?";
        String checkNgoSql = "SELECT role FROM users WHERE user_id = ?";
        String insertSql = "INSERT INTO donation_requests (request_id, ngo_id, ngo_name, category, "
                + "quantity_required, location, priority, status, request_date) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (BufferedReader reader = new BufferedReader(new FileReader(file));
             PreparedStatement checkIdStmt = conn.prepareStatement(checkIdSql);
             PreparedStatement checkNgoStmt = conn.prepareStatement(checkNgoSql);
             PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {

            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                report.requestsFound++;

                List<String> p = parseCsvLine(trimmed);
                if (p.size() < 9) {
                    report.errors.add("requests.txt line " + lineNum + ": Expected 9 fields, found " + p.size());
                    continue;
                }

                int requestId;
                int ngoId;
                FoodCategory category;
                int qtyRequired;
                RequestPriority priority;
                try {
                    requestId = Integer.parseInt(p.get(0).trim());
                    ngoId = Integer.parseInt(p.get(1).trim());
                    category = FoodCategory.valueOf(p.get(3).trim());
                    qtyRequired = Integer.parseInt(p.get(4).trim());
                    priority = RequestPriority.valueOf(p.get(6).trim());
                } catch (IllegalArgumentException e) {
                    report.errors.add("requests.txt line " + lineNum + ": Invalid numeric or enum field (" + e.getMessage() + ")");
                    continue;
                }

                String ngoName = unescape(p.get(2));
                String location = unescape(p.get(5));
                String status = unescape(p.get(7));
                String requestDate = unescape(p.get(8));

                // Check FK: ngo exists
                checkNgoStmt.setInt(1, ngoId);
                try (ResultSet rs = checkNgoStmt.executeQuery()) {
                    if (!rs.next()) {
                        report.errors.add("requests.txt line " + lineNum + ": Foreign key error - ngo_id " + ngoId + " does not exist in users.");
                        continue;
                    }
                }

                // Check existing ID / conflict
                checkIdStmt.setInt(1, requestId);
                try (ResultSet rs = checkIdStmt.executeQuery()) {
                    if (rs.next()) {
                        int existingNgoId = rs.getInt("ngo_id");
                        String existingCat = rs.getString("category");
                        if (existingNgoId == ngoId && existingCat.equalsIgnoreCase(category.name())) {
                            report.requestsSkipped++;
                            report.skippedReasons.add("requests.txt line " + lineNum + ": Request ID " + requestId + " already migrated.");
                            continue;
                        } else {
                            report.errors.add("Conflict in requests.txt line " + lineNum + ": Request ID " + requestId
                                    + " already exists with ngo_id=" + existingNgoId + ", category=" + existingCat);
                            continue;
                        }
                    }
                }

                insertStmt.setInt(1, requestId);
                insertStmt.setInt(2, ngoId);
                insertStmt.setString(3, ngoName);
                insertStmt.setString(4, category.name());
                insertStmt.setInt(5, qtyRequired);
                insertStmt.setString(6, location);
                insertStmt.setString(7, priority.name());
                insertStmt.setString(8, status);
                insertStmt.setString(9, requestDate);

                insertStmt.executeUpdate();
                report.requestsMigrated++;
            }
        }
    }

    // ==========================================
    // 4. VOLUNTEER ASSIGNMENTS MIGRATION
    // ==========================================

    private void migrateAssignments(Connection conn, File file, MigrationReport report) throws IOException, SQLException {
        if (!file.exists()) {
            report.errors.add("Missing file: " + file.getPath());
            return;
        }

        String checkIdSql = "SELECT donation_id, request_id FROM volunteer_assignments WHERE assignment_id = ?";
        String checkDonSql = "SELECT 1 FROM food_donations WHERE donation_id = ?";
        String checkReqSql = "SELECT 1 FROM donation_requests WHERE request_id = ?";
        String checkVolSql = "SELECT 1 FROM users WHERE user_id = ?";
        String insertSql = "INSERT INTO volunteer_assignments (assignment_id, donation_id, request_id, volunteer_id, "
                + "volunteer_name, donor_location, ngo_location, food_details, quantity, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (BufferedReader reader = new BufferedReader(new FileReader(file));
             PreparedStatement checkIdStmt = conn.prepareStatement(checkIdSql);
             PreparedStatement checkDonStmt = conn.prepareStatement(checkDonSql);
             PreparedStatement checkReqStmt = conn.prepareStatement(checkReqSql);
             PreparedStatement checkVolStmt = conn.prepareStatement(checkVolSql);
             PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {

            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                report.assignmentsFound++;

                List<String> p = parseCsvLine(trimmed);
                if (p.size() < 10) {
                    report.errors.add("assignments.txt line " + lineNum + ": Expected 10 fields, found " + p.size());
                    continue;
                }

                int assignmentId;
                int donationId;
                int requestId;
                int volunteerId;
                int quantity;
                DonationStatus status;
                try {
                    assignmentId = Integer.parseInt(p.get(0).trim());
                    donationId = Integer.parseInt(p.get(1).trim());
                    requestId = Integer.parseInt(p.get(2).trim());
                    volunteerId = Integer.parseInt(p.get(3).trim());
                    quantity = Integer.parseInt(p.get(8).trim());
                    status = DonationStatus.valueOf(p.get(9).trim());
                } catch (IllegalArgumentException e) {
                    report.errors.add("assignments.txt line " + lineNum + ": Invalid numeric or enum field (" + e.getMessage() + ")");
                    continue;
                }

                String volunteerName = unescape(p.get(4));
                String donorLocation = unescape(p.get(5));
                String ngoLocation = unescape(p.get(6));
                String foodDetails = unescape(p.get(7));

                // Check FKs
                checkDonStmt.setInt(1, donationId);
                try (ResultSet rs = checkDonStmt.executeQuery()) {
                    if (!rs.next()) {
                        report.errors.add("assignments.txt line " + lineNum + ": Foreign key error - donation_id " + donationId + " does not exist.");
                        continue;
                    }
                }

                checkReqStmt.setInt(1, requestId);
                try (ResultSet rs = checkReqStmt.executeQuery()) {
                    if (!rs.next()) {
                        report.errors.add("assignments.txt line " + lineNum + ": Foreign key error - request_id " + requestId + " does not exist.");
                        continue;
                    }
                }

                // Store NULL for unassigned volunteer (0 or <= 0) instead of invalid FK
                boolean hasVolunteer = volunteerId > 0;
                if (hasVolunteer) {
                    checkVolStmt.setInt(1, volunteerId);
                    try (ResultSet rs = checkVolStmt.executeQuery()) {
                        if (!rs.next()) {
                            report.errors.add("assignments.txt line " + lineNum + ": Foreign key error - volunteer_id " + volunteerId + " does not exist in users.");
                            continue;
                        }
                    }
                }

                // Check existing ID / conflict
                checkIdStmt.setInt(1, assignmentId);
                try (ResultSet rs = checkIdStmt.executeQuery()) {
                    if (rs.next()) {
                        int existingDonId = rs.getInt("donation_id");
                        int existingReqId = rs.getInt("request_id");
                        if (existingDonId == donationId && existingReqId == requestId) {
                            report.assignmentsSkipped++;
                            report.skippedReasons.add("assignments.txt line " + lineNum + ": Assignment ID " + assignmentId + " already migrated.");
                            continue;
                        } else {
                            report.errors.add("Conflict in assignments.txt line " + lineNum + ": Assignment ID " + assignmentId
                                    + " already exists with donation_id=" + existingDonId + ", request_id=" + existingReqId);
                            continue;
                        }
                    }
                }

                insertStmt.setInt(1, assignmentId);
                insertStmt.setInt(2, donationId);
                insertStmt.setInt(3, requestId);
                if (hasVolunteer) {
                    insertStmt.setInt(4, volunteerId);
                } else {
                    insertStmt.setNull(4, Types.INTEGER);
                }
                insertStmt.setString(5, volunteerName);
                insertStmt.setString(6, donorLocation);
                insertStmt.setString(7, ngoLocation);
                insertStmt.setString(8, foodDetails);
                insertStmt.setInt(9, quantity);
                insertStmt.setString(10, status.name());

                insertStmt.executeUpdate();
                report.assignmentsMigrated++;
            }
        }
    }

    // ==========================================
    // 5. DONATION HISTORY MIGRATION (TRACKED)
    // ==========================================

    private void migrateHistory(Connection conn, File file, MigrationReport report) throws IOException, SQLException {
        if (!file.exists()) {
            report.errors.add("Missing file: " + file.getPath());
            return;
        }

        String checkTrackSql = "SELECT record_hash FROM migration_log WHERE source_file = ? AND line_number = ?";
        String insertHistorySql = "INSERT INTO donation_history (record_text) VALUES (?)";
        String insertTrackSql = "INSERT INTO migration_log (source_file, line_number, record_hash) VALUES (?, ?, ?)";

        try (BufferedReader reader = new BufferedReader(new FileReader(file));
             PreparedStatement checkTrackStmt = conn.prepareStatement(checkTrackSql);
             PreparedStatement insertHistStmt = conn.prepareStatement(insertHistorySql);
             PreparedStatement insertTrackStmt = conn.prepareStatement(insertTrackSql)) {

            String line;
            int lineNum = 0;
            while ((line = reader.readLine()) != null) {
                lineNum++;
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                report.historyFound++;

                String recordHash = sha256Hex(trimmed);
                checkTrackStmt.setString(1, "history.txt");
                checkTrackStmt.setInt(2, lineNum);

                try (ResultSet rs = checkTrackStmt.executeQuery()) {
                    if (rs.next()) {
                        String existingHash = rs.getString("record_hash");
                        if (existingHash.equals(recordHash)) {
                            report.historySkipped++;
                            report.skippedReasons.add("history.txt line " + lineNum + ": Already migrated (tracked in migration_log).");
                            continue;
                        } else {
                            report.errors.add("Conflict in history.txt line " + lineNum + ": Line content changed since prior migration.");
                            continue;
                        }
                    }
                }

                insertHistStmt.setString(1, trimmed);
                insertHistStmt.executeUpdate();

                insertTrackStmt.setString(1, "history.txt");
                insertTrackStmt.setInt(2, lineNum);
                insertTrackStmt.setString(3, recordHash);
                insertTrackStmt.executeUpdate();

                report.historyMigrated++;
            }
        }
    }

    // ==========================================
    // CSV PARSING & HELPERS
    // ==========================================

    /**
     * Parses a CSV line safely, respecting optional double quotes while preserving trailing empty fields
     * and supporting FileManager's semicolon-escaped commas.
     */
    public static List<String> parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (c == ',' && !inQuotes) {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private static String unescape(String s) {
        return s == null ? "" : s.trim().replace(";", ",");
    }

    private static void setNullableString(PreparedStatement stmt, int index, String val) throws SQLException {
        if (val != null) {
            stmt.setString(index, val);
        } else {
            stmt.setNull(index, Types.VARCHAR);
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 unavailable", e);
        }
    }

    public static void main(String[] args) {
        CsvToMySqlMigrator migrator = new CsvToMySqlMigrator();
        MigrationReport report = migrator.migrate();
        report.printReport();
    }
}
