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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Stage 4 (Step 5) verification test for DistributionManager JDBC integration.
 */
public class DistributionManagerJdbcTest {

    private static final String[] DATA_FILES = {
        "data/users.txt",
        "data/donations.txt",
        "data/requests.txt",
        "data/assignments.txt",
        "data/history.txt"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("   REPLATE STAGE 4: DISTRIBUTIONMANAGER JDBC TEST SUITE   ");
        System.out.println("==========================================================");

        List<String> csvBefore = new ArrayList<>();
        for (String path : DATA_FILES) {
            csvBefore.add(fileSha256(new File(path)));
        }

        FileManager fm = new FileManager();
        int fullDonId = 970;
        int fullReqId = 970;
        int partialDonId = 971;
        int partialReqId = 971;
        int failTestDonId = 972;
        int failTestReqId = 972;
        List<Integer> createdAssignIds = new ArrayList<>();

        try {
            UserManager userManager = new UserManager(fm);
            DonationManager donationManager = new DonationManager(fm);
            RequestManager requestManager = new RequestManager(fm);
            AssignmentManager assignmentManager = new AssignmentManager(fm);

            // In-memory DonationHistory wrapper so data/history.txt backup stays untouched
            DonationHistory testHistory = new DonationHistory(fm) {
                @Override
                public void addRecord(String record) {
                    getHistoryRecords().add(record);
                }
            };

            DistributionManager distributionManager = new DistributionManager(
                    assignmentManager, donationManager, userManager, requestManager, testHistory, fm);

            // 1. Existing assignments load cleanly
            System.out.println("\n[Test 1] Verifying existing assignments load cleanly...");
            int initialAssignCount = assignmentManager.getAllAssignments().size();
            assertCondition(initialAssignCount >= 0, "AssignmentManager loaded " + initialAssignCount + " existing record(s)");

            // 2. Full allocation workflow: Donation #970 (30 pkts) -> Request #970 (30 pkts) -> Qty becomes 0
            System.out.println("\n[Test 2] Testing full-allocation pickup & delivery workflow...");
            String today = LocalDate.now().toString();
            FoodDonation fullDon = new FoodDonation(fullDonId, 2, "ABC College Mess",
                    new FoodItem("JDBC Dist Khichdi", FoodCategory.COOKED_FOOD, true),
                    30, "04:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(fullDon);

            DonationRequest fullReq = new DonationRequest(fullReqId, 4, "Helping Hands NGO",
                    FoodCategory.COOKED_FOOD, 30, "Chandigarh", RequestPriority.HIGH, "PENDING", today);
            requestManager.createRequest(fullReq);

            DonationMatcher matcher = new DonationMatcher();
            int allocatedFull = matcher.allocateQuantity(fullDon, fullReq);
            donationManager.save();
            requestManager.save();
            assertCondition(allocatedFull == 30 && fullDon.getQuantity() == 0 && fullDon.getStatus() == DonationStatus.RESERVED,
                    "Full allocation left 0 packets and marked donation #970 RESERVED");

            Volunteer rahul = (Volunteer) userManager.getUserById(6);
            VolunteerAssignment fullAssign = assignmentManager.createAssignment(
                    fullDonId, fullReqId, rahul, fullDon, fullReq, allocatedFull);
            assertCondition(fullAssign != null && !rahul.isAvailable(),
                    "Created assignment #" + fullAssign.getAssignmentId() + " and marked Volunteer #6 busy");
            createdAssignIds.add(fullAssign.getAssignmentId());

            // 2a. Invalid state check: completeDelivery before pickup must fail
            assertCondition(!distributionManager.completeDelivery(fullAssign.getAssignmentId(), "06:00 PM", "Sister Mary"),
                    "Delivery before pickup cleanly rejected");
            assertCondition(fullAssign.getStatus() == DonationStatus.RESERVED,
                    "Assignment status remained RESERVED after rejected delivery");

            // 2b. Complete Pickup
            assertCondition(distributionManager.completePickup(fullAssign.getAssignmentId(), "05:30 PM", "Thermal box used"),
                    "Pickup completed for assignment #" + fullAssign.getAssignmentId());
            assertCondition(fullAssign.getStatus() == DonationStatus.PICKED_UP
                    && fullDon.getStatus() == DonationStatus.PICKED_UP,
                    "Both assignment and 0-qty donation transitioned to PICKED_UP");

            // 2c. Complete Delivery
            assertCondition(distributionManager.completeDelivery(fullAssign.getAssignmentId(), "06:15 PM", "Sister Mary"),
                    "Delivery completed for assignment #" + fullAssign.getAssignmentId());
            assertCondition(fullAssign.getStatus() == DonationStatus.DELIVERED
                    && fullDon.getStatus() == DonationStatus.DELIVERED
                    && "DELIVERED".equals(fullReq.getStatus())
                    && rahul.isAvailable(),
                    "Assignment/Donation/Request transitioned to DELIVERED and Volunteer #6 released (available=true)");

            // 3. Partial allocation workflow: Donation #971 (50 pkts) -> Request #971 (20 pkts) -> 30 pkts remain AVAILABLE
            System.out.println("\n[Test 3] Testing partial-allocation pickup & delivery workflow...");
            FoodDonation partialDon = new FoodDonation(partialDonId, 3, "Green Leaf Restaurant",
                    new FoodItem("JDBC Dist Rotis", FoodCategory.COOKED_FOOD, true),
                    50, "04:00 PM", "11:59 PM", "Mohali", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(partialDon);

            DonationRequest partialReq = new DonationRequest(partialReqId, 4, "Helping Hands NGO",
                    FoodCategory.COOKED_FOOD, 20, "Chandigarh", RequestPriority.MEDIUM, "PENDING", today);
            requestManager.createRequest(partialReq);

            int allocatedPartial = matcher.allocateQuantity(partialDon, partialReq);
            donationManager.save();
            requestManager.save();
            assertCondition(allocatedPartial == 20 && partialDon.getQuantity() == 30
                    && partialDon.getStatus() == DonationStatus.AVAILABLE,
                    "Partial allocation left 30 packets AVAILABLE in donation #971");

            Volunteer aman = (Volunteer) userManager.getUserById(7);
            VolunteerAssignment partialAssign = assignmentManager.createAssignment(
                    partialDonId, partialReqId, aman, partialDon, partialReq, allocatedPartial);
            createdAssignIds.add(partialAssign.getAssignmentId());

            assertCondition(distributionManager.completePickup(partialAssign.getAssignmentId(), "05:45 PM", "Ok"),
                    "Partial-allocation pickup succeeded");
            assertCondition(partialAssign.getStatus() == DonationStatus.PICKED_UP
                    && partialDon.getStatus() == DonationStatus.AVAILABLE,
                    "Assignment PICKED_UP while donation #971 with remaining 30 pkts stayed AVAILABLE");

            assertCondition(distributionManager.completeDelivery(partialAssign.getAssignmentId(), "06:30 PM", "Mr. Verma"),
                    "Partial-allocation delivery succeeded");
            assertCondition(partialAssign.getStatus() == DonationStatus.DELIVERED
                    && partialDon.getStatus() == DonationStatus.AVAILABLE
                    && "DELIVERED".equals(partialReq.getStatus())
                    && aman.isAvailable(),
                    "Assignment & Request DELIVERED, Volunteer #7 released, remaining 30 pkts stay AVAILABLE");

            // 4. Invalid / missing assignment IDs
            System.out.println("\n[Test 4] Testing invalid/missing assignment IDs...");
            assertCondition(!distributionManager.completePickup(9999, "05:00 PM", "None"),
                    "Missing assignment ID 9999 rejected on pickup");
            assertCondition(!distributionManager.completeDelivery(9999, "06:00 PM", "None"),
                    "Missing assignment ID 9999 rejected on delivery");

            // 5. Failed DB operation must not leave inconsistent in-memory state
            System.out.println("\n[Test 5] Testing failed DB update does not corrupt in-memory state...");
            FoodDonation failDon = new FoodDonation(failTestDonId, 2, "ABC College Mess",
                    new FoodItem("JDBC Fail Test", FoodCategory.BAKERY, true),
                    10, "04:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today);
            donationManager.addDonation(failDon);
            DonationRequest failReq = new DonationRequest(failTestReqId, 4, "Helping Hands NGO",
                    FoodCategory.BAKERY, 10, "Chandigarh", RequestPriority.LOW, "PENDING", today);
            requestManager.createRequest(failReq);
            matcher.allocateQuantity(failDon, failReq);
            donationManager.save();
            requestManager.save();

            VolunteerAssignment failAssign = assignmentManager.createAssignment(
                    failTestDonId, failTestReqId, rahul, failDon, failReq, 10);
            createdAssignIds.add(failAssign.getAssignmentId());

            // Simulate DB divergence: remove/cancel the assignment row directly in MySQL behind cache's back
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "UPDATE volunteer_assignments SET status = 'CANCELLED' WHERE assignment_id = ?")) {
                ps.setInt(1, failAssign.getAssignmentId());
                ps.executeUpdate();
            }

            // Now completePickup should fail and roll back in DB, leaving in-memory status untouched (RESERVED)
            boolean failPickupResult = distributionManager.completePickup(failAssign.getAssignmentId(), "07:00 PM", "Test");
            assertCondition(!failPickupResult, "Pickup rejected when DB assignment row was no longer RESERVED");
            assertCondition(failAssign.getStatus() == DonationStatus.RESERVED
                    && failDon.getStatus() == DonationStatus.RESERVED,
                    "In-memory assignment and donation status remained consistent (RESERVED, not PICKED_UP) after DB failure");

            // 6. Reloading all managers from MySQL persists transitions with zero duplicates
            System.out.println("\n[Test 6] Simulating restart (reloading all managers from MySQL)...");
            int assignCountBefore = assignmentManager.getAllAssignments().size();
            UserManager rUsers = new UserManager(new FileManager());
            DonationManager rDonations = new DonationManager(new FileManager());
            RequestManager rRequests = new RequestManager(new FileManager());
            AssignmentManager rAssignments = new AssignmentManager(new FileManager());

            assertCondition(rAssignments.getAllAssignments().size() == assignCountBefore,
                    "Reloaded exact assignment count (" + assignCountBefore + ") with zero duplicates");

            VolunteerAssignment reloadedFull = rAssignments.getAssignmentById(fullAssign.getAssignmentId());
            FoodDonation reloadedFullDon = rDonations.getDonationById(fullDonId);
            DonationRequest reloadedFullReq = rRequests.getRequestById(fullReqId);
            Volunteer reloadedRahul = (Volunteer) rUsers.getUserById(6);

            assertCondition(reloadedFull != null && reloadedFull.getStatus() == DonationStatus.DELIVERED,
                    "Reloaded assignment #" + fullAssign.getAssignmentId() + " has status DELIVERED in MySQL");
            assertCondition(reloadedFullDon != null && reloadedFullDon.getStatus() == DonationStatus.DELIVERED,
                    "Reloaded donation #970 has status DELIVERED in MySQL");
            assertCondition(reloadedFullReq != null && "DELIVERED".equals(reloadedFullReq.getStatus()),
                    "Reloaded request #970 has status DELIVERED in MySQL");
            assertCondition(reloadedRahul != null && !reloadedRahul.isAvailable(),
                    "Reloaded Volunteer #6 availability reflects failAssign active state in MySQL");

            Volunteer reloadedAman = (Volunteer) rUsers.getUserById(7);
            assertCondition(reloadedAman != null && reloadedAman.isAvailable(),
                    "Reloaded Volunteer #7 released back to available=true in MySQL after delivery");

            // 7. Verify all original CSV files remain byte-for-byte unchanged
            System.out.println("\n[Test 7] Verifying all original CSV files in data/ remain untouched...");
            for (int i = 0; i < DATA_FILES.length; i++) {
                String after = fileSha256(new File(DATA_FILES[i]));
                assertCondition(csvBefore.get(i).equals(after), "Original backup untouched: " + DATA_FILES[i]);
            }

        } finally {
            // Clean up synthetic test records in reverse FK order and restore volunteer availability
            try (Connection conn = DBConnection.getConnection()) {
                for (Integer aId : createdAssignIds) {
                    try (PreparedStatement del = conn.prepareStatement("DELETE FROM volunteer_assignments WHERE assignment_id = ?")) {
                        del.setInt(1, aId);
                        del.executeUpdate();
                    }
                }
                try (PreparedStatement delDon = conn.prepareStatement("DELETE FROM food_donations WHERE donation_id IN (?, ?, ?)")) {
                    delDon.setInt(1, fullDonId);
                    delDon.setInt(2, partialDonId);
                    delDon.setInt(3, failTestDonId);
                    delDon.executeUpdate();
                }
                try (PreparedStatement delReq = conn.prepareStatement("DELETE FROM donation_requests WHERE request_id IN (?, ?, ?)")) {
                    delReq.setInt(1, fullReqId);
                    delReq.setInt(2, partialReqId);
                    delReq.setInt(3, failTestReqId);
                    delReq.executeUpdate();
                }
                try (PreparedStatement resetVol = conn.prepareStatement("UPDATE users SET is_available = TRUE WHERE user_id IN (6, 7)")) {
                    resetVol.executeUpdate();
                }
                System.out.println("\n[Cleanup] Removed temporary test records and restored volunteer availability.");
            }
        }

        System.out.println("\n==========================================================");
        System.out.println(" ALL STAGE 4 DISTRIBUTIONMANAGER TESTS PASSED!            ");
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
