package no.aura.launcher

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import no.aura.box.I18n
import no.aura.box.Language
import no.aura.box.t
import no.aura.box.ui.LocalAuraAppearance
import no.aura.box.ui.auraBackdrop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.os.v2.mediaserver.*
import no.aura.os.v2.ultramax.UltraCode

internal data class SettingsInputModel(
    val value: String,
    val draft: String = value,
    val editing: Boolean = false,
    val secret: Boolean = false,
) {
    val displayValue: String get() = if (secret && value.isNotEmpty()) "••••••••" else value
    fun begin() = copy(draft = value, editing = true)
    fun type(text: String) = copy(draft = text)
    fun cancel() = copy(draft = value, editing = false)
    fun save() = copy(value = draft, editing = false)
}

private enum class SettingsSection(private val labelKey: String) {
    General("General & interface"), Store("AuraStore"), Plugins("Plugins"), Playback("Playback"), Core("AuraCore & Sync"),
    Connections("Connections"), Users("Users & filters"), About("System & About");

    val label get() = t(labelKey)
}

internal enum class TvNavDesign(val label: String) {
    TextAndIcons("Text + icon"), TextOnly("Text only"), IconsOnly("Icons only"),
}

internal enum class TvAmpDesign(val label: String) {
    Widescreen("16:9"), InfoCards("Info cards"),
}

