package dev.allow.backend;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Account status and explicit authentication actions for already isolated workspaces. */
@RestController
@RequestMapping(value = "/api/ai/v1/account", produces = "application/json")
final class AiAccountController {
    private final AiAccounts accounts;
    private final AnonymousSessions workspaces;

    /** Binds the login store and bounded workspace registry.
     * @param accounts installation account service
     * @param workspaces live workspaces holding revocable jobs
     */
    AiAccountController(AiAccounts accounts, AnonymousSessions workspaces) {
        this.accounts = accounts;
        this.workspaces = workspaces;
    }

    /** Returns the sign-in surface only to a temporary workspace holder.
     * @param request validated workspace request
     * @return availability and public login state
     * @throws IOException unavailable store
     */
    @GetMapping
    byte[] status(HttpServletRequest request) throws IOException {
        workspace(request);
        return reply(accounts.lookup(request));
    }

    /** Returns only whether this browser can sign out without starting another workspace.
     * @param request validated cookie-only route
     * @return a single boolean in the ordinary response envelope
     * @throws IOException unavailable encoding
     * @throws AiFailure noncanonical request
     */
    @GetMapping("/session")
    byte[] session(HttpServletRequest request) throws IOException {
        if (request.getQueryString() != null || request.getHeader("Authorization") != null) throw new AiFailure("FORBIDDEN");
        return signInState(accounts.lookup(request) != null);
    }

    /** Revokes the presented cookie even after workspace expiry. No other action is authorized.
     * @param request exact same-origin request
     * @return cleared cookie and signed-out state
     * @throws IOException unavailable input or encoding
     * @throws AiFailure invalid route or oversized input
     */
    @PostMapping(value = "/logout", consumes = "application/json")
    ResponseEntity<byte[]> logout(HttpServletRequest request) throws IOException {
        if (!accounts.enabled() || request.getHeader("Origin") == null || request.getQueryString() != null) {
            throw new AiFailure("FORBIDDEN");
        }
        byte[] bytes = request.getInputStream().readNBytes(65);
        if (bytes.length > 64) throw new AiFailure("INVALID_REQUEST");
        DocumentJson.fields(DocumentJson.request(bytes));
        workspaces.revokeAi(accounts.logout(request));
        byte[] response = PublicWorkspace.from(request) == null ? signInState(false) : reply(null);
        return ResponseEntity.ok().header("Set-Cookie", accounts.cookie(request, "")).body(response);
    }

    /** Keeps account identity and quota off the public landing page.
     * @param signedIn current cookie state
     * @return minimal status envelope
     * @throws IOException encoding failure
     */
    private byte[] signInState(boolean signedIn) throws IOException {
        var data = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("signedIn", signedIn);
        return DocumentReplies.encode(UUID.randomUUID().toString(), "OK", data);
    }

    /** Applies one explicit same-origin account operation and rotates the cookie on success.
     * @param action exact configured account action
     * @param request origin-checked workspace request
     * @return new account state with one HttpOnly cookie
     * @throws IOException unavailable storage
     * @throws AiFailure denied action or malformed request
     */
    @PostMapping(value = "/{action:register|login}", consumes = "application/json")
    ResponseEntity<byte[]> change(@PathVariable String action, HttpServletRequest request) throws IOException {
        PublicWorkspace workspace = workspace(request);
        if (!accounts.enabled() || request.getHeader("Origin") == null) throw new AiFailure("FORBIDDEN");
        byte[] bytes = request.getInputStream().readNBytes(4097);
        if (bytes.length > 4096) throw new AiFailure("INVALID_REQUEST");
        var data = DocumentJson.request(bytes);
        accounts.lookup(request); // Reject ambiguous cookies before creating any durable account.
        String token = accounts.authenticate(data, action.equals("register"));
        workspaces.revokeAi(accounts.logout(request));
        workspace.requireLive();
        byte[] response = reply(accounts.issued(token));
        return ResponseEntity.ok().header("Set-Cookie", accounts.cookie(request, token)).body(response);
    }

    /** Rejects private launches, expired workspaces and query aliases.
     * @param request current scoped request
     * @return trusted workspace
     * @throws AiFailure denied route
     */
    private PublicWorkspace workspace(HttpServletRequest request) {
        PublicWorkspace workspace = PublicWorkspace.from(request);
        if (workspace == null || request.getQueryString() != null) throw new AiFailure("FORBIDDEN");
        workspace.requireLive();
        return workspace;
    }

    /** Encodes a nonsecret view of one session.
     * @param login confirmed session or signed-out state
     * @return account response
     * @throws IOException unavailable storage or serialization
     */
    private byte[] reply(AiLogin login) throws IOException {
        return DocumentReplies.encode(UUID.randomUUID().toString(), "OK", accounts.view(login));
    }

    /** Never emits credentials, settings or exception messages on failure.
     * @param failure invalid request or infrastructure failure
     * @return fixed category, reserving 401 for workspace expiry
     * @throws IOException failed response encoding
     */
    @ExceptionHandler({AiFailure.class, IOException.class, IllegalArgumentException.class})
    ResponseEntity<byte[]> failure(Exception failure) throws IOException {
        String code = failure instanceof AiFailure denied ? denied.code() : "UNAVAILABLE";
        if (failure instanceof IllegalArgumentException) code = "INVALID_REQUEST";
        int status = switch (code) {
            case "RATE_LIMITED" -> 429;
            case "INVALID_REQUEST" -> 400;
            case "UNAVAILABLE" -> 503;
            default -> 403;
        };
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(DocumentReplies.status(code));
    }
}
