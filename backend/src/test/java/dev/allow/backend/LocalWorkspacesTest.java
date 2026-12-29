package dev.allow.backend;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Direct workstation transport retains exact routing and isolated workspace authority. */
class LocalWorkspacesTest {
    /** Wildcard, alias, forwarded and deployment settings cannot enable local workspaces. */
    @Test
    void literalBindAndProxyConfiguration() {
        assertTrue(new AccessMode("LOCAL_WORKSPACES").anonymous());
        for (String bind : new String[]{"", "localhost", "0.0.0.0", "::1", "127.1"}) {
            assertThrows(IllegalArgumentException.class, new Configure(bind, "none", "", ""));
        }
        assertThrows(IllegalArgumentException.class, new Configure("127.0.0.1", "native", "", ""));
        assertThrows(IllegalArgumentException.class, new Configure("127.0.0.1", "framework", "", ""));
        assertThrows(IllegalArgumentException.class, new Configure("127.0.0.1", "none", "https://a.example", "127.0.0.1:18357"));
        MockEnvironment environment = new MockEnvironment().withProperty("server.tomcat.remoteip.remote-ip-header", "X-Forwarded-For");
        assertThrows(IllegalArgumentException.class, new NativeProxy(environment));
    }

    /** Real filter dispatch requires direct local endpoints and exact Host and Origin.
     * @throws Exception filter fixture failure
     */
    @Test
    void filterFencesTransportBeforeDispatch() throws Exception {
        assertTrue(dispatch("127.0.0.1", "127.0.0.1", "127.0.0.1:18357", "http://127.0.0.1:18357", null));
        assertFalse(dispatch("192.0.2.1", "127.0.0.1", "127.0.0.1:18357", null, null));
        assertFalse(dispatch("127.0.0.1", "192.0.2.1", "127.0.0.1:18357", null, null));
        assertFalse(dispatch("127.0.0.1", "127.0.0.1", "localhost:18357", null, null));
        assertFalse(dispatch("127.0.0.1", "127.0.0.1", "127.0.0.1:18357", "http://localhost:18357", null));
        for (String header : new String[]{"Forwarded", "X-Forwarded-For", "X-Forwarded-Host", "X-Real-IP"}) {
            assertFalse(dispatch("127.0.0.1", "127.0.0.1", "127.0.0.1:18357", null, header));
        }
    }

    /** Executes the actual authority filter over a public application route.
     * @param local container local address
     * @param remote container peer
     * @param host host authority
     * @param origin browser origin
     * @param proxy optional forbidden proxy header
     * @return whether the filter dispatched
     * @throws Exception filter failure
     */
    private boolean dispatch(String local, String remote, String host, String origin, String proxy) throws Exception {
        var filter = new AuthorityFilter(mock(LaunchAuthority.class), new DeploymentPolicy("", "", "DEFAULT"),
                null, null, new AccessMode("LOCAL_WORKSPACES"));
        var request = new MockHttpServletRequest("GET", "/activate-ai");
        request.setLocalPort(18357);
        request.setLocalAddr(local);
        request.setRemoteAddr(remote);
        request.addHeader("Host", host);
        if (origin != null) request.addHeader("Origin", origin);
        if (proxy != null) request.addHeader(proxy, "127.0.0.1");
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return chain.getRequest() != null;
    }

    /** Names an invalid operator configuration.
     * @param bind configured address
     * @param forward forwarding strategy
     * @param origin external origin
     * @param tunnel tunnel authority
     */
    private record Configure(String bind, String forward, String origin, String tunnel) implements org.junit.jupiter.api.function.Executable {
        /** Constructs a guarded profile. */
        public void execute() { new AccessMode("LOCAL_WORKSPACES", bind, forward, origin, tunnel); }
    }

    /** Names a forbidden native proxy valve configuration.
     * @param environment configured properties
     */
    private record NativeProxy(MockEnvironment environment) implements org.junit.jupiter.api.function.Executable {
        /** Constructs a profile with explicit proxy properties. */
        public void execute() { new AccessMode("LOCAL_WORKSPACES", "127.0.0.1", "none", "", "", environment); }
    }
}
