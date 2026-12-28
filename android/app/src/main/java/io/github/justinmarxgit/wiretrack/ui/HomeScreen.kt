package io.github.justinmarxgit.wiretrack.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.MoveToInbox
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.BuildConfig
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Me
import io.github.justinmarxgit.wiretrack.data.friendly
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Screens opened on top of the tabs. */
@Serializable
sealed interface Sub {
    @Serializable data object Password : Sub
    @Serializable data object TwoFactor : Sub
    @Serializable data object Devices : Sub
    @Serializable data object Users : Sub
    @Serializable data object NewUser : Sub
    @Serializable data class User(val id: String) : Sub
    @Serializable data class Ticket(val id: String) : Sub
    @Serializable data class NewTicket(val site: io.github.justinmarxgit.wiretrack.data.Site?) : Sub
    @Serializable data class Site(val id: String?) : Sub
    /** A photo or video; ticketId/itemId: what it belongs to (drawing on it saves a new photo there) */
    @Serializable data class Media(val id: String, val kind: String, val number: String, val rev: Long = 0,
                     val ticketId: String? = null, val itemId: String? = null,
                     /** Everything next to it, to swipe through */
                     val group: List<io.github.justinmarxgit.wiretrack.data.MediaItem> = emptyList()) : Sub
    @Serializable data class Draw(val mediaId: String, val rev: Long, val number: String, val ticketId: String?, val itemId: String?) : Sub
    @Serializable data object AppUpdate : Sub
    @Serializable data object Server : Sub
    @Serializable data class SharedPlace(val text: String) : Sub
    @Serializable data class Item(val id: String) : Sub
    @Serializable data class EditItem(val id: String?) : Sub
    @Serializable data class Config(val itemId: String, val name: String) : Sub
    @Serializable data object Templates : Sub
    /** attachTo: an item the new template is started on once saved */
    @Serializable data class Template(val id: String?, val attachTo: String?) : Sub
    @Serializable data class TryTemplate(val name: String, val blocks: String) : Sub
    @Serializable data class Run(val id: String) : Sub
    /** url: a PDF the server makes on request (a job report) instead of a stored document */
    @Serializable data class Pdf(val id: String, val title: String, val url: String? = null) : Sub
    @Serializable data object Inbox : Sub
    @Serializable data object Notifications : Sub
    @Serializable data object Queues : Sub
    @Serializable data object Workflow : Sub
    @Serializable data object PlanSettings : Sub
    @Serializable data class JobCard(val ticketId: String, val number: String) : Sub
    @Serializable data object Statuses : Sub
    @Serializable data object TicketTemplates : Sub
    @Serializable data object Recurring : Sub
    @Serializable data object ReportDetails : Sub
    @Serializable data object TimeOnSite : Sub
    @Serializable data object Reports : Sub
    @Serializable data object Look : Sub
    @Serializable data object Offline : Sub
}

/** The open screens as text, so they're back after Android closed the app in the background (the camera does that). */
private val StackSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateList<Sub>, String>(
    save = { list -> runCatching { Json.encodeToString(list.toList()) }.getOrNull()?.takeIf { it.length < 100_000 } },
    restore = { text -> mutableStateListOf<Sub>().apply { runCatching { addAll(Json.decodeFromString<List<Sub>>(text)) } } })

private enum class Tab(val key: String, val label: String, val icon: ImageVector) {
    Tickets("tickets", "Tickets", Icons.Outlined.ConfirmationNumber),
    Inventory("inventory", "Inventory", Icons.Outlined.Inventory2),
    Sites("sites", "Sites", Icons.Outlined.LocationOn),
    Plan("plan", "Plan", Icons.AutoMirrored.Outlined.EventNote),
    Time("time", "Time", Icons.Outlined.AccessTime),
    More("more", "More", Icons.Outlined.MoreHoriz),
}

