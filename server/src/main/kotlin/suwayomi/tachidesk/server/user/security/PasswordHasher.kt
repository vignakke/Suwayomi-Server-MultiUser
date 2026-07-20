package suwayomi.tachidesk.server.user.security

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class PasswordHasher(
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    fun hash(password: CharArray): String {
        val salt = ByteArray(SALT_LENGTH).also(secureRandom::nextBytes)
        val passwordBytes = password.toUtf8Bytes()
        val hash = ByteArray(HASH_LENGTH)

        return try {
            generate(passwordBytes, salt, MEMORY_KIB, ITERATIONS, PARALLELISM, hash)
            "\$argon2id\$v=$VERSION\$m=$MEMORY_KIB,t=$ITERATIONS,p=$PARALLELISM\$" +
                "${ENCODER.encodeToString(salt)}\$${ENCODER.encodeToString(hash)}"
        } finally {
            salt.fill(0)
            passwordBytes.fill(0)
            hash.fill(0)
        }
    }

    fun verify(
        password: CharArray,
        encodedHash: String,
    ): Boolean {
        val parsed = parse(encodedHash) ?: return false
        val passwordBytes =
            try {
                password.toUtf8Bytes()
            } catch (_: Exception) {
                parsed.clear()
                return false
            }
        val actualHash = ByteArray(parsed.hash.size)

        return try {
            generate(
                passwordBytes,
                parsed.salt,
                parsed.memoryKiB,
                parsed.iterations,
                parsed.parallelism,
                actualHash,
            )
            MessageDigest.isEqual(parsed.hash, actualHash)
        } catch (_: RuntimeException) {
            false
        } finally {
            passwordBytes.fill(0)
            actualHash.fill(0)
            parsed.clear()
        }
    }

    private fun generate(
        password: ByteArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        output: ByteArray,
    ) {
        val parameters =
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(memoryKiB)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .withSalt(salt)
                .build()
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password, output)
    }

    private fun parse(encodedHash: String): ParsedHash? {
        val match = ENCODING.matchEntire(encodedHash) ?: return null

        return try {
            val version = match.groupValues[1].toInt()
            val memoryKiB = match.groupValues[2].toInt()
            val iterations = match.groupValues[3].toInt()
            val parallelism = match.groupValues[4].toInt()
            if (version != VERSION || memoryKiB !in MIN_MEMORY_KIB..MAX_MEMORY_KIB ||
                iterations !in MIN_ITERATIONS..MAX_ITERATIONS || parallelism !in MIN_PARALLELISM..MAX_PARALLELISM
            ) {
                return null
            }

            val salt = DECODER.decode(match.groupValues[5])
            val hash =
                try {
                    DECODER.decode(match.groupValues[6])
                } catch (e: IllegalArgumentException) {
                    salt.fill(0)
                    throw e
                }
            if (salt.size !in MIN_SALT_LENGTH..MAX_SALT_LENGTH || hash.size !in MIN_HASH_LENGTH..MAX_HASH_LENGTH) {
                salt.fill(0)
                hash.fill(0)
                return null
            }
            ParsedHash(memoryKiB, iterations, parallelism, salt, hash)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private data class ParsedHash(
        val memoryKiB: Int,
        val iterations: Int,
        val parallelism: Int,
        val salt: ByteArray,
        val hash: ByteArray,
    ) {
        fun clear() {
            salt.fill(0)
            hash.fill(0)
        }
    }

    private fun CharArray.toUtf8Bytes(): ByteArray {
        val buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(this))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        if (buffer.hasArray()) {
            buffer.array().fill(0)
        }
        return bytes
    }

    private companion object {
        const val VERSION = 19
        const val MEMORY_KIB = 65_536
        const val ITERATIONS = 3
        const val PARALLELISM = 1
        const val SALT_LENGTH = 16
        const val HASH_LENGTH = 32

        const val MIN_MEMORY_KIB = 8_192
        const val MAX_MEMORY_KIB = MEMORY_KIB
        const val MIN_ITERATIONS = 1
        const val MAX_ITERATIONS = ITERATIONS
        const val MIN_PARALLELISM = 1
        const val MAX_PARALLELISM = PARALLELISM
        const val MIN_SALT_LENGTH = 16
        const val MAX_SALT_LENGTH = 64
        const val MIN_HASH_LENGTH = 16
        const val MAX_HASH_LENGTH = 64

        val ENCODER: Base64.Encoder = Base64.getEncoder().withoutPadding()
        val DECODER: Base64.Decoder = Base64.getDecoder()
        val ENCODING =
            Regex(
                "^\\\$argon2id\\\$v=(\\d+)\\\$m=(\\d+),t=(\\d+),p=(\\d+)\\\$" +
                    "([A-Za-z0-9+/]+)\\\$([A-Za-z0-9+/]+)$",
            )
    }
}
