# RePlate — Food Rescue & Surplus Redistribution Network

> **Course:** Programming in Java  
> **Project Type:** Core Java Terminal-Based Menu-Driven Application with MySQL & JDBC  
> **Team Size:** 4 University Students  

---

## 1. Project Overview & Objectives

**RePlate** is a Core Java terminal-based application built to reduce food wastage by connecting surplus food donors (such as college messes, restaurants, and hotels) with NGOs and community shelters through coordinated volunteers.

### Key Objectives
1. **Reduce Food Wastage:** Enable donors to list surplus edible food before it expires.
2. **Automate Matching & Allocation:** Match NGO food requests against available donations by food category, quantity, expiry status, and regional distance.
3. **Prioritize Urgent Needs:** Process urgent NGO requests ahead of lower-priority ones using a `PriorityQueue`.
4. **Coordinate Volunteer Logistics:** Assign available volunteers, track pickups and deliveries, and release volunteers once deliveries complete.
5. **Reliable Persistence with MySQL & JDBC:** Persist users, donations, requests, assignments, and audit history in MySQL (`replate_db`) using `PreparedStatement` and transactions.
6. **Protect User Credentials:** Store passwords as salted `PBKDF2WithHmacSHA256` hashes instead of plaintext.
7. **Concurrent Expiry Monitoring:** Run a background daemon thread (`DonationExpiryChecker`) that safely expires outdated donations using `synchronized` methods.
8. **Maintain Audit History & Impact Metrics:** Record pickup/delivery events and dynamically calculate community impact statistics.

---

## 2. Problem Statement & Purpose

Every day, significant quantities of freshly prepared surplus food are discarded by college messes, restaurants, bakeries, and event venues while nearby NGOs and shelters face meal shortages. Without a fast, structured coordination system, edible food goes to waste.

**RePlate** provides a practical, lightweight coordination workflow:
```text
Donor lists surplus food ──> NGO creates prioritized request ──> DonationMatcher finds match & allocates quantity
        │                                                                      │
        ▼                                                                      ▼
Background thread auto-expires old food           Volunteer assigned ──> Pickup ──> Delivery + Receipt + History
```

---

## 3. Features & User Roles

| Role | Capabilities in Terminal Menu |
|---|---|
| **Donor** | Register/login, add surplus food donations (with validated times & quantities), view own donations, update quantities, cancel available donations. |
| **NGO** | Register/login (with validated `NGO-XX-XXX` registration number), browse available food, search/sort donations, create prioritized requests (`LOW`, `MEDIUM`, `HIGH`, `URGENT`) with instant auto-matching and volunteer assignment, view/track requests. |
| **Volunteer** | Register/login, view active assignments, mark pickup complete (`RESERVED` $\rightarrow$ `PICKED_UP`), mark delivery complete (`PICKED_UP` $\rightarrow$ `DELIVERED`, generating receipt & freeing volunteer), view history. |
| **Admin** | View all registered users (polymorphic role display), all donations, all NGO requests, all volunteer assignments, community impact report, system event history, regional 2D distance matrix, and live background expiry-checker thread status. |
| **Public / Guest** | Browse available donations, search by name/category/location, sort by quantity/expiry, and view the Community Impact Report. |

---

## 4. Technology Stack

- **Language:** Core Java (JDK 8+; verified on JDK 26.0.1, plain Java project without Maven/Gradle)
- **Database:** MySQL Server 8.0 (`replate_db`)
- **Database Connectivity:** Standard JDBC (`java.sql.*`) with MySQL Connector/J (`lib/mysql-connector-j-26.10.0.jar`)
- **Security:** Core Java `PBKDF2WithHmacSHA256` (`javax.crypto.SecretKeyFactory` + `java.security.SecureRandom`)
- **Legacy Backups:** Local CSV/text files in `data/` retained untouched as backup snapshots

---

## 5. Project Architecture & Six-Manager Design

### Package & Folder Structure

