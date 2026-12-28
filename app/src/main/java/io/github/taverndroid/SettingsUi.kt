package io.github.taverndroid

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Building blocks for the app's own screens, so that they look like the App Settings screen inside
 * SillyTavern (assets/ui/settings.js), whose layout comes from TauriTavern: sections with an icon and a
 * title, one option per row with a "?" for its explanation, a bar with buttons at the bottom. Sizes are
 * the ones in assets/ui/ui.css; colours are those of the SillyTavern theme in use.
 */
class SettingsUi(private val activity: ComponentActivity) {
    val palette = UiColors.parse(Prefs(activity).themeColors)
    private val density = activity.resources.displayMetrics.density

    fun dp(value: Number) = (value.toFloat() * density).toInt()

    // ---------------------------------------------------------------- screen

    /** Shows [content] with an optional [footer] bar below it, clear of the system bars and the keyboard. */
    fun show(content: View, footer: View? = null) {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            if (footer != null) {
                addView(View(activity).apply { setBackgroundColor(palette.line) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
                addView(footer)
            }
        }
        activity.setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            WindowInsetsCompat.CONSUMED
        }
    }

    /** Status bar icons that can be read on this theme. Call before super.onCreate(). */
    fun edgeToEdge() {
        val style = if (palette.light) SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT) else SystemBarStyle.dark(Color.TRANSPARENT)
        activity.enableEdgeToEdge(style, style)
    }

    fun column(gap: Int = 10): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(0, dp(gap)) }
    }

    // ------------------------------------------------------------------ text

    fun text(value: CharSequence, size: Float = 15f, color: Int = palette.text, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun note(value: CharSequence) = text(value, 13f, palette.muted)

    /** Text that a person may want to copy: addresses, versions, file names. */
    fun facts(value: CharSequence = "") = text(value, 13.5f).apply { setTextIsSelectable(true) }

    fun icon(resource: Int, size: Int = 20, color: Int = palette.accent) = ImageView(activity).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // ---------------------------------------------------------------- layout

    fun header(title: String) = text(title, 16.5f, bold = true).apply {
        setPadding(0, dp(2), 0, dp(4))
        ViewCompat.setAccessibilityHeading(this, true)
    }

    /** A section; its options go into the returned column. The first one on a screen has no line above it. */
    fun section(parent: LinearLayout, iconResource: Int, title: String): LinearLayout {
        if (parent.childCount > 1) {
            parent.addView(View(activity).apply { setBackgroundColor(palette.line) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply {
                topMargin = dp(4)
                bottomMargin = dp(-2)
            })
        }
        val body = column()
        parent.addView(column().apply {
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(24)
                addView(icon(iconResource))
                addView(text(title, bold = true).apply {
                    setPadding(dp(8), 0, 0, 0)
                    ViewCompat.setAccessibilityHeading(this, true)
                })
            })
            addView(body)
        })
        return body
    }

    /** Rarely needed options, folded away. [summary] is the short text on the right. */
    fun disclosure(parent: LinearLayout, title: String, summary: () -> String): Pair<LinearLayout, () -> Unit> {
        val body = column().apply {
            visibility = View.GONE
            setPadding(0, 0, 0, dp(6))
        }
        val state = note("")
        val arrow = icon(R.drawable.ic_chevron_down, 16, palette.text)
        val head = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            background = pressable(ColorDrawable(Color.TRANSPARENT), 6)
            addView(text(title), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(state)
            addView(arrow, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) })
            setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                arrow.animate().rotation(if (open) 180f else 0f).setDuration(125)
            }
        }
        parent.addView(head)
        parent.addView(body)
        val refresh = { state.text = summary() }
        refresh()
        return body to refresh
    }

    /** One option: its name, a "?" when there is something to explain, and [control] at the right or below. */
    fun row(label: String, help: String?, control: View, below: Boolean = false): LinearLayout {
        val room = activity.resources.displayMetrics.widthPixels - dp(2 * 14 + if (below) 34 else 34 + 10 + 48)
        val name = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            addView(text(label).apply { maxWidth = room }) // a long name wraps instead of pushing the "?" off the screen
            if (help != null) addView(helpButton(label, help))
        }
        return LinearLayout(activity).apply {
            orientation = if (below) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (below) Gravity.START else Gravity.CENTER_VERTICAL
            minimumHeight = dp(34)
            addView(name, if (below) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(control, LinearLayout.LayoutParams(if (below) MATCH_PARENT else WRAP_CONTENT, WRAP_CONTENT).apply {
                if (below) topMargin = dp(6) else marginStart = dp(10)
            })
        }
    }

    private fun helpButton(title: String, help: String) = icon(R.drawable.ic_circle_question, 40).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = tr("Learn more: ", "说明：") + title
        setPadding(dp(11), dp(11), dp(11), dp(11))
        background = pressable(ColorDrawable(Color.TRANSPARENT), 20)
        // a full-size touch target that doesn't make the row higher
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(0, dp(-8), 0, dp(-8)) }
        setOnClickListener { message(title, help) }
    }

    // -------------------------------------------------------------- controls

    fun switch(label: String, on: Boolean, onChange: (Boolean) -> Unit): CompoundButton = ThemedSwitch(activity, palette).apply {
        contentDescription = label
        isChecked = on
        setOnCheckedChangeListener { _, checked -> onChange(checked) }
    }

    fun button(label: String, iconResource: Int? = null, primary: Boolean = false, onClick: () -> Unit): TextView = text(label, 14.5f).apply {
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = pressable(box(if (primary) palette.pressed else palette.field, 5), 5)
        if (iconResource != null) {
            // centred together with the text, as on the page
            val image = activity.getDrawable(iconResource)!!.mutate().apply {
                setTint(palette.text)
                setBounds(0, 0, dp(20), dp(20))
            }
            text = android.text.SpannableStringBuilder("  $label").apply { setSpan(CenteredImage(image), 0, 1, 0) }
            contentDescription = label
        }
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        })
        setOnClickListener { onClick() }
    }

    /** Buttons next to each other, all the same width; [uneven] gives longer names more room. */
    fun buttons(vararg views: View, uneven: Boolean = false) = LinearLayout(activity).apply {
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(dp(8), 0) }
        views.forEach { addView(it, LinearLayout.LayoutParams(if (uneven) WRAP_CONTENT else 0, MATCH_PARENT, 1f)) }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun input(label: String, value: String, type: Int, lines: Int = 1, placeholder: String = ""): EditText = EditText(activity).apply {
        contentDescription = label
        inputType = type
        setText(value)
        hint = placeholder
        textSize = 15f
        setTextColor(palette.text)
        setHintTextColor(UiColors.mix(palette.text, palette.background, 0.45f))
        background = box(palette.field, 5)
        setPadding(dp(8), dp(7), dp(8), dp(7))
        minHeight = dp(40)
        if (lines > 1) {
            minLines = lines
            maxLines = lines * 2
            gravity = Gravity.TOP or Gravity.START
        } else {
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        tintCursor(this)
    }

    fun number(label: String, value: Int, signed: Boolean = false) =
        input(label, value.toString(), InputType.TYPE_CLASS_NUMBER or if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)

    private fun tintCursor(view: EditText) {
        view.highlightColor = UiColors.mix(palette.accent, palette.background, 0.4f)
        view.textCursorDrawable = GradientDrawable().apply { setColor(palette.accent); setSize(dp(2), 0) }
        for (handle in listOf(view.textSelectHandle, view.textSelectHandleLeft, view.textSelectHandleRight)) handle?.mutate()?.setTint(palette.accent)
    }

    /** A box showing the chosen one of [options]; tapping it lists them. */
    fun choice(label: String, options: List<String>, chosen: Int, onChoose: (Int) -> Unit): View {
        var current = chosen
        val shown = text(options[current])
        return LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(8), 0, dp(10), 0)
            background = pressable(box(palette.field, 5), 5)
            contentDescription = "$label: ${options[current]}"
            addView(shown, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(icon(R.drawable.ic_chevron_down, 14, palette.muted))
            setOnClickListener {
                val list = column(0)
                val dialog = dialog(label, list, tr("Cancel", "取消") to null)
                options.forEachIndexed { index, option ->
                    list.addView(text(option, color = if (index == current) palette.accent else palette.text, bold = index == current).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = dp(46)
                        setPadding(dp(8), 0, dp(8), 0)
                        background = pressable(ColorDrawable(Color.TRANSPARENT), 6)
                        setOnClickListener {
                            current = index
                            shown.text = option
                            contentDescription = "$label: $option"
                            dialog.dismiss()
                            onChoose(index)
                        }
                    })
                }
            }
        }
    }

    // --------------------------------------------------------------- dialogs

    /** A message in the same look. Every button closes it; the first one is the main one, as on the page. */
    fun dialog(title: String?, body: View, vararg buttons: Pair<String, (() -> Unit)?>, cancelable: Boolean = true): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val content = column(12).apply {
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(palette.background)
                setStroke(dp(1), UiColors.mix(palette.text, palette.background, 0.22f))
            }
            if (title != null) addView(text(title, 16.5f, bold = true))
            addView(ScrollView(activity).apply { addView(body) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            if (buttons.isNotEmpty()) {
                addView(buttons(*buttons.mapIndexed { index, (label, action) ->
                    button(label, primary = index == 0 && buttons.size > 1) {
                        dialog.dismiss()
                        action?.invoke()
                    }
                }.toTypedArray()))
            }
        }
        dialog.setContentView(content)
        dialog.setCancelable(cancelable)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = activity.resources.displayMetrics.widthPixels
            setLayout(minOf(width - dp(32), dp(480)), WRAP_CONTENT)
        }
        dialog.show()
        return dialog
    }

    fun message(title: String?, message: String, vararg buttons: Pair<String, (() -> Unit)?> = arrayOf(tr("Close", "关闭") to null)) =
        dialog(title, facts(message).apply { textSize = 14.5f }, *buttons)

    fun confirm(title: String, message: String, yes: String = "OK", action: () -> Unit) =
        message(title, message, yes to action, tr("Cancel", "取消") to null)

    // --------------------------------------------------------------- shapes

    private fun box(fill: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        setStroke(dp(1), palette.border)
    }

    private fun pressable(shape: android.graphics.drawable.Drawable, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(UiColors.mix(palette.text, palette.background, 0.3f)), shape,
        GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(Color.WHITE) },
    )

    /** An icon in a line of text, level with the middle of the letters. */
    private class CenteredImage(private val image: android.graphics.drawable.Drawable) : android.text.style.ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, metrics: Paint.FontMetricsInt?) = image.bounds.width()
        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val font = paint.fontMetricsInt
            canvas.save()
            canvas.translate(x, y + (font.ascent + font.descent) / 2f - image.bounds.height() / 2f)
            image.draw(canvas)
            canvas.restore()
        }
    }
}

