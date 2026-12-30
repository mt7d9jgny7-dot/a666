import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Collections
import java.util.Properties
import java.util.Random

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

/** 版本号唯一来源：defaultConfig 与本文件的密钥包混淆盐都用它 */
val a666VersionCode = 357
val a666VersionName = "2.0.10"

val generatedSecretsDir = layout.buildDirectory.dir("generated/secrets/kotlin")

/**
 * 构建期把供热平台签名私钥打成「native 密钥包」，dex 里不再出现私钥。
 *
 * 私钥原文只在本机 secrets 目录（已 gitignore，不进仓库）。
 * 这里在配置期就把它算成三样东西：
 *  1. `build/generated/a666key/a666_key_blob.c`：48 段分片 + 每段 8 字节掩码 + 乱序置换的密文包，
 *     交给 CMake 编进 liba666guard.so 的只读段；签名只在 native 完成，私钥不进 Java 堆；
 *  2. `build/generated/a666key/kotlin/HeatingPayPub.kt`：模数 N（公钥部分，本来就可以公开），
 *     给 Java 侧做「签完立刻用公钥验一次」的 fail-closed 自检，防 .so 被调包；
 *  3. 掩码/置换由「版本号 + 私钥」哈希作种子的确定性 PRNG 生成 —— 同一版本重复构建字节一致，
 *     换版本自动换一套分片，静态比对跨版本拿不到密钥。
 *
 * 没有 secrets 文件时：生成 0 长度 stub 包 + 空模数，App 照常编译运行，
 * 只有缴费查询会明确报「缺少供热签名私钥」。
 */
/**
 * 密钥包 .c 必须落在「源树内的固定相对路径」：ninja 处理不了经命令行传进来的非 ASCII 绝对路径
 * （工程目录名带中文时 CMake 会把它转成 '???' 直接找不到文件），所以这里不用 -D 传路径，
 * 由 CMakeLists.txt 自己按相对位置引用；该目录在 .gitignore 里，不入库。
 */
val a666KeyDir = layout.buildDirectory.dir("generated/a666key")
val a666KeyBlobFile = file("src/main/cpp/generated/a666_key_blob.c")
val a666KeyKotlinDir = a666KeyDir.get().dir("kotlin").asFile
/** 供热平台公钥模数（Base64），配置期算好交给 [genHeatingPayPub] 写文件 */
var a666KeyModulusB64 = ""

/** 本机私用材料目录（已在 .gitignore 里，绝不入库）：这里只按扩展名找，文件名不写进公开脚本 */
val a666SecretDir = rootProject.file("secrets")

fun a666SecretFiles(ext: String): List<File> =
    a666SecretDir.listFiles { f -> f.isFile && f.extension.equals(ext, ignoreCase = true) }
        ?.sortedBy { it.name } ?: emptyList()

run {
    val keyB64 = a666SecretFiles("pkc8").firstOrNull()?.readText()?.trim().orEmpty()
    a666KeyDir.get().asFile.mkdirs()
    a666KeyKotlinDir.mkdirs()

    val blob: ByteArray
    val modulusB64: String
    if (keyB64.isEmpty()) {
        blob = ByteArray(0)
        modulusB64 = ""
    } else {
        val der = Base64.getDecoder().decode(keyB64)
        val priv = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateCrtKey
        val n = priv.modulus
        val d = priv.privateExponent
        // Montgomery 常数 R2 = 2^4096 mod n，native 侧靠它把 1 转进 Montgomery 域
        val r2 = BigInteger.ONE.shiftLeft(4096).mod(n)

        fun be256(x: BigInteger): ByteArray {
            val raw = x.toByteArray()
            val out = ByteArray(256)
            val body = if (raw.size > 256) raw.copyOfRange(raw.size - 256, raw.size) else raw
            System.arraycopy(body, 0, out, 256 - body.size, body.size)
            return out
        }

        val plain = be256(n) + be256(d) + be256(r2)

        // 确定性 PRNG：种子 = SHA-256(版本号 | 私钥)，每个版本一套掩码/置换，同版本可复现
        val seed = MessageDigest.getInstance("SHA-256").digest(
            "a666-key-blob|$a666VersionName|$keyB64".toByteArray(Charsets.UTF_8)
        )
        var ctr = 0
        fun randBytes(size: Int): ByteArray {
            val out = ByteArray(size)
            var off = 0
            while (off < size) {
                val md = MessageDigest.getInstance("SHA-256")
                md.update(seed)
                md.update(ByteBuffer.allocate(4).putInt(ctr++).array())
                val dig = md.digest()
                val take = minOf(dig.size, size - off)
                System.arraycopy(dig, 0, out, off, take)
                off += take
            }
            return out
        }

        val fragCount = 48
        val fragSize = 16
        val perm = (0 until fragCount).toMutableList()
        Collections.shuffle(perm, Random(ByteBuffer.wrap(randBytes(8)).long))
        val mask = randBytes(fragCount * 8)

        val out = ByteArrayOutputStream()
        val hdr = ByteArray(8)
        hdr[0] = 'A'.code.toByte(); hdr[1] = '6'.code.toByte()
        hdr[2] = 'K'.code.toByte(); hdr[3] = '1'.code.toByte()
        hdr[4] = fragCount.toByte(); hdr[5] = fragSize.toByte()
        out.write(hdr)
        perm.forEach { out.write(it) }
        out.write(mask)
        // 第 i 段密文 = 原文第 perm[i] 段 XOR mask[i]（8 字节循环），native 侧按同规则还原
        for (i in 0 until fragCount) {
            val base = perm[i] * fragSize
            for (j in 0 until fragSize) {
                out.write((plain[base + j].toInt() xor mask[i * 8 + (j and 7)].toInt()) and 0xFF)
            }
        }
        blob = out.toByteArray()
        modulusB64 = Base64.getEncoder().encodeToString(be256(n))
    }

    val hexLine = buildString {
        append("const unsigned char a666_key_blob[] = {")
        blob.forEachIndexed { i, b ->
            if (i % 16 == 0) append("\n    ")
            append("0x").append(String.format("%02x", b)).append(",")
        }
        if (blob.isNotEmpty()) append("\n")
        append("};\n")
        append("const unsigned a666_key_blob_len = ").append(blob.size).append(";\n")
    }
    a666KeyBlobFile.parentFile.mkdirs()
    a666KeyBlobFile.writeText(
        "/* 构建期生成，勿手改。来源：本机私用材料目录（不在仓库内）。 */\n$hexLine"
    )
    a666KeyModulusB64 = modulusB64
}

