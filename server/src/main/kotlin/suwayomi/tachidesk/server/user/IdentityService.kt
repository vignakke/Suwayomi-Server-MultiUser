package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.user.model.table.IdentityBootstrapTable
import suwayomi.tachidesk.server.user.model.table.InvitationTable
import suwayomi.tachidesk.server.user.model.table.PasswordResetTokenTable
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserSessionTable
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.server.user.security.PasswordHasher
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

data class UserAccount(
    val id: Int,
    val normalizedUsername: String,
    val role: UserRole,
)

data class TokenPair(
    val accessToken: String,
    val refreshToken: String,
    val sessionFamilyId: String,
)

data class UserSummary(
    val id: Int,
    val username: String,
    val role: UserRole,
    val status: UserStatus,
    val createdAt: Long,
    val updatedAt: Long,
)

data class OneTimeToken(
    val id: Int,
    val token: String,
    val expiresAt: Long,
)

class OneTimeTokenException : IllegalArgumentException("Invalid or expired token")

class RegistrationException : IllegalArgumentException("Registration failed")

class AccountValidationException : IllegalArgumentException("Invalid account details")

class AccountOperationException : IllegalArgumentException("Account operation not allowed")

class IdentityService(
    private val database: Database? = null,
    private val passwordHasher: PasswordHasher = PasswordHasher(),
    private val jwt: Jwt.AccessTokenCodec = Jwt.configuredAccessTokenCodec(),
    private val clock: Clock = Clock.systemUTC(),
    private val secureRandom: SecureRandom = SecureRandom(),
    private val refreshTokenExpiry: Duration = serverConfig.jwtRefreshExpiry.value,
    private val familyIdGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    fun createUser(
        username: String,
        password: CharArray,
        role: UserRole = UserRole.USER,
    ): Int {
        val normalizedUsername = normalizeUsername(username)
        require(normalizedUsername.isNotEmpty()) { "Username must not be blank" }
        val passwordHash = passwordHasher.hash(password)
        val now = clock.instant().toEpochMilli()

        return tx {
            UserTable
                .insertAndGetId {
                    it[UserTable.normalizedUsername] = normalizedUsername
                    it[UserTable.passwordHash] = passwordHash
                    it[UserTable.role] = role
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = now
                    it[updatedAt] = now
                }.value
        }
    }

    fun bootstrapLegacyAdmin(
        username: String,
        password: CharArray,
    ): Int? {
        val normalizedUsername = normalizeUsername(username)
        if (normalizedUsername.isEmpty() || password.all(Char::isWhitespace)) {
            return null
        }
        val now = clock.instant().toEpochMilli()
        return try {
            tx {
                IdentityBootstrapTable.insert {
                    it[id] = BOOTSTRAP_GUARD_ID
                }
                if (UserTable.selectAll().limit(1).any()) {
                    return@tx null
                }
                val passwordHash = passwordHasher.hash(password)
                UserTable
                    .insertAndGetId {
                        it[UserTable.normalizedUsername] = normalizedUsername
                        it[UserTable.passwordHash] = passwordHash
                        it[role] = UserRole.ADMIN
                        it[status] = UserStatus.ENABLED
                        it[createdAt] = now
                        it[updatedAt] = now
                    }.value
            }
        } catch (exception: ExposedSQLException) {
            val bootstrapCompleted =
                tx {
                    IdentityBootstrapTable.selectAll().limit(1).any() && UserTable.selectAll().limit(1).any()
                }
            if (bootstrapCompleted) null else throw exception
        }
    }

    fun authenticate(
        username: String,
        password: CharArray,
    ): UserAccount {
        val normalizedUsername = validateLoginCredentials(username, password)
        val row =
            tx {
                UserTable
                    .selectAll()
                    .where { UserTable.normalizedUsername eq normalizedUsername }
                    .singleOrNull()
                    ?.toAccountRecord()
            }
        val validPassword = passwordHasher.verify(password, row?.passwordHash ?: DUMMY_PASSWORD_HASH)
        if (!validPassword || row?.status != UserStatus.ENABLED) {
            throw AuthenticationException()
        }
        return UserAccount(row.id, row.normalizedUsername, row.role)
    }

    fun login(
        username: String,
        password: CharArray,
    ): TokenPair = issueLoginTokenPair(authenticate(username, password))

    fun issueLoginTokenPair(account: UserAccount): TokenPair {
        val familyId = familyIdGenerator()
        UUID.fromString(familyId)
        val refreshToken = generateRefreshToken()
        val now = clock.instant()

        val identity =
            tx {
                val user = findEnabledUser(account.id) ?: throw AuthenticationException()
                val verifiedIdentity = AuthenticatedUser(user[UserTable.id].value, user[UserTable.role], familyId)
                UserSessionTable.insert {
                    it[tokenHash] = hashToken(refreshToken)
                    it[UserSessionTable.familyId] = familyId
                    it[UserSessionTable.user] = user[UserTable.id]
                    it[expiresAt] = now.plusSeconds(refreshTokenExpiry.inWholeSeconds).toEpochMilli()
                    it[createdAt] = now.toEpochMilli()
                    it[lastUsedAt] = now.toEpochMilli()
                }
                verifiedIdentity
            }

        return identity.toTokenPair(refreshToken)
    }

    fun currentUser(userId: Int): UserSummary =
        tx {
            UserTable
                .selectAll()
                .where { UserTable.id eq userId }
                .singleOrNull()
                ?.toSummary()
                ?: throw AuthenticationException()
        }

    fun listUsers(administratorId: Int): List<UserSummary> =
        tx {
            requireAdministrator(administratorId)
            UserTable.selectAll().orderBy(UserTable.id).map { it.toSummary() }
        }

    fun createInvitation(
        administratorId: Int,
        expiry: Duration = 24.hours,
    ): OneTimeToken {
        if (expiry < MIN_INVITATION_EXPIRY || expiry > MAX_INVITATION_EXPIRY) throw AccountValidationException()
        val token = generateOpaqueToken()
        val now = clock.instant().toEpochMilli()
        val expiresAt = now + expiry.inWholeMilliseconds
        val id =
            tx {
                requireAdministrator(administratorId)
                InvitationTable
                    .insertAndGetId {
                        it[tokenHash] = hashToken(token)
                        it[createdBy] = administratorId
                        it[InvitationTable.expiresAt] = expiresAt
                        it[createdAt] = now
                    }.value
            }
        return OneTimeToken(id, token, expiresAt)
    }

    fun revokeInvitation(
        administratorId: Int,
        invitationId: Int,
    ) {
        val now = clock.instant().toEpochMilli()
        tx {
            requireAdministrator(administratorId)
            InvitationTable.update({
                (InvitationTable.id eq invitationId) and InvitationTable.consumedAt.isNull() and InvitationTable.revokedAt.isNull()
            }) {
                it[revokedAt] = now
            }
        }
    }

    fun register(
        invitationToken: String,
        username: String,
        password: CharArray,
    ): TokenPair {
        val normalizedUsername = validateNewCredentials(username, password)
        if (!isValidOpaqueToken(invitationToken)) throw RegistrationException()
        val passwordHash = passwordHasher.hash(password)
        val now = clock.instant().toEpochMilli()
        val account =
            try {
                tx {
                    val invitation =
                        InvitationTable
                            .selectAll()
                            .where {
                                (InvitationTable.tokenHash eq hashToken(invitationToken)) and
                                    InvitationTable.consumedAt.isNull() and
                                    InvitationTable.revokedAt.isNull() and
                                    (InvitationTable.expiresAt greater now)
                            }.singleOrNull() ?: throw RegistrationException()
                    val userId =
                        UserTable
                            .insertAndGetId {
                                it[UserTable.normalizedUsername] = normalizedUsername
                                it[UserTable.passwordHash] = passwordHash
                                it[role] = UserRole.USER
                                it[status] = UserStatus.ENABLED
                                it[createdAt] = now
                                it[updatedAt] = now
                            }.value
                    val consumed =
                        InvitationTable.update({
                            (InvitationTable.id eq invitation[InvitationTable.id]) and
                                InvitationTable.consumedAt.isNull() and
                                InvitationTable.revokedAt.isNull() and
                                (InvitationTable.expiresAt greater now)
                        }) {
                            it[consumedAt] = now
                            it[consumedBy] = userId
                        }
                    if (consumed != 1) throw RegistrationException()
                    UserAccount(userId, normalizedUsername, UserRole.USER)
                }
            } catch (exception: ExposedSQLException) {
                throw RegistrationException()
            }
        return issueLoginTokenPair(account)
    }

    fun setUserEnabled(
        administratorId: Int,
        targetUserId: Int,
        enabled: Boolean,
    ) {
        val now = clock.instant().toEpochMilli()
        tx {
            val enabledAdministrators =
                if (enabled) {
                    emptyList()
                } else {
                    UserTable
                        .selectAll()
                        .where { (UserTable.role eq UserRole.ADMIN) and (UserTable.status eq UserStatus.ENABLED) }
                        .orderBy(UserTable.id)
                        .forUpdate()
                        .toList()
                }
            if (enabled) {
                requireAdministrator(administratorId)
            } else if (enabledAdministrators.none { it[UserTable.id].value == administratorId }) {
                throw ForbiddenException()
            }
            val target = UserTable.selectAll().where { UserTable.id eq targetUserId }.singleOrNull() ?: throw AccountOperationException()
            if (!enabled && administratorId == targetUserId) throw AccountOperationException()
            if (!enabled && target[UserTable.role] == UserRole.ADMIN && enabledAdministrators.size <= 1) {
                throw AccountOperationException()
            }
            UserTable.update({ UserTable.id eq targetUserId }) {
                it[status] = if (enabled) UserStatus.ENABLED else UserStatus.DISABLED
                it[updatedAt] = now
            }
            if (!enabled) revokeAllSessions(targetUserId, now)
        }
    }

    fun revokeUserSessions(
        administratorId: Int,
        targetUserId: Int,
    ) {
        tx {
            requireAdministrator(administratorId)
            if (!UserTable.selectAll().where { UserTable.id eq targetUserId }.any()) throw AccountOperationException()
            revokeAllSessions(targetUserId, clock.instant().toEpochMilli())
        }
    }

    fun deleteUser(
        administratorId: Int,
        targetUserId: Int,
    ) {
        tx {
            requireAdministrator(administratorId)
            if (administratorId == targetUserId) throw AccountOperationException()

            val enabledAdministrators =
                UserTable
                    .selectAll()
                    .where { (UserTable.role eq UserRole.ADMIN) and (UserTable.status eq UserStatus.ENABLED) }
                    .orderBy(UserTable.id)
                    .forUpdate()
                    .toList()
            requireAdministrator(administratorId)
            val target =
                UserTable
                    .selectAll()
                    .where { UserTable.id eq targetUserId }
                    .forUpdate()
                    .singleOrNull() ?: throw AccountOperationException()
            if (target[UserTable.role] == UserRole.ADMIN && enabledAdministrators.size <= 1) {
                throw AccountOperationException()
            }

            PublishedExtensionTable.update({ PublishedExtensionTable.publishedBy eq targetUserId }) {
                it[publishedBy] = administratorId
            }
            InvitationTable.deleteWhere {
                (InvitationTable.createdBy eq targetUserId) or (InvitationTable.consumedBy eq targetUserId)
            }
            PasswordResetTokenTable.deleteWhere {
                (PasswordResetTokenTable.user eq targetUserId) or (PasswordResetTokenTable.createdBy eq targetUserId)
            }
            UserTable.deleteWhere { UserTable.id eq targetUserId }
        }
    }

    fun createPasswordReset(
        administratorId: Int,
        targetUserId: Int,
        expiry: Duration = 1.hours,
    ): OneTimeToken {
        if (expiry < MIN_RESET_EXPIRY || expiry > MAX_RESET_EXPIRY) throw AccountValidationException()
        val token = generateOpaqueToken()
        val now = clock.instant().toEpochMilli()
        val expiresAt = now + expiry.inWholeMilliseconds
        val id =
            tx {
                requireAdministrator(administratorId)
                if (!UserTable.selectAll().where { UserTable.id eq targetUserId }.any()) throw AccountOperationException()
                PasswordResetTokenTable
                    .insertAndGetId {
                        it[tokenHash] = hashToken(token)
                        it[user] = targetUserId
                        it[createdBy] = administratorId
                        it[PasswordResetTokenTable.expiresAt] = expiresAt
                        it[createdAt] = now
                    }.value
            }
        return OneTimeToken(id, token, expiresAt)
    }

    fun resetPassword(
        resetToken: String,
        password: CharArray,
    ) {
        validatePassword(password)
        if (!isValidOpaqueToken(resetToken)) throw OneTimeTokenException()
        val passwordHash = passwordHasher.hash(password)
        val now = clock.instant().toEpochMilli()
        tx {
            val initialRow =
                PasswordResetTokenTable
                    .selectAll()
                    .where {
                        (PasswordResetTokenTable.tokenHash eq hashToken(resetToken)) and
                            PasswordResetTokenTable.consumedAt.isNull() and
                            (PasswordResetTokenTable.expiresAt greater now)
                    }.singleOrNull() ?: throw OneTimeTokenException()
            val userId = initialRow[PasswordResetTokenTable.user].value
            UserTable
                .selectAll()
                .where { UserTable.id eq userId }
                .forUpdate()
                .single()
            val row =
                PasswordResetTokenTable
                    .selectAll()
                    .where {
                        (PasswordResetTokenTable.id eq initialRow[PasswordResetTokenTable.id]) and
                            PasswordResetTokenTable.consumedAt.isNull() and
                            (PasswordResetTokenTable.expiresAt greater now)
                    }.singleOrNull() ?: throw OneTimeTokenException()
            val consumed =
                PasswordResetTokenTable.update({
                    (PasswordResetTokenTable.id eq row[PasswordResetTokenTable.id]) and
                        PasswordResetTokenTable.consumedAt.isNull() and
                        (PasswordResetTokenTable.expiresAt greater now)
                }) {
                    it[consumedAt] = now
                }
            if (consumed != 1) throw OneTimeTokenException()
            PasswordResetTokenTable.update({
                (PasswordResetTokenTable.user eq userId) and PasswordResetTokenTable.consumedAt.isNull()
            }) {
                it[consumedAt] = now
            }
            UserTable.update({ UserTable.id eq userId }) {
                it[UserTable.passwordHash] = passwordHash
                it[updatedAt] = now
            }
            revokeAllSessions(userId, now)
        }
    }

    fun rotateRefreshToken(refreshToken: String): TokenPair {
        if (!isValidOpaqueToken(refreshToken)) throw AuthenticationException()
        val nextRefreshToken = generateRefreshToken()
        val now = clock.instant()
        val result =
            tx {
                val row =
                    UserSessionTable
                        .selectAll()
                        .where { UserSessionTable.tokenHash eq hashToken(refreshToken) }
                        .singleOrNull() ?: return@tx RotationResult.Rejected
                val familyId = row[UserSessionTable.familyId]
                val userId = row[UserSessionTable.user]
                if (row[UserSessionTable.revokedAt] != null || row[UserSessionTable.expiresAt] <= now.toEpochMilli()) {
                    revokeFamily(familyId, now.toEpochMilli())
                    return@tx RotationResult.Rejected
                }

                val claimed =
                    UserSessionTable.update({
                        (UserSessionTable.id eq row[UserSessionTable.id]) and UserSessionTable.revokedAt.isNull()
                    }) {
                        it[revokedAt] = now.toEpochMilli()
                        it[lastUsedAt] = now.toEpochMilli()
                    }
                if (claimed != 1) {
                    revokeFamily(familyId, now.toEpochMilli())
                    return@tx RotationResult.Rejected
                }

                val user = findEnabledUser(userId.value)
                if (user == null) {
                    revokeFamily(familyId, now.toEpochMilli())
                    return@tx RotationResult.Rejected
                }
                UserSessionTable.insert {
                    it[tokenHash] = hashToken(nextRefreshToken)
                    it[UserSessionTable.familyId] = familyId
                    it[UserSessionTable.user] = userId
                    it[expiresAt] = now.plusSeconds(refreshTokenExpiry.inWholeSeconds).toEpochMilli()
                    it[createdAt] = now.toEpochMilli()
                    it[lastUsedAt] = now.toEpochMilli()
                }
                RotationResult.Success(AuthenticatedUser(userId.value, user[UserTable.role], familyId))
            }

        return when (result) {
            RotationResult.Rejected -> throw AuthenticationException()
            is RotationResult.Success -> result.identity.toTokenPair(nextRefreshToken)
        }
    }

    fun logout(identity: AuthenticatedUser) {
        tx {
            revokeFamily(identity.sessionFamilyId, clock.instant().toEpochMilli(), identity.id)
        }
    }

    fun revokeAllSessions(userId: Int) {
        tx { revokeAllSessions(userId, clock.instant().toEpochMilli()) }
    }

    fun disableUser(userId: Int) {
        val now = clock.instant().toEpochMilli()
        tx {
            UserTable.update({ UserTable.id eq userId }) {
                it[status] = UserStatus.DISABLED
                it[updatedAt] = now
            }
            revokeAllSessions(userId, now)
        }
    }

    fun verifyAccessIdentity(accessToken: String): AuthenticatedUser {
        val claimed = jwt.verifyAccessToken(accessToken)
        return revalidateAccessIdentity(claimed)
    }

    fun revalidateAccessIdentity(claimed: AuthenticatedUser): AuthenticatedUser {
        val now = clock.instant().toEpochMilli()
        return tx {
            val user = findEnabledUser(claimed.id) ?: throw InvalidAccessTokenException()
            val hasActiveFamily =
                UserSessionTable
                    .selectAll()
                    .where {
                        (UserSessionTable.user eq claimed.id) and
                            (UserSessionTable.familyId eq claimed.sessionFamilyId) and
                            UserSessionTable.revokedAt.isNull() and
                            (UserSessionTable.expiresAt greater now)
                    }.limit(1)
                    .any()
            if (!hasActiveFamily || user[UserTable.role] != claimed.role) {
                throw InvalidAccessTokenException()
            }
            claimed
        }
    }

    private fun AuthenticatedUser.toTokenPair(refreshToken: String) = TokenPair(jwt.createAccessToken(this), refreshToken, sessionFamilyId)

    private fun JdbcTransaction.findEnabledUser(userId: Int): ResultRow? =
        UserTable
            .selectAll()
            .where { (UserTable.id eq userId) and (UserTable.status eq UserStatus.ENABLED) }
            .singleOrNull()

    private fun JdbcTransaction.revokeFamily(
        familyId: String,
        now: Long,
        userId: Int? = null,
    ) {
        UserSessionTable.update({
            val familyCondition = (UserSessionTable.familyId eq familyId) and UserSessionTable.revokedAt.isNull()
            if (userId == null) familyCondition else familyCondition and (UserSessionTable.user eq userId)
        }) {
            it[revokedAt] = now
        }
    }

    private fun JdbcTransaction.revokeAllSessions(
        userId: Int,
        now: Long,
    ) {
        UserSessionTable.update({ (UserSessionTable.user eq userId) and UserSessionTable.revokedAt.isNull() }) {
            it[revokedAt] = now
        }
    }

    private fun ResultRow.toAccountRecord() =
        AccountRecord(
            this[UserTable.id].value,
            this[UserTable.normalizedUsername],
            this[UserTable.passwordHash],
            this[UserTable.role],
            this[UserTable.status],
        )

    private fun ResultRow.toSummary() =
        UserSummary(
            id = this[UserTable.id].value,
            username = this[UserTable.normalizedUsername],
            role = this[UserTable.role],
            status = this[UserTable.status],
            createdAt = this[UserTable.createdAt],
            updatedAt = this[UserTable.updatedAt],
        )

    private fun JdbcTransaction.requireAdministrator(userId: Int) {
        val administrator = findEnabledUser(userId)
        if (administrator?.get(UserTable.role) != UserRole.ADMIN) throw ForbiddenException()
    }

    private fun validateNewCredentials(
        username: String,
        password: CharArray,
    ): String {
        val normalized = normalizeUsernameBounded(username) ?: throw AccountValidationException()
        if (!USERNAME_PATTERN.matches(normalized)) throw AccountValidationException()
        validatePassword(password)
        return normalized
    }

    private fun validatePassword(password: CharArray) {
        val codePoints = Character.codePointCount(password, 0, password.size)
        if (codePoints !in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) throw AccountValidationException()
    }

    private fun validateLoginCredentials(
        username: String,
        password: CharArray,
    ): String {
        val normalizedUsername = normalizeUsernameBounded(username) ?: throw AuthenticationException()
        val passwordLength = Character.codePointCount(password, 0, password.size)
        if (passwordLength !in 1..MAX_PASSWORD_LENGTH) throw AuthenticationException()
        return normalizedUsername
    }

    private fun normalizeUsernameBounded(username: String): String? {
        var start = 0
        while (start < username.length && username[start].isWhitespace()) start++
        var end = username.length
        while (end > start && username[end - 1].isWhitespace()) end--
        if (start == end || codePointCountAtMost(username, start, end, MAX_USERNAME_LENGTH) > MAX_USERNAME_LENGTH) return null
        val normalized = username.substring(start, end).lowercase(Locale.ROOT)
        return normalized.takeIf {
            codePointCountAtMost(it, 0, it.length, MAX_USERNAME_LENGTH) in 1..MAX_USERNAME_LENGTH
        }
    }

    private fun codePointCountAtMost(
        value: String,
        start: Int,
        end: Int,
        maximum: Int,
    ): Int {
        var index = start
        var count = 0
        while (index < end && count <= maximum) {
            index += Character.charCount(Character.codePointAt(value, index))
            count++
        }
        return count
    }

    private fun generateRefreshToken(): String = generateOpaqueToken()

    private fun generateOpaqueToken(): String {
        val bytes = ByteArray(OPAQUE_TOKEN_BYTES).also(secureRandom::nextBytes)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun hashToken(token: String): ByteArray {
        val bytes = token.toByteArray(StandardCharsets.UTF_8)
        return try {
            MessageDigest.getInstance("SHA-256").digest(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T =
        if (database == null) transaction(statement = block) else transaction(database, statement = block)

    private data class AccountRecord(
        val id: Int,
        val normalizedUsername: String,
        val passwordHash: String,
        val role: UserRole,
        val status: UserStatus,
    )

    private sealed interface RotationResult {
        data object Rejected : RotationResult

        data class Success(
            val identity: AuthenticatedUser,
        ) : RotationResult
    }

    companion object {
        private const val BOOTSTRAP_GUARD_ID = 1
        private const val OPAQUE_TOKEN_BYTES = 32
        private const val MIN_PASSWORD_LENGTH = 6
        private const val MAX_PASSWORD_LENGTH = 256
        private const val MAX_USERNAME_LENGTH = 32
        private val OPAQUE_TOKEN_PATTERN = Regex("[A-Za-z0-9_-]{43}")
        private val USERNAME_PATTERN = Regex("[a-z0-9][a-z0-9._-]{2,31}")
        private val MIN_INVITATION_EXPIRY = 1.hours
        private val MAX_INVITATION_EXPIRY = 7.days
        private val MIN_RESET_EXPIRY = 15.minutes
        private val MAX_RESET_EXPIRY = 1.days
        private const val DUMMY_PASSWORD_HASH =
            "\$argon2id\$v=19\$m=65536,t=3,p=1\$eHh4eHh4eHh4eHh4eHh4eA\$" +
                "eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHg"

        fun normalizeUsername(username: String): String = username.trim().lowercase(Locale.ROOT)

        private fun isValidOpaqueToken(token: String): Boolean = OPAQUE_TOKEN_PATTERN.matches(token)
    }
}
