package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.DeviceInfo
import io.github.justinmarxgit.wiretrack.data.Me
import io.github.justinmarxgit.wiretrack.data.RoleInfo
import io.github.justinmarxgit.wiretrack.data.UserInfo
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** "2026-11-29T14:03:11+02:00" → "2026-11-29 14:03" */
private val SHORT_TIME = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** A server timestamp in the phone's own time zone (the server may send UTC or its local offset) */
/** The same way the desktop writes it: 5 min ago, 08:30, Yesterday 16:10, Mon 21 Dec. */
fun ago(iso: String, now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()): String {
    val at = runCatching { java.time.OffsetDateTime.parse(iso).atZoneSameInstant(now.zone) }.getOrNull() ?: return shortTime(iso)
    val minutes = java.time.Duration.between(at, now).toMinutes()
    val clock = at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    val day = at.toLocalDate()
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        day == now.toLocalDate() -> clock
        day == now.toLocalDate().minusDays(1) -> "Yesterday $clock"
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern(if (day.year == now.year) "EEE d MMM" else "d MMM yyyy", java.util.Locale.getDefault()))
    }
}

fun shortTime(iso: String?): String {
    if (iso == null) return "never"
    return runCatching {
        java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(SHORT_TIME)
    }.getOrElse { iso.replace('T', ' ').take(16) }
}

@Composable
fun DevicesScreen(app: WireTrackApp, onBack: () -> Unit) {
    var devices by remember { mutableStateOf<List<DeviceInfo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) {
        try { devices = app.api.devices() } catch (e: Exception) { error = e.friendly() }
    }
    Page("Signed-in devices", onBack = onBack) {
        Muted("Sign out anything you don't recognise. It has to sign in again to get back in.")
        ErrorBox(error)
        val list = devices ?: return@Page Loading()
        Column { list.forEach { d ->
            ListItem(
                headlineContent = { Text(d.name + if (d.current) " (this phone)" else "") },
                supportingContent = { Text("Last used ${shortTime(d.lastSeenAt)} · ${d.lastIp} · ${d.method}") },
                leadingContent = { Icon(if (d.platform == "android") Icons.Outlined.PhoneAndroid else Icons.Outlined.Public, null) },
                trailingContent = {
                    if (!d.current) TextButton(onClick = {
                        scope.launch {
                            try { app.api.signOutDevice(d.id); reload++ } catch (e: Exception) { error = e.friendly() }
                        }
                    }) { Text("Sign out") }
                },
            )
        } }
    }
}

@Composable
fun UsersScreen(app: WireTrackApp, open: (Sub) -> Unit, onBack: () -> Unit) {
    var users by remember { mutableStateOf<List<UserInfo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { users = app.api.users() } catch (e: Exception) { error = e.friendly() }
    }
    Page("Users", onBack = onBack) {
        ErrorBox(error)
        BigButton("New user", { open(Sub.NewUser) })
        val list = users ?: return@Page Loading()
        Column { list.forEach { u ->
            val badges = listOfNotNull(
                u.role.name,
                "global admin".takeIf { u.isGlobalAdmin },
                "disabled".takeIf { u.disabled },
                "locked".takeIf { u.locked },
                "2FA".takeIf { u.totpEnabled },
                "SSO only".takeIf { !u.hasPassword },
            )
            ListItem(
                headlineContent = { Text(u.name) },
                supportingContent = { Text("@${u.username} · " + badges.joinToString(" · ")) },
                modifier = Modifier.clickable { open(Sub.User(u.id)) },
            )
        } }
    }
}

@Composable
private fun RolePicker(roles: List<RoleInfo>, selected: String?, onSelect: (String) -> Unit) {
    roles.forEach { r ->
        Row(
            Modifier.fillMaxWidth().selectable(selected = r.id == selected, onClick = { onSelect(r.id) }).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = r.id == selected, onClick = { onSelect(r.id) })
            androidx.compose.foundation.layout.Column {
                Text(r.name, style = MaterialTheme.typography.bodyLarge)
                if (r.description.isNotBlank()) Muted(r.description)
            }
        }
    }
}

