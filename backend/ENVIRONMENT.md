# Backend environment

This file lists every setting a deployment of the backend provides, and says which ones are secret. It is the contract between the application and whoever runs it, on AWS, in the Ministry server room or on a laptop (plan-main-app.md, step M2.1).

`EnvironmentDocTest` checks this file against the code in both directions: every `labplatform.*` setting the code declares is in a table here and every one in a table is declared, with its variable and its default; the "File" column of the "Secrets" table is exactly the set of files the application accepts in the secrets directory. `CommittedSecretsScanTest` reads the table under "Secrets" and checks that no YAML or properties file under `backend/src/main/resources` or `backend/src/test/resources` holds a value for one of them.

No value of any secret appears in this file, and none ever may.

## How settings reach the application

A setting can come from three places. The first one that has it wins.

1. **An environment variable.** Upper case, dots become underscores, dashes are removed. For example `labplatform.exports.max-rows` is `LABPLATFORM_EXPORTS_MAXROWS`.
2. **A file in the secrets directory.** The file holds only the value. Its name is the one in the "File" column of the table under "Secrets", for example `JWT_SECRET`, and no other file may be there: a file with any other name, a sub-folder, or a hidden file such as `.gitkeep` or `.DS_Store` stops the start. The names are checked when the folder is found, before anything is read from it, and the message names the files, never what they hold. (Every file there would otherwise become a setting, so a stray file could switch on a profile, chain another configuration file or change the logging.) A line break at the end of the file is ignored. The directory is `/run/secrets/` unless `LABPLATFORM_SECRETS_DIR` names another one. Docker and Kubernetes mount secrets there. If the directory does not exist, it is skipped.
3. **The configuration files packaged with the application** (`src/main/resources/application*.yaml`). They hold defaults only, never a secret.

So if `JWT_SECRET` is set both as an environment variable and as a file, the environment variable is used.

Prefer the secrets directory for secrets: a file is not shown in process listings or in the output of `docker inspect`. Never pass a secret as a command-line argument.

The secret files must be readable by the application's user (uid 10001 in the container image) and by nobody else: for example owned by 10001 with mode `0400`. Never make them readable by everyone.

On Windows, `/run/secrets/` means `\run\secrets\` on the current drive (for example `C:\run\secrets\`): a `dev` start reads that folder if it exists. To point it elsewhere, set the environment variable `LABPLATFORM_SECRETS_DIR` (ending with `/`) before the start, or pass `--LABPLATFORM_SECRETS_DIR=<folder>/` as an argument. The tests set it to a folder under `backend/target/` that does not exist, and a demo start sets it to an empty folder of its own run.

The `dev` and `demo` profiles also read the repository's `.env` file (see `env.example`). They are for this laptop only. No other profile reads `.env`.

## Secrets

| Variable | File | Setting | Needed by | Notes |
| --- | --- | --- | --- | --- |
| `JWT_SECRET` | `JWT_SECRET` | `labplatform.security.jwt-secret` | Every deployment | Signs login tokens. At least 32 random characters, for example the output of `openssl rand -base64 48`. Startup stops if it is missing, too short or still the example text from `env.example`, lazy initialisation (`spring.main.lazy-initialization`) included. |
| `SPRING_DATASOURCE_PASSWORD` | `spring.datasource.password` | `spring.datasource.password` | Every deployment | Password of the database user. As a file, the name is the setting's name, with dots: a file named `SPRING_DATASOURCE_PASSWORD` is not read (and stops the start). |
| `SEED_USER_PASSWORD` | `SEED_USER_PASSWORD` | `labplatform.seed.user-password` | Synthetic profiles only (`dev`, `demo`, `ci`) | Shared password of the eight seeded role logins. At least 12 characters and at most 72 UTF-8 bytes. Never set it anywhere else. |
| `POSTGRES_PASSWORD` | none | none | Docker Compose in `dev` and `demo` only | Password of the local PostgreSQL container. The application never reads it. |

## Required settings that are not secret

| Variable | Setting | What it is |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | `spring.datasource.url` | JDBC address of the PostgreSQL 17 database, for example `jdbc:postgresql://db.example:5432/labplatform`. |
| `SPRING_DATASOURCE_USERNAME` | `spring.datasource.username` | Database user. Flyway creates and changes the tables at startup, so this user needs the rights to do that. |

In `dev` and `demo` these three database settings are not used: Docker Compose starts the database and Spring Boot connects to it.

## Where secrets are read from

| Variable | Default | What it is |
| --- | --- | --- |
| `LABPLATFORM_SECRETS_DIR` | `/run/secrets/` | The secrets directory. It must end with `/`; startup stops otherwise. Set it as an environment variable. |

## Optional settings

Each has a default that suits a normal deployment. Startup stops with a plain message if a value is out of range; the message never repeats the value.

| Setting | Variable | Default | What it does |
| --- | --- | --- | --- |
| `labplatform.security.access-token-ttl` | `LABPLATFORM_SECURITY_ACCESSTOKENTTL` | `PT8H` | How long a login lasts (decision D13). At most 12 hours. |
| `labplatform.entry.lock-timeout` | `LABPLATFORM_ENTRY_LOCKTIMEOUT` | `PT30S` | Longest wait for a database lock when a sample or result is saved. |
| `labplatform.qc.lock-timeout` | `LABPLATFORM_QC_LOCKTIMEOUT` | `PT30S` | Longest wait for a QC lock. |
| `labplatform.qc.backfill.enabled` | `LABPLATFORM_QC_BACKFILL_ENABLED` | `true` | Evaluates stored QC readings at startup. Only the `ci` profile may switch it off. |
| `labplatform.qc.backfill.retry-delay` | `LABPLATFORM_QC_BACKFILL_RETRYDELAY` | `PT30S` | Wait before a failed backfill pass is repeated. |
| `labplatform.qc.backfill.max-attempts` | `LABPLATFORM_QC_BACKFILL_MAXATTEMPTS` | `5` | Failed passes before the backfill reports itself as failed. |
| `labplatform.qc.backfill.exhausted-retry-delay` | `LABPLATFORM_QC_BACKFILL_EXHAUSTEDRETRYDELAY` | `PT5M` | Wait between the passes after that. |
| `labplatform.rollups.lock-timeout` | `LABPLATFORM_ROLLUPS_LOCKTIMEOUT` | `PT30S` | Longest wait for a daily-rollup lock. |
| `labplatform.rollups.rebuild` | `LABPLATFORM_ROLLUPS_REBUILD` | not set | `full` rebuilds every daily rollup from the raw results at this start. Any other value stops startup. |
| `labplatform.rollups.nightly-cron` | `LABPLATFORM_ROLLUPS_NIGHTLYCRON` | `0 0 2 * * *` | When the nightly rebuild of the last 90 days runs, in Guyana time. |
| `labplatform.events.recovery-cron` | `LABPLATFORM_EVENTS_RECOVERYCRON` | `0 */5 * * * *` | When undelivered internal events are delivered again. `-` switches it off; only the tests do that. |
| `labplatform.exports.max-rows` | `LABPLATFORM_EXPORTS_MAXROWS` | `100000` | Most rows in one export. |
| `labplatform.exports.max-concurrent` | `LABPLATFORM_EXPORTS_MAXCONCURRENT` | `2` | Most exports built at the same time. |
| `labplatform.config.location` | `LABPLATFORM_CONFIG_LOCATION` | `classpath:config/` | Where the department and form configuration is read from. Leave it unset in a deployment. |
| `labplatform.jobs.lease` | `LABPLATFORM_JOBS_LEASE` | `PT5M` | How long a worker holds a claimed background job before another worker may take it over. Must be more than zero. |
| `labplatform.jobs.max-attempts` | `LABPLATFORM_JOBS_MAXATTEMPTS` | `5` | Claims of one background job before it is given up. At least 1. A job that already has more attempts than a lowered limit is claimed once more and then failed. |
| `labplatform.jobs.batch-size` | `LABPLATFORM_JOBS_BATCHSIZE` | `10` | How many due background jobs one run of the worker takes. At least 1. |
| `labplatform.jobs.poll-interval` | `LABPLATFORM_JOBS_POLLINTERVAL` | `PT2S` | The wait between the end of one run of the worker and the start of the next. Must be more than zero. |
| `labplatform.jobs.worker.enabled` | `LABPLATFORM_JOBS_WORKER_ENABLED` | `true` | Whether this instance runs background jobs. `false` stops the worker only: jobs are still queued, and another instance (or a later start) runs them. Only the tests switch it off. |
| `labplatform.jobs.purge-done-after` | `LABPLATFORM_JOBS_PURGEDONEAFTER` | `P7D` | How long a background job that has finished its work (done) is kept before the daily purge removes it. More than zero and at most 90 days (`P90D`); a longer value stops startup. |
| `labplatform.jobs.purge-failed-after` | `LABPLATFORM_JOBS_PURGEFAILEDAFTER` | `P30D` | How long a background job that was given up is kept, to be looked at, before the daily purge removes it. Never shorter than `labplatform.jobs.purge-done-after`, and at most 90 days (`P90D`); a longer value stops startup. |
| `labplatform.jobs.purge-cron` | `LABPLATFORM_JOBS_PURGECRON` | `0 30 3 * * *` | When the daily purge of done and given-up background jobs runs, in Guyana time. `-` switches it off: done and given-up jobs, with the texts they carry, are then kept until someone removes them. Startup stops if it is `-` and the active profiles are not exactly `test` or exactly `ci`, lazy initialisation (`spring.main.lazy-initialization`) included; in those two the application logs one warning when it starts. Never set it to `-` in a deployment (below). |
| `labplatform.files.root` | `LABPLATFORM_FILES_ROOT` | not set | The folder where stored files are kept (file storage, plan M2.13). Not set, or set to `false`: the application has no file storage, which is right until a part of it needs one (the first is the file import of stage 5). When set, it must be the absolute path of an existing folder that is not a symbolic link; startup stops otherwise, with a short report that names the setting and never the path, lazy initialisation (`spring.main.lazy-initialization`) included. See "File storage" below. |
| `server.port` | `SERVER_PORT` | `8080` | The HTTP port. |

