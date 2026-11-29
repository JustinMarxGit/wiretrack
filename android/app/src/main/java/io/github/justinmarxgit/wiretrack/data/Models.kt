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

// Work ------------------------------------------------------------------------------------------

@Serializable
data class Ref(val id: String, val name: String)

@Serializable
data class StatusDef(val key: String, val label: String, val closed: Boolean = false)

@Serializable
data class Meta(val statuses: List<StatusDef> = emptyList(), val priorities: List<String> = emptyList())

@Serializable
data class Person(val id: String, val name: String, val username: String = "")

@Serializable
data class Site(
    val id: String,
    val name: String,
    val address: String = "",
    @SerialName("customer_name") val customerName: String = "",
    @SerialName("customer_phone") val customerPhone: String = "",
    val notes: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("radius_m") val radiusM: Int = 100,
    val archived: Boolean = false,
    @SerialName("tickets_open") val ticketsOpen: Int = 0,
)

@Serializable
data class Note(
    val id: String,
    val author: String = "",
    @SerialName("author_id") val authorId: String? = null,
    val body: String,
    val visibility: String = "internal",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("edited_at") val editedAt: String? = null,
)

@Serializable
data class MediaItem(
    val id: String,
    val kind: String,
    @SerialName("content_type") val contentType: String = "",
    val size: Long = 0,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("duration_ms") val durationMs: Int? = null,
    val caption: String = "",
    @SerialName("has_thumb") val hasThumb: Boolean = false,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class Ticket(
    val id: String,
    val number: String,
    val title: String,
    val description: String = "",
    val status: String = "open",
    val priority: String = "normal",
    val site: Ref? = null,
    val assignee: Ref? = null,
    @SerialName("created_by") val createdBy: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("closed_at") val closedAt: String? = null,
    val notes: Int = 0,
    val media: Int = 0,
    @SerialName("notes_list") val notesList: List<Note> = emptyList(),
    @SerialName("media_list") val mediaList: List<MediaItem> = emptyList(),
)

// Server updates --------------------------------------------------------------------------------

@Serializable
data class LatestRelease(val tag: String = "", val name: String = "", val notes: String = "", val url: String = "")

@Serializable
data class UpdateProgress(val state: String = "", val step: String = "", val message: String = "",
                          val from: String = "", val to: String = "", val at: Long = 0)

@Serializable
data class StoragePlace(val path: String = "", val kind: String = "local", val source: String = "",
                        val connected: Boolean? = null, val writable: Boolean = false, val free: Long? = null,
                        val total: Long? = null, val last: String? = null)

@Serializable
data class StorageStatus(val media: StoragePlace, val backups: StoragePlace, val warnings: List<String> = emptyList())

@Serializable
data class ServerUpdate(
    val version: String,
    val checking: Boolean = false,
    val latest: LatestRelease? = null,
    @SerialName("update_available") val updateAvailable: Boolean = false,
    val requested: Boolean = false,
    val progress: UpdateProgress? = null,
    @SerialName("can_update") val canUpdate: Boolean = false,
)
