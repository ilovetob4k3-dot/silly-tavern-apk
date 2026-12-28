package io.github.taverndroid

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.io.File

/**
 * 直接编辑 SillyTavern 的 config.yaml（多用户、代理、备份、缩略图等所有服务器选项）。
 * 端口、监听地址、数据目录、白名单、基础认证、SSL 由 app 在启动命令里决定，会盖过文件里的值。
 */
class ConfigEditorActivity : ComponentActivity() {
    private lateinit var editor: EditText
    private lateinit var config: File

    override fun onCreate(savedInstanceState: Bundle?) {
        val ui = SettingsUi(this).apply { edgeToEdge() }
        super.onCreate(savedInstanceState)
        val paths = StPaths(this)
        config = paths.config
        val text = if (config.exists()) config.readText() else tr("# config.yaml is created when SillyTavern starts for the first time\n", "# 第一次启动酒馆后会生成 config.yaml\n")
        editor = ui.input("config.yaml", text,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, lines = 1).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            maxLines = Int.MAX_VALUE
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            setHorizontallyScrolling(true)
        }
        val content = ui.column().apply {
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(10))
            addView(ui.header("config.yaml"))
            addView(ui.note(tr("port, listen, dataRoot, whitelist, basicAuthMode, ssl and browserLaunch are set by the app; changing them here has no effect.",
                "port、listen、dataRoot、whitelist、basicAuthMode、ssl、browserLaunch 由 App 设置决定，这里改了也不生效。")))
            addView(editor, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ui.show(content, ui.buttons(
            ui.button(tr("Save & Restart", "保存并重启"), primary = true) { save() },
            ui.button(tr("Defaults", "恢复默认")) {
                ui.confirm(tr("Load the default configuration?", "恢复默认配置？"),
                    tr("Replaces the text in the editor with SillyTavern's defaults. Nothing is written until you tap Save & Restart.",
                        "用 SillyTavern 的默认配置替换编辑框里的内容（点「保存并重启」才会真正写入）。"), tr("Replace", "替换")) {
                    val default = File(paths.app, "default/config.yaml")
                    if (default.exists()) editor.setText(default.readText())
                }
            },
            ui.button(tr("Close", "关闭")) { finish() },
        ).apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10)) })
    }

    private fun save() {
        val result = runCatching { ConfigFile.write(config, editor.text.toString()) }
        result.onFailure {
            Toast.makeText(this, tr("Not saved: ", "没有保存：") + it.message, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, tr("Saved (the old version is config.yaml.bak)", "已保存（旧版本留在 config.yaml.bak）"), Toast.LENGTH_LONG).show()
        ServerService.restart(this)
        finish()
    }
}
