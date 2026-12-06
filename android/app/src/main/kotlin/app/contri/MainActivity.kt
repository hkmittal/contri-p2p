package app.contri

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.contri.protocol.Kind
import app.contri.protocol.Status
import kotlin.math.abs
import kotlin.math.roundToLong

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ContriTheme { Surface(Modifier.fillMaxSize(), color = Palette.page) { Root() } } }
    }

    override fun onResume() {
        super.onResume()
        Thread { Store.rescanInbox() }.start()
    }
}

// ---------- look ----------

object Palette {
    val page = Color(0xFFF7F6F2)
    val card = Color.White
    val ink = Color(0xFF1C1B19)
    val muted = Color(0xFF6B6A65)
    val line = Color(0x14000000)
    val green = Color(0xFF0F6E56)
    val greenBg = Color(0xFFE1F5EE)
    val red = Color(0xFFA32D2D)
    val redBg = Color(0xFFFCEBEB)
    val amber = Color(0xFF854F0B)
    val amberBg = Color(0xFFFAEEDA)
    val chip = Color(0xFFEDEBE4)
    private val avatars = listOf(
        Color(0xFFEEEDFE) to Color(0xFF3C3489), Color(0xFFE1F5EE) to Color(0xFF085041),
        Color(0xFFFAECE7) to Color(0xFF712B13), Color(0xFFFBEAF0) to Color(0xFF72243E),
        Color(0xFFE6F1FB) to Color(0xFF0C447C),
    )
    fun avatar(key: String) = avatars[abs(key.hashCode()) % avatars.size]
}

@Composable
private fun ContriTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Palette.ink, onPrimary = Color.White, background = Palette.page, surface = Palette.page,
        onSurface = Palette.ink, onBackground = Palette.ink, secondaryContainer = Palette.chip,
    ),
    content = content,
)

// ---------- navigation ----------

private sealed interface Screen {
    data object Home : Screen
    data object People : Screen
    data object Activity : Screen
    data object Scan : Screen
    data object Settings : Screen
    data class Person(val id: String) : Screen
    data class AddExpense(val peer: String?) : Screen
    data class Group(val id: String) : Screen
    data class GroupAll(val id: String) : Screen
    data class AddGroupExpense(val id: String) : Screen
}

private val PERMISSIONS = buildList {
    add(Manifest.permission.SEND_SMS)
    add(Manifest.permission.RECEIVE_SMS)
    add(Manifest.permission.READ_SMS)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
private fun Root() {
    val version = Store.version.collectAsState().value
    if (!Store.hasProfile()) {
        SetupScreen(version); return
    }
    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Home)) }
    val screen = stack.last()
    fun go(s: Screen) { stack = stack + s }
    fun tab(s: Screen) { stack = listOf(s) }
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1) { back() }

    val isTab = screen is Screen.Home || screen is Screen.People || screen is Screen.Activity || screen is Screen.Scan
    Scaffold(
        containerColor = Palette.page,
        floatingActionButtonPosition = FabPosition.Center,
        bottomBar = { if (isTab) BottomBar(screen) { tab(it) } },
        floatingActionButton = {
            if (screen is Screen.Home || screen is Screen.People || screen is Screen.Group || screen is Screen.GroupAll) {
                ExtendedFloatingActionButton(
                    onClick = {
                        when (screen) {
                            is Screen.Group -> go(Screen.AddGroupExpense(screen.id))
                            is Screen.GroupAll -> go(Screen.AddGroupExpense(screen.id))
                            else -> go(Screen.AddExpense(null))
                        }
                    },
                    containerColor = Palette.ink, contentColor = Color.White,
                    shape = RoundedCornerShape(18.dp),
                    icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add expense") },
                )
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (screen) {
                Screen.Home -> HomeScreen(version, open = { go(Screen.Person(it)) }, openGroup = { go(Screen.Group(it)) }, settings = { go(Screen.Settings) }, people = { tab(Screen.People) })
                Screen.People -> PeopleScreen(version) { go(Screen.Person(it)) }
                Screen.Activity -> ActivityScreen(version)
                Screen.Scan -> ScanScreen()
                Screen.Settings -> SettingsScreen(version, ::back)
                is Screen.Person -> PersonScreen(screen.id, version, ::back) { go(Screen.AddExpense(screen.id)) }
                is Screen.AddExpense -> AddExpenseScreen(screen.peer, ::back)
                is Screen.Group -> GroupScreen(screen.id, version, ::back) { go(Screen.GroupAll(screen.id)) }
                is Screen.GroupAll -> GroupAllScreen(screen.id, version, ::back)
                is Screen.AddGroupExpense -> AddGroupExpenseScreen(screen.id, ::back)
            }
        }
    }
}

@Composable
private fun BottomBar(current: Screen, pick: (Screen) -> Unit) {
    NavigationBar(containerColor = Palette.card, tonalElevation = 0.dp) {
        listOf(
            Triple(Screen.Home, "Home", Icons.Default.Home),
            Triple(Screen.People, "People", Icons.Default.Person),
            Triple(Screen.Activity, "Activity", Icons.Default.List),
            Triple(Screen.Scan, "Scan bill", Icons.Default.ShoppingCart),
        ).forEach { (s, label, icon) ->
            NavigationBarItem(selected = current == s, onClick = { pick(s) }, icon = { Icon(icon, null) }, label = { Text(label) })
        }
    }
}

// ---------- home / dashboard ----------