```text
RePlate/
├── compile.bat                     # Compiles all Java sources to bin\ with lib\* on classpath
├── run.bat                         # Runs main.MainMenu with bin;lib\* classpath
├── db.properties.example           # Template for local MySQL connection settings
├── db.properties                   # Local credentials (git-ignored; created locally by user)
├── .gitignore                      # Excludes bin/, *.class, IDE files, and db.properties
├── README.md                       # Project documentation
├── VIVA_GUIDE.md                   # Student viva defense guide (28 Q&As)
├── lib/
│   └── mysql-connector-j-26.10.0.jar
├── sql/
│   └── schema.sql                  # MySQL DDL script for replate_db
├── data/                           # Original CSV backup files (kept untouched)
│   ├── users.txt
│   ├── donations.txt
│   ├── requests.txt
│   ├── assignments.txt
│   └── history.txt
└── src/
    ├── main/
    │   └── MainMenu.java           # Console menus, input routing, thread startup/shutdown
    ├── manager/
    │   ├── UserManager.java        # JDBC persistence & caching for users & auth
    │   ├── DonationManager.java    # Thread-safe JDBC persistence & caching for donations
    │   ├── RequestManager.java     # JDBC persistence & PriorityQueue for NGO requests
    │   ├── AssignmentManager.java  # JDBC persistence & FK/role validation for assignments
    │   └── DistributionManager.java# Transactional pickup & delivery workflow + receipts
    ├── model/                      # Entities, enums, Displayable interface, FoodInventory
    ├── service/                    # DonationHistory (JDBC), DonationMatcher, FoodSearch, ImpactReport, DonationExpiryChecker
    ├── util/                       # DBConnection, PasswordUtil, CsvToMySqlMigrator, FileManager, InputValidator, CityDistanceMatrix, custom exceptions
    └── test/                       # JDBC & end-to-end verification test suites
```

### Responsibilities of the Six JDBC-Integrated Managers & `MainMenu`

| Component | Primary Table | Responsibilities |
|---|---|---|
| **`UserManager`** | `users` | Loads all users from MySQL into `ArrayList`/`HashMap`; handles registration (`PreparedStatement` + PBKDF2 hashing), duplicate username checks, PBKDF2 login verification, profile updates, and volunteer availability persistence. |
| **`DonationManager`** | `food_donations` | Loads donations into synchronized `FoodInventory`; inserts new donations (enforcing `donor_id` FK), updates quantities/statuses, cancels donations, and persists batch updates from `DonationExpiryChecker` inside a transaction. |
| **`RequestManager`** | `donation_requests` | Validates that `ngo_id` belongs to an existing `NGO` user in MySQL; inserts/updates/cancels requests via `PreparedStatement`; maintains an in-memory `PriorityQueue<DonationRequest>` for `PENDING` urgent-first ordering. |
| **`AssignmentManager`** | `volunteer_assignments` | Validates `donation_id`, `request_id`, and `VOLUNTEER` role for `volunteer_id`; stores SQL `NULL` when no volunteer is assigned; atomically creates assignments and marks volunteers busy (`is_available = false`) in one transaction. |
| **`DistributionManager`** | `volunteer_assignments`, `users`, `food_donations`, `donation_requests` | Coordinates `completePickup` and `completeDelivery`; executes multi-table status updates and volunteer release (`is_available = true`) inside a single JDBC transaction (`commit()` / `rollback()`), updating memory only after DB commit; prints receipts and logs history. |
| **`DonationHistory`** | `donation_history` | Loads chronological event logs from MySQL on startup; checks for duplicates and inserts new audit records via `PreparedStatement`, updating in-memory `historyRecords` only when DB insert succeeds. |
| **`MainMenu`** | *(Coordinates all)* | Initializes `FileManager` and all six managers in dependency order, runs the menu-driven console UI, validates inputs, prevents false success messages when DB calls fail, starts `DonationExpiryChecker`, and shuts it down cleanly via `interrupt()` and `join()`. |

---

## 6. Database Schema (`replate_db`)

Defined in [sql/schema.sql](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/sql/schema.sql):

| Table | Primary Key | Foreign Keys & Constraints | Purpose |
|---|---|---|---|
| **`users`** | `user_id` (`AUTO_INCREMENT`) | `username` (`UNIQUE NOT NULL`) | Stores `ADMIN`, `DONOR`, `NGO`, and `VOLUNTEER` accounts with role-specific columns and `password VARCHAR(255)` for PBKDF2 hashes. |
| **`food_donations`** | `donation_id` (`AUTO_INCREMENT`) | `fk_donation_donor`: `donor_id` $\rightarrow$ `users(user_id)` | Stores surplus food items, quantities, prep/expiry times, city location, and lifecycle status (`AVAILABLE`, `RESERVED`, `PICKED_UP`, `DELIVERED`, `CANCELLED`, `EXPIRED`). |
| **`donation_requests`** | `request_id` (`AUTO_INCREMENT`) | `fk_request_ngo`: `ngo_id` $\rightarrow$ `users(user_id)` | Stores NGO food demands, required quantities, city, priority (`LOW`–`URGENT`), and status (`PENDING`, `MATCHED`, `DELIVERED`, `CANCELLED`). |
| **`volunteer_assignments`** | `assignment_id` (`AUTO_INCREMENT`) | `fk_assign_donation`: `donation_id` $\rightarrow$ `food_donations(donation_id)`<br>`fk_assign_request`: `request_id` $\rightarrow$ `donation_requests(request_id)`<br>`fk_assign_volunteer`: `volunteer_id` $\rightarrow$ `users(user_id)` *(nullable)* | Tracks volunteer transport assignments. Unassigned volunteers are stored as SQL `NULL` rather than `0`. |
| **`donation_history`** | `history_id` (`AUTO_INCREMENT`) | — | Chronological audit log of system events, pickups, and deliveries (`record_text`, `logged_at`). |
| **`migration_log`** *(created by migrator)* | `log_id` (`AUTO_INCREMENT`) | `UNIQUE (source_file, line_number)` | Tracks migrated lines from `history.txt` using SHA-256 hashes so repeated migrations never duplicate history entries. |