A claimed job's lease is not renewed while it runs (plan M2.5), so the time-outs of anything a job calls (for example an email provider, from stage 9) must be shorter than `labplatform.jobs.lease`; otherwise another worker may run the same job while the first is still waiting.

The health contributor `jobs` reports `DOWN` while a background job was given up within the last 24 hours (plan M2.7); the overall `/actuator/health` status follows it. It is not part of `/actuator/health/readiness` or `/actuator/health/liveness`, so a failed job never takes the application out of service or restarts it. Probe those two, not the overall status. `/actuator/health/database` answers DOWN when the application's connection to its database is not valid. With the database unreachable, that answer can take up to 30 seconds (the connection pool's default wait for a connection, which the application does not change); a caller that gives up sooner gets no answer, which does not show that the database is down. An overall DOWN with readiness UP means that something outside readiness has failed. A background job given up within the last 24 hours is one possible cause (its log line is `Job <id> (<kind>) attempt <n> failed (<code>); given up`); a database that stopped answering after the start is another; any other health contributor, such as disk space, a third. Look at `/actuator/health/database` and at the log before naming the cause. A count that cannot be read behind the `jobs` contributor (the contributor then reports `UNKNOWN`) does not change the overall status; it shows only in the log, at WARN for an exception and at ERROR for an `Error`.

A background job's payload holds record ids, codes, and texts the server builds from its own templates out of fields that identify no patient (decision D194); never a patient code, an accession number, a person's name, a login name or anything a user typed. The comments V36 wrote on the table `job` and on its column `payload` are older and stricter than this rule and are corrected by the next migration that touches `job`.

**Alert emails stopped.** Since plan M2.10 every alert email is a background job of kind `alert-email`, sent by the worker; the in-app notification is written at once and does not depend on it. What the log shows for an email that did not go out:

- `Job <id> (alert-email) attempt <n> failed (<code>); retry in <delay>` (WARN): this attempt failed and the job waits for its next one (back-off 30 seconds, 2 minutes, 10 minutes, then 1 hour).
- `Job <id> (alert-email) attempt <n> failed (<code>); given up` (WARN): the last attempt (`labplatform.jobs.max-attempts`) failed. The job is kept as given up until the daily purge removes it (`labplatform.jobs.purge-failed-after`), and the `jobs` health contributor reports `DOWN` for 24 hours.
- `Job <id> (alert-email) could not be finished (<code>); it is claimed again after its lease` (WARN): the outcome could not be written; while attempts remain, the job is run again once its lease has passed, under the same idempotency key.
- `Job <id> (alert-email) failed: its lease expired at the attempt limit` (WARN): no attempt remains, so the job is given up without being run again. Its last attempt ended without recording an outcome, so that email may or may not have gone out.
- `Job <id> (alert-email) has no handler; failed (NO_HANDLER)` (WARN): the running version has no handler for the kind; the job is given up at once.
- `Alert email job ended without sending (<code>)`: not a failure but a decision. At INFO, `RECIPIENT_NO_LONGER_ELIGIBLE` when the recipient was disabled or lost access to the department before the send, `NOTIFICATION_NOT_IN_DEPARTMENT` when the notification is missing or belongs to another department; at WARN, `RECIPIENT_NO_LONGER_ELIGIBLE` when the job names someone other than the notification's recipient (a fault of a producer or of the data).
- No line at all: no instance runs the worker (see `labplatform.jobs.worker.enabled` and "Never set in a deployment"). The jobs wait in the queue and nothing reports it yet.

An email that was given up is not sent again: no instance retries it after the last attempt, and the application has no way to resend it. The notification in the application still shows the alert to every recipient it was written for, whether or not its email went out.

**The first deployment of the cut-over (plan M2.10)** starts from a quiet state: no QC run, review or culture is saved while the earlier version stops. An alert email that the earlier version had not yet sent when it stopped cannot be recovered, because that version sent its emails after the commit, outside any job, and the new version does not make jobs for notifications that already exist; their in-app notifications stay.

Neither keeping time can be set above 90 days (decision D214). That is a limit on the two settings, not a promise about every row: a done or given-up job is removed by the next daily purge that succeeds after its keeping time has passed. A purge that fails, or a schedule that runs seldom (see `labplatform.jobs.purge-cron` and "Never set in a deployment"), keeps rows longer. A job's dedupe key (for example one email per notification) prevents a second job only while the earlier one is still in the table: after the purge has removed it, the same key can be queued again.

## File storage

When `labplatform.files.root` is set, the application keeps stored files in that folder (plan M2.13). The value `false`, like no value, means no file storage.

