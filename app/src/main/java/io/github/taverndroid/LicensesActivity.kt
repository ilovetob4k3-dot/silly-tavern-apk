package io.github.taverndroid

import android.graphics.Typeface
import android.os.Bundle
import android.widget.ScrollView
import androidx.activity.ComponentActivity

/** 显示随 app 一起打包的第三方软件的许可证（由 tools/prepare.sh 生成）。 */
class LicensesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val ui = SettingsUi(this).apply { edgeToEdge() }
        super.onCreate(savedInstanceState)
        fun asset(name: String) = runCatching { assets.open(name).use { it.readBytes().decodeToString() } }.getOrNull()
        val parts = listOfNotNull(
            getString(R.string.license_notice),
            asset("THIRD_PARTY_NOTICES.txt") ?: tr("This build has no THIRD_PARTY_NOTICES.txt.", "这个安装包里没有 THIRD_PARTY_NOTICES.txt。"),
            // 随源码放在 assets/licenses/ 的（开屏花体字、额外界面），不是 prepare.sh 生成的
            asset("licenses/fonts.txt"),
            asset("licenses/screens.txt"),
        )
        val text = ui.facts(parts.joinToString("\n\n" + "=".repeat(48) + "\n\n")).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        }
        ui.show(ScrollView(this).apply { addView(text) }, ui.buttons(ui.button(tr("Close", "关闭")) { finish() })
            .apply { setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10)) })
    }
}
