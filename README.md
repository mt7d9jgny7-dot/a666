# a666 · 小区缴费查询（Android）

小区缴费查询客户端。用于按小区/楼栋批量核对热用户缴费情况、维护室温与全网平衡数据、导出报表，并提供 6 级授权（基础 / 标准 / 专业 / 内测 / 开发者 等）的功能分级与实验室工具。

- 包名：`com.example.a666`
- 当前版本：**1.9.0（versionCode 289）**
- 语言/工具链：Kotlin + Jetpack Compose，AGP + Gradle Kotlin DSL，NDK 自研加固
- minSdk 26 / targetSdk 35 / compileSdk 35

> 本仓库只提供**源码**与 **Releases**。正式包所需的签名配置、符号文件不随仓库分发。

**表格导入通道**：`.xls` / `.xlsx` 支持在微信、QQ、文件管理里直接「分享到本应用」或「用其他应用打开」——App 收到后自动跳到「设置 → 数据管理」并开始扫描该表格，无需再点导入按钮；对方未授予文件读权限时会自动改走系统文件选择器，选一次同一文件即可继续。

---

## 一、在线更新（GitHub Releases）

客户端的「关于 → 检查更新」从**本仓库的 Releases**拉取版本列表，全程匿名访问 GitHub API，不需要任何 token。

| 项目 | 值 |
| --- | --- |
| 版本源 | `https://api.github.com/repos/mt7d9jgny7-dot/a666/releases` |
| 版本比较 | 只看 tag 形如 `a666-v<versionName>` 的 Release（例如 `a666-v1.8.28`），跳过 `draft` / `prerelease` |
| 比较规则 | tag 去掉前缀后按点分数字逐段比较，大于本机 `versionName` 即有更新 |
| 下载 | 取该 Release 里第一个 `*.apk` 资产，匿名下载；直连 GitHub 慢或被掐断时自动换国内加速镜像（`gh-proxy.com` / `ghproxy.net`）重试，全程自动、界面不提供额外入口 |
| 完整性校验 | 落盘字节数必须等于资产大小，且能作为 ZIP 打开并含 `AndroidManifest.xml`；不通过就删包换下一个源，绝不把半截包交给安装器 |
| 下载任务 | 挂在应用级作用域里跑，退出「检查更新」页不中断、重进页面不会起第二份任务，进度只在百分比变化时刷新 |
| 安装 | 校验通过后先把包公开一份到 `Download`（MediaStore，文件管理可见），再弹系统「打开方式」：只有一个处理程序时直接进安装器，多个时选『软件包安装程序』；都调不起来再点名常见安装器组件兜底 |

### 发版步骤

1. 本地出正式包：`gradlew.bat assembleRelease`
2. APK 命名规则：`缴费查询-<versionName>-<versionCode>-arm64.apk`（例如 `缴费查询-1.9.0-289-arm64.apk`）
   - 注意：GitHub 资产名不支持中文（会被丢弃），上传时资产名用拼音 `jiaofeichaxun-<versionName>-<versionCode>-arm64.apk`；本地交付件用中文名
3. 在 GitHub 上创建 Release：
   - Tag：`a666-v1.9.0`
   - 标题：`1.9.0`
   - 勾选 **Set as the latest release**，**不要**勾 draft / prerelease
   - 上传 APK 资产
4. 客户端下次点「检查更新」即可看到。

> 仓库里一条 Release 都没有时，客户端会提示「发布仓库里还没有本客户端的版本」，属正常。

---

## 二、构建

### 1. 环境

| 组件 | 版本/路径 |
| --- | --- |
| JDK | 17（Android Studio 自带 JBR 可用：`C:\Program Files\Android\Android Studio\jbr`） |
| Android SDK | compileSdk 35，build-tools 35+ |
| NDK | 27.2.12479018 |
| CMake | 3.22.1 |

### 2. 源码与签名

源码以**明文**提交，可直接阅读、检索、评审。两类内容不随仓库分发：

- **端点与平台标识**：供热平台基址、公众号 ID、机构号、OA 表单标识、属地、热网名等，构建期从本机 `secrets/endpoints.properties` 读入并生成 `BuildConfig` 字段；该文件不入库。
- **签名与密钥材料**：`secrets/` 下的签名库、请求签名私钥、符号文件。

缺少 `secrets/` 时仍可编译、可运行、可读全部逻辑，只是所有请求发不出去（相关字段为空串）；缺少签名配置时 `assembleRelease` 也可成功，产物是未签名包。

