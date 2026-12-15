package util;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * Core Java JDBC connection utility for RePlate.
 * Loads database connection properties from db.properties (or environment variables)
 * without hardcoding or printing passwords.
 */
public class DBConnection {

    private static final String PROPERTIES_FILE = "db.properties";
    private static final String SCHEMA_FILE = "sql" + File.separator + "schema.sql";
    private static final String PLACEHOLDER_PASSWORD = "YOUR_MYSQL_PASSWORD_HERE";

    static {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            System.out.println(">> JDBC Error: MySQL Connector/J driver not found on classpath.");
        }
    }

    /**
     * Loads URL, username, and password from environment variables or db.properties.
     */
    private static Properties loadConfig() throws SQLException {
        Properties config = new Properties();

        File file = new File(PROPERTIES_FILE);
        if (file.exists()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                config.load(fis);
            } catch (IOException e) {
                throw new SQLException("Failed to read " + PROPERTIES_FILE + ": " + e.getMessage(), e);
            }
        }

        // Allow environment variables to override db.properties
        String envUrl = System.getenv("DB_URL");
        String envUser = System.getenv("DB_USER");
        String envPassword = System.getenv("DB_PASSWORD");

        if (envUrl != null && !envUrl.trim().isEmpty()) {
            config.setProperty("db.url", envUrl.trim());
        }
        if (envUser != null && !envUser.trim().isEmpty()) {
            config.setProperty("db.user", envUser.trim());
        }
        if (envPassword != null) {
            config.setProperty("db.password", envPassword);
        }

        String url = config.getProperty("db.url", "").trim();
        String user = config.getProperty("db.user", "").trim();
        String password = config.getProperty("db.password");

        if (url.isEmpty() || user.isEmpty() || password == null) {
            throw new SQLException("Database configuration missing. Ensure db.properties exists with db.url, db.user, and db.password.");
        }
        if (PLACEHOLDER_PASSWORD.equals(password)) {
            throw new SQLException("Database password in db.properties is still set to the placeholder. Please update db.password with your local MySQL password.");
        }

        return config;
    }

    /**
     * Opens and returns a new JDBC Connection to the configured MySQL database.
     */
    public static Connection getConnection() throws SQLException {
        Properties config = loadConfig();
        String url = config.getProperty("db.url").trim();
        String user = config.getProperty("db.user").trim();
        String password = config.getProperty("db.password");
        return DriverManager.getConnection(url, user, password);
    }

    /**
     * Verifies database connectivity and returns true if connection succeeds.
     */
    public static boolean testConnection() {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT VERSION(), DATABASE()")) {
            if (rs.next()) {
                System.out.println("[PASS] Connected to MySQL " + rs.getString(1)
                        + " (Database: " + rs.getString(2) + ")");
            }
            return true;
        } catch (SQLException e) {
            System.out.println("[FAIL] Database connection error: " + e.getMessage());
            return false;
        }
    }

    /**
     * Executes sql/schema.sql to ensure replate_db and all five tables exist.
     */
    public static void initializeSchema() throws SQLException {
        File schemaFile = new File(SCHEMA_FILE);
        if (!schemaFile.exists()) {
            throw new SQLException("Schema file not found at: " + SCHEMA_FILE);
        }

        StringBuilder sqlBuilder = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(schemaFile))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                    continue;
                }
                sqlBuilder.append(line).append("\n");
            }
        } catch (IOException e) {
            throw new SQLException("Failed to read schema file: " + e.getMessage(), e);
        }

        String[] statements = sqlBuilder.toString().split(";");
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            for (String rawSql : statements) {
                String sql = rawSql.trim();
                if (!sql.isEmpty()) {
                    stmt.execute(sql);
                }
            }
        }
    }

    /**
     * Safely closes JDBC resources (Connection, Statement, ResultSet) without throwing.
     */
    public static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
                // Ignore close exceptions
            }
        }
    }
}
