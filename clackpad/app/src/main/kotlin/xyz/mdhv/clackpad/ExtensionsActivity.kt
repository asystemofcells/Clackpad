package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.Executors

/**
 * EXTENSIONS, the fifth section of the app. What is installed (each off until the user turns it on), a safe-mode switch
 * that turns every extension off at once, Browse (the public catalog, fetched only when this screen is opened), install
 * from a file or from a pasted link, and the catalog source URL.
 *
 * Screens (one Activity, no layout XML, the Notes/Analytics dark look): LIST, DETAIL (permissions, the extension's own
 * options, Remove) and BROWSE. Installing always goes through one confirmation that shows the size, the sha256 and the
 * permissions, with a stronger warning when the package did not come from the catalog. Nothing here is prose: labels,
 * values and states only.
 */
class ExtensionsActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    companion object {
        const val EXTRA_ID = "ext_id"
        private const val REQ_FILE = 7301
        private const val REQ_FOLDER = 7302
        const val TAG_SAFE = "ext-safe-mode"
        const val TAG_BROWSE = "ext-browse"
        const val TAG_FROM_FILE = "ext-from-file"
        const val TAG_FROM_LINK = "ext-from-link"
        const val TAG_SOURCE = "ext-source"
        const val TAG_ROW = "ext-row"
        const val TAG_SWITCH = "ext-switch"
        const val TAG_REMOVE = "ext-remove"
        const val TAG_UPDATES = "ext-check-updates"
        const val TAG_SEARCH = "ext-search"
        const val TAG_CATEGORY = "ext-category"
        const val TAG_COUNT = "ext-count"
        const val TAG_ICON = "ext-icon"
        const val TAG_ACTION = "ext-action"
        const val TAG_HOMEPAGE = "ext-homepage"
        /** At most this many result rows ask for an icon; the rest keep the placeholder (a search narrows the list). */
        private const val ICON_ROW_LIMIT = 40
        private val MAIN_EXEC = Executors.newSingleThreadExecutor()
        private val ICON_EXEC = Executors.newSingleThreadExecutor()

        /** Test seams: a store and transport substituted for the real ones. */
        @JvmStatic internal var testStore: ExtensionStore? = null
        @JvmStatic internal var testTransport: ExtTransport? = null
        @JvmStatic internal var testOnline: (() -> Boolean)? = null

        fun intent(context: Context, extId: String? = null): Intent =
            Intent(context, ExtensionsActivity::class.java).apply { if (extId != null) putExtra(EXTRA_ID, extId) }

        /** Status chip colour: official purple, community blue, fan-made amber, sideloaded red-grey. */
        fun chipColor(status: String): Int = when (status) {
            "official" -> Color.parseColor("#8E7BFF"); "community" -> Color.parseColor("#6CB6FF")
            "fan-made" -> Color.parseColor("#F6AD55"); else -> Color.parseColor("#C9A0A0")
        }
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val CARD2 = Color.parseColor("#1B1830")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val BORDER = Color.parseColor("#23202F")
    private val WARN = Color.parseColor("#F6AD55")
    private val BAD = Color.parseColor("#FC8181")

    private enum class Screen { LIST, DETAIL, BROWSE, CATALOG_DETAIL }
    private var screen = Screen.LIST
    private var detailId: String? = null
    private var catalogDetailId: String? = null
    private var browse: CatalogState = CatalogState.Idle
    // Browse view state, kept while a catalog detail is open so Back returns to the same search and filter.
    private var browseQuery = ""
    private var browseCategory: String? = null
    private var browseResults: LinearLayout? = null
    private var browseChips: LinearLayout? = null
    private var browseCount: TextView? = null
    // Icons: loaded only while Browse / a catalog detail is showing; see CatalogIcons for the rules.
    private var iconGen = 0
    private var icons: CatalogIcons? = null
    private val iconBitmaps = HashMap<String, Bitmap>()
    private val iconFailed = HashSet<String>()
    private val iconSlots = HashMap<String, MutableList<ImageView>>()
    private var density = 1f
    private lateinit var store: ExtensionStore
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var titleView: TextView
    private var backInvokedCallback: android.window.OnBackInvokedCallback? = null
    private var pendingFolderKey: String? = null

    private sealed class CatalogState {
        object Idle : CatalogState()
        object Loading : CatalogState()
        object Offline : CatalogState()
        object Unavailable : CatalogState()
        class Ready(val entries: List<CatalogEntry>) : CatalogState()
    }

