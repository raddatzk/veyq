package me.raddatz.veyq.core.http

import com.fasterxml.jackson.databind.ObjectMapper
import io.quarkus.vertx.http.runtime.security.HttpSecurityUtils
import io.quarkus.vertx.http.runtime.security.SecurityHandlerPriorities
import io.vertx.core.http.HttpHeaders
import io.vertx.ext.web.Router
import io.vertx.ext.web.RoutingContext
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.event.Observes

/**
 * A request whose path is ambiguous — one that, once its matrix parameters are stripped or it is percent-decoded
 * (twice encoded included), holds a `.` or `..` segment, a backslash or a NUL, or an encoded slash beside a matrix
 * parameter — answers the contract's `400 ErrorResponse{code: invalid_request}`, the refusal of a request's shape.
 * Since Quarkus 3.40.2.1 (quarkusio/quarkus#59371, a security fix: such a path could be read one way by the path-based
 * authorization and another by the handler behind it) its authentication handler refuses that path itself with a bare
 * `400` and no body, before any mapper or filter can shape it — a status with no content type, which the API fuzzing
 * reported for every operation with a path parameter (`%5C` in a share id). The decision is Quarkus' own
 * [HttpSecurityUtils.isAmbiguousPath], taken one route before that handler, so the two never disagree on which paths
 * are refused: this route only gives the refusal the contract's shape. The answer names nothing the caller sent.
 */
@ApplicationScoped
class AmbiguousPathRoutes(private val mapper: ObjectMapper) {

    fun register(@Observes router: Router) {
        // Quarkus orders a filter of priority p at route order -p: the authentication handler at -200.
        router.route().order(-SecurityHandlerPriorities.AUTHENTICATION - 1).handler(::handle)
    }

    internal fun handle(ctx: RoutingContext) {
        if (!HttpSecurityUtils.isAmbiguousPath(ctx.normalizedPath())) {
            ctx.next()
            return
        }
        val response = ctx.response()
        if (response.ended() || response.closed()) return
        response
            .setStatusCode(Failures.invalidRequest.status.httpStatus)
            .putHeader(HttpHeaders.CONTENT_TYPE, "application/json")
            .end(mapper.writeValueAsString(httpError(Failures.invalidRequest).entity))
    }
}