---

## 7. JDBC Connection Configuration & Connector/J Setup

1. **MySQL Connector/J:**
   - The driver JAR is located at [lib/mysql-connector-j-26.10.0.jar](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/lib/mysql-connector-j-26.10.0.jar).
   - Both [compile.bat](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/compile.bat) (`-cp "lib\*"`) and [run.bat](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/run.bat) (`-cp "bin;lib\*"`) include `lib\*` on the classpath without requiring Maven or Gradle.
2. **Database Configuration (`DBConnection.java`):**
   - [DBConnection.java](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/src/util/DBConnection.java) loads `com.mysql.cj.jdbc.Driver` and reads settings from `db.properties` (with optional overrides from environment variables `DB_URL`, `DB_USER`, and `DB_PASSWORD`).
   - Placeholder passwords (`YOUR_MYSQL_PASSWORD_HERE`) are explicitly rejected, and passwords are never hardcoded or printed to console.

---

## 8. Installation & Setup for a New User

### Prerequisites
- **JDK 8 or higher** installed (`java` and `javac` available in terminal).
- **MySQL Server 8.0** installed and running on port `3306`.
- **MySQL Connector/J** JAR present in `lib/` (already included: `lib/mysql-connector-j-26.10.0.jar`).

### Step-by-Step Setup
1. **Create your local `db.properties` file:**
   Copy `db.properties.example` to `db.properties` in the project root:
   ```properties
   db.url=jdbc:mysql://localhost:3306/replate_db?createDatabaseIfNotExist=true&allowPublicKeyRetrieval=true&serverTimezone=Asia/Kolkata
   db.user=root
   db.password=YOUR_MYSQL_PASSWORD_HERE
   ```
   Replace `YOUR_MYSQL_PASSWORD_HERE` with your local MySQL password.
2. **Compile the project:**
   ```bat
   compile.bat
   ```
3. **Verify MySQL connectivity & create the schema:**
   ```bat
   java -cp "bin;lib\*" test.JdbcConnectionTest
   ```
   *(This automatically executes `sql/schema.sql` to create `replate_db` and all five tables, or you can run `sql/schema.sql` manually in MySQL Workbench.)*
4. **(Optional) Migrate starter CSV data from `data/` into MySQL:**
   ```bat
   java -cp "bin;lib\*" util.CsvToMySqlMigrator
   ```
   *(Note: If you start the application directly on an empty database, `UserManager`, `DonationManager`, and `RequestManager` will seed the starter sample records automatically.)*
5. **Run the application:**
   ```bat
   run.bat
   ```

---

## 9. CSV-to-MySQL Migration Process

[CsvToMySqlMigrator.java](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/src/util/CsvToMySqlMigrator.java) provides a safe, idempotent import from `data/*.txt` into MySQL:
- **Foreign-Key Order:** Migrates in strict dependency order: `users` $\rightarrow$ `food_donations` $\rightarrow$ `donation_requests` $\rightarrow$ `volunteer_assignments` $\rightarrow$ `donation_history`.
- **ID Preservation & Escaping:** Preserves existing primary IDs (`1..7`, `101..104`, `201`) and respects `FileManager` semicolon-escaped commas and quoted CSV parsing (`parseCsvLine`).
- **Unassigned Volunteers:** Converts `volunteerId <= 0` into SQL `NULL` rather than invalid ID `0`.
- **Transaction & Conflict Safety:** Runs inside a single JDBC transaction (`setAutoCommit(false)`). Explicitly detects conflicting IDs, duplicate usernames, and missing foreign keys—rolling back the entire transaction if any error occurs.
- **Idempotency:** Already-migrated rows are detected and reported as skipped; `history.txt` lines are tracked in `migration_log` so repeated runs produce **zero duplicates**.
- **Migration Report:** Prints counts of `Found`, `Migrated`, and `Skipped` rows per table, skip reasons, any errors, and commit/rollback confirmation.

