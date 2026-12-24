package gy.gov.moh.nphrl.labplatform.privacyplantedround5.routes;

import gy.gov.moh.nphrl.labplatform.privacyplantedround5.base.PlantedBases;

/**
 * Planted classes of a listed package for {@code PrivacyArchitectureTest}'s route rule (code review round 4 of unit
 * M4-C2, suggestion 3): a subclass of a health-contributor base outside the list, answering a raw count, whose only
 * dependency is the base; and the control, a subclass of a base that carries no route. No annotation makes either a
 * bean; never instantiated.
 */
public final class PlantedInheritedRoutes {

    private PlantedInheritedRoutes() {}

    /** Inherits the route from a base outside the list. */
    public static final class OpenAlerts extends PlantedBases.AbstractOpenHealth {

        @Override
        protected long open() {
            return 3;
        }
    }

    /** The control. */
    public static final class PlainSubclass extends PlantedBases.PlainBase {

        @Override
        protected String label() {
            return "alerts";
        }
    }
}
