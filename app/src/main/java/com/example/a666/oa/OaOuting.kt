package com.example.a666.oa

import com.example.a666.BuildConfig

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * OA「外出报告单」自动提交（单据标题由构建期注入）。
 *
 * 申请人固定为当前登录人：登录后由 /cmporgnization4M3/currentUser 取 id/name，
 * **不支持代他人提交**——表单 rightId 的可选人范围与考勤额度都绑在登录账号上，
 * 换人提交会被 saveOrUpdate 权限校验或 validateLexmisC1Form 拦下。
 *
 * 1.8.13 起不再把字段 id 写死：
 * 每个新单子都从 createOrEdit 返回的 tableInfo 里读一遍字段定义
 * （formmain.fieldInfo / formson[0].fieldInfo 都带 display + inputType + isNotNull），
 * 按标签把「申请人 / 外出时间 / 回归时间 / 外出事由 / 序号 / 姓名 / 外出类型 / 出发时间 / 返回时间」
 * 解析成当天的真实字段 id。OA 那边改字段、加必填项、调整枚举，这里都能跟上；
 * 实在跟不上（必填项无法自动填）时，失败信息里会直接点出是哪个显示名的哪个字段。
 *
 * 另外照抄网页的行为，草稿存盘前后对 isInCalculate=1 的字段各调一次 cap4/form/calculate，
 * 把服务端算出来的值（尤其是子表 出发/返回时间）合并进载荷——网页端子表时间就是靠这个回填的，
 * 自己写死主表时间而跳过联动，服务端仍可能认为「实际外出时间」没填。
 *
 * 调用链顺序照抄抓包 OA外出.chlz，去掉纯 UI 的 pluginScripts / 组织选择器 / 首页刷新。
 */
object OaOuting {

    // 表单标识属于「指纹」，不写在源码里：值来自本机 secrets/endpoints.properties，
    // 构建时注入 BuildConfig。仓库里的源码是明文，但看不到任何具体标识。
    val TEMPLATE_ID = BuildConfig.OA_TPL_ID
    val PROCESS_ID = BuildConfig.OA_PROCESS_ID
    val FORM_ID = BuildConfig.OA_FORM_ID
    val FORM_RIGHT_ID = BuildConfig.OA_FORM_RIGHT_ID
    val VIEW_ID = BuildConfig.OA_VIEW_ID
    private val OUTING_TYPE = BuildConfig.OA_OUTING_TYPE
    private val OUTING_TITLE = BuildConfig.OA_OUTING_TITLE
    private const val FORM_TYPE_ID = "2"
    private val TZ: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    /** send=false 只到考勤校验为止，会留下一条可删除的待发草稿，不会通知任何人。 */
    data class Request(
        val start: String,
        val end: String,
        val reason: String,
        val send: Boolean = false
    )

    data class Result(
        val success: Boolean,
        val message: String,
        val memberName: String = "",
        val summaryId: String = "",
        val formDataId: String = "",
        val hours: String = "",
        val days: String = ""
    )

    private class Clean(val start: String, val end: String, val reason: String)

    suspend fun submit(session: OaClient.Session, req: Request): Result =
        withContext(Dispatchers.IO) {
            validateInput(req)?.let { return@withContext Result(false, it) }
            val clean = sanitize(req) ?: return@withContext Result(false, "时间/事由不符合要求")

            val fmt = formatter("yyyy-MM-dd HH:mm")
            val startMs = fmt.parse(clean.start)!!.time
            val endMs = fmt.parse(clean.end)!!.time
            if ((endMs - startMs) / 3_600_000.0 > 31 * 24) {
                return@withContext Result(false, "时间跨度超过 31 天，请拆成多条")
            }
            try {
                run(session, req, clean)
            } catch (t: Throwable) {
                Result(false, t.message ?: t.javaClass.simpleName)
            }
        }

