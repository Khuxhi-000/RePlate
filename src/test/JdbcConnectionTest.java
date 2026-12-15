package test;

import util.DBConnection;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * JDBC connectivity and schema verification test for RePlate.
 * Uses util.DBConnection (reading db.properties or environment variables).
 */
public class JdbcConnectionTest {

    private static final String[] EXPECTED_TABLES = {
        "users",
        "food_donations",
        "donation_requests",
        "volunteer_assignments",
        "donation_history"
    };

    public static void main(String[] args) {
        System.out.println("==================================================");
        System.out.println("     REPLATE JDBC & SCHEMA VERIFICATION TEST      ");
        System.out.println("==================================================");

        // Step 1: Verify MySQL JDBC Driver class is accessible on classpath
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            System.out.println("[PASS] MySQL JDBC Driver loaded: com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            System.out.println("[FAIL] MySQL JDBC Driver NOT found on classpath.");
            System.exit(1);
        }

        if (args.length > 0 && "--driver-only".equalsIgnoreCase(args[0])) {
            System.out.println("[INFO] Driver-only verification finished.");
            return;
        }

        // Step 2: Test connection via DBConnection
        if (!DBConnection.testConnection()) {
            System.out.println("[INFO] Ensure db.properties has your local MySQL password (or DB_PASSWORD env var is set).");
            System.exit(1);
        }

        // Step 3: Initialize schema and verify all 5 tables exist
        try {
            DBConnection.initializeSchema();
            System.out.println("[PASS] Executed sql/schema.sql cleanly.");

            try (Connection conn = DBConnection.getConnection()) {
                DatabaseMetaData meta = conn.getMetaData();
                String catalog = conn.getCatalog();
                for (String table : EXPECTED_TABLES) {
                    try (ResultSet rs = meta.getTables(catalog, null, table, new String[]{"TABLE"})) {
                        if (rs.next()) {
                            System.out.println("[PASS] Table verified: " + table);
                        } else {
                            System.out.println("[FAIL] Table missing: " + table);
                            System.exit(1);
                        }
                    }
                }
            }
        } catch (SQLException e) {
            System.out.println("[FAIL] Schema initialization/verification failed: " + e.getMessage());
            System.exit(1);
        }

        System.out.println("==================================================");
        System.out.println("   JDBC & SCHEMA VERIFICATION PASSED!             ");
        System.out.println("==================================================");
    }
}
