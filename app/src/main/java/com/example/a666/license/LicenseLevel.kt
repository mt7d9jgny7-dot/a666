package com.example.a666.license

/**
 * 使用者级别。级别决定「能看到/能调用什么」，不参与数据库密钥。
 * 字符串会写进加密后的 .key 明文里，生成端和 a666 必须保持一致。
 *
 * 6 级模型：
 *  基础 basic(0)      原有基础业务
 *  标准 standard(1)   账号可见范围内的全网小区 / 室温
 *  专业 pro(2)        全量范围 + Token 库 + 大楼更新
 *  内测 insider(3)    专业 + 实验室（数据库 / 脚本 / 位置模拟）/ 后台运行向导
 *  开发者 developer(4) 内测全部 + 开发者模式 / OA 自动打卡 / 抓包导入 Token
 *  所有者 owner(5)     开发者全部 + 系统截屏 / 录屏开关
 *
 * 注意：旧 `advanced`（高级）已停用，不再兼容旧 Key。
 */
enum class LicenseLevel(val code: String, val label: String, val rank: Int) {
    BASIC("basic", "基础", 0),
    STANDARD("standard", "标准", 1),
    PRO("pro", "专业", 2),
    INSIDER("insider", "内测", 3),
    DEVELOPER("developer", "开发者", 4),
    OWNER("owner", "所有者", 5);

    /**
     * 游戏角色属性倍率：随 Key 级别递增（基础 1.0 / 标准 1.2 / 专业 1.5 /
     * 内测 2.0 / 开发者 3.0 / 所有者 5.0），只放大攻/血/防，不改暴击与攻速。
     */
    fun statMultiplier(): Double = when (this) {
        BASIC -> 1.0
        STANDARD -> 1.2
        PRO -> 1.5
        INSIDER -> 2.0
        DEVELOPER -> 3.0
        OWNER -> 5.0
    }

    /**
     * 《供暖大冒险》全局加速的最高倍率：每升一级多放两档
     * （基础 3× / 标准 5× / 专业 7× / 内测 9× / 开发者 11× / 所有者 13×）。
     * 加速只压缩时间流速（战斗、挂机、离线结算同速放大），不放攻/血/防。
     */
    fun maxSpeed(): Int = 1 + 2 * (rank + 1)

    /** 本级可选的加速倍率：1..maxSpeed；更高档位根本不出现在界面上 */
    fun speeds(): List<Int> = (1..maxSpeed()).toList()

    /** 把任意倍率夹进本级区间：换 Key / 自调级别降到低档时，存档里的旧值按这里回落 */
    fun clampSpeed(n: Int): Int = n.coerceIn(1, maxSpeed())

    /**
     * 《热力公司模拟器》全局加速档位：基础 1x/2x/4x，标准再加 8x，专业再加 16x，
     * 之后每升一级再翻一倍（内测 32x / 开发者 64x / 所有者 128x）。
     * 界面只渲染本级 [thermalSpeeds]，更高档位不出现。
     */
    fun thermalMaxSpeed(): Int = 4 shl rank

    fun thermalSpeeds(): List<Int> {
        val list = ArrayList<Int>()
        var v = 1
        while (v <= thermalMaxSpeed()) {
            list.add(v)
            v *= 2
        }
        return list
    }

    /** 把存档倍率回落为本级可见的最高不超过原值的档位 */
    fun clampThermalSpeed(n: Int): Int = thermalSpeeds().lastOrNull { it <= n.coerceAtLeast(1) } ?: 1

    companion object {
        fun of(code: String?): LicenseLevel? =
            entries.firstOrNull { it.code == code }

        fun ofOrDefault(code: String?): LicenseLevel = of(code) ?: BASIC
    }
}

/**
 * 数据范围：同一功能在不同级别下允许看到的数据范围。
 * 不能只靠 rank 表达「标准看账号可见、专业看全量」。
 */
enum class DataScope {
    /** 当前平台账号可见范围（标准） */
    ACCOUNT,

    /** 全网全量（专业及以上） */
    ALL
}

/**
 * 功能点与最低级别。所有 UI 门禁和数据层门禁都从这里取，避免各处写死字符串。
 *
 * 实验室入口不对「标准」开放；实验室内部的 OA 自动打卡只对开发者 / 所有者开放。
 */
enum class LicenseFeature(val min: LicenseLevel) {
    // 基础：原有业务，不含首页热源卡
    VIOLATION_QUERY(LicenseLevel.BASIC),
    ONLINE_QUERY(LicenseLevel.BASIC),
    MATRIX_VIEW(LicenseLevel.BASIC),
    DATA_MANAGE(LicenseLevel.BASIC),

    // 标准：首页热源卡 + 账号可见范围
    HEAT_CARD(LicenseLevel.STANDARD),
    ROOM_TEMP(LicenseLevel.STANDARD),
    QUANWANG_STATIONS(LicenseLevel.STANDARD),
    PLATFORM_ACCOUNTS(LicenseLevel.STANDARD),
    /**
     * 违规户上报公司稽查（拍照取证 → 写公司稽查台账）。
     *
     * 定在「标准」：一线稽查员就是这个档，且不必连带放开全量数据 / Token 库 / 大楼更新。
     * 想放开到基础级只需把这里改成 [LicenseLevel.BASIC]（一行常量）。
     */
    AUDIT_REPORT(LicenseLevel.STANDARD),

    // 专业：全量 + 大楼更新 + Token 库
    MATRIX_UPDATE(LicenseLevel.PRO),
    TOKEN_VAULT(LicenseLevel.PRO),

    // 内测：实验室（用户扫描与数据库切换已在 1.9.10 下线）
    LAB_ENTRY(LicenseLevel.INSIDER),
    LAB_DB(LicenseLevel.INSIDER),
    LAB_SCRIPT(LicenseLevel.INSIDER),
    LAB_MOCK(LicenseLevel.INSIDER),
    /** 供暖大冒险：纯文字冒险 + 放置增量，地图/怪物全部取自本机用户库；主页入口，基础级即可见 */
    GAME_ENTRY(LicenseLevel.BASIC),
    /** 热力公司模拟器：纯文字经营放置游戏，基础级及以上可见（基础 Key 可用 1x/2x/4x 加速） */
    THERMAL_ENTRY(LicenseLevel.BASIC),
    // 后台保活向导（内测及以上）：主页实验室下方 + OA 页「OA 账号管理」下方两个入口
    BG_GUIDE(LicenseLevel.INSIDER),

    // 开发者：OA 自动打卡 + 开发者模式
    LAB_OA(LicenseLevel.DEVELOPER),
    DEV_MODE(LicenseLevel.DEVELOPER),
    /** 从抓包文件导入 Token（Token 库页的入口；Token 库本身是专业及以上） */
    TOKEN_FILE_IMPORT(LicenseLevel.DEVELOPER),

    // 所有者：系统截屏 / 录屏开关
    DEV_SCREEN_CAPTURE(LicenseLevel.OWNER)
}

object AccessPolicy {
    fun allows(level: LicenseLevel, feature: LicenseFeature): Boolean =
        level.rank >= feature.min.rank

    /** 同一功能的数据范围由级别决定，不再靠调用方猜测 */
    fun dataScope(level: LicenseLevel): DataScope =
        if (level.rank >= LicenseLevel.PRO.rank) DataScope.ALL else DataScope.ACCOUNT

    /** 是否允许查看全网全量数据（专业及以上） */
    fun seesAllData(level: LicenseLevel): Boolean =
        dataScope(level) == DataScope.ALL
}
