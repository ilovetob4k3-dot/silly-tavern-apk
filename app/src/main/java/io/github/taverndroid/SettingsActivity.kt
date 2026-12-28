package io.github.taverndroid

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What belongs to the phone and the server; the look is set on the App Settings screen inside SillyTavern,
 * which leads here. Laid out like that screen (see [SettingsUi]). Options are written when Save is tapped,
 * so that SillyTavern restarts once for all of them; buttons act right away.
 */
class SettingsActivity : ComponentActivity() {
    /**
     * An option that was changed and not saved yet. [problem] says what is wrong with the new value,
     * [config] writes it to config.yaml and [apply] to the app's own settings.
     */
    private class Change(
        val restart: Boolean,
        val problem: () -> String? = { null },
        val config: ((ConfigYaml) -> Unit)? = null,
        val apply: () -> Unit = {},
    )

    private val changes = LinkedHashMap<String, Change>()
    private lateinit var prefs: Prefs
    private lateinit var paths: StPaths
    private lateinit var ui: SettingsUi
    private lateinit var status: TextView
    private lateinit var stInfo: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: TextView
    private var showServerPlugins: ((Boolean) -> Unit)? = null
    private var refreshBattery: (() -> Unit)? = null
    private var refreshSplash: (() -> Unit)? = null
    private var busy: Dialog? = null
    private var busyText: TextView? = null