### 3. 命令

```bash
# 正式包（arm64-v8a）
gradlew.bat assembleRelease

# 追加 x86_64，便于在模拟器上跑（a666_basic_test 之类）
gradlew.bat assembleRelease -PwithX86=true
```

产物：`app/build/outputs/apk/release/app-release.apk`；符号文件在 `app/build/outputs/mapping/release/`。

---

## 三、代码结构

```
app/src/main/java/com/example/a666/
├── A666App.kt / MainActivity.kt        应用入口、Compose 导航宿主
├── PrefsManager.kt / PrefsProfiles.kt / PrefsStateColors.kt   偏好、配色主题
├── data/      (51)  Room 数据库、DAO、实体、仓库层、加密字段读写、导入导出、跑批持久化
├── logic/     (28)  缴费判定、楼栋/小区聚合、室温统计、矩阵计算、报表口径
├── network/    (8)  供热平台 / 全网平衡 / 温度接口客户端，请求签名，401 自动重登
├── ui/        (65)  各功能页（缴费查询、违规、楼栋、室温、全网小区、用户扫描、Token 库、
│                    在线查询、设置、关于、更新页、分级授权页…）
├── license/   (12)  6 级授权：密钥对、机器码绑定、req/key 导入导出、级别校验与拦截
├── security/   (4)  SQLCipher 打开/换钥、KeyStore 封装、截屏策略
├── oa/        (18)  OA 考勤打卡（定位、拍照、上报）
├── excel/      (7)  报表导出（xlsx）、分享进来的表格接收与导入
├── script/     (5)  自动化脚本 DSL（界面内热执行）
├── dev/       (14)  开发者模式：配色/参数/状态配色、实验室工具
└── update/     (3)  Updater（Release 拉取与版本比较）、ApkInstaller（会话安装）、
                     InstallResultReceiver（用户确认后拉起安装）
app/src/main/cpp/       NDK 加固（字符串与校验逻辑下沉 native，Anti-Debug）
```

要点：

- **数据层**：每个库文件由 SQLCipher 全量加密，敏感列再做字段级加密；每台设备独立派生密钥，库文件换钥走迁移流程。
- **网络层**：供热平台接口需要请求签名（签名材料不入库）；token 失效会自动重登，Token 手工录入后加密保存。
- **加固**：R8 full mode + 类名重命名到 `Lo/a;` 级别（`proguard-dict.txt` 命名字典）、`-repackageclasses`、资源裁剪、native 校验。

---

## 四、版本与发版约定

| 约定 | 说明 |
| --- | --- |
| `versionCode` | 单调递增，每次发版 +1 |
| `versionName` | 从 `1.9.x` 逐版步进（1.9.0 → 1.9.1 → …）；只有明确要求「步进到 1.10.x」才换大段，不自行跳版本 |
| 更新通道 | 只走本仓库 Releases，客户端不读其他地址 |

发版前自检清单：

1. `assembleRelease` 成功，包里 `versionName/versionCode` 正确；
2. 模拟器/真机装上后：主界面、缴费查询、Token 库、关于 → 检查更新 均可用；
3. 归档本次符号文件（不入库）；
4. 打 tag、建 Release、传 APK、设为 latest。

---

## 五、安全说明

- 本仓库**公开**。**不要**在本仓库提交：签名库、签名口令、平台私钥、符号文件、APK。`.gitignore` 已挡住这些路径。
- 签名材料一旦泄露会直接影响正式包的可信度，发现误提交请立即更换并重签后续版本；历史提交需用 `git filter-repo` 清理后再强推。

---

## 六、常见问题

**Q：为什么克隆下来能直接读源码，但请求全都失败？**
A：源码是明文，接口地址与平台标识在构建期从本机 `secrets/endpoints.properties` 注入，仓库里没有这些值；补齐后重新构建即可。

**Q：参数台账 `dev_params.csv` 打不开？**
A：该文件与 `docs/*.md` 仍以密文（`GITCRYPT`）提交，属于有意保留的例外。

**Q：`assembleRelease` 出了个 `app-release-unsigned.apk`？**
A：本地缺签名配置；`assembleRelease` 仍能成功，产物仅用于验证编译。

**Q：运行时报「缺少供热签名私钥」？**
A：本地未提供请求签名材料，补齐后重新构建即可。

**Q：检查更新报 `HTTP 404（仓库不可达或无权限）`？**
A：本仓库还没有任何 Release，或 tag 不是 `a666-v*` 格式；按「发版步骤」建一个即可。

