package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Facilities;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link Facilities}: the {@code facility} table (V27) as loaded from {@code facilities.json}, and
 * each department's {@code facilityRequired} flag from the department files installed by the last load.
 */
@Service
class FacilitiesAdapter implements Facilities {

    private final FacilityRepository facilities;
    private final ConfigCatalog catalog;

    FacilitiesAdapter(FacilityRepository facilities, ConfigCatalog catalog) {
        this.facilities = facilities;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Facility> list(boolean includeInactive) {
        return (includeInactive
                        ? facilities.findAllByOrderByNameAscCodeAsc()
                        : facilities.findByActiveTrueOrderByNameAscCodeAsc())
                .stream().map(FacilitiesAdapter::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Facility> findByCode(String code) {
        if (code == null || !ConfigFileReader.FACILITY_CODE.matcher(code).matches()) {
            return Optional.empty();
        }
        return facilities.findByCode(code).map(FacilitiesAdapter::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Facility> findById(UUID id) {
        return id == null ? Optional.empty() : facilities.findById(id).map(FacilitiesAdapter::view);
    }

    @Override
    public boolean requiredFor(String departmentCode) {
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        return files.department(departmentCode)
                .map(ConfigFiles.DepartmentFile::facilityRequired)
                .orElse(false);
    }

    private static Facility view(gy.gov.moh.nphrl.labplatform.config.internal.Facility facility) {
        return new Facility(
                facility.getId(), facility.getCode(), facility.getName(), facility.getRegion(), facility.isActive());
    }
}