@Composable
private fun HomeScreen(version: Int, open: (String) -> Unit, openGroup: (String) -> Unit, settings: () -> Unit, people: () -> Unit) {
    val d = remember(version) { Model.dashboard() }
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Store.changed() }
    val missing = PERMISSIONS.filterNot(Store::granted)
    var newGroup by remember { mutableStateOf(false) }
    if (newGroup) NewGroupDialog { newGroup = false }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Contri", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                SmsMeter(d.smsToday, d.smsLimit)
                IconButton(onClick = settings) { Icon(Icons.Default.Settings, "Settings", tint = Palette.muted) }
            }
            if (d.demo) Text("Sample data. Turn off in settings.", fontSize = 12.sp, color = Palette.amber)
        }
        if (missing.isNotEmpty() && !d.demo) item {
            Banner(Palette.redBg, Palette.red, "Contri needs SMS permission to send and receive entries.", "Allow") { launcher.launch(PERMISSIONS) }
        }
        item { BalanceCard(d) }
        d.groups.filter { it.invitedBy != null }.forEach { g -> item { InviteCard(g, d.demo) } }
        val joined = d.groups.filter { it.invitedBy == null }
        item { SectionHeader("Groups", "New group") { if (d.demo) Toast.makeText(ctx, "Turn off sample data to make a real group", Toast.LENGTH_SHORT).show() else newGroup = true } }
        item {
            if (joined.isEmpty()) EmptyCard("Make a group for a trip or a flat", "Everyone accepts once, when they join. After that, expenses count straight away.")
            else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { joined.forEach { g -> GroupCard(g, Store.cardStyle) { openGroup(g.id) } } }
        }
        if (d.disputes.isNotEmpty()) item { DisputesCard(d.disputes, open) }
        if (d.unsynced.isNotEmpty()) item {
            val names = d.unsynced.map { it.peerName }.distinct().joinToString(", ")
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.chip).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${d.unsynced.size} not on their phone yet", fontSize = 13.sp, color = Palette.muted, modifier = Modifier.weight(1f))
                Text(names, fontSize = 13.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        item { SectionHeader("People", "See all", people) }
        item { Text(if (d.demo) "One-to-one, outside any group." else "Your total with each person, groups included.", fontSize = 12.sp, color = Palette.muted) }
        item {
            if (d.people.isEmpty()) EmptyCard("Add the people you split with", "Their entries arrive by SMS, so they need Contri too.")
            else PeopleList(d.people.take(6), open)
        }
    }
}

@Composable
private fun SmsMeter(used: Int, limit: Int) {
    val near = used >= limit * 0.8
    Text(
        "SMS $used/$limit", fontSize = 12.sp, color = if (near) Palette.red else Palette.muted,
        modifier = Modifier.clip(CircleShape).background(if (near) Palette.redBg else Palette.chip).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun BalanceCard(d: Dashboard) {
    val (bg, fg) = when {
        d.net > 0 -> Palette.greenBg to Palette.green
        d.net < 0 -> Palette.redBg to Palette.red
        else -> Palette.chip to Palette.muted
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(bg).padding(18.dp)) {
        Text("Overall", fontSize = 13.sp, color = fg)
        Text(
            when {
                d.net > 0 -> "You're owed ${Model.rupees(d.net)}"
                d.net < 0 -> "You owe ${Model.rupees(d.net)}"
                else -> "All settled up"
            },
            fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = fg,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Owed to you ${Model.rupees(d.owedToMe)}", fontSize = 13.sp, color = fg)
            Text("You owe ${Model.rupees(d.iOwe)}", fontSize = 13.sp, color = fg)
        }
        if (d.unsyncedNet != 0L) {
            Text(
                "Includes ${Model.rupees(d.unsyncedNet)} not synced to their phones yet",
                fontSize = 12.sp, color = fg, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun DisputesCard(items: List<Item>, onOpen: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.redBg).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("${items.size} disputed · not counted", fontWeight = FontWeight.SemiBold, color = Palette.red)
        items.take(3).forEach { it ->
            Row(Modifier.fillMaxWidth().clickable { onOpen(it.peerId) }, verticalAlignment = Alignment.CenterVertically) {
                Avatar(it.peerName)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(Model.theirLine(it), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${it.what.ifEmpty { "No description" }} · ${if (it.mine) "${it.peerName} disputes it" else "you disputed it"}", fontSize = 12.sp, color = Palette.red)
                }
            }
        }
        if (items.size > 3) Text("and ${items.size - 3} more", fontSize = 12.sp, color = Palette.red)
    }
}

@Composable
private fun PeopleList(rows: List<PersonRow>, open: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card)) {
        rows.forEachIndexed { i, p ->
            if (i > 0) HorizontalDivider(color = Palette.line)
            PersonLine(p) { open(p.id) }
        }
    }
}

@Composable
private fun PersonLine(p: PersonRow, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(p.name)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, fontSize = 16.sp)
            val (sub, color) = when {
                p.outOfSync -> "Out of sync · tap to fix" to Palette.amber
                p.disputed > 0 -> "${p.disputed} disputed · not counted" to Palette.red
                p.unsynced > 0 -> "${p.unsynced} not on their phone yet" to Palette.muted
                !p.paired -> "Not connected yet" to Palette.muted
                p.note != null -> p.note to Palette.muted
                else -> "Up to date" to Palette.muted
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (p.outOfSync) Icon(Icons.Default.Warning, null, tint = Palette.amber, modifier = Modifier.size(14.dp).padding(end = 2.dp))
                Text(sub, fontSize = 12.sp, color = color)
            }
        }
        BalanceText(p.balance)
    }
}

