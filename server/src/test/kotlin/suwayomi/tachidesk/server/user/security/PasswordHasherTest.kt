package suwayomi.tachidesk.server.user.security

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class PasswordHasherTest {
    private val passwordHasher = PasswordHasher()

    @Test
    fun `verifies a password against its encoded hash`() {
        val password = "correct horse battery staple".toCharArray()
        val encoded = passwordHasher.hash(password)

        assertTrue(passwordHasher.verify("correct horse battery staple".toCharArray(), encoded))
    }

    @Test
    fun `rejects a wrong password`() {
        val encoded = passwordHasher.hash("correct password".toCharArray())

        assertFalse(passwordHasher.verify("wrong password".toCharArray(), encoded))
    }

    @Test
    fun `uses a unique salt for every hash`() {
        val first = passwordHasher.hash("same password".toCharArray())
        val second = passwordHasher.hash("same password".toCharArray())

        assertNotEquals(first, second)
        assertTrue(passwordHasher.verify("same password".toCharArray(), first))
        assertTrue(passwordHasher.verify("same password".toCharArray(), second))
    }

    @Test
    fun `encodes the production Argon2id parameters`() {
        val encoded = passwordHasher.hash("parameter contract".toCharArray())
        val parts = encoded.split('$')

        assertEquals("argon2id", parts[1])
        assertEquals("v=19", parts[2])
        assertEquals("m=65536,t=3,p=1", parts[3])
        assertEquals(16, Base64.getDecoder().decode(parts[4]).size)
        assertEquals(32, Base64.getDecoder().decode(parts[5]).size)
    }

    @Test
    fun `rejects malformed encoded hashes`() {
        val malformedHashes =
            listOf(
                "",
                "not-an-argon2-hash",
                "\$argon2id\$v=19\$m=65536,t=3,p=1\$bad-base64!\$bad-base64!",
                "\$argon2id\$v=19\$m=999999999,t=3,p=1\$AAAAAAAAAAAAAAAAAAAAAA\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            )

        malformedHashes.forEach {
            assertFalse(passwordHasher.verify("password".toCharArray(), it))
        }
    }

    @Test
    fun `supports non-ASCII passwords`() {
        val password = "пароль-密碼-café".toCharArray()
        val encoded = passwordHasher.hash(password)

        assertTrue(passwordHasher.verify("пароль-密碼-café".toCharArray(), encoded))
    }
}
