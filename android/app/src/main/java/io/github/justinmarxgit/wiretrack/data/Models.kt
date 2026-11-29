package io.github.justinmarxgit.wiretrack.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ServerStatus(
    val app: String = "",
    val version: String = "",
    @SerialName("api_version") val apiVersion: Int = 0,
    @SerialName("setup_complete") val setupComplete: Boolean = false,
)

@Serializable
data class Provider(val id: String, val name: String, val preset: String = "generic")

@Serializable
data class SignInOptions(
    val password: Boolean = true,
    @SerialName("password_admin_only") val passwordAdminOnly: Boolean = false,
    val providers: List<Provider> = emptyList(),
)

/** Either tokens, or a request for the two-step code. */
@Serializable
data class LoginResult(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    val restrictions: List<String> = emptyList(),
    @SerialName("mfa_required") val mfaRequired: Boolean = false,
    val challenge: String? = null,
)

@Serializable
data class NamedRef(val id: String, val name: String)

@Serializable
data class SsoLink(val provider: String, val email: String = "")

@Serializable
data class Me(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String = "",
    val email: String? = null,
    val role: NamedRef,
    @SerialName("is_global_admin") val isGlobalAdmin: Boolean = false,
    val permissions: List<String> = emptyList(),
    val restrictions: List<String> = emptyList(),
    @SerialName("has_password") val hasPassword: Boolean = true,
    @SerialName("totp_enabled") val totpEnabled: Boolean = false,
    @SerialName("recovery_codes_left") val recoveryCodesLeft: Int = 0,
    val sso: List<SsoLink> = emptyList(),
    @SerialName("device_id") val deviceId: String = "",
) {
    fun can(permission: String) = permission in permissions
    val name get() = displayName.ifBlank { username }
}

@Serializable
data class TotpSetup(val secret: String, val uri: String)

@Serializable
data class RecoveryCodes(
    @SerialName("recovery_codes") val codes: List<String>,
    val restrictions: List<String> = emptyList(),
)

@Serializable
data class Restrictions(val restrictions: List<String> = emptyList())

@Serializable
data class DeviceInfo(
    val id: String,
    val name: String,
    val platform: String = "",
    val method: String = "",
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("last_ip") val lastIp: String = "",
    val current: Boolean = false,
)

@Serializable
data class UserInfo(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String = "",
    val email: String? = null,
    val role: NamedRef,
    @SerialName("is_global_admin") val isGlobalAdmin: Boolean = false,
    val disabled: Boolean = false,
    @SerialName("totp_enabled") val totpEnabled: Boolean = false,
    @SerialName("has_password") val hasPassword: Boolean = true,
    val locked: Boolean = false,
    @SerialName("last_login_at") val lastLoginAt: String? = null,
    @SerialName("temporary_password") val temporaryPassword: String? = null,
) {
    val name get() = displayName.ifBlank { username }
}

@Serializable
data class RoleInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val permissions: List<String> = emptyList(),
    @SerialName("require_2fa") val require2fa: Boolean = false,
    val builtin: Boolean = false,
    val users: Int = 0,
)

@Serializable
data class TempPassword(@SerialName("temporary_password") val temporaryPassword: String)
