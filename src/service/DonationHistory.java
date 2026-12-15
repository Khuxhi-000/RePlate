package service;

import util.DBConnection;
import util.FileManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;

/**
 * Maintains and displays historical records of completed,
 * cancelled, or expired donation and delivery events backed by MySQL table donation_history.
 */
public class DonationHistory {
    private ArrayList<String> historyRecords;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    private static final String SELECT_ALL_SQL =
            "SELECT record_text FROM donation_history ORDER BY history_id ASC";

    public DonationHistory(FileManager fileManager) {
        this.fileManager = fileManager;
        this.historyRecords = new ArrayList<>();
        loadHistory();
    }

    /**
     * Loads all history records from MySQL in chronological order.
     * Clears in-memory list first to avoid duplicates. Never modifies data/history.txt.
     */
    private void loadHistory() {
        historyRecords.clear();
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement stmt = conn.prepareStatement(SELECT_ALL_SQL);
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                String text = rs.getString("record_text");
                if (text != null && !text.trim().isEmpty()) {
                    historyRecords.add(text);
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error loading donation history: " + e.getMessage());
        }
    }

    /**
     * Persists a new history record into MySQL donation_history using PreparedStatement,
     * preventing duplicate entries and updating in-memory historyRecords only on DB success.
     */
    public void addRecord(String record) {
        if (record == null || record.trim().isEmpty()) {
            System.out.println(">> Error: Cannot save empty history record.");
            return;
        }

        String cleanRecord = record.trim();
        String checkDupSql = "SELECT 1 FROM donation_history WHERE record_text = ? LIMIT 1";
        String insertSql = "INSERT INTO donation_history (record_text) VALUES (?)";

        try (Connection conn = DBConnection.getConnection()) {
            try (PreparedStatement checkStmt = conn.prepareStatement(checkDupSql)) {
                checkStmt.setString(1, cleanRecord);
                try (ResultSet rs = checkStmt.executeQuery()) {
                    if (rs.next()) {
                        // Already persisted in MySQL; keep in-memory list consistent without duplicating
                        if (!historyRecords.contains(cleanRecord)) {
                            historyRecords.add(cleanRecord);
                        }
                        return;
                    }
                }
            }

            try (PreparedStatement insertStmt = conn.prepareStatement(insertSql)) {
                insertStmt.setString(1, cleanRecord);
                int rows = insertStmt.executeUpdate();
                if (rows > 0) {
                    // Update in-memory collection ONLY after successful DB insert
                    historyRecords.add(cleanRecord);
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Error saving history record: " + e.getMessage());
        }
    }

    public ArrayList<String> getHistoryRecords() {
        return historyRecords;
    }

    public void displayHistory() {
        System.out.println("\n================================================================================");
        System.out.println("                         FOOD DONATION & DELIVERY HISTORY");
        System.out.println("================================================================================");
        if (historyRecords.isEmpty()) {
            System.out.println("No history records available yet.");
        } else {
            for (int i = 0; i < historyRecords.size(); i++) {
                System.out.println((i + 1) + ". " + historyRecords.get(i));
            }
        }
        System.out.println("================================================================================");
    }
}