@Composable
private fun BalanceText(balance: Long) {
    Column(horizontalAlignment = Alignment.End) {
        when {
            balance > 0 -> { Text("owes you", fontSize = 11.sp, color = Palette.green); Text(Model.rupees(balance), fontWeight = FontWeight.SemiBold, color = Palette.green) }
            balance < 0 -> { Text("you owe", fontSize = 11.sp, color = Palette.red); Text(Model.rupees(balance), fontWeight = FontWeight.SemiBold, color = Palette.red) }
            else -> Text("settled", fontSize = 13.sp, color = Palette.muted)
        }
    }
}

// ---------- person ----------

@Composable
private fun PersonScreen(id: String, version: Int, back: () -> Unit, add: () -> Unit) {
    val (row, items) = remember(version, id) { Model.person(id) }
    val ctx = LocalContext.current
    val demo = Store.demo
    var open by remember { mutableStateOf<Item?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TopRow(row?.name ?: id, back) }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.card).padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(row?.name ?: id, big = true)
                Spacer(Modifier.height(8.dp))
                Text(id, fontSize = 12.sp, color = Palette.muted)
                Spacer(Modifier.height(6.dp))
                val b = row?.balance ?: 0
                Text(
                    when { b > 0 -> "Owes you ${Model.rupees(b)}"; b < 0 -> "You owe ${Model.rupees(b)}"; else -> "Settled up" },
                    fontSize = 24.sp, fontWeight = FontWeight.SemiBold,
                    color = when { b > 0 -> Palette.green; b < 0 -> Palette.red; else -> Palette.muted },
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = add) { Text("Add expense") }
                    OutlinedButton(onClick = { Toast.makeText(ctx, "Settle up is coming next", Toast.LENGTH_SHORT).show() }) { Text("Settle up") }
                }
            }
        }
        item { SectionHeader("History", null, null) }
        if (items.isEmpty()) item { EmptyCard("No entries yet", "Add an expense and it goes to ${row?.name ?: "them"} by SMS.") }
        items(items, key = { "${it.mine}-${it.seq}" }) { it ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.card).clickable { open = it }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(it.what.ifEmpty { "No description" }, fontSize = 15.sp)
                    Text("${if (it.mine) "Added by you" else "Added by ${it.peerName}"} · ${Model.dayLabel(it.day)}", fontSize = 12.sp, color = Palette.muted)
                    StatusChip(it)
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (it.status == Status.REJECTED) Text(Model.rupees(it.signedAmount), fontSize = 15.sp, color = Palette.muted, textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)
                    else BalanceText(it.signedAmount)
                }
            }
        }
    }
    open?.let { e -> EntryDialog(e, demo) { open = null } }
}

