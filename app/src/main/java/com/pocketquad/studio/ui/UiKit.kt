package com.pocketquad.studio.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.pocketquad.studio.R
import com.pocketquad.studio.studio.CameraStudioModel
import com.pocketquad.studio.studio.CrashReporter
import kotlin.math.hypot
import kotlin.math.min

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.makeRoundBg(
    fillHex: String,
    strokeHex: String = "#1E293B",
    radiusDp: Int = 8,
    strokeDp: Int = 1
): GradientDrawable = GradientDrawable().apply {
    setColor(Color.parseColor(fillHex))
    setStroke(dp(strokeDp), Color.parseColor(strokeHex))
    cornerRadius = dp(radiusDp).toFloat()
}

fun Context.makeUiButton(
    label: String,
    fillHex: String = "#111C2D",
    strokeHex: String = "#273549",
    textHex: String = "#F8FAFC",
    textSp: Float = 11.5f,
    hPadDp: Int = 9,
    vPadDp: Int = 6
): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = textSp
    setTextColor(Color.parseColor(textHex))
    typeface = Typeface.DEFAULT_BOLD
    background = makeRoundBg(fillHex, strokeHex, 7, 1)
    setPadding(dp(hPadDp), dp(vPadDp), dp(hPadDp), dp(vPadDp))
    minHeight = dp(34)
    minimumHeight = dp(34)
    minWidth = 0
    minimumWidth = 0
}

fun Context.stylePillButton(btn: Button, fillHex: String, strokeHex: String, textHex: String = "#F8FAFC") {
    btn.background = makeRoundBg(fillHex, strokeHex, 7, 1)
    btn.setTextColor(Color.parseColor(textHex))
}

fun Context.makeSectionCard(fillHex: String = "#0E1624", strokeHex: String = "#1E293B"): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = makeRoundBg(fillHex, strokeHex, 9, 1)
        val p = dp(10)
        setPadding(p, p, p, p)
    }

fun Context.makeSectionTitle(label: String, accentHex: String = "#38BDF8"): TextView =
    TextView(this).apply {
        text = label
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(accentHex))
        setPadding(0, 0, 0, dp(6))
    }

fun Context.makeNumInput(initial: String, hintText: String = ""): EditText =
    EditText(this).apply {
        setText(initial)
        hint = hintText
        textSize = 12f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        typeface = Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        background = makeRoundBg("#09101C", "#243247", 6, 1)
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(5), dp(6), dp(5))
        minHeight = dp(34)
    }

fun Context.makeUiSpinnerAdapter(items: List<String>): ArrayAdapter<String> =
    object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val tv = super.getView(pos, convertView, parent) as TextView
            tv.setTextColor(Color.WHITE)
            tv.textSize = 11.5f
            tv.typeface = Typeface.DEFAULT_BOLD
            tv.setPadding(dp(8), dp(6), dp(8), dp(6))
            return tv
        }

        override fun getDropDownView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val tv = super.getDropDownView(pos, convertView, parent) as TextView
            tv.setTextColor(Color.WHITE)
            tv.setBackgroundColor(Color.parseColor("#0F172A"))
            tv.textSize = 12.5f
            tv.setPadding(dp(12), dp(10), dp(12), dp(10))
            return tv
        }
    }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

fun showRenameCameraDialog(context: Context, studio: CameraStudioModel, camId: Int) {
    val cam = studio.camera(camId) ?: return
    val input = EditText(context).apply {
        setText(cam.customName ?: "")
        hint = "Ornek: Genis Aci, Konusmaci, Slider..."
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        setBackgroundColor(Color.parseColor("#111C2D"))
        val p = context.dp(10)
        setPadding(p, p, p, p)
        setSingleLine(true)
        setSelection(text.length)
    }
    AlertDialog.Builder(context)
        .setTitle("Cam $camId Adini Degistir")
        .setMessage("Bos birakip Kaydet'e basarsaniz varsayilan ada doner.")
        .setView(input)
        .setPositiveButton("Kaydet") { _, _ ->
            studio.renameCamera(camId, input.text.toString())
        }
        .setNeutralButton("Varsayilan") { _, _ ->
            studio.renameCamera(camId, "")
        }
        .setNegativeButton("Iptal", null)
        .show()
}

fun requestPinHomeShortcut(context: Context, manual: Boolean) {
    CrashReporter.crumb("Shortcut pin request (manual=$manual)")
    try {
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val sm = context.getSystemService(ShortcutManager::class.java)
            if (sm != null && sm.isRequestPinShortcutSupported) {
                val info = ShortcutInfo.Builder(context, "pocket_quad_home_v1")
                    .setShortLabel("Pocket Quad")
                    .setLongLabel("Pocket Quad Studio")
                    .setIcon(Icon.createWithResource(context, R.drawable.ic_launcher_shortcut))
                    .setIntent(launchIntent)
                    .build()
                val ok = sm.requestPinShortcut(info, null)
                if (manual && !ok) {
                    Toast.makeText(context, "Baslatici kisayol eklemeyi desteklemiyor; Uygulamalar menusunden tasiyabilirsiniz.", Toast.LENGTH_LONG).show()
                }
                return
            }
        }
        @Suppress("DEPRECATION")
        val legacy = Intent("com.android.launcher.action.INSTALL_SHORTCUT").apply {
            putExtra(Intent.EXTRA_SHORTCUT_INTENT, launchIntent)
            putExtra(Intent.EXTRA_SHORTCUT_NAME, "Pocket Quad")
            putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE, Intent.ShortcutIconResource.fromContext(context, R.drawable.ic_launcher_shortcut))
            putExtra("duplicate", false)
        }
        context.sendBroadcast(legacy)
        if (manual) {
            Toast.makeText(context, "Ana ekran kisayolu istendi.", Toast.LENGTH_SHORT).show()
        }
    } catch (e: Throwable) {
        if (manual) {
            Toast.makeText(context, "Kisayol eklenemedi: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Reusable touch-drag virtual Pan/Tilt joystick for Solo Over-Video HUD, Slider, and Control views.
 */
class JoystickPadAndroidView(
    context: Context,
    private val onChange: (Double, Double) -> Unit
) : View(context) {
    private var knobX = 0f
    private var knobY = 0f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#07101C") }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#243247")
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f
        color = Color.parseColor("#1A273B")
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22D3EE") }
    private val knobGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 34, 211, 238) }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (min(width, height) / 2f) - 8f
        if (r <= 4f) return
        canvas.drawCircle(cx, cy, r, bgPaint)
        canvas.drawCircle(cx, cy, r, ringPaint)
        canvas.drawCircle(cx, cy, r * 0.52f, ringPaint)
        canvas.drawLine(cx - r, cy, cx + r, cy, axisPaint)
        canvas.drawLine(cx, cy - r, cx, cy + r, axisPaint)

        val kx = cx + knobX * (r * 0.72f)
        val ky = cy + knobY * (r * 0.72f)
        canvas.drawCircle(kx, ky, 22f, knobGlow)
        canvas.drawCircle(kx, ky, 15f, knobPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = ((min(width, height) / 2f) - 8f) * 0.72f
        if (maxR <= 1f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                var dx = (event.x - cx) / maxR
                var dy = (event.y - cy) / maxR
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (dist > 1f) {
                    dx /= dist
                    dy /= dist
                }
                knobX = dx
                knobY = dy
                invalidate()
                onChange(dx.toDouble(), -dy.toDouble())
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                knobX = 0f
                knobY = 0f
                invalidate()
                onChange(0.0, 0.0)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
