package gy.gov.moh.nphrl.labplatform.config;

/**
 * The role a reference release's header names: the closed list of {@code approvedByRole} (main-application plan,
 * stage 6, 5e (a) and (f); step M6.1). It is the list's approver only when the header says {@code confirmed: true};
 * with {@code confirmed: false} it names the list's source or compiler and records no approval, as the header's own
 * note says (decisions D320, D323; register item 146 keeps the question of a neutral name for the field). A role,
 * never a personal name.
 */
public enum ApprovingRole {
    HEAD_OF_MICROBIOLOGY,
    DIRECTOR,
    BIOINFORMATICS_OFFICER
}
