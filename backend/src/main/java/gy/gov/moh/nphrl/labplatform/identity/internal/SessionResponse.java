package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * The browser's view of its session (main-application plan section 5a (h), "The tab binding" and "Deadlines"): the
 * answer of {@code GET /api/v1/session} and of a successful local sign-in. {@link #toString()} masks the binding and
 * the username (Spring MVC logs a returned value at DEBUG).
 *
 * @param binding the lifetime's tab binding: the tab keeps it in memory only and sends it as
 *     {@code X-Session-Binding} (M3.12)
 * @param idleDeadline when the session ends without activity (UTC)
 * @param absoluteDeadline when the session ends whatever happens (UTC)
 * @param serverTime the server's time of the answer (UTC), to correct the browser's clock
 * @param user who is signed in
 */
@Schema(
        name = "Session",
        description = "The signed-in session: its binding, its two deadlines, the server's time and the user",
        requiredProperties = {"binding", "idleDeadline", "absoluteDeadline", "serverTime", "user"})
record SessionResponse(String binding, Instant idleDeadline, Instant absoluteDeadline, Instant serverTime, User user) {

    /**
     * @param username login name
     * @param displayName role description shown in the UI
     */
    @Schema(
            name = "SessionUser",
            description = "Who is signed in",
            requiredProperties = {"username", "displayName"})
    record User(String username, String displayName) {

        @Override
        public String toString() {
            return "User[username=******, displayName=" + displayName + "]";
        }
    }

    @Override
    public String toString() {
        return "SessionResponse[binding=******, idleDeadline=" + idleDeadline + ", absoluteDeadline=" + absoluteDeadline
                + ", serverTime=" + serverTime + ", user=" + user + "]";
    }
}
