package io.github.justinmarxgit.wiretrack.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.IconButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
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
    @Serializable data object Account : Sub
}

/** The open screens as text, so they're back after Android closed the app in the background (the camera does that). */
private val StackSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateList<Sub>, String>(
    save = { list -> runCatching { Json.encodeToString(list.toList()) }.getOrNull()?.takeIf { it.length < 100_000 } },
    restore = { text -> mutableStateListOf<Sub>().apply { runCatching { addAll(Json.decodeFromString<List<Sub>>(text)) } } })

/** The five parts of WireTrack, in the same order as on the desktop. */
private enum class Tab(val key: String, val label: String, val icon: ImageVector) {
    Tickets("tickets", "Tickets", Icons.Outlined.ConfirmationNumber),
    Plan("plan", "Plan", Icons.AutoMirrored.Outlined.EventNote),
    Sites("sites", "Sites", Icons.Outlined.LocationOn),
    Inventory("inventory", "Inventory", Icons.Outlined.Inventory2),
    Time("time", "Time", Icons.Outlined.AccessTime),
}

/** What a tab puts at the right of its bar: search if it has a list, then the inbox and your account. */
@Composable
fun RowScope.HomeActions(app: WireTrackApp, open: (Sub) -> Unit, onSearch: (() -> Unit)? = null) {
    val unread by app.alerts.unread.collectAsState()
    val name by app.api.myName.collectAsState()
    if (onSearch != null) IconButton(onClick = onSearch) { Icon(Icons.Outlined.Search, "Search") }
    IconButton(onClick = { open(Sub.Inbox) }) {
        BadgedBox(badge = { if (unread > 0) Badge { Text(if (unread > 99) "99+" else "$unread") } }) {
            Icon(Icons.Outlined.NotificationsNone, if (unread > 0) "Inbox, $unread new" else "Inbox")
        }
    }
    IconButton(onClick = { open(Sub.Account) }) { Avatar(name) }
}

/** The bar of a tab with a list. Searching turns the title into a search field for the list below. */
@Composable
fun ListBar(app: WireTrackApp, query: String, onQuery: (String) -> Unit, hint: String, open: (Sub) -> Unit, title: @Composable () -> Unit) {
    var searching by rememberSaveable { mutableStateOf(false) }
    if (!searching && query.isEmpty()) return AppBar(title) { HomeActions(app, open) { searching = true } }
    val focus = remember { FocusRequester() }
    val shell = LocalShell.current
    val close = { onQuery(""); searching = false }
    BackHandler { close() }
    LaunchedEffect(Unit) { if (searching && query.isEmpty()) focus.requestFocus() }
    AppBar({
        BasicTextField(query, onQuery, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = shell.content), cursorBrush = SolidColor(shell.content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { defaultKeyboardAction(ImeAction.Done) }),
            decorationBox = { inner ->
                Box { if (query.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = shell.content.copy(alpha = 0.75f)); inner() }
            })
    }, onBack = close) {
        if (query.isNotEmpty()) IconButton(onClick = { onQuery(""); focus.requestFocus() }) { Icon(Icons.Outlined.Close, "Clear") }
    }
}

@Composable
fun HomeScreen(app: WireTrackApp) {
    val look by app.looks.look.collectAsState()
    // The person's tabs, in their order (settings are always behind the account button)
    val tabs = look.tabs.mapNotNull { k -> Tab.entries.firstOrNull { it.key == k } }.distinct().ifEmpty { Tab.entries }
    var tab by rememberSaveable { mutableStateOf(tabs.first()) }
    if (tab !in tabs) tab = tabs.first()
    val stack = rememberSaveable(saver = StackSaver) { mutableStateListOf<Sub>() }
    var me by remember { mutableStateOf<Me?>(null) }
    var meError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refresh) {
        try { me = app.api.me(); meError = null; app.api.myName.value = me!!.name } catch (e: Exception) { meError = e.friendly() }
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
    // The timer may be started or stopped on the desktop too
    val running by app.api.running.collectAsState()
    LaunchedEffect(lifecycle, me?.id) {
        if (me?.can("time.track") == true) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { runCatching { app.api.timer() }; kotlinx.coroutines.delay(60_000) }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { app.api.running.value = null; app.api.myName.value = "" } }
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
            Sub.Account -> AccountScreen(app, me, meError, open = { stack.add(it) }, onBack = back)
            is Sub.SharedPlace -> SharedPlaceScreen(app, top.text, open = { stack.removeLastOrNull(); stack.add(it) },
                onBack = back)
        } } }
        return
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            Column {
                running?.let { r ->
                    TimerBar(r, onOpen = { r.ticketId?.let { stack.add(Sub.Ticket(it)) } ?: run { tab = Tab.Time } }, onStop = {
                        scope.launch { runCatching { app.api.stopTimer() }.onFailure { Toast.makeText(app, it.friendly(), Toast.LENGTH_LONG).show() }; refresh++ }
                    })
                }
                TabBar(tabs, tab, { it.label }, { it.icon }) { tab = it }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            // Each tab keeps its place too (scroll position, filters) when you switch away and back
            Box(Modifier.weight(1f)) { holder.SaveableStateProvider("tab:${tab.key}") { when (tab) {
                Tab.Tickets -> TicketsTab(app, canCreate = me?.can("tickets.create") == true, canEdit = me?.can("tickets.edit") == true,
                    open = { stack.add(it) })
                Tab.Inventory -> InventoryTab(app, canEdit = me?.can("inventory.edit") == true,
                    canDelete = me?.can("inventory.delete") == true, open = { stack.add(it) })
                Tab.Sites -> SitesTab(app, canEdit = me?.can("sites.edit") == true, open = { stack.add(it) })
                Tab.Plan -> PlanTab(app, open = { stack.add(it) })
                Tab.Time -> if (me?.can("time.track") == false) NoAccess(app) { stack.add(it) }
                    else TimeTab(app, canViewAll = me?.can("time.view_all") == true, open = { stack.add(it) })
            } } }
            OfflineStrip(app) { stack.add(Sub.Offline) }
        }
    }
}

@Composable
private fun NoAccess(app: WireTrackApp, open: (Sub) -> Unit) = Column {
    AppBar({ Text("Time") }) { HomeActions(app, open) }
    Empty("Your role doesn't include logging time", "An admin can add it under Users, Roles.")
}

/** You, how the app works for you, and what admins set up. */
@Composable
private fun AccountScreen(app: WireTrackApp, me: Me?, error: String?, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var appUpdate by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.AppUpdates.Release?>(null) }
    LaunchedEffect(Unit) {
        // A quiet check at most twice a day; the App updates screen checks properly
        if (app.appUpdates.enabled && System.currentTimeMillis() - app.appUpdates.checkedAt > 12 * 3600_000L) {
            appUpdate = runCatching { app.appUpdates.check() }.getOrNull()
        }
    }
    Page("Account", onBack = onBack) { Column {
        ErrorBox(error)
        if (me != null) {
            Text(me.name, style = MaterialTheme.typography.headlineSmall)
            Muted(me.role.name + if (me.isGlobalAdmin) ", global admin" else "")
            // Grouped, with a line under a row only when it says something (on/off, waiting, an update)
            MenuHeading("Work")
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
        if (confirmSignOut) AlertDialog(properties = keepOpen, onDismissRequest = { confirmSignOut = false },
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
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
    } }
}

@Composable
private fun MenuHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp))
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

