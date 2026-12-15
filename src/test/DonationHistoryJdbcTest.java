package test;

import manager.*;
import model.*;
import service.DonationHistory;
import service.DonationMatcher;
import util.DBConnection;
import util.FileManager;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.Base64;

/**
 * Stage 4 (Step 6) verification test for DonationHistory JDBC integration.
 */
public class DonationHistoryJdbcTest {

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("    REPLATE STAGE 4: DONATIONHISTORY JDBC TEST SUITE      ");
        System.out.println("==========================================================");

        String historyCsvBefore = fileSha256(new File("data/history.txt"));
        FileManager fm = new FileManager();

        String testMarker = "[JDBC_HISTORY_TEST]";
        int tempDonId = 980;
        int tempReqId = 980;
        Integer tempAssignId = null;

        try {
            // 1. Existing history records load from MySQL
            System.out.println("\n[Test 1] Loading existing history records from MySQL...");
            DonationHistory history = new DonationHistory(fm);
            int initialCount = history.getHistoryRecords().size();
            assertCondition(initialCount >= 1,
                    "Loaded migrated history record(s) from MySQL (count: " + initialCount + ")");
            assertCondition(history.getHistoryRecords().get(0).contains("System Initialized"),
                    "First migrated history entry preserved in chronological order");

            // 2. Insert new history record via PreparedStatement
            System.out.println("\n[Test 2] Inserting new history record into MySQL...");
            String sampleEntry = testMarker + " Manual audit log entry at " + LocalDate.now();
            history.addRecord(sampleEntry);
            assertCondition(history.getHistoryRecords().size() == initialCount + 1
                    && history.getHistoryRecords().contains(sampleEntry),
                    "New history entry persisted and added to in-memory list");

            // 3. Duplicate prevention
            System.out.println("\n[Test 3] Testing duplicate history record prevention...");
            history.addRecord(sampleEntry);
            assertCondition(history.getHistoryRecords().size() == initialCount + 1,
                    "Duplicate entry was not added twice in memory");

            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM donation_history WHERE record_text = ?")) {
                ps.setString(1, sampleEntry);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    assertCondition(rs.getInt(1) == 1, "Only 1 row exists in MySQL for the record (no duplicate)");
                }
            }

            // 4. Failed DB insert must NOT falsely mutate in-memory collection
            System.out.println("\n[Test 4] Testing failed DB insert leaves in-memory state consistent...");
            int countBeforeFail = history.getHistoryRecords().size();
            history.addRecord("   "); // Blank record rejected
            assertCondition(history.getHistoryRecords().size() == countBeforeFail,
                    "Blank record rejected without adding to memory");

            StringBuilder tooLong = new StringBuilder();
            for (int i = 0; i < 600; i++) {
                tooLong.append("X");
            }
            history.addRecord(tooLong.toString()); // Exceeds VARCHAR(500), triggers SQLException
            assertCondition(history.getHistoryRecords().size() == countBeforeFail,
                    "Over-length SQL error record was NOT falsely added to in-memory historyRecords");

            // 5. DistributionManager compatibility using real JDBC DonationHistory
            System.out.println("\n[Test 5] Testing DistributionManager logging compatibility...");
            UserManager userManager = new UserManager(fm);
            DonationManager donationManager = new DonationManager(fm);
            RequestManager requestManager = new RequestManager(fm);
            AssignmentManager assignmentManager = new AssignmentManager(fm);
            DistributionManager distributionManager = new DistributionManager(
                    assignmentManager, donationManager, userManager, requestManager, history, fm);

            String today = LocalDate.now().toString();
            FoodDonation don = new FoodDonation(tempDonId, 2, "ABC College Mess",
                    new FoodItem("JDBC Hist Dal", FoodCategory.COOKED_FOOD, true),
                    25, "04:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(don);

            DonationRequest req = new DonationRequest(tempReqId, 4, "Helping Hands NGO",
                    FoodCategory.COOKED_FOOD, 25, "Chandigarh", RequestPriority.HIGH, "PENDING", today);
            requestManager.createRequest(req);

            new DonationMatcher().allocateQuantity(don, req);
            donationManager.save();
            requestManager.save();

            Volunteer rahul = (Volunteer) userManager.getUserById(6);
            VolunteerAssignment assign = assignmentManager.createAssignment(
                    tempDonId, tempReqId, rahul, don, req, 25);
            tempAssignId = assign.getAssignmentId();

            assertCondition(distributionManager.completePickup(tempAssignId, "05:15 PM", "Ok"),
                    "DistributionManager pickup logged via JDBC DonationHistory");
            assertCondition(distributionManager.completeDelivery(tempAssignId, "05:50 PM", "Sister Mary"),
                    "DistributionManager delivery logged via JDBC DonationHistory");

            // 6. Reload DonationHistory and verify persistence & ordering
            System.out.println("\n[Test 6] Simulating restart (reloading DonationHistory from MySQL)...");
            int expectedTotal = history.getHistoryRecords().size();
            DonationHistory reloaded = new DonationHistory(new FileManager());
            assertCondition(reloaded.getHistoryRecords().size() == expectedTotal,
                    "Reloaded exact history count (" + expectedTotal + ") with zero duplicates");

            boolean hasSample = false;
            boolean hasPickup = false;
            boolean hasDelivery = false;
            for (String rec : reloaded.getHistoryRecords()) {
                if (rec.equals(sampleEntry)) hasSample = true;
                if (rec.contains("PICKUP: Assignment #" + tempAssignId)) hasPickup = true;
                if (rec.contains("DELIVERED: Donation #" + tempDonId)) hasDelivery = true;
            }
            assertCondition(hasSample && hasPickup && hasDelivery,
                    "Reloaded MySQL history contains sample, pickup, and delivery records");

            // 7. Verify data/history.txt remains byte-for-byte unchanged
            System.out.println("\n[Test 7] Verifying data/history.txt remains untouched...");
            String historyCsvAfter = fileSha256(new File("data/history.txt"));
            assertCondition(historyCsvBefore.equals(historyCsvAfter),
                    "data/history.txt untouched (SHA-256 unchanged)");

        } finally {
            try (Connection conn = DBConnection.getConnection()) {
                try (PreparedStatement delHist = conn.prepareStatement(
                        "DELETE FROM donation_history WHERE record_text LIKE ? OR record_text LIKE ? OR record_text LIKE ?")) {
                    delHist.setString(1, testMarker + "%");
                    delHist.setString(2, "%Assignment #" + (tempAssignId != null ? tempAssignId : -1) + "%");
                    delHist.setString(3, "%Donation #" + tempDonId + "%");
                    delHist.executeUpdate();
                }
                if (tempAssignId != null) {
                    try (PreparedStatement delAssign = conn.prepareStatement("DELETE FROM volunteer_assignments WHERE assignment_id = ?")) {
                        delAssign.setInt(1, tempAssignId);
                        delAssign.executeUpdate();
                    }
                }
                try (PreparedStatement delDon = conn.prepareStatement("DELETE FROM food_donations WHERE donation_id = ?")) {
                    delDon.setInt(1, tempDonId);
                    delDon.executeUpdate();
                }
                try (PreparedStatement delReq = conn.prepareStatement("DELETE FROM donation_requests WHERE request_id = ?")) {
                    delReq.setInt(1, tempReqId);
                    delReq.executeUpdate();
                }
                try (PreparedStatement resetVol = conn.prepareStatement("UPDATE users SET is_available = TRUE WHERE user_id = 6")) {
                    resetVol.executeUpdate();
                }
                System.out.println("\n[Cleanup] Removed temporary history, assignment, donation, and request records.");
            }
        }

        System.out.println("\n==========================================================");
        System.out.println("  ALL STAGE 4 DONATIONHISTORY TESTS PASSED SUCCESSFULLY!  ");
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
