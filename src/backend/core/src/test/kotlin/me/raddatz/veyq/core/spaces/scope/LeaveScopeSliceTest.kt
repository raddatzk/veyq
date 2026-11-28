package me.raddatz.veyq.core.spaces.scope

import me.raddatz.veyq.core.membership.MembershipEntity
import me.raddatz.veyq.core.membership.TestGrants
import me.raddatz.veyq.core.scope.ScopeEntity
import me.raddatz.veyq.core.tasks.CapabilityTags
import me.raddatz.veyq.core.tasks.JobEntity
import me.raddatz.veyq.core.testing.TestFixtures.bearer
import me.raddatz.veyq.core.testing.TestFixtures.seedTenant
import me.raddatz.veyq.core.testing.TestFixtures.seedUser
import me.raddatz.veyq.core.testing.TestScopeRekey
import io.quarkus.narayana.jta.QuarkusTransaction
import io.quarkus.test.junit.QuarkusTest
import io.restassured.RestAssured.given
import io.restassured.http.ContentType
import io.restassured.response.ValidatableResponse
import org.hamcrest.CoreMatchers.equalTo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * A member leaves a space themself (uc.spaces.leave-space, ADR 0014 § 8): `POST /api/scopes/{scopeId}/leave` has the
 * effect of an owner's removal of the caller — on the tenant the removal cascade, on a group the same cut with its
 * rotation queued — refuses the last owner and the personal space before writing anything, and tells a tenant's owners
 * to fit a new lock until a rotation of the tenant commits. Distinct domains so the JVM-lived H2 database keeps no state
 * between tests. Every refusal is held against a positive control on the same space.
 */
@QuarkusTest
class LeaveScopeSliceTest {

    // --- the tenant: the removal cascade with the caller as its target ----------------------------------------------

    @Test
    fun aMemberLeavingTheTenantIsCutAsARemovalCutsThem() {
        val (tenantId, _) = seedActiveTenant("lv-tenant.example.com")
        val keyholder = seedTenantMember(tenantId, "kh@lv-tenant.example.com")
        val member = seedTenantMember(tenantId, "m@lv-tenant.example.com")
        val personal = seedPersonal(tenantId, member)
        val coShared = seedGroup(tenantId, keyholder)
        addMember(tenantId, coShared, member)
        val solelyOwned = seedGroup(tenantId, member)
        addMember(tenantId, solelyOwned, keyholder)

        leave(member, tenantId).statusCode(204)

        assertFalse(hasMembership(member, tenantId), "the tenant membership is cut")
        assertFalse(hasMembership(member, coShared), "a co-shared group's membership is cut")
        assertEquals(1, memberRemovalsOf(tenantId), "the tenant counts the departure (ADR 0075 point 4)")
        assertEquals(1L, liveRotationJobs(coShared), "the co-shared group's rotation is queued")
        assertEquals(0L, liveRotationJobs(tenantId), "the tenant is not rotated (ADR 0025)")
        assertEquals(MembershipEntity.OWNER, roleOn(keyholder, solelyOwned), "a group they solely owned is handed on")
        assertNotNull(deletedAt(personal), "their personal scope enters the grace")
        assertTrue(hasMembership(member, personal), "and stays readable to them")
        assertNull(deletedAt(coShared), "what is shared stays")
    }

    @Test
    fun aTenantLeaveTellsTheOwnersOnlyUntilARotationCommits() {
        val (tenantId, owner) = seedActiveTenant("lv-lock.example.com")
        val stays = seedTenantMember(tenantId, "stays@lv-lock.example.com")
        val member = seedTenantMember(tenantId, "m@lv-lock.example.com")
        assertNull(compromiseRotationOf(owner, tenantId), "control: nothing is owed before the leave")

        leave(member, tenantId).statusCode(204)

        assertEquals("departed", compromiseRotationOf(owner, tenantId), "the owner is told to fit a new lock")
        assertNull(compromiseRotationOf(stays, tenantId), "a plain member is not")

        // Any rotation of the tenant fits the new lock: the owner re-grants the two who remain.
        given().header("Authorization", bearer(owner)).contentType(ContentType.JSON)
            .body(
                """{"epoch":1,${TestScopeRekey.rotationJson(tenantId)},"grants":[${grant(owner)},${grant(stays)}],""" +
                    """${TestGrants.openInvitesJson(tenantId)}}""",
            )
            .`when`().post("/api/scopes/$tenantId/epochs").then().statusCode(201)
        assertNull(compromiseRotationOf(owner, tenantId), "the commit clears it")
    }

