package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.websocket.WsConnectContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.types.AuthMode
import java.util.Base64

class UserTypeWebSocketAuthTest {
    @Test
    fun `token fallback cannot create admin in basic or simple modes`() {
        val service = mockk<IdentityService>()

        assertEquals(UserType.Visitor, getUserFromToken(null, service, AuthMode.BASIC_AUTH))
        assertEquals(UserType.Visitor, getUserFromToken(null, service, AuthMode.SIMPLE_LOGIN))
    }

    @Test
    fun `basic auth websocket visitor is not upgraded without valid credentials`() {
        val context = webSocketContext(authorization = null)

        assertEquals(
            UserType.Visitor,
            getUserFromWsContext(context, AuthMode.BASIC_AUTH, "legacy", "password"),
        )
    }

    @Test
    fun `basic auth websocket receives legacy admin only with valid credentials`() {
        val credentials = Base64.getEncoder().encodeToString("legacy:password".toByteArray())
        val context = webSocketContext(authorization = "Basic $credentials")

        assertTrue(getUserFromWsContext(context, AuthMode.BASIC_AUTH, "legacy", "password") is UserType.Admin)
    }

    @Test
    fun `simple login websocket visitor is not upgraded without a valid session`() {
        val context = webSocketContext(sessionUsername = null)

        assertEquals(
            UserType.Visitor,
            getUserFromWsContext(context, AuthMode.SIMPLE_LOGIN, "legacy", "password"),
        )
    }

    @Test
    fun `simple login websocket receives legacy admin only with a valid session`() {
        val context = webSocketContext(sessionUsername = "legacy")

        assertTrue(getUserFromWsContext(context, AuthMode.SIMPLE_LOGIN, "legacy", "password") is UserType.Admin)
    }

    @Test
    fun `HTTP query token is ignored for UI login`() {
        val service = mockk<IdentityService>()
        val context = mockk<Context>(relaxed = true)
        every { context.queryParam("token") } returns "query-token"

        val user = getUserFromContext(context, AuthMode.UI_LOGIN, "legacy", "password", service)

        assertEquals(UserType.Visitor, user)
        verify(exactly = 0) { service.verifyAccessIdentity(any()) }
    }

    @Test
    fun `websocket query token and protocol header are ignored for UI login`() {
        val service = mockk<IdentityService>()
        val context = webSocketContext(protocol = "Bearer protocol-token", queryToken = "query-token")

        val user = getUserFromWsContext(context, AuthMode.UI_LOGIN, "legacy", "password", service)

        assertEquals(UserType.Visitor, user)
        verify(exactly = 0) { service.verifyAccessIdentity(any()) }
    }

    private fun webSocketContext(
        authorization: String? = null,
        sessionUsername: String? = null,
        protocol: String? = null,
        queryToken: String? = null,
    ): WsConnectContext =
        mockk<WsConnectContext>(relaxed = true).also {
            every { it.header(Header.AUTHORIZATION) } returns authorization
            every { it.header("Sec-WebSocket-Protocol") } returns protocol
            every { it.queryParam("token") } returns queryToken
            every { it.sessionAttribute<String>("logged-in") } returns sessionUsername
        }
}