@Composable
internal fun SettingsPanel(
    playback: PlaybackSettings, tmdbConnected: Boolean, tvHistory: TvHistory, modules: ModuleSettings,
    tvEnabled: Boolean, canManageTvAccess: Boolean, setTvAccess: (Boolean) -> Unit, openPlugins: Boolean = false, onLanguageChange: (Language) -> Unit,
    onEditMenu: () -> Unit, onEditHome: () -> Unit, onEditFavoriteApps: () -> Unit, onApproveApps: (() -> Unit)?,
    navDesign: TvNavDesign, onNavDesignChange: (TvNavDesign) -> Unit,
    ampDesign: TvAmpDesign, onAmpDesignChange: (TvAmpDesign) -> Unit,
    auraAmpWidgetsEnabled: Boolean, onToggleAuraAmpWidgets: (Boolean) -> Unit,
    weatherCity: String, onWeatherCityChange: (String) -> Unit, playbackOptions: @Composable () -> Unit,
    syncSettings: @Composable () -> Unit, localSyncSettings: @Composable () -> Unit, connectSettings: @Composable () -> Unit, auraStore: @Composable () -> Unit, plugins: @Composable () -> Unit, installedPluginCount: Int, close: () -> Unit,
) {
    val servers = LocalMediaServers.current ?: return
    val simkl = LocalSimkl.current
    val auraCore = LocalAuraCore.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(playback) { playback.refresh() }
    var current by remember { mutableStateOf<ServerKind?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val profiles = LocalProfiles.current
    val owner = profiles?.mayCreate() == true
    val sections = if (owner) SettingsSection.entries else listOf(SettingsSection.General, SettingsSection.Playback, SettingsSection.About)
    var section by remember(owner) { mutableStateOf(when {
        owner && openPlugins -> SettingsSection.Plugins
        else -> SettingsSection.General
    }) }
    var generalDetail by remember { mutableStateOf<GeneralDetail?>(null) }
    val categories = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val density = LocalDensity.current
    Dialog(onDismissRequest = { if (current != null) current = null else close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * .82f, density.fontScale),
            no.aura.box.ui.LocalStrongDpadFocus provides true) {
            Column(Modifier.fillMaxSize().auraBackdrop(LocalAuraAppearance.current).padding(horizontal = 30.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t("Settings"), fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
                        Text("AuraOS", color = SettingsMuted, fontSize = 20.sp)
                    }
                    var closeFocused by remember { mutableStateOf(false) }
                    Text(t("Back to close"), color = if (closeFocused) Orange else SettingsMuted, fontSize = 15.sp,
                        modifier = Modifier.onFocusChanged { closeFocused = it.isFocused }
                            .clickable(role = Role.Button, onClick = close).padding(10.dp))
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(
                        Modifier.width(214.dp).fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(end = 4.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        sections.forEach { option ->
                            SettingsCategory(option.label, section == option,
                                Modifier.focusRequester(categories.getValue(option))) {
                                section = option
                                current = null
                                generalDetail = null
                            }
                        }
                    }
                    key(section) {
                        LazyColumn(Modifier.weight(1f).fillMaxHeight()
                            .focusProperties { left = categories.getValue(section) },
                            contentPadding = PaddingValues(end = 6.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item {
                                Text(if (section == SettingsSection.Store) t("AuraStore & modules") else section.label,
                                    fontSize = 29.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            when (section) {
                                SettingsSection.Store -> item { auraStore() }
                                SettingsSection.Plugins -> item { plugins() }
                                SettingsSection.Core -> {
                                    if (profiles?.active == "main") item { SettingsCard("AuraSync") { localSyncSettings() } }
                                    if (auraCore != null && profiles?.active == "main") {
                                        item { SettingsCard("AuraCore") { no.aura.corelink.AuraCoreSettings(auraCore, ::findAuraCore) } }
                                        item { SettingsCard(t("AuraCore backup and sync")) { syncSettings() } }
                                        if (auraCore.server != null) item {
                                            SettingsCard(t("AuraCore maintenance")) { AuraCoreMaintenance(auraCore) }
                                        }
                                        item { connectSettings() }
                                    } else item { Text(t("AuraCore is managed by the main profile.")) }
                                }

                                SettingsSection.Playback -> {
                                    item { playbackOptions() }
                                    item {
                                        SettingsCard(t("Smart Playback")) {
                                            no.aura.box.ui.SmartPlaybackOptions(
                                                no.aura.box.LocalPlatform.current.store, "smartPlayback.${profiles?.active ?: "main"}."
                                            )
                                        }
                                    }
                                    if (owner) item {
                                        SettingsCard(t("True black bars")) {
                                            SettingsToggle(t("True black bars"), playback.trueBlackBars, playback::updateTrueBlackBars)
                                        }
                                    }
                                    if (owner) item {
                                        SettingsCard("Android TV") {
                                            Text(when {
                                                !canManageTvAccess -> "Delt seerhistorikk er tilgjengelig i hovedprofilen."
                                                !tvEnabled -> "Viser historikk fra AuraBox og eventuelt SIMKL."
                                                tvHistory.blocked -> "Android TV har ikke gitt tilgang til delt seerhistorikk."
                                                tvHistory.items.isEmpty() -> "Ingen delte titler fra andre TV-apper akkurat nå."
                                                else -> "%d titler tilgjengelig fra Android TV.".format(tvHistory.items.size)
                                            }, color = Color.LightGray)
                                            if (canManageTvAccess) {
                                                SettingsToggle("Vis historikk fra Android TV", tvEnabled, setTvAccess)
                                                if (tvEnabled && tvHistory.blocked) Pill(t("Request access")) { setTvAccess(true) }
                                            }
                                        }
                                    }
                                }
                                SettingsSection.General -> {
                                    item { SettingsHeading(t("Interface & system")) }
                                    item { SettingsRow(t("Menu editor"), open = onEditMenu) }
                                    item { SettingsRow(t("Customize Home"), open = onEditHome) }
                                    item {
                                        SettingsCard(t("Menu design")) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TvNavDesign.entries.forEach { design ->
                                                    FilterButton(t(design.label), navDesign == design) { onNavDesignChange(design) }
                                                }
                                            }
                                        }
                                    }
                                    if (owner) item {
                                        SettingsCard(t("AuraAmp widget design")) {
                                            SettingsToggle(t("Show AuraAmp widgets"), auraAmpWidgetsEnabled, onToggleAuraAmpWidgets)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TvAmpDesign.entries.forEach { design ->
                                                    FilterButton(t(design.label), ampDesign == design) { onAmpDesignChange(design) }
                                                }
                                            }
                                        }
                                    }
                                    item { SettingsRow(t("Favorite apps"), open = onEditFavoriteApps) }
                                    onApproveApps?.let { item { SettingsRow(t("Approved apps for children"), open = it) } }
                                    item {
                                        SettingsRow(t("Language"), I18n.language.native) {
                                            generalDetail = generalDetail.toggle(GeneralDetail.Language)
                                        }
                                    }
                                    if (generalDetail == GeneralDetail.Language) item {
                                        SettingsCard(t("Language")) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Language.entries.forEach { language ->
                                                    FilterButton(language.native, I18n.language == language) { onLanguageChange(language) }
                                                }
                                            }
                                        }
                                    }
                                    if (owner && profiles?.active == "main") item {
                                        SettingsRow(t("Android system settings")) {
                                            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                                                .onFailure {
                                                    Toast.makeText(context, t("Could not open Android settings."), Toast.LENGTH_SHORT).show()
                                                }
                                        }
                                    }
                                    if (owner) {
                                        item {
                                            SettingsRow(t("Home app")) { generalDetail = generalDetail.toggle(GeneralDetail.Launcher) }
                                        }
                                        if (generalDetail == GeneralDetail.Launcher) item {
                                            SettingsCard(t("Home app")) { HomeSettings() }
                                        }
                                    }
                                    item {
                                        SettingsRow(t("Weather by the clock"), weatherCity.ifBlank { null }) {
                                            generalDetail = generalDetail.toggle(GeneralDetail.Weather)
                                        }
                                    }
                                    if (generalDetail == GeneralDetail.Weather) item {
                                        SettingsCard(t("Weather by the clock")) {
                                            SettingsField(t("City"), weatherCity, change = onWeatherCityChange)
                                        }
                                    }
                                    if (owner) {
                                        val flags = modules.flags
                                        val enabledModules = listOf(flags.auraLibrary, flags.anime, flags.live).count { it }
                                        val core = auraCore?.server
                                        item { SettingsHeading(t("Quick status")) }
                                        item {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                SettingsStatus("AuraCore",
                                                    t(if (core == null) "Disconnected" else "Paired"),
                                                    Modifier.weight(1f), connected = core != null)
                                                SettingsStatus(t("Active plugins"), t("%s modules · %s source plugins", enabledModules, installedPluginCount),
                                                    Modifier.weight(1f))
                                            }
                                        }
                                    } else item {
                                        SettingsCard(t("Modules")) {
                                            SettingsToggle("Anime", modules.flags.anime, modules::setAnime)
                                            SettingsToggle("AuraLive", modules.flags.live, modules::setLive)
                                            SettingsToggle("AuraLibrary", modules.flags.auraLibrary, modules::setAuraLibrary)
                                            Text(t("Requires AuraCore"), color = SettingsMuted, fontSize = 13.sp)
                                        }
                                    }
                                }
                                SettingsSection.Users -> item {
                                    if (profiles != null) SettingsCard("Lokale profiler") { ProfileControls(profiles, manage = true) }
                                }
                                SettingsSection.About -> {
                                    item {
                                        SettingsCard("AuraOS · Aura System") {
                                            Text("AuraOS samler film, serier, musikk og live-innhold i én TV-opplevelse.")
                                            Text(t("Version %s · Build %s", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                                            Text("Oppdateringer installeres med et nytt AuraOS-bygg.", color = Color.LightGray)
                                        }
                                    }
                                    if (owner) item {
                                        SettingsCard(t("Connection status")) {
                                            Text(if (tmdbConnected) "TMDB · Katalog lastet" else "TMDB · Katalogen er ikke lastet")
                                            Text("AuraMax · " + if (playback.connected) t("Connected") else t("Disconnected"))
                                            Text("SIMKL · " + if (simkl?.connected == true) t("Connected") else t("Disconnected"))
                                            listOf(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN).forEach { kind ->
                                                val names = servers.accounts.filter { it.kind == kind }.joinToString { it.serverName }
                                                Text("${kind.title} · " + names.ifEmpty { t("Disconnected") })
                                            }
                                        }
                                    }

                                }
                                SettingsSection.Connections -> if (current != null) item(key = current) {
                                    ConnectServer(current ?: return@item, servers) { current = null }
                                } else {
                                    if (simkl != null && profiles?.active == "main") item("simkl") { SettingsCard("SIMKL") { SimklSettings(simkl) } }
                                    listOf(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN).forEach { kind ->
                                        item(kind) {
                                            SettingsCard(kind.title) {
                                                val accounts = servers.accounts.filter { it.kind == kind }
                                                if (accounts.isEmpty()) Text(t("No connection"), color = Color.LightGray)
                                                accounts.forEach { account ->
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                        Text("${account.serverName} · ${account.userName}", Modifier.weight(1f))
                                                        Pill(t("Disconnect")) {
                                                            scope.launch {
                                                                notice = if (servers.remove(account)) null else t("Could not remove the connection.")
                                                            }
                                                        }
                                                    }
                                                }
                                                Pill(if (kind == ServerKind.PLEX) t("Connect with PIN") else t("Connect")) {
                                                    notice = null
                                                    current = kind
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            notice?.let { status -> item { Text(status, color = Color.LightGray) } }
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; categories.getValue(section).requestFocus() }
        }
    }
}

private val SettingsFocusStroke = Color(0xFFFFC99D)
private val SettingsFocusFill = Color(0xFF49342A)
private val SettingsMuted = Color(0xFFB1B8BD)
private enum class GeneralDetail { Language, Launcher, Weather }
private fun GeneralDetail?.toggle(detail: GeneralDetail) = detail.takeUnless { it == this }

@Composable
private fun SettingsCategory(label: String, active: Boolean, modifier: Modifier = Modifier, select: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
        .background(if (focused) SettingsFocusFill else if (active) SurfaceColor else Color.Transparent)
        .border(3.dp, if (focused) SettingsFocusStroke else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.semantics { selected = active }
        .clickable(role = Role.Tab, onClick = select), contentAlignment = Alignment.CenterStart) {
        if (active) Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxHeight().width(4.dp).background(Orange))
        }
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            color = if (active || focused) Color.White else SettingsMuted, fontSize = 16.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2)
    }
}

@Composable
private fun SettingsHeading(label: String) {
    Text(label, Modifier.padding(top = 8.dp), color = SettingsMuted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SettingsRow(label: String, value: String? = null, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(if (focused) SettingsFocusFill else SurfaceColor)
        .border(3.dp, if (focused) SettingsFocusStroke else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.clickable(role = Role.Button, onClick = open)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = Color.White, fontSize = 17.sp)
        if (value != null) Text(value, color = SettingsMuted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("›", color = SettingsMuted, fontSize = 22.sp)
    }
}

@Composable
private fun SettingsStatus(title: String, value: String, modifier: Modifier, connected: Boolean? = null) {
    Column(modifier.background(SurfaceColor, RoundedCornerShape(12.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected != null) Box(Modifier.size(8.dp).background(
                if (connected) Color(0xFF8CE1C4) else SettingsMuted, androidx.compose.foundation.shape.CircleShape))
            Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(value, color = SettingsMuted, fontSize = 14.sp)
    }
}

@Composable
private fun SettingsToggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(if (focused) SettingsFocusFill else Color.Transparent)
        .border(3.dp, if (focused) SettingsFocusStroke else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.toggleable(enabled, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 9.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        Switch(enabled, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Orange))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().background(SurfaceColor, shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
internal fun UltraMaxSection(playback: PlaybackSettings) {
    no.aura.box.UltraMaxPluginCard(playback.ultraMax, codeField = { value, change ->
        SettingsField(t("UltraMax code (8 characters)"), value, { input -> change(input.take(UltraCode.LENGTH)) }, secret = true)
    }, connect = playback::connect, disconnect = playback::disconnect)
}

@Composable
private fun ConnectServer(kind: ServerKind, servers: MediaServers, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    SettingsCard("Koble til ${kind.title}") {
        if (kind == ServerKind.PLEX) PlexConnect(servers, focus, close)
        else ServerPasswordConnect(kind, servers, focus, close)
        Pill(t("Cancel"), onClick = close)
    }
}

@Composable
private fun ServerPasswordConnect(kind: ServerKind, servers: MediaServers, focus: FocusRequester, close: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var approval by remember(address) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    SettingsField("Serveradresse", address, { address = it.take(ServerAddress.MAX); status = null }, focus)
    SettingsField(t("Username"), user, { user = it.take(128) })
    SettingsField(t("Password"), password, { password = it.take(256) }, secret = true)
    LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
    if (approval) {
        Text("Serveren bruker HTTP på hjemmenettet. Innloggingen sendes ukryptert på dette nettverket.", color = Color.LightGray)
    }
    Pill(if (busy) t("Connecting …") else if (approval) "Godta HTTP og koble til" else t("Connect")) {
        if (!busy) when (val parsed = ServerAddress.parse(address, approval)) {
            is ServerAddress.Parse.NeedsLanHttpApproval -> approval = true
            is ServerAddress.Parse.Rejected -> status = parsed.reason
            is ServerAddress.Parse.Ok -> scope.launch {
                busy = true
                when (val result = servers.signIn(kind, parsed.address, approval, user.trim(), password)) {
                    is MediaResult.Failure -> status = result.error.message()
                    is MediaResult.Ok -> if (servers.add(result.value)) close() else {
                        status = t("Could not save the connection.")
                    }
                }
                busy = false
            }
        }
    }
    status?.let { Text(it, color = Color.LightGray) }
}

@Composable
internal fun SettingsField(
    label: String, value: String, change: (String) -> Unit,
    focus: FocusRequester? = null, secret: Boolean = false,
) {
    TvSettingsField(label, value, change, focus, secret)
}

@Composable
internal fun TvSettingsField(
    label: String,
    value: String,
    change: (String) -> Unit,
    focus: FocusRequester? = null,
    secret: Boolean = false,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(value, editing) { mutableStateOf(value) }
    val rowFocus = focus ?: remember { FocusRequester() }
    val inputFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(48.dp).background(if (focused) SettingsFocusFill else Color(0x55172127), shape)
        .border(if (focused) 3.dp else 1.dp, if (focused) SettingsFocusStroke else Color(0x45FFFFFF), shape)
        .focusRequester(rowFocus).onFocusChanged { focused = it.isFocused }
        .clickable { draft = value; editing = true }.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.LightGray)
        Text(if (secret && value.isNotEmpty()) "••••••••" else value.ifBlank { t("Select to type") },
            color = if (value.isBlank()) Color(0xFF87939A) else Color.White, maxLines = 1)
    }
    if (editing) SettingsEditDialog(label, draft, { draft = it }, secret,
        save = {
            change(draft)
            editing = false
            scope.launch { withFrameNanos { }; rowFocus.requestFocus() }
        }, cancel = {
            editing = false
            scope.launch { withFrameNanos { }; rowFocus.requestFocus() }
        }, inputFocus = inputFocus)
}

@Composable
internal fun SettingsEditDialog(
    label: String,
    value: String,
    change: (String) -> Unit,
    secret: Boolean,
    save: () -> Unit,
    cancel: () -> Unit,
    inputFocus: FocusRequester = remember { FocusRequester() },
) {
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(560.dp).background(SurfaceColor, RoundedCornerShape(10.dp))
            .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(label, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(value, change, Modifier.fillMaxWidth().focusRequester(inputFocus),
                singleLine = true, shape = RoundedCornerShape(10.dp),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(t("Save"), primary = true, onClick = save)
                Pill(t("Cancel"), onClick = cancel)
            }
        }
        LaunchedEffect(Unit) { withFrameNanos { }; inputFocus.requestFocus() }
    }
}

@Composable
private fun PlexConnect(servers: MediaServers, focus: FocusRequester, close: () -> Unit) {
    val plex = servers.service.plex
    val scope = rememberCoroutineScope()
    var request by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf<PlexPin?>(null) }
    var owner by remember { mutableStateOf<PlexUser?>(null) }
    var selectedUser by remember { mutableStateOf<PlexUser?>(null) }
    var homeUsers by remember { mutableStateOf<List<PlexHomeUser>>(emptyList()) }
    var protectedUser by remember { mutableStateOf<PlexHomeUser?>(null) }
    var profilePin by remember { mutableStateOf("") }
    var available by remember { mutableStateOf<List<PlexServer>>(emptyList()) }
    var status by remember { mutableStateOf("Henter koblingskode …") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        link = null
        val pin = when (val result = plex.createPin()) {
            is MediaResult.Failure -> { status = result.error.message(); return@LaunchedEffect }
            is MediaResult.Ok -> result.value
        }
        link = pin
        status = "Venter på godkjenning i Plex"
        while (true) {
            delay(2_000)
            when (val result = plex.checkPin(pin)) {
                is MediaResult.Ok -> {
                    owner = result.value
                    homeUsers = plex.homeUsers(result.value)
                    status = t("Choose a Plex user")
                    break
                }
                is MediaResult.Failure -> if (result.error != MediaError.PENDING) {
                    link = null
                    status = result.error.message()
                    break
                }
            }
        }
    }
    fun useUser(user: PlexUser) {
        if (busy) return
        scope.launch {
            busy = true
            selectedUser = user
            status = "Henter servere …"
            when (val result = plex.servers(user)) {
                is MediaResult.Failure -> status = result.error.message()
                is MediaResult.Ok -> {
                    available = result.value
                    status = if (available.isEmpty()) "Ingen Plex-servere tilgjengelige for denne brukeren." else "Velg server"
                }
            }
            busy = false
        }
    }
    fun switch(user: PlexUser, member: PlexHomeUser, pin: String) {
        if (busy) return
        scope.launch {
            busy = true
            val result = plex.switchHomeUser(user, member, pin)
            busy = false
            when (result) {
                is MediaResult.Failure -> status = result.error.message()
                is MediaResult.Ok -> {
                    protectedUser = null
                    profilePin = ""
                    useUser(result.value)
                }
            }
        }
    }
    when {
        selectedUser != null -> {
            Text("Bruker · ${selectedUser?.name}")
            available.forEach { server ->
                Pill(server.name) {
                    val user = selectedUser ?: return@Pill
                    if (!busy) scope.launch {
                        busy = true
                        status = "Kobler til ${server.name} …"
                        when (val result = plex.connect(user, server, allowLanHttp = false)) {
                            is MediaResult.Failure -> status = result.error.message()
                            is MediaResult.Ok -> if (servers.add(result.value)) close()
                                else { status = "Kunne ikke lagre Plex-tilkoblingen." }
                        }
                        busy = false
                    }
                }
            }
            Pill(t("Choose another user")) { if (!busy) { selectedUser = null; available = emptyList(); status = t("Choose a Plex user") } }
        }
        owner != null -> {
            val account = owner ?: return
            Pill(account.name, modifier = Modifier.focusRequester(focus)) { useUser(account) }
            homeUsers.filterNot { it.id == account.id }.forEach { member ->
                Pill(member.name) {
                    if (member.protected) { protectedUser = member; profilePin = "" }
                    else switch(account, member, "")
                }
            }
            protectedUser?.let { member ->
                SettingsField("PIN for ${member.name}", profilePin, { profilePin = it.filter(Char::isDigit).take(4) }, secret = true)
                Pill(t("Use profile")) { switch(account, member, profilePin) }
            }
        }
        link != null -> {
            Text("Gå til plex.tv/link på mobilen og skriv inn koden.")
            Text(link?.code.orEmpty(), fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        request >= 0 -> Pill(t("Request a new code")) { request++ }
    }
    Text(status, color = Color.LightGray)
}
