package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalogCache;
import org.springframework.stereotype.Component;

/**
 * {@link DepartmentCatalogCache} over {@link AccessContextBuilder}'s catalog cache (unit M3-U3, review 1, finding 9).
 * A class of its own because the builder is final and implements no interface (its class Javadoc says why).
 */
@Component
class DepartmentCatalogCacheAdapter implements DepartmentCatalogCache {

    private final AccessContextBuilder accessContexts;

    DepartmentCatalogCacheAdapter(AccessContextBuilder accessContexts) {
        this.accessContexts = accessContexts;
    }

    @Override
    public void forget() {
        accessContexts.evictDepartments();
    }
}
