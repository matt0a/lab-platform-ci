package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Reads of the interpretation settings (main-application plan, stage 7, step M7.1), through the department filter.
 * Read-only on purpose: a setting is written only by {@link InterpretationSettingsJdbc} and never changed or deleted,
 * so this repository offers no save or delete.
 */
public interface InterpretationSettingRepository extends Repository<InterpretationSetting, UUID> {

    Optional<InterpretationSetting> findById(UUID id);

    /** Every setting the scope may see, oldest first. */
    List<InterpretationSetting> findAllByOrderByCreatedAtAscIdAsc();
}
