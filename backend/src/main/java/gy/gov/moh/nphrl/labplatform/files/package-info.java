/**
 * Files module (plan M2.12 and M2.13, stage M2 "portability seams"): the port through which the platform stores files
 * (object storage), so that the storage can change with the hosting target (a folder on the Ministry server, an object
 * store in the cloud) without any other module changing.
 *
 * <ul>
 *   <li><b>Public API.</b> {@link gy.gov.moh.nphrl.labplatform.files.ObjectStore} (the port: put, get, delete,
 *       exists), {@link gy.gov.moh.nphrl.labplatform.files.ObjectKey} (a validated key),
 *       {@link gy.gov.moh.nphrl.labplatform.files.StoredObject} (what a get returns) and
 *       {@link gy.gov.moh.nphrl.labplatform.files.CorruptObjectException} (a stored object that fails its checks).
 *       Nothing else in this module may be used from outside it ({@code PortabilityArchitectureTest}).
 *   <li><b>Default adapter.</b> {@code internal.FilesystemObjectStore} (M2.13), created only when
 *       {@code labplatform.files.root} is set. Without it there is no {@code ObjectStore} bean: nothing uses one yet.
 *   <li><b>Where department authorisation is enforced: not here.</b> The port stores and returns bytes by key and
 *       checks no permission. A consumer's service checks the caller's permission for the department (through
 *       {@code AccessContext}, as every service does) before it builds a key or calls the port. Keys begin with the
 *       department code ({@code <department code>/<module>/<UUIDv7>}) and are built only by the consumer. Only the
 *       consumer service classes named in {@code PortabilityArchitectureTest} may use {@code ObjectStore}; the list is
 *       empty in stage M2, and the first consumer (stage 5, file imports) adds itself to it with a
 *       {@code DepartmentIsolationIT} case before it ships.
 *   <li><b>Privacy.</b> A key never holds a patient identifier (patient code, accession number), a name or anything a
 *       user typed: it is built from a department code, a module name and a record id. The top-level message of every
 *       exception of this module is fixed text that repeats no key and no content. A storage failure keeps, as its
 *       cause, the file system's own exception, whose message names the path and therefore the key: a consumer
 *       translates these exceptions and never shows or logs the cause's message.
 * </ul>
 *
 * <p>The module depends on no other module.
 */
@ApplicationModule(
        displayName = "Files",
        allowedDependencies = {})
package gy.gov.moh.nphrl.labplatform.files;

import org.springframework.modulith.ApplicationModule;
