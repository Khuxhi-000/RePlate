package manager;

import model.DonationRequest;
import model.FoodCategory;
import model.RequestPriority;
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
import java.util.HashMap;
import java.util.PriorityQueue;

/**
 * Manages NGO food requests backed by MySQL table donation_requests via JDBC.
 * Keeps in-memory ArrayList, HashMap, and PriorityQueue synchronized with MySQL
 * for fast lookup and automatic priority ordering (URGENT before LOW).
 */
public class RequestManager {
    private ArrayList<DonationRequest> requestList;
    private HashMap<Integer, DonationRequest> requestMap;
    private PriorityQueue<DonationRequest> priorityQueue;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    private static final String SELECT_ALL_SQL =
            "SELECT request_id, ngo_id, ngo_name, category, quantity_required, "
            + "location, priority, status, request_date FROM donation_requests ORDER BY request_id";

    public RequestManager(FileManager fileManager) {
        this.fileManager = fileManager;
        this.requestList = new ArrayList<>();
        this.requestMap = new HashMap<>();
        this.priorityQueue = new PriorityQueue<>();
        loadRequests();
    }

    /**
     * Loads all NGO requests from MySQL into memory.
     * Clears collections first to prevent duplicate records.
     * Never modifies data/requests.txt.
     */
    private void loadRequests() {
        requestList.clear();
        requestMap.clear();
        priorityQueue.clear();

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_ALL_SQL);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                DonationRequest req = mapRowToRequest(rs);
                addToCache(req);
            }

            if (requestList.isEmpty()) {
                seedInitialRequests();
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error loading requests: " + e.getMessage());
        }
    }

    private void seedInitialRequests() {
        String today = LocalDate.now().toString();
        // Sample request: Helping Hands NGO requesting 30 packets of Cooked Food in Chandigarh
        createRequest(new DonationRequest(201, 4, "Helping Hands NGO",
                FoodCategory.COOKED_FOOD, 30, "Chandigarh", RequestPriority.HIGH, "PENDING", today));
    }

    /**
     * Validates that ngoId belongs to an existing NGO user in MySQL, inserts the request
     * into donation_requests via PreparedStatement, and only then updates in-memory collections.
     */
    public void createRequest(DonationRequest request) {
        if (request == null) {
            System.out.println(">> Error: Cannot create a null request.");
            return;
        }

        if (!isValidNgoUser(request.getNgoId())) {
            return;
        }

        boolean hasExplicitId = request.getRequestId() > 0;
        String sqlWithId = "INSERT INTO donation_requests (request_id, ngo_id, ngo_name, category, "
                + "quantity_required, location, priority, status, request_date) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String sqlAutoId = "INSERT INTO donation_requests (ngo_id, ngo_name, category, "
                + "quantity_required, location, priority, status, request_date) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = hasExplicitId
                     ? conn.prepareStatement(sqlWithId)
                     : conn.prepareStatement(sqlAutoId, Statement.RETURN_GENERATED_KEYS)) {

            int idx = 1;
            if (hasExplicitId) {
                stmt.setInt(idx++, request.getRequestId());
            }
            stmt.setInt(idx++, request.getNgoId());
            stmt.setString(idx++, request.getNgoName());
            stmt.setString(idx++, request.getCategory().name());
            stmt.setInt(idx++, request.getQuantityRequired());
            stmt.setString(idx++, request.getLocation());
            stmt.setString(idx++, request.getPriority().name());
            stmt.setString(idx++, request.getStatus());
            stmt.setString(idx, request.getRequestDate());

            int rows = stmt.executeUpdate();
            if (rows > 0) {
                if (!hasExplicitId) {
                    try (ResultSet keys = stmt.getGeneratedKeys()) {
                        if (keys.next()) {
                            request.setRequestId(keys.getInt(1));
                        }
                    }
                }
                addToCache(request);
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            System.out.println(">> Database Constraint Error creating request (duplicate ID or invalid NGO): "
                    + e.getMessage());
        } catch (SQLException e) {
            System.out.println(">> Database Error creating request: " + e.getMessage());
        }
    }

    /**
     * Checks MySQL users table to ensure ngoId exists and has role 'NGO'.
     */
    private boolean isValidNgoUser(int ngoId) {
        String sql = "SELECT role FROM users WHERE user_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, ngoId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    System.out.println(">> Validation Error: NGO user ID " + ngoId + " does not exist in database.");
                    return false;
                }
                String role = rs.getString("role");
                if (!"NGO".equalsIgnoreCase(role)) {
                    System.out.println(">> Validation Error: User ID " + ngoId + " has role '" + role
                            + "'. Only NGO users can create food requests.");
                    return false;
                }
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error validating NGO user: " + e.getMessage());
            return false;
        }
    }

    public DonationRequest getRequestById(int id) {
        DonationRequest cached = requestMap.get(id);
        if (cached != null) {
            return cached;
        }

        String sql = "SELECT request_id, ngo_id, ngo_name, category, quantity_required, "
                + "location, priority, status, request_date FROM donation_requests WHERE request_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    DonationRequest req = mapRowToRequest(rs);
                    addToCache(req);
                    return req;
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error fetching request by ID: " + e.getMessage());
        }
        return null;
    }

    public ArrayList<DonationRequest> getAllRequests() {
        return requestList;
    }

    public ArrayList<DonationRequest> getRequestsByNgo(int ngoId) {
        ArrayList<DonationRequest> result = new ArrayList<>();
        for (DonationRequest r : requestList) {
            if (r.getNgoId() == ngoId) {
                result.add(r);
            }
        }
        return result;
    }

    public DonationRequest peekNextUrgentRequest() {
        return priorityQueue.peek();
    }

    public DonationRequest pollNextUrgentRequest() {
        return priorityQueue.poll();
    }

    public PriorityQueue<DonationRequest> getPriorityQueue() {
        return priorityQueue;
    }

    public boolean updateRequestStatus(int requestId, String newStatus) {
        if (newStatus == null || newStatus.trim().isEmpty()) {
            return false;
        }
        DonationRequest req = getRequestById(requestId);
        if (req == null) {
            return false;
        }

        String sql = "UPDATE donation_requests SET status = ? WHERE request_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, newStatus);
            stmt.setInt(2, requestId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                req.setStatus(newStatus);
                rebuildPriorityQueue();
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error updating request status: " + e.getMessage());
        }
        return false;
    }

    public boolean cancelRequest(int requestId, int ngoId) {
        DonationRequest req = getRequestById(requestId);
        if (req == null || req.getNgoId() != ngoId || !"PENDING".equalsIgnoreCase(req.getStatus())) {
            return false;
        }

        String sql = "UPDATE donation_requests SET status = ? WHERE request_id = ? AND ngo_id = ? AND UPPER(status) = 'PENDING'";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, "CANCELLED");
            stmt.setInt(2, requestId);
            stmt.setInt(3, ngoId);

            int updated = stmt.executeUpdate();
            if (updated > 0) {
                req.setStatus("CANCELLED");
                priorityQueue.remove(req);
                return true;
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error cancelling request: " + e.getMessage());
        }
        return false;
    }

    public int getNextRequestId() {
        String sql = "SELECT COALESCE(MAX(request_id), 200) + 1 AS next_id FROM donation_requests";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt("next_id");
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error computing next request ID: " + e.getMessage());
        }

        int max = 200;
        for (DonationRequest r : requestList) {
            if (r.getRequestId() > max) {
                max = r.getRequestId();
            }
        }
        return max + 1;
    }

    /**
     * Persists in-memory request updates (e.g., status changes after matching or delivery)
     * to MySQL inside a transaction, and refreshes PriorityQueue.
     * Never modifies data/requests.txt.
     */
    public void save() {
        String sql = "UPDATE donation_requests SET ngo_id = ?, ngo_name = ?, category = ?, "
                + "quantity_required = ?, location = ?, priority = ?, status = ?, request_date = ? "
                + "WHERE request_id = ?";

        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (DonationRequest r : requestList) {
                    stmt.setInt(1, r.getNgoId());
                    stmt.setString(2, r.getNgoName());
                    stmt.setString(3, r.getCategory().name());
                    stmt.setInt(4, r.getQuantityRequired());
                    stmt.setString(5, r.getLocation());
                    stmt.setString(6, r.getPriority().name());
                    stmt.setString(7, r.getStatus());
                    stmt.setString(8, r.getRequestDate());
                    stmt.setInt(9, r.getRequestId());
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
                rebuildPriorityQueue();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error saving requests: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error connecting to save requests: " + e.getMessage());
        }
    }

    private void addToCache(DonationRequest req) {
        DonationRequest existing = requestMap.get(req.getRequestId());
        if (existing != null) {
            requestList.remove(existing);
            priorityQueue.remove(existing);
        }
        requestList.add(req);
        requestMap.put(req.getRequestId(), req);
        if ("PENDING".equalsIgnoreCase(req.getStatus())) {
            priorityQueue.add(req);
        }
    }

    private void rebuildPriorityQueue() {
        priorityQueue.clear();
        for (DonationRequest r : requestList) {
            if ("PENDING".equalsIgnoreCase(r.getStatus())) {
                priorityQueue.add(r);
            }
        }
    }

    private DonationRequest mapRowToRequest(ResultSet rs) throws SQLException {
        int requestId = rs.getInt("request_id");
        int ngoId = rs.getInt("ngo_id");
        String ngoName = rs.getString("ngo_name");
        FoodCategory category = FoodCategory.valueOf(rs.getString("category"));
        int qtyRequired = rs.getInt("quantity_required");
        String location = rs.getString("location");
        RequestPriority priority = RequestPriority.valueOf(rs.getString("priority"));
        String status = rs.getString("status");
        String requestDate = rs.getString("request_date");

        return new DonationRequest(requestId, ngoId, ngoName, category, qtyRequired,
                location, priority, status, requestDate);
    }
}
