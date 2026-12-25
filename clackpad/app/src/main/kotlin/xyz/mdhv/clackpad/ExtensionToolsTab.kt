package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * An extension's `toolsTab`, rendered natively in the house style of [JotTabView] (plain views, [ToolsType] scale,
 * 44 dp+ targets, the panel accent). The extension supplies DATA (text, buttons, a list, a bound option); this view
 * draws it and a button tap runs the named action through [ActionRunner] with the privacy gate in front.
 *
 * A bound text option cannot be typed into here (this panel IS the keyboard), so it shows its value and a tap opens
 * the extension's page in Settings. Text read from the field is requested from the host only when the tapped action's
 * template actually uses it.
 */
class ExtensionToolsTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
    private val entry: ExtensionRegistry.TabEntry,
) : LinearLayout(context) {

    companion object {
        private const val TARGET = 196f
        private const val PAD_H = 50f
        private const val BTN_H = 150f
        private const val GAP = 24f
        private const val BTN_PAD_H = 30f
        private const val FONT = ToolsType.BODY
        private const val SUBFONT = ToolsType.CAPTION
        private val DIM = Color.parseColor("#8A84A8")
        private val OK = Color.parseColor("#7FD6A0")
        private val WARN = Color.parseColor("#F6AD55")
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private fun sp(view: TextView, px: Float) = view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(px))
    private val target: Int get() = maxOf(u(TARGET), 48f * resources.displayMetrics.density).roundToInt()
    private val live get() = ExtensionRegistry.live(entry.extId)

    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroller = ScrollView(context)
    private val status = TextView(context).apply {
        sp(this, SUBFONT); setTextColor(DIM); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL; minHeight = target
    }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        setPadding(u(PAD_H).roundToInt(), 0, u(PAD_H).roundToInt(), 0)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        for (n in entry.tab.ui) addNode(n)
        body.addView(status, LayoutParams(match, wrap))
        scroller.addView(body, ViewGroup.LayoutParams(match, wrap))
        addView(scroller, LayoutParams(match, match))
        contentDescription = entry.tab.title
    }

    private fun addNode(n: UiNode) {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        when (n) {
            is UiNode.Text -> body.addView(TextView(context).apply {
                text = n.text
                sp(this, if (n.style == "caption") SUBFONT else FONT)
                setTextColor(if (n.style == "caption") DIM else Color.parseColor("#E8E6F5"))
                if (n.style == "title") typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                minHeight = (target * 0.7f).roundToInt(); gravity = Gravity.CENTER_VERTICAL
            }, LayoutParams(match, wrap))
            is UiNode.Button -> body.addView(button(n.label, n.primary) { run(n.action, n.params) }, LayoutParams(match, target))
            is UiNode.Row -> body.addView(LinearLayout(context).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                n.children.forEachIndexed { i, b ->
                    addView(button(b.label, b.primary) { run(b.action, b.params) },
                        LayoutParams(0, target, 1f).apply { if (i > 0) leftMargin = u(GAP).roundToInt() })
                }
            }, LayoutParams(match, wrap))
            is UiNode.ListNode -> for (it in n.items) body.addView(TextView(context).apply {
                text = it.label; sp(this, FONT); setTextColor(Color.parseColor("#E8E6F5"))
                gravity = Gravity.CENTER_VERTICAL; minHeight = target; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                isClickable = true; isFocusable = true; contentDescription = it.label
                setOnClickListener { _ -> run(it.action, it.params) }
            }, LayoutParams(match, target))
            is UiNode.Field -> body.addView(TextView(context).apply {
                val raw = live?.config?.get(n.key).orEmpty()
                val v = if (live?.manifest?.field(n.key)?.type == ConfigType.FOLDER) folderLabel(raw) else raw
                text = if (v.isEmpty() && n.empty.isNotEmpty()) n.empty else n.label + ": " + v.ifEmpty { context.getString(R.string.ext_field_unset) }
                sp(this, FONT); setTextColor(glow); gravity = Gravity.CENTER_VERTICAL; minHeight = target; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                isClickable = true; isFocusable = true; contentDescription = text
                setOnClickListener { openSettings() }
            }, LayoutParams(match, target))
            UiNode.Divider -> body.addView(View(context).apply { setBackgroundColor(Color.argb(30, 255, 255, 255)) },
                LayoutParams(match, maxOf(1, u(2f).roundToInt())).apply { topMargin = u(GAP).roundToInt(); bottomMargin = u(GAP).roundToInt() })
        }
    }

    private fun openSettings() {
        runCatching {
            context.startActivity(ExtensionsActivity.intent(context, entry.extId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            env.closePanel()
        }
    }

    private fun run(actionId: String, params: Map<String, String>) {
        // The runner reports its own failures; this catches what it does not (a host or registry throw) so a tap never kills the IME.
        Containment.guardOr(Containment.Feature.EXTENSION_TAB, { say(context.getString(R.string.ext_msg_failed), false) }) { runUnguarded(actionId, params) }
    }

    private fun runUnguarded(actionId: String, params: Map<String, String>) {
        val ext = live ?: return say(context.getString(R.string.ext_msg_unavailable), false)
        val spec = ext.manifest.action(actionId) ?: return say(context.getString(R.string.ext_msg_unavailable), false)
        val tokens = ActionRunnerUse.tokens(spec)
        val gesture = host.extensionGesture(readText = tokens.any { it == "typed" || it == "selection" || it == "title" })
        val store = ExtensionStore.forContext(context)
        val runner = ActionRunner(AndroidExtensionActionEnv(context) { host.commitText(it) })
        // A side effect that THROWS (a host callback, a stale folder grant) used to escape here and kill the keyboard,
        // without the registry ever hearing of it. Caught, it is an ordinary failure and counts toward auto-disable; the
        // breadcrumb names the extension for CrashAttribution if something does get past this.
        val outcome = try {
            CrashAttribution.inExtension(ext.extId) { runner.run(ext, actionId, params, gesture) }
        } catch (e: Exception) {
            android.util.Log.e("Clackpad", "extension action threw", e)
            ActionResult.Failed
        }
        when (val r = outcome) {
            ActionResult.Done -> { host.vibrate("action"); if (spec is ActionSpec.OpenSettings) return env.closePanel(); say(context.getString(R.string.ext_msg_done), true); store.recordSuccess(ext.extId) }
            is ActionResult.Refused -> say(context.getString(refusalText(r.why)), false)
            ActionResult.Failed -> { say(context.getString(R.string.ext_msg_failed), false); store.recordFailure(ext.extId, "action ${actionId}") }
        }
    }

    /** A granted folder as the user knows it: its last path segment ("MyVault"), never the content:// address. */
    private fun folderLabel(uri: String): String = runCatching {
        android.net.Uri.parse(uri).lastPathSegment?.substringAfterLast(':')?.trimEnd('/')?.substringAfterLast('/')
    }.getOrNull().orEmpty()

    private fun refusalText(w: ExtRefusal): Int = when (w) {
        ExtRefusal.PRIVATE_FIELD -> R.string.ext_msg_private
        ExtRefusal.NOTHING_TYPED -> R.string.ext_msg_nothing
        ExtRefusal.NOTHING_SELECTED -> R.string.ext_msg_select_first
        ExtRefusal.NO_FOLDER -> R.string.ext_msg_no_folder
        else -> R.string.ext_msg_refused
    }

    private fun say(t: String, ok: Boolean) { status.text = t; status.setTextColor(if (ok) OK else WARN); status.contentDescription = t }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER; includeFontPadding = false; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        isClickable = true; isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        contentDescription = label
        sp(this, FONT); minHeight = target; minWidth = target
        val stroke = u(1.5f).roundToInt().coerceAtLeast(1)
        val shape = GradientDrawable().apply {
            cornerRadius = u(22f)
            if (primary) {
                setColor(glow); setStroke(stroke, Color.argb(153, Color.red(glow), Color.green(glow), Color.blue(glow)))
                setTextColor(if (Color.luminance(glow) > 0.45f) Color.parseColor("#15151C") else Color.WHITE)
            } else {
                setColor(Color.parseColor("#1F1D2E")); setStroke(stroke, Color.argb(36, 255, 255, 255))
                setTextColor(Color.parseColor("#E8E6F5"))
            }
        }
        val inset = ((target - u(BTN_H)) / 2f).roundToInt().coerceAtLeast(0)
        val side = (u(GAP) / 2f).roundToInt()
        background = InsetDrawable(shape, side, inset, side, inset)
        setPadding(u(BTN_PAD_H).roundToInt(), 0, u(BTN_PAD_H).roundToInt(), 0)
        setOnClickListener { onClick() }
    }
}

/** The template variables an action's templates use, so the tab asks the host to read field text only when needed. */
object ActionRunnerUse {
    fun tokens(spec: ActionSpec): Set<String> = when (spec) {
        is ActionSpec.InsertText -> ExtTemplate.tokens(spec.template)
        is ActionSpec.Copy -> ExtTemplate.tokens(spec.template)
        is ActionSpec.Share -> ExtTemplate.tokens(spec.template) + ExtTemplate.tokens(spec.subject)
        is ActionSpec.OpenUri -> ExtTemplate.tokens(spec.uriTemplate)
        is ActionSpec.SaveToFolder -> ExtTemplate.tokens(spec.template) + ExtTemplate.tokens(spec.fileName)
        is ActionSpec.LaunchPage, is ActionSpec.OpenSettings -> emptyList()
    }.toSet()
}
