package test;

import main.MainMenu;
import manager.*;
import model.*;
import service.DonationHistory;
import util.DBConnection;
import util.FileManager;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Stage 5 end-to-end verification test driving MainMenu with simulated terminal input
 * against the MySQL-backed managers.
 */
public class MainMenuJdbcTest {

    private static final String[] DATA_FILES = {
        "data/users.txt",
        "data/donations.txt",
        "data/requests.txt",
        "data/assignments.txt",
        "data/history.txt"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("     REPLATE STAGE 5: MAINMENU END-TO-END JDBC TEST       ");
        System.out.println("==========================================================");

        List<String> csvBefore = new ArrayList<>();
        for (String path : DATA_FILES) {
            csvBefore.add(fileSha256(new File(path)));
        }

        // Lookup next IDs beforehand so our terminal script uses exact IDs for update/pickup/delivery
        FileManager fm = new FileManager();
        int expectedDonId = new DonationManager(fm).getNextDonationId();
        int expectedReqId = new RequestManager(fm).getNextRequestId();
        int expectedAssignId = new AssignmentManager(fm).getNextAssignmentId();

        // Build simulated terminal input covering full workflow + invalid input recovery
        StringBuilder script = new StringBuilder();
        // 1. Register new Donor (with invalid email & phone first to verify validation re-prompt)
        script.append("1\n");                          // Main Menu: Register
        script.append("1\n");                          // Role: Donor
        script.append("Menu Test Kitchen\n");          // Name
        script.append("bad-email\n");                  // Invalid email (rejected)
        script.append("menutest@kitchen.com\n");       // Valid email
        script.append("12345\n");                      // Invalid phone (rejected)
        script.append("9876501234\n");                 // Valid phone
        script.append("Chandigarh\n");                 // City
        script.append("menu_test_donor\n");            // Username
        script.append("menuPass123\n");                // Password
        script.append("Restaurant\n");                 // Org type
        script.append("\n");                           // Press Enter

        // 2. Login as new Donor & add/update donation (with invalid times first)
        script.append("2\n");                          // Main Menu: Login
        script.append("menu_test_donor\n");            // Username
        script.append("menuPass123\n");                // Password
        script.append("\n");                           // Press Enter
        script.append("1\n");                          // Donor Menu: Add Food Donation
        script.append("Menu Test Paneer\n");           // Food Name
        script.append("1\n");                          // Category: COOKED_FOOD
        script.append("40\n");                         // Quantity
        script.append("invalid-time\n");               // Invalid prep time (rejected)
        script.append("05:00 PM\n");                   // Valid prep time
        script.append("04:00 PM\n");                   // Expiry before prep (rejected)
        script.append("11:59 PM\n");                   // Valid expiry time
        script.append("\n");                           // Default location (Chandigarh)
        script.append("\n");                           // Press Enter
        script.append("3\n");                          // Donor Menu: Update Quantity
        script.append(expectedDonId).append("\n");     // Donation ID
        script.append("35\n");                         // New Quantity
        script.append("\n");                           // Press Enter
        script.append("5\n");                          // Donor Menu: Logout

        // 3. Login as migrated NGO (helpinghands / pass123), create request & match
        script.append("2\n");                          // Main Menu: Login
        script.append("helpinghands\n");               // Username
        script.append("pass123\n");                    // Password
        script.append("\n");                           // Press Enter
        script.append("3\n");                          // NGO Menu: Create Food Request
        script.append("1\n");                          // Category: COOKED_FOOD
        script.append("20\n");                         // Quantity Required
        script.append("\n");                           // Default location (Chandigarh)
        script.append("3\n");                          // Priority: HIGH
        script.append("yes\n");                        // Confirm match & allocate
        script.append("\n");                           // Press Enter
        script.append("5\n");                          // NGO Menu: Track Request
        script.append(expectedReqId).append("\n");     // Request ID
        script.append("\n");                           // Press Enter
        script.append("6\n");                          // NGO Menu: Logout

        // 4. Login as migrated Volunteer (rahul / pass123), complete pickup & delivery
        script.append("2\n");                          // Main Menu: Login
        script.append("rahul\n");                      // Username
        script.append("pass123\n");                    // Password
        script.append("\n");                           // Press Enter
        script.append("2\n");                          // Volunteer Menu: Mark Pickup Completed
        script.append(expectedAssignId).append("\n");  // Assignment ID
        script.append("06:00 PM\n");                   // Pickup Time
        script.append("Thermal bag\n");                // Remarks
        script.append("\n");                           // Press Enter
        script.append("3\n");                          // Volunteer Menu: Mark Delivery Completed
        script.append(expectedAssignId).append("\n");  // Assignment ID
        script.append("06:30 PM\n");                   // Delivery Time
        script.append("Sister Mary\n");                // Receiver
        script.append("\n");                           // Press Enter
        script.append("5\n");                          // Volunteer Menu: Logout

        // 5. Login as Admin (admin / admin123), check Report, History, 2D Matrix, Thread Status
        script.append("2\n");                          // Main Menu: Login
        script.append("admin\n");                      // Username
        script.append("admin123\n");                   // Password
        script.append("\n");                           // Press Enter
        script.append("5\n\n");                        // Admin: Impact Report
        script.append("6\n\n");                        // Admin: System History
        script.append("7\n\n");                        // Admin: 2D Matrix
        script.append("8\n\n");                        // Admin: Thread Status
        script.append("9\n");                          // Admin: Logout

        // 6. Exit MainMenu cleanly (stops background expiry thread)
        script.append("6\n");                          // Main Menu: Exit

        InputStream originalIn = System.in;
        try {
            // Set System.in BEFORE loading InputValidator/MainMenu
            System.setIn(new ByteArrayInputStream(script.toString().getBytes(StandardCharsets.UTF_8)));
            MainMenu menu = new MainMenu();
            menu.run();
        } finally {
            System.setIn(originalIn);
        }

        // Verify persisted MySQL state after MainMenu closed
        try {
            System.out.println("\n[Verify] Checking MySQL persistence after MainMenu exit...");
            UserManager um = new UserManager(new FileManager());
            DonationManager dm = new DonationManager(new FileManager());
            RequestManager rm = new RequestManager(new FileManager());
            AssignmentManager am = new AssignmentManager(new FileManager());
            DonationHistory dh = new DonationHistory(new FileManager());

            User createdUser = um.login("menu_test_donor", "menuPass123");
            assertCondition(createdUser != null && "Menu Test Kitchen".equals(createdUser.getName()),
                    "Registered Donor 'menu_test_donor' persisted with PBKDF2 auth");

            FoodDonation createdDon = dm.getDonationById(expectedDonId);
            assertCondition(createdDon != null && createdDon.getQuantity() == 15
                    && createdDon.getStatus() == DonationStatus.AVAILABLE,
                    "Donation #" + expectedDonId + " updated (35 -> allocated 20 -> 15 remaining) in MySQL");

            DonationRequest createdReq = rm.getRequestById(expectedReqId);
            assertCondition(createdReq != null && "DELIVERED".equals(createdReq.getStatus()),
                    "Request #" + expectedReqId + " persisted with DELIVERED status in MySQL");

            VolunteerAssignment createdAssign = am.getAssignmentById(expectedAssignId);
            assertCondition(createdAssign != null && createdAssign.getStatus() == DonationStatus.DELIVERED,
                    "Assignment #" + expectedAssignId + " persisted with DELIVERED status in MySQL");

            Volunteer rahul = (Volunteer) um.getUserById(6);
            assertCondition(rahul != null && rahul.isAvailable(),
                    "Volunteer #6 (Rahul) released back to available=true in MySQL");

            boolean hasHist = false;
            for (String h : dh.getHistoryRecords()) {
                if (h.contains("Donation #" + expectedDonId)) {
                    hasHist = true;
                    break;
                }
            }
            assertCondition(hasHist, "Delivery history for Donation #" + expectedDonId + " persisted in MySQL");

            // Verify all original CSV files remained byte-for-byte unchanged
            for (int i = 0; i < DATA_FILES.length; i++) {
                String after = fileSha256(new File(DATA_FILES[i]));
                assertCondition(csvBefore.get(i).equals(after), "Original CSV backup untouched: " + DATA_FILES[i]);
            }
        } finally {
            // Clean up synthetic test records from MySQL in reverse FK order
            try (Connection conn = DBConnection.getConnection()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM donation_history WHERE record_text LIKE ? OR record_text LIKE ?")) {
                    ps.setString(1, "%Assignment #" + expectedAssignId + "%");
                    ps.setString(2, "%Donation #" + expectedDonId + "%");
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM volunteer_assignments WHERE assignment_id = ?")) {
                    ps.setInt(1, expectedAssignId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM donation_requests WHERE request_id = ?")) {
                    ps.setInt(1, expectedReqId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM food_donations WHERE donation_id = ?")) {
                    ps.setInt(1, expectedDonId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM users WHERE username = 'menu_test_donor'")) {
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET is_available = TRUE WHERE user_id = 6")) {
                    ps.executeUpdate();
                }
                System.out.println("\n[Cleanup] Removed MainMenuJdbcTest synthetic rows from MySQL.");
            }
        }

        System.out.println("\n==========================================================");
        System.out.println("  ALL STAGE 5 MAINMENU END-TO-END TESTS PASSED!           ");
        System.out.println("==========================================================");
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
