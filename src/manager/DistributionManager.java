package manager;

import model.*;
import service.DonationHistory;
import util.DBConnection;
import util.FileManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;

/**
 * Coordinates pickup and delivery workflows, persists multi-table status updates
 * to MySQL inside JDBC transactions, releases volunteers upon completion,
 * and prints receipt-style output.
 */
public class DistributionManager {
    private AssignmentManager assignmentManager;
    private DonationManager donationManager;
    private UserManager userManager;
    private RequestManager requestManager;
    private DonationHistory donationHistory;
    @SuppressWarnings("unused")
    private FileManager fileManager;

    public DistributionManager(AssignmentManager assignmentManager, DonationManager donationManager,
                               UserManager userManager, RequestManager requestManager,
                               DonationHistory donationHistory, FileManager fileManager) {
        this.assignmentManager = assignmentManager;
        this.donationManager = donationManager;
        this.userManager = userManager;
        this.requestManager = requestManager;
        this.donationHistory = donationHistory;
        this.fileManager = fileManager;
    }

    /**
     * Marks pickup as completed by the volunteer.
     * Persists assignment (and related donation if fully allocated) in MySQL first,
     * updating in-memory state only after database commit succeeds.
     */
    public boolean completePickup(int assignmentId, String pickupTime, String notes) {
        VolunteerAssignment assignment = assignmentManager.getAssignmentById(assignmentId);
        if (assignment == null) {
            System.out.println(">> Error: Assignment ID not found.");
            return false;
        }

        if (assignment.getStatus() != DonationStatus.RESERVED) {
            System.out.println(">> Error: Assignment is not in ASSIGNED/RESERVED state.");
            return false;
        }

        FoodDonation donation = donationManager.getDonationById(assignment.getDonationId());
        boolean shouldUpdateDonation = (donation != null && donation.getQuantity() == 0);

        if (!shouldUpdateDonation) {
            // Single-table update: delegate directly to JDBC-backed AssignmentManager
            boolean updated = assignmentManager.updateAssignmentStatus(assignmentId, DonationStatus.PICKED_UP);
            if (!updated) {
                System.out.println(">> Error: Could not persist pickup status to database.");
                return false;
            }
        } else {
            // Multi-table update: execute atomically inside one JDBC transaction
            String updateAssignSql = "UPDATE volunteer_assignments SET status = ? WHERE assignment_id = ? AND status = 'RESERVED'";
            String updateDonSql = "UPDATE food_donations SET status = ? WHERE donation_id = ?";

            try (Connection conn = DBConnection.getConnection()) {
                conn.setAutoCommit(false);
                try (PreparedStatement assignStmt = conn.prepareStatement(updateAssignSql);
                     PreparedStatement donStmt = conn.prepareStatement(updateDonSql)) {

                    assignStmt.setString(1, DonationStatus.PICKED_UP.name());
                    assignStmt.setInt(2, assignmentId);
                    int assignRows = assignStmt.executeUpdate();
                    if (assignRows == 0) {
                        conn.rollback();
                        System.out.println(">> Error: Assignment is missing or no longer in RESERVED state in database.");
                        return false;
                    }

                    donStmt.setString(1, DonationStatus.PICKED_UP.name());
                    donStmt.setInt(2, donation.getDonationId());
                    int donRows = donStmt.executeUpdate();
                    if (donRows == 0) {
                        conn.rollback();
                        System.out.println(">> Error: Related donation #" + donation.getDonationId() + " not found in database.");
                        return false;
                    }

                    conn.commit();

                    // Update in-memory objects ONLY after DB transaction commits
                    assignment.setStatus(DonationStatus.PICKED_UP);
                    donation.setStatus(DonationStatus.PICKED_UP);

                } catch (SQLException e) {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                    }
                    System.out.println(">> Database Error during pickup transaction (rolled back): " + e.getMessage());
                    return false;
                } finally {
                    try {
                        conn.setAutoCommit(true);
                    } catch (SQLException ignored) {
                    }
                }
            } catch (SQLException e) {
                System.out.println(">> Database Connection Error during pickup: " + e.getMessage());
                return false;
            }
        }

        String record = "[" + LocalDate.now() + "] PICKUP: Assignment #" + assignmentId
                + " for " + assignment.getFoodDetails() + " (" + assignment.getQuantity() + " pkts) picked up by "
                + assignment.getVolunteerName() + " at " + pickupTime + ".";
        donationHistory.addRecord(record);

