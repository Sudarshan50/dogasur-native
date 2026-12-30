package com.anonymous.bleunlock.data.auth

import com.anonymous.bleunlock.domain.interfaces.AuthGateway
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.AuthRejected
import com.anonymous.bleunlock.domain.models.AuthSnapshot
import com.anonymous.bleunlock.domain.models.AuthUnavailable
import com.anonymous.bleunlock.domain.models.NewAccountInput
import com.anonymous.bleunlock.domain.models.PublicAccount
import com.anonymous.bleunlock.domain.models.Role
import com.anonymous.bleunlock.domain.models.Session
import java.time.Instant
import org.json.JSONObject

/** Talks to the Dogasur auth API. */
class ApiAuthGateway(
    private val api: AuthApiClient,
    private val tokens: TokenStore,
    private val logger: Logger,
) : AuthGateway {

    override suspend fun restore(): AuthSnapshot {
        val stored = tokens.read()
        if (stored == null || isExpired(stored.expiresAt)) {
            if (stored != null) tokens.clear()
            return signedOut()
        }
        try {
            return api.send("GET", "/v1/auth/session", null, ::decodeSnapshot, stored.token)
        } catch (error: AuthRejected) {
            tokens.clear()
            throw error
        }
    }

    override suspend fun signIn(id: String, password: String): AuthSnapshot {
        val body = JSONObject().put("id", id).put("password", password)
        val snapshot = api.send("POST", "/v1/auth/sign-in", body, ::decodeIssued)
        logger.info("auth: signed in")
        return snapshot
    }

    override suspend fun signUp(input: NewAccountInput): AuthSnapshot {
        val body = JSONObject().put("id", input.id).put("name", input.name).put("password", input.password)
        val snapshot = api.send("POST", "/v1/auth/sign-up", body, ::decodeIssued)
        logger.info("auth: account created")
        return snapshot
    }

    override suspend fun setSignupsOpen(open: Boolean): AuthSnapshot =
        api.authorized("POST", "/v1/admin/signups", JSONObject().put("open", open), ::decodeSnapshot)

    override suspend fun setBanned(id: String, banned: Boolean): AuthSnapshot =
        api.authorized("POST", "/v1/admin/ban", JSONObject().put("id", id).put("banned", banned), ::decodeSnapshot)

    override suspend fun deleteAccount(id: String): AuthSnapshot =
        api.authorized("POST", "/v1/admin/delete", JSONObject().put("id", id), ::decodeSnapshot)

    override suspend fun signOut(): AuthSnapshot {
        val stored = tokens.read()
        tokens.clear()
        if (stored != null) {
            try {
                api.send("POST", "/v1/auth/sign-out", null, { }, stored.token)
            } catch (error: Exception) {
                if (error !is AuthRejected && error !is AuthUnavailable) throw error
            }
        }
        logger.info("auth: signed out")
        return try {
            signedOut()
        } catch (_: Exception) {
            AuthSnapshot(session = null, signupsOpen = false, accounts = emptyList())
        }
    }

    private suspend fun signedOut(): AuthSnapshot {
        val config = api.send("GET", "/v1/auth/config", null, { json -> json?.optBoolean("signupsOpen", false) ?: false })
        return AuthSnapshot(session = null, signupsOpen = config, accounts = emptyList())
    }

    private suspend fun decodeIssued(json: JSONObject?): AuthSnapshot {
        requireNotNull(json) { "sign-in response was empty" }
        val token = json.getString("token")
        val expiresAt = json.getString("expiresAt")
        tokens.write(StoredToken(token, expiresAt))
        return decodeSnapshot(json.getJSONObject("snapshot"))
    }

    private fun isExpired(expiresAt: String): Boolean =
        try {
            Instant.parse(expiresAt).toEpochMilli() <= System.currentTimeMillis()
        } catch (_: Exception) {
            true
        }
}

fun decodeSnapshot(json: JSONObject?): AuthSnapshot {
    if (json == null) return AuthSnapshot(session = null, signupsOpen = false, accounts = emptyList())
    val sessionJson = json.optJSONObject("session")
    val session = if (sessionJson == null || sessionJson === JSONObject.NULL) {
        null
    } else {
        Session(
            id = sessionJson.getString("id"),
            name = sessionJson.getString("name"),
            role = Role.fromJson(sessionJson.optString("role")),
        )
    }
    val accountsJson = json.optJSONArray("accounts")
    val accounts = buildList {
        if (accountsJson != null) {
            for (i in 0 until accountsJson.length()) {
                val account = accountsJson.getJSONObject(i)
                add(
                    PublicAccount(
                        id = account.getString("id"),
                        name = account.getString("name"),
                        role = Role.fromJson(account.optString("role")),
                        banned = account.optBoolean("banned", false),
                    ),
                )
            }
        }
    }
    return AuthSnapshot(session, json.optBoolean("signupsOpen", false), accounts)
}
