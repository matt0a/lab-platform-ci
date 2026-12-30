-- The test databases accounts (main-application plan, step M4.2c, section 5d, Erratum 1, items E1 and E4). The one
-- shared init script of TwoAccountDatabase, and later of the shared TestcontainersConfiguration (M4.3) and of the
-- containers of M4.4.
--
-- Run by Testcontainers through withInitScript("db/test-accounts.sql"), over JDBC, inside start(), as the container
-- user "test": a superuser that owns the database "test". So the TEMPORARY revoke below takes effect (a revoke by a
-- non-owner would only warn), and CREATE ROLE by a superuser adds no membership of its own: pg_auth_members then holds
-- exactly the three grants below (TwoAccountDatabaseTest pins that set).
--
-- labplatform_owner       login, not a superuser, CREATE on schema public: runs Flyway and owns every object.
-- labplatform_runtime     the group role (no login) the migrations grant to (app_role = labplatform_runtime).
-- labplatform_app         login, member of the group (inherited), and allowed to SET ROLE to the owner without
--                         inheriting its rights: the class B phase of the seed reset in dev and ci (part (d)).
-- labplatform_app_deploy  login, member of the group only: a runtime account as a deployment has it.
--
-- The passwords are made up for throwaway containers and used nowhere else (TwoAccountDatabase holds the same).
-- No comment line of this file may hold a semicolon or a quote mark: the script splitter reads the file as text.

CREATE ROLE labplatform_owner LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD 'made-up-owner-test-only';
GRANT CREATE ON SCHEMA public TO labplatform_owner;

CREATE ROLE labplatform_runtime NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;

CREATE ROLE labplatform_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD 'made-up-app-test-only';
CREATE ROLE labplatform_app_deploy LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD 'made-up-deploy-test-only';

GRANT labplatform_runtime TO labplatform_app WITH INHERIT TRUE, SET TRUE;
GRANT labplatform_runtime TO labplatform_app_deploy WITH INHERIT TRUE, SET TRUE;
GRANT labplatform_owner TO labplatform_app WITH INHERIT FALSE, SET TRUE;

DO $$ BEGIN EXECUTE format('REVOKE TEMPORARY ON DATABASE %I FROM PUBLIC', current_database()); END $$;
