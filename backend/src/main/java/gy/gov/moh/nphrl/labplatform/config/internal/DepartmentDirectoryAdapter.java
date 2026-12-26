package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Provides the identity module's {@link DepartmentDirectory} from the {@code department} table. */
@Service
class DepartmentDirectoryAdapter implements DepartmentDirectory {

    private final DepartmentRepository departments;

    DepartmentDirectoryAdapter(DepartmentRepository departments) {
        this.departments = departments;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Department> findAll() {
        return departments.findAll(Sort.by("code")).stream()
                .map(department -> new Department(
                        department.getId(),
                        department.getCode(),
                        department.getName(),
                        department.isRestricted(),
                        department.isSealed(),
                        department.isIdentifiedView()))
                .toList();
    }
}