        System.out.println("\n>> Status Updated: Food picked up successfully!");
        return true;
    }

    /**
     * Marks delivery as completed to the NGO.
     * Atomically updates assignment status, volunteer availability, donation status,
     * and request status in MySQL inside one JDBC transaction before updating memory.
     * Displays a receipt and logs history on success.
     */
    public boolean completeDelivery(int assignmentId, String deliveryTime, String receiverName) {
        VolunteerAssignment assignment = assignmentManager.getAssignmentById(assignmentId);
        if (assignment == null) {
            System.out.println(">> Error: Assignment ID not found.");
            return false;
        }

        if (assignment.getStatus() != DonationStatus.PICKED_UP) {
            System.out.println(">> Error: Food must be picked up before marking delivery as completed.");
            return false;
        }

        User volUser = assignment.getVolunteerId() > 0
                ? userManager.getUserById(assignment.getVolunteerId())
                : null;
        boolean shouldReleaseVolunteer = (volUser instanceof Volunteer);

        FoodDonation donation = donationManager.getDonationById(assignment.getDonationId());
        boolean shouldUpdateDonation = (donation != null && donation.getQuantity() == 0);

        DonationRequest req = requestManager.getRequestById(assignment.getRequestId());
        boolean shouldUpdateRequest = (req != null);

        String updateAssignSql = "UPDATE volunteer_assignments SET status = ? WHERE assignment_id = ? AND status = 'PICKED_UP'";
        String updateVolSql = "UPDATE users SET is_available = TRUE WHERE user_id = ? AND role = 'VOLUNTEER'";
        String updateDonSql = "UPDATE food_donations SET status = ? WHERE donation_id = ?";
        String updateReqSql = "UPDATE donation_requests SET status = ? WHERE request_id = ?";

        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement assignStmt = conn.prepareStatement(updateAssignSql)) {
                assignStmt.setString(1, DonationStatus.DELIVERED.name());
                assignStmt.setInt(2, assignmentId);
                int assignRows = assignStmt.executeUpdate();
                if (assignRows == 0) {
                    conn.rollback();
                    System.out.println(">> Error: Assignment is missing or not in PICKED_UP state in database.");
                    return false;
                }

                if (shouldReleaseVolunteer) {
                    try (PreparedStatement volStmt = conn.prepareStatement(updateVolSql)) {
                        volStmt.setInt(1, volUser.getUserId());
                        volStmt.executeUpdate();
                    }
                }

                if (shouldUpdateDonation) {
                    try (PreparedStatement donStmt = conn.prepareStatement(updateDonSql)) {
                        donStmt.setString(1, DonationStatus.DELIVERED.name());
                        donStmt.setInt(2, donation.getDonationId());
                        int donRows = donStmt.executeUpdate();
                        if (donRows == 0) {
                            conn.rollback();
                            System.out.println(">> Error: Related donation #" + donation.getDonationId() + " not found in database.");
                            return false;
                        }
                    }
                }

                if (shouldUpdateRequest) {
                    try (PreparedStatement reqStmt = conn.prepareStatement(updateReqSql)) {
                        reqStmt.setString(1, "DELIVERED");
                        reqStmt.setInt(2, req.getRequestId());
                        int reqRows = reqStmt.executeUpdate();
                        if (reqRows == 0) {
                            conn.rollback();
                            System.out.println(">> Error: Related request #" + req.getRequestId() + " not found in database.");
                            return false;
                        }
                    }
                }

                conn.commit();

                // Update in-memory state ONLY after DB transaction commits
                assignment.setStatus(DonationStatus.DELIVERED);
                if (shouldReleaseVolunteer) {
                    ((Volunteer) volUser).setAvailable(true);
                }
                if (shouldUpdateDonation) {
                    donation.setStatus(DonationStatus.DELIVERED);
                }
                if (shouldUpdateRequest) {
                    req.setStatus("DELIVERED");
                    requestManager.getPriorityQueue().remove(req);
                }

            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                System.out.println(">> Database Error during delivery transaction (rolled back): " + e.getMessage());
                return false;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            System.out.println(">> Database Connection Error during delivery: " + e.getMessage());
            return false;
        }

        // Display receipt
        displayReceipt(assignment, donation, req, deliveryTime, receiverName);

        // Record history
        String donorName = donation != null ? donation.getDonorName() : "Donor";
        String ngoName = req != null ? req.getNgoName() : "NGO";
        String record = "[" + LocalDate.now() + "] DELIVERED: Donation #" + assignment.getDonationId()
                + " (" + assignment.getQuantity() + " pkts) from " + donorName
                + " to " + ngoName + " by Volunteer " + assignment.getVolunteerName()
                + ". Received by: " + receiverName + ".";
        donationHistory.addRecord(record);

        return true;
    }

    /**
     * Displays a clean terminal receipt.
     * Demonstrates StringBuilder for formatted multi-line text construction.
     */
    public void displayReceipt(VolunteerAssignment assignment, FoodDonation donation,
                               DonationRequest req, String deliveryTime, String receiverName) {
        String donorName = donation != null ? donation.getDonorName() : "Partner Donor";
        String ngoName = req != null ? req.getNgoName() : "Partner NGO";

        StringBuilder receipt = new StringBuilder(256);
        receipt.append("\n========================================\n");
        receipt.append("      FOOD REDISTRIBUTION RECEIPT\n");
        receipt.append("========================================\n");
        receipt.append("Donation ID : ").append(assignment.getDonationId()).append("\n");
        receipt.append("Assignment  : #").append(assignment.getAssignmentId()).append("\n");
        receipt.append("Donor       : ").append(donorName).append("\n");
        receipt.append("NGO         : ").append(ngoName).append("\n\n");
        receipt.append("Food        : ").append(assignment.getFoodDetails()).append("\n");
        receipt.append("Quantity    : ").append(assignment.getQuantity()).append(" packets\n\n");
        receipt.append("Delivered By: ").append(assignment.getVolunteerName()).append("\n");
        receipt.append("Received By : ").append(receiverName).append("\n");
        receipt.append("Time        : ").append(deliveryTime).append("\n");
        receipt.append("Pickup      : Completed\n");
        receipt.append("Delivery    : Completed\n\n");
        receipt.append("Thank you for helping reduce food waste.\n");
        receipt.append("========================================\n");

        System.out.print(receipt.toString());
    }
}