/**
 * 公钥模数走独立任务（而不是只在配置期写一次）：
 * `:app:clean` 会把 build/ 整块删掉，配置期已写好的 HeatingPayPub.kt 会跟着消失，
 * 于是编译报找不到符号。挂成 KotlinCompile 的前置任务后，clean 之后再编也一定重新生成。
 */
val genHeatingPayPub = tasks.register("genHeatingPayPub") {
    val outDir = a666KeyDir
    val modulus = a666KeyModulusB64
    inputs.property("modulus", modulus)
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        dir.resolve("kotlin").mkdirs()
        dir.resolve("kotlin/HeatingPayPub.kt").writeText(
            buildString {
                appendLine("package com.example.a666.network")
                appendLine()
                appendLine("/** 构建期生成，勿手改。签名材料的公开模数（公钥部分，可用于验签自检）。 */")
                appendLine("internal object HeatingPayPub {")
                appendLine("    const val MODULUS_B64 = \"$modulus\"")
                appendLine("    const val EXPONENT = 65537")
                appendLine("}")
            }
        )
    }
}
/**
 * 构建期注入「Key 生成端公钥」覆盖（只给模拟器 / 测试机自签用）。
 *
 * 正式包的公钥仍然写死在 `license/LicenseKeys.kt`，本任务默认生成两个空常量，
 * 于是 LicenseKeys 的 `ifBlank { 正式常量 }` 原样生效——正式包字节不变。
 * 只有同时满足下面两条，才会把本地文件里的公钥注入进去：
 *  1. 命令行显式 `-PtestKeygen=true`（不加这个参数，文件在不在都不影响）；
 *  2. 本机私用材料目录里存在那份测试公钥文件（该目录已在 .gitignore，绝不入库）。
 * 换句话说：有人 clone 公共仓库、或本机构建正式包，都拿不到这套覆盖。
 */