    private fun dp(v: Float) = (v * density).toInt()
    private fun transport(): ExtTransport = testTransport ?: ExtensionHttp { host -> NetworkAudit.record(this, "ExtensionHttp.get", host) }
    private fun online(): Boolean = testOnline?.invoke() ?: runCatching {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork; val c = n?.let { cm.getNetworkCapabilities(it) }
        c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        store = testStore ?: ExtensionStore.forContext(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6f), dp(6f), dp(10f), dp(2f)) }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            minWidth = dp(48f); minHeight = dp(48f); isClickable = true; isFocusable = true
            contentDescription = getString(R.string.s_back)
            setOnClickListener { handleBack() }
        })
        titleView = TextView(this).apply { textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true }
        header.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The section tabs are always the first thing under the status bar, the same on all six screens.
        root.addView(SectionTabs.build(this, SectionTabs.Section.EXTENSIONS, FG), 0)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(6f), dp(16f), dp(28f)) }
        scroll = ScrollView(this)
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = android.window.OnBackInvokedCallback { handleBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback!!)
        }
        intent.getStringExtra(EXTRA_ID)?.let { id -> if (store.get(id) != null) { screen = Screen.DETAIL; detailId = id } }
        render()
    }

    override fun onDestroy() {
        iconGen++
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            backInvokedCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
        super.onDestroy()
    }

    // The platform OnBackInvokedCallback registered in onCreate (API 33+) is what handles back on 13+ at targetSdk 36;
    // this override is the pre-13 path. The activity stays a plain android.app.Activity (no AndroidX dispatcher shim).
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("handled by the platform back callback on API 33+")
    override fun onBackPressed() = handleBack()

    private fun handleBack() {
        when (screen) {
            Screen.LIST -> finish()
            Screen.CATALOG_DETAIL -> { screen = Screen.BROWSE; catalogDetailId = null; render() }
            else -> { screen = Screen.LIST; detailId = null; render() }
        }
    }

    private fun render() {
        content.removeAllViews()
        browseResults = null; browseChips = null; browseCount = null
        iconSlots.clear()
        // leaving Browse: anything still queued for an icon is dropped, nothing more is requested
        if (screen != Screen.BROWSE && screen != Screen.CATALOG_DETAIL) iconGen++
        when (screen) {
            Screen.LIST -> renderList()
            Screen.DETAIL -> renderDetail()
            Screen.BROWSE -> renderBrowse()
            Screen.CATALOG_DETAIL -> renderCatalogDetail()
        }
        scroll.scrollTo(0, 0)
    }

    // ───────────────────────────── list ─────────────────────────────

    private fun renderList() {
        titleView.text = getString(R.string.ext_title)
        val safe = store.safeMode
        content.addView(card {
            addView(switchRow(getString(R.string.ext_safe_mode), safe, TAG_SAFE) { store.setSafeMode(it); render() })
        })
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pill(getString(R.string.ext_browse), true, TAG_BROWSE) { openBrowse(false) }, LinearLayout.LayoutParams(0, dp(48f), 1f))
            addView(pill(getString(R.string.ext_from_file), false, TAG_FROM_FILE) { pickFile() }, LinearLayout.LayoutParams(0, dp(48f), 1f).apply { leftMargin = dp(8f) })
            addView(pill(getString(R.string.ext_from_link), false, TAG_FROM_LINK) { askLink() }, LinearLayout.LayoutParams(0, dp(48f), 1f).apply { leftMargin = dp(8f) })
        }, lp(bottom = 14))

        val installed = store.list()
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(label(getString(R.string.ext_installed)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(textButton(getString(R.string.ext_check_updates), TAG_UPDATES) { openBrowse(true) })
        })
        if (installed.isEmpty()) content.addView(tv(getString(R.string.ext_none), 14f, SUB).apply { minHeight = dp(64f); gravity = Gravity.CENTER })
        for (e in installed) content.addView(installedRow(e))

        content.addView(label(getString(R.string.ext_source)).apply { setPadding(0, dp(16f), 0, dp(4f)) })
        content.addView(sourceRow())
    }

    private fun installedRow(e: InstalledExtension): View {
        val m = e.manifest
        val locale = java.util.Locale.getDefault().toLanguageTag()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = TAG_ROW
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f)); minimumHeight = dp(64f)
            layoutParams = lp(bottom = 8)
            isClickable = true; isFocusable = true
            contentDescription = m.displayName(locale)
            setOnClickListener { screen = Screen.DETAIL; detailId = e.id; render() }
            addView(iconView(e, 40), LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { rightMargin = dp(12f) })
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(tv(m.displayName(locale), 15f, FG, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(chip(statusLabel(e.record.status), chipColor(e.record.status)))
            })
            col.addView(tv(getString(R.string.ext_version_by, m.version, m.author), 12f, SUB).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            e.record.disabledReason?.let { col.addView(tv(reasonText(it), 11.5f, WARN).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }) }
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8f) })
            addView(Switch(context).apply {
                tag = TAG_SWITCH; isChecked = e.record.enabled; minimumHeight = dp(48f); minimumWidth = dp(48f)
                contentDescription = getString(R.string.ext_enable_desc, m.displayName(locale))
                setOnCheckedChangeListener { _, on -> store.setEnabled(e.id, on); render() }
            })
        }
    }

    private fun sourceRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
        setPadding(dp(12f), dp(2f), dp(4f), dp(2f))
        val et = EditText(context).apply {
            tag = TAG_SOURCE
            setText(store.catalogUrl()); textSize = 12.5f; setTextColor(FG); setHintTextColor(SUB)
            hint = getString(R.string.ext_source_hint); contentDescription = getString(R.string.ext_source_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE; setSingleLine(true); background = null; minHeight = dp(48f)
            fun commit() {
                val v = text.toString().trim()
                if (v.isEmpty() || v == ExtensionStore.DEFAULT_CATALOG_URL) { store.setCatalogUrl(null); if (v.isEmpty()) setText(ExtensionStore.DEFAULT_CATALOG_URL) }
                else if (ExtensionHttp.parseHttps(v) != null) store.setCatalogUrl(v)
                else { setText(store.catalogUrl()); Toast.makeText(context, R.string.ext_err_https, Toast.LENGTH_SHORT).show() }
            }
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { commit(); clearFocus(); true } else false }
            setOnFocusChangeListener { _, f -> if (!f) commit() }
        }
        addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(textButton(getString(R.string.ext_source_reset), null) { store.setCatalogUrl(null); render() })
    }

    // ───────────────────────────── detail ─────────────────────────────

    private fun renderDetail() {
        val e = detailId?.let { store.get(it) } ?: run { screen = Screen.LIST; renderList(); return }
        val m = e.manifest
        val locale = java.util.Locale.getDefault().toLanguageTag()
        titleView.text = m.displayName(locale)
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(iconView(e, 56), LinearLayout.LayoutParams(dp(56f), dp(56f)).apply { rightMargin = dp(14f) })
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(tv(getString(R.string.ext_version_by, m.version, m.author), 13f, FG))
            col.addView(LinearLayout(context).apply {
                addView(chip(statusLabel(e.record.status), chipColor(e.record.status)))
                if (e.record.status == "fan-made") addView(chip(getString(R.string.ext_noncommercial), SUB))
            }, lp(top = 4))
            addView(col)
        }, lp(bottom = 10))
        content.addView(tv(m.displayDescription(locale), 14f, FG).apply { setPadding(0, 0, 0, dp(10f)) })
        content.addView(card {
            addView(switchRow(getString(R.string.ext_enable_desc, m.displayName(locale)), e.record.enabled, TAG_SWITCH) { store.setEnabled(e.id, it); render() })
            e.record.disabledReason?.let { addView(tv(reasonText(it), 12.5f, WARN)) }
        })
        content.addView(card(getString(R.string.ext_permissions)) {
            if (m.permissions.isEmpty()) addView(tv(getString(R.string.ext_no_permissions), 14f, SUB))
            for (p in m.permissions) addView(permissionLine(p))
        })
        val fields = m.config
        if (fields.isNotEmpty()) content.addView(card(getString(R.string.ext_options)) {
            val values = store.config(e.id)
            for (f in fields) addView(fieldRow(e, f, values[f.key]), lp(top = 4))
        })
        for (a in m.actions.filterIsInstance<ActionSpec.LaunchPage>()) {
            content.addView(pill(getString(R.string.ext_open_page, a.label.ifEmpty { a.id }), false, null) {
                if (!e.record.enabled || store.safeMode) Toast.makeText(this, R.string.ext_msg_unavailable, Toast.LENGTH_SHORT).show()
                else startActivity(ExtensionPageActivity.intent(this, e.id, a.page))
            }, lp(bottom = 8, height = 48))
        }
        content.addView(pill(getString(R.string.ext_remove), false, TAG_REMOVE, danger = true) { confirmRemove(e) }, lp(top = 8, height = 48))
    }

    private fun permissionLine(p: String): View {
        val (res, arg) = ExtPerm.describe(p)
        val sensitive = ExtPerm.isSensitive(p)
        return tv("•  " + (if (arg != null) getString(res, arg) else getString(res)), 14f, if (sensitive) WARN else FG).apply { setPadding(0, dp(4f), 0, dp(4f)) }
    }

    private fun fieldRow(e: InstalledExtension, f: ConfigField, value: String?): View {
        val v = value ?: f.default
        return when (f.type) {
            ConfigType.TOGGLE -> switchRow(f.label, v == "true", null) { store.setConfig(e.id, f.key, it.toString()) }
            ConfigType.CHOICE -> valueRow(f.label, f.choices.firstOrNull { it.value == v }?.label.orEmpty()) {
                val labels = f.choices.map { it.label }.toTypedArray()
                AlertDialog.Builder(this).setTitle(f.label).setItems(labels) { _, i -> store.setConfig(e.id, f.key, f.choices[i].value); render() }.show()
            }
            ConfigType.FOLDER -> valueRow(f.label, v?.let { folderName(it) } ?: getString(R.string.ext_folder_unset)) {
                pendingFolderKey = f.key
                runCatching {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), REQ_FOLDER)
                }.onFailure { pendingFolderKey = null; Toast.makeText(this, getString(R.string.s_no_file_picker_available), Toast.LENGTH_SHORT).show() }
            }
            else -> LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv(f.label, 12f, SUB))
                addView(EditText(context).apply {
                    setText(v.orEmpty()); textSize = 14f; setTextColor(FG); setSingleLine(true); minHeight = dp(48f)
                    contentDescription = f.label
                    inputType = if (f.type == ConfigType.NUMBER) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED else InputType.TYPE_CLASS_TEXT
                    imeOptions = EditorInfo.IME_ACTION_DONE
                    fun commit() {
                        val t = text.toString(); val cur = store.config(e.id)[f.key].orEmpty()
                        if (t != cur && !store.setConfig(e.id, f.key, t)) setText(cur)
                    }
                    setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { commit(); clearFocus(); true } else false }
                    setOnFocusChangeListener { _, focus -> if (!focus) commit() }
                })
            }
        }
    }

    private fun valueRow(label: String, value: String, onClick: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52f)
        isClickable = true; isFocusable = true; contentDescription = "$label: $value"
        setOnClickListener { onClick() }
        addView(tv(label, 14.5f, FG), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tv(value, 13f, ACCENT).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; maxWidth = dp(180f) })
    }

    private fun folderName(uri: String): String = runCatching { Uri.parse(uri).lastPathSegment?.substringAfterLast(':')?.ifEmpty { null } }.getOrNull() ?: uri

    private fun confirmRemove(e: InstalledExtension) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ext_remove_title, e.manifest.displayName(java.util.Locale.getDefault().toLanguageTag())))
            .setPositiveButton(R.string.ext_remove) { _, _ -> store.uninstall(e.id); screen = Screen.LIST; detailId = null; render() }
            .setNegativeButton(R.string.ext_cancel, null).show()
    }

    // ───────────────────────────── browse ─────────────────────────────

    private fun openBrowse(updatesOnly: Boolean) {
        screen = Screen.BROWSE
        browse = CatalogState.Loading
        browseQuery = ""; browseCategory = null; catalogDetailId = null
        render()
        val url = store.catalogUrl()
        val client = CatalogClient(transport(), ::online, hostVersion())
        MAIN_EXEC.execute {
            val r = client.fetch(url)
            runOnUiThread {
                if (isDestroyed || screen != Screen.BROWSE) return@runOnUiThread
                browse = when (r) {
                    is CatalogResult.Ok -> CatalogState.Ready(r.entries)
                    CatalogResult.Offline -> CatalogState.Offline
                    CatalogResult.Unavailable -> CatalogState.Unavailable
                }
                val s = browse
                if (updatesOnly && s is CatalogState.Ready) {
                    val n = s.entries.count { c -> store.get(c.id)?.let { CatalogClient.isNewer(c.version, it.manifest.version) } == true }
                    if (n == 0) { Toast.makeText(this, R.string.ext_up_to_date, Toast.LENGTH_SHORT).show(); screen = Screen.LIST }
                }
                render()
            }
        }
    }

    private fun renderBrowse() {
        titleView.text = getString(R.string.ext_browse)
        when (val s = browse) {
            CatalogState.Idle, CatalogState.Loading -> content.addView(tv(getString(R.string.ext_catalog_loading), 14f, SUB).apply { gravity = Gravity.CENTER; minHeight = dp(120f) })
            CatalogState.Offline -> stateBlock(getString(R.string.ext_catalog_offline))
            CatalogState.Unavailable -> stateBlock(getString(R.string.ext_catalog_unavailable))
            is CatalogState.Ready -> {
                if (s.entries.isEmpty()) { content.addView(tv(getString(R.string.ext_none), 14f, SUB).apply { gravity = Gravity.CENTER; minHeight = dp(120f) }); return }
                content.addView(searchBox(), lp(bottom = 4))
                content.addView(HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    browseChips = row; addView(row)
                }, lp(bottom = 2))
                content.addView(tv("", 12f, SUB).apply { tag = TAG_COUNT; setPadding(dp(2f), 0, 0, dp(6f)) }.also { browseCount = it })
                content.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { browseResults = it })
                renderBrowseChips(s.entries)
                renderBrowseResults(s.entries)
            }
        }
    }

    private fun searchBox(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
        setPadding(dp(12f), dp(2f), dp(8f), dp(2f))
        val et = EditText(context).apply {
            tag = TAG_SEARCH
            setText(browseQuery); textSize = 14.5f; setTextColor(FG); setHintTextColor(SUB)
            hint = getString(R.string.ext_search_hint); contentDescription = getString(R.string.ext_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true); background = null; minHeight = dp(48f)
            setOnEditorActionListener { v, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { v.clearFocus(); true } else false }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    browseQuery = s?.toString().orEmpty()
                    (browse as? CatalogState.Ready)?.let { renderBrowseResults(it.entries) }
                }
            })
        }
        addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun categoryLabel(c: String): String = getString(when (c) {
        "typing" -> R.string.ext_cat_typing; "writing" -> R.string.ext_cat_writing; "productivity" -> R.string.ext_cat_productivity
        "appearance" -> R.string.ext_cat_appearance; "accessibility" -> R.string.ext_cat_accessibility; else -> R.string.ext_cat_developer
    })

    /** "All" plus only the categories this catalog uses; one tap selects, tapping the selected one again keeps it. */
    private fun renderBrowseChips(entries: List<CatalogEntry>) {
        val row = browseChips ?: return
        row.removeAllViews()
        val cats = CatalogBrowse.categoriesPresent(entries)
        if (browseCategory !in cats) browseCategory = null
        for (c in listOf<String?>(null) + cats) {
            val on = c == browseCategory
            val label = if (c == null) getString(R.string.ext_cat_all) else categoryLabel(c)
            row.addView(TextView(this).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
                // Only the colours change on select: same typeface and same 1dp stroke either way, so no chip changes width and the row never shifts.
                setTextColor(if (on) Color.WHITE else FG); setTypeface(null, Typeface.NORMAL)
                background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(if (on) ACCENT else CARD2); setStroke(dp(1f), if (on) ACCENT else BORDER) }
                minHeight = dp(48f); minWidth = dp(56f); setPadding(dp(16f), 0, dp(16f), 0)
                isClickable = true; isFocusable = true; isSelected = on; tag = TAG_CATEGORY
                contentDescription = if (c == null) label else getString(R.string.ext_category_desc, label)
                setOnClickListener { browseCategory = c; renderBrowseChips(entries); renderBrowseResults(entries) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8f) })
        }
    }

    private fun hasUpdate(c: CatalogEntry): Boolean = store.get(c.id)?.let { CatalogClient.isNewer(c.version, it.manifest.version) } == true

    private fun renderBrowseResults(entries: List<CatalogEntry>) {
        val host = browseResults ?: return
        host.removeAllViews()
        val shown = CatalogBrowse.visible(entries, browseQuery, browseCategory, ::hasUpdate)
        browseCount?.let { it.text = getString(R.string.ext_results_count, shown.size, entries.size); it.contentDescription = it.text }
        if (shown.isEmpty()) host.addView(tv(getString(R.string.ext_no_results), 14f, SUB).apply { gravity = Gravity.CENTER; minHeight = dp(96f) })
        shown.forEachIndexed { i, c -> host.addView(catalogRow(c, withIcon = i < ICON_ROW_LIMIT)) }
    }

    // ───────────────────────────── catalog icons ─────────────────────────────

    /** A rounded square with the first letter of the name, drawn in code: the neutral placeholder and the failure state. */
    private fun placeholderIcon(name: String, size: Int): View = TextView(this).apply {
        text = name.trim().take(1).uppercase(); gravity = Gravity.CENTER; textSize = size * 0.4f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
        background = GradientDrawable().apply { cornerRadius = dp(if (size >= 56) 14f else 10f).toFloat(); setColor(CARD2); setStroke(dp(1f), BORDER) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The catalog entry's icon: the placeholder first, replaced by the PNG when it has loaded from the catalog's own host. */
    private fun catalogIconView(c: CatalogEntry, size: Int, load: Boolean): View {
        val r = dp(if (size >= 56) 14f else 10f).toFloat()
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val holder = FrameLayout(this).apply {
            tag = TAG_ICON; contentDescription = getString(R.string.ext_icon_desc, c.name); isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        holder.addView(placeholderIcon(c.name, size), FrameLayout.LayoutParams(dp(size.toFloat()), dp(size.toFloat())))
        holder.addView(img, FrameLayout.LayoutParams(dp(size.toFloat()), dp(size.toFloat())))
        val url = c.iconUrl
        if (load && url != null && url !in iconFailed && CatalogIcons.allowed(url, store.catalogUrl())) {
            val have = iconBitmaps[url]
            if (have != null) img.apply { setImageBitmap(have); visibility = View.VISIBLE }
            else requestIcon(url, img)
        }
        return holder
    }

    private fun requestIcon(url: String, into: ImageView) {
        val waiting = iconSlots[url]
        if (waiting != null) { waiting += into; return }
        iconSlots[url] = mutableListOf(into)
        val gen = iconGen
        val catalogUrl = store.catalogUrl()
        val loader = icons ?: CatalogIcons(cacheDir, transport()).also { icons = it }
        val target = dp(72f)
        ICON_EXEC.execute {
            if (gen != iconGen) return@execute
            val bmp = runCatching { loader.load(url, catalogUrl)?.let { decodeIcon(it, target) } }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bmp == null) iconFailed += url else iconBitmaps[url] = bmp
                val slots = iconSlots.remove(url)
                if (bmp != null && gen == iconGen) slots?.forEach { it.setImageBitmap(bmp); it.visibility = View.VISIBLE }
            }
        }
    }

    /** Decode with bounds first: anything over 256 px is refused before pixels are allocated, then sample down to the view. */
    private fun decodeIcon(bytes: ByteArray, targetPx: Int): Bitmap? {
        val declared = CatalogIcons.pngSize(bytes) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val w = if (o.outWidth > 0) o.outWidth else declared.first
        val h = if (o.outHeight > 0) o.outHeight else declared.second
        if (w > CatalogIcons.MAX_DIM || h > CatalogIcons.MAX_DIM) return null
        val d = BitmapFactory.Options().apply { inSampleSize = CatalogIcons.sampleSize(w, h, targetPx) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, d)
    }

    private fun stateBlock(text: String) {
        content.addView(tv(text, 15f, FG).apply { gravity = Gravity.CENTER; minHeight = dp(96f) })
        content.addView(pill(getString(R.string.ext_retry), false, null) { openBrowse(false) }, lp(height = 48))
    }

    private fun catalogRow(c: CatalogEntry, withIcon: Boolean): View {
        val status = CatalogClient.effectiveStatus(store.catalogUrl(), c.status)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = TAG_ROW
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
            setPadding(dp(12f), dp(10f), dp(6f), dp(10f)); minimumHeight = dp(72f); layoutParams = lp(bottom = 8)
            isClickable = true; isFocusable = true
            setOnClickListener { catalogDetailId = c.id; screen = Screen.CATALOG_DETAIL; render() }
            addView(catalogIconView(c, 48, withIcon), LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { rightMargin = dp(12f) })
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(tv(c.name, 15f, FG, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(tv("v${c.version}", 11.5f, SUB).apply { maxLines = 1; setPadding(dp(6f), 0, 0, 0) })
            })
            col.addView(LinearLayout(context).apply {
                addView(chip(statusLabel(status), chipColor(status)).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = 0 })
                if (c.noncommercial) addView(chip(getString(R.string.ext_noncommercial), SUB))
            }, lp(top = 3))
            col.addView(tv(c.description, 13f, FG).apply { setPadding(0, dp(4f), 0, dp(2f)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            col.addView(permLine(c.permissions, 12f))
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4f) })
            addView(actionView(c, status, big = false))
        }
    }

    /** One plain-language line: the riskiest permission in the app's own words, plus how many more there are. Amber when any is sensitive. */
    private fun permLine(perms: List<String>, size: Float): TextView {
        if (perms.isEmpty()) return tv(getString(R.string.ext_no_permissions), size, SUB).apply { maxLines = 1 }
        val first = perms.sortedByDescending(ExtPerm::isSensitive).first()
        val (res, arg) = ExtPerm.describe(first)
        var text = if (arg != null) getString(res, arg) else getString(res)
        if (perms.size > 1) text += "  " + getString(R.string.ext_perm_more, perms.size - 1)
        return tv(text, size, if (perms.any(ExtPerm::isSensitive)) WARN else SUB).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    }

    /** Install / Update / Installed for a catalog entry (the same states in the row and in the detail). */
    private fun actionView(c: CatalogEntry, status: String, big: Boolean): View {
        val have = store.get(c.id)
        val newer = have != null && CatalogClient.isNewer(c.version, have.manifest.version)
        if (have != null && !newer) return tv(getString(R.string.ext_installed_badge), 13f, SUB).apply {
            tag = TAG_ACTION; minHeight = dp(48f); minWidth = dp(56f); gravity = Gravity.CENTER; setPadding(dp(10f), 0, dp(10f), 0)
            contentDescription = getString(R.string.ext_installed_desc, c.name)
            isFocusable = true
        }
        val label = getString(if (newer) R.string.ext_update else R.string.ext_install)
        val desc = getString(if (newer) R.string.ext_update_desc else R.string.ext_install_desc, c.name)
        val v = if (big) pill(label, true, TAG_ACTION) { download(c, status) } else textButton(label, TAG_ACTION) { download(c, status) }
        v.contentDescription = desc
        return v
    }

    // ───────────────────────────── catalog detail ─────────────────────────────

    private fun renderCatalogDetail() {
        val c = (browse as? CatalogState.Ready)?.entries?.firstOrNull { it.id == catalogDetailId }
        if (c == null) { screen = Screen.BROWSE; catalogDetailId = null; renderBrowse(); return }
        val status = CatalogClient.effectiveStatus(store.catalogUrl(), c.status)
        titleView.text = c.name
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(catalogIconView(c, 72, true), LinearLayout.LayoutParams(dp(72f), dp(72f)).apply { rightMargin = dp(14f) })
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(tv(getString(R.string.ext_version_by, c.version, c.author), 13f, FG))
            col.addView(LinearLayout(context).apply {
                addView(chip(statusLabel(status), chipColor(status)).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = 0 })
                if (c.noncommercial) addView(chip(getString(R.string.ext_noncommercial), SUB))
                c.category?.let { addView(chip(categoryLabel(it), SUB)) }
            }, lp(top = 4))
            addView(col)
        }, lp(bottom = 10))
        content.addView(tv(c.description, 14f, FG).apply { setPadding(0, 0, 0, dp(10f)) })
        content.addView(actionView(c, status, big = true), lp(bottom = 10, height = 48))
        if (c.tags.isNotEmpty()) content.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(context).apply {
                for (t in c.tags) addView(chip(t, SUB).apply { (layoutParams as LinearLayout.LayoutParams).apply { leftMargin = 0; rightMargin = dp(6f) } })
            })
        }, lp(bottom = 10))
        val rows = ArrayList<View>()
        c.sizeBytes?.let { rows += factRow(getString(R.string.ext_size_label), CatalogBrowse.humanSize(it.toLong())) }
        if (c.minClackpad > 1) rows += factRow(getString(R.string.ext_requires_label), getString(R.string.ext_requires_value, c.minClackpad))
        val home = c.homepage
        if (home != null) rows += valueRow(getString(R.string.ext_homepage_label), home.removePrefix("https://")) { openHomepage(home) }.apply {
            tag = TAG_HOMEPAGE; contentDescription = getString(R.string.ext_open_homepage_desc, c.name)
        }
        if (rows.isNotEmpty()) content.addView(card { rows.forEach { addView(it) } })
        content.addView(card(getString(R.string.ext_permissions)) {
            if (c.permissions.isEmpty()) addView(tv(getString(R.string.ext_no_permissions), 14f, SUB))
            for (p in c.permissions.sortedByDescending(ExtPerm::isSensitive)) addView(permissionLine(p))
        })
    }

    private fun factRow(label: String, value: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44f)
        isFocusable = true; contentDescription = "$label: $value"
        addView(tv(label, 14.5f, FG), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tv(value, 13f, SUB))
    }

    /** The homepage opens in the user's browser: https only, through the same URI guard the keyboard's link actions use. */
    private fun openHomepage(url: String) {
        val ok = url.startsWith("https://") && IntentGuards.isSafeViewUri(url) &&
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }.isSuccess
        if (!ok) Toast.makeText(this, R.string.ext_msg_failed, Toast.LENGTH_SHORT).show()
    }

    private fun download(c: CatalogEntry, status: String) {
        val client = CatalogClient(transport(), ::online, hostVersion())
        Toast.makeText(this, getString(R.string.ext_downloading, c.name), Toast.LENGTH_SHORT).show()
        MAIN_EXEC.execute {
            val r = client.download(c)
            runOnUiThread { if (!isDestroyed) when (r) {
                is DownloadResult.Ok -> confirmInstall(r.pkg, ExtSource.CATALOG, status)
                else -> toastDownloadError(r)
            } }
        }
    }

    private fun toastDownloadError(r: DownloadResult) {
        val msg = when (r) {
            DownloadResult.HashMismatch -> getString(R.string.ext_err_hash)
            DownloadResult.EntryMismatch -> getString(R.string.ext_err_mismatch)
            is DownloadResult.Rejected -> getString(R.string.ext_err_invalid, r.issues.firstOrNull()?.toString().orEmpty())
            is DownloadResult.Failed -> getString(if (r.kind == TransportResult.Kind.NO_NETWORK) R.string.ext_catalog_offline else R.string.ext_err_network)
            is DownloadResult.Ok -> return
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    // ───────────────────────────── install: file, link, confirmation ─────────────────────────────

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
        runCatching { startActivityForResult(i, REQ_FILE) }
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_FILE -> MAIN_EXEC.execute {
                val bytes = runCatching {
                    contentResolver.openInputStream(uri)?.use { ins ->
                        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384)
                        while (out.size() <= ExtensionLimits.PACKAGE_MAX_BYTES) { val r = ins.read(buf); if (r < 0) break; out.write(buf, 0, r) }
                        out.toByteArray()
                    }
                }.getOrNull()
                runOnUiThread { if (!isDestroyed) installBytes(bytes, ExtSource.SIDELOAD) }
            }
            REQ_FOLDER -> {
                val key = pendingFolderKey; val id = detailId
                if (key != null && id != null) {
                    runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                    store.setConfig(id, key, uri.toString())
                    render()
                }
            }
        }
    }

    private fun installBytes(bytes: ByteArray?, source: ExtSource) {
        if (bytes == null) { Toast.makeText(this, R.string.ext_err_network, Toast.LENGTH_LONG).show(); return }
        when (val r = ExtensionPackageReader.read(bytes, hostVersion())) {
            is PackageResult.Ok -> confirmInstall(r.pkg, source, "sideloaded")
            is PackageResult.Rejected -> Toast.makeText(this, getString(R.string.ext_err_invalid, r.issues.firstOrNull()?.toString().orEmpty()), Toast.LENGTH_LONG).show()
        }
    }

    private fun hostVersion(): Int = runCatching {
        packageManager.getPackageInfo(packageName, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else @Suppress("DEPRECATION") it.versionCode }
    }.getOrDefault(Int.MAX_VALUE)

    private fun askLink() {
        val et = EditText(this).apply {
            hint = getString(R.string.ext_link_hint); contentDescription = getString(R.string.ext_link_hint)
            setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this).setTitle(R.string.ext_from_link).setView(et)
            .setPositiveButton(R.string.ext_fetch) { _, _ -> fetchLink(et.text.toString().trim()) }
            .setNegativeButton(R.string.ext_cancel, null).show()
    }

    private fun fetchLink(url: String) {
        if (ExtensionHttp.parseHttps(url) == null) { Toast.makeText(this, R.string.ext_err_https, Toast.LENGTH_SHORT).show(); return }
        val client = CatalogClient(transport(), ::online, hostVersion())
        Toast.makeText(this, getString(R.string.ext_downloading, Uri.parse(url).host.orEmpty()), Toast.LENGTH_SHORT).show()
        MAIN_EXEC.execute {
            val r = client.downloadLink(url)
            runOnUiThread { if (!isDestroyed) when (r) {
                is DownloadResult.Ok -> confirmInstall(r.pkg, ExtSource.URL, "sideloaded")
                else -> toastDownloadError(r)
            } }
        }
    }

    /** The one confirmation before anything is written: size, sha256, permissions, and a stronger warning when unreviewed. */
    internal fun confirmInstall(pkg: ExtensionPackage, source: ExtSource, status: String) {
        val m = pkg.manifest
        val locale = java.util.Locale.getDefault().toLanguageTag()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22f), dp(8f), dp(22f), 0) }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(tv(getString(R.string.ext_version_by, m.version, m.author), 13f, FG), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(chip(statusLabel(status), chipColor(status)))
        })
        val sha = pkg.sha256
        box.addView(tv(getString(R.string.ext_size_sha, humanSize(pkg.sizeBytes), sha.take(16) + "…"), 12f, SUB).apply {
            contentDescription = getString(R.string.ext_size_sha, humanSize(pkg.sizeBytes), sha); setPadding(0, dp(6f), 0, dp(8f))
        })
        if (m.permissions.isEmpty()) box.addView(tv(getString(R.string.ext_no_permissions), 14f, FG))
        for (p in m.permissions) box.addView(permissionLine(p))
        if (source != ExtSource.CATALOG) box.addView(tv(getString(R.string.ext_warn_sideload), 13f, BAD).apply { setPadding(0, dp(10f), 0, 0) })
        box.addView(tv(getString(R.string.ext_installs_off), 12.5f, SUB).apply { setPadding(0, dp(10f), 0, dp(4f)) })
        val dlg = AlertDialog.Builder(this).setTitle(getString(R.string.ext_install_title, m.displayName(locale))).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.ext_install) { _, _ ->
                when (val r = store.install(pkg, source, status)) {
                    is InstallOutcome.Installed -> { Toast.makeText(this, getString(R.string.ext_installed_toast, m.name), Toast.LENGTH_SHORT).show(); screen = Screen.LIST; render() }
                    is InstallOutcome.Failed -> Toast.makeText(this, getString(R.string.ext_err_invalid, r.reason), Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton(R.string.ext_cancel, null).create()
        dlg.show()
    }

    private fun humanSize(b: Int): String = if (b >= 1024 * 1024) "%.1f MB".format(b / 1048576.0) else "${maxOf(1, b / 1024)} KB"

    // ───────────────────────────── small builders ─────────────────────────────

    private fun statusLabel(s: String) = getString(when (s) {
        "official" -> R.string.ext_status_official; "community" -> R.string.ext_status_community
        "fan-made" -> R.string.ext_status_fan_made; else -> R.string.ext_status_sideloaded
    })

    private fun reasonText(r: String) = getString(R.string.ext_disabled_reason, getString(
        if (r.startsWith("update")) R.string.ext_reason_update else R.string.ext_reason_errors))

    private fun lp(top: Int = 0, bottom: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (height > 0) dp(height.toFloat()) else height).apply { topMargin = dp(top.toFloat()); bottomMargin = dp(bottom.toFloat()) }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun label(t: String) = tv(t, 12f, SUB, true).apply { letterSpacing = 0.08f; isAllCaps = true; isAccessibilityHeading = true; setPadding(0, dp(8f), 0, dp(6f)) }

    private fun card(title: String? = null, build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
        setPadding(dp(16f), dp(8f), dp(16f), dp(8f)); layoutParams = lp(bottom = 10)
        if (title != null) addView(label(title))
        build()
    }

    private fun chip(t: String, color: Int) = TextView(this).apply {
        text = t; textSize = 11f; setTextColor(color); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        setPadding(dp(8f), dp(2f), dp(8f), dp(2f)); maxLines = 1
        background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setStroke(dp(1f), color); setColor(Color.TRANSPARENT) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6f) }
    }

    private fun pill(t: String, primary: Boolean, tagName: String?, danger: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        setTextColor(if (primary) Color.WHITE else if (danger) BAD else FG)
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(if (primary) ACCENT else CARD2); if (!primary) setStroke(dp(1f), BORDER) }
        minHeight = dp(48f); setPadding(dp(10f), 0, dp(10f), 0)
        isClickable = true; isFocusable = true; contentDescription = t; if (tagName != null) tag = tagName
        setOnClickListener { onClick() }
    }

    private fun textButton(t: String, tagName: String?, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 13.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        minHeight = dp(48f); minWidth = dp(56f); setPadding(dp(10f), 0, dp(10f), 0)
        isClickable = true; isFocusable = true; contentDescription = t; if (tagName != null) tag = tagName
        setOnClickListener { onClick() }
    }

    private fun switchRow(t: String, checked: Boolean, tagName: String?, onChange: (Boolean) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52f)
        addView(tv(t, 14.5f, FG), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10f) })
        addView(Switch(context).apply {
            if (tagName != null) tag = tagName
            isChecked = checked; contentDescription = t; minimumHeight = dp(48f); minimumWidth = dp(48f)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
    }

    private fun iconView(e: InstalledExtension, size: Int): View {
        val bmp = e.iconFile?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
        val r = dp(if (size >= 56) 14f else 10f).toFloat()
        if (bmp != null) return ImageView(this).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return TextView(this).apply {
            text = e.manifest.name.take(1).uppercase(); gravity = Gravity.CENTER; textSize = size * 0.4f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = r; setColor(CARD2); setStroke(dp(1f), BORDER) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
}