- It creates two folders in it, `objects` (the stored files) and `staging` (files being written), and leaves anything else in the folder alone. At every start it deletes the files in `staging` that a write cut short and whose last-write time is more than an hour before the starting machine's clock; younger ones are left, because another instance sharing the folder may still be writing them. A folder inside `staging` stops the start; a file that another instance publishes or removes while the start looks at it is simply skipped.
- Each stored file is one file under `objects`, holding a short header (with the length and a SHA-256 checksum of the content) and the content. A new version is written in full in `staging`, forced to disk, then moved over the old one in one step, so a reader always gets a whole version. On Linux every folder on the way to the file, and the file's own folder after the move, is forced to disk too, so a write that has finished survives a power cut. Windows cannot force a folder; there, and only there, the application starts without it and says so in one line of its log. On any other system, a folder that cannot be forced at start stops the start. A file whose length or checksum does not match is refused, never returned in part.
- Use a folder on a local disk of the machine or the container (for example a mounted volume). Both `objects` and `staging` must be on the same file system, because the final move must be a rename. A network share may not rename in one step; do not use one.
- While the application runs, folders under the root are not to be removed or replaced by anything but the application. If one is, a later write makes its own folders durable again (every write forces all the folders on its way, whoever created them), a stored file in a removed folder reads as absent, and nothing else is promised.
- The folder must belong to the application's user (uid 10001 in the container image) and be writable by nobody else. A symbolic link anywhere under `objects` is refused for every operation, and so is a root that is itself a symbolic link: give the folder's real path.
- Several running instances may share the folder, for example while a new container replaces the old one. The hour is a rule of thumb, not a guarantee: it compares the time the writing machine's clock put on a file with the starting machine's clock, so clocks that differ or jump, or a write that stalls for more than an hour, can let a start remove a file another instance is still writing. That write then fails when it tries to put the file in place; nothing stored is damaged.
- If the folder is refused at start (empty, not a path, relative, missing, a file, a symbolic link, `objects` or `staging` not real folders, a folder inside `staging`, or a folder that cannot be forced to disk), the application stops with a short report that names the setting and never the path.
- Back the folder up with the database. Nothing is stored there yet (stage M2 has no user of file storage). Once patient data is stored there (the file import of stage 5 is the first user), the volume that holds the folder must be encrypted, and its backups are patient data and are kept and protected as such (`docs/DEFERRED.md` items 63 and 64).

## Database accounts

The audit log is append-only at the database (plan-main-app.md, section 5d, step M4.2). The migration that makes it so grants the rights of the serving login (the account the running application connects with) to a group role, a role without login that the serving login is a member of; the owner (the migration account, which runs the migrations and owns the tables) is not. The setting below names that role; the application checks it and only then hands it to the migration as Flyway's placeholder `app_role`. Set the setting, never the placeholder: the application writes its checked value over `app_role`, and refuses to start, with a fixed message, if the placeholders also hold a key that differs from `app_role` only in letter case (Flyway reads placeholder names without regard to case, so such a key could win), a key that starts with `flyway` in any case (Flyway's own placeholders share those names), or a placeholder prefix, suffix or separator other than Flyway's defaults. It also refuses a `spring.flyway.default-schema` or `spring.flyway.schemas` value that is not a plain schema name. Until the two-account set-up of stage 4 is finished, only the tests use it; a deployment and the `dev` and `demo` profiles keep one account and leave it empty. The grants and the default privileges run once, when that migration is applied: setting `labplatform.db.app-role` later re-runs nothing (Flyway's checksum leaves placeholder values out, so it sees no change). A database first migrated with one account (the rehearsal database, any early pilot) therefore needs the same grants applied by a reviewed script before it can run with two accounts.

| Setting | Variable | Default | What it does |
| --- | --- | --- | --- |
| `labplatform.db.app-role` | `LABPLATFORM_DB_APPROLE` | empty | The group role the migration grants to: read and write on every table, read and insert only on the audit log, read only on `audit_read_action` and Flyway's history, and the right to run the audit log's purge function. Empty means one account: the grants are skipped, and the one account owns everything. A value must be a plain role name (lower case letters, digits and underscores, starting with a letter or an underscore, at most 63 characters), and not `public` (which PostgreSQL reads as every role), `none` or a name starting `pg_` (PostgreSQL's own roles). Startup stops on any other value before any migration runs, with a fixed message that does not repeat it (Spring Boot's own failure report gives the same fixed reason and no value). |

With two accounts (required for any deployment from steps M4.4 and M4.4a, which refuse a one-account deployment; neither is built yet), a serving login that holds no grant of the owner's role and owns neither the database nor the schema (what M4.4a's start check will require) cannot change, delete or empty an audit record: its grants do not allow it, and a database trigger refuses it as well. It can add records (it writes the log), and it can remove them only through the purge function, which never removes a record of a read younger than 2 years or any other record younger than 10 years and records each purge. The purge function may be run by the group role and by the owner; `EXECUTE` is revoked from every other role (a superuser can run anything). The owner (the migration account), any login that can become it and a superuser are stopped from accidents only: the trigger refuses their plain `UPDATE`, `DELETE` and `TRUNCATE`, but the owner can switch the trigger's setting on for itself or disable the trigger, and a superuser can also switch every trigger off for its session (`session_replication_role`); any of them can remove records of any age, with no record of the purge. A serving login that holds a grant of the owner's role can become the owner, so it is one of these: the `dev` and `ci` reset login is such a login (below), and so is the runtime login of the shared test accounts. An owner of the database or of the schema can drop the audit tables outright, and no trigger fires on a drop. With one account (below) the application itself is the owner, and in `dev` and `demo` the Docker Compose database account it uses is a superuser: there only accidents are stopped.

**Two classes of append-only table** (plan-main-app.md, section 5d, step M4.2a; `shared.AppendOnlyTables`, checked by `AppendOnlyTablesTest`):

