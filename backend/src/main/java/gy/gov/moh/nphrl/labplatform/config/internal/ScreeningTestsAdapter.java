package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ScreeningTests;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link ScreeningTests}: the {@code screen_test} rows as the loader's ordered path left them, which
 * equal the current screening-tests release (5e (a)). Reads the database, never the in-memory catalog (5e (d)).
 */
@Service
class ScreeningTestsAdapter implements ScreeningTests {

    private final ScreenTestRepository tests;

    ScreeningTestsAdapter(ScreenTestRepository tests) {
        this.tests = tests;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ScreeningTest> list() {
        return tests.findAllByOrderByDisplayOrderAsc().stream()
                .map(ScreeningTestsAdapter::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ScreeningTest> find(String code) {
        if (code == null || !ReferenceReleaseReader.CODE.matcher(code).matches()) {
            return Optional.empty();
        }
        return tests.findById(code).map(ScreeningTestsAdapter::view);
    }

    private static ScreeningTest view(ScreenTest row) {
        return new ScreeningTest(
                row.getCode(), row.getName(), row.getResultKind(), row.getRelatesToMarker(), row.isActive());
    }
}
