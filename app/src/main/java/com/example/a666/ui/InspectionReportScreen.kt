package com.example.a666.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.audit.AuditCode
import com.example.a666.audit.AuditGeo
import com.example.a666.audit.AuditPhotos
import com.example.a666.audit.AuditSubmitter
import com.example.a666.data.AppDatabase
import com.example.a666.data.DbTarget
import com.example.a666.data.RtisDatabase
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.InspectionSubmitEntity
import com.example.a666.data.entity.UserProfile
import com.example.a666.data.entity.shortAddressOf
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.logic.UserQueryHelper
import com.example.a666.oa.OaAddress
import com.example.a666.ui.helper.WatermarkRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 稽查登记页：拍照取证（自动加水印 + 8 位防伪码）→ 一键上报公司稽查台账。
 *
 * 硬约束：
 *  - 照片 1~6 张，全部上传到同一个 aid 附件组；
 *  - 照片只落应用私有临时目录，提交成功即删（失败重试 3 次后同样删）；
 *  - 提交成功后记录号靠 `getRecords` 回查（submit 本身不返回）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectionReportScreen(nav: NavHostController, cardNo: String) {
    val ctx = LocalContext.current
    val dbTarget by DbTarget.active.collectAsStateWithLifecycle()
    val db = remember(dbTarget) { AppDatabase.get(ctx) }
    val violationDb = remember { ViolationDatabase.get(ctx) }
    val rtisDb = remember { RtisDatabase.get(ctx) }
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val allowed = AccessPolicy.allows(license.level, LicenseFeature.AUDIT_REPORT)
    val scope = rememberCoroutineScope()
    val elder = isElderLayout()

    var profile by remember { mutableStateOf<UserProfile?>(null) }
    var loadError by remember { mutableStateOf("") }

    var valve by remember { mutableIntStateOf(1) }
    var heat by remember { mutableStateOf("1") }
    var remark by remember {
        mutableStateOf("${profile?.building ?: ""}# ${profile?.unit ?: ""} ${profile?.roomNo ?: ""} 违规用热，已现场取证")
    }

    data class Shot(val path: String, val code: String, val ts: Long)

    var shots by remember { mutableStateOf<List<Shot>>(emptyList()) }
    var preview by remember { mutableStateOf<Shot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<AuditSubmitter.Result?>(null) }

    // 进页面先扫一遍临时目录（24h 以上、超 30MB 的残留清掉），并加载户信息
    LaunchedEffect(cardNo) {
        withContext(Dispatchers.IO) {
            AuditPhotos.sweep(ctx)
            profile = runCatching { UserQueryHelper.queryUser(db, violationDb, rtisDb, cardNo) }.getOrNull()
            if (profile == null) loadError = "本库没有卡号 $cardNo 的记录"
        }
        profile?.let {
            remark = "${cardAddressOf(it)} 违规用热，已现场取证"
            runCatching { valve = 1 }
        }
    }

    val capturedTs = remember { mutableStateOf(0L) }
    val rawFile = remember { mutableStateOf<File?>(null) }

    fun processRaw(raw: File, ts: Long) {
        val p = profile ?: return
        scope.launch {
            busy = true
            step = "生成水印与防伪码…"
            val shot = withContext(Dispatchers.IO) {
                runCatching {
                    val fix = AuditGeo.last(ctx)
                    val lat = fix?.lat ?: 0.0
                    val lon = fix?.lon ?: 0.0
                    val place = if (fix == null) {
                        "定位不可用"
                    } else {
                        val addr = runCatching { OaAddress.resolve(ctx, lat, lon, p.community).address }.getOrDefault("")
                        when {
                            addr.isBlank() -> p.community.ifBlank { "定位不可用" }
                            p.community.isBlank() || addr.contains(p.community) -> addr
                            else -> "$addr·${p.community}"
                        }
                    }
                    val detail = cardAddressOf(p)
                    val season = AuditCode.seasonOf(ts)
                    val code = AuditCode.sign(p.cardNo, season, ts, lat, lon, detail)
                    val index = shots.size + 1
                    val out = AuditPhotos.seal(
                        ctx, raw, p.cardNo, ts, index,
                        WatermarkRenderer.Stamp(ts, place, lat, lon, detail, code)
                    )
                    Shot(out.absolutePath, code, ts)
                }.getOrElse {
                    raw.delete()
                    null
                }
            }
            busy = false
            step = ""
            if (shot == null) {
                Toast.makeText(ctx, "照片处理失败，请重拍", Toast.LENGTH_SHORT).show()
            } else {
                shots = shots + shot
            }
        }
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val raw = rawFile.value
        val ts = capturedTs.value
        if (ok && raw != null && raw.isFile) processRaw(raw, ts) else raw?.delete()
    }

    fun capture() {
        if (shots.size >= 6) {
            Toast.makeText(ctx, "最多 6 张", Toast.LENGTH_SHORT).show()
            return
        }
        val ts = System.currentTimeMillis()
        val raw = AuditPhotos.rawPath(ctx, profile?.cardNo ?: cardNo, ts)
        capturedTs.value = ts
        rawFile.value = raw
        runCatching {
            takePicture.launch(
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.share", raw)
            )
        }.onFailure {
            Toast.makeText(ctx, "没有可用的相机应用", Toast.LENGTH_SHORT).show()
        }
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                step = "读取相册图片…"
                val ts = System.currentTimeMillis()
                val raw = AuditPhotos.rawPath(ctx, profile?.cardNo ?: cardNo, ts)
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            raw.outputStream().use { input.copyTo(it) }
                        }
                        raw.isFile && raw.length() > 0
                    }.getOrDefault(false)
                }
                busy = false
                step = ""
                if (copied) processRaw(raw, ts) else Toast.makeText(ctx, "读取图片失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun submit() {
        val p = profile ?: return
        if (shots.isEmpty()) {
            Toast.makeText(ctx, "至少拍 1 张取证照片", Toast.LENGTH_SHORT).show()
            return
        }
        if (remark.isBlank()) {
            Toast.makeText(ctx, "请填写稽查说明", Toast.LENGTH_SHORT).show()
            return
        }
        val at = System.currentTimeMillis()
        val item = InspectionSubmitEntity(
            cardNo = p.cardNo,
            community = p.community,
            building = p.building,
            unit = p.unit,
            roomNo = p.roomNo,
            valveState = valve,
            heatState = heat,
            remark = remark.trim().take(200),
            photos = shots.joinToString(";") { it.path },
            photoCount = shots.size,
            hwCodes = shots.joinToString(";") { it.code },
            capturedAt = shots.firstOrNull()?.ts ?: at,
            lat = 0.0,
            lon = 0.0,
            address = p.community,
            state = InspectionSubmitEntity.STATE_PENDING,
            attempt = 0,
            idemKey = AuditSubmitter.idemKey(p.cardNo, valve, heat, at)
        )
        scope.launch {
            busy = true
            step = "准备提交…"
            val dao = violationDb.inspectionSubmitDao()
            val id = withContext(Dispatchers.IO) { dao.insert(item) }
            val saved = if (id > 0) {
                item.copy(id = id)
            } else {
                withContext(Dispatchers.IO) { dao.byIdemKey(item.idemKey) }
            }
            if (saved == null) {
                busy = false
                step = ""
                Toast.makeText(ctx, "该户今天的同一结论已有一条记录，未重复提交", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (saved.state == InspectionSubmitEntity.STATE_SUCCESS) {
                busy = false
                step = ""
                Toast.makeText(ctx, "该户今天的同一结论已上报成功，未重复提交", Toast.LENGTH_LONG).show()
                return@launch
            }
            val r = AuditSubmitter.submit(ctx, violationDb, saved) { step = it }
            busy = false
            step = ""
            result = r
            if (r.ok) shots = emptyList()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("稽查登记") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "")
                    }
                },
                actions = {
                    TextButton(onClick = { nav.navigate("audit_queue") }) { Text("待上报") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        if (!allowed) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当前功能暂不可用", color = MaterialTheme.colorScheme.outline)
            }
            return@Scaffold
        }
        val p = profile
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (loadError.isNotBlank()) {
                Text(loadError, color = MaterialTheme.colorScheme.error)
            }
            if (p != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(cardAddressOf(p), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("卡号 ${p.cardNo}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("稽查时间由公司系统记录，界面不可修改", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            SectionTitle("阀门状态")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("开启", valve == 1) { valve = 1 }
                ChoiceChip("关闭", valve == 2) { valve = 2 }
            }

            SectionTitle("供热状态")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("违规用热", heat == "1") { heat = "1" }
                ChoiceChip("正常供热", heat == "2") { heat = "2" }
                ChoiceChip("正常停供", heat == "3") { heat = "3" }
            }

            SectionTitle("稽查说明")
            OutlinedTextField(
                value = remark,
                onValueChange = { if (it.length <= 200) remark = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = if (elder) 120.dp else 96.dp),
                placeholder = { Text("违规情况说明（≤200 字）") },
                supportingText = { Text("${remark.length}/200") },
                textStyle = MaterialTheme.typography.bodyMedium
            )

            SectionTitle("现场照片（1~6 张，提交成功后自动清除）")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                shots.forEach { shot ->
                    Box {
                        val bmp = remember(shot.path) {
                            runCatching { BitmapFactory.decodeFile(shot.path)?.asImageBitmap() }.getOrNull()
                        }
                        Box(
                            Modifier.size(if (elder) 110.dp else 88.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                // 点缩略图看整张原图（含完整水印，可核对时间/地址/短码）
                                .clickable { preview = shot }
                        ) {
                            if (bmp != null) {
                                Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(2.dp)
                                .size(22.dp).clip(RoundedCornerShape(11.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .clickable {
                                    AuditPhotos.delete(listOf(shot.path))
                                    shots = shots - shot
                                },
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Filled.Close, "", tint = Color.White, modifier = Modifier.size(14.dp)) }
                        Text(
                            "水印已加",
                            color = Color.White,
                            fontSize = 10.sp,
                            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
                if (shots.size < 6) {
                    Column(
                        Modifier.size(if (elder) 110.dp else 88.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .clickable(enabled = !busy) { capture() },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Filled.Add, "", modifier = Modifier.size(22.dp))
                        Text("拍照", fontSize = 12.sp)
                    }
                }
                if (shots.size < 6) {
                    Column(
                        Modifier.size(if (elder) 110.dp else 88.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .clickable(enabled = !busy) {
                                pickImage.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("相册", fontSize = 12.sp)
                    }
                }
            }

            Surface(
                color = Color(0xFFFFF3E0),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "请上传带时间及地点标识水印的照片（水印需清晰显示拍摄时间与地点）。照片只留在本机临时目录，提交成功即自动清除。",
                    fontSize = 12.sp,
                    color = Color(0xFF8D4E00),
                    modifier = Modifier.padding(10.dp)
                )
            }

            Button(
                onClick = { submit() },
                enabled = !busy && p != null,
                modifier = Modifier.fillMaxWidth().height(if (elder) 56.dp else 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00))
            ) {
                Text(if (busy) (step.ifBlank { "提交中…" }) else "提交稽查", color = Color.White)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }

    result?.let { r ->
        AlertDialog(
            onDismissRequest = {
                result = null
                if (r.ok) nav.popBackStack()
            },
            title = { Text(if (r.ok) "已上报公司稽查" else "上报失败") },
            text = { Text(r.message) },
            confirmButton = {
                TextButton(onClick = {
                    result = null
                    if (r.ok) nav.popBackStack()
                }) { Text(if (r.ok) "好" else "知道了") }
            }
        )
    }

    // 点缩略图看整张：黑底铺满、按比例完整显示（不裁切），底部给出这张的 8 位防伪码
    preview?.let { shot ->
        val full = remember(shot.path) {
            runCatching { BitmapFactory.decodeFile(shot.path)?.asImageBitmap() }.getOrNull()
        }
        Dialog(
            onDismissRequest = { preview = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { preview = null },
                contentAlignment = Alignment.Center
            ) {
                if (full != null) {
                    Image(full, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    Text("这张图已被清除", color = Color.White)
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("防伪码 ${shot.code}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "点按画面关闭",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * 与用户卡片「详细地址」完全同口径：`shortAddressOf(building, unit, room, roomNo)`。
 * 本库的 `building` 字段常常已经带了小区名（如「领将帅府8#」），所以只有小区名不在地址里时才补前缀，
 * 避免出现「领将帅府 领将帅府8## 1 2」这种重复又别扭拼接。
 */
internal fun cardAddressOf(p: UserProfile): String {
    val addr = shortAddressOf(p.building, p.unit, p.room, p.roomNo)
    return if (p.community.isBlank() || addr.contains(p.community)) addr else "${p.community} $addr"
}

@Composable
private fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}