- **Class A, the audit tables** (`audit_event`, `audit_read_action`): with two accounts the group role may only read them (and insert into `audit_event`), and a database trigger refuses every change and every emptying of them, so a serving login as above (no grant of the owner's role, owning neither the database nor the schema) removes rows of `audit_event` only through the audit log's purge function and never changes `audit_read_action`. Against the owner, any login that can become it and a superuser, and so with one account, the trigger stops accidents only, and an owner of the database or the schema can drop the tables; with one account a plain `INSERT` into `audit_read_action` (which the trigger does not cover) can also move an action under the shorter purge floor. The seed's reset never touches them.
- **Class B, the history tables** (none yet; later the QC sign-offs, the import manifest and the susceptibility tables): the group role holds exactly read, insert and `MAINTAIN` on them; the table's own migration revokes the rest. Their comment begins `Append-only (class B):`. From step M4.2b, the seed's reset clears their synthetic rows first, as the owner, in its own transaction.
- **Neither**: derived and working tables the application rebuilds or empties itself (the daily result rollups and their markers, the rollup versions, the QC backfill's progress); ordinary tables.

With one account (the `dev` and `demo` profiles, CI's browser stack and, until M4.4, any deployment) that account owns every table (in `dev` and `demo` it is also a superuser), so class B is not enforced there, and for class A the trigger stops only accidental statements (the account is the owner and can open or disable it). From step M4.4a every such start logs one warning, worded exactly: "The database account can change the audit log and the history tables; allowed only with synthetic data."

**The seed's reset with two accounts** (step M4.2b). A reset (`labplatform.seed.reset=true`, in `dev` and `ci` only) first deletes the synthetic rows of the class B tables as the owner: it runs `SET LOCAL ROLE <owner>` on its own connection, inside its own transaction, and `SET LOCAL ROLE NONE` after. The runtime login may do that only if the database administrator granted it the owner's role without its rights: `GRANT <owner> TO <runtime login> WITH INHERIT FALSE, SET TRUE` (PostgreSQL 16 or later). Without that grant a reset while any class B table is one the seed can fill stops (whether or not it holds rows), writes nothing, and logs one line: "The reset cannot clear the history tables: the runtime account may not act as the database owner (ENVIRONMENT.md, Database accounts)." With one account the switch is skipped, and so it is when no class B table is one the seed can fill (none is yet): then the reset takes no role and needs no grant. Never grant this outside `dev` and the test databases; from step M4.4a the start check refuses it in any other profile. A developer who runs two accounts in `dev` must also switch Spring Boot's Docker Compose support off (`spring.docker.compose.enabled=false`) and set `spring.datasource.*` to the runtime login and `spring.flyway.user` and `spring.flyway.password` to the owner by hand: with Compose support on, Spring Boot takes the Compose database's own login for Flyway and ignores `spring.flyway.user`.

## Audit log

A read of a sample or a result (one sample, a sample looked up by its accession number, one result, a page of the results list) writes its audit record and commits it before the answer is written, so a record means "served or about to be served" (plan-main-app.md, section 5d, step M4.6). It can over-record, never under-record:

- A server that stops between the commit and the answer leaves a record for an answer that was not delivered.
- A `HEAD` request on one of the three `GET` reads (`/api/v1/samples/{id}`, `/api/v1/results/{id}`, `/api/v1/results`) runs the same handler, so it writes the same record although no body is sent.

If the record cannot be saved, the read answers 503 (`audit-unavailable`) and shows nothing.

## Identity mode

How people sign in (plan-main-app.md, stage M3, step M3.9). `labplatform.identity.mode` has no default: a start without it, or with any value but `local` or `oidc`, stops with a short report that names the setting and never repeats the value.

- `local`: the application checks passwords itself, against the synthetic seeded role logins. Allowed only when at least one profile is active and every active profile is `dev`, `demo`, `ci` or `test`; the start stops otherwise. The packaged files set it for those four profiles.
- `oidc`: sign-in through the identity provider (OpenID Connect, with a second factor). Allowed in every profile, and the mode a deployment uses. It needs the settings below that have no default; the start stops, naming each missing one, until they are set. `SEED_USER_PASSWORD` must not be set in this mode (the start stops). In `oidc` mode no password is ever checked or stored: the password encoder, the local sign-in and the seeded users do not exist, and the local sign-in path answers 404.

Until stage M3's provider steps are built (M3.15 onwards), these settings are only checked for presence; the client secret (`OIDC_CLIENT_SECRET`) and the username binding's settings join this table in their own steps.

| Setting | Variable | Default | What it does |
| --- | --- | --- | --- |
| `labplatform.identity.mode` | `LABPLATFORM_IDENTITY_MODE` | not set | `local` or `oidc`, as above. |
| `labplatform.identity.oidc.issuer-uri` | `LABPLATFORM_IDENTITY_OIDC_ISSUERURI` | not set | The provider's issuer. Required in `oidc` mode. |
| `labplatform.identity.oidc.client-id` | `LABPLATFORM_IDENTITY_OIDC_CLIENTID` | not set | The application's client id at the provider. Required in `oidc` mode. |
| `labplatform.identity.oidc.scopes` | `LABPLATFORM_IDENTITY_OIDC_SCOPES` | `openid` | The scopes asked for. |
| `labplatform.identity.oidc.public-origin` | `LABPLATFORM_IDENTITY_OIDC_PUBLICORIGIN` | not set | The address people open the application at (for example `https://labs.<domain>`); the provider's redirect address is built from it. Required in `oidc` mode. |
| `labplatform.identity.oidc.mfa-check` | `LABPLATFORM_IDENTITY_OIDC_MFACHECK` | `amr-mfa` | How the sign-in shows the second factor: `amr-mfa`, `acr-in`, `amr-combination` or `provider-enforced`. |
| `labplatform.identity.oidc.mfa-policy-verification` | `LABPLATFORM_IDENTITY_OIDC_MFAPOLICYVERIFICATION` | not set | With `provider-enforced` only, and then required: the reference to the deployment checklist item recording who checked the provider's mandatory second factor, when and how. |
| `labplatform.identity.oidc.fresh-authentication-verification` | `LABPLATFORM_IDENTITY_OIDC_FRESHAUTHENTICATIONVERIFICATION` | not set | The reference to the deployment checklist item recording that the provider asks for the password and second step at every sign-in and reports when it did. Required in `oidc` mode. |
| `labplatform.identity.oidc.logout-style` | `LABPLATFORM_IDENTITY_OIDC_LOGOUTSTYLE` | not set | How sign-out reaches the provider: `rp-initiated`, `cognito` or `none`. Required in `oidc` mode. |
| `labplatform.identity.oidc.auth-time-skew` | `LABPLATFORM_IDENTITY_OIDC_AUTHTIMESKEW` | `PT2S` | Clock tolerance of the sign-in's freshness check. At most 10 seconds. |

## Sessions

How long a sign-in lasts (plan-main-app.md, stage M3, step M3.10). The application keeps its own session table; a session ends after the idle limit without use, and in any case at the absolute lifetime. Out of range stops the start with a short report naming the setting.

| Setting | Variable | Default | What it does |
| --- | --- | --- | --- |
| `labplatform.session.idle-timeout` | `LABPLATFORM_SESSION_IDLETIMEOUT` | `PT15M` | How long a session lives without use. From 5 to 60 minutes. |
| `labplatform.session.absolute-lifetime` | `LABPLATFORM_SESSION_ABSOLUTELIFETIME` | `PT8H` | How long a session lives at most, whatever the use. At least the idle limit and at most 12 hours. |
| `labplatform.session.ended-retention` | `LABPLATFORM_SESSION_ENDEDRETENTION` | `P7D` | How long an ended session's row is kept before it is deleted; the audit log keeps the record of each sign-in and its end. At least one hour. |

## Synthetic profiles only

These settings work only in the `dev`, `demo` and `ci` profiles, which hold synthetic data. Startup stops if the seed is switched on in any other profile.

| Setting | Variable | Default | What it does |
| --- | --- | --- | --- |
| `labplatform.seed.enabled` | `LABPLATFORM_SEED_ENABLED` | `false` | Loads 180 days of synthetic data at startup. |
| `labplatform.seed.anchor` | `LABPLATFORM_SEED_ANCHOR` | today in Guyana | Last day of the synthetic data (`YYYY-MM-DD`). Required when the seed runs in `demo`. |
| `labplatform.seed.reset` | `LABPLATFORM_SEED_RESET` | `false` | Deletes the synthetic data first and loads it again (`dev` and `ci` only). |

`SEED_USER_PASSWORD` (see "Secrets") belongs here too.

## Never set in a deployment

- `SPRING_PROFILES_ACTIVE` (or `spring.profiles.active` in any form) naming `dev`, `demo`, `ci` or `test`: those profiles read `.env`, start Docker Compose, create the seeded users or switch checks off.
- `TRACE` or `DEBUG` for the loggers `org.hibernate.orm.jdbc.bind` and `org.springframework.jdbc.core.StatementCreatorUtils`, or any parent logger of theirs, root included, at `TRACE`: they write query values, which include patient codes and accession numbers, to the log. The packaged logging configuration (`logback-spring.xml`) pins both at `INFO`, so a raised parent alone does not switch them on; setting them directly would not either: the floor refuses every library line below INFO, and under a developer's lift a library event at TRACE never passes, nor one at DEBUG that came through the `java.util.logging` bridge (so not Hibernate's bind values either when Hibernate is made to log that way). The pins stay as a second line.
- Any `management.*` or `springdoc.*` setting: the packaged values keep the actuator to health and info and the API description switched off.
- `logging.config` in any form (`LOGGING_CONFIG`, `-Dlogging.config`): another logging configuration file can leave out every protection in "What the log holds".
- The system property `org.springframework.boot.logging.LoggingSystem`: set to another logging system, it can leave out every protection in "What the log holds", as `logging.config` can; set to `none`, it leaves only the application's own first configuration in place, without the logger-level pins and without any `logging.*` setting (see "A switched-off or replaced logging system").
- Any `java.util.logging` configuration that gives its root logger a handler other than the runtime's single default console handler: the system properties `java.util.logging.config.file`, `java.util.logging.config.class` and `java.util.logging.manager`, a changed `logging.properties` of the Java runtime, or a Java agent that installs a handler. With such a handler the application cannot route `java.util.logging` into its log, and every record of the whole run (Tomcat's, the database driver's) goes to that handler, messages included, with nothing withheld or replaced.
- A Java agent (`-javaagent`, also through `JAVA_TOOL_OPTIONS` or `JDK_JAVA_OPTIONS`): it runs before the application starts and prints outside its log.
- A secret in `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS` or `_JAVA_OPTIONS`, or a `-D` setting in them that holds one: the Java runtime prints each of these variables whole on standard error as it starts (`Picked up JAVA_TOOL_OPTIONS: …`, `NOTE: Picked up JDK_JAVA_OPTIONS: …`, `Picked up _JAVA_OPTIONS: …`), before the application's log exists and outside it.
- A `banner.txt` on the class path, or `spring.banner.location` (`SPRING_BANNER_LOCATION`), with placeholders in it: Spring Boot prints the banner straight to standard output, outside the log, and a placeholder prints a setting's value. The application ships no banner.
- A secret in a file name, a configuration location or a profile name: a start that fails while its configuration loads names the files, locations and profiles involved.
- A secret as the value of a setting that can be rejected: under a key that belongs to another setting than its own (a misspelling can land on one). A key that belongs to no setting at all is ignored, not reported. A setting that cannot be converted to its type, or whose value a check refuses while the settings are bound, is reported by the application's own report by its name, where it was set and its type, never its value (plan step M2.6w; a settings record of the application that refuses with one of its own constant texts is left to Spring Boot's report, which then prints that text and no value, and any other refusal of such a record gets the application's sentence); a few other reports still print values (see "A start that fails while its configuration loads"). The three secret settings under their own names are safe from this: each is plain text that Spring Boot never rejects, and the application's own checks of the token signing key and of the seeded users' password report with fixed messages that never hold the value (`InvalidJwtSecretFailureAnalyzer`, `InvalidSeedPasswordFailureAnalyzer`; shown by `JwtPropertiesTest`, `SeedPropertiesTest` and `SecretSettingsShapeTest`, which keeps every secret setting plain text with no constraint). Under another key they are not.
- Tomcat's access log, `server.tomcat.accesslog.*` in any form (`SERVER_TOMCAT_ACCESSLOG_ENABLED` and the rest): Tomcat then writes every request line, its path and query string included, straight to a file of its own, outside the logging configuration and every protection in "What the log holds". A path a client sends is written as sent, also for a request that ends in "not found".
- `spring.jpa.show-sql` (`SPRING_JPA_SHOW_SQL`) or Hibernate's own `hibernate.show_sql` (`spring.jpa.properties.hibernate.show_sql`): Hibernate then prints every SQL statement with `System.out.println` straight to standard output, outside the log and every protection in "What the log holds". The values bound to a statement are not in that line, only its text.
- The system property `javax.net.debug`, in any form (`-Djavax.net.debug`, also through `JAVA_TOOL_OPTIONS` or `JDK_JAVA_OPTIONS`): set to any value but an empty one, the Java runtime's TLS code writes its own trace straight to standard error, outside the log (set empty, it hands the same trace to the runtime's platform logger instead), and with `all`, or a value that names `plaintext`, the trace holds a hex dump of every TLS record before encryption and after decryption. Over a TLS connection to the database those records are the SQL statements, the values bound to them and the rows returned, patient codes and accession numbers included.
- The Java runtime's heap-dump options, `-XX:+HeapDumpOnOutOfMemoryError` and `-XX:HeapDumpPath`, also through `JAVA_TOOL_OPTIONS` or `JDK_JAVA_OPTIONS`: a heap dump holds whatever the process held at that moment, records and secrets included. The application's own image definition, `backend/Dockerfile`, sets none.
- Java Flight Recorder, in any form (`-XX:StartFlightRecording`, also through `JAVA_TOOL_OPTIONS` or `JDK_JAVA_OPTIONS`, or `jcmd <pid> JFR.start` on a running process): with its default settings a recording file holds every environment variable of the process, every system property and the runtime's command line, each with its value, secrets included, outside the log.
- `-XX:+CreateCoredumpOnCrash`, in any form (`JAVA_TOOL_OPTIONS` or `JDK_JAVA_OPTIONS` among them), or anything else that turns the Java runtime's core dump back on: a core file holds the whole memory of the process. The container image starts the runtime with `-XX:-CreateCoredumpOnCrash`.
- `labplatform.jobs.purge-cron` (`LABPLATFORM_JOBS_PURGECRON`) set to `-`: it switches the daily purge off, so done and given-up background jobs, with the texts they carry, are kept until someone removes them. Startup stops with it unless the active profiles are exactly `test` or exactly `ci`, which a deployment never names (first item). A cron expression that is valid but fires never or rarely (for example only on 29 February) has the same effect, and the application cannot recognise it: check the value before a deployment.
- `labplatform.jobs.worker.enabled` (`LABPLATFORM_JOBS_WORKER_ENABLED`) set to `false` on every instance: at least one instance of a deployment must run the worker. Without one, background jobs, alert emails among them, are queued and never run, and nothing reports it: the `jobs` health contributor counts only jobs that were given up. Switching it off on some instances of a deployment, while at least one runs it, is allowed.
- `spring.main.lazy-initialization` (`SPRING_MAIN_LAZYINITIALIZATION`) set to `true`: the start-up checks of the token signing key, the secrets directory, the department configuration files, the QC backfill switch, the synthetic seed's profile and anchor checks, the purge switch and the file store's folder (`labplatform.files.root`) still stop the start under it, before the web server listens, and so do the logging configuration's own refusals in "What the log holds" and "Library DEBUG lines for a developer" (a pattern given to the console's encoder, the lift started without the test classes), which come before any of the application's beans exists; but it postpones other failures (for example a refused export or entry setting) from the start to the first request or event that needs them, and it is not a supported way to run the application.

