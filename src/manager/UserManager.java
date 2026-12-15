package manager;

import model.*;
import util.DBConnection;
import util.FileManager;
import util.PasswordUtil;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * Manages user registration, authentication, and retrieval backed by MySQL via JDBC.
 * Keeps in-memory collections synchronized with the database for fast lookups and
 * compatibility with existing application workflows.
 */
public class UserManager {
    private ArrayList<User> userList;
    private HashMap<Integer, User> userMap;
    private HashMap<String, User> usernameMap;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    private static final String SELECT_ALL_SQL =
            "SELECT user_id, role, name, email, phone, address, username, password, "
            + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code "
            + "FROM users ORDER BY user_id";

    private static final String SELECT_BY_USERNAME_SQL =
            "SELECT user_id, role, name, email, phone, address, username, password, "
            + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code "
            + "FROM users WHERE LOWER(username) = LOWER(?)";

    public UserManager(FileManager fileManager) {
        this.fileManager = fileManager;
        this.userList = new ArrayList<>();
        this.userMap = new HashMap<>();
        this.usernameMap = new HashMap<>();
        loadUsers();
    }

    /**
     * Loads all users from MySQL into temporary in-memory collections.
     * Seeds starter users into MySQL only if the users table is empty.
     * Never writes back to or modifies data/users.txt.
     */
    private void loadUsers() {
        userList.clear();
        userMap.clear();
        usernameMap.clear();

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_ALL_SQL);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                User user = mapRowToUser(rs);
                if (user != null) {
                    addToCache(user);
                }
            }

            if (userList.isEmpty()) {
                seedInitialUsers();
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error loading users: " + e.getMessage());
        }
    }

    /**
     * Seeds initial fictional users into MySQL if the users table is empty.
     */
    private void seedInitialUsers() {
        registerUser(new Admin(1, "System Admin", "admin@replate.org", "9876543210", "Chandigarh", "admin", "admin123", "ADM-001"));
        registerUser(new Donor(2, "ABC College Mess", "mess@abc.edu", "9811122233", "Chandigarh", "abcmess", "pass123", "College Mess"));
        registerUser(new Donor(3, "Green Leaf Restaurant", "contact@greenleaf.com", "9822233344", "Mohali", "greenleaf", "pass123", "Restaurant"));
        registerUser(new NGO(4, "Helping Hands NGO", "info@helpinghands.org", "9833344455", "Chandigarh", "helpinghands", "pass123", "NGO-CH-101", 120));
        registerUser(new NGO(5, "Hope Foundation", "contact@hopefdn.org", "9844455566", "Ludhiana", "hopefdn", "pass123", "NGO-LD-202", 80));
        registerUser(new Volunteer(6, "Rahul", "rahul@gmail.com", "9855566677", "Chandigarh", "rahul", "pass123", "Bike", true));
        registerUser(new Volunteer(7, "Aman", "aman@gmail.com", "9866677788", "Mohali", "aman", "pass123", "Car", true));
    }

    /**
     * Registers a new user in MySQL using PreparedStatement and PBKDF2WithHmacSHA256 hashing.
     * Preserves explicit user IDs when provided (> 0) or assigns auto-generated IDs.
     */
    public boolean registerUser(User user) {
        if (user == null || user.getUsername() == null || user.getPassword() == null) {
            return false;
        }
        if (isUsernameTaken(user.getUsername())) {
            return false;
        }

        String rawOrHashed = user.getPassword();
        String hashedPassword = PasswordUtil.isHashed(rawOrHashed)
                ? rawOrHashed
                : PasswordUtil.hashPassword(rawOrHashed);

        boolean hasExplicitId = user.getUserId() > 0;
        String sqlWithId = "INSERT INTO users (user_id, role, name, email, phone, address, username, password, "
                + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String sqlAutoId = "INSERT INTO users (role, name, email, phone, address, username, password, "
                + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = hasExplicitId
                     ? conn.prepareStatement(sqlWithId)
                     : conn.prepareStatement(sqlAutoId, Statement.RETURN_GENERATED_KEYS)) {

            int idx = 1;
            if (hasExplicitId) {
                stmt.setInt(idx++, user.getUserId());
            }
            stmt.setString(idx++, user.getRole().name());
            stmt.setString(idx++, user.getName());
            stmt.setString(idx++, user.getEmail());
            stmt.setString(idx++, user.getPhone());
            stmt.setString(idx++, user.getAddress());
            stmt.setString(idx++, user.getUsername());
            stmt.setString(idx++, hashedPassword);

            String orgType = null;
            String regNo = null;
            Integer peopleServed = null;
            String vehicle = null;
            boolean isAvailable = true;
            String adminCode = null;

            if (user instanceof Donor) {
                orgType = ((Donor) user).getOrganizationType();
            } else if (user instanceof NGO) {
                NGO ngo = (NGO) user;
                regNo = ngo.getRegistrationNumber();
                peopleServed = ngo.getPeopleServedCount();
            } else if (user instanceof Volunteer) {
                Volunteer vol = (Volunteer) user;
                vehicle = vol.getVehicleType();
                isAvailable = vol.isAvailable();
            } else if (user instanceof Admin) {
                adminCode = ((Admin) user).getAdminCode();
            }

            setNullableString(stmt, idx++, orgType);
            setNullableString(stmt, idx++, regNo);
            if (peopleServed != null) {
                stmt.setInt(idx++, peopleServed);
            } else {
                stmt.setNull(idx++, Types.INTEGER);
            }
            setNullableString(stmt, idx++, vehicle);
            stmt.setBoolean(idx++, isAvailable);
            setNullableString(stmt, idx, adminCode);

            int rows = stmt.executeUpdate();
            if (rows == 0) {
                return false;
            }

            if (!hasExplicitId) {
                try (ResultSet keys = stmt.getGeneratedKeys()) {
                    if (keys.next()) {
                        user.setUserId(keys.getInt(1));
                    }
                }
            }

            // Never keep plaintext password in memory after hashing
            user.setPassword(hashedPassword);
            addToCache(user);
            return true;

        } catch (SQLIntegrityConstraintViolationException e) {
            // Duplicate username or conflicting ID
            return false;
        } catch (SQLException e) {
            System.out.println(">> Database Error registering user: " + e.getMessage());
            return false;
        }
    }

    /**
     * Authenticates a user directly against MySQL using PBKDF2 password verification.
     */
    public User login(String username, String password) {
        if (username == null || password == null) {
            return null;
        }

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_BY_USERNAME_SQL)) {

            stmt.setString(1, username.trim());
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    User dbUser = mapRowToUser(rs);
                    if (dbUser != null && PasswordUtil.verifyPassword(password, dbUser.getPassword())) {
                        // Transparently upgrade any legacy unhashed password row
                        if (!PasswordUtil.isHashed(dbUser.getPassword())) {
                            String upgraded = PasswordUtil.hashPassword(password);
                            updatePasswordHashInDb(conn, dbUser.getUserId(), upgraded);
                            dbUser.setPassword(upgraded);
                        }
                        // Return the cached reference if present so caller mutations stay synchronized
                        User cached = userMap.get(dbUser.getUserId());
                        if (cached != null) {
                            cached.setPassword(dbUser.getPassword());
                            return cached;
                        }
                        addToCache(dbUser);
                        return dbUser;
                    }
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error during login: " + e.getMessage());
        }
        return null;
    }

    public User getUserById(int id) {
        User cached = userMap.get(id);
        if (cached != null) {
            return cached;
        }

        String sql = "SELECT user_id, role, name, email, phone, address, username, password, "
                + "organization_type, registration_number, people_served_count, vehicle_type, is_available, admin_code "
                + "FROM users WHERE user_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    User user = mapRowToUser(rs);
                    if (user != null) {
                        addToCache(user);
                        return user;
                    }
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error fetching user by ID: " + e.getMessage());
        }
        return null;
    }

    public boolean isUsernameTaken(String username) {
        if (username == null || username.trim().isEmpty()) {
            return false;
        }
        String sql = "SELECT 1 FROM users WHERE LOWER(username) = LOWER(?)";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, username.trim());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error checking username: " + e.getMessage());
            return usernameMap.containsKey(username.toLowerCase());
        }
    }

    public ArrayList<User> getAllUsers() {
        return userList;
    }

    public ArrayList<Volunteer> getVolunteers() {
        ArrayList<Volunteer> volunteers = new ArrayList<>();
        for (User u : userList) {
            if (u instanceof Volunteer) {
                volunteers.add((Volunteer) u);
            }
        }
        return volunteers;
    }

    public Volunteer getAvailableVolunteer() {
        for (User u : userList) {
            if (u instanceof Volunteer) {
                Volunteer v = (Volunteer) u;
                if (v.isAvailable()) {
                    return v;
                }
            }
        }
        return null;
    }

    public int getNextUserId() {
        String sql = "SELECT COALESCE(MAX(user_id), 0) + 1 AS next_id FROM users";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt("next_id");
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error computing next user ID: " + e.getMessage());
        }

        int max = 0;
        for (User u : userList) {
            if (u.getUserId() > max) {
                max = u.getUserId();
            }
        }
        return max + 1;
    }

    /**
     * Updates a user's profile and role-specific attributes in MySQL.
     */
    public boolean updateUser(User user) {
        if (user == null || user.getUserId() <= 0) {
            return false;
        }
        String sql = "UPDATE users SET name = ?, email = ?, phone = ?, address = ?, "
                + "organization_type = ?, registration_number = ?, people_served_count = ?, "
                + "vehicle_type = ?, is_available = ?, admin_code = ? WHERE user_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            bindUpdateStatement(stmt, user);
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            System.out.println(">> Database Error updating user: " + e.getMessage());
            return false;
        }
    }

    /**
     * Updates a volunteer's availability status in MySQL and in-memory cache.
     */
    public boolean updateVolunteerAvailability(int volunteerId, boolean isAvailable) {
        String sql = "UPDATE users SET is_available = ? WHERE user_id = ? AND role = 'VOLUNTEER'";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setBoolean(1, isAvailable);
            stmt.setInt(2, volunteerId);
            boolean updated = stmt.executeUpdate() > 0;
            if (updated) {
                User cached = userMap.get(volunteerId);
                if (cached instanceof Volunteer) {
                    ((Volunteer) cached).setAvailable(isAvailable);
                }
            }
            return updated;
        } catch (SQLException e) {
            System.out.println(">> Database Error updating volunteer availability: " + e.getMessage());
            return false;
        }
    }

    /**
     * Persists in-memory user updates (such as volunteer availability changes) to MySQL
     * inside a transaction. Leaves data/users.txt untouched as backup.
     */
    public void save() {
        String sql = "UPDATE users SET name = ?, email = ?, phone = ?, address = ?, "
                + "organization_type = ?, registration_number = ?, people_served_count = ?, "
                + "vehicle_type = ?, is_available = ?, admin_code = ? WHERE user_id = ?";

        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (User user : userList) {
                    bindUpdateStatement(stmt, user);
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error saving user updates: " + e.getMessage());
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error connecting to save users: " + e.getMessage());
        }
    }

    // ==========================================
    // INTERNAL HELPERS
    // ==========================================

    private void addToCache(User user) {
        User existing = userMap.get(user.getUserId());
        if (existing != null) {
            userList.remove(existing);
        }
        userList.add(user);
        userMap.put(user.getUserId(), user);
        usernameMap.put(user.getUsername().toLowerCase(), user);
    }

    private User mapRowToUser(ResultSet rs) throws SQLException {
        int userId = rs.getInt("user_id");
        UserRole role = UserRole.valueOf(rs.getString("role"));
        String name = rs.getString("name");
        String email = rs.getString("email");
        String phone = rs.getString("phone");
        String address = rs.getString("address");
        String username = rs.getString("username");
        String password = rs.getString("password");

        switch (role) {
            case DONOR:
                String orgType = rs.getString("organization_type");
                return new Donor(userId, name, email, phone, address, username, password, orgType);
            case NGO:
                String regNo = rs.getString("registration_number");
                int people = rs.getInt("people_served_count");
                return new NGO(userId, name, email, phone, address, username, password, regNo, people);
            case VOLUNTEER:
                String vehicle = rs.getString("vehicle_type");
                boolean available = rs.getBoolean("is_available");
                return new Volunteer(userId, name, email, phone, address, username, password, vehicle, available);
            case ADMIN:
                String adminCode = rs.getString("admin_code");
                return new Admin(userId, name, email, phone, address, username, password, adminCode);
            default:
                return null;
        }
    }

    private void bindUpdateStatement(PreparedStatement stmt, User user) throws SQLException {
        stmt.setString(1, user.getName());
        stmt.setString(2, user.getEmail());
        stmt.setString(3, user.getPhone());
        stmt.setString(4, user.getAddress());

        String orgType = null;
        String regNo = null;
        Integer peopleServed = null;
        String vehicle = null;
        boolean isAvailable = true;
        String adminCode = null;

        if (user instanceof Donor) {
            orgType = ((Donor) user).getOrganizationType();
        } else if (user instanceof NGO) {
            NGO ngo = (NGO) user;
            regNo = ngo.getRegistrationNumber();
            peopleServed = ngo.getPeopleServedCount();
        } else if (user instanceof Volunteer) {
            Volunteer vol = (Volunteer) user;
            vehicle = vol.getVehicleType();
            isAvailable = vol.isAvailable();
        } else if (user instanceof Admin) {
            adminCode = ((Admin) user).getAdminCode();
        }

        setNullableString(stmt, 5, orgType);
        setNullableString(stmt, 6, regNo);
        if (peopleServed != null) {
            stmt.setInt(7, peopleServed);
        } else {
            stmt.setNull(7, Types.INTEGER);
        }
        setNullableString(stmt, 8, vehicle);
        stmt.setBoolean(9, isAvailable);
        setNullableString(stmt, 10, adminCode);
        stmt.setInt(11, user.getUserId());
    }

    private void updatePasswordHashInDb(Connection conn, int userId, String hashedPassword) throws SQLException {
        String sql = "UPDATE users SET password = ? WHERE user_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, hashedPassword);
            stmt.setInt(2, userId);
            stmt.executeUpdate();
        }
    }

    private void setNullableString(PreparedStatement stmt, int index, String val) throws SQLException {
        if (val != null) {
            stmt.setString(index, val);
        } else {
            stmt.setNull(index, Types.VARCHAR);
        }
    }
}
