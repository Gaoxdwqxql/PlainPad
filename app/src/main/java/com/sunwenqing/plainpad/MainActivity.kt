package com.sunwenqing.plainpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.sunwenqing.plainpad.databinding.ActivityMainBinding
import com.sunwenqing.plainpad.databinding.DialogChoiceItemBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : EinkActivity() {

    companion object {
        const val ACTION_GENERATE_TEST_DOCUMENT = "com.sunwenqing.plainpad.GENERATE_TEST_DOCUMENT"
        const val ACTION_OPEN_READ_ONLY_TEST = "com.sunwenqing.plainpad.OPEN_READ_ONLY_TEST"
        const val EXTRA_TEST_SIZE = "test_size"
        const val EXTRA_TEST_SINGLE_LINE = "test_single_line"
        const val EXTRA_TEST_CHINESE = "test_chinese"
        const val EXTRA_TEST_EOL = "test_eol"
        const val EXTRA_TEST_CONTENT = "test_content"
        const val ACTION_GENERATE_LARGE_TEST_DOCUMENT =
            "com.sunwenqing.plainpad.GENERATE_LARGE_TEST_DOCUMENT"
        const val STATE_IMMERSIVE = "main_immersive"

        /**
         * 超过这个字节数就尝试按需读取（不整读进内存）。
         * 12MB 是安全下限：UTF-8 单字符最多 4 字节，12MB 必然超过 3M 字符，
         * 也就是必然进入只读的大文件模式；再低会让本来可编辑的 3M 字符文件变成只读。
         */
        const val CHUNKED_THRESHOLD_BYTES = 12L * 1024 * 1024
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var undoManager: UndoManager
    private lateinit var zoomHandler: ZoomGestureHandler
    private lateinit var autoSaveController: AutoSaveController
    private lateinit var statusBarController: StatusBarController
    private lateinit var immersiveController: ImmersiveModeController

    private val documents = mutableListOf<OpenDocument>()
    private var currentIndex = -1

    private var suppressWatcher = false
    private var pendingAction: (() -> Unit)? = null
    private var pendingEncoding: String? = null
    private var untitledCounter = 0
    private var uiReady = false

    private var currentThemeColor = ""
    private var skipIconSwitchOnce = false
    private var currentEol = "LF"

    private val LARGE_FILE_THRESHOLD = 10_000_000

    private var isLargeFileMode = false
    private var lastEinkMode = false

    private var lastAppliedFontSize = -1
    private var lastAppliedFontFamily = ""
    private var lastAppliedEditorTheme = ""
    private var lastAppliedWrap: Boolean? = null
    private var lastBookmarkIconState: Boolean? = null
    private var bookmarkRefreshRunnable: Runnable? = null
    /** 大文件模式当前的字号（sp，浮点，便于缩放时平滑变化） */
    private var largeFontSp = 0f

    private var statsDialog: AlertDialog? = null

    private val draftHandler = Handler(Looper.getMainLooper())
    private var draftRunnable: Runnable? = null
    private val DRAFT_SAVE_DELAY_MS = 2000L

    private lateinit var findBarController: FindBarController

    private val openLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (!uiReady) return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            EditorFileIO.takePersistable(contentResolver, uri)
            openDocumentIntoNewTab(uri)
        }

    /** 从文件夹浏览页拿到选中的文件后，走与「打开…」相同的流程 */
    private val folderLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (!uiReady) return@registerForActivityResult
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        @Suppress("DEPRECATION")
        val uri = result.data?.getParcelableExtra(FolderBrowserActivity.EXTRA_URI) as? Uri
            ?: return@registerForActivityResult
        EditorFileIO.takePersistable(contentResolver, uri)
        openDocumentIntoNewTab(uri)
    }
    private val saveAsLauncher =        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri == null) {
                pendingAction = null
                pendingEncoding = null
                return@registerForActivityResult
            }
            if (!uiReady) return@registerForActivityResult
            EditorFileIO.takePersistable(contentResolver, uri)
            saveCurrentToUri(uri)
        }

    private val bookmarksLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            applyBookmarkResult(data)
        }

    private val recentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val uri = result.data?.getStringExtra(RecentFilesActivity.EXTRA_URI)
            if (!uri.isNullOrEmpty()) openDocumentIntoNewTab(Uri.parse(uri))
        }

    // ---------------- 生命周期 ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        currentThemeColor = prefs.themeColor
        lastEinkMode = prefs.einkMode
        ThemeColorHelper.apply(this, currentThemeColor)
        AppCompatDelegate.setDefaultNightMode(prefs.themeMode)
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (!prefs.onboardingDone && savedInstanceState == null) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.statusBarFill.setStatusBarHeight()
        binding.navigationBarFill.setNavigationBarHeight()

        // edge-to-edge 下 adjustResize 不一定生效，显式处理 IME inset。
        // 键盘打开时把内容整体抬到键盘上方，并隐藏底部导航栏占位，避免双重留白。
        var lastImeBottom = -1
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainContent) { view, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (imeBottom != lastImeBottom) {
                lastImeBottom = imeBottom
                if (imeBottom > 0) {
                    binding.navigationBarFill.visibility = View.GONE
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, imeBottom)
                    ensureCursorAfterIme()
                } else {
                    binding.navigationBarFill.visibility = View.VISIBLE
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                    ensureCursorAfterIme()
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(binding.mainContent)

        ThemeColorHelper.applySystemBars(this)

        undoManager = UndoManager(binding.editor)
        zoomHandler = ZoomGestureHandler(
            initialFontSizeProvider = { prefs.fontSize.toFloat() },
            onPreview = { EditorStyler.applyFontSize(binding, it) },
            onCommit = { commitFontSize(it) }
        )

        autoSaveController = AutoSaveController(
            activity = this,
            prefs = prefs,
            getCurrentDoc = ::currentDoc,
            getContent = ::getEditorContent,
            isLargeFileMode = { isLargeFileMode },
            onSaved = { doc, _ ->
                refreshTabBar()
                deleteDraft(doc)
            }
        )
        statusBarController = StatusBarController(
            activity = this,
            binding = binding,
            prefs = prefs,
            getEditor = { binding.editor },
            getCurrentDoc = ::currentDoc,
            isLargeFileMode = { isLargeFileMode }
        )
        immersiveController = ImmersiveModeController(
            activity = this,
            binding = binding,
            prefs = prefs,
            canShowLineNumbers = { prefs.showLineNumbers && !isLargeFileMode },
            isLargeFileMode = { isLargeFileMode }
        )

        setupEditor()
        findBarController = FindBarController(
            activity = this,
            binding = binding,
            getEditor = { binding.editor },
            isLargeFileMode = { isLargeFileMode },
            isReadOnly = { currentDoc()?.isReadOnly == true },
            showTip = { showTip(it) }
        )
        findBarController.setup()
        setupLineNumbers()
        setupScrollBar()
        setupBackHandler()
        setupZoomGesture()
        setupLargeTextZoom()
        setupImmersiveExitButton()
        setupTopBarButtons()

        binding.tvLineNumbers.visibility = if (prefs.showLineNumbers) View.VISIBLE else View.GONE

        applyWrap(prefs.wrap)
        lastAppliedWrap = prefs.wrap
        EditorStyler.applyAll(binding, prefs)
        lastAppliedFontSize = prefs.fontSize
        lastAppliedFontFamily = prefs.editorFontFamily
        lastAppliedEditorTheme = prefs.editorThemeId

        if (savedInstanceState != null) {
            restoreState(savedInstanceState)
            loadMissingTextsAsync()
            if (intent != null && intent.action != Intent.ACTION_MAIN) {
                handleIncomingIntent(intent)
            }
        } else {
            initializeFromStartupMode()
            handleIncomingIntent(intent)
        }

        if (documents.isEmpty()) {
            newTabInternal(isFirst = true)
        }

        refreshTabBar()
        refreshCurrentView()
        if (savedInstanceState?.getBoolean(STATE_IMMERSIVE, false) == true) {
            binding.root.post { applyImmersive(true) }
        }
        scheduleAutoSave()

        uiReady = true

        binding.root.postDelayed({ onStartupChecks() }, 600L)
        binding.root.postDelayed({
            if (!isFinishing && !isDestroyed) UpdateChecker.check(this, prefs, manual = false)
        }, 2500L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (uiReady) {
            handleIncomingIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!uiReady) return

        // 墨水屏主题需要在 Activity 创建时合并，切换后重建一次才能真正全界面生效
        if (prefs.einkMode != lastEinkMode) {
            lastEinkMode = prefs.einkMode
            saveCurrentToDoc()
            recreate()
            return
        }

        if (prefs.themeColor != currentThemeColor) {
            saveCurrentToDoc()
            skipIconSwitchOnce = true
            recreate()
            return
        }

        applyAppearanceIfChanged()
        applyEinkAppearance()
        if (!isLargeFileMode) EditorStyler.applyFont(binding, prefs)
        if (binding.editor.allowZalgo != prefs.allowZalgo) {
            binding.editor.allowZalgo = prefs.allowZalgo
            binding.largeTextView.allowZalgo = prefs.allowZalgo
        }
        immersiveController.onHostResume()
        if (!immersiveController.isImmersive) {
            binding.editor.currentLineHighlightEnabled = prefs.currentLineHighlight
        }

        binding.tvLineNumbers.visibility =
            if (prefs.showLineNumbers && !immersiveController.isImmersive && !isLargeFileMode)
                View.VISIBLE else View.GONE

        if (!isLargeFileMode) {
            statusBarController.triggerStatusUpdate()
            statusBarController.scheduleSpecialCharRefresh()
        }
        scheduleAutoSave()
    }

    override fun onPause() {
        statsDialog?.dismiss()
        statsDialog = null

        if (uiReady) {
            if (::immersiveController.isInitialized) immersiveController.onHostPause()
            findBarController.close()
            persistReadingPosition()
            saveCurrentToDoc()
            if (prefs.autoSaveEnabled && prefs.autoSaveOnPause) {
                autoSaveController.autoSaveCurrent()
            }
            if (documents.isNotEmpty()) {
                prefs.saveTabs(documents, sync = true)
            }
            DraftManager.clearAll(this)
        }
        cancelDraftSave()
        if (::autoSaveController.isInitialized) {
            autoSaveController.cancelAll()
        }
        if (::statusBarController.isInitialized) {
            statusBarController.cancelAll()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!uiReady) return
        persistReadingPosition()
        saveCurrentToDoc()
        InstanceStateStore.save(outState, documents, currentIndex, untitledCounter)
        outState.putBoolean(STATE_IMMERSIVE, immersiveController.isImmersive)
    }

    override fun onStop() {
        super.onStop()
        if (uiReady && !skipIconSwitchOnce && !isChangingConfigurations) {
            IconSwitcher.applyIfNeeded(this, prefs.themeColor)
        }
        skipIconSwitchOnce = false
    }

    override fun onDestroy() {
        if (::autoSaveController.isInitialized) {
            autoSaveController.cancelAll()
        }
        if (::statusBarController.isInitialized) {
            statusBarController.cancelAll()
        }
        if (::immersiveController.isInitialized) {
            immersiveController.release()
        }
        cancelDraftSave()
        cursorEnsureRunnable?.let { binding.editor.removeCallbacks(it) }
        cursorEnsureRunnable = null
        bookmarkRefreshRunnable?.let { binding.editor.removeCallbacks(it) }
        bookmarkRefreshRunnable = null
        TypewriterSound.release()
        if (uiReady && ::undoManager.isInitialized) {
            undoManager.release()
        }
        super.onDestroy()
    }

    /** 沉浸阅读时音量键翻页，避免退出全屏去点按钮 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (::immersiveController.isInitialized && immersiveController.isImmersive) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    immersiveController.pageDown()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    immersiveController.pageUp()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (::immersiveController.isInitialized && immersiveController.isImmersive) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP -> return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    // ---------------- 编辑器与 UI 设置 ----------------

    private var cursorEnsureRunnable: Runnable? = null

    private fun ensureCursorAfterIme() {
        cursorEnsureRunnable?.let { binding.editor.removeCallbacks(it) }
        val r = Runnable {
            cursorEnsureRunnable = null
            if (!isFinishing && !isDestroyed) binding.editor.ensureCursorVisibleNow()
        }
        cursorEnsureRunnable = r
        // 等 IME 动画结束再滚动一次，避免每帧都触发重绘/滚动。
        binding.editor.postDelayed(r, 120)
    }

    private fun scheduleBookmarkMarkerRefresh() {
        if (!::binding.isInitialized) return
        bookmarkRefreshRunnable?.let { binding.editor.removeCallbacks(it) }
        val r = Runnable {
            bookmarkRefreshRunnable = null
            if (!isFinishing && !isDestroyed && !isLargeFileMode) refreshBookmarkMarkers()
        }
        bookmarkRefreshRunnable = r
        binding.editor.postDelayed(r, 80)
    }

    private fun setupEditor() {
        EditorStyler.applyFontSize(binding, prefs.fontSize.toFloat())
        binding.editor.currentLineHighlightEnabled = prefs.currentLineHighlight
        // 换行、字体、字号、旋转和键盘都会改变 Layout；布局变化后重算书签圆点行号。
        binding.editor.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                scheduleBookmarkMarkerRefresh()
            }
        }
        binding.editor.allowZalgo = prefs.allowZalgo
        binding.largeTextView.allowZalgo = prefs.allowZalgo
        binding.editor.selectionChangedListener = {
            updateBookmarkButtonState()
            if (::findBarController.isInitialized) findBarController.onEditorSelectionChanged()
        }
        binding.editor.bookmarkGutterTapListener = { line -> toggleBookmarkAtLine(line) }
        binding.editor.bookmarkGutterLongPressListener = { showBookmarks() }
        binding.editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                if (!suppressWatcher && !isLargeFileMode && c > 0 &&
                    prefs.typewriterSound && currentDoc()?.isReadOnly != true
                ) {
                    TypewriterSound.play()
                }
                // 编辑时让书签偏移跟随文本增删移动
                if (!suppressWatcher && !isLargeFileMode) {
                    currentDoc()?.let { adjustBookmarks(it, a, b, c) }
                }
            }
            override fun afterTextChanged(s: Editable?) {
                if (!suppressWatcher && !isLargeFileMode) {
                    val doc = currentDoc() ?: return
                    if (doc.isReadOnly) {
                        showTip(getString(R.string.read_only_cannot_edit))
                        suppressWatcher = true
                        binding.editor.setTextPreservingZalgo(doc.text)
                        binding.editor.setSelection(doc.selStart.coerceIn(0, doc.text.length))
                        suppressWatcher = false
                        return
                    }

                    doc.text = s?.toString().orEmpty()
                    if (!doc.isDirty) {
                        doc.isDirty = true
                        refreshTabBar()
                    }

                    undoManager.scheduleSnapshot()
                    autoSaveController.scheduleEditAutoSave()
                    if (prefs.showSpecialChars) {
                        statusBarController.scheduleSpecialCharRefresh()
                    }
                    statusBarController.triggerStatusUpdate()
                    scheduleDraftSave()
                }
                if (!isLargeFileMode) binding.tvLineNumbers.post { refreshBookmarkMarkers() }
                if (::findBarController.isInitialized) findBarController.onEditorTextChanged()
            }
        })
    }

    private fun setupLineNumbers() {
        binding.tvLineNumbers.attach(binding.editor)
    }

    private fun setupScrollBar() {
        binding.fastScrollBar.attach(binding.editor)
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (findBarController.isOpen) {
                    findBarController.close()
                } else if (immersiveController.isImmersive) {
                    applyImmersive(false)
                } else {
                    finish()
                }
            }
        })
    }

    private fun setupZoomGesture() {
        binding.editor.setOnTouchListener { v, event ->
            if (isLargeFileMode) return@setOnTouchListener false
            zoomHandler.onTouch(v, event)
        }
    }

    /** 大文件模式下的双指缩放：直接作用于 LargeTextView，并保持顶部行不跳 */
    private fun setupLargeTextZoom() {
        binding.largeTextView.onZoom = { factor ->
            if (largeFontSp <= 0f) largeFontSp = prefs.fontSize.toFloat()
            largeFontSp = (largeFontSp * factor).coerceIn(10f, 40f)
            binding.largeTextView
                .setTextSizePx(largeFontSp * resources.displayMetrics.scaledDensity)
        }
        binding.largeTextView.onZoomEnd = {
            val size = largeFontSp.roundToInt().coerceIn(10, 40)
            if (size != prefs.fontSize) prefs.fontSize = size
            largeFontSp = size.toFloat()
            lastAppliedFontSize = size
        }
    }

    private fun setupImmersiveExitButton() {
        binding.btnExitImmersive.setOnClickListener { applyImmersive(false) }
    }

    private fun setupTopBarButtons() {
        binding.btnUndo.setOnClickListener { undo() }
        binding.btnRedo.setOnClickListener { redo() }
        binding.btnFind.setOnClickListener { showFind() }
        binding.btnSave.setOnClickListener { showSaveMenu() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnMore.setOnClickListener { showMoreMenu() }
        binding.tvStatus.setOnClickListener {
            showStats()
        }
        binding.btnInsertSpecial.setOnClickListener {
            if (isLargeFileMode || currentDoc()?.isReadOnly == true) {
                showTip(getString(R.string.large_file_feature_disabled))
            } else {
                showSpecialCharPanel()
            }
        }
        binding.tvEol.setOnClickListener { showEolMenu() }
        // 底部书签按钮：单击开关当前行书签，长按打开管理面板
        binding.btnBookmark.setOnClickListener { toggleBookmarkAtCursor() }
        binding.btnBookmark.setOnLongClickListener {
            showBookmarks()
            true
        }
    }

    private fun applyAppearanceIfChanged() {
        val themeChanged = prefs.editorThemeId != lastAppliedEditorTheme
        val fontChanged = prefs.fontSize != lastAppliedFontSize ||
                prefs.editorFontFamily != lastAppliedFontFamily

        if (themeChanged || fontChanged) {
            if (!isLargeFileMode) {
                EditorStyler.applyAll(binding, prefs)
                binding.editor.refreshCurrentLineHighlight()
            } else {
                val theme = EditorThemes.byId(prefs.editorThemeId)
                EditorThemes.apply(theme, this, binding.editArea, binding.editor, binding.tvLineNumbers)
                val tf = FontHelper.getTypeface(this, prefs)
                val textColor = binding.editor.currentTextColor
                val textSizePx = prefs.fontSize * resources.displayMetrics.scaledDensity
                binding.largeTextView.setTextAppearance(tf, textSizePx, textColor)
                largeFontSp = prefs.fontSize.toFloat()
                binding.largeTextView.setBackgroundColor(
                    theme.bg ?: resolveThemeColor(com.google.android.material.R.attr.colorSurface)
                )
            }
        }

        lastAppliedFontSize = prefs.fontSize
        lastAppliedFontFamily = prefs.editorFontFamily
        lastAppliedEditorTheme = prefs.editorThemeId

        if (isLargeFileMode) {
            applyWrap(false)
        } else if (prefs.wrap != lastAppliedWrap) {
            applyWrap(prefs.wrap)
        }
        lastAppliedWrap = prefs.wrap
    }

    private fun applyWrap(wrap: Boolean) {
        if (isLargeFileMode) {
            binding.editor.setHorizontallyScrolling(true)
            binding.editor.setSingleLine(false)
            binding.editor.maxLines = Int.MAX_VALUE
            return
        }
        binding.editor.setHorizontallyScrolling(!wrap)
        if (!wrap) {
            binding.editor.setSingleLine(false)
            binding.editor.maxLines = Int.MAX_VALUE
        }
    }

    // ---------------- Controller 包装 ----------------

    private fun triggerStatusUpdate() = statusBarController.triggerStatusUpdate()

    private fun updateStatus() = statusBarController.updateStatus()

    private fun updateEncodingLabel() = statusBarController.updateEncodingLabel()

    private fun updateLineNumbers() = statusBarController.updateLineNumbers()


    private fun updateEolLabel() {
        currentEol = statusBarController.updateEolLabel()
    }

    private fun scheduleSpecialCharRefresh() = statusBarController.scheduleSpecialCharRefresh()

    private fun cancelSpecialCharRefresh() = statusBarController.cancelSpecialCharRefresh()

    private fun cancelStatusUpdate() = statusBarController.cancelStatusUpdate()

    private fun scheduleAutoSave() = autoSaveController.scheduleInterval()

    private fun autoSaveCurrent() = autoSaveController.autoSaveCurrent()

    private fun scheduleEditAutoSave() = autoSaveController.scheduleEditAutoSave()

    private fun cancelEditAutoSave() = autoSaveController.cancelEditAutoSave()

    private fun applyImmersive(on: Boolean) {
        if (on && ::findBarController.isInitialized) findBarController.close()
        if (!on) persistReadingPosition()
        immersiveController.apply(on)
    }

    // ---------------- 草稿备份 ----------------

    private fun scheduleDraftSave() {
        cancelDraftSave()
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || isLargeFileMode || doc.encrypted) return
        if (!doc.isDirty) return

        val targetId = doc.draftId
        val r = Runnable {
            val current = documents.firstOrNull { it.draftId == targetId } ?: return@Runnable
            if (current == currentDoc()) {
                current.text = binding.editor.text?.toString().orEmpty()
                current.selStart = binding.editor.selectionStart.coerceAtLeast(0)
                current.selEnd = binding.editor.selectionEnd.coerceAtLeast(0)
                current.scrollY = binding.editor.scrollY
            }
            lifecycleScope.launch(Dispatchers.IO) {
                val saved = DraftManager.save(this@MainActivity, current)
                if (saved) withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) triggerStatusUpdate()
                }
            }
        }
        draftRunnable = r
        draftHandler.postDelayed(r, DRAFT_SAVE_DELAY_MS)
    }

    private fun cancelDraftSave() {
        draftRunnable?.let { draftHandler.removeCallbacks(it) }
        draftRunnable = null
    }

    private fun saveDraftNow(doc: OpenDocument) {
        if (doc.isReadOnly || isLargeFileMode || doc.encrypted) return
        if (!doc.isDirty) return
        lifecycleScope.launch(Dispatchers.IO) {
            val saved = DraftManager.save(this@MainActivity, doc)
            if (saved) withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) triggerStatusUpdate()
            }
        }
    }

    private fun deleteDraft(doc: OpenDocument) {
        lifecycleScope.launch(Dispatchers.IO) {
            DraftManager.delete(this@MainActivity, doc.draftId)
        }
    }

    // ---------------- 崩溃恢复 ----------------

    /** 启动后的异步检查：崩溃日志优先，没有崩溃提示再查草稿 */
    private fun onStartupChecks() {
        if (isFinishing || isDestroyed) return
        if (!checkCrashesOnStartup()) checkDraftsOnStartup()
    }

    /** @return true 表示弹出了崩溃提示（草稿检查交给弹窗关闭回调） */
    private fun checkCrashesOnStartup(): Boolean {
        val files = CrashLogger.list(this).filter { it.lastModified() > prefs.lastCrashSeenAt }
        if (files.isEmpty()) return false

        val latest = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            .format(Date(files.first().lastModified()))
        prefs.lastCrashSeenAt = System.currentTimeMillis()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_title)
            .setMessage(getString(R.string.crash_message, files.size, latest))
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.crash_copy) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PlainPad crash log", CrashLogger.readAll(this)))
                showTip(getString(R.string.crash_copied))
            }
            .setNegativeButton(R.string.crash_clear) { _, _ ->
                CrashLogger.clear(this)
                showTip(getString(R.string.crash_cleared))
            }
            .setOnDismissListener { checkDraftsOnStartup() }
            .show()
        return true
    }

    private fun checkDraftsOnStartup() {
        if (isFinishing || isDestroyed) return
        val drafts = DraftManager.listAll(this)
        if (drafts.isEmpty()) return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.draft_recovery_title)
            .setMessage(getString(R.string.draft_recovery_message, drafts.size))
            .setPositiveButton(R.string.draft_recovery_restore) { _, _ ->
                restoreDrafts(drafts)
            }
            .setNegativeButton(R.string.draft_recovery_discard) { _, _ ->
                DraftManager.clearAll(this)
            }
            .setCancelable(false)
            .show()
    }

    private fun restoreDrafts(drafts: List<DraftInfo>) {
        if (drafts.isEmpty()) return
        saveCurrentToDoc()
        cancelDraftSave()

        var restored = 0
        var lastRestoredIndex = -1

        for (draft in drafts) {
            val loaded = DraftManager.load(this, draft.draftId) ?: continue
            val (info, text) = loaded

            val existingIdx = documents.indexOfFirst { it.draftId == info.draftId }
            if (existingIdx >= 0) {
                val doc = documents[existingIdx]
                doc.text = text
                doc.selStart = info.selStart
                doc.selEnd = info.selEnd
                doc.scrollY = info.scrollY
                doc.hasBom = info.hasBom
                doc.bookmarks = info.bookmarks
                doc.isDirty = true
                if (existingIdx == currentIndex) lastRestoredIndex = existingIdx
            } else {
                val doc = OpenDocument(
                    uri = info.uri?.let { Uri.parse(it) },
                    displayName = info.displayName,
                    encoding = info.encoding,
                    text = text,
                    selStart = info.selStart,
                    selEnd = info.selEnd,
                    scrollY = info.scrollY,
                    isReadOnly = info.isReadOnly,
                    isDirty = true,
                    hasBom = info.hasBom,
                    bookmarks = info.bookmarks,
                    draftId = info.draftId
                )
                documents.add(doc)
                lastRestoredIndex = documents.size - 1
            }
            restored++
        }

        if (restored == 0) {
            DraftManager.clearAll(this)
            showTip(getString(R.string.draft_recovery_nothing))
            return
        }

        if (currentIndex == -1 && documents.isNotEmpty()) currentIndex = 0
        if (lastRestoredIndex >= 0) currentIndex = lastRestoredIndex

        refreshTabBar()
        loadDocIntoEditor(documents[currentIndex])
        refreshCurrentView()
        DraftManager.clearAll(this)
        showTip(getString(R.string.draft_recovery_restored, restored))
    }

    private fun showDraftsDialog() {
        val drafts = DraftManager.listAll(this)
        if (drafts.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.menu_drafts)
                .setMessage("暂无草稿。\n\n编辑未保存的内容时会自动备份，崩溃后可在这里恢复。")
                .setPositiveButton(R.string.close, null)
                .show()
            return
        }

        val format = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val labels = drafts.map { d ->
            "${d.displayName}\n${format.format(Date(d.savedAt))}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_drafts)
            .setItems(labels) { _, which ->
                restoreDraft(drafts[which])
            }
            .setNeutralButton(R.string.dev_clear_drafts) { _, _ ->
                DraftManager.clearAll(this)
                showTip(getString(R.string.dev_action_done))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun restoreDraft(draft: DraftInfo) {
        val loaded = DraftManager.load(this, draft.draftId) ?: run {
            showTip(getString(R.string.draft_recovery_nothing))
            return
        }
        val (info, text) = loaded
        saveCurrentToDoc()

        val existingIdx = documents.indexOfFirst { it.draftId == info.draftId }
        if (existingIdx >= 0) {
            val doc = documents[existingIdx]
            doc.text = text
            doc.selStart = info.selStart.coerceIn(0, text.length)
            doc.selEnd = info.selEnd.coerceIn(0, text.length)
            doc.scrollY = info.scrollY
            doc.hasBom = info.hasBom
            doc.bookmarks = info.bookmarks
            doc.isDirty = true
            if (existingIdx == currentIndex) loadDocIntoEditor(doc)
        } else {
            val doc = OpenDocument(
                uri = info.uri?.let { Uri.parse(it) },
                displayName = info.displayName,
                encoding = info.encoding,
                text = text,
                selStart = info.selStart.coerceIn(0, text.length),
                selEnd = info.selEnd.coerceIn(0, text.length),
                scrollY = info.scrollY,
                isReadOnly = info.isReadOnly,
                isDirty = true,
                hasBom = info.hasBom,
                bookmarks = info.bookmarks,
                draftId = info.draftId
            )
            documents.add(doc)
            currentIndex = documents.size - 1
            loadDocIntoEditor(doc)
        }

        DraftManager.delete(this, info.draftId)
        refreshTabBar()
        refreshCurrentView()
        showTip(getString(R.string.draft_recovery_restored, 1))
    }

    // ---------------- 文档管理 ----------------

    private fun currentDoc(): OpenDocument? = documents.getOrNull(currentIndex)

    private fun getEditorContent(): String = binding.editor.text?.toString().orEmpty()

    private fun newTab() {
        if (prefs.plusReuseEmpty) {
            val current = currentDoc()
            val alreadyOnEmpty =
                current != null && current.uri == null && !current.isDirty && current.text.isEmpty()
            if (!alreadyOnEmpty) {
                val emptyIdx = documents.indexOfFirst { it.uri == null && !it.isDirty && it.text.isEmpty() }
                if (emptyIdx >= 0) {
                    switchToTab(emptyIdx)
                    return
                }
            }
        }
        newTabInternal(isFirst = false)
    }

    private fun newTabInternal(isFirst: Boolean) {
        untitledCounter++
        val name = if (isFirst && documents.isEmpty()) getString(R.string.untitled)
        else getString(R.string.untitled_n, untitledCounter)
        val doc = OpenDocument(displayName = name)

        val prevDoc = currentDoc()
        saveCurrentToDoc()
        if (prevDoc != null) saveDraftNow(prevDoc)

        documents.add(doc)
        currentIndex = documents.size - 1
        loadDocIntoEditor(doc)
        refreshTabBar()
        refreshCurrentView()
    }

    private fun switchToTab(index: Int) {
        if (index == currentIndex || index !in documents.indices) return
        statsDialog?.dismiss()
        statsDialog = null
        // 查找栏里的匹配结果属于旧文档，切标签时直接收起
        if (::findBarController.isInitialized && findBarController.isOpen) {
            findBarController.close()
        }

        if (prefs.autoSaveEnabled && prefs.autoSaveOnTabSwitch) autoSaveCurrent()
        cancelEditAutoSave()
        cancelDraftSave()
        cancelSpecialCharRefresh()
        cancelStatusUpdate()

        val prevDoc = currentDoc()
        saveCurrentToDoc()
        if (prevDoc != null) saveDraftNow(prevDoc)

        currentIndex = index
        loadDocIntoEditor(documents[index])
        refreshTabBar()
        refreshCurrentView()
    }

    private fun requestCloseTab(index: Int) {
        if (index !in documents.indices) return
        val doc = documents[index]
        if (index == currentIndex) saveCurrentToDoc()
        if (!doc.isDirty) {
            closeTabInternal(index)
            return
        }
        EditorDialogs.showUnsaved(
            this,
            fileName = doc.displayName,
            onSave = {
                if (index != currentIndex) switchToTab(index)
                pendingAction = { val idx = documents.indexOf(doc); if (idx >= 0) closeTabInternal(idx) }
                saveCurrent()
            },
            onDiscard = { val idx = documents.indexOf(doc); if (idx >= 0) closeTabInternal(idx) }
        )
    }

    private fun closeTabInternal(index: Int) {
        if (index !in documents.indices) return
        val doc = documents[index]
        deleteDraft(doc)
        // 按需读取的文档要释放文件句柄，否则标签关掉后文件还被占着
        doc.chunkedSource?.let { runCatching { it.close() } }
        doc.chunkedSource = null
        doc.password?.fill('\u0000')
        doc.password = null
        if (index == currentIndex) cancelDraftSave()

        documents.removeAt(index)
        if (documents.isEmpty()) {
            newTabInternal(isFirst = true)
            return
        }
        if (currentIndex > index) currentIndex--
        else if (currentIndex == index) currentIndex = currentIndex.coerceAtMost(documents.size - 1)
        loadDocIntoEditor(documents[currentIndex])
        refreshTabBar()
        refreshCurrentView()
    }

    private fun saveCurrentToDoc() {
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || isLargeFileMode) {
            // 只读/大文件没有正文可回写，但阅读位置要记住
            doc.scrollY = readingScrollY()
            return
        }
        doc.text = binding.editor.text?.toString().orEmpty()
        doc.selStart = binding.editor.selectionStart.coerceAtLeast(0)
        doc.selEnd = binding.editor.selectionEnd.coerceAtLeast(0)
        doc.scrollY = binding.editor.scrollY
    }

    /** 保存当前阅读位置（沉浸阅读翻页、暂停、切换标签都会用到） */
    private fun persistReadingPosition() {
        val doc = currentDoc() ?: return
        doc.scrollY = readingScrollY()
    }

    private fun readingScrollY(): Int =
        if (isLargeFileMode) binding.largeTextView.getCurrentScrollY()
        else binding.editor.scrollY

    private fun loadDocIntoEditor(doc: OpenDocument) {
        val chunkedForDiag = doc.chunkedSource
        DevDiag.resetDocument(
            name = doc.displayName.ifEmpty { getString(R.string.untitled) },
            bytes = chunkedForDiag?.byteLength ?: 0L,
            chars = chunkedForDiag?.charCount ?: doc.text.length,
            lines = chunkedForDiag?.lineCount
                ?: if (doc.text.isEmpty()) 0 else doc.text.count { it == '\n' } + 1,
            chunked = chunkedForDiag != null,
            indexEntries = chunkedForDiag?.indexEntryCount ?: 0,
            indexMs = chunkedForDiag?.indexBuildMs ?: 0L
        )

        val isLargeLen = doc.text.length > LARGE_FILE_THRESHOLD

        var maxLineLength = 0
        // 扫描全文，不能只看前 100KB；否则后面才出现的长行会绕过保护。
        var lineStart = 0
        while (lineStart < doc.text.length) {
            val newline = doc.text.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) doc.text.length else newline
            val length = lineEnd - lineStart
            if (length > maxLineLength) maxLineLength = length
            if (maxLineLength > 50_000) break
            if (newline < 0) break
            lineStart = newline + 1
        }

        val isLarge = doc.chunkedSource != null || isLargeLen || maxLineLength > 50_000
        isLargeFileMode = isLarge

        applyWrap(if (isLarge) false else prefs.wrap)
        val tf = FontHelper.getTypeface(this, prefs)
        val textColor = binding.editor.currentTextColor

        if (isLarge) {
            binding.editor.setText("")
            binding.editor.visibility = View.GONE
            binding.largeTextView.visibility = View.VISIBLE

            val textSizePx = prefs.fontSize * resources.displayMetrics.scaledDensity
            binding.largeTextView.setTextAppearance(tf, textSizePx, textColor)
            largeFontSp = prefs.fontSize.toFloat()

            val theme = EditorThemes.byId(prefs.editorThemeId)
            binding.largeTextView.setBackgroundColor(
                theme.bg ?: resolveThemeColor(com.google.android.material.R.attr.colorSurface)
            )

            binding.largeTextView.onReady = { hideLoading(); applyEinkAppearance() }

            val chunked = chunkedForDiag
            if (chunked != null) {
                binding.largeTextView.setChunkedSource(chunked)
            } else {
                binding.largeTextView.setText(doc.text)
            }
            binding.largeTextView.scrollToY(doc.scrollY)
            binding.fastScrollBar.attachLargeTextView(binding.largeTextView)

            binding.tvLineNumbers.visibility = View.GONE
            binding.editor.setBookmarkedLines(emptySet())
            statusBarController.updateStatus()
            statusBarController.updateEncodingLabel()
            showTip(getString(R.string.large_file_long_line_read_only))
        } else {
            binding.largeTextView.visibility = View.GONE
            binding.editor.visibility = View.VISIBLE
            binding.fastScrollBar.attach(binding.editor)

            suppressWatcher = true
            binding.editor.setTextPreservingZalgo(doc.text)
            binding.editor.isReadOnlyMode = doc.isReadOnly || doc.isLocked
            binding.editor.showSoftInputOnFocus = !(doc.isReadOnly || doc.isLocked)

            val s = doc.selStart.coerceIn(0, doc.text.length)
            val e = doc.selEnd.coerceIn(0, doc.text.length)
            binding.editor.setSelection(s, e)
            suppressWatcher = false

            undoManager.reset(doc.text)

            if (doc.text.length > 1_000_000) {
                binding.tvLineNumbers.visibility = View.GONE
                showTip(getString(R.string.large_file_line_numbers_disabled))
            } else {
                binding.tvLineNumbers.visibility =
                    if (prefs.showLineNumbers && !immersiveController.isImmersive)
                        View.VISIBLE else View.GONE
            }

            binding.editor.post {
                binding.editor.scrollTo(0, doc.scrollY)
                if (binding.tvLineNumbers.visibility == View.VISIBLE) {
                    binding.tvLineNumbers.invalidate()
                }
                refreshBookmarkMarkers()
            }
            SpecialCharRenderer.apply(binding.editor, prefs.showSpecialChars)
            EditorStyler.applyFont(binding, prefs)
            triggerStatusUpdate()
            hideLoading()
            applyEinkAppearance()
        }
    }

    private fun refreshTabBar() {
        TabBarRenderer.render(
            context = this, binding = binding, documents = documents, currentIndex = currentIndex,
            onTabClick = { switchToTab(it) },
            onTabClose = { requestCloseTab(it) },
            onAddClick = { newTab() }
        )
        // 标签是运行时创建的，墨水屏下需要补一次去圆角/去阴影
        if (prefs.einkMode) EinkStyler.apply(binding.root)
    }

    private fun refreshCurrentView() {
        updateEncodingLabel()
        updateEolLabel()
        if (!isLargeFileMode) {
            triggerStatusUpdate()
        } else {
            updateStatus()
        }
    }

    // ---------------- 启动 / 恢复 ----------------

    private fun initializeFromStartupMode() {
        when (prefs.startupMode) {
            0 -> {
                val saved = prefs.loadTabs()
                if (saved.isNotEmpty()) {
                    documents.clear()
                    documents.addAll(saved)
                    currentIndex = 0
                    loadDocIntoEditor(documents[0])
                    loadMissingTextsAsync()
                } else {
                    newTabInternal(isFirst = true)
                }
            }
            1 -> {
                prefs.clearSavedTabs()
                newTabInternal(isFirst = true)
            }
            2 -> {
                newTabInternal(isFirst = true)
                val saved = prefs.loadTabs()
                for (d in saved) documents.add(d)
                if (documents.isNotEmpty()) {
                    val newIdx = documents.indexOfFirst { it.uri == null && !it.isDirty && it.text.isEmpty() }
                    if (newIdx >= 0 && newIdx != documents.size - 1) {
                        val nd = documents.removeAt(newIdx)
                        documents.add(nd)
                    }
                    currentIndex = documents.size - 1
                    loadDocIntoEditor(documents[currentIndex])
                }
                loadMissingTextsAsync()
            }
        }
    }

    private fun loadMissingTextsAsync() {
        documents.forEachIndexed { index, doc ->
            // 加密文档不能在没有密钥的情况下重新读盘
            if (doc.encrypted) return@forEachIndexed
            if (doc.text.isEmpty() && doc.uri != null && !doc.isDirty) {
                lifecycleScope.launch {
                    try {
                        val uri = doc.uri!!
                        // 之前走按需读取的文档：重建/重启后重新打开数据源，不能退回整读
                        if (doc.wasChunked) {
                            val encoding = doc.encoding.ifEmpty { "UTF-8" }
                            val source = withContext(Dispatchers.IO) {
                                EditorFileIO.openChunkedSource(contentResolver, uri, encoding)
                            }
                            if (source != null) {
                                doc.chunkedSource = source
                                doc.text = ""
                                doc.encoding = source.encoding
                                doc.isReadOnly = true
                                doc.hasBom = source.utf8Bom
                                if (index == currentIndex) loadDocIntoEditor(doc)
                                refreshTabBar()
                                return@launch
                            }
                            DevDiag.event(
                                "chunked restore failed for \"${doc.displayName}\" " +
                                        "encoding=$encoding, fallback to whole read"
                            )
                        }

                        val result = withContext(Dispatchers.IO) {
                            EditorFileIO.load(contentResolver, uri)
                        }
                        doc.text = result.text
                        doc.encoding = result.encoding
                        doc.isReadOnly = result.isTruncated
                        doc.hasBom = result.hasBom
                        if (index == currentIndex) loadDocIntoEditor(doc)
                        refreshTabBar()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private fun restoreState(state: Bundle) {
        val restored = InstanceStateStore.restore(state)
        documents.clear()
        documents.addAll(restored.documents)
        if (documents.isEmpty()) return
        currentIndex = restored.currentIndex.coerceIn(0, documents.size - 1)
        untitledCounter = restored.untitledCounter
        loadDocIntoEditor(documents[currentIndex])
    }

    // ---------------- 打开 / 保存 ----------------

    private fun promptEncryptedOpen(uri: Uri, name: String) {
        PasswordDialog.show(
            activity = this,
            title = getString(R.string.crypto_enter_password),
            subtitle = getString(R.string.crypto_enter_password_hint),
            requireConfirm = false
        ) { password ->
            openEncryptedWithPassword(uri, name, password)
        }
    }

    private fun openEncryptedWithPassword(uri: Uri, name: String, password: CharArray) {
        lifecycleScope.launch {
            try {
                showLoading(R.string.loading_decrypt)
                val result = withContext(Dispatchers.IO) {
                    EditorFileIO.loadEncrypted(contentResolver, uri, password)
                }
                val doc = OpenDocument(
                    uri = uri,
                    displayName = name,
                    encoding = result.encoding,
                    text = result.text,
                    isReadOnly = false,
                    hasBom = result.hasBom,
                    encrypted = true,
                    password = password
                )
                saveCurrentToDoc()
                documents.add(doc)
                currentIndex = documents.size - 1
                loadDocIntoEditor(doc)
                refreshTabBar()
                refreshCurrentView()
                prefs.addRecentFile(uri, name)
                hideLoading()
            } catch (_: CryptoText.WrongPasswordException) {
                hideLoading()
                showTip(getString(R.string.crypto_wrong_password))
                promptEncryptedOpen(uri, name)
            } catch (e: Exception) {
                hideLoading()
                showTip(getString(R.string.err_open, FriendlyError.message(this@MainActivity, e)))
            }
        }
    }

    private fun openDocumentIntoNewTab(uri: Uri) {
        val existing = documents.indexOfFirst { it.uri == uri }
        if (existing >= 0) {
            switchToTab(existing)
            return
        }
        lifecycleScope.launch {
            try {
                showLoading()
                val name = EditorFileIO.queryName(contentResolver, uri, getString(R.string.untitled))

                // PlainPad 加密文件必须先输入密钥，不能按普通文本读
                val encrypted = withContext(Dispatchers.IO) {
                    EditorFileIO.isEncrypted(contentResolver, uri)
                }
                if (encrypted) {
                    hideLoading()
                    promptEncryptedOpen(uri, name)
                    return@launch
                }

                // 二进制文件不做文本编辑，交给只读预览页
                val binary = withContext(Dispatchers.IO) {
                    EditorFileIO.isBinary(contentResolver, uri)
                }
                if (binary) {
                    hideLoading()
                    prefs.addRecentFile(uri, name)
                    showTip("检测到二进制文件，已打开只读预览")
                    BinaryViewerActivity.start(this@MainActivity, uri, name)
                    return@launch
                }

                // 大文件先试「按需读取」：整个文件不进内存，只建稀疏行索引
                val size = withContext(Dispatchers.IO) {
                    EditorFileIO.querySize(contentResolver, uri)
                }
                val threshold = if (DevDiag.forceChunkedThreshold) 1L * 1024 * 1024
                else CHUNKED_THRESHOLD_BYTES
                DevDiag.event(
                    "open \"$name\" size=$size threshold=$threshold " +
                            "forced=${DevDiag.forceChunkedThreshold}"
                )
                if (size > threshold) {
                    showLoading(R.string.loading_large_file)
                    // 大文件先探测编码，再决定按哪种 Charset 建行索引
                    val detected = withContext(Dispatchers.IO) {
                        EditorFileIO.detectEncoding(contentResolver, uri)
                    }
                    DevDiag.event("detected encoding=$detected")
                    val source = withContext(Dispatchers.IO) {
                        EditorFileIO.openChunkedSource(contentResolver, uri, detected)
                    }
                    if (source != null) {
                        val doc = OpenDocument(
                            uri = uri,
                            displayName = name,
                            encoding = source.encoding,
                            text = "",
                            isReadOnly = true,
                            hasBom = source.utf8Bom,
                            chunkedSource = source,
                            wasChunked = true
                        )
                        saveCurrentToDoc()
                        documents.add(doc)
                        currentIndex = documents.size - 1
                        loadDocIntoEditor(doc)
                        refreshTabBar()
                        refreshCurrentView()
                        prefs.addRecentFile(uri, name)
                        showTip(getString(R.string.large_file_chunked_readonly))
                        return@launch
                    }
                }

                val result = withContext(Dispatchers.IO) { EditorFileIO.load(contentResolver, uri) }
                DevDiag.event(
                    "load in-memory encoding=${result.encoding} " +
                            "chars=${result.text.length} truncated=${result.isTruncated}"
                )
                val doc = OpenDocument(
                    uri = uri,
                    displayName = name,
                    encoding = result.encoding,
                    text = result.text,
                    isReadOnly = result.isTruncated,
                    hasBom = result.hasBom
                )
                saveCurrentToDoc()
                documents.add(doc)
                currentIndex = documents.size - 1
                loadDocIntoEditor(doc)
                refreshTabBar()
                refreshCurrentView()
                prefs.addRecentFile(uri, name)
                if (result.isTruncated) showTip(getString(R.string.file_truncated_20mb))
            } catch (e: Exception) {
                hideLoading()
                showTip(getString(R.string.err_open, FriendlyError.message(this@MainActivity, e)))
            }
        }
    }

    private fun saveCurrent() {
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || isLargeFileMode) {
            showTip(getString(R.string.cannot_save_large_file))
            return
        }
        if (doc.uri == null) chooseEncodingThenSaveAs()
        else {
            pendingEncoding = doc.encoding
            saveCurrentToUri(doc.uri!!)
        }
    }

    private fun chooseEncodingThenSaveAs() {
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || isLargeFileMode) return
        EditorDialogs.showEncoding(this, doc.encoding) { enc ->
            pendingEncoding = enc
            saveAsLauncher.launch(doc.displayName.ifEmpty { getString(R.string.default_file_name) })
        }
    }

    private fun saveCurrentToUri(uri: Uri) {
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || isLargeFileMode) return
        val content = binding.editor.text?.toString().orEmpty()
        val encoding = pendingEncoding ?: doc.encoding
        val withBom = prefs.utf8Bom || doc.hasBom

        if (doc.encrypted) {
            val password = doc.password
            if (password == null) {
                promptSavePassword(doc, uri)
                return
            }
            saveEncryptedToUri(doc, uri, content, encoding, withBom, password)
            return
        }

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    EditorFileIO.save(contentResolver, uri, content, encoding, withBom)
                }
                doc.uri = uri
                doc.displayName = EditorFileIO.queryName(contentResolver, uri, getString(R.string.untitled))
                doc.encoding = encoding
                doc.text = content
                doc.hasBom = withBom
                doc.isDirty = false
                prefs.lastSaveTime = System.currentTimeMillis()
                deleteDraft(doc)
                updateEncodingLabel()
                refreshTabBar()
                showTip(getString(R.string.saved))
                prefs.addRecentFile(uri, doc.displayName)
                pendingAction?.also { pendingAction = null }?.invoke()
            } catch (e: Exception) {
                pendingAction = null
                showTip(getString(R.string.err_save, FriendlyError.message(this@MainActivity, e)))
            } finally {
                pendingEncoding = null
            }
        }
    }

    private fun saveEncryptedToUri(
        doc: OpenDocument,
        uri: Uri,
        content: String,
        encoding: String,
        withBom: Boolean,
        password: CharArray
    ) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    EditorFileIO.saveEncrypted(
                        contentResolver, uri, content, encoding, withBom, password
                    )
                }
                doc.uri = uri
                doc.displayName = EditorFileIO.queryName(contentResolver, uri, getString(R.string.untitled))
                doc.encoding = encoding
                doc.text = content
                doc.hasBom = withBom
                doc.isDirty = false
                doc.encrypted = true
                doc.password = password
                prefs.lastSaveTime = System.currentTimeMillis()
                deleteDraft(doc)
                updateEncodingLabel()
                refreshTabBar()
                showTip(getString(R.string.saved))
                prefs.addRecentFile(uri, doc.displayName)
                pendingAction?.also { pendingAction = null }?.invoke()
            } catch (e: Exception) {
                pendingAction = null
                showTip(getString(R.string.err_save, FriendlyError.message(this@MainActivity, e)))
            } finally {
                pendingEncoding = null
            }
        }
    }

    private fun promptSavePassword(doc: OpenDocument, uri: Uri) {
        PasswordDialog.show(
            activity = this,
            title = getString(R.string.crypto_enter_password),
            subtitle = getString(R.string.crypto_enter_password_hint),
            requireConfirm = false
        ) { password ->
            doc.password = password
            saveCurrentToUri(uri)
        }
    }

    /** 加密当前文件；已加密时改为移除加密 */
    private fun toggleFileEncryption() {
        val doc = currentDoc() ?: return
        val uri = doc.uri
        if (uri == null) {
            showTip(getString(R.string.crypto_no_file))
            return
        }
        if (doc.isReadOnly || isLargeFileMode) {
            showTip(getString(R.string.cannot_save_large_file))
            return
        }
        if (doc.encrypted) removeFileEncryption(doc, uri) else encryptCurrentFile(doc, uri)
    }

    private fun encryptCurrentFile(doc: OpenDocument, uri: Uri) {
        val content = binding.editor.text?.toString().orEmpty()
        val encoding = doc.encoding
        val withBom = prefs.utf8Bom || doc.hasBom

        PasswordDialog.show(
            activity = this,
            title = getString(R.string.crypto_set_password),
            subtitle = getString(R.string.crypto_set_password_hint),
            requireConfirm = true
        ) { password ->
            lifecycleScope.launch {
                try {
                    showLoading(R.string.loading_saving)
                    withContext(Dispatchers.IO) {
                        EditorFileIO.saveEncrypted(
                            contentResolver, uri, content, encoding, withBom, password
                        )
                    }
                    doc.encrypted = true
                    doc.password = password
                    doc.text = content
                    doc.hasBom = withBom
                    doc.isDirty = false
                    doc.encoding = encoding
                    prefs.lastSaveTime = System.currentTimeMillis()
                    deleteDraft(doc)
                    updateEncodingLabel()
                    refreshTabBar()
                    hideLoading()
                    showTip(getString(R.string.crypto_encrypt_success))
                } catch (e: Exception) {
                    hideLoading()
                    showTip(getString(R.string.err_save, FriendlyError.message(this@MainActivity, e)))
                }
            }
        }
    }

    private fun removeFileEncryption(doc: OpenDocument, uri: Uri) {
        val savePlain = {
            val content = binding.editor.text?.toString().orEmpty()
            val encoding = doc.encoding
            val withBom = prefs.utf8Bom || doc.hasBom
            lifecycleScope.launch {
                try {
                    showLoading(R.string.loading_saving)
                    withContext(Dispatchers.IO) {
                        EditorFileIO.save(contentResolver, uri, content, encoding, withBom)
                    }
                    doc.encrypted = false
                    doc.password = null
                    doc.text = content
                    doc.hasBom = withBom
                    doc.isDirty = false
                    prefs.lastSaveTime = System.currentTimeMillis()
                    deleteDraft(doc)
                    updateEncodingLabel()
                    refreshTabBar()
                    hideLoading()
                    showTip(getString(R.string.crypto_decrypt_success))
                } catch (e: Exception) {
                    hideLoading()
                    showTip(getString(R.string.err_save, FriendlyError.message(this@MainActivity, e)))
                }
            }
        }

        val password = doc.password
        if (password != null) {
            savePlain()
        } else {
            PasswordDialog.show(
                activity = this,
                title = getString(R.string.crypto_enter_password),
                subtitle = getString(R.string.crypto_enter_password_hint),
                requireConfirm = false
            ) { pwd ->
                lifecycleScope.launch {
                    try {
                        showLoading(R.string.loading_decrypt)
                        withContext(Dispatchers.IO) {
                            EditorFileIO.loadEncrypted(contentResolver, uri, pwd)
                        }
                        hideLoading()
                        doc.password = pwd
                        savePlain()
                    } catch (_: CryptoText.WrongPasswordException) {
                        hideLoading()
                        showTip(getString(R.string.crypto_wrong_password))
                        removeFileEncryption(doc, uri)
                    } catch (e: Exception) {
                        hideLoading()
                        showTip(getString(R.string.err_open, FriendlyError.message(this@MainActivity, e)))
                    }
                }
            }
        }
    }

    private fun saveAll() {
        saveCurrentToDoc()
        val targets = documents.filter {
            it.uri != null && it.isDirty && !it.isReadOnly && !it.encrypted
        }
        if (targets.isEmpty()) {
            showTip(getString(R.string.save_all_nothing))
            return
        }
        lifecycleScope.launch {
            var success = 0
            var failed = 0
            for (doc in targets) {
                try {
                    val withBom = prefs.utf8Bom || doc.hasBom
                    withContext(Dispatchers.IO) {
                        EditorFileIO.save(contentResolver, doc.uri!!, doc.text, doc.encoding, withBom)
                    }
                    doc.hasBom = withBom
                    doc.isDirty = false
                    DraftManager.delete(this@MainActivity, doc.draftId)
                    success++
                } catch (_: Exception) { failed++ }
            }
            if (success > 0) prefs.lastSaveTime = System.currentTimeMillis()
            refreshTabBar()
            if (failed == 0) showTip(getString(R.string.save_all_success, success))
            else showTip(getString(R.string.save_all_partial, success, failed))
        }
    }

    // ---------------- 以指定编码重新打开 ----------------

    private fun showReopenEncoding() {
        val doc = currentDoc() ?: return
        val uri = doc.uri
        if (uri == null) {
            showTip(getString(R.string.reopen_no_file))
            return
        }
        EditorDialogs.showEncoding(this, doc.encoding) { enc ->
            if (doc.isDirty) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.reopen_discard_title)
                    .setMessage(R.string.reopen_discard_message)
                    .setPositiveButton(R.string.ok) { _, _ -> reopenWithEncoding(doc, uri, enc) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            } else {
                reopenWithEncoding(doc, uri, enc)
            }
        }
    }

    private fun reopenWithEncoding(doc: OpenDocument, uri: Uri, encoding: String) {
        lifecycleScope.launch {
            try {
                showLoading(R.string.loading_file)
                val size = withContext(Dispatchers.IO) {
                    EditorFileIO.querySize(contentResolver, uri)
                }
                val threshold = if (DevDiag.forceChunkedThreshold) 1L * 1024 * 1024
                else CHUNKED_THRESHOLD_BYTES

                // 大文件 + ASCII 兼容编码：保持按需读取，不退回 20MB 整读上限
                if (size > threshold && TextCodec.supportsChunked(encoding)) {
                    val source = withContext(Dispatchers.IO) {
                        EditorFileIO.openChunkedSource(contentResolver, uri, encoding)
                    }
                    if (source != null) {
                        doc.chunkedSource?.let { runCatching { it.close() } }
                        doc.chunkedSource = source
                        doc.wasChunked = true
                        doc.text = ""
                        doc.encoding = encoding
                        doc.isReadOnly = true
                        doc.hasBom = source.utf8Bom
                        doc.isDirty = false
                        doc.selStart = 0
                        doc.selEnd = 0
                        doc.scrollY = 0
                        if (doc === currentDoc()) loadDocIntoEditor(doc)
                        refreshTabBar()
                        refreshCurrentView()
                        hideLoading()
                        showTip(getString(R.string.reopen_done, encoding))
                        return@launch
                    }
                    DevDiag.event(
                        "chunked reopen failed encoding=$encoding, fallback to whole read"
                    )
                }

                val result = withContext(Dispatchers.IO) {
                    EditorFileIO.loadWithEncoding(contentResolver, uri, encoding)
                }
                // 成功退回整读后再释放旧数据源，失败时保持原文档不动
                doc.chunkedSource?.let { runCatching { it.close() } }
                doc.chunkedSource = null
                doc.wasChunked = false
                doc.text = result.text
                doc.encoding = encoding
                doc.isReadOnly = result.isTruncated
                doc.hasBom = result.hasBom
                doc.isDirty = false
                doc.selStart = 0
                doc.selEnd = 0
                doc.scrollY = 0
                if (doc === currentDoc()) {
                    loadDocIntoEditor(doc)
                }
                refreshTabBar()
                refreshCurrentView()
                hideLoading()
                if (result.isTruncated) {
                    showTip(getString(R.string.file_truncated_20mb))
                } else {
                    showTip(getString(R.string.reopen_done, encoding))
                }
            } catch (e: Exception) {
                hideLoading()
                showTip(getString(R.string.err_open, FriendlyError.message(this@MainActivity, e)))
            }
        }
    }

    // ---------------- 菜单 ----------------

    private fun showSaveMenu() {
        val t = prefs.lastSaveTime
        val header = if (t > 0) {
            getString(
                R.string.auto_save_last_time,
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
            )
        } else {
            getString(R.string.auto_save_never)
        }
        showCustomMenu(
            binding.btnSave,
            listOf(
                getString(R.string.menu_save_all) to { saveAll() },
                getString(R.string.menu_save_current) to { saveCurrent() },
                getString(R.string.menu_save_as) to { chooseEncodingThenSaveAs() }
            ),
            header
        )
    }

    private fun showMoreMenu() {
        val hidden = prefs.hiddenMoreMenuItems
        val actions: Map<String, () -> Unit> = mapOf(
            "new" to { newTab() },
            "open" to {
                openLauncher.launch(arrayOf("text/plain", "text/*", "application/octet-stream"))
            },
            "open_folder" to {
                folderLauncher.launch(Intent(this, FolderBrowserActivity::class.java))
            },
            "reopen_encoding" to { showReopenEncoding() },
            "recent" to { showRecent() },
            "close_tab" to { requestCloseTab(currentIndex) },
            "goto_line" to { showGotoLine() },
            "tools" to { showToolsMenu() },
            "bookmarks" to { showBookmarks() },
            "drafts" to { showDraftsDialog() },
            "encrypt" to { toggleFileEncryption() },
            "remove_encryption" to { toggleFileEncryption() },
            "immersive" to { applyImmersive(true) },
            "default_apps" to { openDefaultAppsSettings() },
            "typewriter" to {
                prefs.typewriterSound = !prefs.typewriterSound
                showTip(
                    getString(
                        if (prefs.typewriterSound) R.string.typewriter_enabled
                        else R.string.typewriter_disabled
                    )
                )
            },
            "check_update" to { UpdateChecker.check(this, prefs, manual = true) },
            "versions" to {
                VersionDownloadDialog.showVersionCenter(this, BuildConfig.VERSION_NAME)
            },
            "auto_update" to {
                prefs.autoCheckUpdates = !prefs.autoCheckUpdates
                showTip(
                    getString(
                        if (prefs.autoCheckUpdates) R.string.auto_update_enabled
                        else R.string.auto_update_disabled
                    )
                )
            },
            "help" to { startActivity(Intent(this, HelpActivity::class.java)) },
            "about" to { startActivity(Intent(this, AboutActivity::class.java)) }
        )

        val docEncrypted = currentDoc()?.encrypted == true
        val items = MoreMenuCatalog.ALL
            .filter {
                it.key !in hidden && when (it.key) {
                    "encrypt" -> !docEncrypted
                    "remove_encryption" -> docEncrypted
                    else -> true
                }
            }
            .mapNotNull { item ->
                actions[item.key]?.let { action -> getString(item.titleRes) to action }
            }
            .toMutableList()

        // 全部隐藏时至少保留帮助与关于，避免弹出一个空菜单
        if (items.isEmpty()) {
            items += getString(R.string.menu_help) to {
                startActivity(Intent(this, HelpActivity::class.java))
            }
            items += getString(R.string.menu_about) to {
                startActivity(Intent(this, AboutActivity::class.java))
            }
        }

        showCustomMenu(binding.btnMore, items)
    }

    private fun showCustomMenu(
        anchor: View,
        items: List<Pair<String, () -> Unit>>,
        header: String? = null
    ) {
        val popup = ListPopupWindow(this)
        popup.anchorView = anchor
        popup.isModal = true
        val density = resources.displayMetrics.density
        popup.width = (220 * density).toInt()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            setColor(resolveThemeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh))
            setStroke(
                (1 * density).toInt(),
                resolveThemeColor(com.google.android.material.R.attr.colorOutlineVariant)
            )
        }
        popup.setBackgroundDrawable(
            InsetDrawable(
                bg,
                (4 * density).toInt(),
                (4 * density).toInt(),
                (4 * density).toInt(),
                (4 * density).toInt()
            )
        )
        val hasHeader = header != null
        popup.setAdapter(object : BaseAdapter() {
            override fun getCount() = items.size + if (hasHeader) 1 else 0
            override fun getItem(position: Int) = position
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                // 顶部信息行：不可点击，只用于展示
                if (hasHeader && position == 0) {
                    return TextView(this@MainActivity).apply {
                        text = header
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(
                            resolveThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
                        )
                        setPadding(
                            (16 * density).toInt(),
                            (10 * density).toInt(),
                            (16 * density).toInt(),
                            (8 * density).toInt()
                        )
                    }
                }
                val index = if (hasHeader) position - 1 else position
                val b = if (convertView is android.widget.LinearLayout) {
                    DialogChoiceItemBinding.bind(convertView)
                } else {
                    DialogChoiceItemBinding.inflate(layoutInflater, parent, false)
                }
                b.tvOptionText.text = items[index].first
                b.ivCheck.visibility = View.GONE
                return b.root
            }
        })
        popup.setOnItemClickListener { _, _, position, _ ->
            if (hasHeader && position == 0) return@setOnItemClickListener
            val index = if (hasHeader) position - 1 else position
            popup.dismiss()
            items[index].second.invoke()
        }
        popup.show()
    }

    private fun resolveThemeColor(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) androidx.core.content.ContextCompat.getColor(this, tv.resourceId)
            else tv.data
        } else 0xFFEEEEEE.toInt()
    }

    // ---------------- EOL ----------------

    private fun showEolMenu() {
        if (isLargeFileMode || currentDoc()?.isReadOnly == true) {
            showTip(getString(R.string.cannot_convert_eol))
            return
        }
        val items = listOf(
            getString(R.string.convert_to_crlf) to { convertEol("\r\n") },
            getString(R.string.convert_to_lf) to { convertEol("\n") }
        )
        showCustomMenu(binding.tvEol, items)
    }

    private fun convertEol(targetEol: String) {
        if (isLargeFileMode) return
        val doc = currentDoc() ?: return
        if (doc.isReadOnly) {
            showTip(getString(R.string.read_only_cannot_edit))
            return
        }
        val editor = binding.editor
        val text = editor.text.toString()

        if (text.isEmpty()) {
            showTip(getString(R.string.eol_convert_empty))
            return
        }
        if (!text.contains('\n')) {
            showTip(getString(R.string.eol_convert_no_newline))
            return
        }

        val targetLabel = if (targetEol == "\r\n") "CRLF" else "LF"
        if (currentEol == targetLabel) {
            showTip(getString(R.string.already_in_format, targetLabel))
            return
        }

        val newText = EolConverter.convert(text, targetEol)
        if (newText == null) {
            showTip(getString(R.string.already_in_format, targetLabel))
            return
        }

        val selStart = editor.selectionStart
        suppressWatcher = true
        editor.setText(newText)
        suppressWatcher = false

        doc.text = newText
        doc.isDirty = true
        refreshTabBar()
        undoManager.reset(newText)
        scheduleDraftSave()

        val newSel = selStart.coerceIn(0, newText.length)
        editor.setSelection(newSel)

        updateEolLabel()
        triggerStatusUpdate()
        showTip(getString(R.string.converted_to_format, targetLabel))
    }

    // ---------------- 查找 / 替换 / 跳转 / 统计 ----------------

    private fun showFind() {
        findBarController.open(replace = false)
    }

    private fun showReplace() {
        findBarController.open(replace = true)
    }

    private fun showGotoLine() {
        // 按需读取模式没有全文，直接用行号定位
        if (isLargeFileMode && currentDoc()?.chunkedSource != null) {
            val total = binding.largeTextView.getLineCount()
            if (total <= 0) return
            EditorDialogs.showGotoLine(this, total) { lineNo ->
                val contentHeight = binding.largeTextView.getContentHeight()
                binding.largeTextView.scrollToY(((lineNo - 1) * contentHeight / total).coerceAtLeast(0))
            }
            return
        }
        val text = if (isLargeFileMode) currentDoc()?.text else binding.editor.text
        if (text == null) return
        val totalLines = EditorCommands.countLogicalLines(text)
        EditorDialogs.showGotoLine(this, totalLines) { lineNo ->
            val target = EditorCommands.offsetOfLine(text, lineNo)
            if (target < 0) {
                showTip(getString(R.string.goto_line_invalid))
                return@showGotoLine
            }
            if (isLargeFileMode) {
                val approxY = lineNo * (binding.largeTextView.getContentHeight() / totalLines)
                binding.largeTextView.scrollToY(approxY)
            } else {
                binding.editor.requestFocus()
                binding.editor.setSelection(target)
                binding.editor.forceBringCursorIntoView()
            }
        }
    }

    // ---------------- 书签 ----------------

    /** 光标所在视觉行的行首偏移 */
    private fun currentLineStartOffset(): Int? {
        val editor = binding.editor
        val text = editor.text ?: return null
        val cursor = editor.selectionEnd.coerceIn(0, text.length)
        return logicalLineStart(text, cursor)
    }

    /**
     * 书签以“逻辑行”为准，而不是 Layout 的视觉行。
     * 自动换行时同一逻辑行可能占多个视觉行，但只应存一个行首偏移。
     */
    private fun logicalLineStart(text: CharSequence, offset: Int): Int {
        var i = offset.coerceIn(0, text.length)
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    private fun showBookmarks() {
        val doc = currentDoc() ?: return
        if (isLargeFileMode) {
            showTip(getString(R.string.large_file_feature_disabled))
            return
        }
        val text = binding.editor.text ?: return
        val layout = binding.editor.layout ?: return
        val offsets = doc.bookmarks
            .map { logicalLineStart(text, it) }
            .distinct()
            .sorted()
        if (offsets != doc.bookmarks) doc.bookmarks = offsets
        val lines = IntArray(offsets.size)
        val previews = Array(offsets.size) { "" }
        offsets.forEachIndexed { i, off ->
            val safe = logicalLineStart(text, off)
            lines[i] = layout.getLineForOffset(safe) + 1
            previews[i] = linePreview(text, safe)
        }

        val intent = Intent(this, BookmarksActivity::class.java)
            .putExtra(BookmarksActivity.EXTRA_FILE_NAME, doc.displayName)
            .putExtra(BookmarksActivity.EXTRA_LINES, lines)
            .putExtra(BookmarksActivity.EXTRA_PREVIEWS, previews)
            .putExtra(BookmarksActivity.EXTRA_OFFSETS, offsets.toIntArray())
        bookmarksLauncher.launch(intent)
    }

    /** 书签页返回：同步删除结果，并处理用户点击的那一条 */
    private fun applyBookmarkResult(data: Intent) {
        val doc = currentDoc() ?: return
        data.getIntArrayExtra(BookmarksActivity.EXTRA_REMAINING_OFFSETS)?.let { arr ->
            doc.bookmarks = arr.toList().sorted()
            refreshBookmarkMarkers()
            scheduleDraftSave()
        }
        val jump = data.getIntExtra(BookmarksActivity.EXTRA_JUMP_OFFSET, -1)
        if (jump >= 0) jumpToBookmark(jump)
    }

    private fun hasBookmarkOnCurrentLine(): Boolean {
        val doc = currentDoc() ?: return false
        val offset = currentLineStartOffset() ?: return false
        return doc.bookmarks.contains(offset)
    }

    /** 取书签所在行的开头一小段文字作为预览 */
    private fun linePreview(text: CharSequence, offset: Int): String {
        val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        val raw = text.subSequence(offset, end).toString().trim()
        return if (raw.length > 40) raw.take(40) + "…" else raw
    }

    private fun toggleBookmarkAtCursor() {
        if (isLargeFileMode) {
            showTip(getString(R.string.large_file_feature_disabled))
            return
        }
        val offset = currentLineStartOffset() ?: return
        toggleBookmarkAt(offset)
    }

    /** 书签槽点击：切换被点那一行所属的逻辑行书签，不移动光标 */
    private fun toggleBookmarkAtLine(line: Int) {
        if (isLargeFileMode) {
            showTip(getString(R.string.large_file_feature_disabled))
            return
        }
        val layout = binding.editor.layout ?: return
        val text = binding.editor.text ?: return
        if (line !in 0 until layout.lineCount) return
        val visualStart = layout.getLineStart(line)
        toggleBookmarkAt(logicalLineStart(text, visualStart))
    }

    private fun toggleBookmarkAt(offset: Int) {
        val doc = currentDoc() ?: return
        val text = binding.editor.text ?: return
        val lineStart = logicalLineStart(text, offset)
        val list = doc.bookmarks.toMutableList()
        val removed = list.remove(lineStart)
        if (!removed) {
            list.add(lineStart)
            list.sort()
        }
        doc.bookmarks = list.distinct()
        refreshBookmarkMarkers()
        scheduleDraftSave()
        showTip(getString(if (removed) R.string.bookmark_removed else R.string.bookmark_added))
    }

    private fun jumpToBookmark(offset: Int) {
        val editor = binding.editor
        val len = editor.text?.length ?: 0
        val target = offset.coerceIn(0, len)
        editor.requestFocus()
        editor.setSelection(target)
        editor.forceBringCursorIntoView()
    }

    /** 把书签偏移换算成视觉行号，同时同步底部书签按钮的填充状态 */
    private fun refreshBookmarkMarkers() {
        val doc = currentDoc()
        val layout = binding.editor.layout
        val text = binding.editor.text
        if (doc == null || isLargeFileMode || layout == null || text == null) {
            binding.editor.setBookmarkedLines(emptySet())
            updateBookmarkButtonState()
            return
        }
        val normalized = doc.bookmarks
            .map { logicalLineStart(text, it) }
            .distinct()
            .sorted()
        if (normalized != doc.bookmarks) doc.bookmarks = normalized
        val lines = normalized
            .filter { it in 0..text.length }
            .map { layout.getLineForOffset(it) }
            .toSet()
        binding.editor.setBookmarkedLines(lines)
        updateBookmarkButtonState()
    }

    /** 光标行的书签状态变化时切换实心/空心图标 */
    private fun updateBookmarkButtonState() {
        if (!::binding.isInitialized) return
        val has = !isLargeFileMode && hasBookmarkOnCurrentLine()
        if (lastBookmarkIconState == has) return
        lastBookmarkIconState = has
        binding.btnBookmark.setImageResource(
            if (has) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark
        )
    }

    /** 文本增删后修正书签偏移，再统一归一到逻辑行首 */
    private fun adjustBookmarks(doc: OpenDocument, start: Int, before: Int, count: Int) {
        if (doc.bookmarks.isEmpty()) return
        val text = binding.editor.text ?: return
        val delta = count - before
        val updated = ArrayList<Int>(doc.bookmarks.size)
        for (b in doc.bookmarks) {
            val nb = when {
                b < start -> b
                b == start -> start + count
                b < start + before -> start
                else -> b + delta
            }
            val lineStart = logicalLineStart(text, nb)
            if (lineStart !in updated) updated.add(lineStart)
        }
        doc.bookmarks = updated.sorted()
    }

    private fun showStats() {
        val doc = currentDoc() ?: return
        if (isLargeFileMode) {
            val source = doc.chunkedSource
            val chars = source?.charCount ?: doc.text.length
            val lines = source?.lineCount ?: run {
                if (doc.text.isEmpty()) 0 else doc.text.count { it == '\n' } + 1
            }
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(doc.displayName.ifEmpty { getString(R.string.untitled) })
                .setMessage(
                    buildString {
                        append(getString(R.string.large_file_mode))
                        append("\n")
                        append(getString(R.string.chars_suffix, chars))
                        append("\n")
                        append(getString(R.string.status_lines, lines))
                    }
                )
                .setPositiveButton(R.string.ok, null)
                .create()
            dialog.setOnShowListener { EinkStyler.applyDialog(dialog) }
            dialog.show()
            return
        }
        val text = binding.editor.text ?: return
        val stats = EditorCommands.computeStats(text)
        val snapshot = text.toString()

        val hasUri = doc.uri != null
        val wasDirty = doc.isDirty

        statsDialog?.dismiss()
        statsDialog = EditorDialogs.showStats(
            activity = this,
            fileName = doc.displayName,
            stats = stats,
            computeSha256 = {
                withContext(Dispatchers.IO) {
                    val hash = FileHasher.sha256OfText(snapshot)
                    if (hasUri && !wasDirty) {
                        Sha256Result.DiskFile(hash)
                    } else {
                        Sha256Result.CurrentContent(hash)
                    }
                }
            }
        )
    }

    private fun showRecent() {
        if (prefs.getRecentFiles().isEmpty()) {
            showTip(getString(R.string.no_recent))
            return
        }
        recentLauncher.launch(Intent(this, RecentFilesActivity::class.java))
    }

    // ---------------- 特殊字符 / 撤销 / 缩放 ----------------

    private fun showSpecialCharPanel() {
        val groups = listOf(
            R.string.special_group_break to listOf(
                getString(R.string.special_lf) to "\n",
                getString(R.string.special_cr) to "\r",
                getString(R.string.special_crlf) to "\r\n",
                getString(R.string.special_tab) to "\t",
                getString(R.string.special_nbsp) to "\u00A0",
                getString(R.string.special_ideographic_space) to "\u3000"
            ),
            R.string.special_group_zero_width to listOf(
                getString(R.string.special_zwsp) to "\u200B",
                getString(R.string.special_zwnj) to "\u200C",
                getString(R.string.special_zwj) to "\u200D",
                getString(R.string.special_bom) to "\uFEFF"
            ),
            R.string.special_group_direction to listOf(
                getString(R.string.special_lrm) to "\u200E",
                getString(R.string.special_rlm) to "\u200F",
                getString(R.string.special_nbhyphen) to "\u2011"
            )
        )
        EditorDialogs.showSpecialCharPanel(
            activity = this, groups = groups, showSpecialInitially = prefs.showSpecialChars,
            onToggleShow = { checked ->
                prefs.showSpecialChars = checked
                SpecialCharRenderer.apply(binding.editor, checked)
            },
            onPick = { value -> insertAtCursor(value) }
        )
    }

    // ---------------- 文本工具 / 编辑锁定 ----------------

    /** 文本工具 / 快速片段 / 锁定，统一收进「工具」，避免更多菜单无限变长 */
    private fun showToolsMenu() {
        val items = listOf(
            getString(R.string.menu_text_tools),
            getString(R.string.menu_snippets),
            getString(
                if (currentDoc()?.isLocked == true) R.string.menu_unlock_edit
                else R.string.menu_lock_edit
            )
        )
        EditorDialogs.showList(
            activity = this,
            titleRes = R.string.menu_tools,
            subtitle = null,
            items = items,
            onPick = { index ->
                when (index) {
                    0 -> showTextTools()
                    1 -> showSnippetsDialog()
                    2 -> toggleLock()
                }
            }
        )
    }
    /**
     * 墨水屏模式：编辑区强制纯黑白，关闭阴影圆角由 [EinkStyler] 处理。
     * 关闭时按当前编辑区主题恢复，避免退出墨水屏后仍残留黑字。
     */
    private fun applyEinkAppearance() {
        val enabled = prefs.einkMode
        val theme = if (enabled) EinkStyler.EDITOR_THEME else EditorThemes.byId(prefs.editorThemeId)

        EditorThemes.apply(theme, this, binding.editArea, binding.editor, binding.tvLineNumbers)
        // 只改颜色，不碰字号/字体：大文件模式下用户可能用双指缩放过
        binding.largeTextView.setTextColor(binding.editor.currentTextColor)
        binding.largeTextView.setBackgroundColor(
            theme.bg ?: resolveThemeColor(com.google.android.material.R.attr.colorSurface)
        )

        binding.editor.paint.isFakeBoldText = enabled && prefs.einkOptimize
        binding.largeTextView.setFakeBold(enabled && prefs.einkOptimize)
        binding.largeTextView.allowFling = !(enabled && prefs.einkOptimize)
        binding.fastScrollBar.syncColorFromEditor()

        if (enabled) EinkStyler.apply(binding.root)
    }
    private fun showTextTools() {
        if (isLargeFileMode) {
            showTip(getString(R.string.large_file_feature_disabled))
            return
        }
        val doc = currentDoc() ?: return
        if (doc.isReadOnly || doc.isLocked) {
            showTip(getString(R.string.doc_locked_tip))
            return
        }

        val tools = listOf(
            R.string.tools_sort_asc,
            R.string.tools_sort_desc,
            R.string.tools_dedupe,
            R.string.tools_remove_empty,
            R.string.tools_trim_trailing,
            R.string.tools_upper,
            R.string.tools_lower,
            R.string.tools_tabs_to_spaces
        ).map { getString(it) }

        EditorDialogs.showList(
            activity = this,
            titleRes = R.string.menu_text_tools,
            subtitle = getString(R.string.tools_scope_tip),
            items = tools,
            onPick = { index -> applyTextTool(index) }
        )
    }

    private fun applyTextTool(index: Int) {
        val editor = binding.editor
        val all = editor.text?.toString() ?: return

        val rawStart = editor.selectionStart
        val rawEnd = editor.selectionEnd
        val from = minOf(rawStart, rawEnd).coerceIn(0, all.length)
        val to = maxOf(rawStart, rawEnd).coerceIn(0, all.length)
        val hasSelection = to > from

        val source = if (hasSelection) all.substring(from, to) else all
        val result = when (index) {
            0 -> EditorTextTools.sortLines(source, descending = false)
            1 -> EditorTextTools.sortLines(source, descending = true)
            2 -> EditorTextTools.dedupeLines(source)
            3 -> EditorTextTools.removeEmptyLines(source)
            4 -> EditorTextTools.trimTrailingSpaces(source)
            5 -> source.uppercase()
            6 -> source.lowercase()
            7 -> EditorTextTools.tabsToSpaces(source, 4)
            else -> return
        }

        if (result == source) {
            showTip(getString(R.string.tools_no_change))
            return
        }

        val editable = editor.text ?: return
        if (hasSelection) {
            editable.replace(from, to, result)
            editor.setSelection(from, from + result.length)
        } else {
            editable.replace(0, editable.length, result)
            editor.setSelection(0)
        }
        showTip(getString(R.string.tools_applied))
    }

    private fun toggleLock() {
        if (isLargeFileMode) {
            showTip(getString(R.string.large_file_feature_disabled))
            return
        }
        val doc = currentDoc() ?: return
        doc.isLocked = !doc.isLocked

        binding.editor.isReadOnlyMode = doc.isReadOnly || doc.isLocked
        binding.editor.showSoftInputOnFocus = !(doc.isReadOnly || doc.isLocked)

        if (doc.isLocked) {
            binding.editor.clearFocus()
            val imm = getSystemService(
                android.content.Context.INPUT_METHOD_SERVICE
            ) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(binding.editor.windowToken, 0)
            showTip(getString(R.string.doc_locked_tip))
        } else {
            showTip(getString(R.string.menu_unlock_edit))
        }
    }

    private fun showSnippetsDialog() {
        EditorDialogs.showSnippets(
            activity = this,
            snippets = SnippetStore.load(prefs),
            onPick = { snippet ->
                insertAtCursor(snippet.content)
                showTip(getString(R.string.tools_applied))
            },
            onAdd = {
                EditorDialogs.showSnippetEditor(this, null) { snippet -> saveSnippet(snippet) }
            },
            onDelete = { snippet ->
                SnippetStore.save(prefs, SnippetStore.load(prefs).filterNot { it.name == snippet.name })
            }
        )
    }

    private fun saveSnippet(snippet: Snippet) {
        val list = SnippetStore.load(prefs).toMutableList()
        val index = list.indexOfFirst { it.name == snippet.name }
        if (index >= 0) list[index] = snippet else list.add(snippet)
        SnippetStore.save(prefs, list)
        showTip(getString(R.string.snippets_saved))
    }

    private fun insertAtCursor(text: String) {        val editor = binding.editor
        val editable = editor.text ?: return
        val s = editor.selectionStart.coerceIn(0, editable.length)
        val e = editor.selectionEnd.coerceIn(0, editable.length)
        val lo = minOf(s, e)
        val hi = maxOf(s, e)
        editable.replace(lo, hi, text)
    }

    private fun undo() {
        if (isLargeFileMode || currentDoc()?.isReadOnly == true) {
            showTip(getString(R.string.no_undo))
            return
        }
        val snap = EditorCommands.undo(undoManager) ?: run { showTip(getString(R.string.no_undo)); return }
        applySnapshot(snap)
    }

    private fun redo() {
        if (isLargeFileMode || currentDoc()?.isReadOnly == true) {
            showTip(getString(R.string.no_redo))
            return
        }
        val snap = EditorCommands.redo(undoManager) ?: run { showTip(getString(R.string.no_redo)); return }
        applySnapshot(snap)
    }

    private fun applySnapshot(snap: Snapshot) {
        suppressWatcher = true
        binding.editor.setTextPreservingZalgo(snap.text)
        val s = snap.selStart.coerceIn(0, snap.text.length)
        val e = snap.selEnd.coerceIn(0, snap.text.length)
        binding.editor.setSelection(s, e)
        suppressWatcher = false
        val doc = currentDoc()
        if (doc != null && !doc.isDirty) {
            doc.isDirty = true
            refreshTabBar()
        }
        scheduleDraftSave()
        if (!isLargeFileMode) {
            triggerStatusUpdate()
            SpecialCharRenderer.apply(binding.editor, prefs.showSpecialChars)
        }
    }

    private fun commitFontSize(sizeSp: Int) {
        val finalSize = sizeSp.coerceIn(10, 40)
        if (finalSize != prefs.fontSize) prefs.fontSize = finalSize
        if (isLargeFileMode) {
            largeFontSp = finalSize.toFloat()
            binding.largeTextView
                .setTextSizePx(finalSize * resources.displayMetrics.scaledDensity)
        } else {
            EditorStyler.applyFontSize(binding, finalSize.toFloat())
        }
        lastAppliedFontSize = finalSize
        if (prefs.showSpecialChars && !isLargeFileMode) {
            scheduleSpecialCharRefresh()
        }
    }

    // ---------------- Incoming Intent ----------------

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            ACTION_GENERATE_TEST_DOCUMENT -> {
                handleDevGenerateTest(intent)
            }
            ACTION_GENERATE_LARGE_TEST_DOCUMENT -> {
                handleDevGenerateLargeTest(intent)
            }
            ACTION_OPEN_READ_ONLY_TEST -> {
                handleDevReadOnlyDoc(intent)
            }
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> {
                intent.data?.let {
                    EditorFileIO.takePersistable(contentResolver, it)
                    openDocumentIntoNewTab(it)
                }
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrEmpty()) handleSharedText(text)
            }
        }
    }

    private fun handleSharedText(text: String) {
        val doc = currentDoc()
        if (doc != null && doc.uri == null && !doc.isDirty && doc.text.isEmpty()) {
            doc.text = text
            doc.isDirty = true
            loadDocIntoEditor(doc)
            refreshTabBar()
        } else {
            untitledCounter++
            val nd = OpenDocument(
                displayName = getString(R.string.untitled_n, untitledCounter),
                text = text,
                isDirty = true
            )
            saveCurrentToDoc()
            documents.add(nd)
            currentIndex = documents.size - 1
            loadDocIntoEditor(nd)
            refreshTabBar()
            refreshCurrentView()
        }
    }

    // ---------------- 开发者测试文档 ----------------

    private fun handleDevGenerateTest(intent: Intent) {
        val size = intent.getLongExtra(EXTRA_TEST_SIZE, 0L)
        val singleLine = intent.getBooleanExtra(EXTRA_TEST_SINGLE_LINE, false)
        val chinese = intent.getBooleanExtra(EXTRA_TEST_CHINESE, false)
        val eol = intent.getStringExtra(EXTRA_TEST_EOL)

        if (size <= 0L || size > 20L * 1024 * 1024) {
            showTip("Invalid test size")
            return
        }

        lifecycleScope.launch {
            showLoading()
            try {
                val text = withContext(Dispatchers.IO) {
                    val raw = generateTestText(size, singleLine, chinese)
                    when (eol) {
                        "\r\n" -> raw.replace("\n", "\r\n")
                        "mixed" -> buildMixedEol(raw)
                        else -> raw
                    }
                }
                val name = buildString {
                    append("test_").append(size / 1024).append("kb")
                    if (singleLine) append("_single")
                    if (chinese) append("_cn")
                    when (eol) {
                        "\r\n" -> append("_crlf")
                        "mixed" -> append("_mixed")
                    }
                    append(".txt")
                }
                val doc = OpenDocument(
                    displayName = name,
                    text = text,
                    isDirty = true
                )
                saveCurrentToDoc()
                documents.add(doc)
                currentIndex = documents.size - 1
                loadDocIntoEditor(doc)
                refreshTabBar()
                refreshCurrentView()
                hideLoading()
            } catch (e: Exception) {
                hideLoading()
                showTip(getString(R.string.err_generate, FriendlyError.message(this@MainActivity, e)))
            }
        }
    }

    /**
     * 100MB 级测试文本：不经过 String，直接写缓存文件，再用按需读取打开。
     * 这样既能验证 20MB 阈值、索引构建和滑动性能，又不会把主线程/堆撑爆。
     */
    private fun handleDevGenerateLargeTest(intent: Intent) {
        val size = intent.getLongExtra(EXTRA_TEST_SIZE, 0L)
        if (size <= 0L || size > 512L * 1024 * 1024) {
            showTip("Invalid test size")
            return
        }

        lifecycleScope.launch {
            showLoading(R.string.loading_large_file)
            try {
                val file = withContext(Dispatchers.IO) { writeLargeTestFile(size) }
                val source = withContext(Dispatchers.IO) { ChunkedTextSource.open(file) }
                if (source == null) {
                    hideLoading()
                    showTip("Cannot open generated test file")
                    return@launch
                }
                val doc = OpenDocument(
                    uri = Uri.fromFile(file),
                    displayName = file.name,
                    encoding = "UTF-8",
                    text = "",
                    isReadOnly = true,
                    chunkedSource = source,
                    wasChunked = true
                )
                saveCurrentToDoc()
                documents.add(doc)
                currentIndex = documents.size - 1
                loadDocIntoEditor(doc)
                refreshTabBar()
                refreshCurrentView()
                hideLoading()
            } catch (e: Exception) {
                hideLoading()
                showTip(getString(R.string.err_generate, FriendlyError.message(this@MainActivity, e)))
            }
        }
    }

    /** 按目标字节数生成一个多行 UTF-8 文件；文件已存在且大小一致时直接复用 */
    private fun writeLargeTestFile(size: Long): File {
        val file = File(cacheDir, "dev_test_${size / (1024 * 1024)}mb.txt")
        if (file.exists() && file.length() == size) return file

        val line = "The quick brown fox jumps over the lazy dog. PlainPad large file test.\n"
        val lineBytes = line.toByteArray(Charsets.UTF_8).size
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8)).use { out ->
            var written = 0L
            while (written + lineBytes <= size) {
                out.write(line)
                written += lineBytes
            }
            val rest = (size - written).toInt()
            if (rest > 0) out.write(" ".repeat(rest))
        }
        return file
    }

    private fun handleDevReadOnlyDoc(intent: Intent) {
        val content = intent.getStringExtra(EXTRA_TEST_CONTENT).orEmpty()
        if (content.isEmpty()) {
            showTip("Empty content")
            return
        }
        val doc = OpenDocument(
            displayName = "readonly_test_${System.currentTimeMillis()}.txt",
            text = content,
            isReadOnly = true,
            isDirty = false
        )
        saveCurrentToDoc()
        documents.add(doc)
        currentIndex = documents.size - 1
        loadDocIntoEditor(doc)
        refreshTabBar()
        refreshCurrentView()
    }

    private fun generateTestText(size: Long, singleLine: Boolean, chinese: Boolean): String {
        val targetLen = size.toInt().coerceAtLeast(1)
        val sb = StringBuilder(targetLen + 1024)

        if (singleLine) {
            val chunk = if (chinese) {
                "这是一个用于测试大文件单行文本处理能力的超长文本，用于验证虚拟列表渲染、输入法拦截、只读保护等功能。"
            } else {
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789 "
            }
            while (sb.length < targetLen) {
                sb.append(chunk)
            }
        } else {
            var n = 1
            val fmt = if (chinese) {
                "这是第 %d 行测试文本，用于验证多行编辑、查找替换、行号显示、统计功能等场景。"
            } else {
                "Line %d: The quick brown fox jumps over the lazy dog. 0123456789"
            }
            while (sb.length < targetLen) {
                sb.append(String.format(Locale.US, fmt, n)).append('\n')
                n++
            }
        }

        return if (sb.length > targetLen) sb.substring(0, targetLen) else sb.toString()
    }

    private fun buildMixedEol(text: String): String {
        val sb = StringBuilder(text.length + 1024)
        var lineNo = 0
        text.forEach { c ->
            if (c == '\n') {
                lineNo++
                if (lineNo % 2 == 0) sb.append("\r\n") else sb.append('\n')
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    // ---------------- 通用辅助 ----------------

    private fun showLoading(messageRes: Int = R.string.loading_file) {
        binding.tvLoadingText.text = getString(messageRes)
        // 上一次隐藏动画可能还没结束，先取消，避免它的 end action 把新加载层又藏起来
        binding.loadingOverlay.animate().cancel()
        if (binding.loadingOverlay.visibility != View.VISIBLE) {
            binding.loadingOverlay.alpha = 0f
            binding.loadingOverlay.visibility = View.VISIBLE
            binding.loadingOverlay.animate().alpha(1f).setDuration(200).start()
        } else if (binding.loadingOverlay.alpha < 1f) {
            binding.loadingOverlay.animate().alpha(1f).setDuration(200).start()
        }
    }

    private fun hideLoading() {
        binding.loadingOverlay.animate().cancel()
        if (binding.loadingOverlay.visibility == View.VISIBLE) {
            binding.loadingOverlay.animate().alpha(0f).setDuration(200)
                .withEndAction {
                    // 如果 end action 执行前又调用了 showLoading，则不能把新层隐藏
                    if (binding.loadingOverlay.alpha == 0f) {
                        binding.loadingOverlay.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun showTip(msg: String) {
        val anchor =
            if (immersiveController.isImmersive) binding.immersiveLayer else binding.statusBar
        Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).setAnchorView(anchor).show()
    }

    private fun openDefaultAppsSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", packageName, null))
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            showTip(getString(R.string.no_settings))
        }
    }
}