@Composable
private fun TempPasswordDialog(username: String, password: String, onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(properties = keepOpen, 
        onDismissRequest = {},
        title = { Text("Temporary password") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Give this to $username. They pick their own password the first time they sign in.")
                SelectionContainer {
                    Text(password, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(top = 16.dp))
                }
            }
        },
        confirmButton = { MainButton(onClick = onClose) { Text("Done") } },
        dismissButton = { TextButton(onClick = { copy(context, "Temporary password", password) }) { Text("Copy") } },
    )
}

@Composable
fun NewUserScreen(app: WireTrackApp, onBack: () -> Unit) {
    var roles by remember { mutableStateOf<List<RoleInfo>>(emptyList()) }
    var username by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var roleId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<UserInfo?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        try {
            roles = app.api.roles()
            roleId = roles.firstOrNull { it.name == "Technician" }?.id ?: roles.firstOrNull()?.id
        } catch (e: Exception) { error = e.friendly() }
    }
    created?.let { u ->
        TempPasswordDialog(u.username, u.temporaryPassword ?: "", onClose = onBack)
    }
    Page("New user", onBack = onBack) {
        Field(username, { username = it.lowercase().trim(); error = null }, "Username",
            supporting = "Lowercase letters, digits, dots and dashes")
        Field(name, { name = it }, "Name")
        Field(email, { email = it.trim() }, "Email (optional)", keyboard = KeyboardType.Email,
            supporting = "Single sign-on links accounts by verified email")
        Text("Role", style = MaterialTheme.typography.titleMedium)
        RolePicker(roles, roleId) { roleId = it }
        ErrorBox(error)
        BigButton("Create user", {
            busy = true; error = null
            scope.launch {
                try { created = app.api.createUser(username, name, email, roleId!!) }
                catch (e: Exception) { error = e.friendly() }
                finally { busy = false }
            }
        }, busy = busy, enabled = username.length >= 3 && roleId != null)
    }
}

@Composable
fun UserScreen(app: WireTrackApp, id: String, me: Me?, onBack: () -> Unit) {
    var user by remember { mutableStateOf<UserInfo?>(null) }
    var roles by remember { mutableStateOf<List<RoleInfo>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var temp by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) {
        try {
            user = app.api.users().firstOrNull { it.id == id }
            roles = app.api.roles()
        } catch (e: Exception) { error = e.friendly() }
    }
    fun change(body: kotlinx.serialization.json.JsonObject) {
        error = null
        scope.launch {
            try { user = app.api.updateUser(id, body) } catch (e: Exception) { error = e.friendly() }
        }
    }
    temp?.let { TempPasswordDialog(user?.username ?: "", it) { temp = null } }
    val u = user
    Page(u?.name ?: "User", onBack = onBack) {
        ErrorBox(error)
        if (u == null) return@Page Loading()
        Muted("@${u.username}${u.email?.let { " · $it" } ?: ""} · last signed in ${shortTime(u.lastLoginAt)}")
        val isMe = me?.id == u.id
        if (u.isGlobalAdmin) NoteBox("The global admin always has every permission and can't be disabled.")
        if (!u.isGlobalAdmin && !isMe) {
            Text("Role", style = MaterialTheme.typography.titleMedium)
            RolePicker(roles, u.role.id) { change(buildJsonObject { put("role_id", it) }) }
            ListItem(
                headlineContent = { Text("Account enabled") },
                supportingContent = { Text(if (u.disabled) "Can't sign in; signed out everywhere" else "Can sign in") },
                trailingContent = { Switch(checked = !u.disabled, onCheckedChange = { change(buildJsonObject { put("disabled", !it) }) }) },
            )
        }
        if (u.locked) SecondButton("Unlock (too many wrong passwords)", { change(buildJsonObject { put("unlock", true) }) })
        if (!isMe && (!u.isGlobalAdmin || me?.isGlobalAdmin == true)) {
            SecondButton("Reset password", {
                scope.launch {
                    try { temp = app.api.resetPassword(u.id).temporaryPassword } catch (e: Exception) { error = e.friendly() }
                }
            })
        }
    }
}