**Q：检查更新报 `HTTP 403`？**
A：GitHub 匿名 API 限流（每小时 60 次）。稍后再试；频繁检查可考虑把检查间隔拉长。

---

## 七、许可与复用

### 1. 仓库地址

<https://github.com/mt7d9jgny7-dot/a666>

### 2. 许可

本仓库以 **a666 源码许可 1.0（非商业 · 同许可共享）** 发布，全文见 [`LICENSE`](LICENSE)。按实际使用归纳：

| 你可以 | 你必须 |
| --- | --- |
| 阅读、检索、克隆、编译、修改、自用（含改完自己装机用） | 分发时随附 `LICENSE` 与版权声明 |
| 免费把原版或修改版分享给别人 | 让接收方同样受这份许可约束，不得追加额外限制 |
| 把其中的算法、数据层、UI 组件用到自己的**非商业**工程 | 分发修改版时公开完整对应源码，不许只给二进制或藏在混淆层里 |

不可以：出售 / 收费分发 / 收费上架 / 付费 SaaS / 集成进商业产品或商业服务 / 企业内部经营性使用——**任何形式的商业使用**。

几点需要知道的事实：

- 这份许可**不是 OSI 认证的开源许可**，属「源码可见」（source-available）。GitHub 仓库页不会出现 `GPL-3.0` / `MIT` 之类的许可标识，会显示为自定义。
- 它只约束**法律层面**，不提供技术强制力：别人仍能克隆、编译、改，是否守约靠自觉与追责，别把它当成防破解手段。
- 早先一版 `LICENSE` 曾短暂是 GPL-3.0（提交 `1109f83`）。已经据此取得副本的人，其权利不会被后来的更换撤回；此后版本以本许可为准。
- 若以后想放开，只改 `LICENSE` 与本节即可（换成 MIT / Apache-2.0 就是常规开源；换成 PolyForm Noncommercial 就是现成的非商业许可）。

### 3. 复用步骤

```bash
git clone https://github.com/mt7d9jgny7-dot/a666.git
cd a666
```

1. 装 JDK 17、Android SDK（compileSdk 35）、NDK 27.2.12479018、CMake 3.22.1。
2. 在本机建 `secrets/endpoints.properties`（该目录已被 `.gitignore` 忽略，不要提交），按下面键名填你自己的平台值：

   | 键 | 用途 |
   | --- | --- |
   | `hp.api` / `hp.web` | 供热平台接口基址 / 网页基址 |
   | `hp.payQuery` / `hp.roomInfo` / `hp.getUser` | 缴费查询、房间信息、用户信息接口路径 |
   | `hp.oauth` / `hp.wechatId` / `hp.company` / `hp.wxReferer` | 授权入口、公众号 ID、公司名、Referer |
   | `oi.base` / `oi.orgId` | 全网平衡平台基址 / 机构号 |
   | `qw.host` / `qw.port` / `qw.prefix` | 热网数据主机、端口、接口前缀 |
   | `qw.netName` / `qw.sourceId` | 本公司热网名、热源号 |
   | `oa.base` / `oa.province` / `oa.city` | OA 基址、属地省市 |
   | `oa.templateId` / `oa.processId` / `oa.formId` / `oa.formRightId` / `oa.viewId` / `oa.outingType` / `oa.outingTitle` | OA 表单、流程、视图标识与外出单名 |

3. 请求签名私钥、签名库按你自己的主体另配（仓库不提供，`secrets/heatingpay_private_key.pkc8` 与 `secrets/*.jks` 均为本机文件）。
4. 参数台账 `app/src/main/assets/dev_params.csv` 是密文提交，且内容与你自己平台无关——用自己的表格替换即可，或保持空文件（参数台账页会显示为空）。

```bash
gradlew.bat assembleRelease            # 正式包（arm64-v8a）
gradlew.bat assembleRelease -PwithX86=true   # 追加 x86_64 供模拟器
```

### 4. 不随仓库分发的东西

签名库与口令、请求签名私钥、符号文件、平台端点与后台标识、参数台账。这些缺一不影响阅读与二次开发，只影响「能否真的发出请求」。

### 5. 授权体系

`license/` 下的六级授权（基础 / 标准 / 专业 / 内测 / 开发者 / 所有者）与密钥生成端是两条独立链路：客户端只带公钥、由离线端签发 `.key`。**公钥可以公开，私钥不在本仓库**；若你的复用不需要分级，直接删掉 `license/` 与各级别守卫逻辑即可，其余模块不依赖它。