@Composable
private fun EntryDialog(e: Item, demo: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    fun act(block: () -> Unit) {
        if (demo) Toast.makeText(ctx, "Sample data: nothing sent", Toast.LENGTH_SHORT).show() else Thread(block).start()
        close()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(e.what.ifEmpty { "Entry" }.replaceFirstChar { it.uppercase() }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(Model.theirLine(e), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("${if (e.mine) "Added by you" else "Added by ${e.peerName}"} · ${Model.dayLabel(e.day)}", color = Palette.muted)
                Text(Model.statusText(e), color = if (e.status == Status.REJECTED) Palette.red else Palette.muted)
                when {
                    !e.mine && e.status != Status.REJECTED -> Text("Disagree? Dispute it. It stops counting for both of you, and ${e.peerName} sees that you dispute it.", fontSize = 13.sp)
                    !e.mine -> Text("Undo the dispute to count it again.", fontSize = 13.sp)
                    e.status == Status.REJECTED -> Text("${e.peerName} doesn't agree with this entry, so it isn't counted. Talk to them, then add a corrected entry.", fontSize = 13.sp)
                    else -> Text("${e.peerName} can dispute this if they don't agree.", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            when {
                !e.mine && e.status != Status.REJECTED ->
                    Button(onClick = { act { Store.dispute(e.peerId, e.seq) } }, colors = ButtonDefaults.buttonColors(containerColor = Palette.red)) { Text("Dispute") }
                !e.mine -> Button(onClick = { act { Store.undoDispute(e.peerId, e.seq) } }) { Text("Undo dispute") }
                else -> TextButton(onClick = close) { Text("Close") }
            }
        },
        dismissButton = { if (!e.mine) TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun StatusChip(it: Item) {
    val (text, fg, bg) = when (it.status) {
        Status.PENDING -> Triple(if (it.mine) "Not on ${it.peerName}'s phone yet" else "Counted", Palette.amber, Palette.amberBg)
        Status.ACCEPTED -> Triple("Counted", Palette.green, Palette.greenBg)
        Status.REJECTED -> Triple(if (it.mine) "${it.peerName} disputes this" else "You disputed this", Palette.red, Palette.redBg)
    }
    Text(text, fontSize = 11.sp, color = fg, modifier = Modifier.padding(top = 4.dp).clip(CircleShape).background(bg).padding(horizontal = 8.dp, vertical = 2.dp))
}

// ---------- add expense ----------

private val KINDS = listOf(
    Kind.THEY_OWE to "They owe me",
    Kind.I_OWE to "I owe them",
    Kind.I_PAID to "I paid them back",
    Kind.THEY_PAID to "They paid me back",
)

@Composable
private fun AddExpenseScreen(initialPeer: String?, back: () -> Unit) {
    val ctx = LocalContext.current
    val people = remember { Model.dashboard().people }
    var peer by remember { mutableStateOf(initialPeer ?: people.firstOrNull()?.id) }
    var amount by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var kind by remember { mutableIntStateOf(Kind.THEY_OWE) }
    var split by remember { mutableStateOf(true) }
    val total = amount.toDoubleOrNull()?.let { (it * 100).roundToLong() }
    val share = total?.let { if (split && (kind == Kind.THEY_OWE || kind == Kind.I_OWE)) it / 2 else it }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { TopRow("Add expense", back) }
        item {
            Text("With", fontSize = 13.sp, color = Palette.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                people.take(4).forEach { p -> Choice(p.name, p.id == peer) { peer = p.id } }
            }
            if (people.isEmpty()) Text("Add a person first (People tab).", color = Palette.red, fontSize = 13.sp)
        }
        item {
            OutlinedTextField(
                amount, { amount = it }, label = { Text("Total amount (₹)") }, singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmall,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
            )
        }
        item { OutlinedTextField(desc, { desc = it }, label = { Text("What for") }, placeholder = { Text("Dinner at Toit") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Text("Who owes whom", fontSize = 13.sp, color = Palette.muted)
            KINDS.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    row.forEach { (k, label) -> Choice(label, k == kind) { kind = k } }
                }
            }
        }
        if (kind == Kind.THEY_OWE || kind == Kind.I_OWE) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Split equally", fontSize = 15.sp)
                    Text(if (split) "Each pays half" else "The full amount is owed", fontSize = 12.sp, color = Palette.muted)
                }
                Switch(checked = split, onCheckedChange = { split = it })
            }
        }
        item {
            val name = people.firstOrNull { it.id == peer }?.name ?: "them"
            if (share != null && share > 0) {
                Text(
                    when (kind) {
                        Kind.THEY_OWE -> "$name will owe you ${Model.rupees(share)}"
                        Kind.I_OWE -> "You'll owe $name ${Model.rupees(share)}"
                        Kind.I_PAID -> "You paid $name back ${Model.rupees(share)}"
                        else -> "$name paid you back ${Model.rupees(share)}"
                    },
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                )
                Text("Sent as 1 SMS. Counts straight away; $name can dispute it.", fontSize = 12.sp, color = Palette.muted)
            }
        }
        item {
            Button(
                onClick = {
                    val p = peer ?: return@Button
                    val s = share ?: return@Button
                    if (Store.demo) { Toast.makeText(ctx, "Sample data: nothing sent", Toast.LENGTH_SHORT).show(); back(); return@Button }
                    val k = kind; val d = desc
                    Thread { Store.addEntry(p, k, s, d) }.start()
                    back()
                },
                enabled = peer != null && share != null && share > 0,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Add and send") }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label, fontSize = 14.sp, color = if (selected) Color.White else Palette.ink,
        modifier = Modifier.clip(CircleShape)
            .background(if (selected) Palette.ink else Palette.card)
            .border(1.dp, if (selected) Palette.ink else Palette.line, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

// ---------- people / activity / scan / settings ----------

@Composable
private fun PeopleScreen(version: Int, open: (String) -> Unit) {
    val d = remember(version) { Model.dashboard() }
    var adding by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("People", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { adding = true }) { Text("Add person") }
            }
        }
        item { if (d.people.isEmpty()) EmptyCard("No one yet", "Add someone by their mobile number.") else PeopleList(d.people, open) }
    }
    if (adding) AddPersonDialog { adding = false }
}

@Composable
private fun AddPersonDialog(close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add a person") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(number, { number = it }, label = { Text("Mobile number") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                Text("They need Contri too. Entries go to this number by SMS.", fontSize = 12.sp, color = Palette.muted)
            }
        },
        confirmButton = { Button(onClick = { Store.addContact(number, name); close() }, enabled = number.count(Char::isDigit) >= 10) { Text("Add") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun ActivityScreen(@Suppress("UNUSED_PARAMETER") version: Int) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Text("Activity", fontSize = 26.sp, fontWeight = FontWeight.Bold) }
        item { Text("Every SMS in and out, newest first.", fontSize = 13.sp, color = Palette.muted) }
        item { PasteButton() }
        items(Store.activity.takeLast(100).reversed()) { line ->
            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Palette.card).padding(10.dp))
        }
    }
}

@Composable
private fun ScanScreen() {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.ShoppingCart, null, tint = Palette.muted, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("Scan a bill", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text("Point the camera at a receipt. Contri reads the items on your phone, and you tap who had what. The photo never leaves your phone.", color = Palette.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(16.dp))
        Pill("Coming in phase 4")
    }
}

