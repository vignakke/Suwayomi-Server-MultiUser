package suwayomi.tachidesk.global.impl.util

import android.app.Application
import android.content.Context
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import io.github.oshai.kotlinlogging.KotlinLogging
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.InvalidAccessTokenException
import suwayomi.tachidesk.server.user.model.table.UserRole
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

object Jwt {
    private val preferenceStore by lazy {
        Injekt.get<Application>().getSharedPreferences("jwt", Context.MODE_PRIVATE)
    }
    private val logger = KotlinLogging.logger {}

    private const val ALGORITHM = "HmacSHA256"
    private val accessTokenExpiry get() = serverConfig.jwtTokenExpiry.value
    private const val ISSUER = "suwayomi-server"
    private val AUDIENCE get() = serverConfig.jwtAudience.value

    private const val PREF_KEY = "jwt_key"

    @OptIn(ExperimentalEncodingApi::class)
    fun generateSecret(): String {
        val byteString = preferenceStore.getString(PREF_KEY, "")
        val decodedKeyBytes =
            try {
                Base64.Default.decode(byteString)
            } catch (e: IllegalArgumentException) {
                logger.warn(e) { "Invalid key specified, regenerating" }
                null
            }

        val keyBytes =
            if (decodedKeyBytes?.size == 32) {
                decodedKeyBytes
            } else {
                val k = ByteArray(32)
                SecureRandom().nextBytes(k)
                preferenceStore.edit().putString(PREF_KEY, Base64.Default.encode(k)).apply()
                k
            }

        val secretKey = SecretKeySpec(keyBytes, ALGORITHM)

        return Base64.encode(secretKey.encoded)
    }

    class AccessTokenCodec(
        secret: String,
        private val audience: String,
        private val accessTokenExpiry: Duration,
        private val clock: Clock = Clock.systemUTC(),
    ) {
        private val algorithm = Algorithm.HMAC256(secret)
        private val verifier =
            (
                JWT
                    .require(algorithm)
                    .withIssuer(ISSUER)
                    .withAudience(audience)
                    .withClaimPresence("sub")
                    .withClaimPresence("exp")
                    .withClaimPresence("iat")
                    .withClaim(TOKEN_TYPE_CLAIM, ACCESS_TOKEN_TYPE)
                    .withClaimPresence("role")
                    .withClaimPresence(SESSION_FAMILY_CLAIM) as JWTVerifier.BaseVerification
            ).build(clock)

        fun createAccessToken(identity: AuthenticatedUser): String {
            val issuedAt = clock.instant()
            return JWT
                .create()
                .withIssuer(ISSUER)
                .withSubject(identity.id.toString())
                .withAudience(audience)
                .withClaim("role", identity.role.name)
                .withClaim(SESSION_FAMILY_CLAIM, identity.sessionFamilyId)
                .withClaim(TOKEN_TYPE_CLAIM, ACCESS_TOKEN_TYPE)
                .withIssuedAt(issuedAt)
                .withExpiresAt(issuedAt.plusSeconds(accessTokenExpiry.inWholeSeconds))
                .sign(algorithm)
        }

        fun verifyAccessToken(token: String): AuthenticatedUser =
            try {
                val decoded = verifier.verify(token)
                val userId = decoded.subject.toInt().also { require(it > 0) }
                val role = UserRole.valueOf(decoded.getClaim("role").asString())
                val familyId = decoded.getClaim(SESSION_FAMILY_CLAIM).asString()
                UUID.fromString(familyId)
                AuthenticatedUser(userId, role, familyId)
            } catch (_: RuntimeException) {
                throw InvalidAccessTokenException()
            }
    }

    fun configuredAccessTokenCodec(): AccessTokenCodec = AccessTokenCodec(generateSecret(), AUDIENCE, accessTokenExpiry)

    private const val TOKEN_TYPE_CLAIM = "token_type"
    private const val ACCESS_TOKEN_TYPE = "access"
    private const val SESSION_FAMILY_CLAIM = "session_family_id"
}