## What the log holds

The application writes its log to the console. What reaches the log is fixed in the code, and it holds from the moment the application's logging starts: a normal start (its `main`, as the container image and the start scripts use) starts it as its second step, right after setting the language and before any configuration file is read, with the protections below; Spring Boot's logging configuration (`logback-spring.xml`, the same protections and the logger-level pins) takes over once the configuration has been read. Records of the Java runtime's own logging (`java.util.logging`, which Tomcat and the database driver use) are routed into the same log from that moment on. In the application as built and deployed, no setting, profile or environment variable turns any of the following off, except the three ways of replacing the logging configuration itself, each of which can leave all of it out (see "A switched-off or replaced logging system"): the setting `logging.config` (environment variable `LOGGING_CONFIG`), which names another logging configuration file; the system property `org.springframework.boot.logging.LoggingSystem` set to another logging system; and a `logback.xml` (or another file Spring Boot looks for before `logback-spring.xml`) on the class path. Only a developer's start from the source tree, with the test classes, can let library DEBUG lines through: see "Library DEBUG lines for a developer" below.

- **No message of an exception attached to a line.** A failure is logged with the exception's class name and its stack frames, and for a database error its SQLSTATE code. The message is replaced by `[message withheld]`. This holds for every logger, the application's own and every library's. A library that writes an exception's message into the text of its line is another matter: only the lines listed below are covered.
- **No patient code and no accession number.** Anything shaped like one is replaced by `[patient code]` or `[accession number]`, wherever it stands in the line. The shapes are a little wider than the real formats, so a mistyped value is replaced too. A value that is split across lines, encoded or changed is not found.
- **No library line below INFO.** Lines at DEBUG or TRACE from Spring, Hibernate, the connection pool, the database driver, Tomcat or any other library do not exist in this log. Raising a library's level, for example `logging.level.org.hibernate=DEBUG`, has no effect. The application's own loggers (`gy.gov.moh.nphrl.labplatform`) can still be raised.
- **The console line's format is fixed in the code.** The settings `logging.pattern.console`, `logging.pattern.dateformat`, `logging.pattern.level`, `logging.pattern.correlation` and `logging.exception-conversion-word` have no effect on it. A logging configuration that gives the console's encoder a pattern stops the start.
- **The console writes UTF-8, always.** Every line is written in UTF-8, whatever the console's or the system's character set; the setting `logging.charset.console` has no effect, like the pattern settings above, and neither have the Java runtime's `file.encoding` and `stdout.encoding`. A logging configuration that gives the console's encoder another character set stops the start. UTF-8 holds every character, so the replacement above sees every character as it is (see "Look-alike characters" below). What a console set to another character set shows is the console's own matter: the bytes are right and the masking is complete, but a letter outside plain ASCII (an accented letter, a dash other than the hyphen) shows there as two or three wrong characters. The container's `docker logs`, the demo's log file and Git Bash show UTF-8 as it is. In a Command Prompt or PowerShell window on Windows, switch the window to UTF-8 before starting (`chcp 65001`); this is needed in Windows Terminal as well, which does not by itself put those shells on UTF-8.