@Composable
private fun SettingsScreen(@Suppress("UNUSED_PARAMETER") version: Int, back: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TopRow("Settings", back) }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(Store.myName, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(Store.myNumber, color = Palette.muted)
                Text("SMS today: ${Store.smsSentToday()} of ${Store.DAILY_SMS_LIMIT}", color = Palette.muted, fontSize = 13.sp)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Show sample data")
                    Text("Preview the app with made-up people. Nothing is sent.", fontSize = 12.sp, color = Palette.muted)
                }
                Switch(checked = Store.demo, onCheckedChange = { Store.setDemo(it) })
            }
        }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Quiet delivery")
                    Text("Sends messages so chat apps don't show codes. Used only with friends it has been checked with (costs 1\u20132 SMS once per friend); everyone else gets normal SMS.", fontSize = 12.sp, color = Palette.muted)
                }
                Switch(checked = Store.quiet, onCheckedChange = { Store.setQuiet(it) })
            }
        }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(16.dp)) {
                Text("Year for group stats")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp, bottom = 14.dp)) {
                    Choice("April–March", Store.financialYear) { Store.setFinancialYear(true) }
                    Choice("January–December", !Store.financialYear) { Store.setFinancialYear(false) }
                }
                Text("Group cards show")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Choice("Counts", Store.cardStyle == "stats") { Store.setCardStyle("stats") }
                    Choice("Just names", Store.cardStyle == "names") { Store.setCardStyle("names") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Thread { Store.syncAll() }.start() }) { Text("Sync everyone") }
                OutlinedButton(onClick = { Thread { Store.rescanInbox() }.start() }) { Text("Check inbox") }
            }
            Text("Sync sends one short SMS to each person to compare ledgers.", fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(top = 6.dp))
        }
        item { PasteButton() }
    }
}

// ---------- shared bits ----------

@Composable
private fun TopRow(title: String, back: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        @Suppress("DEPRECATION")
        IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, "Back") }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionHeader(title: String, action: String?, onAction: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) Text(action, fontSize = 13.sp, color = Palette.muted, modifier = Modifier.clickable(onClick = onAction))
    }
}

@Composable
private fun Avatar(name: String, modifier: Modifier = Modifier, big: Boolean = false) {
    val (bg, fg) = Palette.avatar(name)
    Box(modifier.size(if (big) 64.dp else 40.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Text(Model.initials(name), color = fg, fontWeight = FontWeight.SemiBold, fontSize = if (big) 22.sp else 14.sp)
    }
}

@Composable
private fun Pill(text: String) {
    Text(text, fontSize = 13.sp, modifier = Modifier.clip(CircleShape).background(Palette.card).border(1.dp, Palette.line, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
private fun EmptyCard(title: String, body: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(18.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(body, fontSize = 13.sp, color = Palette.muted)
    }
}

@Composable
private fun Banner(bg: Color, fg: Color, text: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(bg).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onAction, colors = ButtonDefaults.textButtonColors(contentColor = fg)) { Text(action) }
    }
}

// ---------- first run ----------

@Composable
private fun SetupScreen(@Suppress("UNUSED_PARAMETER") version: Int) {
    var name by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("Contri", fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text("Split bills with friends over SMS. No server, no account. Your data stays on your phone.", color = Palette.muted)
        OutlinedTextField(name, { name = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            number, { number = it }, label = { Text("This phone's number") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth(),
        )
        Text("Use the number of the SIM in this phone, the one your friends have saved.", fontSize = 12.sp, color = Palette.muted)
        Button(onClick = { Store.setupProfile(name, number) }, enabled = name.isNotBlank() && number.count(Char::isDigit) >= 10, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Get started")
        }
    }
}


// ---------- groups ----------

@Composable
private fun InviteCard(g: Group, demo: Boolean) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.amberBg).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupBadge(g)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${g.invitedBy} created a group and added you", fontSize = 13.sp, color = Palette.amber)
                Text("“${g.name}”", fontWeight = FontWeight.SemiBold, color = Palette.amber, fontSize = 20.sp)
            }
        }
        Text("With ${Groups.names(g)}", fontSize = 13.sp, color = Palette.amber, modifier = Modifier.padding(top = 6.dp))
        Text("Join once and you get everything in this group. Expenses count straight away; you can dispute any one.", fontSize = 12.sp, color = Palette.amber, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = {
                if (demo) { Groups.demoInvite = null; Store.changed() } else Store.joinGroup(g.id.toInt(), false)
            }) { Text("Decline", color = Palette.muted) }
            Button(onClick = {
                if (demo) { Groups.demoInvite = "joined"; Store.changed(); Toast.makeText(ctx, "Sample data: joined, nothing sent", Toast.LENGTH_SHORT).show() }
                else Store.joinGroup(g.id.toInt(), true)
            }) { Text("Join group") }
        }
    }
}

