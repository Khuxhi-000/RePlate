package manager;

import model.*;
import util.DBConnection;
import util.FileManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * Manages volunteer assignments for transporting allocated surplus food
 * backed by MySQL table volunteer_assignments via JDBC.
 * Keeps in-memory ArrayList and HashMap synchronized with MySQL.
 */
public class AssignmentManager {
    private ArrayList<VolunteerAssignment> assignmentList;
    private HashMap<Integer, VolunteerAssignment> assignmentMap;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    private static final String SELECT_ALL_SQL =
            "SELECT assignment_id, donation_id, request_id, volunteer_id, volunteer_name, "
            + "donor_location, ngo_location, food_details, quantity, status "
            + "FROM volunteer_assignments ORDER BY assignment_id";

    public AssignmentManager(FileManager fileManager) {
        this.fileManager = fileManager;
        this.assignmentList = new ArrayList<>();
        this.assignmentMap = new HashMap<>();
        loadAssignments();
    }

    /**
     * Loads all volunteer assignments from MySQL into in-memory collections.
     * Clears collections first to avoid duplicates. Never modifies data/assignments.txt.
     */
    private void loadAssignments() {
        assignmentList.clear();
        assignmentMap.clear();

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_ALL_SQL);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                VolunteerAssignment assignment = mapRowToAssignment(rs);
                addToCache(assignment);
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error loading assignments: " + e.getMessage());
        }
    }

    /**
     * Validates foreign keys (donation_id, request_id, and optional volunteer_id as VOLUNTEER),
     * persists a new assignment in MySQL inside a transaction, and updates in-memory collections
     * only after the database transaction commits.
     */
    public VolunteerAssignment createAssignment(int donationId, int requestId, Volunteer volunteer,
                                                FoodDonation donation, DonationRequest request, int allocatedQty) {
        if (donation == null || request == null || allocatedQty <= 0) {
            System.out.println(">> Error: Invalid donation, request, or allocated quantity for assignment.");
            return null;
        }
        if (volunteer != null && volunteer.getUserId() <= 0) {
            System.out.println(">> Validation Error: Volunteer must have a valid positive user ID.");
            return null;
        }

        String foodDetails = (donation.getFoodItem() != null ? donation.getFoodItem().getName() : "Food")
                + " (" + (donation.getFoodItem() != null ? donation.getFoodItem().getCategory() : "GENERAL") + ")";
        String volunteerName = (volunteer != null) ? volunteer.getName() : "Unassigned";

        String insertSql = "INSERT INTO volunteer_assignments (assignment_id, donation_id, request_id, "
                + "volunteer_id, volunteer_name, donor_location, ngo_location, food_details, quantity, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String updateVolSql = "UPDATE users SET is_available = ? WHERE user_id = ? AND role = 'VOLUNTEER'";

        try (Connection conn = DBConnection.getConnection()) {
            if (!validateForeignKeys(conn, donationId, requestId, volunteer)) {
                return null;
            }

            int nextId = getNextAssignmentId(conn);
            VolunteerAssignment assignment = new VolunteerAssignment(
                    nextId,
                    donationId,
                    requestId,
                    volunteer != null ? volunteer.getUserId() : 0,
                    volunteerName,
                    donation.getLocation(),
                    request.getLocation(),
                    foodDetails,
                    allocatedQty,
                    DonationStatus.RESERVED
            );

            conn.setAutoCommit(false);
            try (PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {
                insertStmt.setInt(1, assignment.getAssignmentId());
                insertStmt.setInt(2, assignment.getDonationId());
                insertStmt.setInt(3, assignment.getRequestId());
                if (volunteer != null) {
                    insertStmt.setInt(4, volunteer.getUserId());
                } else {
                    // Store SQL NULL when no volunteer is assigned instead of 0
                    insertStmt.setNull(4, Types.INTEGER);
                }
                insertStmt.setString(5, assignment.getVolunteerName());
                insertStmt.setString(6, assignment.getDonorLocation());
                insertStmt.setString(7, assignment.getNgoLocation());
                insertStmt.setString(8, assignment.getFoodDetails());
                insertStmt.setInt(9, assignment.getQuantity());
                insertStmt.setString(10, assignment.getStatus().name());

                int rows = insertStmt.executeUpdate();
                if (rows == 0) {
                    conn.rollback();
                    return null;
                }

                if (volunteer != null) {
                    try (PreparedStatement volStmt = conn.prepareStatement(updateVolSql)) {
                        volStmt.setBoolean(1, false);
                        volStmt.setInt(2, volunteer.getUserId());
                        volStmt.executeUpdate();
                    }
                }

                conn.commit();

                // Update in-memory state ONLY after DB transaction commits
                if (volunteer != null) {
                    volunteer.setAvailable(false);
                }
                addToCache(assignment);
                return assignment;

            } catch (SQLIntegrityConstraintViolationException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Constraint Error creating assignment: " + e.getMessage());
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error creating assignment: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Connection Error creating assignment: " + e.getMessage());
        }
        return null;
    }

    /**
     * Assigns or reassigns a valid VOLUNTEER user to an existing assignment inside a transaction.
     */
    public boolean assignVolunteer(int assignmentId, Volunteer volunteer) {
        VolunteerAssignment assignment = getAssignmentById(assignmentId);
        if (assignment == null || volunteer == null || volunteer.getUserId() <= 0) {
            return false;
        }

        String updateAssignSql = "UPDATE volunteer_assignments SET volunteer_id = ?, volunteer_name = ? WHERE assignment_id = ?";
        String updateVolSql = "UPDATE users SET is_available = ? WHERE user_id = ? AND role = 'VOLUNTEER'";

        try (Connection conn = DBConnection.getConnection()) {
            if (!isValidVolunteerUser(conn, volunteer.getUserId())) {
                return false;
            }

            conn.setAutoCommit(false);
            try (PreparedStatement assignStmt = conn.prepareStatement(updateAssignSql);
                 PreparedStatement volStmt = conn.prepareStatement(updateVolSql)) {

                assignStmt.setInt(1, volunteer.getUserId());
                assignStmt.setString(2, volunteer.getName());
                assignStmt.setInt(3, assignmentId);
                int updated = assignStmt.executeUpdate();
                if (updated == 0) {
                    conn.rollback();
                    return false;
                }

                volStmt.setBoolean(1, false);
                volStmt.setInt(2, volunteer.getUserId());
                volStmt.executeUpdate();

                conn.commit();

                assignment.setVolunteerId(volunteer.getUserId());
                assignment.setVolunteerName(volunteer.getName());
                volunteer.setAvailable(false);
                return true;
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error assigning volunteer: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Connection Error assigning volunteer: " + e.getMessage());
        }
        return false;
    }

    public VolunteerAssignment getAssignmentById(int id) {
        VolunteerAssignment cached = assignmentMap.get(id);
        if (cached != null) {
            return cached;
        }

        String sql = "SELECT assignment_id, donation_id, request_id, volunteer_id, volunteer_name, "
                + "donor_location, ngo_location, food_details, quantity, status "
                + "FROM volunteer_assignments WHERE assignment_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    VolunteerAssignment a = mapRowToAssignment(rs);
                    addToCache(a);
                    return a;
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error fetching assignment by ID: " + e.getMessage());
        }
        return null;
    }

    public ArrayList<VolunteerAssignment> getAllAssignments() {
        return assignmentList;
    }

    public ArrayList<VolunteerAssignment> getAssignmentsForVolunteer(int volunteerId) {
        ArrayList<VolunteerAssignment> list = new ArrayList<>();
        for (VolunteerAssignment a : assignmentList) {
            if (a.getVolunteerId() == volunteerId) {
                list.add(a);
            }
        }
        return list;
    }

    public boolean updateAssignmentStatus(int assignmentId, DonationStatus newStatus) {
        if (newStatus == null) {
            return false;
        }
        VolunteerAssignment a = getAssignmentById(assignmentId);
        if (a == null) {
            return false;
        }

        String sql = "UPDATE volunteer_assignments SET status = ? WHERE assignment_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newStatus.name());
            stmt.setInt(2, assignmentId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                a.setStatus(newStatus);
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error updating assignment status: " + e.getMessage());
        }
        return false;
    }

    public int getNextAssignmentId() {
        try (Connection conn = DBConnection.getConnection()) {
            return getNextAssignmentId(conn);
        } catch (SQLException e) {
            System.out.println(">> Database Error computing next assignment ID: " + e.getMessage());
        }

        int max = 300;
        for (VolunteerAssignment a : assignmentList) {
            if (a.getAssignmentId() > max) {
                max = a.getAssignmentId();
            }
        }
        return max + 1;
    }

    /**
     * Persists in-memory assignment updates (e.g., status transitions from DistributionManager)
     * to MySQL inside a transaction. Never modifies data/assignments.txt.
     */
    public void save() {
        String sql = "UPDATE volunteer_assignments SET donation_id = ?, request_id = ?, volunteer_id = ?, "
                + "volunteer_name = ?, donor_location = ?, ngo_location = ?, food_details = ?, "
                + "quantity = ?, status = ? WHERE assignment_id = ?";

        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (VolunteerAssignment a : assignmentList) {
                    stmt.setInt(1, a.getDonationId());
                    stmt.setInt(2, a.getRequestId());
                    if (a.getVolunteerId() > 0) {
                        stmt.setInt(3, a.getVolunteerId());
                    } else {
                        stmt.setNull(3, Types.INTEGER);
                    }
                    stmt.setString(4, a.getVolunteerName());
                    stmt.setString(5, a.getDonorLocation());
                    stmt.setString(6, a.getNgoLocation());
                    stmt.setString(7, a.getFoodDetails());
                    stmt.setInt(8, a.getQuantity());
                    stmt.setString(9, a.getStatus().name());
                    stmt.setInt(10, a.getAssignmentId());
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error saving assignments: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error connecting to save assignments: " + e.getMessage());
        }
    }

    // ==========================================
    // INTERNAL HELPERS
    // ==========================================

    private int getNextAssignmentId(Connection conn) throws SQLException {
        String sql = "SELECT COALESCE(MAX(assignment_id), 300) + 1 AS next_id FROM volunteer_assignments";
        try (PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt("next_id");
            }
        }
        return 301;
    }

    private boolean validateForeignKeys(Connection conn, int donationId, int requestId, Volunteer volunteer)
            throws SQLException {
        if (!existsById(conn, "SELECT 1 FROM food_donations WHERE donation_id = ?", donationId)) {
            System.out.println(">> Validation Error: Donation ID " + donationId + " does not exist in database.");
            return false;
        }
        if (!existsById(conn, "SELECT 1 FROM donation_requests WHERE request_id = ?", requestId)) {
            System.out.println(">> Validation Error: Request ID " + requestId + " does not exist in database.");
            return false;
        }
        if (volunteer != null && !isValidVolunteerUser(conn, volunteer.getUserId())) {
            return false;
        }
        return true;
    }

    private boolean isValidVolunteerUser(Connection conn, int userId) throws SQLException {
        String sql = "SELECT role FROM users WHERE user_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, userId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    System.out.println(">> Validation Error: Volunteer user ID " + userId + " does not exist in database.");
                    return false;
                }
                String role = rs.getString("role");
                if (!"VOLUNTEER".equalsIgnoreCase(role)) {
                    System.out.println(">> Validation Error: User ID " + userId + " has role '" + role
                            + "'. Only VOLUNTEER users can be assigned.");
                    return false;
                }
                return true;
            }
        }
    }

    private boolean existsById(Connection conn, String sql, int id) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void addToCache(VolunteerAssignment assignment) {
        VolunteerAssignment existing = assignmentMap.get(assignment.getAssignmentId());
        if (existing != null) {
            assignmentList.remove(existing);
        }
        assignmentList.add(assignment);
        assignmentMap.put(assignment.getAssignmentId(), assignment);
    }

    private VolunteerAssignment mapRowToAssignment(ResultSet rs) throws SQLException {
        int assignmentId = rs.getInt("assignment_id");
        int donationId = rs.getInt("donation_id");
        int requestId = rs.getInt("request_id");
        int volunteerId = rs.getInt("volunteer_id");
        if (rs.wasNull()) {
            volunteerId = 0; // Unassigned volunteer represented as 0 in memory, NULL in MySQL
        }
        String volunteerName = rs.getString("volunteer_name");
        String donorLocation = rs.getString("donor_location");
        String ngoLocation = rs.getString("ngo_location");
        String foodDetails = rs.getString("food_details");
        int quantity = rs.getInt("quantity");
        DonationStatus status = DonationStatus.valueOf(rs.getString("status"));

        return new VolunteerAssignment(assignmentId, donationId, requestId, volunteerId,
                volunteerName, donorLocation, ngoLocation, foodDetails, quantity, status);
    }
}