    private val pickImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmImport(uri)
    }
    private val pickSplash = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) applySplash(uri)
    }
    private val pickIcon = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) applyIcon(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ui = SettingsUi(this).apply { edgeToEdge() }
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        paths = StPaths(this)
        val list = ui.column(14).apply { setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(20)) }
        build(list)
        val footer = ui.buttons(
            ui.button(tr("Save", "保存"), primary = true) { save() },
            ui.button(tr("Close", "关闭")) { finish() },
        ).apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10)) }
        ui.show(ScrollView(this).apply { addView(list) }, footer)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (changes.isEmpty()) return finish()
                ui.message(null, tr("Save your changes?", "保存改动吗？"), tr("Save", "保存") to ::save, tr("Discard", "不保存") to ::finish)
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { ServerController.state.collect { updateServerStatus(it) } }
                launch { StUpdater.state.collect { renderUpdate(it) } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshBattery?.invoke()
    }

    override fun onDestroy() {
        hideBusy()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- content

    private fun build(list: LinearLayout) {
        list.addView(ui.header(tr("Phone & Server Settings", "酒馆 App 设置")))
        serverSection(list)
        interfaceSection(list)
        backgroundSection(list)
        appearanceSection(list)
        val config = runCatching { ConfigYaml(paths.config.readText()) }.getOrNull() // null before the first start
        if (config != null) backupSection(list, config)
        dataSection(list)
        systemSection(list, config)
        if (config != null) {
            modelSection(list, config)
            keysSection(list, config)
        }
        updateSection(list)
        characterLibrarySection(list)
        developmentSection(list)
        aboutSection(list)
    }

    private fun serverSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_server, "SillyTavern")
        status = ui.facts()
        body.addView(status)
        body.addView(ui.buttons(
            ui.button(tr("Restart", "重启酒馆"), R.drawable.ic_rotate_right) { ServerService.restart(this) },
            ui.button(tr("Logs", "查看日志"), R.drawable.ic_server) { startActivity(Intent(this, LogActivity::class.java)) },
            ui.button(tr("Quit", "退出"), R.drawable.ic_right_from_bracket) {
                ui.confirm(
                    tr("Quit SillyTavern?", "退出酒馆？"),
                    tr("This stops the server and removes its notification, the same as swiping the app away in recent apps.",
                        "会结束后台的酒馆程序和通知，跟在最近任务里划掉一样。"),
                    tr("Quit", "退出"),
                ) { ServerService.exit(this) }
            },
        ))
    }

    private fun interfaceSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_display, tr("Interface", "显示"))
        scaleSetting(body)
        toggle(body, tr("Hide Status Bar", "收起状态栏"),
            tr("Hides the bar with the time and battery. Swipe down from the top edge to see it for a moment.",
                "隐藏顶部的时间、电量栏。从屏幕顶端往下滑可以临时叫出来。"), prefs.hideStatusBar) { prefs.hideStatusBar = it }
        toggle(body, tr("Hide Navigation Bar", "收起导航条"),
            tr("Hides the navigation or gesture bar. Swipe up from the bottom edge to see it for a moment.",
                "隐藏底部的导航条 / 手势条。从屏幕底部往上滑可以临时叫出来。"), prefs.hideNavigationBar) { prefs.hideNavigationBar = it }
        toggle(body, tr("Keep Screen On", "屏幕常亮"),
            tr("The screen doesn't turn off by itself while the chat is open.", "停在聊天界面时不自动息屏。"), prefs.keepScreenOn) { prefs.keepScreenOn = it }
        toggle(body, tr("Extra Screens", "额外界面"),
            tr("App Settings inside SillyTavern, a theme per character or chat, the full-screen message editor, chat and menu " +
                "thinning. They come from TauriTavern.\n\nTurn this off to see SillyTavern exactly as it is without them, for " +
                "example to find out whether they cause a problem.",
                "酒馆里的 App 设置、按角色或聊天绑定主题、全屏输入框、聊天和菜单瘦身，来自 TauriTavern。\n\n关掉后就是原版酒馆的界面，排查问题时可以试试。"),
            prefs.extraScreens) { prefs.extraScreens = it }
        body.addView(ui.row(tr("Low-Power Preset", "省电流畅"),
            tr("Changes four of SillyTavern's own user settings: No Blur Effect on, Reduced Motion on, Streaming FPS 12, # Messages " +
                "to Load 30. Nothing changes until you tap it, and you can change each of them back in User Settings.",
                "把酒馆的四项设置调成更省电、更流畅：No Blur Effect 开、Reduced Motion 开、Streaming FPS 12、# Messages to Load 30。不点就不会改。"),
            ui.button(tr("Apply", "一键开启"), R.drawable.ic_bolt) { confirmPerfTweak() }))
    }

    private fun backgroundSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_bell, tr("Notifications & Background", "后台运行"))
        toggle(body, tr("Reply Notifications", "回复通知"),
            tr("Notifies you when a character has replied while the app is in the background.", "app 在后台时，角色回复了就发通知。"),
            prefs.notifyReplies) { prefs.notifyReplies = it }
        toggle(body, tr("Show Reply Text", "通知里显示回复内容"),
            tr("Off: the notification only says who replied.", "关闭时通知只写「某某回复了你」。"), prefs.notifyReplyText) { prefs.notifyReplyText = it }
        toggle(body, tr("Keep CPU Awake While Replying", "生成时保持 CPU 唤醒"),
            tr("Replies finish while the screen is off. Released as soon as the reply is done.", "息屏时回复也能写完；回复结束就释放。"),
            prefs.wakeDuringGeneration) { prefs.wakeDuringGeneration = it }
        val battery = ui.note("")
        refreshBattery = {
            battery.text = if (Background.isUnrestricted(this)) {
                tr("Battery: unrestricted. Replies continue while you use other apps.", "电池：不限制 ✓（切到别的 app 时回复也能继续生成）")
            } else {
                tr("Battery: optimised by the system. Some phones pause replies when you leave the app; allow unrestricted use to prevent that.",
                    "电池：系统优化中。vivo 等手机切到后台后可能会暂停回复，建议点下面「允许不限制」。")
            }
        }.also { it() }
        body.addView(battery)
        body.addView(ui.buttons(
            ui.button(tr("Allow Unrestricted", "允许不限制"), R.drawable.ic_battery_full) { Background.requestUnrestricted(this) },
            ui.button(tr("System Settings", "系统应用设置"), R.drawable.ic_arrow_up_right_from_square) { Background.openAppSettings(this) },
        ))
    }

    private fun appearanceSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_image, tr("Splash & Icon", "开屏和图标"))
        val splash = ui.note("")
        refreshSplash = {
            splash.text = if (Appearance.customSplash(this) != null) tr("Splash: your picture", "开屏：自己选的图") else tr("Splash: standard picture", "开屏：默认图")
        }.also { it() }
        body.addView(ui.row(tr("Splash Picture", "开屏图片"),
            tr("Your picture fills the whole screen while SillyTavern starts, with the title and progress bar at the bottom. Upright " +
                "pictures fit best. You see it the next time the app starts.",
                "自己选的图会铺满整个开屏，「Silly Tavern」和进度条压在下方，竖图最合适。下次打开酒馆时生效。"),
            ui.column(8).apply {
                addView(splash)
                addView(ui.buttons(
                    ui.button(tr("Choose", "换开屏图片"), R.drawable.ic_image) { pickSplash.launch(images()) },
                    ui.button(tr("Reset", "恢复默认"), R.drawable.ic_rotate_left) {
                        Appearance.resetSplash(this@SettingsActivity)
                        refreshSplash?.invoke()
                        toast(tr("The standard splash is back the next time the app starts", "下次打开酒馆时换回默认开屏"))
                    },
                ))
            }, below = true))
        body.addView(ui.row(tr("Home Screen Icon", "桌面图标"),
            tr("Android doesn't let an app change its own icon, so this adds a shortcut with your picture to the Home Screen. It opens " +
                "the app just the same; you can put the original icon in a folder. Choosing another picture later changes the shortcut. " +
                "If nothing happens, allow Home Screen shortcuts for this app in the phone's settings.\n\nThe small icon in " +
                "notifications becomes a white outline of the picture. Pictures with a plain background work best.",
                "安卓不允许 app 换掉自己的图标，所以会在桌面上新建一个用这张图的「酒馆」快捷方式，点它一样打开酒馆；原来的图标可以收进文件夹。以后再选一张，会直接换掉这个快捷方式的图。点了没反应的话，到手机设置里给「酒馆」打开「桌面快捷方式」权限再试。\n\n通知左边和状态栏的小图标会换成从这张图抠出来的白色剪影（安卓规定那里只能是单色）。背景干净的图抠得最好，抠不出像样的图案就还用门的剪影。vivo 这类手机的通知左边画的是 app 本体的图标，app 自己改不了，那里会一直是默认的门。"),
            ui.buttons(
                ui.button(tr("Choose", "用一张图"), R.drawable.ic_image) { pickIcon.launch(images()) },
                ui.button(tr("Reset", "恢复默认"), R.drawable.ic_rotate_left) {
                    Appearance.resetIcon(this)
                    ServerService.refreshNotification(this)
                    toast(tr("The notification icon is the standard one again. Remove the shortcut by holding it on the Home Screen",
                        "通知里的图标换回默认的门了。桌面上自己建的那个快捷方式，长按它就能移除"))
                },
            ), below = true))
    }

    private fun backupSection(list: LinearLayout, config: ConfigYaml) {
        val body = ui.section(list, R.drawable.ic_clock_rotate_left, tr("Chat Backups", "聊天备份"))
        configToggle(body, config, tr("Automatic Chat Backups", "自动备份聊天"),
            tr("SillyTavern keeps a copy of a chat when it saves it. You find them in the chat list, under the clock.",
                "酒馆保存聊天时自动留一份备份，在聊天列表里可以找到。"), "backups.chat.enabled", true)
        // 0 would make SillyTavern delete every backup there is
        val limit = tr("Backup limits: enter -1 for unlimited, or a number from 1", "备份数量请填 -1（不限）或 1 以上的数字")
        configNumber(body, config, tr("Backups per character or group", "每个角色或群组保留几份"),
            tr("How many copies stay for the same character or group. The same number applies to copies of your settings.",
                "同一个角色或群组最多保留几份。设置文件的备份也按这个数量。"), "backups.common.numberOfBackups", 50) { if (it == -1 || it >= 1) null else limit }
        configNumber(body, config, tr("Total backup files", "备份总数"), null, "backups.chat.maxTotalBackups", -1) { if (it == -1 || it >= 1) null else limit }
        body.addView(ui.note(tr("Use -1 for unlimited. Oldest backups are removed first when a limit is exceeded.", "-1 表示不限。超过上限时先删最旧的备份。")))
    }

    private fun dataSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_box_archive, tr("Your Data", "数据"))
        val folder = "${tr("Download", "下载")}/${FileSaver.FOLDER}"
        body.addView(ui.row(tr("Export and Import", "导出和导入"),
            tr("Export saves everything as one zip in $folder/: chats, characters, lorebooks, presets, settings, API keys " +
                "(secrets.json), plugins and extensions. Keep that file to yourself.\n\nImport adds the files from such a zip: files in " +
                "it replace yours, the rest stays. Before importing, the app saves your current data to $folder/${BackupManager.AUTO_FOLDER}/ " +
                "(the newest ${BackupManager.KEEP_AUTO} stay).",
                "导出：打包成 zip 存到 $folder/。包含聊天、角色卡、世界书、预设、设置、secrets.json（API key）、插件和扩展。请妥善保管这个文件。\n\n导入：合并覆盖，zip 里有的文件覆盖进来，没有的保留。导入前会先自动备份到 $folder/${BackupManager.AUTO_FOLDER}/（只留最近 ${BackupManager.KEEP_AUTO} 个）。zip 格式见 README。"),
            ui.buttons(
                ui.button(tr("Export", "一键导出"), R.drawable.ic_file_export) { runExport() },
                ui.button(tr("Import", "导入 zip"), R.drawable.ic_file_import) {
                    pickImport.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                },
            ), below = true))
    }

    private fun systemSection(list: LinearLayout, config: ConfigYaml?) {
        val body = ui.section(list, R.drawable.ic_sliders, tr("System", "系统"))
        if (config != null) proxySettings(body, config)

        val (access, refreshAccess) = ui.disclosure(body, tr("Other Devices & Login", "局域网和登录")) {
            if (prefs.lanAccess) tr("Wi-Fi", "已开放") else tr("This phone only", "只限本机")
        }
        toggle(access, tr("Allow Devices on Your Wi-Fi", "允许局域网里的其他设备访问"),
            tr("Off: SillyTavern can only be reached on this phone. On: a computer on the same Wi-Fi can open it with the login below. " +
                "SillyTavern checks that login (basic auth). If your config.yaml turns on enableUserAccounts and perUserBasicAuth, each " +
                "user's own login is used instead, and this app can't sign in by itself.",
                "默认关闭，只在本机 127.0.0.1 监听。打开后由 SillyTavern 自己的基础认证（basic auth）检查登录：同一 Wi-Fi 下的电脑用下面的账号密码登录；如果 config.yaml 里开了 enableUserAccounts 和 perUserBasicAuth，就改用各个用户自己的账号密码（这种设置下本 app 自己没法自动登录）。"),
            prefs.lanAccess, restart = true) { prefs.lanAccess = it; refreshAccess() }
        val login = ui.facts()
        val showLogin = { login.text = "${tr("User name", "用户名")}: ${prefs.lanUser}\n${tr("Password", "密码")}: ${prefs.lanPassword}" }
        showLogin()
        access.addView(ui.row(tr("Login", "登录账号"),
            tr("Other apps on this phone can reach SillyTavern's address too, so it always asks for this login. This app signs in by " +
                "itself. You need it to open http://127.0.0.1:${prefs.port} in Chrome on this phone.",
                "手机上的其他 app 也能连到 127.0.0.1，所以酒馆总要登录（这个 app 自己会自动登录）。在手机的 Chrome 里打开 http://127.0.0.1:${prefs.port} 时，Chrome 会要你输入这里的用户名和密码。"),
            login, below = true))
        access.addView(ui.buttons(
            ui.button(tr("Copy Name", "复制用户名")) { copy(prefs.lanUser, sensitive = false) },
            ui.button(tr("Copy Password", "复制密码")) { copy(prefs.lanPassword) },
            ui.button(tr("New Password", "换个密码")) {
                prefs.lanPassword = Prefs.randomPassword()
                showLogin()
                ServerService.restart(this)
            },
            uneven = true,
        ))

        val (server, _) = ui.disclosure(body, tr("Server", "服务器")) { "${tr("Port", "端口")} ${prefs.port}" }
        number(server, tr("Port", "端口"),
            tr("Standard: ${Prefs.DEFAULT_PORT}. Choose another one if a different program uses it, such as SillyTavern in Termux.",
                "默认 ${Prefs.DEFAULT_PORT}。如果 Termux 里的酒馆也开着并占用了同一个端口，就换一个。"),
            prefs.port, { if (it in 1024..65535) null else tr("Port: enter a number from 1024 to 65535", "端口请填 1024～65535 之间的数字") }) { prefs.port = it }
        number(server, tr("Memory Limit (MB)", "Node.js 内存上限（MB）"),
            tr("0 = automatic. Raise it if the server crashes with very long chats or vector storage.", "0 = 自动。聊天很长或用向量存储时服务器崩溃，可以调大。"),
            prefs.nodeHeapMb, { if (it == 0 || it in 256..16384) null else tr("Memory limit: enter 0 or a number from 256 to 16384", "内存上限请填 0 或 256～16384") }) { prefs.nodeHeapMb = it }
        showServerPlugins = toggle(server, tr("Server Plugins", "启用服务端插件"),
            tr("Turns server plugins on whatever config.yaml says.", "不管 config.yaml 里怎么写，都打开 server plugins。"),
            prefs.serverPlugins, restart = true) { prefs.serverPlugins = it }
    }

    private fun proxySettings(body: LinearLayout, config: ConfigYaml) {
        val enabled = config.getBoolean("requestProxy.enabled", false)
        val address = config.get("requestProxy.url").orEmpty().takeUnless { it == EXAMPLE_PROXY }.orEmpty()
        val bypass = config.getList("requestProxy.bypass").joinToString("\n")
        val (proxy, _) = ui.disclosure(body, tr("Request Proxy", "请求代理")) { if (enabled) address else tr("Off", "关") }
        val on = ui.switch(tr("Enable Request Proxy", "启用请求代理"), enabled) {}
        val url = ui.input(tr("Request Proxy URL", "代理地址"), address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, placeholder = "http://127.0.0.1:7890")
        val direct = ui.input(tr("Bypass (one per line)", "不走代理的地址（每行一个）"), bypass,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, lines = 4)
        fun lines() = direct.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val note = {
            note("requestProxy", on.isChecked == enabled && url.text.toString().trim() == address && direct.text.toString() == bypass, Change(
                restart = true,
                problem = {
                    val scheme = url.text.toString().trim().substringBefore("://", "")
                    if (on.isChecked && scheme !in PROXY_KINDS) tr("Request proxy: enter an address such as http://127.0.0.1:7890", "代理地址请写成 http://127.0.0.1:7890 这样") else null
                },
                config = { yaml ->
                    yaml.set("requestProxy.enabled", on.isChecked)
                    if (url.text.isNotBlank()) yaml.set("requestProxy.url", url.text.toString().trim())
                    yaml.setList("requestProxy.bypass", lines())
                },
            ))
        }
        on.setOnCheckedChangeListener { _, _ -> note() }
        url.doAfterTextChanged { note() }
        direct.doAfterTextChanged { note() }
        proxy.addView(ui.row(tr("Enable Request Proxy", "启用请求代理"), null, on))
        proxy.addView(ui.row(tr("Request Proxy URL", "代理地址"),
            tr("Possible kinds: ", "支持的类型：") + PROXY_KINDS.joinToString(", "), url, below = true))
        proxy.addView(ui.row(tr("Bypass (one per line)", "不走代理的地址（每行一个）"), null, direct, below = true))
        proxy.addView(ui.note(tr("Matching hosts connect directly. Applies to everything the server requests.", "这些地址直接连接。对服务器发出的所有请求生效。")))
    }

    private fun modelSection(list: LinearLayout, config: ConfigYaml) {
        val body = ui.section(list, R.drawable.ic_brain, tr("Models", "模型"))
        val depth = config.getInt("claude.cachingAtDepth", -1)
        val now = when {
            !config.getBoolean("claude.enableSystemPromptCache", false) && depth < 0 -> 0
            config.getBoolean("claude.extendedTTL", false) -> 2
            else -> 1
        }
        val label = tr("Claude Prompt Cache", "Claude 提示词缓存")
        body.addView(ui.row(label,
            tr("Claude charges less for the part of a prompt that it has seen shortly before. 5m keeps it for five minutes, 1h for an " +
                "hour. Storing it costs 1.25 or 2 times the normal price.\n\nThis pays off only while the beginning of your prompt stays " +
                "the same. Lorebook entries or macros like {{random}} near the top change it with every message, and then you pay more " +
                "instead of less.\n\nWorks with Claude, and with Claude models on OpenRouter.",
                "提示词里和上一次相同的部分，Claude 收费更低。5m 保留五分钟，1h 保留一小时；写入缓存的价格是平时的 1.25 倍或 2 倍。\n\n只有提示词开头一直不变时才划算：靠前的世界书条目或 {{random}} 这类宏每次都会变，反而更贵。\n\n适用于 Claude，以及 OpenRouter 上的 Claude 模型。"),
            ui.choice(label, listOf(tr("Off", "关"), tr("5m (Default TTL)", "5 分钟（默认）"), tr("1h (Extended)", "1 小时")), now) { chosen ->
                note("promptCache", chosen == now, Change(restart = true, config = { yaml ->
                    yaml.set("claude.enableSystemPromptCache", chosen > 0)
                    if (chosen == 0) yaml.set("claude.cachingAtDepth", -1) else if (depth < 0) yaml.set("claude.cachingAtDepth", 0)
                    yaml.set("claude.extendedTTL", chosen == 2)
                }))
            }, below = true))
    }

    private fun keysSection(list: LinearLayout, config: ConfigYaml) {
        val body = ui.section(list, R.drawable.ic_shapes, tr("Misc", "其他"))
        configToggle(body, config, tr("Allow Keys Exposure", "允许查看 API key"),
            tr("On: your saved API keys can be viewed and copied inside SillyTavern. Extensions can read them too, so leave this off " +
                "unless you need it.", "打开后可以在酒馆里查看、复制已保存的 API key。扩展也能读到，用不着就别开。"), "allowKeysExposure", false)
    }

    private fun updateSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_cloud_arrow_down, tr("SillyTavern Version", "SillyTavern 本体"))
        stInfo = ui.facts()
        showStInfo()
        body.addView(stInfo)
        updateStatus = ui.note("").apply { setTextIsSelectable(true) }
        body.addView(updateStatus)
        updateButton = ui.button(tr("Check for Updates", "检查更新"), primary = true) { onUpdateButton() }
        body.addView(updateButton)
        val label = tr("Package Source", "装依赖用的 npm 源")
        body.addView(ui.row(label,
            tr("Where an update downloads the parts SillyTavern needs (npm). Use the mirror if the official one is slow or blocked.\n\n" +
                "An update first saves a backup, then downloads the new version from GitHub and installs it on the phone. Your data is kept " +
                "separately and isn't touched.",
                "升级时从哪里下载依赖。\n\n升级会先自动备份，再从 GitHub 下载新版、在手机上装依赖。需要能连上 GitHub（开 VPN 即可）。程序和数据分开放，升级不会动你的数据。"),
            ui.choice(label, listOf(tr("Official (npmjs.org)", "官方（npmjs.org）"), tr("Mirror in China (npmmirror)", "国内镜像（npmmirror）")),
                if (prefs.npmRegistry == Prefs.NPM_MIRROR) 1 else 0) { prefs.npmRegistry = if (it == 1) Prefs.NPM_MIRROR else Prefs.NPM_OFFICIAL }, below = true))
        val bundled = BuildConfig.ST_BUNDLE.substringBefore('-')
        body.addView(ui.row(tr("Program Files", "程序文件"),
            tr("Unpacks the SillyTavern $bundled that came with the app again. This repairs damaged files and also undoes updates made " +
                "inside the app. Your data stays.", "重新解压安装包自带的 SillyTavern $bundled：能修复损坏的程序文件，app 内升级过的话也会换回这个版本。数据不受影响。"),
            ui.button(tr("Restore Bundled Version", "恢复到安装包自带版本"), R.drawable.ic_wrench) {
                ui.confirm(tr("Restore SillyTavern $bundled?", "恢复到安装包自带的 SillyTavern $bundled？"),
                    tr("The program files are replaced with the ones from the app. Your data stays.", "程序文件会换回安装包自带的版本。数据不受影响。"),
                    tr("Restore", "恢复")) { resetProgram() }
            }, below = true))
    }

    private fun characterLibrarySection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_address_book, "Character Library")
        toggle(body, tr("Browser for JanitorAI", "CL browser (JanitorAI)"),
            tr("Lets Character Library's cl-helper browse JanitorAI and recover hidden definitions with this app's built-in browser. " +
                "While it does (from its first request until its hidden pages are closed, plus 30 seconds), web debugging is on for " +
                "this app: only the app itself and a computer you authorised for USB debugging can connect. The rest of the time it is " +
                "off, unless you turn on Web Debugging below.",
                "让 Character Library 的 cl-helper 用本 app 自带的浏览器逛 JanitorAI、找回隐藏的定义。使用期间（从第一次请求到隐藏页面关闭后 30 秒）会打开网页调试：只有 app 自己和你授权过 USB 调试的电脑能连接。其余时间是关的，除非你打开了下面的「网页调试」。"),
            prefs.clBrowser, restart = true) { prefs.clBrowser = it }
        body.addView(ui.row(tr("Sign In", "登录网站"),
            tr("Opens the site in the app's own browser. Character Library takes the sign-in from there.", "在 app 自带的浏览器里打开网站，Character Library 会用那里的登录状态。"),
            ui.buttons(*(listOf(ui.button("JanitorAI") { startActivity(Intent(this, SignInBrowserActivity::class.java)) }) +
                listOf("chartavern", "chub").mapNotNull(SignInSites::find).map { site ->
                    // the same window CL opens from its own Sign in button
                    ui.button(site.title) { startActivity(Intent(this, SignInBrowserActivity::class.java).putExtra(SignInBrowserActivity.EXTRA_SITE, site.key)) }
                }).toTypedArray(), uneven = true), below = true))
        body.addView(ui.row("cl-helper",
            tr("Character Library's server plugin: site sign-ins, JanitorAI, Saucepan capture. This copies it out of Character Library " +
                "into SillyTavern, turns on Server Plugins and restarts SillyTavern. Install Character Library first; later updates come " +
                "from its Settings > Info.",
                "Character Library 的服务端插件（网站登录、JanitorAI、Saucepan）。会把它从 Character Library 复制到酒馆里，打开「启用服务端插件」并重启酒馆。要先装好 Character Library；以后在它的 Settings > Info 里更新。"),
            ui.button(tr("Install", "安装"), R.drawable.ic_plug) { offerClHelperInstall() }))
    }

    private fun developmentSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_code, tr("Development", "高级"))
        toggle(body, tr("Web Debugging", "网页调试"),
            tr("Lets Chrome on a computer inspect the page at chrome://inspect. For finding problems. The browser for JanitorAI also " +
                "turns it on while it is used.", "电脑 Chrome 打开 chrome://inspect 可以调试酒馆页面（排查问题时用）。上面的 CL browser 在用的时候也会临时打开，用完自动关掉。"),
            prefs.webDebugging) { prefs.webDebugging = it }
        body.addView(ui.button(tr("Edit config.yaml", "编辑 config.yaml"), R.drawable.ic_pen_to_square) { startActivity(Intent(this, ConfigEditorActivity::class.java)) })
        body.addView(ui.button(tr("Clear Frontend Cache", "清除前端编译缓存"), R.drawable.ic_eraser) {
            ui.confirm(tr("Clear the frontend cache?", "清除前端编译缓存？"),
                tr("SillyTavern restarts, and the next start takes a little longer. Worth a try when the page looks broken.", "酒馆会重启，下次打开稍慢一点。界面显示异常时可以试试。"),
                tr("Clear", "清除")) {
                val app = applicationContext
                lifecycleScope.launch {
                    try {
                        ServerController.stop()
                        withContext(Dispatchers.IO) { Fs.deleteTree(File(StPaths(app).data, "_webpack")) }
                    } finally {
                        withContext(NonCancellable) { ServerController.start(app) }
                    }
                }
            }
        })
    }

    private fun aboutSection(list: LinearLayout) {
        val body = ui.section(list, R.drawable.ic_circle_info, tr("About", "关于"))
        body.addView(ui.facts(
            "${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}\n" +
                "${tr("Comes with", "安装包自带")} SillyTavern ${BuildConfig.ST_BUNDLE}\n" +
                "${tr("Data", "数据目录")}: ${paths.data.absolutePath}\n" +
                "${tr("Log", "日志")}: ${paths.serverLog.absolutePath}",
        ))
        body.addView(ui.note(getString(R.string.license_notice)))
        body.addView(ui.buttons(
            ui.button(tr("Licenses", "开源许可"), R.drawable.ic_file_export) { startActivity(Intent(this, LicensesActivity::class.java)) },
            ui.button(tr("Source Code", "源代码和新版本"), R.drawable.ic_arrow_up_right_from_square) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.source_url))))
            },
        ))
    }

    // ---------------------------------------------------------------- options

    /** Remembers [change] under [key], or forgets it when the option is back to what is saved ([same]). */
    private fun note(key: String, same: Boolean, change: Change) {
        changes.remove(key)
        if (!same) changes[key] = change
    }

    /** Returns a way to show a value that was saved by something else in the meantime. */
    private fun toggle(body: LinearLayout, label: String, help: String?, value: Boolean, restart: Boolean = false, apply: (Boolean) -> Unit): (Boolean) -> Unit {
        var saved = value
        lateinit var switch: CompoundButton
        switch = ui.switch(label, value) { on -> note(label, on == saved, Change(restart) { apply(on) }) }
        body.addView(ui.row(label, help, switch))
        return { now ->
            saved = now
            switch.isChecked = now
            changes.remove(label)
        }
    }

    private fun configToggle(body: LinearLayout, config: ConfigYaml, label: String, help: String, path: String, default: Boolean) {
        val saved = config.getBoolean(path, default)
        body.addView(ui.row(label, help, ui.switch(label, saved) { on -> note(path, on == saved, Change(true, config = { it.set(path, on) })) }))
    }

    private fun number(body: LinearLayout, label: String, help: String?, saved: Int, problem: (Int) -> String?, apply: (Int) -> Unit) =
        numberRow(body, label, help, saved, problem) { read -> Change(true, { read()?.let(problem) ?: problemIfEmpty(label, read()) }) { apply(read()!!) } }

    private fun configNumber(body: LinearLayout, config: ConfigYaml, label: String, help: String?, path: String, default: Int, problem: (Int) -> String?) =
        numberRow(body, label, help, config.getInt(path, default), problem) { read ->
            Change(true, { read()?.let(problem) ?: problemIfEmpty(label, read()) }, config = { it.set(path, read()!!) })
        }

    private fun problemIfEmpty(label: String, value: Int?) = if (value == null) tr("$label: enter a number", "$label：请填数字") else null

    private fun numberRow(body: LinearLayout, label: String, help: String?, saved: Int, problem: (Int) -> String?, change: (() -> Int?) -> Change) {
        val input: EditText = ui.number(label, saved, signed = problem(-1) == null)
        input.doAfterTextChanged { note(label, it.toString() == saved.toString(), change { input.text.toString().toIntOrNull() }) }
        body.addView(ui.row(label, help, input, below = true))
    }

    private fun scaleSetting(body: LinearLayout) {
        val label = tr("UI Scale", "整体缩放")
        val value = ui.text("${prefs.uiScale}%", bold = true)
        val steps = (Prefs.MAX_SCALE - Prefs.MIN_SCALE) / SCALE_STEP
        val bar = SeekBar(this).apply {
            max = steps
            progress = (prefs.uiScale - Prefs.MIN_SCALE) / SCALE_STEP
            contentDescription = label
            progressTintList = ColorStateList.valueOf(ui.palette.accent)
            progressBackgroundTintList = ColorStateList.valueOf(ui.palette.muted)
            thumbTintList = ColorStateList.valueOf(ui.palette.accent)
            tickMark = null
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val scale = Prefs.MIN_SCALE + progress * SCALE_STEP
                    value.text = "$scale%"
                    note(label, scale == prefs.uiScale, Change(false) { prefs.uiScale = scale })
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }
        body.addView(ui.row(label,
            tr("Makes everything larger or smaller: text, buttons and icons. The standard is 100%.", "字、按钮、图标一起放大缩小。标准是 100%，会一直记住。"), value))
        body.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            val side = LinearLayout.LayoutParams(ui.dp(44), WRAP_CONTENT)
            addView(ui.button("−") { bar.progress = (bar.progress - 1).coerceAtLeast(0) }, side)
            addView(bar, LinearLayout.LayoutParams(0, ui.dp(44), 1f))
            addView(ui.button("+") { bar.progress = (bar.progress + 1).coerceAtMost(steps) }, side)
        })
    }

    private fun save() {
        val all = changes.values.toList()
        all.firstNotNullOfOrNull { it.problem() }?.let { ui.message(null, it); return }
        val edits = all.mapNotNull { it.config }
        if (edits.isNotEmpty()) {
            try {
                val yaml = ConfigYaml(paths.config.readText())
                edits.forEach { it(yaml) }
                ConfigFile.write(paths.config, yaml.toString())
            } catch (e: Exception) {
                ui.message(tr("Not saved", "没有保存"), tr(
                    "config.yaml could not be changed: ${e.message}\n\nNothing was saved. You can change it yourself under Edit config.yaml.",
                    "config.yaml 没能修改：${e.message}\n\n什么都没有保存。可以在「编辑 config.yaml」里自己改。",
                ))
                return
            }
        }
        all.forEach { it.apply() }
        changes.clear()
        if (all.any { it.restart }) {
            ServerService.restart(this)
            toast(tr("Saved. SillyTavern is restarting", "已保存，酒馆正在重启"))
        }
        finish()
    }

    // ------------------------------------------------------------ 省电流畅

    private fun confirmPerfTweak() {
        ui.confirm(
            tr("Apply the low-power preset?", "开启「省电流畅」？"),
            tr("These four of SillyTavern's user settings change (for the user who is signed in):\n\n• No Blur Effect: on\n• Reduced Motion: on\n" +
                "• Streaming FPS: 12\n• # Messages to Load: 30\n\nThey apply when you are back at the chat. Change them back any time in User Settings.",
                "会在酒馆的「用户设置」里改这四项（只改当前登录的用户）：\n\n• No Blur Effect：开\n• Reduced Motion：开\n• Streaming FPS：12\n• # Messages to Load：30\n\n" +
                    "回到聊天界面时自动生效。以后想改回来，直接在酒馆的用户设置里改就行。"),
            tr("Apply", "开启"),
        ) {
            prefs.pendingPerfTweak = true
            toast(tr("Applies when you are back at the chat", "回到聊天界面时生效"))
        }
    }

    // ------------------------------------------------------------ 导出 / 导入

    private fun runExport() {
        showBusy(tr("Packing your data…", "正在打包数据…"))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    BackupManager(this@SettingsActivity).backupToDownloads(tr("SillyTavern data", "酒馆数据"), auto = false, ::updateBusy)
                }
            }
            hideBusy()
            result.onSuccess { where ->
                ui.message(tr("Export finished", "导出完成"), tr(
                    "Saved to:\n$where\n\nIt contains your API keys (secrets.json), so don't pass it on.",
                    "已保存到：\n$where\n\n里面有你的 API key（secrets.json），请不要随便发给别人。",
                ))
            }.onFailure { ui.message(tr("Export failed", "导出失败"), it.message ?: it.toString()) }
        }
    }

    private fun confirmImport(uri: Uri) {
        val folder = "${tr("Download", "下载")}/${FileSaver.FOLDER}/${BackupManager.AUTO_FOLDER}/"
        ui.confirm(
            tr("Import this file?", "导入这个数据包？"),
            tr("The app saves your current data to $folder, stops SillyTavern, adds the files from the zip (files that aren't in it stay) " +
                "and starts SillyTavern again.\n\nWith a lot of data this takes a while. Please don't close the app.",
                "步骤：先把 app 里现有的数据自动备份到 $folder → 暂停酒馆 → 把 zip 里的文件合并覆盖进来（zip 里没有的保留）→ 重新打开酒馆。\n\n数据多的话要等一会儿，请不要退出 app。"),
            tr("Import", "开始导入"),
        ) { runImport(uri) }
    }

    private fun runImport(uri: Uri) {
        showBusy(tr("Getting ready…", "正在准备…"))
        lifecycleScope.launch {
            // 先让聊天页面离开，免得旧页面在导入后把旧设置写回去
            PageControl.unload()
            delay(1200)
            val manager = BackupManager(this@SettingsActivity)
            val backup = withContext(Dispatchers.IO) {
                runCatching {
                    manager.backupToDownloads(tr("before import", "导入前"), auto = true) { updateBusy(tr("Saving your current data: ", "正在备份现有数据：") + it) }
                }
            }
            if (backup.isFailure) {
                hideBusy()
                ServerController.start(this@SettingsActivity)
                val reason = backup.exceptionOrNull()?.message
                ui.message(tr("Not imported", "没有导入"), tr(
                    "Saving your current data first didn't work ($reason), so nothing was imported. Your data is unchanged.",
                    "导入前的自动备份失败了（$reason），为了安全没有继续导入。现有数据没有变化。",
                ))
                return@launch
            }
            updateBusy(tr("Stopping SillyTavern…", "正在暂停酒馆…"))
            val app = applicationContext
            val result = try {
                ServerController.stop()
                withContext(Dispatchers.IO) { runCatching { manager.restore(uri, ::updateBusy) } }
            } finally {
                // 不管成功失败（哪怕这个界面被关掉了），都要把酒馆重新打开
                withContext(NonCancellable) { ServerController.start(app) }
            }
            hideBusy()
            val where = backup.getOrNull()
            result.onSuccess { r ->
                val failed = if (r.failed > 0) tr("\n${r.failed} files could not be written; the log says which.", "\n有 ${r.failed} 个文件没能写入，详情可以看日志。") else ""
                ui.message(tr("Import finished", "导入完成"),
                    tr("${r.files} files imported.$failed\nYour earlier data is in:\n$where\n\nApply the low-power preset as well? (No Blur Effect on, " +
                        "Reduced Motion on, Streaming FPS 12, # Messages to Load 30)",
                        "导入了 ${r.files} 个文件。$failed\n导入前的数据备份在：\n$where\n\n要不要顺便开启「省电流畅」？（No Blur Effect 开、Reduced Motion 开、Streaming FPS 12、# Messages to Load 30）"),
                    tr("No, Thanks", "不用了") to ::finish,
                    tr("Apply Preset", "开启省电流畅") to {
                        prefs.pendingPerfTweak = true
                        finish()
                    })
            }.onFailure {
                ui.message(tr("Import failed", "导入失败"), tr(
                    "${it.message}\n\nYour earlier data is in:\n$where\nIf something is missing now, import that file.",
                    "${it.message}\n\n导入前的数据已经备份在：\n$where\n如果数据乱了，可以再导入这个备份恢复。",
                ))
            }
        }
    }

    // ------------------------------------------------------------ cl-helper

    private fun offerClHelperInstall() {
        val install = ClHelperInstall(paths.plugins, paths.extensions, paths.data)
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { install.newestBundle() to install.installedVersion() } }
            val (bundle, installed) = found.getOrElse {
                toast(tr("Could not look for Character Library: ", "找不到 Character Library：") + it.message)
                return@launch
            }
            if (bundle == null) {
                ui.message(tr("Character Library isn't installed", "还没有安装 Character Library"), tr(
                    "cl-helper comes with Character Library. Install it first: on the SillyTavern screen, Extensions → Install extension, with\n$CL_REPO\n\nThen come back here.",
                    "cl-helper 随 Character Library 一起提供。先在酒馆界面 扩展 → 安装扩展 里填\n$CL_REPO\n\n装好后再回到这里。",
                ))
                return@launch
            }
            val order = installed?.let { Fs.compareVersions(it, bundle.version) }
            val (title, message, verb) = when {
                order == null -> Triple(tr("Install cl-helper?", "安装 cl-helper？"),
                    tr("Copies cl-helper v${bundle.version} from Character Library into SillyTavern's plugins folder, turns on Server Plugins and restarts SillyTavern.",
                        "把 Character Library 里的 cl-helper v${bundle.version} 复制到酒馆的插件目录，打开「启用服务端插件」并重启酒馆。"), tr("Install", "安装"))
                order < 0 -> Triple(tr("Update cl-helper?", "更新 cl-helper？"),
                    tr("cl-helper v$installed is installed. This copies v${bundle.version} from Character Library over it (the old files are kept as .bak) and restarts SillyTavern.",
                        "现在装的是 v$installed。会用 Character Library 里的 v${bundle.version} 覆盖（旧文件留作 .bak）并重启酒馆。"), tr("Update", "更新"))
                order == 0 -> Triple(tr("Reinstall cl-helper?", "重新安装 cl-helper？"),
                    tr("cl-helper v$installed is installed, the same version Character Library has. Reinstalling copies its files again (useful when " +
                        "Character Library says cl-helper is incomplete) and restarts SillyTavern.",
                        "已经装了 v$installed，和 Character Library 里的一样。重新安装会再复制一遍文件（Character Library 提示 cl-helper 不完整时有用）并重启酒馆。"), tr("Reinstall", "重新安装"))
                else -> Triple(tr("Put back an older cl-helper?", "换回旧版 cl-helper？"),
                    tr("cl-helper v$installed is installed, which is newer than the v${bundle.version} in Character Library. This would replace it with the older one and restart SillyTavern.",
                        "现在装的 v$installed 比 Character Library 里的 v${bundle.version} 新。会换成旧的那个并重启酒馆。"), tr("Replace", "替换"))
            }
            ui.confirm(title, message, verb) { runClHelperInstall(install, bundle) }
        }
    }

    private fun runClHelperInstall(install: ClHelperInstall, bundle: ClHelperInstall.Bundle) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { install.install(bundle) } }
            result.onSuccess { written ->
                ServerController.log.add("[cl-helper] installed v${bundle.version}: ${written.joinToString(", ")}")
                prefs.serverPlugins = true
                showServerPlugins?.invoke(true)
                ServerService.restart(this@SettingsActivity)
                ui.message(tr("cl-helper v${bundle.version} installed", "已安装 cl-helper v${bundle.version}"), tr(
                    "SillyTavern is restarting. When it's back, Character Library shows cl-helper under Settings > Info.",
                    "酒馆正在重启。重启好以后，Character Library 的 Settings > Info 里能看到 cl-helper。",
                ))
            }.onFailure { ui.message(tr("cl-helper wasn't installed", "cl-helper 没有装上"), it.message ?: it.toString()) }
        }
    }

    // ------------------------------------------------------------ 升级

    private fun showStInfo() {
        val installer = Installer(this, paths)
        val version = installer.installedStVersion() ?: tr("(unpacked at the first start)", "（还没解压，第一次打开后显示）")
        val source = if (installer.isUpgraded()) tr("updated in the app", "app 内升级") else tr("came with the app", "安装包自带")
        stInfo.text = tr("Installed: ", "当前版本：") + "$version ($source)"
    }

    private fun onUpdateButton() {
        when (val s = StUpdater.state.value) {
            is StUpdater.State.Available -> confirmUpgrade(s)
            is StUpdater.State.Working, StUpdater.State.Checking -> Unit
            else -> StUpdater.checkForUpdate(this)
        }
    }

    private fun confirmUpgrade(s: StUpdater.State.Available) {
        val notes = s.release.notes.take(1500).ifBlank { tr("(no release notes)", "（没有更新说明）") }
        val folder = "${tr("Download", "下载")}/${FileSaver.FOLDER}/${BackupManager.AUTO_FOLDER}/"
        ui.message(
            tr("Update to SillyTavern ${s.release.version}?", "升级到 SillyTavern ${s.release.version}？"),
            "${s.installed} → ${s.release.version}\n\n" + tr(
                "Your data is saved to $folder first. Then the new version is downloaded and installed, and SillyTavern restarts. You can keep " +
                    "chatting meanwhile; the switch at the end takes a few seconds.\n\nRelease notes:\n",
                "会先把数据自动备份到 $folder，再下载、装依赖，最后自动重启酒馆。过程中可以继续聊天，最后切换时会停几秒。\n\n更新说明：\n",
            ) + notes,
            tr("Update", "升级") to { StUpdater.upgrade(this, s.release) },
            tr("Web Page", "网页") to { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.release.page))) } },
            tr("Cancel", "取消") to null,
        )
    }

    private fun renderUpdate(s: StUpdater.State) {
        val check = tr("Check for Updates", "检查更新")
        val (message, action) = when (s) {
            StUpdater.State.Idle -> "" to check
            StUpdater.State.Checking -> tr("Looking for the newest version on GitHub…", "正在查询 GitHub 上的最新版本…") to null
            is StUpdater.State.UpToDate -> tr("You have the newest version (${s.latest}).", "已经是最新版（GitHub 最新正式版 ${s.latest}）。") to tr("Check Again", "再检查一次")
            is StUpdater.State.Available -> tr("New version: ${s.release.version} (you have ${s.installed})", "有新版本：${s.release.version}（当前 ${s.installed}）") to
                tr("Update to ${s.release.version}", "升级到 ${s.release.version}")
            is StUpdater.State.Working -> (s.message + (s.progress?.let { " ${(it * 100).toInt()}%" } ?: "")) to null
            is StUpdater.State.Done -> {
                showStInfo()
                tr("Updated to ${s.version}. SillyTavern is restarting. Backup from before: ${s.backup}", "已升级到 ${s.version}，酒馆正在重启。升级前的备份：${s.backup}") to check
            }
            is StUpdater.State.Failed -> s.message to tr("Check Again", "重新检查")
        }
        updateStatus.text = message
        updateStatus.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        updateButton.text = action ?: tr("Please wait…", "请稍候…")
        updateButton.isEnabled = action != null
        updateButton.alpha = if (action != null) 1f else 0.64f
    }

    private fun resetProgram() {
        if (StUpdater.isBusy) {
            toast(tr("SillyTavern is being updated. Try again when that is done", "正在升级 SillyTavern，等它完成后再试"))
            return
        }
        val app = applicationContext
        lifecycleScope.launch {
            try {
                ServerController.stop()
                Installer(app, StPaths(app)).invalidate()
                StUpdater.reset()
            } finally {
                withContext(NonCancellable) { ServerController.start(app) }
            }
            toast(tr("Unpacking SillyTavern again. This takes a moment", "正在重新解压，稍等片刻"))
            delay(500)
            showStInfo()
        }
    }

    // ------------------------------------------------------------ 状态

    private fun updateServerStatus(state: ServerController.State) {
        val base = when (state) {
            is ServerController.State.Running -> tr("Running: ", "营业中：") + state.url
            is ServerController.State.Preparing -> state.message
            ServerController.State.Starting -> tr("Starting…", "正在启动…")
            is ServerController.State.Failed -> tr("Stopped with an error: ", "出错停止了：") + state.message
            ServerController.State.Stopped -> tr("Stopped", "已停止")
        }
        val lan = if (prefs.lanAccess && state is ServerController.State.Running) {
            val urls = Network.lanUrls(prefs.port)
            if (urls.isEmpty()) tr("\nWi-Fi: no address found", "\n局域网：没找到 Wi-Fi 地址") else tr("\nWi-Fi: ", "\n局域网：") + urls.joinToString(", ")
        } else ""
        status.text = base + lan
        if (state is ServerController.State.Running) showStInfo()
    }

    // ------------------------------------------------------------ 开屏和图标

    private fun images() = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    private fun unusable(error: Throwable) = toast(tr("This picture can't be used: ", "这张图用不了：") + (error.message ?: error.javaClass.simpleName))

    private fun applySplash(uri: Uri) {
        showBusy(tr("Preparing the picture…", "正在处理图片…"))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Appearance.saveSplash(this@SettingsActivity, uri) } }
            hideBusy()
            result.onSuccess {
                refreshSplash?.invoke()
                toast(tr("Done. You see it the next time the app starts", "换好了，下次打开酒馆时就是这张"))
            }.onFailure(::unusable)
        }
    }

    private fun applyIcon(uri: Uri) {
        showBusy(tr("Preparing the picture…", "正在处理图片…"))
        lifecycleScope.launch {
            val art = withContext(Dispatchers.IO) { runCatching { Appearance.saveIcon(this@SettingsActivity, uri) } }
            hideBusy()
            val bitmap = art.getOrElse {
                unusable(it)
                return@launch
            }
            ServerService.refreshNotification(this@SettingsActivity) // 常驻通知马上换成新图标
            val result = runCatching { Appearance.pinIcon(this@SettingsActivity, bitmap) }.getOrDefault(Appearance.PinResult.FAILED)
            toast(
                when (result) {
                    Appearance.PinResult.REQUESTED -> tr("Your Home Screen asks to add the shortcut. Tap Add", "桌面会弹出添加提示，点「添加」就好")
                    Appearance.PinResult.UPDATED -> tr("The shortcut on the Home Screen has the new picture", "桌面上的快捷图标已经换成这张")
                    Appearance.PinResult.UNSUPPORTED -> tr("This Home Screen doesn't let apps add shortcuts", "这个桌面不支持 app 添加快捷方式")
                    Appearance.PinResult.FAILED -> tr("Not added. Allow Home Screen shortcuts for this app in the phone's settings and try again",
                        "没能添加。到手机设置里给「酒馆」打开「桌面快捷方式」权限再试")
                }
            )
        }
    }

    // ------------------------------------------------------------ 小工具

    private fun showBusy(message: String) {
        hideBusy()
        val text = ui.text(message)
        busyText = text
        busy = ui.dialog(null, text, cancelable = false)
    }

    /** From any thread. */
    private fun updateBusy(message: String) = runOnUiThread { busyText?.text = message }

    private fun hideBusy() {
        busy?.dismiss()
        busy = null
        busyText = null
    }

    /** Copies [text]; a [sensitive] one (the password) is marked so Android hides it in its paste preview and history. */
    private fun copy(text: String, sensitive: Boolean = true) {
        val clip = ClipData.newPlainText(if (sensitive) "password" else "text", text)
        if (sensitive) {
            // ClipDescription.EXTRA_IS_SENSITIVE (Android 13+); the same key is honoured by older keyboards and launchers
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast(tr("Copied", "已复制"))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val CL_REPO = "https://github.com/ilovetob4k3-dot/SillyTavern-CharacterLibrary"
        const val SCALE_STEP = 5
        /** What SillyTavern's own config.yaml has as an example; shown as an empty field. */
        const val EXAMPLE_PROXY = "socks5://username:password@example.com:1080"
        val PROXY_KINDS = listOf("http", "https", "socks", "socks5", "socks4", "pac")
    }
}