@Composable
private fun GroupCard(g: Group, style: String, onClick: () -> Unit) {
    val bal = g.myBalance
    val balColor = when { bal > 0 -> Palette.green; bal < 0 -> Palette.red; else -> Palette.muted }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupBadge(g)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(g.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (style == "names") {
                Text(Groups.names(g), fontSize = 13.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Text(Groups.stats(g), fontSize = 12.sp, color = if (g.unsynced > 0) Palette.amber else Palette.muted)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (bal == 0L) Text("settled", fontSize = 13.sp, color = Palette.muted)
            else {
                Text(if (bal > 0) "you get" else "you pay", fontSize = 11.sp, color = balColor)
                Text(Model.rupees(bal), fontWeight = FontWeight.SemiBold, color = balColor)
            }
        }
    }
}

@Composable
private fun GroupBadge(g: Group, big: Boolean = false, modifier: Modifier = Modifier) {
    val (bg, fg) = Palette.avatar(g.id + g.name)
    @Suppress("UNUSED_VARIABLE") val unused = fg
    Box(modifier.size(if (big) 72.dp else 44.dp).clip(RoundedCornerShape(if (big) 20.dp else 12.dp)).background(bg), contentAlignment = Alignment.Center) {
        Text(Groups.PICTURES[Groups.pictureOf(g)], fontSize = if (big) 36.sp else 22.sp)
    }
}

@Composable
private fun GroupScreen(id: String, version: Int, back: () -> Unit, seeAll: () -> Unit) {
    val g = remember(version, id) { Model.group(id) }
    val ctx = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    if (g == null) { TopRow("Group", back); return }
    val mine = remember(g) { Groups.simplify(g).filter { it.from == Group.ME || it.to == Group.ME } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TopRow(g.name, back) }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.card).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                GroupBadge(g, big = true, modifier = Modifier.clickable { picking = true })
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("You and ${Groups.names(g, max = 10)}", fontSize = 13.sp, color = Palette.muted)
                    Text("Tap the picture to change it", fontSize = 11.sp, color = Palette.muted)
                }
            }
        }
        item {
            val b = g.myBalance
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(when { b > 0 -> Palette.greenBg; b < 0 -> Palette.redBg; else -> Palette.chip }).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    when { b < 0 -> "You have to pay"; b > 0 -> "You get back"; else -> "You're settled in this group" },
                    fontSize = 13.sp, color = when { b > 0 -> Palette.green; b < 0 -> Palette.red; else -> Palette.muted },
                )
                mine.forEach { t ->
                    val iPay = t.from == Group.ME
                    val other = if (iPay) t.to else t.from
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(g.nameOf(other))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (iPay) g.nameOf(other) else "${g.nameOf(other)} pays you", fontSize = 16.sp)
                            Text(Model.rupees(t.amount), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = if (iPay) Palette.red else Palette.green)
                        }
                        fun pay(kind: Int) {
                            if (Store.demo) Toast.makeText(ctx, "Sample data: nothing sent", Toast.LENGTH_SHORT).show()
                            else Thread { Store.addEntry(other, kind, t.amount, "paid back", group = g.id.toInt()) }.start()
                        }
                        if (iPay) Button(onClick = { pay(app.contri.protocol.Kind.I_PAID) }) { Text("Mark paid") }
                        else OutlinedButton(onClick = { pay(app.contri.protocol.Kind.THEY_PAID) }) { Text("Got it") }
                    }
                }
            }
        }
        item {
            OutlinedButton(onClick = seeAll, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("See all ${g.expenses.size} expenses and balances")
            }
        }
        if (g.unsynced > 0) item {
            Text("${g.unsynced} expense${if (g.unsynced == 1) " is" else "s are"} not on everyone's phone yet. They sync by SMS.", fontSize = 12.sp, color = Palette.amber)
        }
        item { GroupStatsSection(g) }
    }
    if (picking) PicturePicker(g) { picking = false }
}

