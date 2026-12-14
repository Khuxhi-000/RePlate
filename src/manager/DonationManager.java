package manager;

import model.*;
import util.DBConnection;
import util.FileManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;

/**
 * Manages operations on food donations backed by MySQL table food_donations via JDBC.
 * Keeps FoodInventory synchronized in memory for fast thread-safe searching, matching,
 * sorting, and background expiry checks.
 */
public class DonationManager {
    private FoodInventory inventory;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    private static final String SELECT_ALL_SQL =
            "SELECT donation_id, donor_id, donor_name, food_name, category, is_perishable, "
            + "quantity, preparation_time, expiry_time, location, status, created_at "
            + "FROM food_donations ORDER BY donation_id";

    public DonationManager(FileManager fileManager) {
        this.fileManager = fileManager;
        this.inventory = new FoodInventory();
        loadDonations();
    }

    /**
     * Loads all food donations from MySQL into FoodInventory.
     * Clears in-memory inventory first to avoid duplicates.
     * Never modifies data/donations.txt.
     */
    private synchronized void loadDonations() {
        inventory.clear();

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_ALL_SQL);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                FoodDonation donation = mapRowToDonation(rs);
                inventory.addDonation(donation);
            }

            if (inventory.getAllDonations().isEmpty()) {
                seedInitialDonations();
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error loading donations: " + e.getMessage());
        }
    }

    /**
     * Seeds initial sample donations into MySQL only if food_donations table is empty.
     */
    private void seedInitialDonations() {
        String today = LocalDate.now().toString();
        addDonation(new FoodDonation(101, 2, "ABC College Mess",
                new FoodItem("Rice", FoodCategory.COOKED_FOOD, true),
                50, "05:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today));

        addDonation(new FoodDonation(102, 3, "Green Leaf Restaurant",
                new FoodItem("Bread", FoodCategory.BAKERY, true),
                30, "04:00 PM", "11:59 PM", "Mohali", DonationStatus.AVAILABLE, today));

        addDonation(new FoodDonation(103, 2, "ABC College Mess",
                new FoodItem("Cooked Food", FoodCategory.COOKED_FOOD, true),
                40, "06:00 PM", "11:59 PM", "Ludhiana", DonationStatus.AVAILABLE, today));

        addDonation(new FoodDonation(104, 3, "Green Leaf Restaurant",
                new FoodItem("Fruits", FoodCategory.FRUITS, true),
                25, "02:00 PM", "11:59 PM", "Chandigarh", DonationStatus.AVAILABLE, today));
    }

    /**
     * Inserts a new donation into MySQL using PreparedStatement and updates FoodInventory.
     * Enforces valid donor_id foreign key and prevents duplicate IDs.
     */
    public synchronized void addDonation(FoodDonation donation) {
        if (donation == null || donation.getFoodItem() == null) {
            System.out.println(">> Error: Cannot add null donation or missing food item.");
            return;
        }

        boolean hasExplicitId = donation.getDonationId() > 0;
        String sqlWithId = "INSERT INTO food_donations (donation_id, donor_id, donor_name, food_name, category, "
                + "is_perishable, quantity, preparation_time, expiry_time, location, status, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String sqlAutoId = "INSERT INTO food_donations (donor_id, donor_name, food_name, category, "
                + "is_perishable, quantity, preparation_time, expiry_time, location, status, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = hasExplicitId
                     ? conn.prepareStatement(sqlWithId)
                     : conn.prepareStatement(sqlAutoId, Statement.RETURN_GENERATED_KEYS)) {

            int idx = 1;
            if (hasExplicitId) {
                stmt.setInt(idx++, donation.getDonationId());
            }
            stmt.setInt(idx++, donation.getDonorId());
            stmt.setString(idx++, donation.getDonorName());
            stmt.setString(idx++, donation.getFoodItem().getName());
            stmt.setString(idx++, donation.getFoodItem().getCategory().name());
            stmt.setBoolean(idx++, donation.getFoodItem().isPerishable());
            stmt.setInt(idx++, donation.getQuantity());
            stmt.setString(idx++, donation.getPreparationTime());
            stmt.setString(idx++, donation.getExpiryTime());
            stmt.setString(idx++, donation.getLocation());
            stmt.setString(idx++, donation.getStatus().name());
            stmt.setString(idx, donation.getCreatedAt());

            int rows = stmt.executeUpdate();
            if (rows > 0) {
                if (!hasExplicitId) {
                    try (ResultSet keys = stmt.getGeneratedKeys()) {
                        if (keys.next()) {
                            donation.setDonationId(keys.getInt(1));
                        }
                    }
                }
                inventory.addDonation(donation);
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            System.out.println(">> Database Constraint Error adding donation (invalid donor ID or duplicate donation ID): "
                    + e.getMessage());
        } catch (SQLException e) {
            System.out.println(">> Database Error adding donation: " + e.getMessage());
        }
    }

    public synchronized FoodDonation getDonationById(int id) {
        FoodDonation cached = inventory.getDonationById(id);
        if (cached != null) {
            return cached;
        }

        String sql = "SELECT donation_id, donor_id, donor_name, food_name, category, is_perishable, "
                + "quantity, preparation_time, expiry_time, location, status, created_at "
                + "FROM food_donations WHERE donation_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    FoodDonation d = mapRowToDonation(rs);
                    inventory.addDonation(d);
                    return d;
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error fetching donation by ID: " + e.getMessage());
        }
        return null;
    }

    public synchronized ArrayList<FoodDonation> getAllDonations() {
        return inventory.getAllDonations();
    }

    public synchronized ArrayList<FoodDonation> getAvailableDonations() {
        return inventory.getAvailableDonations();
    }

    public synchronized ArrayList<FoodDonation> getDonationsByDonor(int donorId) {
        ArrayList<FoodDonation> result = new ArrayList<>();
        for (FoodDonation d : inventory.getAllDonations()) {
            if (d.getDonorId() == donorId) {
                result.add(d);
            }
        }
        return result;
    }

    public synchronized boolean updateDonationQuantity(int donationId, int newQuantity) {
        if (newQuantity < 0) {
            return false;
        }
        FoodDonation d = getDonationById(donationId);
        if (d == null || d.getStatus() != DonationStatus.AVAILABLE) {
            return false;
        }

        DonationStatus targetStatus = (newQuantity == 0) ? DonationStatus.RESERVED : d.getStatus();
        String sql = "UPDATE food_donations SET quantity = ?, status = ? WHERE donation_id = ? AND status = 'AVAILABLE'";

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, newQuantity);
            stmt.setString(2, targetStatus.name());
            stmt.setInt(3, donationId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                d.setQuantity(newQuantity);
                d.setStatus(targetStatus);
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error updating donation quantity: " + e.getMessage());
        }
        return false;
    }

    public synchronized boolean updateDonationStatus(int donationId, DonationStatus newStatus) {
        if (newStatus == null) {
            return false;
        }
        FoodDonation d = getDonationById(donationId);
        if (d == null) {
            return false;
        }

        String sql = "UPDATE food_donations SET status = ? WHERE donation_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newStatus.name());
            stmt.setInt(2, donationId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                d.setStatus(newStatus);
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error updating donation status: " + e.getMessage());
        }
        return false;
    }

    public synchronized boolean cancelDonation(int donationId, int donorId) {
        FoodDonation d = getDonationById(donationId);
        if (d == null || d.getDonorId() != donorId || d.getStatus() != DonationStatus.AVAILABLE) {
            return false;
        }

        String sql = "UPDATE food_donations SET status = ? WHERE donation_id = ? AND donor_id = ? AND status = 'AVAILABLE'";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, DonationStatus.CANCELLED.name());
            stmt.setInt(2, donationId);
            stmt.setInt(3, donorId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                d.setStatus(DonationStatus.CANCELLED);
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error cancelling donation: " + e.getMessage());
        }
        return false;
    }

    /**
     * Critical section: Synchronized method invoked by background thread or main application.
     * Periodically updates status of expired donations in FoodInventory and persists changes
     * to MySQL inside a transaction.
     */
    public synchronized int checkAndUpdateExpiredDonations() {
        // Record prior statuses so we can keep memory consistent if DB commit fails
        ArrayList<FoodDonation> all = inventory.getAllDonations();
        ArrayList<FoodDonation> previouslyActive = new ArrayList<>();
        ArrayList<DonationStatus> priorStatuses = new ArrayList<>();
        for (FoodDonation d : all) {
            if (d.getStatus() == DonationStatus.AVAILABLE || d.getStatus() == DonationStatus.RESERVED) {
                previouslyActive.add(d);
                priorStatuses.add(d.getStatus());
            }
        }

        int expired = inventory.expireOutdatedDonations();
        if (expired <= 0) {
            return 0;
        }

        String sql = "UPDATE food_donations SET status = ? WHERE donation_id = ?";
        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (FoodDonation d : previouslyActive) {
                    if (d.getStatus() == DonationStatus.EXPIRED) {
                        stmt.setString(1, DonationStatus.EXPIRED.name());
                        stmt.setInt(2, d.getDonationId());
                        stmt.addBatch();
                    }
                }
                stmt.executeBatch();
                conn.commit();
                return expired;
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                // Revert in-memory status changes so memory stays consistent with DB
                for (int i = 0; i < previouslyActive.size(); i++) {
                    previouslyActive.get(i).setStatus(priorStatuses.get(i));
                }
                System.out.println(">> Database Error persisting expired donations: " + e.getMessage());
                return 0;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            for (int i = 0; i < previouslyActive.size(); i++) {
                previouslyActive.get(i).setStatus(priorStatuses.get(i));
            }
            System.out.println(">> Database Error connecting to update expired donations: " + e.getMessage());
            return 0;
        }
    }

    public synchronized int getNextDonationId() {
        String sql = "SELECT COALESCE(MAX(donation_id), 100) + 1 AS next_id FROM food_donations";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt("next_id");
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error computing next donation ID: " + e.getMessage());
        }

        int max = 100;
        for (FoodDonation d : inventory.getAllDonations()) {
            if (d.getDonationId() > max) {
                max = d.getDonationId();
            }
        }
        return max + 1;
    }

    /**
     * Persists in-memory donation changes (such as quantity/status updates after matching or delivery)
     * to MySQL inside a single transaction. Never overwrites data/donations.txt.
     */
    public synchronized void save() {
        String sql = "UPDATE food_donations SET donor_id = ?, donor_name = ?, food_name = ?, category = ?, "
                + "is_perishable = ?, quantity = ?, preparation_time = ?, expiry_time = ?, location = ?, "
                + "status = ?, created_at = ? WHERE donation_id = ?";

        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (FoodDonation d : inventory.getAllDonations()) {
                    String foodName = d.getFoodItem() != null ? d.getFoodItem().getName() : "Unknown";
                    FoodCategory cat = (d.getFoodItem() != null && d.getFoodItem().getCategory() != null)
                            ? d.getFoodItem().getCategory()
                            : FoodCategory.OTHER;
                    boolean perishable = d.getFoodItem() != null && d.getFoodItem().isPerishable();

                    stmt.setInt(1, d.getDonorId());
                    stmt.setString(2, d.getDonorName());
                    stmt.setString(3, foodName);
                    stmt.setString(4, cat.name());
                    stmt.setBoolean(5, perishable);
                    stmt.setInt(6, d.getQuantity());
                    stmt.setString(7, d.getPreparationTime());
                    stmt.setString(8, d.getExpiryTime());
                    stmt.setString(9, d.getLocation());
                    stmt.setString(10, d.getStatus().name());
                    stmt.setString(11, d.getCreatedAt());
                    stmt.setInt(12, d.getDonationId());
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error saving donations: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error connecting to save donations: " + e.getMessage());
        }
    }

    private FoodDonation mapRowToDonation(ResultSet rs) throws SQLException {
        int donationId = rs.getInt("donation_id");
        int donorId = rs.getInt("donor_id");
        String donorName = rs.getString("donor_name");
        String foodName = rs.getString("food_name");
        FoodCategory category = FoodCategory.valueOf(rs.getString("category"));
        boolean isPerishable = rs.getBoolean("is_perishable");
        int quantity = rs.getInt("quantity");
        String prepTime = rs.getString("preparation_time");
        String expTime = rs.getString("expiry_time");
        String location = rs.getString("location");
        DonationStatus status = DonationStatus.valueOf(rs.getString("status"));
        String createdAt = rs.getString("created_at");

        FoodItem item = new FoodItem(foodName, category, isPerishable);
        return new FoodDonation(donationId, donorId, donorName, item, quantity,
                prepTime, expTime, location, status, createdAt);
    }
}
