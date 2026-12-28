package io.github.taverndroid

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/**
 * 服务器日志（实时）。SillyTavern 有些信息只打印在这里，比如账号恢复码、扩展安装失败的原因、
 * app 内升级的过程。完整日志文件在 st/logs/server.log，上一次运行的在 server.previous.log。
 */
class LogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val ui = SettingsUi(this).apply { edgeToEdge() }
        super.onCreate(savedInstanceState)
        val logText = ui.facts().apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
        }
        val vertical = ScrollView(this)
        vertical.addView(HorizontalScrollView(this).apply { addView(logText) })
        ui.show(vertical, ui.buttons(
            ui.button(tr("Share", "分享日志文件"), R.drawable.ic_share_nodes) { share() },
            ui.button(tr("Restart", "重启酒馆"), R.drawable.ic_rotate_right) { ServerService.restart(this) },
            ui.button(tr("Close", "关闭")) { finish() },
        ).apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10)) })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServerController.log.version.collect {
                    val atBottom = !vertical.canScrollVertically(1)
                    logText.text = ServerController.log.all().joinToString("\n")
                    if (atBottom) vertical.post { vertical.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun share() {
        val paths = StPaths(this)
        val file = paths.serverLog.takeIf { it.exists() } ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Share the log", "分享日志")))
    }
}