@Composable
private fun PicturePicker(g: Group, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Group picture") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Groups.PICTURES.chunked(5).forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEachIndexed { c, emoji ->
                            val i = r * 5 + c
                            val sel = i == Groups.pictureOf(g)
                            Box(
                                Modifier.size(46.dp).clip(RoundedCornerShape(12.dp))
                                    .background(if (sel) Palette.ink else Palette.chip)
                                    .clickable { Groups.setPicture(g, i); Store.changed(); close() },
                                contentAlignment = Alignment.Center,
                            ) { Text(emoji, fontSize = 22.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun GroupAllScreen(id: String, version: Int, back: () -> Unit) {
    val g = remember(version, id) { Model.group(id) }
    var disputing by remember { mutableStateOf<GroupExpense?>(null) }
    disputing?.let { e ->
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { disputing = null },
            title = { Text(e.desc.replaceFirstChar { it.uppercase() }) },
            text = {
                Text(
                    if (e.disputedBy != null) "${g?.nameOf(e.disputedBy)} disputes this, so it doesn't count for anyone until it's sorted out."
                    else "${g?.nameOf(e.paidBy)} paid ${Model.rupees(e.amount)}, split between ${e.splitAmong.size}. Disagree? Dispute it: it stops counting, and everyone sees that you dispute it.",
                )
            },
            confirmButton = {
                Button(
                    onClick = { Toast.makeText(ctx, "Sample data: nothing sent", Toast.LENGTH_SHORT).show(); disputing = null },
                    colors = ButtonDefaults.buttonColors(containerColor = if (e.disputedBy == null) Palette.red else Palette.ink),
                ) { Text(if (e.disputedBy == null) "Dispute" else if (e.disputedBy == Group.ME) "Undo dispute" else "Close") }
            },
            dismissButton = { TextButton(onClick = { disputing = null }) { Text("Close") } },
        )
    }
    if (g == null) { TopRow("Group", back); return }
    val transfers = remember(g) { Groups.simplify(g) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TopRow("${g.name}: everything", back) }
        if (transfers.isNotEmpty()) {
            item { SectionHeader("To settle everything", null, null) }
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card)) {
                    transfers.forEachIndexed { i, t ->
                        if (i > 0) HorizontalDivider(color = Palette.line)
                        val mine = t.from == Group.ME || t.to == Group.ME
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${g.nameOf(t.from)} ${if (t.from == Group.ME) "pay" else "pays"} ${if (t.to == Group.ME) "you" else g.nameOf(t.to)}", modifier = Modifier.weight(1f),
                                fontWeight = if (mine) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(Model.rupees(t.amount), fontWeight = FontWeight.SemiBold, color = if (t.from == Group.ME) Palette.red else if (t.to == Group.ME) Palette.green else Palette.ink)
                        }
                    }
                }
            }
            item { Text("${transfers.size} payment${if (transfers.size == 1) "" else "s"} settle the whole group instead of ${g.expenses.size}.", fontSize = 12.sp, color = Palette.muted) }
        }
        item { SectionHeader("Expenses", null, null) }
        if (g.expenses.isEmpty()) item { EmptyCard("No expenses yet", "Add one and it reaches everyone by SMS.") }
        items(g.expenses.sortedByDescending { it.day }) { e ->
            val myShare = Groups.split(e.amount, e.splitAmong.size).getOrNull(e.splitAmong.indexOf(Group.ME))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.card).clickable { disputing = e }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.desc.replaceFirstChar { it.uppercase() }, fontSize = 15.sp)
                    Text("${g.nameOf(e.paidBy)} paid ${Model.rupees(e.amount)} · ${Model.dayLabel(e.day)}", fontSize = 12.sp, color = Palette.muted)
                    if (e.unsyncedWith.isNotEmpty()) Text("Not on ${e.unsyncedWith.joinToString { g.nameOf(it) }}'s phone yet", fontSize = 11.sp, color = Palette.amber, modifier = Modifier.padding(top = 2.dp))
                    e.disputedBy?.let { Text("${g.nameOf(it)} ${if (it == Group.ME) "dispute" else "disputes"} this · not counted", fontSize = 11.sp, color = Palette.red, modifier = Modifier.padding(top = 2.dp)) }
                }
                Column(horizontalAlignment = Alignment.End) {
                    when {
                        myShare == null -> Text("not in it", fontSize = 12.sp, color = Palette.muted)
                        e.paidBy == Group.ME -> { Text("you lent", fontSize = 11.sp, color = Palette.green); Text(Model.rupees(e.amount - myShare), color = Palette.green, fontWeight = FontWeight.SemiBold) }
                        else -> { Text("your share", fontSize = 11.sp, color = Palette.red); Text(Model.rupees(myShare), color = Palette.red, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        item { SectionHeader("Members", null, null) }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card)) {
                val nets = g.nets()
                (listOf(Member(Group.ME, "You")) + g.members).forEachIndexed { i, m ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(m.name)
                        Spacer(Modifier.width(12.dp))
                        Text(m.name, modifier = Modifier.weight(1f))
                        val n = nets[m.id] ?: 0
                        Text(
                            when { n > 0 -> "gets ${Model.rupees(n)}"; n < 0 -> "pays ${Model.rupees(n)}"; else -> "settled" },
                            color = when { n > 0 -> Palette.green; n < 0 -> Palette.red; else -> Palette.muted }, fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddGroupExpenseScreen(id: String, back: () -> Unit) {
    val g = remember { Model.group(id) } ?: run { TopRow("Add expense", back); return }
    val ctx = LocalContext.current
    val everyone = listOf(Member(Group.ME, "You")) + g.members
    var amount by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var payer by remember { mutableStateOf(Group.ME) }
    var among by remember { mutableStateOf(everyone.map { it.id }.toSet()) }
    val total = amount.toDoubleOrNull()?.let { (it * 100).roundToLong() }
    val chosen = everyone.filter { it.id in among }
    val shares = total?.let { Groups.split(it, chosen.size) }
    // SMS: the payer's phone sends one SMS to each other person in the split (batched per person)
    val smsCount = if (payer == Group.ME) chosen.count { it.id != Group.ME } else 1
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { TopRow("Add to ${g.name}", back) }
        item {
            OutlinedTextField(
                amount, { amount = it }, label = { Text("Total amount (₹)") }, singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmall,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
            )
        }
        item { OutlinedTextField(desc, { desc = it }, label = { Text("What for") }, placeholder = { Text("Dinner at Thalassa") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item {
            Text("Paid by", fontSize = 13.sp, color = Palette.muted)
            FlowChips(everyone, { it.id == payer }) { payer = it.id }
        }
        item {
            Text("Split equally between", fontSize = 13.sp, color = Palette.muted)
            FlowChips(everyone, { it.id in among }) { m -> among = if (m.id in among && among.size > 1) among - m.id else among + m.id }
        }
        if (shares != null && total != null && total > 0) item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                chosen.forEachIndexed { i, m ->
                    Row { Text(m.name, modifier = Modifier.weight(1f)); Text(Model.rupees(shares[i])) }
                }
                HorizontalDivider(color = Palette.line, modifier = Modifier.padding(vertical = 6.dp))
                Text("Counts straight away for everyone in ${g.name}.", fontSize = 12.sp, color = Palette.muted)
                Text("Sends $smsCount SMS from this phone (${Store.smsLeftToday()} left today).", fontSize = 12.sp, color = if (smsCount > Store.smsLeftToday()) Palette.red else Palette.muted)
            }
        }
        item {
            Button(
                onClick = {
                    if (Store.demo) Toast.makeText(ctx, "Sample data: nothing sent", Toast.LENGTH_SHORT).show()
                    else { val t = total!!; val p = payer; val a = chosen.map { it.id }; val d = desc; Thread { Store.addGroupExpense(id.toInt(), p, a, t, d) }.start() }
                    back()
                },
                enabled = total != null && total > 0,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Add expense") }
        }
    }
}

@Composable
private fun FlowChips(members: List<Member>, selected: (Member) -> Boolean, onClick: (Member) -> Unit) {
    members.chunked(4).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            row.forEach { m -> Choice(m.name, selected(m)) { onClick(m) } }
        }
    }
}


// ---------- group stats ----------

@Composable
private fun GroupStatsSection(g: Group) {
    val today = app.contri.protocol.Codec.dayNumber(System.currentTimeMillis())
    val periods = remember(Store.financialYear, today) { Groups.periods(today, Store.financialYear) }
    var key by remember { mutableStateOf("year") }
    val p = periods.first { it.key == key }
    val st = remember(g, p) { Groups.stats(g, p, today) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Group stats", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            periods.forEach { Choice(it.label, it.key == key) { key = it.key } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Total spent", whole(st.spent), "${st.expenses} expense${if (st.expenses == 1) "" else "s"}", Modifier.weight(1f))
            StatTile("Paid back", whole(st.paidBack), "settled in this period", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Still owed", whole(st.stillOwed), if (st.stillOwed == 0L) "all settled" else "across the group, now", Modifier.weight(1f), if (st.stillOwed > 0) Palette.red else Palette.green)
            StatTile("Your share", whole(st.myShare), "you paid ${whole(st.myPaid)}", Modifier.weight(1f))
        }
        if (st.months.size > 1) MonthBars(st.months)
        if (st.expenses > 0) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card)) {
                st.topPayer?.let { (who, amt) -> Highlight("Paid the most", g.nameOf(who), whole(amt)) }
                HorizontalDivider(color = Palette.line)
                st.topSpender?.let { (who, amt) -> Highlight("Spent the most", g.nameOf(who), whole(amt)) }
                    ?: st.evenSpend?.let { Highlight("Spent the most", "Everyone about the same", "${whole(it)} each") }
                HorizontalDivider(color = Palette.line)
                st.busiestPair?.let { (a, b, amt) -> Highlight("Busiest pair", "${g.nameOf(a)} and ${g.nameOf(b)}", whole(amt)) }
            }
        } else Text("No expenses in ${p.label}.", fontSize = 13.sp, color = Palette.muted)
        Text(
            "Stats stay after everyone settles up. Year runs ${if (Store.financialYear) "April to March" else "January to December"} (change in Settings).",
            fontSize = 12.sp, color = Palette.muted,
        )
    }
}

