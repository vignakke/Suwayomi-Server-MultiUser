package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.server.user.model.table.UserRole
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.minutes

class JwtTest {
    private val now = Instant.parse("2026-07-19T12:00:00Z")
    private val secret = "01234567890123456789012345678901"
    private val audience = "suwayomi-webui"
    private val identity = AuthenticatedUser(42, UserRole.ADMIN, "550e8400-e29b-41d4-a716-446655440000")

    @Test
    fun `access token contains required identity and timing claims`() {
        val token = codec().createAccessToken(identity)
        val decoded = JWT.decode(token)

        assertEquals("42", decoded.subject)
        assertEquals("ADMIN", decoded.getClaim("role").asString())
        assertEquals(identity.sessionFamilyId, decoded.getClaim("session_family_id").asString())
        assertEquals(listOf(audience), decoded.audience)
        assertEquals("access", decoded.getClaim("token_type").asString())
        assertEquals(now, decoded.issuedAtAsInstant)
        assertEquals(now.plusSeconds(300), decoded.expiresAtAsInstant)
        assertEquals(identity, codec().verifyAccessToken(token))
    }

    @Test
    fun `verification rejects a token with the wrong type`() {
        val token = signedToken(type = "refresh")

        assertThrows(InvalidAccessTokenException::class.java) {
            codec().verifyAccessToken(token)
        }
    }

    @Test
    fun `verification rejects a token with the wrong audience`() {
        val token = signedToken(tokenAudience = "another-client")

        assertThrows(InvalidAccessTokenException::class.java) {
            codec().verifyAccessToken(token)
        }
    }

    @Test
    fun `verification rejects an expired token with an injected clock`() {
        val token = codec().createAccessToken(identity)
        val afterExpiry = Clock.fixed(now.plusSeconds(301), ZoneOffset.UTC)

        assertThrows(InvalidAccessTokenException::class.java) {
            codec(afterExpiry).verifyAccessToken(token)
        }
    }

    @Test
    fun `verification rejects malformed and legacy tokens`() {
        val legacy =
            JWT
                .create()
                .withAudience(audience)
                .withExpiresAt(now.plusSeconds(300))
                .sign(Algorithm.HMAC256(secret))

        assertThrows(InvalidAccessTokenException::class.java) { codec().verifyAccessToken("not-a-jwt") }
        assertThrows(InvalidAccessTokenException::class.java) { codec().verifyAccessToken(legacy) }
    }

    @Test
    fun `verification rejects a token without expiry`() {
        val token = signedToken(includeExpiry = false)

        assertThrows(InvalidAccessTokenException::class.java) { codec().verifyAccessToken(token) }
    }

    @Test
    fun `verification rejects a token without issued at`() {
        val token = signedToken(includeIssuedAt = false)

        assertThrows(InvalidAccessTokenException::class.java) { codec().verifyAccessToken(token) }
    }

    private fun codec(clock: Clock = Clock.fixed(now, ZoneOffset.UTC)): Jwt.AccessTokenCodec =
        Jwt.AccessTokenCodec(secret, audience, 5.minutes, clock)

    private fun signedToken(
        type: String = "access",
        tokenAudience: String = audience,
        includeExpiry: Boolean = true,
        includeIssuedAt: Boolean = true,
    ): String {
        val token =
            JWT
                .create()
                .withIssuer("suwayomi-server")
                .withSubject(identity.id.toString())
                .withAudience(tokenAudience)
                .withClaim("role", identity.role.name)
                .withClaim("session_family_id", identity.sessionFamilyId)
                .withClaim("token_type", type)
        if (includeIssuedAt) token.withIssuedAt(now)
        if (includeExpiry) token.withExpiresAt(now.plusSeconds(300))
        return token.sign(Algorithm.HMAC256(secret))
    }
}
