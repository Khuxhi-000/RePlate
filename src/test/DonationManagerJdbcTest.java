package test;

import manager.DonationManager;
import model.*;
import service.DonationExpiryChecker;
import service.DonationMatcher;
import service.FoodSearch;
import util.DBConnection;
import util.FileManager;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Stage 4 (Step 2) verification test for DonationManager JDBC integration.
 */
public class DonationManagerJdbcTest {

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("    REPLATE STAGE 4: DONATIONMANAGER JDBC TEST SUITE      ");
        System.out.println("==========================================================");

        String donationsCsvBefore = fileSha256(new File("data/donations.txt"));
        FileManager fm = new FileManager();

        // Record original statuses of migrated donations 101-104 to restore after expiry test
        Map<Integer, String> originalStatuses = new HashMap<>();
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT donation_id, status FROM food_donations WHERE donation_id IN (101, 102, 103, 104)");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                originalStatuses.put(rs.getInt("donation_id"), rs.getString("status"));
            }
        }

        try {
            // 1. Load all 4 existing migrated donations from MySQL
            System.out.println("\n[Test 1] Loading migrated donations from MySQL...");
            DonationManager donationManager = new DonationManager(fm);
            assertCondition(donationManager.getAllDonations().size() >= 4,
                    "Loaded at least 4 migrated donations (count: " + donationManager.getAllDonations().size() + ")");

            FoodDonation d101 = donationManager.getDonationById(101);
            FoodDonation d102 = donationManager.getDonationById(102);
            FoodDonation d103 = donationManager.getDonationById(103);
            FoodDonation d104 = donationManager.getDonationById(104);

            assertCondition(d101 != null && "Rice".equals(d101.getFoodItem().getName()) && d101.getQuantity() == 50,
                    "Donation #101 (Rice, 50, Chandigarh) loaded accurately");
            assertCondition(d102 != null && "Bread".equals(d102.getFoodItem().getName()) && d102.getQuantity() == 30,
                    "Donation #102 (Bread, 30, Mohali) loaded accurately");
            assertCondition(d103 != null && "Cooked Food".equals(d103.getFoodItem().getName()) && d103.getQuantity() == 40,
                    "Donation #103 (Cooked Food, 40, Ludhiana) loaded accurately");
            assertCondition(d104 != null && "Fruits".equals(d104.getFoodItem().getName()) && d104.getQuantity() == 25,
                    "Donation #104 (Fruits, 25, Chandigarh) loaded accurately");

            // 2. Test adding a new donation
            System.out.println("\n[Test 2] Adding new donation to MySQL...");
            String today = LocalDate.now().toString();
            int testDonId = 950;
            FoodDonation newDon = new FoodDonation(testDonId, 2, "ABC College Mess",
                    new FoodItem("JDBC Test Pulao", FoodCategory.COOKED_FOOD, true),
                    45, "05:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(newDon);

            FoodDonation fetched = donationManager.getDonationById(testDonId);
            assertCondition(fetched != null && fetched.getQuantity() == 45,
                    "Donation #950 added and retrieved with 45 packets");

            // 3. Verify FoodSearch and DonationMatcher still work cleanly
            System.out.println("\n[Test 3] Verifying FoodSearch & DonationMatcher compatibility...");
            ArrayList<FoodDonation> searchResults = FoodSearch.searchByName("Pulao", donationManager.getAvailableDonations());
            assertCondition(!searchResults.isEmpty(), "FoodSearch found active donation #950");

            DonationMatcher matcher = new DonationMatcher();
            DonationRequest sampleReq = new DonationRequest(950, 4, "Helping Hands NGO",
                    FoodCategory.COOKED_FOOD, 20, "Chandigarh", RequestPriority.HIGH, "PENDING", today);
            FoodDonation matched = matcher.findBestMatch(sampleReq, donationManager.getAvailableDonations());
            assertCondition(matched != null && matched.getDonationId() == testDonId,
                    "DonationMatcher matched active donation #950");

            // 4. Test updating quantity and status
            System.out.println("\n[Test 4] Updating donation quantity and status in MySQL...");
            assertCondition(donationManager.updateDonationQuantity(testDonId, 20),
                    "Updated donation #950 quantity to 20");
            assertCondition(donationManager.updateDonationStatus(testDonId, DonationStatus.PICKED_UP),
                    "Updated donation #950 status to PICKED_UP");

            // 5. Test cancellation (and donor ownership check)
            System.out.println("\n[Test 5] Testing donation cancellation & donor check...");
            int cancelDonId = 951;
            FoodDonation cancelDon = new FoodDonation(cancelDonId, 3, "Green Leaf Restaurant",
                    new FoodItem("JDBC Test Sandwich", FoodCategory.BAKERY, true),
                    15, "04:00 PM", "11:59 PM", "Mohali", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(cancelDon);
            assertCondition(!donationManager.cancelDonation(cancelDonId, 2),
                    "Donor #2 cannot cancel Donor #3's donation");
            assertCondition(donationManager.cancelDonation(cancelDonId, 3),
                    "Donor #3 cancelled donation #951 successfully");

            // 6. Test expiry handling (via DonationExpiryChecker thread)
            System.out.println("\n[Test 6] Testing background expiry check & MySQL persistence...");
            int expDonId = 952;
            FoodDonation expiredDon = new FoodDonation(expDonId, 2, "ABC College Mess",
                    new FoodItem("JDBC Test Old Curry", FoodCategory.COOKED_FOOD, true),
                    10, "08:00 AM", "12:00 PM", "Chandigarh", DonationStatus.AVAILABLE,
                    LocalDate.now().minusDays(1).toString());
            donationManager.addDonation(expiredDon);

            DonationExpiryChecker checker = new DonationExpiryChecker(donationManager, 100);
            checker.setDaemon(true);
            checker.start();
            Thread.sleep(300);
            checker.stopChecker();

            FoodDonation afterExpiry = donationManager.getDonationById(expDonId);
            assertCondition(afterExpiry != null && afterExpiry.getStatus() == DonationStatus.EXPIRED,
                    "Background thread marked outdated donation #952 as EXPIRED");

            // 7. Test foreign key validation (non-existent donorId)
            System.out.println("\n[Test 7] Testing foreign key validation for invalid donor_id...");
            int countBeforeInvalid = donationManager.getAllDonations().size();
            FoodDonation invalidDonorDon = new FoodDonation(953, 9999, "Ghost Donor",
                    new FoodItem("Ghost Food", FoodCategory.OTHER, true),
                    10, "05:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(invalidDonorDon);
            assertCondition(donationManager.getAllDonations().size() == countBeforeInvalid
                    && donationManager.getDonationById(953) == null,
                    "Donation with non-existent donor_id=9999 rejected by FK and not added to inventory");

            // 8. Reload DonationManager (simulate app restart) & verify no duplicates
            System.out.println("\n[Test 8] Simulating restart (reloading DonationManager from MySQL)...");
            int totalBeforeReload = donationManager.getAllDonations().size();
            DonationManager reloaded = new DonationManager(new FileManager());
            assertCondition(reloaded.getAllDonations().size() == totalBeforeReload,
                    "Reloaded exact donation count (" + totalBeforeReload + ") with zero duplicates");

            FoodDonation r950 = reloaded.getDonationById(testDonId);
            FoodDonation r951 = reloaded.getDonationById(cancelDonId);
            FoodDonation r952 = reloaded.getDonationById(expDonId);

            assertCondition(r950 != null && r950.getQuantity() == 20 && r950.getStatus() == DonationStatus.PICKED_UP,
                    "Donation #950 quantity (20) and status (PICKED_UP) persisted across restart");
            assertCondition(r951 != null && r951.getStatus() == DonationStatus.CANCELLED,
                    "Donation #951 status (CANCELLED) persisted across restart");
            assertCondition(r952 != null && r952.getStatus() == DonationStatus.EXPIRED,
                    "Donation #952 status (EXPIRED) persisted across restart");

            // 9. Verify data/donations.txt remains byte-for-byte unchanged
            System.out.println("\n[Test 9] Verifying data/donations.txt remains untouched...");
            String donationsCsvAfter = fileSha256(new File("data/donations.txt"));
            assertCondition(donationsCsvBefore.equals(donationsCsvAfter),
                    "data/donations.txt untouched (SHA-256 unchanged)");

        } finally {
            // Clean up temporary test donations (>= 950) and restore original statuses of 101-104
            try (Connection conn = DBConnection.getConnection()) {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM food_donations WHERE donation_id >= 950")) {
                    int removed = del.executeUpdate();
                    System.out.println("\n[Cleanup] Removed " + removed + " temporary test donation(s) from MySQL.");
                }
                try (PreparedStatement restore = conn.prepareStatement("UPDATE food_donations SET status = ? WHERE donation_id = ?")) {
                    for (Map.Entry<Integer, String> entry : originalStatuses.entrySet()) {
                        restore.setString(1, entry.getValue());
                        restore.setInt(2, entry.getKey());
                        restore.executeUpdate();
                    }
                }
            }
        }

        System.out.println("\n==========================================================");
        System.out.println("  ALL STAGE 4 DONATIONMANAGER TESTS PASSED SUCCESSFULLY!  ");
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