    private suspend fun run(session: OaClient.Session, req: Request, clean: Clean): Result {
        // 0. 当前登录人（申请人 = 自己）
        val me = OaClient.getJson(session, "/seeyon/rest/cmporgnization4M3/currentUser")
        val memberId = me.optString("id").orEmpty()
        val memberName = me.optString("name").orEmpty()
        if (memberId.isBlank()) {
            return Result(false, "取不到当前登录人，会话可能已失效（HTTP 401）")
        }
        val accountId = me.optString("accountId").orEmpty()
        val token = "H5-$memberId-${System.currentTimeMillis()}"

        // 1. 建协同草稿：拿 summaryId / formViewOperation / 流程模板
        val created = OaClient.postJson(
            session, "/seeyon/rest/coll/new",
            JSONObject().apply {
                put("summaryId", "")
                put("templateId", TEMPLATE_ID)
                put("openFrom", "")
                put("subject", "")
                put("members", "")
                put("relationId", "")
                put("sourceId", "")
                put("attList", "[]")
            }.toString()
        )
        val summary = created.optJSONObject("summary")
            ?: return Result(false, "coll/new 没有返回 summary：$created")
        val summaryId = summary.optString("id").orEmpty()
        val formView = summary.optString("formViewOperation").orEmpty()
        val formAppid = summary.optString("formAppid").orEmpty().ifBlank { FORM_ID }
        val processTpl = summary.optString("templateProcessId").orEmpty().ifBlank { PROCESS_ID }

        // 2. 取表单实例 + 当天字段定义：formDataId、contentId、requestId、子表行 recordId
        val opened = OaClient.postJson(
            session, "/seeyon/rest/cap4/form/createOrEdit",
            JSONObject().apply {
                put("from", "lightForm")
                put("formType", "main")
                put("moduleId", TEMPLATE_ID)
                put("moduleType", "1")
                put("operateType", "0")
                put("rightId", formView)
                put("mappingDataKey", "")
                put("designId", "")
                put("viewConditionId", "")
                put("forceDb", true)
                put("formMasterId", "")
            }.toString()
        )
        val body = opened.optJSONObject("data")?.optJSONObject("data")
            ?: return Result(false, "createOrEdit 失败：$opened")
        val content = body.optJSONObject("content")
            ?: return Result(false, "createOrEdit 没有返回 content")
        val formDataId = content.optString("contentDataId").orEmpty()
        val contentId = content.optString("id").orEmpty()
        val requestId = content.optString("requestId").orEmpty()
        val viewId = content.optString("viewId").orEmpty().ifBlank { VIEW_ID }

        val schema = parseSchema(body)
            ?: return Result(false, "createOrEdit 返回的表单结构解析不了（tableInfo / 子表行缺失）")
        if (formDataId.isBlank()) {
            return Result(false, "表单实例不完整（formDataId 为空）")
        }
        val plan = buildPlan(schema)
        val ctx = Ctx(
            session, summaryId, formDataId, contentId, viewId, requestId, formAppid,
            memberId, clean, schema, plan
        )

        // 3. 考勤表单配置 id（validate 的 type=2 要用）
        val cfg = OaClient.att(
            session, "attCap4LogicManager", "initLexmisC1Form",
            JSONObject().apply {
                put("summaryId", summaryId)
                put("affairId", "-1")
                put("templateId", TEMPLATE_ID)
                put("formId", formAppid)
                put("formDataId", formDataId)
                put("isnew", false)
                put("sendType", 1)
            }
        )
        val formCfgId = cfg.optJSONObject("data")
            ?.optJSONObject("mainData")?.optString("id").orEmpty()

        // 4-5. 存草稿 → 联动回填 → 考勤校验（校验不过时按服务端点名的字段补填一次再试）
        var main = JSONObject()
        var son = JSONObject()
        var check: JSONObject? = null
        var lastError = ""
        // 字段映射和抓包里的写死 id 完全一致时不必再试老的拼法
        val modes = if (differsFromLegacy(plan)) listOf(Mode.DYNAMIC, Mode.LEGACY) else listOf(Mode.DYNAMIC)
        for (mode in modes) {
            main = mainBody(ctx, mode)
            son = sonBody(ctx, mode)
            link(ctx, main, son)

            val draft = save(ctx, main, son, strict = false)
            if (draft.id == null) {
                lastError = "saveOrUpdate（草稿）失败：${draft.error}"
                continue
            }

            var current = validateAttendance(ctx)
            if (OaClient.errcode(current) != "0") {
                val healed = heal(ctx, main, son, OaClient.errmsg(current))
                if (healed.isNotEmpty()) {
                    link(ctx, main, son)
                    val again = save(ctx, main, son, strict = false)
                    if (again.id == null) {
                        lastError = "saveOrUpdate（补填后草稿）失败：${again.error}"
                        continue
                    }
                    current = validateAttendance(ctx)
                }
            }
            if (OaClient.errcode(current) != "0") {
                lastError = "考勤校验未通过：${OaClient.errmsg(current)}"
                continue
            }
            check = current
            break
        }
        val passed = check ?: return Result(
            false, appendNote(lastError.ifBlank { "上报未完成" }, ctx),
            memberName, summaryId, formDataId
        )

        val hours = passed.optString("leaveHour").orEmpty()
        val days = passed.optString("leaveDay").orEmpty()
        val quota = "年度已休 ${passed.optString("leaveSumDay")} 天 / ${passed.optString("leaveSumHour")} 小时" +
            "，调休 ${passed.optString("compensationDay")} 天"

        if (!req.send) {
            return Result(
                true,
                "草稿已生成（未发送）：折算 ${hours} 小时 / ${days} 天；$quota",
                memberName, summaryId, formDataId, hours, days
            )
        }

        // 6. 发送前检查
        val usable = OaClient.postJson(
            session, "/seeyon/rest/coll/checkTemplateCanUse",
            JSONObject().put("data", "0_$TEMPLATE_ID").toString()
        )
        if (usable.optString("success") != "true") {
            return Result(
                false, appendNote("模板不可用：$usable", ctx), memberName, summaryId, formDataId
            )
        }
        val canSend = OaClient.getJson(
            session, "/seeyon/rest/coll/check/send",
            "summaryId=$summaryId&isNeedCheckAffair=false"
        )
        if (canSend.optString("success") != "true") {
            return Result(
                false, appendNote("发送前检查未通过：$canSend", ctx), memberName, summaryId, formDataId
            )
        }

        // 7. 正式存盘（checkNull=1 + 三项校验全开）
        var saveId = save(ctx, main, son, strict = true).id ?: return Result(
            false, appendNote("saveOrUpdate（正式）失败", ctx), memberName, summaryId, formDataId
        )

        // 8. 分支/选人匹配：_json_params 必须是对象，context / cpMatchResult 必须是 JSON 字符串
        val match = OaClient.postJson(
            session, "/seeyon/rest/workflow/transBeforeInvokeWorkFlow",
            JSONObject().put(
                "_json_params", JSONObject().apply {
                    put("context", workflowContext(memberId, accountId, formDataId, processTpl, token).toString())
                    put("cpMatchResult", JSONObject().apply {
                        put("allNotSelectNodes", JSONArray())
                        put("allSelectNodes", JSONArray())
                        put("allSelectInformNodes", JSONArray())
                        put("pop", false)
                        put("token", "")
                        put("last", "false")
                        put("alreadyChecked", "false")
                    }.toString())
                }
            ).toString()
        )
        if (match.optString("canSubmit") != "true") {
            return Result(
                false, appendNote("流程校验不通过：${match.optString("cannotSubmitMsg").orEmpty()}", ctx),
                memberName, summaryId, formDataId
            )
        }

        // 9. 整单考勤复核（type=2，需要 formCfgId）
        if (formCfgId.isNotBlank()) {
            val checkAll = OaClient.att(
                session, "attCap4LogicManager", "validateLexmisC1Form",
                JSONObject().apply {
                    put("type", 2)
                    put("rk_ok", false)
                    put("id", formCfgId)
                    put("form_id", formAppid)
                    put("sendType", 1)
                    put("summaryId", summaryId)
                    put("formDataId", formDataId)
                    put("formtype_id", FORM_TYPE_ID)
                }
            )
            if (OaClient.errcode(checkAll) != "0") {
                return Result(
                    false, appendNote("发送前考勤复核未通过：${OaClient.errmsg(checkAll)}", ctx),
                    memberName, summaryId, formDataId
                )
            }
        }

        // 10. 发起前事件 + 数据上报（抓包里这两步都返回 true，缺了可能被流程插件拦）
        OaClient.postJson(
            session, "/seeyon/rest/workflow/executeWorkflowBeforeEvent",
            JSONObject().apply {
                put("event", "BeforeStart")
                put("formData", formDataId)
                put("mastrid", formDataId)
                put("processTemplateId", processTpl)
                put("processId", "")
                put("currentActivityId", "start")
                put("bussinessId", "")
                put("affairId", "")
                put("appName", "form")
                put("formAppId", formAppid)
                put("formViewOperation", formView)
                put("matchRequestToken", token)
                put("currentNodeLast", "")
                put("processXml", "")
            }.toString()
        )
        val deeBody = JSONObject().apply {
            put("affairid", formDataId)
            put("attitude", "start")
            put("operationId", formView)
        }.toString()
        OaClient.postJson(session, "/seeyon/rest/dee/valiateFormDeeDev", deeBody)
        OaClient.postJson(session, "/seeyon/rest/dee/achieveTaskType", deeBody)

        // 11. 发送前最后一次保存，contentSaveId 必须用这次的
        saveId = save(ctx, main, son, strict = true).id ?: saveId

        // 12. 真正发送
        val sent = OaClient.postJson(
            session, "/seeyon/rest/coll/send",
            JSONObject().put(
                "_json_params", JSONObject().apply {
                    put("attFileDomain", JSONArray())
                    put("colMainData", colMainData(summary, formDataId, saveId, formAppid, formView))
                    put("workflow_definition", workflowDefinition(match, token))
                }.toString()
            ).toString()
        )
        if (sent.optString("success") != "true") {
            return Result(
                false, "发送失败：$sent", memberName, summaryId, formDataId, hours, days
            )
        }

        // 13. 清缓存（失败不影响结果）
        runCatching {
            OaClient.getJson(
                session, "/seeyon/rest/cap4/form/removeSessionFormCache",
                "moduleId=$TEMPLATE_ID&moduleType=1&contentDataId=$formDataId"
            )
        }

        return Result(
            true,
            "已提交：${clean.start} → ${clean.end}，折算 $hours 小时 / $days 天",
            memberName, summaryId, formDataId, hours, days
        )
    }

