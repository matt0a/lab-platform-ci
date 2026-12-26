package gy.gov.moh.nphrl.labplatform.imports.internal;

/**
 * Points in one upload where a test may act (main-application plan 5c: S5.10i's "an exception in parsing", S5.10c's
 * "parsing held … by a test hook" and its staging lock held by another upload's write). The application defines no
 * implementation: {@link ImportService} receives the (empty) list of beans of this type and calls each in turn; a test
 * configuration in this package adds one. Every method does nothing by default, and none is given anything of the file.
 */
interface UploadHooks {

    /** After the whole body was received and before parsing starts (phase 2), outside any transaction. */
    default void beforeParse() {}

    /** Each time the reader asks its deadline (phase 2: before each data row, after every 1,000th record). */
    default void beforeDeadlineAsked() {}

    /** In phase 3's transaction, once the department's staging lock is held (S5.10c). */
    default void afterStagingLock() {}
}
