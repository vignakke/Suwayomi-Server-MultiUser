package suwayomi.tachidesk.server.user

import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.websocket.WsConnectContext
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.JavalinSetup.getAttribute
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.user.model.table.UserRole
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.nio.charset.StandardCharsets
import java.util.Base64

sealed class UserType {
    class Admin(
        val id: Int,
    ) : UserType()

    class Authenticated(
        val user: AuthenticatedUser,
    ) : UserType()

    data object Visitor : UserType()
}

fun UserType.requireUser(): Int =
    when (this) {
        is UserType.Admin -> id
        is UserType.Authenticated -> user.id
        UserType.Visitor -> throw UnauthorizedException()
    }

fun UserType.requireAuthenticatedUser(): AuthenticatedUser =
    when (this) {
        is UserType.Admin -> AuthenticatedUser(id, UserRole.ADMIN, "legacy-admin")
        is UserType.Authenticated -> user
        UserType.Visitor -> throw UnauthorizedException()
    }

fun UserType.requireAdmin(): Int =
    when (this) {
        is UserType.Admin -> id
        is UserType.Authenticated if user.role == UserRole.ADMIN -> user.id
        is UserType.Authenticated -> throw ForbiddenException()
        UserType.Visitor -> throw UnauthorizedException()
    }

fun UserType.requireUserWithBasicFallback(ctx: Context): Int =
    when (this) {
        is UserType.Admin -> {
            id
        }

        is UserType.Authenticated -> {
            user.id
        }

        UserType.Visitor if ctx.getAttribute(Attribute.TachideskBasic) -> {
            1
        }

        UserType.Visitor -> {
            ctx.header("WWW-Authenticate", "Basic")
            throw UnauthorizedException()
        }
    }

fun getUserFromToken(
    token: String?,
    identityService: IdentityService = Injekt.get(),
    authMode: AuthMode = serverConfig.authMode.value,
): UserType {
    if (authMode == AuthMode.NONE) {
        return UserType.Admin(1)
    }
    if (authMode != AuthMode.UI_LOGIN) {
        return UserType.Visitor
    }

    if (token.isNullOrBlank()) {
        return UserType.Visitor
    }

    return try {
        UserType.Authenticated(identityService.verifyAccessIdentity(token))
    } catch (_: InvalidAccessTokenException) {
        UserType.Visitor
    }
}

fun getUserFromContext(
    ctx: Context,
    authMode: AuthMode = serverConfig.authMode.value,
    legacyUsername: String = serverConfig.authUsername.value,
    legacyPassword: String = serverConfig.authPassword.value,
    identityService: IdentityService? = null,
): UserType {
    fun basicCredentialsValid(): Boolean {
        val credentials = ctx.basicAuthCredentials() ?: return false
        return credentials.username == legacyUsername && credentials.password == legacyPassword
    }

    fun cookieValid(): Boolean {
        val username = ctx.sessionAttribute<String>("logged-in") ?: return false
        return username == legacyUsername
    }

    return when (authMode) {
        AuthMode.NONE -> {
            UserType.Admin(1)
        }

        AuthMode.BASIC_AUTH -> {
            if (basicCredentialsValid()) UserType.Admin(1) else UserType.Visitor
        }

        AuthMode.SIMPLE_LOGIN -> {
            if (cookieValid()) UserType.Admin(1) else UserType.Visitor
        }

        AuthMode.UI_LOGIN -> {
            val token = bearerToken(ctx.header(Header.AUTHORIZATION)) ?: ctx.cookie("suwayomi-server-token")

            getUserFromToken(token, identityService ?: Injekt.get(), authMode)
        }
    }
}

fun getUserFromWsContext(
    ctx: WsConnectContext,
    authMode: AuthMode = serverConfig.authMode.value,
    legacyUsername: String = serverConfig.authUsername.value,
    legacyPassword: String = serverConfig.authPassword.value,
    identityService: IdentityService? = null,
): UserType {
    fun cookieValid(): Boolean {
        val username = ctx.sessionAttribute<String>("logged-in") ?: return false
        return username == legacyUsername
    }

    fun basicCredentialsValid(): Boolean {
        val authorization = ctx.header(Header.AUTHORIZATION) ?: return false
        if (!authorization.startsWith("Basic ", ignoreCase = true)) return false
        val decoded =
            try {
                String(Base64.getDecoder().decode(authorization.substringAfter(' ')), StandardCharsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return false
            }
        val separator = decoded.indexOf(':')
        if (separator < 0) return false
        return decoded.substring(0, separator) == legacyUsername && decoded.substring(separator + 1) == legacyPassword
    }

    return when (authMode) {
        AuthMode.NONE -> {
            UserType.Admin(1)
        }

        AuthMode.BASIC_AUTH -> {
            if (basicCredentialsValid()) UserType.Admin(1) else UserType.Visitor
        }

        AuthMode.SIMPLE_LOGIN -> {
            if (cookieValid()) UserType.Admin(1) else UserType.Visitor
        }

        AuthMode.UI_LOGIN -> {
            val token = bearerToken(ctx.header(Header.AUTHORIZATION)) ?: ctx.cookie("suwayomi-server-token")

            getUserFromToken(token, identityService ?: Injekt.get(), authMode)
        }
    }
}

class UnauthorizedException : IllegalStateException("Unauthorized")

class ForbiddenException : IllegalStateException("Forbidden")

internal fun bearerToken(authorization: String?): String? =
    authorization
        ?.takeIf { it.startsWith("Bearer ") }
        ?.removePrefix("Bearer ")
        ?.takeIf(String::isNotBlank)
