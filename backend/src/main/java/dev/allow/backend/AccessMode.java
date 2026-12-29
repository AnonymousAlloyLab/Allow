package dev.allow.backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Closed installation profile; public enrollment never reuses private launch authority. */
@Component
final class AccessMode {
    private final boolean anonymous;
    private final boolean localWorkspaces;

    /** Validates the operator-selected profile before any public route is enabled.
     * @param value PRIVATE, ANONYMOUS, or LOCAL_WORKSPACES
     * @throws IllegalArgumentException unknown access profile
     */
    AccessMode(String value) { this(value, "127.0.0.1", "none", "", ""); }

    /** Validates the local workstation transport before enabling temporary authority.
     * @param value closed profile
     * @param bind literal configured bind
     * @param forwarding container proxy support selection
     * @param origin external deployment origin
     * @param tunnel external deployment authority
     * @throws IllegalArgumentException invalid workstation transport
     */
    AccessMode(String value, String bind, String forwarding, String origin, String tunnel) {
        this(value, bind, forwarding, origin, tunnel, new org.springframework.core.env.StandardEnvironment());
    }

    /** Resolves transport configuration and rejects native proxy valve properties.
     * @param value closed profile
     * @param bind literal bind address
     * @param forwarding forwarding strategy
     * @param origin external deployment origin
     * @param tunnel external deployment authority
     * @param environment explicit operator settings
     * @throws IllegalArgumentException unsafe local transport
     */
    @org.springframework.beans.factory.annotation.Autowired
    AccessMode(@Value("${allow.access-mode:PRIVATE}") String value,
               @Value("${server.address:}") String bind,
               @Value("${server.forward-headers-strategy:none}") String forwarding,
               @Value("${allow.deployment.origin:}") String origin,
               @Value("${allow.deployment.tunnel-host:}") String tunnel, org.springframework.core.env.ConfigurableEnvironment environment) {
        if (!java.util.Set.of("PRIVATE", "ANONYMOUS", "LOCAL_WORKSPACES").contains(value)) {
            throw new IllegalArgumentException("Unknown access mode");
        }
        localWorkspaces = value.equals("LOCAL_WORKSPACES");
        if (localWorkspaces && (!bind.equals("127.0.0.1") || !forwarding.equalsIgnoreCase("none")
                || !origin.isEmpty() || !tunnel.isEmpty())) throw new IllegalArgumentException("Invalid local workspace transport");
        if (localWorkspaces) rejectProxySettings(environment);
        anonymous = !value.equals("PRIVATE");
    }

    /** Rejects configured container proxy valves even when forwarding strategy is disabled.
     * @param environment explicit operator property sources
     * @throws IllegalArgumentException proxy settings were supplied
     */
    private void rejectProxySettings(org.springframework.core.env.ConfigurableEnvironment environment) {
        for (var source : environment.getPropertySources()) {
            if (!(source instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable)) continue;
            for (String name : enumerable.getPropertyNames()) {
                String normalized = name.toLowerCase(java.util.Locale.ROOT).replace('_', '.').replace('-', '.');
                if (normalized.startsWith("server.tomcat.remoteip.") || normalized.equals("server.use.forward.headers")) {
                    throw new IllegalArgumentException("Proxy settings forbidden in local workspaces");
                }
            }
        }
    }

    /** Identifies the direct IPv4 loopback workstation profile.
     * @return whether direct local transport is mandatory
     */
    boolean localWorkspaces() { return localWorkspaces; }

    /** Indicates whether capabilities must resolve to isolated temporary scopes.
     * @return public profile selection
     */
    boolean anonymous() { return anonymous; }
}
