-- RePlate Food Rescue & Surplus Redistribution Network
-- MySQL 8.0 Database Schema

CREATE DATABASE IF NOT EXISTS replate_db;
USE replate_db;

-- 1. Users table (Admin, Donor, NGO, Volunteer)
CREATE TABLE IF NOT EXISTS users (
    user_id INT AUTO_INCREMENT PRIMARY KEY,
    role VARCHAR(20) NOT NULL,
    name VARCHAR(100) NOT NULL,
    email VARCHAR(100) NOT NULL,
    phone VARCHAR(20) NOT NULL,
    address VARCHAR(100) NOT NULL,
    username VARCHAR(50) NOT NULL UNIQUE,
    password VARCHAR(255) NOT NULL,
    organization_type VARCHAR(50) NULL,
    registration_number VARCHAR(50) NULL,
    people_served_count INT NULL,
    vehicle_type VARCHAR(50) NULL,
    is_available BOOLEAN DEFAULT TRUE,
    admin_code VARCHAR(50) NULL
);

-- 2. Food Donations table
CREATE TABLE IF NOT EXISTS food_donations (
    donation_id INT AUTO_INCREMENT PRIMARY KEY,
    donor_id INT NOT NULL,
    donor_name VARCHAR(100) NOT NULL,
    food_name VARCHAR(100) NOT NULL,
    category VARCHAR(30) NOT NULL,
    is_perishable BOOLEAN DEFAULT TRUE,
    quantity INT NOT NULL,
    preparation_time VARCHAR(30) NOT NULL,
    expiry_time VARCHAR(30) NOT NULL,
    location VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at VARCHAR(30) NOT NULL,
    CONSTRAINT fk_donation_donor FOREIGN KEY (donor_id) REFERENCES users(user_id)
);

-- 3. NGO Donation Requests table
CREATE TABLE IF NOT EXISTS donation_requests (
    request_id INT AUTO_INCREMENT PRIMARY KEY,
    ngo_id INT NOT NULL,
    ngo_name VARCHAR(100) NOT NULL,
    category VARCHAR(30) NOT NULL,
    quantity_required INT NOT NULL,
    location VARCHAR(100) NOT NULL,
    priority VARCHAR(20) NOT NULL,
    status VARCHAR(50) NOT NULL,
    request_date VARCHAR(30) NOT NULL,
    CONSTRAINT fk_request_ngo FOREIGN KEY (ngo_id) REFERENCES users(user_id)
);

-- 4. Volunteer Assignments table
CREATE TABLE IF NOT EXISTS volunteer_assignments (
    assignment_id INT AUTO_INCREMENT PRIMARY KEY,
    donation_id INT NOT NULL,
    request_id INT NOT NULL,
    volunteer_id INT NULL,
    volunteer_name VARCHAR(100) NOT NULL,
    donor_location VARCHAR(100) NOT NULL,
    ngo_location VARCHAR(100) NOT NULL,
    food_details VARCHAR(150) NOT NULL,
    quantity INT NOT NULL,
    status VARCHAR(20) NOT NULL,
    CONSTRAINT fk_assign_donation FOREIGN KEY (donation_id) REFERENCES food_donations(donation_id),
    CONSTRAINT fk_assign_request FOREIGN KEY (request_id) REFERENCES donation_requests(request_id),
    CONSTRAINT fk_assign_volunteer FOREIGN KEY (volunteer_id) REFERENCES users(user_id)
);

-- 5. Donation History Audit Log table
CREATE TABLE IF NOT EXISTS donation_history (
    history_id INT AUTO_INCREMENT PRIMARY KEY,
    record_text VARCHAR(500) NOT NULL,
    logged_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
