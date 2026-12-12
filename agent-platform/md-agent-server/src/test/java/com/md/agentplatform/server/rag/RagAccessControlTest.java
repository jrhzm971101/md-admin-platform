package com.md.agentplatform.server.rag;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagAccessControlTest {

    private final RagAccessControl accessControl = new RagAccessControl();

    @Test
    void everyAuthenticatedUserUsesTheSameFullReadScope() {
        assertTrue(accessControl.readFilter().isMatchAll());
    }

    @Test
    void documentChangesRemainOwnerScopedUnlessCallerIsAdmin() {
        assertDoesNotThrow(() ->
                accessControl.assertCanModify("owner-1", "owner-1", false));
        assertDoesNotThrow(() ->
                accessControl.assertCanModify("owner-1", "admin-1", true));

        ResponseStatusException failure = assertThrows(
                ResponseStatusException.class,
                () -> accessControl.assertCanModify("owner-1", "viewer-2", false));
        assertEquals(HttpStatus.FORBIDDEN, failure.getStatusCode());
    }
}
