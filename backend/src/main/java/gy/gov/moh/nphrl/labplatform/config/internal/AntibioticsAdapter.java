package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.AntibioticFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.AntibioticListFile;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The config module's {@link Antibiotics}: the antibiotic list installed by the last load. The startup
 * {@link ConfigLoader} writes it to the {@code antibiotic} table (V32) and then installs the same files in the
 * {@link ConfigCatalog}, so the two always agree; it is read from the catalog because only the file keeps the fixed
 * reference order.
 */
@Service
class AntibioticsAdapter implements Antibiotics {

    private final ConfigCatalog catalog;

    AntibioticsAdapter(ConfigCatalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public List<Antibiotic> list() {
        return loaded().antibiotics().stream().map(AntibioticsAdapter::view).toList();
    }

    @Override
    public Optional<Antibiotic> find(String code) {
        return code == null ? Optional.empty() : loaded().find(code).map(AntibioticsAdapter::view);
    }

    @Override
    public String awareEdition() {
        return loaded().awareEdition();
    }

    private AntibioticListFile loaded() {
        return catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."))
                .antibiotics();
    }

    private static Antibiotic view(AntibioticFile file) {
        return new Antibiotic(file.code(), file.name(), file.awareGroup(), file.active());
    }
}
