package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Susceptibility results (main-application plan, stage 7, step M7.2), through the department filter. A result is
 * written once with its test and never changed or deleted, so this repository offers only the insert its one writer
 * uses ({@link CultureWriter}): no update, no delete (review of unit M7-U1, code 8 and privacy 2; the grants of step
 * M7.7a close the database side).
 */
public interface AstResultRepository extends Repository<AstResult, UUID> {

    /** Inserts the new results (their ids are the letters' ids, assigned, so each is new) and flushes. */
    <S extends AstResult> List<S> saveAllAndFlush(Iterable<S> results);
}
