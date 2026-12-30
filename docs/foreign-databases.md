# Working with foreign databases

You can connect to supported external databases and import tables into the current project.

## Manage drivers

1. Open **Tools → Drivers…** (or **File → Settings… → Manage Drivers…**).
2. Review bundled drivers (H2, PostgreSQL, SQLite) and available downloadable drivers
   (MariaDB, MySQL, SQL Server, DuckDB, Oracle, IBM Db2, Snowflake, Firebird and HSQLDB).
   Bundled drivers cannot be removed; all others are downloaded on demand.
3. For a downloadable driver, confirm the license and start the download. jtabular verifies the
   SHA-256 checksum and installs it atomically.
4. Use **Remove** to delete a downloaded driver.

## Configure a connection profile

1. Open **Tools → Connections…** (or **File → Settings… → Manage Connections…**).
2. Click **Add** to create a profile.
3. Enter a profile name and choose the driver.
4. Enter the host/port/database or provide a JDBC URL override, plus the username.
5. Optionally remember the password. Remembered passwords are stored encrypted in the separate `secrets.json` vault
   and are never written to `.jtab` files.
6. Click **Test** to verify the connection, then save the profile.

Use **Edit** or **Delete** to manage existing profiles.

## Unlock saved credentials

If you use remembered passwords, jtabular may ask you to unlock the credential store with your
master password. Use the credential controls in the Connections manager to lock/unlock, change the
master password, or delete all remembered passwords.

## Import tables

1. Choose **File → Import → From Database…**.
2. Select a saved connection profile (and unlock credentials if prompted).
3. Browse non-system schemas and select one or more tables.
4. Review target names and H2 type mappings; fix any loss warnings.
5. Start the import and monitor progress. Cancel stops the import and rolls back the current
   table.
6. After a successful import, the new tables appear in the Explorer.