Some library lines are known to quote an exception's text inside the line itself. On these the quoted text is withheld or cut off, and the rest of the line stays:

- Hibernate's database error and warning lines (loggers `org.hibernate.orm.jdbc.error` and `org.hibernate.orm.jdbc.warn`): only the code line, `HHH000247: ErrorCode: …, SQLState: …`, is kept. The database's message after it becomes `[database message withheld]`.
- Hibernate's `HHH100045` (logger `org.hibernate.orm.jdbc`): cut after `Could not obtain connection metadata`.
- Tomcat's line for a request that failed with an unhandled exception, `Servlet.service() for servlet [...] in context with path [...] threw exception [...]`: cut after `threw exception`, then `[message withheld]`. In another language Tomcat words this line differently, but the part Spring adds, `[Request processing failed: …]`, is always in English, and the line is cut there. The translations are in Tomcat's sources; the Tomcat packaged with the application holds its English texts only.
- Spring's line when the start stops, `Exception encountered during context initialization - cancelling refresh attempt: …`: the exception's class name is kept, then `[message withheld]`.
- Spring's `Failed to initialize JPA EntityManagerFactory: …`: the words are kept, then `[message withheld]`.
- Spring MVC's `Resolved [...]` lines, written only when `spring.mvc.log-resolved-exception` is on (the development tools switch it on): the exception's class name is kept, then `[message withheld]`.
- Spring Modulith's line for an event listener that failed, `Invocation of listener … failed with message …`: the listener's class and method are kept, then `[message withheld]`.
- Spring's `Response already committed. Ignoring: …` and `Ignoring exception, response committed already: …`, on any logger: the exception's class name is kept, then `[message withheld]`.
- Flyway's `DB: …` lines, a notice the database raised while a migration ran: the text becomes `DB: [database message withheld]`, with the SQL state and error code kept.
- Spring Boot's `Error starting Tomcat context. Exception: …`: the exception's class name is kept, then `[message withheld]`.
- Tomcat's line about a cookie header it could not read: the whole text becomes `[invalid cookie header: content withheld]`. No part of a cookie is ever written.

This list was read from the libraries' sources and can miss a line. The protection for patient codes and accession numbers does not depend on it. Whenever a packaged library changes, a test fails until the reviewed list of libraries is updated, which the procedure ties to a review of the changed library.

The list covers the libraries in `BOOT-INF/lib/` of the packaged jar. The Spring Boot loader classes at the jar's root do not use logback. What they write goes straight to standard error: start-up diagnostics (an error or a stack trace from the jar-mode runner; a failed property resolution) and, when the system property `loader.debug` is set, a trace.

Migrations print no rows. Flyway would print the rows a migration's statements return; the application always switches that off in code. The setting `spring.flyway.output-query-results` has no effect: set to `true`, it is still off.

Some lines are known and left as they are:

- The connection pool's (HikariCP) lines about a connection it could not check or set up. They include the driver's reason. No statement with a record's data runs on those paths.
- Hibernate's lines that name a record's id (a random identifier, not a patient identifier), a collection, or an internal assertion failure.
- Flyway's line that names a failed migration by its version and description.
- Spring Boot's report when the start fails (`APPLICATION FAILED TO START`), which prints the message of a configuration error. For a setting that could not be converted to its type, the application's own report names it without its value (plan step M2.6w); for one that failed a validation constraint in a validated settings class of the application's own, Spring Boot's report could print the rejected value itself (`Value: "…"`); no such class exists (`SecretSettingsShapeTest` refuses any configuration class of the application that is `@Validated` or a `Validator`, and the global validator bean). So a secret setting is always plain text (`String`) with no validation constraint, and its checks give fixed messages: then no such report can print it. Today the three secret settings of the "Secrets" table are plain text without a constraint: `labplatform.security.jwt-secret` (`JwtProperties`) and `labplatform.seed.user-password` (`SeedProperties`), checked in code with fixed messages, and `spring.datasource.password` (Spring Boot's `DataSourceProperties`). No configuration class is validated or validates itself; a test keeps it so, and takes the secret settings from that table.

The full list, with the reason for each line, is in the Javadoc of `LogTextRules`.

Where to look when something fails:

- The start-up report, for the application's own configuration checks and for a failed Flyway validation (a migration file that no longer matches the database's migration history).
- The lines under `Application run failed`: the class name of each exception in the chain, its stack frames, and for a database error its SQLSTATE. A failed migration has no report of its own; read these lines.
- The database server's own log, for the text of a database error.
- A failed close or reset of a connection, a statement or a result set leaves no line in this log. The database's log and the pool's figures (connections in use, waiting, timed out) may give indirect evidence.

What this does not cover:

- **A switched-off or replaced logging system.** A start with `logging.config` pointing at another file, or with a `logback.xml` or `logback-test.xml` on the class path, replaces the application's logging configuration with that file once the configuration has been read; whatever that file says then applies, messages included. A start with the system property `org.springframework.boot.logging.LoggingSystem=none` never loads Spring Boot's logging configuration: the application's own first configuration stays for the whole run, so lines and `java.util.logging` records keep the protections above, but the logger-level pins are absent, no `logging.*` setting has any effect (levels, threshold, character set), `java.util.logging` levels no longer follow the log's, Spring Boot's status messages are not printed, and a developer's lift cannot be used. Never start the application in any of these ways.
- **Library code under the application's name.** Some classes of the application extend a library class and log under the application's name. Raising the application's own loggers to DEBUG also lets that library code's DEBUG lines through.
- **Text the logging bridges build.** Spring, Hibernate, Tomcat and the database driver turn their messages into text before the application sees them. Only the list above withholds an exception's text inside such a line.
- **English only.** The Tomcat lines above are recognised in English. A start of the application in the usual way (its `main`, as the container image and the start scripts do) switches the Java runtime's language to English when it is not English already; an English language stays as it is, whatever its country. A Java runtime that hosts the application another way (a test, an embedding) keeps its own language, and there, in another language and with a translated Tomcat bundle on its class path (the Tomcat packaged with the application holds English texts only), the lines that match Tomcat's wording keep their text; patient codes and accession numbers in them are still replaced.
- **`java.util.logging` CONFIG counts as INFO.** Neither the database driver nor Tomcat logs at that level today.
- **Look-alike characters.**
  - **Recognised:**
    - in a hyphen's place, any character that Unicode classes as a dash (for example the non-breaking hyphen, the en dash, the em dash, the full-width hyphen) or the minus sign, and the common ones percent-encoded as a web address writes them (`%2D`, and the en dash, em dash, minus sign and full-width hyphen among others);
    - in a hyphen's place, a soft hyphen (an invisible hyphen used for line breaking), raw or percent-encoded (`%C2%AD`);
    - inside a code, any invisible formatting character (for example the zero-width space or the byte-order mark), and the common ones percent-encoded.
  - **Not recognised:**
    - characters that look like a dash but that Unicode does not class as one: for example the superscript or subscript minus, the modifier-letter minus, the hyphen bullet, the heavy minus sign;
    - the less common dashes when percent-encoded (for example the two-em dash);
    - two dashes in one hyphen's place; only invisible characters there, with no dash; a space or an underscore in place of the hyphen;
    - invisible characters that are not formatting characters: combining marks (for example the combining grapheme joiner) and the variation selectors used with emoji;
    - full-width letters and digits; look-alike letters from other alphabets (a Cyrillic `Р` for `P`);
    - a hyphen percent-encoded twice (`%252D`); an invisible character inside a percent-encoded form.
  - **The console's charset:** not a limit. The console writes UTF-8, which holds every character, so every look-alike character above reaches the masking as it is (plan step M2.6v).