    // ───────────────────── 表单字段定义 ─────────────────────

    /** 载荷用「动态（按表单定义）」还是「写死字段 id」两套拼法，动态失败时退回旧的。 */
    private enum class Mode { DYNAMIC, LEGACY }

    private class Field(
        val id: String,
        val display: String,
        val inputType: String,
        val notNull: Boolean,
        val auth: String,
        val inCalc: Boolean
    )

    private class Schema(
        val mainTable: String,
        val sonTable: String,
        val main: List<Field>,
        val son: List<Field>,
        val rowId: String,
        private val enums: Map<String, List<Pair<String, String>>>
    ) {
        fun mainById(id: String): Field? = main.firstOrNull { it.id == id }
        fun sonById(id: String): Field? = son.firstOrNull { it.id == id }

        /** 外出类型的枚举 id：按显示名「外出 / 公出」找，找不到退回抓包里的常量。 */
        fun outingType(fieldId: String?): String {
            val list = fieldId?.let { enums[it] } ?: return OUTING_TYPE
            list.firstOrNull { it.second == "外出" }?.let { return it.first }
            list.firstOrNull { it.second == "公出" }?.let { return it.first }
            return OUTING_TYPE
        }
    }

    private class Plan(val main: Map<String, Field>, val son: Map<String, Field>) {
        fun mainId(role: String): String? = main[role]?.id
        fun sonId(role: String): String? = son[role]?.id
    }

