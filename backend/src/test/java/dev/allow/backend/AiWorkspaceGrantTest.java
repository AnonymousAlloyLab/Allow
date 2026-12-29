package dev.allow.backend;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.allow.worker.Hashes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual marker consumption, route gates and independent ephemeral ownership. */
class AiWorkspaceGrantTest {
    @TempDir
    private Path temporary;

    /** Valid markers survive malformed attempts and are consumed only once.
     * @throws Exception fixture storage failure
     */
    @Test
    void oneUseAndExpiry() throws Exception {
        AiGrants grants = grants();
        String token = "allow_ai_" + "A".repeat(43);
        Path marker = marker(token, System.currentTimeMillis() / 1000 + 600);
        assertThrows(AiFailure.class, new Consume(grants, "bad"));
        assertTrue(Files.exists(marker));
        assertTrue(grants.consume(token) > System.currentTimeMillis() / 1000);
        assertFalse(Files.exists(marker));
        assertThrows(AiFailure.class, new Consume(grants, token));
        marker(token, 1);
        assertThrows(AiFailure.class, new Consume(grants, token));
        assertTrue(Files.exists(marker));
    }

    /** Linked and permissive markers never authorize or consume a valid pending grant.
     * @throws Exception fixture storage failure
     */
    @Test
    void unsafeMarkersAreRejected() throws Exception {
        AiGrants grants = grants();
        String token = "allow_ai_" + "D".repeat(43);
        Path marker = marker(token, System.currentTimeMillis() / 1000 + 600);
        Files.setPosixFilePermissions(marker, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(AiFailure.class, new Consume(grants, token));
        Files.delete(marker);
        Path target = temporary.resolve("target");
        Files.writeString(target, (System.currentTimeMillis() / 1000 + 600) + "\n");
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"));
        Files.createSymbolicLink(marker, target);
        assertThrows(AiFailure.class, new Consume(grants, token));
        assertTrue(Files.exists(target));
    }

    /** Ownership cannot transfer and an entitled owner cannot burn another marker.
     * @throws Exception fixture storage failure
     */
    @Test
    void scopeAndRetirement() throws Exception {
        AiGrants grants = grants();
        String first = "allow_ai_" + "B".repeat(43);
        String second = "allow_ai_" + "C".repeat(43);
        marker(first, System.currentTimeMillis() / 1000 + 600);
        Path unused = marker(second, System.currentTimeMillis() / 1000 + 600);
        PublicWorkspace owner = workspace();
        PublicWorkspace other = workspace();
        owner.grantAi(first, grants);
        owner.requireAi();
        assertThrows(AiFailure.class, other::requireAi);
        assertThrows(AiFailure.class, new Grant(owner, second, grants));
        assertTrue(Files.exists(unused));
        owner.retire();
        assertThrows(AiFailure.class, owner::requireAi);
    }

    /** Every route denies a bearer-only workspace before touching the private service.
     * @throws Exception fixture request failure
     */
    @Test
    void everyRouteRequiresEntitlement() throws Exception {
        AiService service = mock(AiService.class);
        AiController controller = new AiController(service, new AccessMode("ANONYMOUS"), grants());
        MockHttpServletRequest request = new MockHttpServletRequest();
        workspace().attach(request);
        String id = "00000000-0000-4000-8000-000000000001";
        assertThrows(AiFailure.class, new Route(controller, request, id, 0));
        assertThrows(AiFailure.class, new Route(controller, request, id, 1));
        assertThrows(AiFailure.class, new Route(controller, request, id, 2));
        assertThrows(AiFailure.class, new Route(controller, request, id, 3));
        assertThrows(AiFailure.class, new Route(controller, request, id, 4));
        assertThrows(AiFailure.class, new Route(controller, request, id, 5));
        verifyNoInteractions(service);
    }

    /** Creates private external storage beneath the POSIX test root.
     * @return configured registry
     * @throws Exception fixture failure
     */
    private AiGrants grants() throws Exception {
        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rwx------"));
        return new AiGrants(temporary.toString(), "/unrelated-installation");
    }

    /** Writes an authored private marker.
     * @param token authored token
     * @param expiry Unix seconds expiry
     * @return marker path
     * @throws Exception fixture failure
     */
    private Path marker(String token, long expiry) throws Exception {
        Path path = temporary.resolve(Hashes.text(token));
        Files.writeString(path, expiry + "\n");
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        return path;
    }

    /** Creates an independent live scoped owner without external operations.
     * @return live owner
     */
    private PublicWorkspace workspace() {
        var scope = JsonNodeFactory.instance.objectNode().put("principalId", java.util.UUID.randomUUID().toString())
                .put("workspaceId", java.util.UUID.randomUUID().toString());
        PublicWorkspace workspace = new PublicWorkspace(scope, java.util.UUID.randomUUID().toString(),
                System.currentTimeMillis() + 600000, System.nanoTime() + 600000000000L, System::nanoTime,
                mock(DocumentGateway.class), mock(DocumentMutations.class), mock(DocumentQueries.class));
        workspace.provisioned(true);
        return workspace;
    }

    /** Names a candidate redemption.
     * @param grants registry
     * @param token candidate
     */
    private record Consume(AiGrants grants, String token) implements org.junit.jupiter.api.function.Executable {
        /** Attempts marker consumption. */
        public void execute() { grants.consume(token); }
    }

    /** Names owner-bound activation.
     * @param owner workspace
     * @param token candidate
     * @param grants registry
     */
    private record Grant(PublicWorkspace owner, String token, AiGrants grants) implements org.junit.jupiter.api.function.Executable {
        /** Attempts owner activation. */
        public void execute() { owner.grantAi(token, grants); }
    }

    /** Names each installed AI operation.
     * @param controller actual boundary
     * @param request bearer-only workspace
     * @param id canonical job handle
     * @param operation route index
     */
    private record Route(AiController controller, MockHttpServletRequest request, String id, int operation)
            implements org.junit.jupiter.api.function.Executable {
        /** Invokes one operation.
         * @throws Exception request failure
         */
        public void execute() throws Exception {
            switch (operation) {
                case 0 -> controller.config(request);
                case 1 -> controller.create(request);
                case 2 -> controller.read(id, request);
                case 3 -> controller.consent(id, request);
                case 4 -> controller.cancel(id, request);
                default -> controller.approve(id, request);
            }
        }
    }
}
