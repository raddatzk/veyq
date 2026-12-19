package me.raddatz.veyq.core.http

import com.fasterxml.jackson.databind.ObjectMapper
import io.restassured.RestAssured
import io.quarkus.test.junit.QuarkusTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A path Quarkus refuses as ambiguous answers the contract's `400 ErrorResponse{code: invalid_request}`
 * ([AmbiguousPathRoutes]), whichever way it is ambiguous: an encoded backslash (what the API fuzzing sent in a share id),
 * a twice-encoded dot segment (Vert.x resolves a once-encoded one before any route) and an encoded slash beside a matrix
 * parameter. Without the route Quarkus' authentication handler answers each with a bare `400`, no content type and no
 * body (Quarkus 3.40.2.1, quarkusio/quarkus#59371). The
 * control is a path with a harmless escape: it passes the route and the operation answers it (no bearer: `401`). The
 * paths go over a raw socket, since an HTTP client would normalize or re-encode them before sending.
 */
@QuarkusTest
class AmbiguousPathSliceTest {

    private val mapper = ObjectMapper()

    private fun get(path: String): String = RawHttp.exchange(RestAssured.port, null, path)

    private fun assertRefused(path: String) {
        val response = get(path)
        assertEquals(400, RawHttp.status(response), "status for $path: $response")
        val head = response.substringBefore("\r\n\r\n").lowercase()
        assertTrue(head.contains("content-type: application/json"), "content type for $path: $head")
        val body = RawHttp.body(response)
        assertEquals(mapOf("code" to "invalid_request"), mapper.readValue(body, Map::class.java).filterValues { it != null })
        assertFalse(body.contains("evil"), "the refusal echoes nothing the path held: $body")
    }

    @Test
    fun anEncodedBackslashIsRefusedWithTheContractsShape() = assertRefused("/api/shares/evil%5Cshare")

    @Test
    fun aTwiceEncodedDotSegmentIsRefusedWithTheContractsShape() = assertRefused("/api/shares/%252e%252e/evil")

    @Test
    fun anEncodedSlashBesideAMatrixParameterIsRefusedWithTheContractsShape() = assertRefused("/api/shares/a%2Fevil;x=1")

    @Test
    fun aHarmlessEscapePassesToTheOperation() {
        // `%30` is `0`: a well-formed scope id once decoded.
        val response = get("/api/scopes/0000000%30-0000-4000-8000-000000000000/nodes")
        assertEquals(401, RawHttp.status(response), "the operation answered it (no bearer): $response")
    }
}