    private class Ctx(
        val session: OaClient.Session,
        val summaryId: String,
        val formDataId: String,
        val contentId: String,
        val viewId: String,
        val requestId: String,
        val formAppid: String,
        val memberId: String,
        val clean: Clean,
        val schema: Schema,
        val plan: Plan
    )

    private fun parseSchema(body: JSONObject): Schema? {
        val tableInfo = body.optJSONObject("tableInfo") ?: return null
        val mainObj = tableInfo.optJSONObject("formmain") ?: return null
        val sonObj = tableInfo.optJSONArray("formson")?.optJSONObject(0) ?: return null
        val row = sonObj.optJSONObject("pageData")?.optJSONArray("items")?.optJSONObject(0)
        val rowId = row?.optString("recordId").orEmpty()
        if (rowId.isBlank()) return null

        val main = readFields(mainObj.optJSONObject("fieldInfo"), null)
        val son = readFields(sonObj.optJSONObject("fieldInfo"), row)
        if (main.isEmpty() || son.isEmpty()) return null

        val enums = HashMap<String, List<Pair<String, String>>>()
        if (row != null) {
            for (id in row.keys().asSequence()) {
                val arr = row.optJSONObject(id)?.optJSONArray("enums") ?: continue
                val list = ArrayList<Pair<String, String>>(arr.length())
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    list += e.optString("id") to e.optString("showValue")
                }
                enums[id] = list
            }
        }
        return Schema(
            mainTable = mainObj.optString("tableName").ifBlank { "formmain_1933" },
            sonTable = sonObj.optString("tableName").ifBlank { "formson_1934" },
            main = main,
            son = son,
            rowId = rowId,
            enums = enums
        )
    }

    /**
     * formmain 的 fieldInfo 带 isNotNull / auth；子表 fieldInfo 没有这两个键，
     * 得从 pageData.items[0] 里同一个字段的单元格上取（cell 优先）。
     */
    private fun readFields(info: JSONObject?, row: JSONObject?): List<Field> {
        val obj = info ?: return emptyList()
        val out = ArrayList<Field>(obj.length())
        for (id in obj.keys().asSequence()) {
            val f = obj.optJSONObject(id) ?: continue
            val cell = row?.optJSONObject(id)
            out += Field(
                id = f.optString("name").ifBlank { id },
                display = f.optString("display").trim(),
                inputType = f.optString("inputType").trim().lowercase(),
                notNull = (cell?.optString("isNotNull") ?: f.optString("isNotNull")) == "1",
                auth = (cell?.optString("auth") ?: f.optString("auth")).ifBlank { "edit" },
                inCalc = f.optString("isInCalculate") == "1"
            )
        }
        return out
    }

    private val MAIN_ROLES: List<Pair<String, List<String>>> = listOf(
        "applicant" to listOf("申请人", "填报人"),
        "start" to listOf("外出时间", "公出时间", "开始时间", "出发时间"),
        "end" to listOf("回归时间", "返回时间", "结束时间"),
        "reason" to listOf("外出事由", "公出事由", "事由", "原因"),
        "hint" to listOf("提示"),
        "deptAudit" to listOf("部室审核", "部门审核"),
        "leaderAudit" to listOf("分管领导")
    )

    private val SON_ROLES: List<Pair<String, List<String>>> = listOf(
        "seq" to listOf("序号"),
        "name" to listOf("姓名", "申请人"),
        "type" to listOf("外出类型", "公出类型", "类型"),
        "start" to listOf("出发时间", "外出时间", "开始时间"),
        "end" to listOf("返回时间", "回归时间", "结束时间")
    )

    private val LEGACY_MAIN = mapOf(
        "applicant" to "field0005",
        "start" to "field0002",
        "end" to "field0003",
        "reason" to "field0006",
        "hint" to "field0021",
        "deptAudit" to "field0010",
        "leaderAudit" to "field0011"
    )

    private val LEGACY_SON = mapOf(
        "seq" to "field0037",
        "name" to "field0038",
        "type" to "field0039",
        "start" to "field0040",
        "end" to "field0041"
    )

    private fun pick(fields: List<Field>, aliases: List<String>): Field? {
        fields.firstOrNull { f -> aliases.any { it == f.display } }?.let { return it }
        return fields.firstOrNull { f -> f.display.isNotBlank() && aliases.any { f.display.contains(it) } }
    }

    private fun buildPlan(schema: Schema): Plan {
        val main = MAIN_ROLES.mapNotNull { (role, aliases) ->
            pick(schema.main, aliases)?.let { role to it }
        }.toMap()
        val son = SON_ROLES.mapNotNull { (role, aliases) ->
            pick(schema.son, aliases)?.let { role to it }
        }.toMap()
        return Plan(main, son)
    }

    /** 当天解析出来的映射跟抓包里的写死 id 有出入时，才值得再用老拼法兜一次。 */
    private fun differsFromLegacy(plan: Plan): Boolean =
        LEGACY_MAIN.any { (role, id) -> plan.mainId(role) != id } ||
            LEGACY_SON.any { (role, id) -> plan.sonId(role) != id }

    // ───────────────────── 载荷拼装 ─────────────────────

    private fun contentBody(ctx: Ctx, strict: Boolean, withCheckNull: Boolean): JSONObject =
        JSONObject().apply {
            put("id", ctx.contentId)
            put("moduleTemplateId", TEMPLATE_ID)
            put("contentTemplateId", ctx.formAppid)
            put("contentType", "20")
            put("moduleId", ctx.summaryId)
            put("title", OUTING_TITLE)
            put("rightId", FORM_RIGHT_ID)
            put("viewId", ctx.viewId)
            put("moduleType", "1")
            put("isMerge", "1")
            put("needCheckRule", if (strict) "1" else "0")
            put("needDataUnique", if (strict) "1" else "0")
            put("needAutoCollect", if (strict) "1" else "0")
            put("needSn", "0")
            put("needCheckCustom", if (strict) "1" else "0")
            put("allowQRScan", false)
            put("barCode", false)
            put("contentDataId", ctx.formDataId)
            put("hasHtmlSignature", 0)
            put("requestId", ctx.requestId)
            put("operateType", "new")
            put("saveType", "1")
            if (withCheckNull) put("checkNull", if (strict) "1" else "0")
        }

    private fun mainBody(ctx: Ctx, mode: Mode): JSONObject {
        val main = JSONObject()
        fun put(role: String, value: String) {
            val id = if (mode == Mode.DYNAMIC) ctx.plan.mainId(role) else LEGACY_MAIN[role]
            if (id.isNullOrBlank() || ctx.schema.mainById(id) == null) return
            main.put(id, value)
        }
        put("applicant", ctx.memberId)
        put("start", ctx.clean.start)
        put("end", ctx.clean.end)
        put("reason", ctx.clean.reason)
        put("hint", " ")           // 抓包里这个「提示」字段就是一个空格
        put("deptAudit", "")
        put("leaderAudit", "")
        return main
    }

    private fun sonBody(ctx: Ctx, mode: Mode): JSONObject {
        val son = JSONObject().put("id", ctx.schema.rowId)
        fun put(role: String, value: String) {
            val id = if (mode == Mode.DYNAMIC) ctx.plan.sonId(role) else LEGACY_SON[role]
            if (id.isNullOrBlank() || ctx.schema.sonById(id) == null) return
            son.put(id, value)
        }
        val typeField = if (mode == Mode.DYNAMIC) ctx.plan.sonId("type") else LEGACY_SON["type"]
        put("seq", "1")
        put("name", ctx.memberId)
        put("type", ctx.schema.outingType(typeField))
        put("start", ctx.clean.start)
        put("end", ctx.clean.end)
        return son
    }

    private fun pageInfo(ctx: Ctx): JSONObject =
        JSONObject().put(ctx.schema.sonTable, JSONObject().put("page", "1").put("size", "20"))

    /**
     * 照抄网页的 cap4/form/calculate 联动：对 isInCalculate=1 的字段各算一次，
     * 把服务端算出来的值（子表 出发/返回时间就是这条回填的）合并进载荷。
     * 失败就跳过——联动只是补强，不能因为一次 calculate 挂了整单不发。
     */
    private suspend fun link(ctx: Ctx, main: JSONObject, son: JSONObject): List<String> {
        val notes = ArrayList<String>(4)
        for (role in listOf("applicant", "start", "end", "reason")) {
            val field = ctx.plan.main[role] ?: continue
            if (!field.inCalc) continue
            val calc = runCatching {
                OaClient.postJson(
                    ctx.session, "/seeyon/rest/cap4/form/calculate",
                    JSONObject().apply {
                        put("formMasterDataId", ctx.formDataId)
                        put("formId", ctx.formAppid)
                        put("rightId", FORM_RIGHT_ID)
                        put("fieldName", field.id)
                        put("fromRecordId", "")
                        put("formSonTableName", "")
                        put("mergeData", JSONObject().apply {
                            put("content", contentBody(ctx, false, false))
                            put("customFields", JSONObject())
                            put(ctx.schema.mainTable, JSONObject(main.toString()))
                            put(ctx.schema.sonTable, JSONArray().put(JSONObject(son.toString())))
                            put("pageInfo", pageInfo(ctx))
                        })
                    }.toString()
                )
            }.getOrNull() ?: continue
            mergeCalculated(calc, ctx.schema, main, son)?.let {
                if (it.isNotEmpty()) notes += "联动「${field.display}」回填：" + it.joinToString("，")
            }
        }
        return notes
    }

    /** 合并 calculate 的 update：主表按字段 id，子表按「行 recordId → 字段 id」。 */
    private fun mergeCalculated(
        calc: JSONObject,
        schema: Schema,
        main: JSONObject,
        son: JSONObject
    ): List<String>? {
        val tableData = calc.optJSONObject("data")
            ?.optJSONObject("data")?.optJSONObject("tableData") ?: return null
        val notes = ArrayList<String>(3)

        tableData.optJSONObject(schema.mainTable)?.optJSONObject("update")?.let { up ->
            for (id in up.keys().asSequence()) {
                val field = schema.mainById(id) ?: continue
                val text = cellText(up.optJSONObject(id)) ?: continue
                if (main.optString(id) == text) continue
                main.put(id, text)
                notes += "${field.display}=$text"
            }
        }
        tableData.optJSONObject(schema.sonTable)?.optJSONObject("update")?.let { up ->
            for (rid in up.keys().asSequence()) {
                if (rid != schema.rowId) continue
                val row = up.optJSONObject(rid) ?: continue
                for (id in row.keys().asSequence()) {
                    val field = schema.sonById(id) ?: continue
                    val text = cellText(row.optJSONObject(id)) ?: continue
                    if (son.optString(id) == text) continue
                    son.put(id, text)
                    notes += "${field.display}=$text"
                }
            }
        }
        return notes
    }

    /** 服务端回填的 value 是 Java 的 Date.toString（Tue Dec 22 …），提交要用 showValue。 */
    private fun cellText(cell: JSONObject?): String? {
        val v = cell ?: return null
        val text = v.optString("showValue").ifBlank { v.optString("value") }
        return if (text.isBlank()) null else text
    }

    private data class SaveOutcome(val id: String?, val error: String = "")

    private suspend fun save(
        ctx: Ctx,
        main: JSONObject,
        son: JSONObject,
        strict: Boolean
    ): SaveOutcome {
        val body = JSONObject().apply {
            put("content", contentBody(ctx, strict, true))
            put("customFields", JSONObject())
            put(ctx.schema.mainTable, main)
            put(ctx.schema.sonTable, JSONArray().put(son))
            put("pageInfo", pageInfo(ctx))
        }
        val resp = OaClient.postJson(ctx.session, "/seeyon/rest/cap4/form/saveOrUpdate", body.toString())
        if (resp.optInt("code", -1) != 0) {
            return SaveOutcome(null, "业务码 ${resp.optInt("code", -1)}，${resp.toString().take(300)}")
        }
        // 实测响应：{"code":0,"data":{"success":1,"data":{"content":{"id":"..."}}}}
        // success 在外层 data 上，content 在内层 data 上。
        val outer = resp.optJSONObject("data")
            ?: return SaveOutcome(null, "响应缺少 data：${resp.toString().take(300)}")
        if (outer.optInt("success", 0) != 1) {
            val msg = outer.optString("message").ifBlank { outer.optString("code") }
            return SaveOutcome(null, "success!=1 ${outer.optString("code")} $msg".trim())
        }
        val inner = outer.optJSONObject("data")
            ?: return SaveOutcome(null, "响应缺少 data.data：${resp.toString().take(300)}")
        val id = inner.optJSONObject("content")?.optString("id").orEmpty()
        return if (id.isBlank()) SaveOutcome(null, "响应缺少 content.id：${resp.toString().take(300)}")
        else SaveOutcome(id)
    }

    private suspend fun validateAttendance(ctx: Ctx): JSONObject =
        OaClient.att(
            ctx.session, "attCap4LogicManager", "validateLexmisC1Form",
            JSONObject().apply {
                put("type", "1")
                put("data", JSONObject().apply {
                    put("real_EndDate", ctx.clean.end)
                    put("leaveTypeId", ctx.schema.outingType(ctx.plan.sonId("type")))
                    put("real_StartDate", ctx.clean.start)
                    put("memberId", ctx.memberId)
                    put("choose_out", "")
                })
                put("formtype_id", FORM_TYPE_ID)
                put("summaryId", ctx.summaryId)
                put("recordId", ctx.schema.rowId)
                put("formDataId", ctx.formDataId)
                put("formId", ctx.formAppid)
            }
        )

    /**
     * 服务端说「X不能为空」时，按它点名的显示名在本单字段里找同名字段补填一次。
     * 只补我们自己能算出来的类型（时间/人/事由/枚举），补不到就原样报错。
     */
    private fun heal(ctx: Ctx, main: JSONObject, son: JSONObject, message: String): List<String> {
        val label = emptyFieldLabel(message) ?: return emptyList()
        val notes = ArrayList<String>(2)
        for (field in ctx.schema.main) {
            if (field.auth == "browse" || !labelMatches(label, field.display)) continue
            if (main.optString(field.id).isNotBlank()) continue
            val value = valueFor(field, ctx) ?: continue
            main.put(field.id, value)
            notes += "补填「${field.display}」=$value"
        }
        for (field in ctx.schema.son) {
            if (field.auth == "browse" || !labelMatches(label, field.display)) continue
            if (son.optString(field.id).isNotBlank()) continue
            val value = valueFor(field, ctx) ?: continue
            son.put(field.id, value)
            notes += "补填「${field.display}」=$value"
        }
        return notes
    }

    private val EMPTY_MARKS = listOf("不能为空", "不得为空", "为空", "必填", "必须填写")

    private fun emptyFieldLabel(message: String): String? {
        for (mark in EMPTY_MARKS) {
            val at = message.indexOf(mark)
            if (at <= 0) continue
            val label = message.substring(0, at)
                .trim()
                .trim('“', '”', '"', '「', '」', '：', ':', '【', '】', ' ')
            if (label.isNotBlank() && label.length <= 20) return label
        }
        return null
    }

    private fun labelMatches(label: String, display: String): Boolean =
        display.isNotBlank() && (display.contains(label) || label.contains(display))

    private fun valueFor(field: Field, ctx: Ctx): String? = when (field.inputType) {
        "member" -> ctx.memberId
        "datetime", "date" -> if (
            field.display.contains("结束") || field.display.contains("回归") || field.display.contains("返回")
        ) ctx.clean.end else ctx.clean.start
        "textarea", "text", "varchar" -> ctx.clean.reason
        "select" -> ctx.schema.outingType(ctx.plan.sonId("type"))
        else -> null
    }

    /**
     * 失败信息后面缀一份本次的字段映射，装机现场只看一眼通知/结果卡就知道是不是
     * OA 改表单改出来的问题，不用再抓一次包。
     */
    private fun appendNote(message: String, ctx: Ctx): String {
        val parts = ArrayList<String>(6)
        fun add(name: String, id: String?) {
            if (!id.isNullOrBlank()) parts += "$name=$id"
        }
        add("申请人", ctx.plan.mainId("applicant"))
        add("外出时间", ctx.plan.mainId("start"))
        add("回归时间", ctx.plan.mainId("end"))
        add("事由", ctx.plan.mainId("reason"))
        add("子表出发", ctx.plan.sonId("start"))
        add("子表返回", ctx.plan.sonId("end"))
        val mapped = (ctx.plan.main.values.map { it.id } + ctx.plan.son.values.map { it.id }).toSet()
        val unmapped = (ctx.schema.main + ctx.schema.son).filter {
            it.notNull && it.auth != "browse" && it.inputType != "flowdealoption" &&
                it.inputType != "linenumber" && it.id !in mapped
        }
        val tail = if (unmapped.isEmpty()) "" else
            "；表单必填未映射：" + unmapped.joinToString("，") { "${it.display}(${it.id})" }
        return message + "\n表单映射：" + parts.joinToString("，") + tail
    }

    // ───────────────────── 输入检查 ─────────────────────

    /** 只做“能不能解析、顺序对不对、事由合不合法”的本地检查，null 表示通过。 */
    private fun validateInput(req: Request): String? {
        val start = normalize(req.start) ?: return "外出时间格式应为 yyyy-MM-dd HH:mm"
        val end = normalize(req.end) ?: return "回归时间格式应为 yyyy-MM-dd HH:mm"
        val fmt = formatter("yyyy-MM-dd HH:mm")
        if (fmt.parse(end)!!.time <= fmt.parse(start)!!.time) return "回归时间必须晚于外出时间"
        val reason = req.reason.trim()
        if (reason.isEmpty()) return "外出事由不能为空"
        if (reason.length > 255) return "外出事由超过 255 字"
        return null
    }

    private fun sanitize(req: Request): Clean? {
        val start = normalize(req.start) ?: return null
        val end = normalize(req.end) ?: return null
        val reason = req.reason.trim()
        if (reason.isEmpty()) return null
        return Clean(start, end, reason)
    }

    private fun normalize(text: String): String? {
        val raw = text.trim().replace('T', ' ')
        val out = formatter("yyyy-MM-dd HH:mm")
        for (pattern in listOf(
            "yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm", "yyyy/MM/dd HH:mm:ss",
            "yyyy-MM-dd HH", "yyyy/MM/dd HH"
        )) {
            val parser = formatter(pattern)
            val parsed = runCatching { parser.parse(raw) }.getOrNull()
            if (parsed != null) return out.format(parsed)
        }
        return null
    }

    /**
     * 按 pattern 复用 SimpleDateFormat：构造一次要加载整套 locale 日期符号，
     * 一次提交表单（validate + sanitize + normalize）原来能 new 出十几个实例。
     * 这里按线程各自缓存（SimpleDateFormat 非线程安全，ThreadLocal 保证不共享），
     * 每次取值前把时区词/年份状态复位，行为与新建实例一致。
     */
    private val fmtCache = ThreadLocal.withInitial { HashMap<String, SimpleDateFormat>() }

    private fun formatter(pattern: String): SimpleDateFormat {
        val cache = fmtCache.get() ?: HashMap<String, SimpleDateFormat>().also { fmtCache.set(it) }
        val cached = cache[pattern]
        if (cached != null) {
            cached.timeZone = TZ
            return cached
        }
        return SimpleDateFormat(pattern, Locale.US).apply {
            isLenient = false
            timeZone = TZ
        }.also { cache[pattern] = it }
    }

    private fun workflowContext(
        memberId: String,
        accountId: String,
        formDataId: String,
        processTpl: String,
        token: String
    ): JSONObject = JSONObject().apply {
        put("appName", "collaboration")
        put("processXml", "")
        put("newGenerateNodeId", "")
        put("processId", "")
        put("caseId", "-1")
        put("currentActivityId", "")
        put("currentWorkitemId", "-1")
        put("currentUserId", memberId)
        put("currentAccountId", accountId)
        put("formData", formDataId)
        put("mastrid", formDataId)
        put("processTemplateId", processTpl)
        put("currentWorkItemIsInSpecial", false)
        put("isValidate", "true")
        put("debugMode", false)
        put("bussinessId", "")
        put("matchRequestToken", token)
        put("canBugReport", false)
    }

    private fun colMainData(
        summary: JSONObject,
        formDataId: String,
        saveId: String,
        formAppid: String,
        formView: String
    ): JSONObject {
        fun s(key: String, def: String = ""): String =
            summary.optString(key).orEmpty().ifBlank { def }

        return JSONObject().apply {
            put("importantLevel", s("importantLevel", "1"))
            put("canTrack", "1")
            put("trackType", s("trackType", "1"))
            put("zdgzry", "")
            put("resend", "false")
            put("newBusiness", "1")
            put("id", s("id"))
            put("prevArchiveId", "")
            put("colPigeonhole", "")
            put("bodyType", s("bodyType", "20"))
            put("tId", TEMPLATE_ID)
            put("relationId", "-1")
            put("formRecordid", formDataId)
            put("formParentid", "")
            put("formViewOperation", formView)
            put("formAppid", formAppid)
            put("DR", "")
            put("contentTemplateId", formAppid)
            put("contentRightId", formView)
            put("contentDataId", formDataId)
            put("replyCounts", "")
            put("contentSaveId", saveId)
            put("contentZWID", saveId)
            put("canForward", s("canForward", "1"))
            put("canModify", s("canModify", "1"))
            put("canEdit", s("canEdit", "0"))
            put("canDeleteNode", s("canDeleteNode", "true"))
            put("canEditAttachment", s("canEditAttachment", "1"))
            put("canArchive", s("canArchive", "1"))
            put("canScanCode", s("canScanCode", "0"))
            put("canSetSupervise", s("canSetSupervise", "1"))
            put("canAddComment", s("canAddComment", "1"))
            put("mergeDealType", s("mergeDealType"))
            put("processTermType", "")
            put("remindInterval", "")
            put("projectId", "")
            put("archiveId", "")
            put("deadline", "")
            put("deadlineDatetime", "")
            put("deadlineTemplate", "0")
            put("awakeDate", "")
            put("advanceRemind", "0")
            put("advancePigeonhole", "")
            put("archiveName", "")
            put("archiveAllName", "")
            put("attachmentArchiveId", "")
            put("caseId", "")
            put("currentaffairId", "")
            put("oldProcessId", "")
            put("isTemplateHasPigeonholePath", "false")
            put("referType", "")
            put("referId", "")
            put("unCancelledVisor", "")
            put("supervisorIds", "")
            put("detailId", "")
            put("supervisorNames", "")
            put("title", "")
            put("subject", s("subject"))
        }
    }

    private fun workflowDefinition(
        match: JSONObject,
        token: String
    ): JSONObject {
        val selected = match.optJSONArray("allSelectNodes") ?: JSONArray()
        val skipped = match.optJSONArray("allNotSelectNodes") ?: JSONArray()
        val conditions = JSONArray()
        for (i in 0 until selected.length()) {
            conditions.put(JSONObject().put("nodeId", selected.optString(i).orEmpty()).put("isDelete", "false"))
        }
        for (i in 0 until skipped.length()) {
            conditions.put(JSONObject().put("nodeId", skipped.optString(i).orEmpty()).put("isDelete", "true"))
        }
        val conditionInput = JSONObject().apply {
            put("condition", conditions)
            put("matchRequestToken", token)
        }
        return JSONObject().apply {
            put("process_desc_by", "xml")
            put("process_xml", "")
            put("readyObjectJSON", "")
            put("workflow_data_flag", "WORKFLOW_SEEYON")
            put("process_info", "")
            put("process_info_selectvalue", "")
            put("process_subsetting", "")
            put("moduleType", "1")
            put("workflow_newflow_input", "")
            put("process_rulecontent", "")
            put("workflow_node_peoples_input", "")
            put("workflow_node_condition_input", conditionInput.toString())
            put("toReGo", "false")
            put("dynamicFormMasterIds", "")
            put("processId", "")
            put("caseId", "-1")
            put("subObjectId", "-1")
            put("currentNodeId", "start")
            put("process_message_data", "")
            put("workflow_last_input", false)
            put("workflow_thisNodelast_input", "")
            put("processChangeMessage", "")
            put("process_event", "")
            put("newGenerateNodeId", "")
            put("newGenerateOtherNodeIds", "")
            put("splitDisplay", "")
        }
    }
}
