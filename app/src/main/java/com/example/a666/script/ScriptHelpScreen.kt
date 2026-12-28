package com.example.a666.script

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.ui.ha.hapticPress
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.isElderLayout

/**
 * 脚本帮助页：从没写过代码也能照着做出第一个定时任务。
 * 全部用「先看例子 → 再改一行」的方式讲，不引入变量、循环这些概念。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptHelpScreen(nav: NavHostController) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("脚本教程", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            H1("一分钟做出第一个脚本")
            Step(1, "点右上角「+」，出现一个默认例子（每天 8 点查询 + 有欠费就通知）。")
            Step(2, "把第一行的 08:00 改成你想要的时间，例如 07:30。")
            Step(3, "点「校验语法」——通过就说明格式没写错。")
            Step(4, "点「保存」，再把列表里这个脚本的开关打开。")
            Step(5, "第二天到点它会自己跑；也可以随时点「立即运行一次」先试。")
            Hint("脚本只调用 App 已有的功能：跑在线查询、写日志、发通知。它不会改数据库，也不会改你的设置。")

            H1("脚本只有两种行")
            Body("1）第一行永远是「什么时候执行」，只写一行。")
            Body("2）后面每行是「做什么」，从上到下依次执行。")
            Body("空行和以 # 开头的行会被忽略，可以拿来做注释。")

            H1("时间怎么写")
            Code("every day at 08:00")
            Body("每天 8:00 执行一次（24 小时制，08:00 不能写成 8 点）。")
            Code("every 30 minutes")
            Body("每 30 分钟执行一次，范围 5–1440 分钟。")

            H1("四个动作")
            TableRow("query online", "跑一遍在线查询，用的是在线查询页里当前保存的 Token 和小区范围。")
            TableRow("query online limit 32", "同上，但这一次用 32 路并发（1–256）。")
            TableRow("log \"文字\"", "往「运行日志」里写一行，方便你回来看它做过什么。")
            TableRow("notify \"文字\"", "发一条系统通知，手机在口袋里也能看到。")
            TableRow("set concurrency 64", "把并发改成 64（会影响之后的查询，直到你再改）。")

            H1("条件：只在满足时做一件事")
            Body("格式固定为：if 字段 比较符 数字 then 动作 end")
            Code("if owed > 0 then notify \"今天有欠费\" end")
            Body("意思是：如果这次查询里欠费户数大于 0，就发一条通知。条件不成立时这一行直接跳过。")
            Body("字段只能是下面 7 个，比较符只能是 > >= < <= == !=：")
            TableRow("owed", "本次查询里的欠费户数")
            TableRow("paid", "本次查询里的已缴户数")
            TableRow("blocked", "禁缴户数")
            TableRow("failed", "查询失败户数")
            TableRow("done / total", "已查户数 / 总户数")
            TableRow("token_invalid", "Token 是否失效（这个字段不写比较，直接 if token_invalid then … end）")

            H1("三个能直接用的例子")

            H2("例 1：每天 8 点查一遍，有欠费就通知")
            Code(
                "# 每天早上自动查\n" +
                    "every day at 08:00\n" +
                    "query online\n" +
                    "if owed > 0 then notify \"今天有欠费，打开 App 看名单\" end"
            )

            H2("例 2：每 30 分钟检查 Token 是否失效")
            Code(
                "every 30 minutes\n" +
                    "query online limit 8\n" +
                    "if token_invalid then notify \"Token 失效了，请重新授权\" end"
            )

            H2("例 3：只查指定小区，查完写一行总结")
            Code(
                "every day at 23:30\n" +
                    "query online communities \"中达尚城一品,阳光小区\"\n" +
                    "log \"夜间巡检完成\"\n" +
                    "notify \"夜间巡检完成，可查看日志\""
            )
            Body("多个小区用英文逗号隔开；写 communities 时整个名单要用英文双引号包起来。")

            H1("写错了会怎样")
            TableRow("「缺少触发时间」", "第一行没写 every 开头的时间。")
            TableRow("「看不懂这一行」", "拼写不对，比如 query onlin、log 后面没加引号。")
            TableRow("「条件要以 end 结尾」", "if 那一行结尾漏了 end。")
            TableRow("「引号里要写内容」", "log / notify 后面必须跟一对英文双引号。")
            Body("点「校验语法」时，报错会直接标出是第几行、错在哪，改完再校验一次即可。")

            H1("位置模拟（mock 系列）")
            Body("脚本可以顺带把手机位置改掉：开工前切到指定点，跑完再交还真实定位。坐标一律按 WGS-84 写，和 GPS 芯片同一套基准。")
            Code(
                "# 每天 8 点切到指定点，跑完查询再停模拟\n" +
                    "every day at 08:00\n" +
                    "mock set 39.9042 116.4074\n" +
                    "mock start\n" +
                    "log \"已切到北京\"\n" +
                    "query online\n" +
                    "mock stop"
            )
            TableRow("mock set 纬度 经度", "存一个目标坐标（不开始模拟）")
            TableRow("mock start", "用存下来的坐标开始模拟；也可以 mock start 39.90 116.40 直接指定")
            TableRow("mock cruise 纬度1 经度1 纬度2 经度2 速度", "从起点匀速走到终点，速度单位 m/s（0.1–30），默认循环")
            TableRow("mock stop", "停止模拟，系统里的 test provider 会被移除，位置立刻交还真实 GPS")
            TableRow("if mock then … end", "条件里可用字段 mock：当前是否正在模拟")
            Hint("前提：手机必须先被设成「模拟位置信息应用」（设置 → 开发者选项 → 选择模拟位置信息应用 → 缴费查询）。脚本不会替你去授权；没授权时 mock start 会失败，日志里会写一行。")
            Hint("脚本和「位置模拟」前台服务只能同时跑一个，先开始的占住：位置模拟在跑时脚本不会启动；脚本在跑时手动「开始模拟 / 开始巡航」会被拒绝。脚本自己写的 mock 指令属于脚本的一部分，照常执行。")

            H1("需要知道的几件事")
            Bullet("脚本跑查询要用 Token：Token 过期时脚本不会执行，只会在日志里写「没有可用 Token」。")
            Bullet("定时靠系统精确闹钟：第一次启用时，如果系统问「允许设定精确闹钟」，请点允许；否则可能延后几分钟。")
            Bullet("执行时会有「自动化脚本执行中」的常驻通知，跑完自动消失。")
            Bullet("App 被划掉、手机重启，定时依然有效（开机后会自动重排）。")
            Bullet("同一时间只跑一个脚本；如果手动查询正在跑，脚本会跳过并在日志里记一笔。")
            Bullet("脚本执行完不会解锁 App，也不影响应用锁。")

            Spacer(Modifier.height(10.dp))
            Text(
                "看完就可以回脚本页，把例子抄进编辑器试一次。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun H1(text: String) {
    Spacer(Modifier.height(14.dp))
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun H2(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun Body(text: String) {
    Text(text, fontSize = 12.5.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.padding(bottom = 4.dp)) {
        Text("·", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 12.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Hint(text: String) {
    Box(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .padding(10.dp)
    ) {
        Text(text, fontSize = 11.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Code(code: String) {
    Box(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E1E1E))
            .padding(12.dp)
    ) {
        Text(
            code, fontSize = 11.5.sp, lineHeight = 18.sp,
            fontFamily = FontFamily.Monospace, color = Color(0xFFE6E6E6)
        )
    }
}

@Composable
private fun Step(n: Int, text: String) {
    Row(Modifier.padding(bottom = 5.dp)) {
        Box(
            Modifier.size(18.dp).clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Text("$n", fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TableRow(left: String, right: String) {
    if (isElderLayout()) {
        // 老花眼档：150dp 定宽左列会被截，改成上下两行
        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Text(
                left, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
            Text(right, fontSize = 11.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            left, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(150.dp)
        )
        Text(right, fontSize = 11.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
