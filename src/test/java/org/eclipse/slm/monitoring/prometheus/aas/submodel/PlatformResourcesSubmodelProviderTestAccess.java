package org.eclipse.slm.monitoring.prometheus.aas.submodel;

import org.eclipse.slm.common.accesscheck.ResourceAccessClient;

import java.util.UUID;

/** Access checks for tests of other packages. */
public final class PlatformResourcesSubmodelProviderTestAccess {

    private PlatformResourcesSubmodelProviderTestAccess() {
    }

    /** An access check that lets the caller with this token read only the given resources (all if none). */
    public static ResourceAccessClient allowOnly(String token, UUID... readable) {
        return PlatformResourcesSubmodelProviderTest.allowOnly(token, readable);
    }
}