- **Before the application's logging starts.** The protections start when the application's logging starts (above). What comes earlier, or never passes through the log at all, is not covered:
  - what the Java runtime, its own platform loggers or a Java agent print before the application starts;
  - a `java.util.logging` record written before that moment: the runtime's own console handler prints it as it is, message included;
  - every `java.util.logging` record of the run if `java.util.logging` was given a handler of its own (see "Never set in a deployment");
  - the notices of the logging libraries themselves (for example when a line was written while logging was being set up), and Spring Boot's own report when its logging configuration fails, `Logging system failed to initialize using configuration from …` with the failure's stack trace, which holds the logging configuration's own error texts, the start-up diagnostics of the Spring Boot loader, the runtime's warnings, its crash file and core dump (below), and Spring Boot's banner.
- **A start that fails while its configuration loads.** Reading `application.yaml` and the other configuration files, the secrets directory and its check, and the `spring.config.*` settings happen before Spring Boot's logging configuration takes over, under the application's first one. A failure there is reported in one of two ways. A failure that no failure analyzer handles is reported as `Application run failed`, with each exception's class name and stack frames and `[message withheld]` in place of each message. A failure that one handles is reported as Spring Boot's start-up report (`APPLICATION FAILED TO START`), whose description is printed as written: setting names, where a setting came from (file, line, environment variable), configuration locations. Only patient codes and accession numbers are replaced in it. **A setting whose value is refused while the settings are bound** (it cannot be converted to its type, or the binding refuses it) is reported by the application's own report, which names the setting, where it was set (a file and its line, or the source, such as the command line or an environment variable) and the type it could not be bound to, and says that the value is not shown (plan step M2.6w); a setting refused as invalid elsewhere is reported by its name alone. The application's own settings that refuse a value in their own checks report a fixed text that never holds the value. **Not covered:** the values that other reports print, such as a web path pattern that cannot be parsed, a database migration's message, and configuration locations; the report of a validation constraint or of a setting left unbound (the application's settings use neither today); and an origin of a kind the application does not use, whose text could hold a value. The application adds such reports of its own for three failures of that moment: a secrets directory that holds a file it may not hold (the report names the files found, never their contents); a configuration file that cannot be read as YAML (the report gives the kind of error and its line and column, never the text of the line, and cannot name the file, so check every configuration file the application reads); and a configuration file that holds a setting Spring Boot refuses there, the old `spring.profiles` or a profile included by a document for a profile that is not active (the report names the setting, the file and the line and column in it, never the setting's value). No database is open at that point, so no record can be in it. Never type a secret into a configuration file all the same: secrets come from the secrets directory or the environment (see "Where secrets are read from"), and never put one where it can be rejected (see "Never set in a deployment").
- **When the application's logging cannot be set up at all, the start stops** (except under `LoggingSystem=none`, which is forbidden: there nothing stops the start, and every line of the run is lost). If the first configuration cannot be built (which would mean the application's own logging classes are broken), it prints nothing; lines written until Spring Boot's configuration are lost, not printed raw. Standard output shows logback's status report with one error, `The first logging configuration could not be built (…)`, naming the step that failed and the class of the failure. Standard error then shows `Logging system failed to initialize using configuration from …` and `Logback configuration error detected` with the same text, and the start stops. If Spring Boot reaches its own logging configuration within 300 milliseconds of that error, it prints the error once more. This means the application's own logging classes are broken: report it with the error's text, and do not work around it with `logging.config` or `org.springframework.boot.logging.LoggingSystem`, which would start the application without its protections.
- **Where the application's first configuration is found.** It is found when logback can see the application's classes: in the packaged jar started with `java -jar` (and so in the container image), in a start from the source tree, and in a development-tools restart. It is not found when logback is loaded by a parent class loader and the application's classes by a child loader of their own, as in an application server or an embedding; until Spring Boot takes over, logback's basic configuration then prints every message of a chain, nothing withheld or replaced. That arrangement is not supported.
- **Writes that do not pass through logback.** Text that a library or the Java runtime writes straight to standard output or standard error is not touched by anything above: the runtime's own warnings, a library's direct print of an exception, a thread with an uncaught-exception handler of its own. Nor is the Java runtime's crash file, `hs_err_pid<pid>.log`, which it writes if the runtime itself crashes and which holds part of the process's state and memory. It goes to the working directory; in the container image, the process runs as user 10001 and cannot write to its working directory `/application` (the files there belong to root), so the runtime writes it to `/tmp` instead.
- **A core file written by the operating system.** `-XX:-CreateCoredumpOnCrash` stops the Java runtime's own core dump on its own crash-handling path; it does not set the operating system's core size limit, and a signal that ends the process outside that path is the operating system's business. So whoever runs the container also sets the core size limit to 0: `--ulimit core=0` with `docker run`, or the orchestrator's equivalent.

## Library DEBUG lines for a developer

Some problems cannot be diagnosed without a library's own DEBUG lines; a failing sign-in is the main one, because only Spring Security's lines show what its filter chain decided. For a developer, and only from the source tree, the log can let library lines at DEBUG through. This is called the lift.

What it is:

- It is not a setting of the application. It is a second logging configuration, `logback-dev-debug.xml`, which exists only among the test resources, together with a marker class in the test sources. The jar that is built and deployed holds neither.
- It works only where the test classes are on the class path. Started any other way with that configuration, the application refuses to start.
- It lets library lines at DEBUG through, with two exceptions. A library event at TRACE never passes. Under a lift, a library event at DEBUG passes only if its logger is not on the deny-list and it did not come through the `java.util.logging` bridge. A `java.util.logging` record at FINER reaches logback as DEBUG, so a library that logs that way could otherwise send what it calls a trace line as DEBUG; no line below INFO passes from that route.
- So a lift never shows: anything a library writes below INFO through `java.util.logging` (Tomcat, among them the raw bytes of each request as received, with its `Authorization` header, cookies and a small body such as a sign-in's password; the PostgreSQL driver; the JDK; JAXB, Activation, AspectJ's trace, and Hibernate too if JBoss Logging is told to use `java.util.logging`); and the deny-list, the categories known to print a record's fields, a request's body, a token, a cookie, a session id or a request parameter: `org.hibernate.orm.core`, `org.hibernate.orm.resource.registry`, everything under `org.postgresql`, Spring MVC's `RequestResponseBodyMethodProcessor`, `HttpEntityMethodProcessor` and `RequestPartMethodArgumentResolver`, and all of Tomcat (everything under `org.apache.catalina`, `org.apache.coyote` and `org.apache.tomcat`), by name as well as by route; Hibernate's `org.hibernate.orm.factory`, whose start-up line prints every system property and the whole command line; Spring Boot's `org.springframework.boot.env`, whose YAML loader prints whole configuration files when a second application starts in the same JVM; Apache HttpComponents (`org.apache.hc`) and the Docker client's shaded copy of it (`com.github.dockerjava.zerodep.shaded.org.apache.hc`), whose wire and header logs print every header and body they send, registry credentials included; and devtools' LiveReload (`org.springframework.boot.devtools.livereload`), whose connection line prints a browser's request header, cookies included. Each name covers the loggers under it as well. A developer loses every DEBUG line that a library writes through `java.util.logging`; lines at INFO and above stay, as everywhere.
- The route is recognised by the call stack: the application's logging configuration sees the event on the thread that logs it, inside the bridge's own call (`SLF4JBridgeHandler.publish`). That rests on three things this application's configuration holds, and a change to any of them must be read again first: the one bridge Spring Boot installs (`SLF4JBridgeHandler`, or a subclass whose `publish` calls it); no other bridge from `java.util.logging` to the log; and no hand-over of events to another thread before the redacting appender (an asynchronous appender after it changes nothing). If the check itself fails, the line is refused.
- Lines a lift does let through and that can hold more than a developer may expect, accepted because the lift is used on made-up data only (each is read again when it comes into use; all four are written through SLF4J, so the route rule does not touch them): Spring's `Failed to complete request: …` (`DispatcherServlet` and `FrameworkServlet`, pinned at INFO, so only when a developer names them), with the exception's text; Spring's web clients' `Writing [<the outbound body>]` (the application makes no outbound call today); Spring Security's session classes printing session ids (every chain is stateless today); and `StatementCreatorUtils` printing a driver's message when a parameter's type cannot be found.
- Also accepted under a lift (Amendment 14, correction 2):
  - HikariCP's configuration dump (`com.zaxxer.hikari.HikariConfig` at DEBUG) shows the pool's user name and its URL with Hikari's own mask applied. The mask covers a `…password=` parameter only: not credentials written as `user:secret@host`, not `PASSWORD=`, not other credential parameters. The data-source properties are printed only as an opaque object, because of how this application's log renders arguments. Do not put a credential into the URL. A change to that rendering reopens this point.
  - Spring MVC's DEBUG line `Resume with async result [...]` (`RequestMappingHandlerAdapter` and `HandlerFunctionAdapter`) prints a request's asynchronous result through Spring's `LogFormatUtils.formatValue`, which cuts it at 100 characters before the application's logging sees the text. A patient code or an accession number cut there can lose its shape and pass the scrubber. The packaged application refuses these DEBUG lines; under a lift they pass if raised, so made-up data only.
  - Do not pass a secret on the command line. No known line of a lifted start prints system properties or program arguments. But a secret passed as `-D…` or `--…` is still visible in the process list, in shell history and in any line this project has not read. Secrets come from `.env`, as the rest of this file says.
- Not reached today, and read again if that changes (Amendment 14, correction 2):
  - Flyway prints an environment variable's value when it expands one in a configuration file. Spring Boot configures Flyway without such files; a migration's script configuration file (`.sql.conf`) that uses `${…}` must not be added without reading this again.
  - LiveReload is off (devtools' default); it is denied anyway.
  - Spring JDBC's translation of a database error logs nothing that holds the database's message today (the reasoning is in Amendment 13, correction 6, case 8). The translator chosen by default does not log. The translator that can is chosen only when a root `sql-error-codes.xml` is present or a translator is set explicitly, and even then it writes the message only for an error code that one of its mappings handles; Spring's bundled PostgreSQL mappings do not handle an invalid-input error. Under a lift that line would pass (it is not denied). So none of these may be added without reading this again: a `sql-error-codes.xml`; an explicit translator; a custom mapping.
- Every lifted line still passes the same protections as every other line: no message of an attached exception, and patient codes and accession numbers replaced. A library that writes an exception's message into the text of its own DEBUG line keeps that text; Spring's `SQLWarning ignored: …` is the known one.
- At each start it says so on standard error: `Library debug logging is ON (development build only).`

The lift only lets the lines pass. It sets no level: raise the loggers you need as well.

How to start it, from `backend/`. This command was run on 15 December 2026, with a smaller heap besides (`.reviews/evidence/m2-u2a/first-task-run.md`); Docker must be running. It starts `TestLabPlatformApplication`, which brings its own throwaway PostgreSQL container, so it never touches the development or the demonstration database:

```
./mvnw spring-boot:test-run "-Dspring-boot.run.main-class=gy.gov.moh.nphrl.labplatform.TestLabPlatformApplication" "-Dspring-boot.run.jvmArguments=-Dlogging.config=classpath:logback-dev-debug.xml" "-Dspring-boot.run.arguments=--logging.level.org.springframework.security=DEBUG --logging.level.org.springframework.security.web.FilterChainProxy=DEBUG --logging.level.org.springframework.security.web.access.intercept=DEBUG --logging.level.org.hibernate.SQL=DEBUG"
```

The container is empty apart from the role logins and the department configuration: no samples, results or control lots. `JWT_SECRET` and `SEED_USER_PASSWORD` are needed as for any start of the `dev` profile.

For a sign-in problem, raise `org.springframework.security`, and by name `org.springframework.security.web.FilterChainProxy` and `org.springframework.security.web.access.intercept`, which the logging configuration otherwise keeps at INFO. The lines for this are in `application-dev.yaml`, commented out. To see the database statements, raise `org.hibernate.SQL`; their values are never printed.

Use the lift only against made-up data. Never start it against a database that holds real data: a library's DEBUG text can hold a record's fields other than the two identifiers.

## Profiles

- No profile: what a deployment runs. It reads no `.env` and starts no Docker Compose. It needs `labplatform.identity.mode=oidc` and that mode's settings ("Identity mode").
- `dev` and `demo`: this laptop only. They read `.env`, start Docker Compose and listen on 127.0.0.1 only. A demo start (`demo/start.sh`) also points the secrets directory at an empty folder of its own run, so no other folder is read.
- `ci`: the CI pipeline's throwaway database, with made-up values from the pipeline.
- `test`: automated tests only. Its token signing key is a made-up test value.

## Running the container image

`backend/Dockerfile` builds the image from the packaged jar. The image sets no profile and no secret, runs as a user that is not root (user and group 10001), listens on port 8080 and has no health check of its own: the platform that runs it checks `/actuator/health/liveness` and `/actuator/health/readiness`.

Build it from the repository root:

```
(cd backend && ./mvnw -B -ntp -DskipTests package)
docker build -t labplatform-backend:local backend
```

Run it with the database and identity settings as variables and the secrets as files in a folder mounted read-only at `/run/secrets`. The folder holds a file `JWT_SECRET` and a file `spring.datasource.password`, each holding only its value:

```
docker run --rm -p 127.0.0.1:8080:8080 --ulimit core=0 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://<database host>:5432/<database> \
  -e SPRING_DATASOURCE_USERNAME=<database user> \
  -e LABPLATFORM_IDENTITY_MODE=oidc \
  -e LABPLATFORM_IDENTITY_OIDC_ISSUERURI=<issuer> \
  -e LABPLATFORM_IDENTITY_OIDC_CLIENTID=<client id> \
  -e LABPLATFORM_IDENTITY_OIDC_PUBLICORIGIN=<public origin> \
  -e LABPLATFORM_IDENTITY_OIDC_FRESHAUTHENTICATIONVERIFICATION=<checklist reference> \
  -e LABPLATFORM_IDENTITY_OIDC_LOGOUTSTYLE=<logout style> \
  -v <secrets folder>:/run/secrets:ro \
  labplatform-backend:local
```

The database must be PostgreSQL 17. At the first start Flyway creates the tables. The application is ready when `/actuator/health/readiness` answers `UP`.

The example sets the core size limit to 0 (see "What this does not cover"). It publishes the port on 127.0.0.1 only. Port 8080 is never exposed directly to a network: TLS ends at the load balancer or reverse proxy in front of it (stage 10).

## Settings of stage M2

Every setting of stage M2 is listed above: the job queue's (M2.5 to M2.7) and file storage's (M2.13). The email sender (M2.3) and the storage port (M2.12) have none. No setting for an AI service exists (decision D110), and the AI provider port (M2.14) adds none.