@Composable
fun HomeScreen(app: WireTrackApp) {
    val look by app.looks.look.collectAsState()
    // The person's tabs, in their order (More always stays so settings can be reached)
    val tabs = (look.tabs.mapNotNull { k -> Tab.entries.firstOrNull { it.key == k } } + Tab.More).distinct()
    var tab by rememberSaveable { mutableStateOf(tabs.first()) }
    if (tab !in tabs) tab = tabs.first()
    val stack = rememberSaveable(saver = StackSaver) { mutableStateListOf<Sub>() }
    var me by remember { mutableStateOf<Me?>(null) }
    var meError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refresh) {
        try { me = app.api.me(); meError = null } catch (e: Exception) { meError = e.friendly() }
    }
    // Once signed in: the person's look, offline copy kept fresh, and where the phone is
    LaunchedEffect(Unit) {
        app.looks.refresh()
        app.tracker.checkOnce()
        app.tracker.resume()
    }
    // Only while the app is on screen, and one of each: started again on every sign-in, they'd pile up
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            val running = listOf(app.alerts.watch(),
                app.offline.keepFresh(app.api) { me?.let { it.can("inventory.view") to it.can("time.track") } })
            try { kotlinx.coroutines.awaitCancellation() } finally { running.forEach { it.cancel() } }
        }
    }
    val sent by app.offline.sent.collectAsState()
    LaunchedEffect(sent) { if (sent > 0) refresh++ }
    // Inbox: checked every 30 s while open, every ~15 min in the background; a tapped notification opens its ticket
    val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        MetaCache.refresh(app)
        app.alerts.schedule()
        if (android.os.Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val openPlan by app.openPlan.collectAsState()
    LaunchedEffect(openPlan) { if (openPlan) { stack.clear(); tab = Tab.Plan; app.openPlan.value = false } }
    LaunchedEffect(Unit) { app.planAlarms.refresh() }
    val openTicket by app.openTicket.collectAsState()
    LaunchedEffect(openTicket) {
        openTicket?.let { id ->
            stack.add(Sub.Ticket(id)); app.openTicket.value = null
        }
    }
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val back: () -> Unit = {
        stack.lastOrNull()?.let { holder.removeState("${stack.size}:$it") }  // a closed screen starts fresh next time
        stack.removeLastOrNull(); refresh++
    }
    LaunchedEffect(stack.size) {
        BuilderDrafts.keepOnly(stack.filterIsInstance<Sub.Template>().map { BuilderDrafts.key(it.id, it.attachTo) })
    }
    // A place shared from Google Maps or Waze opens straight away
    val shared by app.sharedPlace.collectAsState()
    LaunchedEffect(shared) {
        shared?.let { stack.add(Sub.SharedPlace(it)); app.sharedPlace.value = null }
    }
    BackHandler(enabled = stack.isNotEmpty()) { back() }

    // Each screen on the stack gets its own state, so going from one ticket to another shows the new one
    val top = stack.lastOrNull()
    // Each screen on the stack keeps its own state, scroll position too: going back returns to where you were
    if (top != null) {
        holder.SaveableStateProvider("${stack.size}:$top") { androidx.compose.runtime.key(stack.size, top) { when (top) {
            Sub.Password -> ChangePasswordScreen(app, forced = false, onDone = back)
            Sub.TwoFactor -> TwoFactorScreen(app, forced = false, onDone = back)
            Sub.Devices -> DevicesScreen(app, onBack = back)
            Sub.Users -> UsersScreen(app, open = { stack.add(it) }, onBack = back)
            Sub.NewUser -> NewUserScreen(app, onBack = back)
            is Sub.User -> UserScreen(app, top.id, me, onBack = back)
            is Sub.Ticket -> TicketScreen(app, top.id, canEdit = me?.can("tickets.edit") == true,
                canDelete = me?.can("tickets.delete") == true, myId = me?.id, open = { stack.add(it) }, onBack = back,
                myRoleId = me?.role?.id)
            is Sub.NewTicket -> NewTicketScreen(app, top.site, myId = me?.id, onBack = back, onCreated = { id ->
                stack.removeLastOrNull(); stack.add(Sub.Ticket(id))
            })
            is Sub.Site -> SiteScreen(app, top.id, canEdit = me?.can("sites.edit") == true,
                canDelete = me?.can("sites.delete") == true, open = { stack.add(it) },
                onBack = back)
            is Sub.Media -> MediaScreen(app, top, canEdit = me?.can(if (top.ticketId != null) "tickets.edit" else "inventory.edit") == true,
                open = { stack.add(it) }, onBack = back)
            is Sub.Draw -> DrawScreen(app, top, onBack = back)
            Sub.AppUpdate -> AppUpdateScreen(app, onBack = back)
            Sub.Server -> ServerScreen(app, isAdmin = me?.can("settings.manage") == true, onBack = back)
            is Sub.Item -> ItemScreen(app, top.id, canEdit = me?.can("inventory.edit") == true,
                canDelete = me?.can("inventory.delete") == true, open = { stack.add(it) }, onBack = back)
            is Sub.EditItem -> ItemEditScreen(app, top.id, onBack = back, onSaved = { saved ->
                stack.removeLastOrNull()
                if (top.id == null) stack.add(Sub.Item(saved))
            })
            Sub.Templates -> TemplatesScreen(app, canEdit = me?.can("templates.edit") == true, open = { stack.add(it) },
                onBack = back)
            is Sub.Template -> TemplateBuilderScreen(app, top.id, top.attachTo, open = { stack.add(it) }, onBack = back,
                onSaved = { templateId ->
                    stack.removeLastOrNull()
                    val item = top.attachTo
                    if (item != null) scope.launch {
                        runCatching { app.api.startChecklist(item, templateId) }.getOrNull()?.let { stack.add(Sub.Run(it.id)) }
                    }
                })
            is Sub.TryTemplate -> ChecklistRunScreen(app, null,
                preview = top.name to kotlinx.serialization.json.Json.parseToJsonElement(top.blocks) as kotlinx.serialization.json.JsonArray,
                onBack = back)
            is Sub.Run -> ChecklistRunScreen(app, top.id, onBack = back)
            is Sub.Pdf -> PdfScreen(app, top.id, top.title, onBack = back, url = top.url)
            Sub.Inbox -> InboxScreen(app, open = { stack.add(it) }, onBack = back)
            Sub.Notifications -> NotificationsScreen(app, open = { stack.add(it) }, onBack = back)
            Sub.Queues -> QueuesScreen(app, onBack = back)
            Sub.Workflow -> WorkflowScreen(app, open = { stack.add(it) }, onBack = back)
            Sub.PlanSettings -> PlanSettingsScreen(app, onBack = back)
            is Sub.JobCard -> JobCardScreen(app, top.ticketId, top.number, open = { stack.add(it) }, onBack = back)
            Sub.Statuses -> StatusesScreen(app, onBack = back)
            Sub.TicketTemplates -> TicketTemplatesScreen(app, onBack = back)
            Sub.Recurring -> RecurringScreen(app, open = { stack.add(it) }, onBack = back)
            Sub.ReportDetails -> ReportDetailsScreen(app, onBack = back)
            is Sub.Config -> ConfigScreen(app, top.itemId, top.name, canEdit = me?.can("inventory.edit") == true, onBack = back)
            Sub.TimeOnSite -> TimeOnSiteScreen(app, onBack = back)
            Sub.Reports -> ReportsScreen(app, canViewAll = me?.can("time.view_all") == true, onBack = back)
            Sub.Look -> LookScreen(app, isAdmin = me?.can("settings.manage") == true, onBack = back)
            Sub.Offline -> OfflineScreen(app, me, onBack = back)
            is Sub.SharedPlace -> SharedPlaceScreen(app, top.text, open = { stack.removeLastOrNull(); stack.add(it) },
                onBack = back)
        } } }
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, null) }, label = { Text(t.label) })
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OfflineStrip(app) { stack.add(Sub.Offline) }
            // Each tab keeps its place too (scroll position, filters) when you switch away and back
            holder.SaveableStateProvider("tab:${tab.key}") { when (tab) {
                Tab.More -> MoreTab(app, me, meError, open = { stack.add(it) })
                Tab.Tickets -> TicketsTab(app, canCreate = me?.can("tickets.create") == true, open = { stack.add(it) })
                Tab.Inventory -> InventoryTab(app, canEdit = me?.can("inventory.edit") == true,
                    canDelete = me?.can("inventory.delete") == true, open = { stack.add(it) })
                Tab.Sites -> SitesTab(app, canEdit = me?.can("sites.edit") == true, open = { stack.add(it) })
                Tab.Plan -> PlanTab(app, open = { stack.add(it) })
                Tab.Time -> if (me?.can("time.track") == false) NoAccess(tab)
                    else TimeTab(app, canViewAll = me?.can("time.view_all") == true, open = { stack.add(it) })
            } }
        }
    }
}

