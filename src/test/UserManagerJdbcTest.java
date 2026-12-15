package test;

import manager.UserManager;
import model.*;
import util.DBConnection;
import util.FileManager;
import util.PasswordUtil;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Base64;

/**
 * Stage 4 verification test for UserManager JDBC integration.
 */
public class UserManagerJdbcTest {

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================");
        System.out.println("      REPLATE STAGE 4: USERMANAGER JDBC TEST SUITE        ");
        System.out.println("==========================================================");

        String usersCsvBefore = fileSha256(new File("data/users.txt"));
        FileManager fm = new FileManager();

        try {
            // 1. Load all 7 migrated users from MySQL
            System.out.println("\n[Test 1] Loading migrated users from MySQL...");
            UserManager userManager = new UserManager(fm);
            assertCondition(userManager.getAllUsers().size() >= 7,
                    "Loaded at least 7 migrated users (count: " + userManager.getAllUsers().size() + ")");

            User admin = userManager.getUserById(1);
            User donor = userManager.getUserById(2);
            User ngo = userManager.getUserById(4);
            User vol = userManager.getUserById(6);

            assertCondition(admin instanceof Admin && "ADM-001".equals(((Admin) admin).getAdminCode()),
                    "Admin #1 role-specific adminCode preserved");
            assertCondition(donor instanceof Donor && "College Mess".equals(((Donor) donor).getOrganizationType()),
                    "Donor #2 role-specific organizationType preserved");
            assertCondition(ngo instanceof NGO && "NGO-CH-101".equals(((NGO) ngo).getRegistrationNumber())
                    && ((NGO) ngo).getPeopleServedCount() == 120,
                    "NGO #4 role-specific regNo and peopleServedCount preserved");
            assertCondition(vol instanceof Volunteer && "Bike".equals(((Volunteer) vol).getVehicleType()),
                    "Volunteer #6 role-specific vehicleType preserved");

            // 2. Login using existing migrated accounts (PBKDF2 verification)
            System.out.println("\n[Test 2] Testing login with migrated accounts...");
            assertCondition(userManager.login("admin", "admin123") != null, "Migrated Admin login succeeded");
            assertCondition(userManager.login("abcmess", "pass123") != null, "Migrated Donor login succeeded");
            assertCondition(userManager.login("helpinghands", "pass123") != null, "Migrated NGO login succeeded");
            assertCondition(userManager.login("rahul", "pass123") != null, "Migrated Volunteer login succeeded");

            // 3. Incorrect passwords rejected
            System.out.println("\n[Test 3] Testing incorrect passwords...");
            assertCondition(userManager.login("admin", "wrongpass") == null, "Wrong password rejected for admin");
            assertCondition(userManager.login("nonexistent_user", "pass123") == null, "Non-existent username rejected");

            // 4. Duplicate registration rejected
            System.out.println("\n[Test 4] Testing duplicate username rejection...");
            assertCondition(userManager.isUsernameTaken("abcmess"), "isUsernameTaken('abcmess') returns true");
            assertCondition(userManager.isUsernameTaken("ABCMESS"), "Case-insensitive duplicate check works");
            Donor dupDonor = new Donor(userManager.getNextUserId(), "Dup Mess", "dup@mess.edu",
                    "9811122233", "Chandigarh", "abcmess", "secret123", "Mess");
            assertCondition(!userManager.registerUser(dupDonor), "Duplicate username registration rejected");

            // 5. Register each supported user role
            System.out.println("\n[Test 5] Registering each supported user role in MySQL...");
            int id1 = userManager.getNextUserId();
            Donor testDonor = new Donor(id1, "JDBC Test Hotel", "jdbchotel@test.com", "9876500001",
                    "Chandigarh", "jdbc_test_donor", "donorPass!1", "Hotel");
            assertCondition(userManager.registerUser(testDonor), "Registered new Donor (ID: " + id1 + ")");

            int id2 = userManager.getNextUserId();
            NGO testNgo = new NGO(id2, "JDBC Test NGO", "jdbcngo@test.org", "9876500002",
                    "Mohali", "jdbc_test_ngo", "ngoPass!2", "NGO-CH-909", 200);
            assertCondition(userManager.registerUser(testNgo), "Registered new NGO (ID: " + id2 + ")");

            int id3 = userManager.getNextUserId();
            Volunteer testVol = new Volunteer(id3, "JDBC Test Volunteer", "jdbcvol@test.com", "9876500003",
                    "Ludhiana", "jdbc_test_vol", "volPass!3", "Scooter", true);
            assertCondition(userManager.registerUser(testVol), "Registered new Volunteer (ID: " + id3 + ")");

            int id4 = userManager.getNextUserId();
            Admin testAdmin = new Admin(id4, "JDBC Test Admin", "jdbcadm@test.org", "9876500004",
                    "Barnala", "jdbc_test_admin", "admPass!4", "ADM-999");
            assertCondition(userManager.registerUser(testAdmin), "Registered new Admin (ID: " + id4 + ")");

            // 6. Test updates to user info & volunteer availability
            System.out.println("\n[Test 6] Testing user & volunteer availability updates in MySQL...");
            assertCondition(userManager.updateVolunteerAvailability(id3, false),
                    "Updated Volunteer availability to false in MySQL");
            testDonor.setAddress("Mohali");
            assertCondition(userManager.updateUser(testDonor), "Updated Donor address in MySQL");

            // Also test save() sync
            testVol.setVehicleType("Electric Bike");
            userManager.save();

            // 7. Reopen application (new UserManager instance) and verify persistence from MySQL
            System.out.println("\n[Test 7] Simulating application restart (reloading UserManager from MySQL)...");
            UserManager reloaded = new UserManager(new FileManager());
            assertCondition(reloaded.login("jdbc_test_donor", "donorPass!1") != null, "Reloaded Donor login works");
            assertCondition(reloaded.login("jdbc_test_ngo", "ngoPass!2") != null, "Reloaded NGO login works");
            assertCondition(reloaded.login("jdbc_test_vol", "volPass!3") != null, "Reloaded Volunteer login works");
            assertCondition(reloaded.login("jdbc_test_admin", "admPass!4") != null, "Reloaded Admin login works");

            User reloadedDonor = reloaded.getUserById(id1);
            assertCondition(reloadedDonor != null && "Mohali".equals(reloadedDonor.getAddress()),
                    "Updated Donor address persisted across restart");

            User reloadedVol = reloaded.getUserById(id3);
            assertCondition(reloadedVol instanceof Volunteer
                    && !((Volunteer) reloadedVol).isAvailable()
                    && "Electric Bike".equals(((Volunteer) reloadedVol).getVehicleType()),
                    "Updated Volunteer availability and vehicleType persisted across restart");

            // 8. Verify NO plaintext passwords stored in MySQL or in-memory User objects
            System.out.println("\n[Test 8] Verifying no plaintext passwords exist in MySQL or memory...");
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement("SELECT username, password FROM users");
                 ResultSet rs = ps.executeQuery()) {
                int checked = 0;
                while (rs.next()) {
                    String uname = rs.getString("username");
                    String stored = rs.getString("password");
                    assertCondition(PasswordUtil.isHashed(stored),
                            "MySQL row for '" + uname + "' stores PBKDF2 hash (not plaintext)");
                    checked++;
                }
                assertCondition(checked >= 11, "Verified all " + checked + " rows in MySQL users table");
            }
            assertCondition(PasswordUtil.isHashed(reloadedDonor.getPassword()),
                    "In-memory User object holds hashed password, not plaintext");

            // 9. Verify data/users.txt remains completely untouched
            System.out.println("\n[Test 9] Verifying data/users.txt remains untouched...");
            String usersCsvAfter = fileSha256(new File("data/users.txt"));
            assertCondition(usersCsvBefore.equals(usersCsvAfter), "data/users.txt untouched (SHA-256 unchanged)");

        } finally {
            // Clean up synthetic test accounts so replate_db remains clean
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement del = conn.prepareStatement("DELETE FROM users WHERE username LIKE 'jdbc_test_%'")) {
                int removed = del.executeUpdate();
                System.out.println("\n[Cleanup] Removed " + removed + " temporary test user(s) from MySQL.");
            }
        }

        System.out.println("\n==========================================================");
        System.out.println("   ALL STAGE 4 USERMANAGER TESTS PASSED SUCCESSFULLY!     ");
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