/** The switch from TauriTavern's settings: a 42 × 22 track and a 14 dot. */
@SuppressLint("ViewConstructor")
private class ThemedSwitch(context: Context, private val colors: UiColors) : CompoundButton(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var position = 0f
    private var ready = false // CompoundButton's constructor already calls setChecked()

    init {
        isClickable = true
        isFocusable = true
        ready = true
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    override fun setChecked(checked: Boolean) {
        super.setChecked(checked)
        if (!ready) return
        val target = if (checked) 1f else 0f
        if (!isAttachedToWindow || !isLaidOut) {
            position = target
            invalidate()
            return
        }
        ValueAnimator.ofFloat(position, target).setDuration(125).apply {
            addUpdateListener {
                position = it.animatedValue as Float
                invalidate()
            }
        }.start()
    }

    /** Larger than what is drawn, so that it is easy to hit. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension((48 * density).toInt(), (34 * density).toInt())

    override fun onDraw(canvas: Canvas) {
        val stroke = density
        val width = 42 * density
        val height = 22 * density
        val left = getWidth() - width
        val top = (getHeight() - height) / 2
        val half = stroke / 2
        paint.style = Paint.Style.FILL
        paint.color = UiColors.mix(colors.switchOn, colors.field, position)
        canvas.drawRoundRect(left + half, top + half, left + width - half, top + height - half, height / 2, height / 2, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = UiColors.mix(colors.accent, UiColors.mix(colors.text, colors.border, 0.18f), position)
        canvas.drawRoundRect(left + half, top + half, left + width - half, top + height - half, height / 2, height / 2, paint)
        paint.style = Paint.Style.FILL
        paint.color = colors.text
        canvas.drawCircle(left + (11 + 20 * position) * density, top + height / 2, 7 * density, paint)
        if (!isEnabled) alpha = 0.64f
        if (isFocused && !isInTouchMode) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * density
            paint.color = colors.accent
            canvas.drawRoundRect(left - density, top - density, left + width - density / 2, top + height + density, height / 2, height / 2, paint)
        }
    }
}