@Composable
private fun NoAccess(tab: Tab) {
    val text = "Your role doesn't include logging time. An admin can add it under Users → Roles."
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(tab.icon, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(tab.label, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun MoreTab(app: WireTrackApp, me: Me?, error: String?, open: (Sub) -> Unit) {
    val scope = rememberCoroutineScope()
    var appUpdate by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.AppUpdates.Release?>(null) }
    LaunchedEffect(Unit) {
        // A quiet check at most twice a day; the App updates screen checks properly
        if (app.appUpdates.enabled && System.currentTimeMillis() - app.appUpdates.checkedAt > 12 * 3600_000L) {
            appUpdate = runCatching { app.appUpdates.check() }.getOrNull()
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        ErrorBox(error)
        if (me != null) {
            ListItem(
                headlineContent = { Text(me.name, style = MaterialTheme.typography.titleLarge) },
                supportingContent = { Text(me.role.name + if (me.isGlobalAdmin) " · global admin" else "") },
                leadingContent = { Icon(Icons.Outlined.Person, null, Modifier.size(32.dp)) },
            )
            HorizontalDivider()
            // Grouped, with a line under a row only when it says something (on/off, waiting, an update)
            MenuHeading("Work")
            MenuRow("Inbox", null, Icons.Outlined.Notifications) { open(Sub.Inbox) }
            if (me.can("inventory.view")) MenuRow("Checklists", null, Icons.Outlined.Checklist) { open(Sub.Templates) }
            if (me.can("templates.edit")) MenuRow("Ticket templates", null, Icons.Outlined.ContentCopy) { open(Sub.TicketTemplates) }
            if (me.can("tickets.create")) MenuRow("Recurring tickets", null, Icons.Outlined.EventRepeat) { open(Sub.Recurring) }
            if (me.can("time.track")) MenuRow("Time on site", if (app.tracker.enabled.collectAsState().value) "On" else "Off",
                Icons.Outlined.LocationOn) { open(Sub.TimeOnSite) }
            MenuRow("Working offline", app.offline.outbox.collectAsState().value.size.let {
                if (it > 0) "$it change${if (it == 1) "" else "s"} waiting to send" else null
            }, Icons.Outlined.CloudOff) { open(Sub.Offline) }

            MenuHeading("You")
            MenuRow("Notifications", null, Icons.Outlined.Tune) { open(Sub.Notifications) }
            MenuRow("Look and layout", null, Icons.Outlined.Palette) { open(Sub.Look) }
            MenuRow("Two-step sign-in", if (me.totpEnabled) "On · ${me.recoveryCodesLeft} recovery codes left" else "Off",
                Icons.Outlined.Key) { if (!me.totpEnabled) open(Sub.TwoFactor) }
            if (me.hasPassword) MenuRow("Change password", null, Icons.Outlined.Password) { open(Sub.Password) }
            MenuRow("Signed-in devices", null, Icons.Outlined.Devices) { open(Sub.Devices) }

            if (me.can("users.manage") || me.can("settings.manage")) MenuHeading("Admin")
            if (me.can("users.manage")) MenuRow("Users", null, Icons.Outlined.Group) { open(Sub.Users) }
            if (me.can("settings.manage")) {
                MenuRow("Ticket statuses", null, Icons.AutoMirrored.Outlined.Label) { open(Sub.Statuses) }
                MenuRow("Queues", null, Icons.Outlined.MoveToInbox) { open(Sub.Queues) }
                MenuRow("Workflow", null, Icons.Outlined.AccountTree) { open(Sub.Workflow) }
                MenuRow("Job report details", null, Icons.Outlined.Description) { open(Sub.ReportDetails) }
            }
        }
        MenuHeading("App")
        MenuRow("Server", app.session.serverUrl ?: "", Icons.Outlined.Dns) { open(Sub.Server) }
        if (app.appUpdates.enabled) {
            MenuRow("App updates", appUpdate?.let { "Version ${it.name.ifBlank { it.tag }} is available" }
                ?: "WireTrack ${BuildConfig.VERSION_NAME}", Icons.Outlined.SystemUpdate) { open(Sub.AppUpdate) }
        }
        var confirmSignOut by remember { mutableStateOf(false) }
        val changes = app.offline.outbox.collectAsState().value.size + app.offline.problems.collectAsState().value.size
        val photos = app.uploads.items.collectAsState().value.size
        val waiting = listOfNotNull(changes.takeIf { it > 0 }?.let { "$it change${if (it == 1) "" else "s"}" },
            photos.takeIf { it > 0 }?.let { "$it photo${if (it == 1) "" else "s"} or video${if (it == 1) "" else "s"}" })
        fun signOut() = scope.launch {
            app.api.logout()
            app.session.signOut(how = io.github.justinmarxgit.wiretrack.data.SignedOut.LEFT)
        }
        if (confirmSignOut) androidx.compose.material3.AlertDialog(properties = keepOpen, onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("Not on the server yet: ${waiting.joinToString(" and ")}. Signing out deletes " +
                "${if (changes + photos == 1) "it" else "them"} from this phone.") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmSignOut = false; signOut() }) {
                Text("Sign out anyway", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmSignOut = false }) { Text("Stay signed in") } })
        MenuRow("Sign out", null, Icons.AutoMirrored.Outlined.Logout) {
            if (waiting.isNotEmpty()) confirmSignOut = true else signOut()
        }
        Text("WireTrack ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
    }
}

@Composable
private fun MenuHeading(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
fun MenuRow(title: String, subtitle: String?, icon: ImageVector, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