    @Test
    fun anOwnerRemovalDoesNotAskForTheNewLockALeaveDoes() {
        val (tenantId, owner) = seedActiveTenant("lv-removal.example.com")
        val removed = seedTenantMember(tenantId, "r@lv-removal.example.com")
        given().header("Authorization", bearer(owner))
            .`when`().delete("/api/tenants/$tenantId/members/$removed").then().statusCode(204)
        // The remover was offered the new lock in the removal's own confirmation, and declined or took it there.
        assertNull(compromiseRotationOf(owner, tenantId), "a removal sets no departed mark")
    }

    @Test
    fun theLastTenantOwnerCannotLeaveACoOwnerCan() {
        val (tenantId, owner) = seedActiveTenant("lv-lastowner.example.com")
        val member = seedTenantMember(tenantId, "m@lv-lastowner.example.com")

        leave(owner, tenantId).statusCode(409).body("code", equalTo("last_owner"))
        assertTrue(hasMembership(owner, tenantId), "the refused owner keeps their membership")
        assertEquals(0, memberRemovalsOf(tenantId), "a refused leave counts nothing")
        assertNull(compromiseRotationOf(owner, tenantId), "and marks nothing")

        // Control: once the member is a co-owner, the first owner may go.
        QuarkusTransaction.requiringNew().run {
            MembershipEntity.update("role = ?1 where userId = ?2 and scopeId = ?3", MembershipEntity.OWNER, member, tenantId)
        }
        leave(owner, tenantId).statusCode(204)
        assertFalse(hasMembership(owner, tenantId))
        assertEquals("departed", compromiseRotationOf(member, tenantId), "the remaining owner is told")
    }

    // --- a group: the same cut on that group, its rotation queued -------------------------------------------------------

    @Test
    fun aMemberLeavingAGroupIsCutAndItsRotationIsQueuedForAnOwner() {
        val (tenantId, _) = seedActiveTenant("lv-group.example.com")
        val owner = seedTenantMember(tenantId, "go@lv-group.example.com")
        val member = seedTenantMember(tenantId, "m@lv-group.example.com")
        val group = seedGroup(tenantId, owner)
        addMember(tenantId, group, member)

        leave(member, group).statusCode(204)

        assertFalse(hasMembership(member, group), "the group membership is cut")
        assertTrue(hasMembership(member, tenantId), "the tenant membership stays")
        assertEquals(1, memberRemovalsOf(group), "the group counts the departure (ADR 0075 point 4)")
        assertEquals(1L, liveRotationJobs(group), "the group's rotation is queued — the leaver mints nothing")
        assertNull(deletedAt(group), "the group carries on")
        claimRotation(member).statusCode(204)
        claimRotation(owner).statusCode(200).body("scopeId", equalTo(group))
    }

    @Test
    fun aGroupOwnerWithACoOwnerLeavesTheLastOwnerDoesNotEvenAlone() {
        val (tenantId, _) = seedActiveTenant("lv-groupowner.example.com")
        val owner = seedTenantMember(tenantId, "go@lv-groupowner.example.com")
        val member = seedTenantMember(tenantId, "m@lv-groupowner.example.com")
        val group = seedGroup(tenantId, owner)
        addMember(tenantId, group, member)
        val solo = seedGroup(tenantId, owner)

        leave(owner, group).statusCode(409).body("code", equalTo("last_owner"))
        leave(owner, solo).statusCode(409).body("code", equalTo("last_owner"))
        assertTrue(hasMembership(owner, group) && hasMembership(owner, solo), "the refused owner stays in both")
        assertEquals(0L, liveRotationJobs(group) + liveRotationJobs(solo), "a refused leave queues nothing")
        assertEquals(0, memberRemovalsOf(group), "and counts nothing")

        // Control: a co-owner makes the same leave possible.
        QuarkusTransaction.requiringNew().run {
            MembershipEntity.update("role = ?1 where userId = ?2 and scopeId = ?3", MembershipEntity.OWNER, member, group)
        }
        leave(owner, group).statusCode(204)
        assertEquals(1L, liveRotationJobs(group))
    }