@Composable
private fun StatTile(label: String, value: String, sub: String, modifier: Modifier = Modifier, valueColor: Color = Palette.ink) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(Palette.card).padding(14.dp)) {
        Text(label, fontSize = 12.sp, color = Palette.muted)
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = valueColor, maxLines = 1)
        Text(sub, fontSize = 11.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Highlight(label: String, who: String, amount: String) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp, color = Palette.muted)
            Text(who, fontSize = 16.sp)
        }
        Text(amount, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MonthBars(months: List<Pair<String, Long>>) {
    val max = (months.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.card).padding(14.dp)) {
        Text("Spent per month", fontSize = 12.sp, color = Palette.muted)
        Row(Modifier.fillMaxWidth().height(110.dp).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            months.forEachIndexed { i, (label, amt) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    val h = (80f * amt / max).coerceAtLeast(if (amt > 0) 3f else 0f)
                    Box(Modifier.fillMaxWidth().height(h.dp).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (i == months.lastIndex) Palette.ink else Palette.chip))
                    Text(label, fontSize = 11.sp, color = Palette.muted)
                }
            }
        }
    }
}

/** Stats show whole rupees. */
private fun whole(minor: Long) = Model.rupees((minor + 50) / 100 * 100)


// ---------- paste a Contri message (arrived as RCS chat, WhatsApp, ...) ----------

@Composable
private fun PasteButton() {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("Paste a Contri message") }
    Text(
        "If a message came as a chat message instead of SMS, copy its text (with #C1…) and paste it here.",
        fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(top = 4.dp),
    )
    if (open) PasteDialog { open = false }
}

@Composable
private fun PasteDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val people = remember { Store.peerIds().map { it to Store.label(it) } }
    var text by remember { mutableStateOf(clip.getText()?.text?.takeIf { it.contains("#C") } ?: "") }
    var from by remember { mutableStateOf(people.singleOrNull()?.first ?: people.firstOrNull()?.first) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Paste a Contri message") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(text, { text = it }, label = { Text("Message text") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
                Text("From", fontSize = 13.sp, color = Palette.muted)
                people.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { (id, name) -> Choice(name, id == from) { from = id } } }
                }
                if (people.isEmpty()) Text("Add the person first.", color = Palette.red, fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button(onClick = {
                val f = from ?: return@Button
                val t = text
                Thread {
                    val ok = Store.pasteMessage(f, t)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        Toast.makeText(ctx, if (ok) "Imported" else "Not a Contri message from ${Store.label(f)}", Toast.LENGTH_LONG).show()
                        if (ok) close()
                    }
                }.start()
            }, enabled = text.contains("#C") && from != null) { Text("Import") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}


@Composable
private fun NewGroupDialog(close: () -> Unit) {
    val people = remember { Store.peerIds().map { it to Store.label(it) } }
    var name by remember { mutableStateOf("") }
    var members by remember { mutableStateOf(people.map { it.first }.toSet()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("New group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Group name") }, placeholder = { Text("Goa trip") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Members", fontSize = 13.sp, color = Palette.muted)
                people.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (id, n) -> Choice(n, id in members) { members = if (id in members) members - id else members + id } }
                    }
                }
                if (people.isEmpty()) Text("Add people first.", color = Palette.red, fontSize = 13.sp)
                Text("Each member gets an invite by SMS (${members.size} SMS). Once they join, they get every expense in the group.", fontSize = 12.sp, color = Palette.muted)
            }
        },
        confirmButton = {
            Button(onClick = { val n = name; val m = members.toList(); Thread { Store.createGroup(n, m) }.start(); close() }, enabled = name.isNotBlank() && members.isNotEmpty()) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
