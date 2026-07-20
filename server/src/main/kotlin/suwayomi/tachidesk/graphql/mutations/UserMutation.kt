@file:Suppress("RedundantNullableReturnType", "unused")

package suwayomi.tachidesk.graphql.mutations

import graphql.schema.DataFetchingEnvironment
import suwayomi.tachidesk.graphql.server.ClientSafeGraphQLException
import suwayomi.tachidesk.graphql.server.getAttribute
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.AccountOperationException
import suwayomi.tachidesk.server.user.AccountValidationException
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.AuthenticationException
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.OneTimeTokenException
import suwayomi.tachidesk.server.user.RegistrationException
import suwayomi.tachidesk.server.user.UnauthorizedException
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.requireAdmin
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.hours

class UserMutation(
    private val identityService: IdentityService = Injekt.get(),
) {
    data class LoginInput(
        val clientMutationId: String? = null,
        val username: String,
        val password: String,
    )

    data class LoginPayload(
        val clientMutationId: String?,
        val accessToken: String,
        val refreshToken: String,
    )

    fun login(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: LoginInput,
    ): LoginPayload {
        if (dataFetchingEnvironment.getAttribute(Attribute.TachideskUser) !is UserType.Visitor) {
            throw AuthenticationException()
        }
        val password = input.password.toCharArray()
        return try {
            val tokens = identityService.login(input.username, password)
            LoginPayload(
                clientMutationId = input.clientMutationId,
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken,
            )
        } finally {
            password.fill('\u0000')
        }
    }

    data class RefreshTokenInput(
        val clientMutationId: String? = null,
        val refreshToken: String,
    )

    data class RefreshTokenPayload(
        val clientMutationId: String?,
        val accessToken: String,
        val refreshToken: String,
    )

    fun refreshToken(input: RefreshTokenInput): RefreshTokenPayload {
        val tokens = identityService.rotateRefreshToken(input.refreshToken)

        return RefreshTokenPayload(
            clientMutationId = input.clientMutationId,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
        )
    }

    data class RegisterInput(
        val clientMutationId: String? = null,
        val invitationToken: String,
        val username: String,
        val password: String,
    )

    data class RegisterPayload(
        val clientMutationId: String?,
        val accessToken: String,
        val refreshToken: String,
    )

    fun register(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: RegisterInput,
    ): RegisterPayload {
        if (dataFetchingEnvironment.getAttribute(Attribute.TachideskUser) !is UserType.Visitor) throw AuthenticationException()
        val password = input.password.toCharArray()
        return try {
            clientSafe {
                val tokens = identityService.register(input.invitationToken, input.username, password)
                RegisterPayload(input.clientMutationId, tokens.accessToken, tokens.refreshToken)
            }
        } finally {
            password.fill('\u0000')
        }
    }

    data class CreateInvitationInput(
        val clientMutationId: String? = null,
        val expiresInHours: Int? = null,
    )

    data class CreateInvitationPayload(
        val clientMutationId: String?,
        val id: Int,
        val token: String,
        val expiresAt: Long,
    )

    fun createInvitation(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: CreateInvitationInput,
    ): CreateInvitationPayload {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return clientSafe {
            val invitation = identityService.createInvitation(administratorId, (input.expiresInHours ?: 24).hours)
            CreateInvitationPayload(input.clientMutationId, invitation.id, invitation.token, invitation.expiresAt)
        }
    }

    data class RevokeInvitationInput(
        val invitationId: Int,
    )

    fun revokeInvitation(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: RevokeInvitationInput,
    ): Boolean {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        identityService.revokeInvitation(administratorId, input.invitationId)
        return true
    }

    fun logout(dataFetchingEnvironment: DataFetchingEnvironment): Boolean {
        val identity = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).authenticatedIdentity()
        identityService.logout(identity)
        return true
    }

    data class TargetUserInput(
        val userId: Int,
    )

    fun revokeUserSessions(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: TargetUserInput,
    ): Boolean {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return clientSafe {
            identityService.revokeUserSessions(administratorId, input.userId)
            true
        }
    }

    fun deleteUser(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: TargetUserInput,
    ): Boolean {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return clientSafe {
            identityService.deleteUser(administratorId, input.userId)
            true
        }
    }

    data class SetUserEnabledInput(
        val userId: Int,
        val enabled: Boolean,
    )

    fun setUserEnabled(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: SetUserEnabledInput,
    ): Boolean {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return clientSafe {
            identityService.setUserEnabled(administratorId, input.userId, input.enabled)
            true
        }
    }

    data class CreatePasswordResetInput(
        val clientMutationId: String? = null,
        val userId: Int,
        val expiresInHours: Int? = null,
    )

    data class CreatePasswordResetPayload(
        val clientMutationId: String?,
        val id: Int,
        val token: String,
        val expiresAt: Long,
    )

    fun createPasswordReset(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: CreatePasswordResetInput,
    ): CreatePasswordResetPayload {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return clientSafe {
            val reset = identityService.createPasswordReset(administratorId, input.userId, (input.expiresInHours ?: 1).hours)
            CreatePasswordResetPayload(input.clientMutationId, reset.id, reset.token, reset.expiresAt)
        }
    }

    data class ResetPasswordInput(
        val clientMutationId: String? = null,
        val resetToken: String,
        val password: String,
    )

    data class ResetPasswordPayload(
        val clientMutationId: String?,
        val success: Boolean,
    )

    fun resetPassword(input: ResetPasswordInput): ResetPasswordPayload {
        val password = input.password.toCharArray()
        return try {
            clientSafe {
                identityService.resetPassword(input.resetToken, password)
                ResetPasswordPayload(input.clientMutationId, true)
            }
        } finally {
            password.fill('\u0000')
        }
    }

    private fun UserType.authenticatedIdentity(): AuthenticatedUser =
        when (this) {
            is UserType.Authenticated -> user
            else -> throw UnauthorizedException()
        }

    private fun <T> clientSafe(block: () -> T): T =
        try {
            block()
        } catch (_: RegistrationException) {
            throw ClientSafeGraphQLException("Registration failed")
        } catch (_: OneTimeTokenException) {
            throw ClientSafeGraphQLException("Invalid or expired token")
        } catch (_: AccountValidationException) {
            throw ClientSafeGraphQLException("Invalid account details")
        } catch (_: AccountOperationException) {
            throw ClientSafeGraphQLException("Account operation not allowed")
        }
}