    // --- what cannot be left, and who cannot leave ------------------------------------------------------------------

    @Test
    fun thePersonalScopeCannotBeLeft() {
        val (tenantId, _) = seedActiveTenant("lv-personal.example.com")
        val member = seedTenantMember(tenantId, "m@lv-personal.example.com")
        val personal = seedPersonal(tenantId, member)

        leave(member, personal).statusCode(409).body("code", equalTo("personal_scope"))
        assertTrue(hasMembership(member, personal))
        assertNull(deletedAt(personal), "nothing is written")
    }

    @Test
    fun aStrangerAndAnOpenProposalAreNoMembersToLeave() {
        val (tenantId, _) = seedActiveTenant("lv-stranger.example.com")
        val owner = seedTenantMember(tenantId, "go@lv-stranger.example.com")
        val proposed = seedTenantMember(tenantId, "p@lv-stranger.example.com")
        val member = seedTenantMember(tenantId, "m@lv-stranger.example.com")
        val group = seedGroup(tenantId, owner)
        addMember(tenantId, group, member)
        addProposal(tenantId, group, proposed, addedBy = owner)
        val stranger = seedUser(email = "s@lv-stranger.example.com")

        leave(stranger, group).statusCode(404).body("code", equalTo("scope_not_found"))
        leave(stranger, tenantId).statusCode(404).body("code", equalTo("scope_not_found"))
        leave(proposed, group).statusCode(404).body("code", equalTo("scope_not_found"))
        assertTrue(hasMembership(proposed, group), "an open proposal is declined, never left")
        assertEquals(0L, liveRotationJobs(group), "nothing is queued for a refused leave")
        // Control: an accepted member of the same group leaves.
        leave(member, group).statusCode(204)
    }

    @Test
    fun aDeletingGroupRefusesTheLeaveAsEveryWrite() {
        val (tenantId, _) = seedActiveTenant("lv-deleting.example.com")
        val owner = seedTenantMember(tenantId, "go@lv-deleting.example.com")
        val member = seedTenantMember(tenantId, "m@lv-deleting.example.com")
        val group = seedGroup(tenantId, owner)
        addMember(tenantId, group, member)
        QuarkusTransaction.requiringNew().run { ScopeEntity.findById(group)!!.deletedAt = Instant.now() }

        leave(member, group).statusCode(409).body("code", equalTo("scope_deleting"))
        assertTrue(hasMembership(member, group))
    }

    // --- helpers ---

    private fun leave(userId: String, scopeId: String): ValidatableResponse =
        given().header("Authorization", bearer(userId)).`when`().post("/api/scopes/$scopeId/leave").then()

    private fun claimRotation(userId: String): ValidatableResponse =
        given().header("Authorization", bearer(userId)).contentType(ContentType.JSON)
            .body("""{"capabilityTags":["${CapabilityTags.SCOPE_ROTATION}"]}""")
            .`when`().post("/api/tasks/claim").then()

    /** The caller's switcher row of [tenantId] — `compromiseRotation`, owner-only on the server. */
    private fun compromiseRotationOf(userId: String, tenantId: String): String? =
        given().header("Authorization", bearer(userId)).`when`().get("/api/scopes/my-tenants")
            .then().statusCode(200).extract().path<String?>("find { it.tenantId == '$tenantId' }.compromiseRotation")

