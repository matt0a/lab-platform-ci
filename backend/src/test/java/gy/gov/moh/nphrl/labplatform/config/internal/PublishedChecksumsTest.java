package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The checksums of the published form versions never change (D31: they are stored in existing databases, and a
 * different checksum fails startup). The seven v1 values were computed with the S1.7 canonicaliser; this test proves
 * that moving config onto the shared, bounded canonicaliser kept them byte-identical, and that adding Dengue NS1 v2
 * (S1.13b) left v1 exactly as published. A new version's checksum is added here when it is published (the
 * Microbiology culture v1 with S3b.4; dengue IgM and HIV rapid v1 with S2.15, which retired Dengue NS1 and HIV screen
 * without touching their published versions; creatinine v2 in mg/dL with S3.13 U1, which left v1 as published; culture
 * v2 with the bench worksheets' wording with S3.13 U2, which left v1 as published; the HIV Ag/Ab ELISA v1 with
 * S3.13 U4a3; culture v3 with the susceptibility results with S3b.13 U1c, which left v1 and v2 as published).
 */
class PublishedChecksumsTest {

    private static final Map<String, String> PUBLISHED = Map.ofEntries(
            Map.entry("haem-chem/creatinine/v1", "b5fc543c17cb957fce150b19a67623bb951e1231d4b98a4109efac1f4d5b63c6"),
            Map.entry("haem-chem/creatinine/v2", "ce9674e04f9de0e4a48ebd8754ee3b479083a3570467d09c548456441e00c2a4"),
            Map.entry("haem-chem/glucose/v1", "45855fe7a02937326e93ae321bdad09d3220472f1fb9a13bc492cc43c8dbbeb2"),
            Map.entry("haem-chem/haemoglobin/v1", "ca57df288a8781ae3a87a2bf72c4df71a59f90d98d9671d8f269f2d231ea6b00"),
            Map.entry("haem-chem/wbc/v1", "ea9f6f23d9b95ef8f8d0f7622a540cd884029886594a2fdedfccc5619960a4a6"),
            Map.entry("micro/culture/v1", "f720f81466cddb9a03c684ea7652ea3c56b9c642a9853bf3e72a4e89091ddafa"),
            Map.entry("micro/culture/v2", "f309517aeed998893584211bed5311641f4d35d1fc9b9cd84ec2620dfe59d9ba"),
            Map.entry("micro/culture/v3", "41e7a22d19e7734124e75a477b99bc5e907c4eca20b305a470d05045a400e0e7"),
            Map.entry("serology/dengue_ns1/v1", "e26ea97e37bfff7b8d3306bb6d47d98cb431ca7bd698ac4f56b3f5b53244da47"),
            Map.entry("serology/dengue_ns1/v2", "4810a5c5812d8d94843227a2a15000fb0e7cdb6f6e18881dcd99cb2e28f6700f"),
            Map.entry("serology/hiv_screen/v1", "bb449495bab324a239810851270a537b6d7c050cb4399452e7827346df3c4e07"),
            Map.entry("serology/syphilis_rpr/v1", "852b020bb982876a92854a1d3403294b312a2d5f21c633d5bba77061684a338e"),
            Map.entry("serology/dengue_igm/v1", "155bcea7149b2252b049e232178f891311b5fde484dc0b4888b310e8e83cb761"),
            Map.entry("serology/hiv_rapid/v1", "09e14446c063dfff519b2a7a844c0dddc081dea7764dff97e1beceee9ac0baca"),
            Map.entry("serology/hiv_elisa/v1", "ea390b86ca14d9f5bd86939b01e48f25a65eacf9121abc15858bbfccacc14320"));

    @Test
    void thePublishedFormVersionsKeepTheirChecksums() {
        ConfigFiles files = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        Map<String, String> actual = new TreeMap<>();
        files.departments()
                .forEach(department -> department
                        .tests()
                        .forEach(test -> test.versions()
                                .forEach((version, form) -> actual.put(
                                        department.code() + "/" + test.code() + "/v" + version, form.checksum()))));

        assertThat(actual).isEqualTo(new TreeMap<>(PUBLISHED));
    }
}
