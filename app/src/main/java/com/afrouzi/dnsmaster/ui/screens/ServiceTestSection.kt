package com.afrouzi.dnsmaster.ui.screens

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.afrouzi.dnsmaster.core.network.DnsLeakTester
import com.afrouzi.dnsmaster.data.repository.DnsRepository
import com.afrouzi.dnsmaster.data.servicetest.*
import com.afrouzi.dnsmaster.model.DnsItem
import com.afrouzi.dnsmaster.model.VpnConnectionState
import com.afrouzi.dnsmaster.service.DnsVpnService
import com.afrouzi.dnsmaster.theme.*
import com.afrouzi.dnsmaster.ui.components.IosGroupedCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class InstalledApp(val packageName: String, val name: String)

/** Tests which DNS servers make a game or service usable, and shows latency to game regions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServiceTestSection(
    repository: DnsRepository,
    servers: List<DnsItem>,
    onConnect: (DnsItem) -> Unit,
    isPersian: Boolean
) {
    fun t(fa: String, en: String) = if (isPersian) fa else en

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorded by repository.recordedServicesFlow.collectAsState(initial = emptyList())
    val recording by DnsRepository.hostRecording.collectAsState()
    val connectionState by DnsRepository.connectionState.collectAsState()

    var selectedId by rememberSaveable { mutableStateOf(ServiceCatalog.games.first().id) }
    val service = (recorded + ServiceCatalog.games + ServiceCatalog.services).find { it.id == selectedId }
        ?: ServiceCatalog.games.first()

    var job by remember { mutableStateOf<Job?>(null) }
    var results by remember { mutableStateOf<List<DnsServiceResult>>(emptyList()) }
    var testedService by remember { mutableStateOf<CheckService?>(null) }
    var intercepted by remember { mutableStateOf(false) }
    var expandedId by remember { mutableStateOf<String?>(null) }

    val runTest: () -> Unit = {
        results = emptyList()
        testedService = service
        expandedId = null
        job = scope.launch {
            try {
                intercepted = DnsLeakTester.isPort53Intercepted()
                ServiceTester().test(service, servers).collect { results = results + it }
            } finally {
                job = null
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IosGroupedCard(cornerRadius = 18.dp) {
            Column(Modifier.padding(16.dp)) {
                Title(t("کدام DNS این سرویس را باز می‌کند؟", "Which DNS opens this service?"))
                Hint(
                    t(
                        "برنامه با هر DNS نشانی سرورهای سرویس را می‌گیرد، واقعاً به آن‌ها وصل می‌شود و پاسخشان را بررسی می‌کند.",
                        "Looks up the service's servers with every DNS, really connects to them and checks what they answer."
                    )
                )
                val groups = listOf(
                    t("بازی‌های ضبط‌شده روی این گوشی", "Recorded on this phone") to recorded,
                    t("بازی", "Games") to ServiceCatalog.games,
                    t("سرویس", "Services") to ServiceCatalog.services
                )
                for ((label, items) in groups) {
                    if (items.isEmpty()) continue
                    Spacer(Modifier.height(10.dp))
                    Hint(label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (item in items) {
                            FilterChip(
                                selected = item.id == service.id,
                                enabled = job == null,
                                onClick = { selectedId = item.id },
                                label = { Text(item.name(isPersian), fontSize = 12.sp) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { job?.cancel() ?: runTest() },
                    enabled = recording == null,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AppleBlue, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) {
                    Text(
                        if (job != null) t("توقف (${results.size} از ${servers.size})", "Stop (${results.size} of ${servers.size})")
                        else t("تست ${service.nameFa}", "Test ${service.nameEn}")
                    )
                }
                if (service.isRecorded && job == null) {
                    TextButton(onClick = { scope.launch { repository.deleteRecordedService(service.id) } }) {
                        Text(t("حذف این بازی از فهرست", "Remove this game"), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        val tested = testedService
        if (tested != null && results.isNotEmpty()) {
            ResultsCard(tested, results, intercepted, job != null, expandedId, { expandedId = it }, onConnect, isPersian)
        }

        RecordingCard(repository, recording, connectionState, context, isPersian) { selectedId = it }
        RegionPingCard(isPersian)
    }
}

@Composable
private fun ResultsCard(
    service: CheckService,
    results: List<DnsServiceResult>,
    intercepted: Boolean,
    isRunning: Boolean,
    expandedId: String?,
    onExpand: (String?) -> Unit,
    onConnect: (DnsItem) -> Unit,
    isPersian: Boolean
) {
    fun t(fa: String, en: String) = if (isPersian) fa else en
    val ranked = remember(service, results) { ServiceTester.rank(service, results) }

    IosGroupedCard(cornerRadius = 18.dp) {
        Column(Modifier.padding(16.dp)) {
            if (!isRunning) {
                val best = ranked.first()
                Title(
                    when (best.verdict) {
                        ServiceVerdict.WORKS -> t(
                            "پیشنهاد برای ${service.nameFa}: ${best.result.dns.name}",
                            "Best for ${service.nameEn}: ${best.result.dns.name}"
                        )
                        ServiceVerdict.PARTIAL -> t(
                            "هیچ DNSی همهٔ سرورهای ${service.nameFa} را باز نکرد؛ بهترین: ${best.result.dns.name}",
                            "No DNS opened every server of ${service.nameEn}; closest: ${best.result.dns.name}"
                        )
                        else -> t(
                            "با هیچ‌کدام از این DNSها ${service.nameFa} باز نشد",
                            "None of these DNS servers opened ${service.nameEn}"
                        )
                    }
                )
                Hint(
                    t(
                        "تست، ورود و دسترسی به سرویس را می‌سنجد. پینگ داخل مسابقه به سرور همان مسابقه و اینترنت شما بستگی دارد.",
                        "This tests login and access. Ping inside a match depends on that match's server and your internet provider."
                    )
                )
                val neverOpened = service.endpoints.filter { e ->
                    results.none { r -> r.endpoints.any { it.endpoint == e && it.status == EndpointStatus.OK } }
                }
                if (neverOpened.isNotEmpty() && neverOpened.size < service.endpoints.size) {
                    Hint(
                        t(
                            "با هیچ DNSی باز نشد (ممکن است مشکل از خود سرور باشد، نه تحریم): ",
                            "Opened with no DNS (possibly the server itself, not a sanction): "
                        ) + neverOpened.joinToString { it.host }
                    )
                }
            }
            if (intercepted) {
                Text(
                    t(
                        "اینترنت شما درخواست‌های DNS را دستکاری می‌کند و به‌جای سرورها پاسخ می‌دهد؛ نتیجهٔ DNSها ممکن است یکسان یا نادرست باشد.",
                        "Your network answers DNS queries in place of the servers, so results may be identical or wrong."
                    ),
                    fontSize = 12.sp, color = AppleOrange
                )
            }
            for (item in ranked) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), thickness = 0.5.dp)
                val id = item.result.dns.id
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onExpand(if (expandedId == id) null else id) }
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.result.dns.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        val (label, color) = when (item.verdict) {
                            ServiceVerdict.WORKS -> t("باز می‌شود", "Works") to AppleGreen
                            ServiceVerdict.PARTIAL ->
                                t("ناقص: ${item.okCount} از ${item.totalCount}", "Partial: ${item.okCount} of ${item.totalCount}") to AppleOrange
                            ServiceVerdict.BLOCKED -> t("تحریم (۴۰۳)", "Refused (403)") to AppleRed
                            ServiceVerdict.FAILED -> t("باز نمی‌شود", "Does not open") to AppleRed
                            ServiceVerdict.DNS_DOWN -> t("این DNS پاسخ نمی‌دهد", "This DNS does not answer") to AppleGray
                        }
                        val latency = item.connectMs?.let { t(" • اتصال $it میلی‌ثانیه", " • connects in $it ms") }.orEmpty()
                        Text(label + latency, fontSize = 12.sp, color = color)
                    }
                    if (item.okCount > 0) {
                        TextButton(onClick = { onConnect(item.result.dns) }) { Text(t("اتصال", "Connect")) }
                    }
                }
                if (expandedId == id) {
                    for (e in item.result.endpoints) {
                        Text(
                            "${e.endpoint.host}\n${describe(e, isPersian)}",
                            fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun describe(result: EndpointResult, isPersian: Boolean): String {
    fun t(fa: String, en: String) = if (isPersian) fa else en
    val status = when (result.status) {
        EndpointStatus.OK -> t("باز", "open")
        EndpointStatus.FORBIDDEN -> t("دسترسی رد شد", "access refused")
        EndpointStatus.FILTERED -> t("نشانی مسدود برگردانده شد", "blocked address returned")
        EndpointStatus.NO_ADDRESS -> t("نشانی پیدا نشد", "no address found")
        EndpointStatus.DNS_SILENT -> t("DNS پاسخ نداد", "DNS did not answer")
        EndpointStatus.UNREACHABLE -> t("سرور پاسخ نداد", "server did not answer")
        EndpointStatus.TLS_FAILED -> t("اتصال امن برقرار نشد", "secure connection failed")
        EndpointStatus.SERVER_ERROR -> t("خطای سرور", "server error")
    }
    return listOfNotNull(status, result.httpCode?.let { "HTTP $it" }, result.ip, result.connectMs?.let { "$it ms" })
        .joinToString(" • ")
}

/** Records the hosts a game looks up, for games whose servers are not publicly known. */
@Composable
private fun RecordingCard(
    repository: DnsRepository,
    recording: HostRecording?,
    connectionState: VpnConnectionState,
    context: Context,
    isPersian: Boolean,
    onRecorded: (String) -> Unit
) {
    fun t(fa: String, en: String) = if (isPersian) fa else en
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<InstalledApp?>(null) }
    var wasConnected by rememberSaveable { mutableStateOf(false) }
    var nothingRecorded by remember { mutableStateOf(false) }

    fun start(app: InstalledApp) {
        wasConnected = connectionState == VpnConnectionState.CONNECTED
        nothingRecorded = false
        context.startService(
            Intent(context, DnsVpnService::class.java)
                .setAction(DnsVpnService.ACTION_START_RECORDING)
                .putExtra(DnsVpnService.EXTRA_PACKAGE, app.packageName)
                .putExtra(DnsVpnService.EXTRA_APP_NAME, app.name)
        )
        context.packageManager.getLaunchIntentForPackage(app.packageName)?.let { context.startActivity(it) }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val app = pending
        pending = null
        if (app != null && VpnService.prepare(context) == null) start(app)
    }

    IosGroupedCard(cornerRadius = 18.dp) {
        Column(Modifier.padding(16.dp)) {
            Title(t("تست هر بازی دیگر", "Test any other game"))
            if (recording == null) {
                Hint(
                    t(
                        "برای کالاف دیوتی موبایل، ای‌فوتبال، پابجی و بقیه: بازی را کامل ببندید و اینجا انتخابش کنید. برنامه آن را باز می‌کند و فقط نام سرورهایی را که بازی صدا می‌زند روی همین گوشی ثبت می‌کند. وارد بازی شوید، یک مسابقه را شروع کنید و برگردید.",
                        "For Call of Duty Mobile, eFootball, PUBG and others: fully close the game, then choose it here. The app opens it and records only the server names it looks up, on this phone only. Log in, start a match and come back."
                    )
                )
                if (nothingRecorded) {
                    Text(
                        t(
                            "هیچ سروری ثبت نشد. بازی را از تنظیمات گوشی «توقف اجباری» کنید و DNS خصوصی اندروید را خاموش کنید، سپس دوباره امتحان کنید.",
                            "No server was recorded. Force stop the game, turn off Android's Private DNS and try again."
                        ),
                        fontSize = 12.sp, color = AppleOrange
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(t("انتخاب بازی", "Choose a game"))
                }
            } else {
                Hint(
                    t(
                        "در حال ثبت ${recording.appName}: ${recording.queriesByHost.size} سرور",
                        "Recording ${recording.appName}: ${recording.queriesByHost.size} servers"
                    )
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val service = recording.toService()
                        nothingRecorded = service == null
                        scope.launch {
                            if (service != null) {
                                repository.saveRecordedService(service)
                                onRecorded(service.id)
                            }
                            context.startService(
                                Intent(context, DnsVpnService::class.java).setAction(
                                    if (wasConnected) DnsVpnService.ACTION_START else DnsVpnService.ACTION_STOP
                                )
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppleBlue, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(t("پایان ثبت", "Finish recording")) }
            }
        }
    }

    if (picking) {
        var query by remember { mutableStateOf("") }
        val apps by produceState<List<InstalledApp>?>(null) {
            value = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                    .filter { it.packageName != context.packageName }
                    .distinctBy { it.packageName }
                    .sortedBy { it.name.lowercase() }
            }
        }
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = { TextButton(onClick = { picking = false }) { Text(t("بستن", "Close")) } },
            title = { Text(t("انتخاب بازی", "Choose a game")) },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(t("جستجو", "Search")) })
                    if (apps == null) CircularProgressIndicator(Modifier.padding(16.dp))
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(apps.orEmpty().filter { it.name.contains(query.trim(), true) }, key = { it.packageName }) { app ->
                            Text(
                                app.name,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    picking = false
                                    val intent = VpnService.prepare(context)
                                    if (intent == null) start(app) else {
                                        pending = app
                                        permission.launch(intent)
                                    }
                                }.padding(vertical = 12.dp)
                            )
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun RegionPingCard(isPersian: Boolean) {
    fun t(fa: String, en: String) = if (isPersian) fa else en
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<RegionPingResult>>(emptyList()) }

    IosGroupedCard(cornerRadius = 18.dp) {
        Column(Modifier.padding(16.dp)) {
            Title(t("پینگ تقریبی تا منطقه‌های بازی", "Approximate ping to game regions"))
            Hint(
                t(
                    "زمان رسیدن تا مراکز دادهٔ آمازون در هر منطقه. این عدد به اینترنت شما بستگی دارد و با تغییر DNS عوض نمی‌شود؛ برای انتخاب منطقهٔ بازی مفید است.",
                    "Latency to Amazon data centres in each region. It depends on your internet, not on the DNS; use it to choose a region in the game."
                )
            )
            for (r in results) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (isPersian) r.region.nameFa else r.region.nameEn, fontSize = 13.sp)
                    Text(
                        if (r.medianMs == null) t("بدون پاسخ", "no answer")
                        else t(
                            "${r.medianMs} ms • نوسان ${r.jitterMs ?: 0} • خطا ${r.lossPercent}٪",
                            "${r.medianMs} ms • jitter ${r.jitterMs ?: 0} • failed ${r.lossPercent}%"
                        ),
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    running = true
                    results = emptyList()
                    scope.launch {
                        // One region at a time, so that they do not disturb each other
                        for (region in RegionPing.regions) results = results + RegionPing.measure(region)
                        running = false
                    }
                }
            ) { Text(if (running) t("در حال اندازه‌گیری…", "Measuring…") else t("اندازه‌گیری", "Measure")) }
        }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun Hint(text: String) =
    Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