    private fun grant(userId: String): String =
        """{"userId":"$userId","wrappedGrant":"Z3JhbnQ=",${TestGrants.SIGNATURE_JSON},"recipientIdentityDigest":"${TestGrants.digestOf(userId)}"}"""

    private fun liveRotationJobs(scopeId: String): Long =
        QuarkusTransaction.requiringNew().call {
            JobEntity.count(
                "scopeId = ?1 and capabilityTag = ?2 and status in ?3",
                scopeId, CapabilityTags.SCOPE_ROTATION, listOf(JobEntity.PENDING, JobEntity.LEASED),
            )
        }

    /** An ACTIVE tenant + its TENANT scope + a granted OWNER. Returns (tenantId, ownerUserId). */
    private fun seedActiveTenant(domain: String): Pair<String, String> {
        val ownerEmail = "owner@$domain"
        val ownerId = seedUser(email = ownerEmail)
        return seedTenant(domain = domain, ownerEmail = ownerEmail, owner = ownerId) to ownerId
    }

    private fun seedTenantMember(tenantId: String, email: String): String {
        val id = seedUser(email = email)
        QuarkusTransaction.requiringNew().run { membership(id, tenantId, tenantId, MembershipEntity.MEMBER) }
        return id
    }

    private fun seedGroup(tenantId: String, ownerId: String): String {
        val scopeId = UUID.randomUUID().toString()
        QuarkusTransaction.requiringNew().run {
            ScopeEntity().apply {
                id = scopeId; this.tenantId = tenantId; kind = ScopeEntity.GROUP
                encryptedName = "bmFtZQ=="
            }.persist()
            membership(ownerId, tenantId, scopeId, MembershipEntity.OWNER)
        }
        return scopeId
    }

    private fun seedPersonal(tenantId: String, userId: String): String {
        val scopeId = UUID.randomUUID().toString()
        QuarkusTransaction.requiringNew().run {
            ScopeEntity().apply { id = scopeId; this.tenantId = tenantId; kind = ScopeEntity.PERSONAL }.persist()
            membership(userId, tenantId, scopeId, MembershipEntity.OWNER)
        }
        return scopeId
    }

    private fun addMember(tenantId: String, scopeId: String, userId: String) =
        QuarkusTransaction.requiringNew().run { membership(userId, tenantId, scopeId, MembershipEntity.MEMBER) }

    /** An open consent proposal: a MEMBER row with `pendingConsent`, holding the grant (ADR 0111 decision 4). */
    private fun addProposal(tenantId: String, scopeId: String, userId: String, addedBy: String) =
        QuarkusTransaction.requiringNew().run {
            membership(userId, tenantId, scopeId, MembershipEntity.MEMBER)
            MembershipEntity.update(
                "pendingConsent = true, sealedNameKey = ?1, addedBy = ?2 where userId = ?3 and scopeId = ?4",
                "bmFtZS1rZXk=", addedBy, userId, scopeId,
            )
        }

    private fun membership(userId: String, tenantId: String, scopeId: String, role: String) {
        MembershipEntity().apply {
            id = UUID.randomUUID().toString(); this.userId = userId; this.tenantId = tenantId
            this.scopeId = scopeId; this.role = role; wrappedGrant = "Z3JhbnQ="; createdAt = Instant.now()
        }.persist()
    }

    private fun memberRemovalsOf(scopeId: String): Int =
        QuarkusTransaction.requiringNew().call { ScopeEntity.findById(scopeId)!!.memberRemovals }

    private fun hasMembership(userId: String, scopeId: String): Boolean =
        QuarkusTransaction.requiringNew().call { MembershipEntity.count("userId = ?1 and scopeId = ?2", userId, scopeId) > 0 }

    private fun roleOn(userId: String, scopeId: String): String? =
        QuarkusTransaction.requiringNew().call {
            MembershipEntity.find("userId = ?1 and scopeId = ?2", userId, scopeId).firstResult()?.role
        }

    private fun deletedAt(scopeId: String): Instant? =
        QuarkusTransaction.requiringNew().call { ScopeEntity.findById(scopeId)?.deletedAt }
}