---

## 10. Password Security (`PBKDF2WithHmacSHA256`)

[PasswordUtil.java](file:///d:/2nd%20Year-Sem%203/PJ/RePlate/src/util/PasswordUtil.java) secures all user passwords using Core Java cryptography:
- Generates a unique 16-byte random salt per user via `java.security.SecureRandom`.
- Derives a 256-bit key using `PBKDF2WithHmacSHA256` (`65,536` iterations) stored as `pbkdf2$<base64Salt>$<base64Hash>`.
- Verifies login attempts in constant time using `MessageDigest.isEqual(...)`.
- During CSV migration, plaintext passwords from `data/users.txt` are hashed before insertion into MySQL while `data/users.txt` remains untouched as a read-only backup.
- Passwords and hashes are never printed to console or migration logs.

---

## 11. Testing Instructions

After compiling with `compile.bat`, run any of the verification suites:

```bat
compile.bat
java -cp "bin;lib\*" test.JdbcConnectionTest
java -cp "bin;lib\*" test.MigrationTest
java -cp "bin;lib\*" test.UserManagerJdbcTest
java -cp "bin;lib\*" test.DonationManagerJdbcTest
java -cp "bin;lib\*" test.RequestManagerJdbcTest
java -cp "bin;lib\*" test.AssignmentManagerJdbcTest
java -cp "bin;lib\*" test.DistributionManagerJdbcTest
java -cp "bin;lib\*" test.DonationHistoryJdbcTest
java -cp "bin;lib\*" test.MainMenuJdbcTest
```

| Test Class | What It Verifies |
|---|---|
| `JdbcConnectionTest` | Connector/J driver, `DBConnection`, `sql/schema.sql`, and all 5 tables. |
| `MigrationTest` | CSV import, FK links, PBKDF2 hashes, idempotent second run, rollback on conflicts, `NULL` volunteer handling, untouched CSVs. |
| `UserManagerJdbcTest` | Loading 7 users, PBKDF2 login, bad-password rejection, duplicate username checks, registering all 4 roles, availability updates, reload persistence. |
| `DonationManagerJdbcTest` | Loading 4 donations, add/update/cancel, background `DonationExpiryChecker` persistence, FK enforcement, `FoodSearch`/`DonationMatcher`, reload persistence. |
| `RequestManagerJdbcTest` | Loading requests, NGO-only role validation, `PriorityQueue` ordering, status updates/cancellation, reload persistence. |
| `AssignmentManagerJdbcTest` | Loading assignments, FK/role validation, SQL `NULL` unassigned volunteer, reassignment, status transitions, reload persistence. |
| `DistributionManagerJdbcTest` | Full & partial allocation pickup/delivery transactions, volunteer release, receipt printing, rollback consistency on DB divergence. |
| `DonationHistoryJdbcTest` | Loading history, duplicate prevention, SQL error safety (no false memory success), `DistributionManager` logging. |
| `MainMenuJdbcTest` | Full simulated terminal session covering Donor, NGO, Volunteer, and Admin workflows, invalid input re-prompts, clean thread shutdown, and MySQL persistence. |

*(Note: `test.SystemTest` is the original pre-JDBC workflow test that leaves sample rows in storage if run directly; prefer the `JdbcTest` suites above when testing against live MySQL, as they clean up synthetic test rows afterward.)*

---

## 12. Sample Pre-Loaded Accounts

| Role | Username | Password | Details |
|---|---|---|---|
| **Admin** | `admin` | `admin123` | System Administrator |
| **Donor** | `abcmess` | `pass123` | ABC College Mess, Chandigarh |
| **Donor** | `greenleaf` | `pass123` | Green Leaf Restaurant, Mohali |
| **NGO** | `helpinghands` | `pass123` | Helping Hands NGO, Chandigarh |
| **NGO** | `hopefdn` | `pass123` | Hope Foundation, Ludhiana |
| **Volunteer** | `rahul` | `pass123` | Rahul (Bike), Chandigarh |
| **Volunteer** | `aman` | `pass123` | Aman (Car), Mohali |

---

## 13. Important Notes on Credentials & Backups

- **Never commit `db.properties`:** It is listed in `.gitignore` so personal MySQL passwords stay local. Share only `db.properties.example`.
- **CSV Backups Retained:** All original files in `data/` (`users.txt`, `donations.txt`, `requests.txt`, `assignments.txt`, `history.txt`) are preserved intact as read-only backups. MySQL (`replate_db`) is the primary persistent source of truth during application execution.
