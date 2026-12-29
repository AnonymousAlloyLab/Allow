package dev.allow.backend;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/** One server-issued login identity, shared across workspaces without granting access to them. */
final class AiLogin {
    private final String username;
    private final Clock clock;
    private final Instant expires;
    private final long deadline;
    private final AiAccounts accounts;
    private volatile boolean revoked;

    /** Binds one login to both wall time and a non-extendable monotonic deadline.
     * @param username canonical account name
     * @param clock trusted UTC clock
     * @param accounts account quota owner
     */
    AiLogin(String username, Clock clock, AiAccounts accounts) {
        this.username = username;
        this.clock = clock;
        this.accounts = accounts;
        this.expires = clock.instant().plusSeconds(lifetime());
        this.deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(lifetime());
    }

    /** Provides the shared server and cookie lifetime.
     * @return twelve hours in seconds
     */
    static int lifetime() { return 43200; }

    /** Returns the public display name.
     * @return canonical account name
     */
    String username() { return username; }

    /** Returns the absolute expiration label.
     * @return ISO instant
     */
    String expiresAt() { return expires.toString(); }

    /** Checks both deadlines and explicit logout.
     * @return whether this exact session may authorize work
     */
    boolean live() { return !revoked && clock.instant().isBefore(expires) && System.nanoTime() - deadline < 0; }

    /** Revokes the original object retained by any in-flight jobs. */
    void revoke() { revoked = true; }

    /** Rejects a retired session independently of workspace access.
     * @throws AiFailure missing current authority
     */
    void requireLive() { if (!live()) throw new AiFailure("FORBIDDEN"); }

    /** Reserves a send on the canonical account shared by all sessions. */
    void reserve() { accounts.reserve(this); }

    /** Resolves only a login installed after validation by the account service.
     * @param request current request
     * @return authenticated login or null for legacy authority
     */
    static AiLogin from(HttpServletRequest request) {
        Object value = request.getAttribute(AiLogin.class.getName());
        return value instanceof AiLogin login ? login : null;
    }
}