val useTestKeygen = (project.findProperty("testKeygen") as String?)?.toBoolean() ?: false
val keygenTestPubFile = a666SecretFiles("json").firstOrNull { f ->
    runCatching { f.readText().contains("signPub") }.getOrDefault(false)
}
val genKeygenPubSecret = tasks.register("genKeygenPubSecret") {
    val outDir = generatedSecretsDir
    val useOverride = useTestKeygen
    val pubFile = keygenTestPubFile
    inputs.property("useTestKeygen", useOverride.toString())
    pubFile?.let { inputs.files(it).optional() }
    outputs.dir(outDir)
    doLast {
        var sign = ""
        var unwrap = ""
        if (useOverride && pubFile != null && pubFile.isFile) {
            val text = pubFile.readText()
            Regex("\"signPub\"\\s*:\\s*\"([^\"]+)\"").find(text)?.let { sign = it.groupValues[1].replace("\\/", "/") }
            Regex("\"unwrapPub\"\\s*:\\s*\"([^\"]+)\"").find(text)?.let { unwrap = it.groupValues[1].replace("\\/", "/") }
        }
        val dir = outDir.get().asFile
        dir.mkdirs()
        // 1.9.18 起签名材料改成 native 密钥包，旧的明文常量文件必须清掉（避免残留进 dex）
        dir.resolve("HeatingPaySecret.kt").takeIf { it.isFile }?.delete()
        dir.resolve("KeygenPubSecret.kt").writeText(
            buildString {
                appendLine("package com.example.a666.license")
                appendLine()
                appendLine("/** 构建期生成，勿手改。来源：本机私用材料目录（仅 -PtestKeygen=true 时注入）。 */")
                appendLine("internal object KeygenPubSecret {")
                appendLine("    const val SIGN_PUB = \"$sign\"")
                appendLine("    const val UNWRAP_PUB = \"$unwrap\"")
                appendLine("}")
            }
        )
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(genHeatingPayPub, genKeygenPubSecret)
}

/**
 * 外部系统端点与标识：只从 secrets/endpoints.properties 读，源码里一个地址都不留。
 *
 * secrets/ 已 gitignore，公共仓库看不到这个文件，也就看不到任何后端地址；
 * 别人 clone 下来能读全部实现，构建出的包端点为空白，只是发不出请求。
 */
val endpoints: Map<String, String> = run {
    val f = rootProject.file("secrets/endpoints.properties")
    if (!f.isFile) emptyMap() else {
        val p = Properties()
        f.reader(Charsets.UTF_8).use { p.load(it) }
        p.stringPropertyNames().associateWith { k -> (p.getProperty(k) ?: "").trim() }
    }
}

fun ep(key: String): String {
    val raw = endpoints[key] ?: ""
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
    namespace = "com.example.a666"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.a666"
        minSdk = 26
        targetSdk = 35
        versionCode = a666VersionCode
        versionName = a666VersionName
        multiDexEnabled = true
        /**
         * SQLCipher 的原生库是包里最大的一块（每套 2~2.6MB）。
         *
         * 交付包只留 arm64-v8a（64 位 ARM，2017 年后出厂的手机都是这套运行时）。
         * armeabi-v7a 已按用户要求移除：纯 32 位 SoC 和刷了 32 位系统的老机型装不上，
         * 换来少装一套 SQLCipher 原生库。模拟器用的 x86_64 **不进正式包**：
         * 需要在本机模拟器上跑验收时，用 `-PwithX86=true` 另出一个测试包（只测试，不交付）。
         */
        val withX86 = (project.findProperty("withX86") as String?)?.toBoolean() ?: false
        /**
         * 正式包禁止截屏 / 录屏（FLAG_SECURE：系统级屏蔽，adb screencap 也只能拿到黑屏）。
         * 测试包（-PwithX86=true）默认放开，方便装机验收与回归截图；
         * 要验证开发者页那个合并开关的即时生效，可加 -Pblock_screen=true 让测试包也上锁。
         */
        val blockScreen = (project.findProperty("block_screen") as String?)?.toBoolean() ?: !withX86
        buildConfigField("boolean", "BLOCK_SCREEN_CAPTURE", blockScreen.toString())
        /**
         * 测试包专用：允许用 `adb shell setprop debug.a666.level <级别code>` 强制界面级别，
         * 只为逐级截图/做手册，**不签发任何 Key、不参与授权校验**。正式包恒为 false。
         */
        buildConfigField("boolean", "DEMO_LEVEL", withX86.toString())
        // ── 端点与标识（值来自 secrets/endpoints.properties，仓库内为空） ──
        buildConfigField("String", "HP_API", ep("hp.api"))
        buildConfigField("String", "HP_WEB", ep("hp.web"))
        buildConfigField("String", "HP_PAY_QUERY", ep("hp.payQuery"))
        buildConfigField("String", "HP_ROOM_INFO", ep("hp.roomInfo"))
        buildConfigField("String", "HP_GET_USER", ep("hp.getUser"))
        buildConfigField("String", "HP_OAUTH", ep("hp.oauth"))
        buildConfigField("String", "HP_WECHAT_ID", ep("hp.wechatId"))
        buildConfigField("String", "HP_COMPANY", ep("hp.company"))
        buildConfigField("String", "OI_BASE", ep("oi.base"))
        buildConfigField("String", "OI_ORG_ID", ep("oi.orgId"))
        buildConfigField("String", "QW_HOST", ep("qw.host"))
        buildConfigField("String", "QW_PORT", ep("qw.port"))
        buildConfigField("String", "QW_PREFIX", ep("qw.prefix"))
        buildConfigField("String", "OA_BASE", ep("oa.base"))
        buildConfigField("String", "HP_WX_REFERER", ep("hp.wxReferer"))
        buildConfigField("String", "OA_TPL_ID", ep("oa.templateId"))
        buildConfigField("String", "OA_PROCESS_ID", ep("oa.processId"))
        buildConfigField("String", "OA_FORM_ID", ep("oa.formId"))
        buildConfigField("String", "OA_FORM_RIGHT_ID", ep("oa.formRightId"))
        buildConfigField("String", "OA_VIEW_ID", ep("oa.viewId"))
        buildConfigField("String", "OA_OUTING_TYPE", ep("oa.outingType"))
        buildConfigField("String", "OA_PROVINCE", ep("oa.province"))
        buildConfigField("String", "OA_CITY", ep("oa.city"))
        buildConfigField("String", "OA_OUTING_TITLE", ep("oa.outingTitle"))
        buildConfigField("String", "QW_NET_NAME", ep("qw.netName"))
        buildConfigField("String", "QW_SOURCE_ID", ep("qw.sourceId"))
        /** 稽查取证照片的 8 位 HMAC 防伪码密钥（secrets/ 里，公开仓库为空串，代码侧有兜底） */
        buildConfigField("String", "AUDIT_HMAC_KEY", ep("audit.hmac"))
        // 供热签名密钥包由 CMakeLists.txt 按源树相对路径（src/main/cpp/generated/）引用，
        // 不走命令行传绝对路径：工程目录含中文时 CMake 会把它转成 '???'，ninja 直接找不到文件。
        // 原生加固（D1）：C++ 自己解析 APK 签名块、反调试、注入扫描
        ndk {
            abiFilters += if (withX86) {
                listOf("arm64-v8a", "x86_64")
            } else {
                listOf("arm64-v8a")
            }
        }
        // 只要中文：AndroidX / Play Services 自带几十种语言的字符串，
        // 全留会把 resources.arsc 撑大几百 KB，这个 App 只给中文用户用
        @Suppress("DEPRECATION")
        resourceConfigurations += listOf("zh", "zh-rCN")
    }

    // 原生加固（D1）：C++ 自己解析 APK 签名块、反调试、注入扫描
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    /**
     * 正式包签名：签名库与口令都不进仓库。
     *
     * 本机用私用材料目录里的 `*.properties`（含 storeFile/storePassword/keyAlias/keyPassword，
     * 指向同目录里的签名库）。没有这个文件时 release 出未签名包——这样公共仓库别人 clone
     * 下来也能编译验证，但装不上、也签不出能覆盖安装的正式包。
     */
    val ksProps = Properties().apply {
        val f = a666SecretFiles("properties").firstOrNull { p ->
            runCatching { p.readText().contains("storeFile") }.getOrDefault(false)
        }
        if (f != null) f.inputStream().use { load(it) }
    }

    signingConfigs {
        if (ksProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // 【瘦身核心】R8 代码压缩 + 资源缩减 + 正式签名（无 secrets 时为未签名）
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (ksProps.isNotEmpty()) signingConfigs.getByName("release") else null
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // desugar 已移除：minSdk 26 原生支持 java.time / Base64 / Stream，
        // 全 App 对 Java 8+ 特性的使用都在 26 的支撑范围内，省掉 ~500KB dex
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    /** 构建期生成的 HeatingPayPub 加进 Kotlin 源码集（密钥包本体已编进 .so，不进 dex） */
    sourceSets.getByName("main").java.srcDir(a666KeyKotlinDir)
    sourceSets.getByName("main").java.srcDir(generatedSecretsDir.get().asFile)

    /** 原生加固用 NDK r27c（已随 SDK 安装），固定版本避免换机后编译器行为漂移 */
    ndkVersion = "27.2.12479018"
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }
    packaging {
        // SQLCipher 的 .so 压缩存放（安装时解出）：不压缩会白占 20MB，压缩后只占几 MB，
        // 功能与 System.loadLibrary 加载方式不受影响
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt",
            "META-INF/license.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt",
            "META-INF/notice.txt", "META-INF/ASL2.0", "META-INF/*.kotlin_module",
            "META-INF/services/javax.xml.stream.*",
            "META-INF/versions/**/module-info.class",
            "META-INF/*.md", "META-INF/*.MF",
            "org/apache/logging/log4j/**", "log4j2.xml", "**/log4j2*.properties"
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.compose)

    // 应用锁：生物识别（BiometricPrompt 需要 FragmentActivity，1.4.8 起 MainActivity 换成 FragmentActivity）
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    // material3 自带 material-icons-core（Search/Refresh/Delete/Edit/Add/Close/Check/ArrowDropDown/ArrowBack）；
    // 缺的三个图标（保存/更新/温度计）内联在 ui/AppIcons.kt，省掉 extended 整库几 MB 的 dex

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 整库加密：Room + SQLCipher（heating.db / violation.db 都以密文落盘）
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}


















