package com.rpp320.barcode

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var barcodeGenerator: TimeBarcodeGenerator
    private lateinit var printerManager: PrinterConnectionManager

    private val uiHandler = Handler(Looper.getMainLooper())
    private val printExecutor = Executors.newSingleThreadExecutor()
    private val isPrinting = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    // UI Elements
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var previewView: BarcodePreviewView
    private lateinit var nextNumberHint: TextView
    private lateinit var qtyEdit: EditText
    private lateinit var printBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var calibrateBtn: Button
    private lateinit var progressContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var historyText: TextView

    // Settings UI Elements
    private lateinit var settingsContent: LinearLayout
    private lateinit var settingsToggleBtn: TextView
    private lateinit var sensorSideBtn: Button
    private lateinit var protocolBtn: Button
    private lateinit var timeFormatBtn: Button
    private lateinit var widthEdit: EditText
    private lateinit var heightEdit: EditText
    private lateinit var gapEdit: EditText
    private lateinit var xOffsetEdit: EditText
    private lateinit var densityEdit: EditText

    private val liveClockTick = object : Runnable {
        override fun run() {
            if (!isPrinting.get()) {
                refreshLivePreview()
            }
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        prefs = getSharedPreferences("rpp320_prefs", Context.MODE_PRIVATE)
        barcodeGenerator = TimeBarcodeGenerator(
            store = object : TimeBarcodeGenerator.StateStore {
                override fun getLastTick(key: String): Long = prefs.getLong(key, 0L)
                override fun saveLastTick(key: String, value: Long) {
                    // Synchronous commit guarantees zero duplicates even on sudden power loss
                    prefs.edit().putLong(key, value).commit()
                }
            }
        )
        printerManager = PrinterConnectionManager(applicationContext)

        setContentView(buildContentView())
        updateConnectionUi()
        refreshLivePreview()

        // Auto-reconnect to last saved Bluetooth RPP320 printer in background if permitted
        val lastBtAddr = prefs.getString(PREF_LAST_BT_ADDR, null)
        if (!lastBtAddr.isNullOrBlank() && hasBluetoothPermissions()) {
            tryAutoConnectBluetooth(lastBtAddr)
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.removeCallbacks(liveClockTick)
        uiHandler.post(liveClockTick)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(liveClockTick)
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelRequested.set(true)
        uiHandler.removeCallbacksAndMessages(null)
        printExecutor.execute { printerManager.disconnect() }
        printExecutor.shutdown()
    }

    // -------------------------------------------------------------------------
    // UI Construction (Lightweight Pure Kotlin RTL Layout — Zero Bloat!)
    // -------------------------------------------------------------------------

    private fun buildContentView(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(COLOR_BG)
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(22))
        }

        // 1. Header + Connection Card
        root.addView(buildHeaderCard())

        // 2. Live Half-Width GAP Barcode Preview Card
        root.addView(space(10))
        root.addView(buildPreviewCard())

        // 3. Quantity & Print Action Card ("احدد العدد بس")
        root.addView(space(10))
        root.addView(buildPrintControlCard())

        // 4. Collapsible RPP320 Half-Label & GAP Sensor Configuration Card
        root.addView(space(10))
        root.addView(buildSettingsCard())

        // 5. Last Printed Batch Summary
        root.addView(space(10))
        historyText = TextView(this).apply {
            text = prefs.getString(PREF_LAST_BATCH_INFO, "جاهز للطباعة — كل ملصق يأخذ رقماً زمنياً فريداً لا يتكرر")
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        root.addView(historyText)

        scroll.addView(root)
        return scroll
    }

    private fun buildHeaderCard(): View {
        val card = makeCard()

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val appTitle = TextView(this).apply {
            text = "طباعة باركود RPP320"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
        }

        val subTitle = TextView(this).apply {
            text = "ملصقات نصفية من جهة الحساس • حساس GAP تلقائي"
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        titleCol.addView(appTitle)
        titleCol.addView(subTitle)

        // Status pill
        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(COLOR_SURFACE_DARK, dp(16), COLOR_BORDER)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(6)
            }
            background = circleBg(COLOR_WARN)
        }
        statusText = TextView(this).apply {
            text = "غير متصل"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        statusPill.addView(statusDot)
        statusPill.addView(statusText)

        titleRow.addView(titleCol)
        titleRow.addView(statusPill)
        card.addView(titleRow)

        card.addView(space(10))

        // Connection buttons row: Bluetooth | USB | Wi-Fi
        val connRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btBtn = makeSecondaryButton("بلوتوث RPP320", accentStroke = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1.3f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onBluetoothConnectClicked() }
        }

        val usbBtn = makeSecondaryButton("USB OTG").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 0.9f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onUsbConnectClicked() }
        }

        val wifiBtn = makeSecondaryButton("Wi-Fi").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 0.8f)
            setOnClickListener { onWifiConnectClicked() }
        }

        connRow.addView(btBtn)
        connRow.addView(usbBtn)
        connRow.addView(wifiBtn)
        card.addView(connRow)

        return card
    }

    private fun buildPreviewCard(): View {
        val card = makeCard()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lbl = TextView(this).apply {
            text = "معاينة الملصق النصفي والرقم الزمني الفريد"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        nextNumberHint = TextView(this).apply {
            text = "تحديث تلقائي بالوقت"
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        headerRow.addView(lbl)
        headerRow.addView(nextNumberHint)
        card.addView(headerRow)

        card.addView(space(6))
        previewView = BarcodePreviewView(this)
        card.addView(previewView)

        return card
    }

    private fun buildPrintControlCard(): View {
        val card = makeCard()

        val qtyLabel = TextView(this).apply {
            text = "حدد عدد الملصقات فقط:"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        card.addView(qtyLabel)
        card.addView(space(8))

        // Stepper Row: [ - ]  [  EditText  ]  [ + ]
        val stepperRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val minusBtn = Button(this).apply {
            text = "−"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBg(COLOR_SURFACE_DARK, dp(12), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(54)).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { adjustQuantity(-1) }
        }

        qtyEdit = EditText(this).apply {
            setText(prefs.getInt(PREF_LAST_QTY, 1).toString())
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(4))
            background = roundedBg(COLOR_SURFACE_DARK, dp(12), COLOR_ACCENT)
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                marginEnd = dp(8)
            }
            setSelectAllOnFocus(true)
        }

        val plusBtn = Button(this).apply {
            text = "+"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBg(COLOR_SURFACE_DARK, dp(12), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(54))
            setOnClickListener { adjustQuantity(+1) }
        }

        stepperRow.addView(minusBtn)
        stepperRow.addView(qtyEdit)
        stepperRow.addView(plusBtn)
        card.addView(stepperRow)

        card.addView(space(8))

        // Quick preset chips: 1, 5, 10, 20, 50, 100
        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val presets = intArrayOf(1, 5, 10, 20, 50, 100)
        for (i in presets.indices) {
            val value = presets[i]
            val chip = Button(this).apply {
                text = value.toString()
                setTextColor(COLOR_TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                setPadding(0, 0, 0, 0)
                background = roundedBg(COLOR_SURFACE_DARK, dp(10), COLOR_BORDER)
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    if (i < presets.lastIndex) marginEnd = dp(5)
                }
                setOnClickListener {
                    qtyEdit.setText(value.toString())
                    qtyEdit.setSelection(qtyEdit.text.length)
                }
            }
            presetsRow.addView(chip)
        }
        card.addView(presetsRow)

        card.addView(space(12))

        // Progress Bar Container (shown during batch print)
        progressContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(10))
        }
        progressText = TextView(this).apply {
            text = "جاري الطباعة..."
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(10)
            ).apply {
                topMargin = dp(4)
            }
            max = 100
            progress = 0
        }
        progressContainer.addView(progressText)
        progressContainer.addView(progressBar)
        card.addView(progressContainer)

        // Primary PRINT Button + Cancel Button
        printBtn = Button(this).apply {
            text = "طباعة الباركود عبر حساس GAP"
            setTextColor(Color.parseColor("#042F2E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBg(COLOR_ACCENT, dp(14), COLOR_ACCENT)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(56)
            )
            setOnClickListener { startBatchPrint() }
        }
        card.addView(printBtn)

        cancelBtn = Button(this).apply {
            text = "إيقاف الطباعة الحالية"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            visibility = View.GONE
            background = roundedBg(COLOR_DANGER, dp(14), COLOR_DANGER)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                cancelRequested.set(true)
                toast("تم طلب إيقاف الدفعة...")
            }
        }
        card.addView(cancelBtn)

        card.addView(space(8))

        // Calibrate GAP Sensor Button (feeds 1 label to GAP edge)
        calibrateBtn = makeSecondaryButton("معايرة حساس GAP (تغذية ملصق واحد)").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(42)
            )
            setOnClickListener { calibrateGapSensor() }
        }
        card.addView(calibrateBtn)

        return card
    }

    private fun buildSettingsCard(): View {
        val card = makeCard()

        settingsToggleBtn = TextView(this).apply {
            text = "⚙️ ضبط الملصق النصفي والحساس (RPP320)  ▼"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), dp(6), dp(4), dp(6))
            setOnClickListener {
                val expand = settingsContent.visibility != View.VISIBLE
                settingsContent.visibility = if (expand) View.VISIBLE else View.GONE
                text = if (expand) {
                    "⚙️ ضبط الملصق النصفي والحساس (RPP320)  ▲"
                } else {
                    "⚙️ ضبط الملصق النصفي والحساس (RPP320)  ▼"
                }
            }
        }
        card.addView(settingsToggleBtn)

        settingsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(10), 0, 0)
        }

        val currentCfg = readLabelConfig()
        val currentFmt = readTimeFormat()

        // Sensor Side Selector
        settingsContent.addView(makeFieldLabel("موضع الملصق النصفي داخل الطابعة:"))
        sensorSideBtn = makeSelectorButton(currentCfg.sensorSide.labelAr) {
            showSensorSideDialog()
        }
        settingsContent.addView(sensorSideBtn)
        settingsContent.addView(space(8))

        // Printer Protocol Selector (TSPL / CPCL / ESC)
        settingsContent.addView(makeFieldLabel("نظام أوامر طابعة RPP320:"))
        protocolBtn = makeSelectorButton(currentCfg.protocol.labelAr) {
            showProtocolDialog()
        }
        settingsContent.addView(protocolBtn)
        settingsContent.addView(space(8))

        // Time Number Format Selector (14 or 12 digits)
        settingsContent.addView(makeFieldLabel("صيغة رقم الباركود الزمني (بدون تكرار):"))
        timeFormatBtn = makeSelectorButton(currentFmt.labelAr) {
            showTimeFormatDialog()
        }
        settingsContent.addView(timeFormatBtn)
        settingsContent.addView(space(10))

        // Dimensions Grid Row 1: Width (mm) | Height (mm) | GAP (mm)
        val dimRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        widthEdit = makeSmallNumberInput(currentCfg.labelWidthMm.toString(), PREF_LABEL_WIDTH, 22, 72)
        heightEdit = makeSmallNumberInput(currentCfg.labelHeightMm.toString(), PREF_LABEL_HEIGHT, 15, 120)
        gapEdit = makeSmallNumberInput(currentCfg.gapMm.toString(), PREF_GAP_MM, 1, 15)

        dimRow1.addView(wrapLabeledInput("عرض الملصق (مم)", widthEdit, marginEndDp = 6))
        dimRow1.addView(wrapLabeledInput("الارتفاع (مم)", heightEdit, marginEndDp = 6))
        dimRow1.addView(wrapLabeledInput("فاصل GAP (مم)", gapEdit, marginEndDp = 0))
        settingsContent.addView(dimRow1)

        settingsContent.addView(space(8))

        // Dimensions Grid Row 2: X Offset (mm, signed) | Darkness (1..15)
        val dimRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        xOffsetEdit = makeSmallNumberInput(
            currentCfg.xOffsetMm.toString(),
            PREF_X_OFFSET_MM,
            -25,
            25,
            allowNegative = true
        )
        densityEdit = makeSmallNumberInput(currentCfg.density.toString(), PREF_DENSITY, 1, 15)

        dimRow2.addView(wrapLabeledInput("إزاحة أفقية X (±مم)", xOffsetEdit, marginEndDp = 6))
        dimRow2.addView(wrapLabeledInput("كثافة الحبر (1-15)", densityEdit, marginEndDp = 0))
        settingsContent.addView(dimRow2)

        settingsContent.addView(space(8))
        val tipText = TextView(this).apply {
            text = "ملاحظة لطابعة RPP320: من شاشة الطابعة (زر SET) تأكد أن Paper Type مضبوط على Label ليعمل حساس GAP، وأن Cmd Model على TSC."
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        settingsContent.addView(tipText)

        card.addView(settingsContent)
        return card
    }

    // -------------------------------------------------------------------------
    // Printing & GAP Sensor Calibration Logic
    // -------------------------------------------------------------------------

    private fun startBatchPrint() {
        if (isPrinting.get()) return
        val qty = qtyEdit.text.toString().trim().toIntOrNull()
        if (qty == null || qty < 1 || qty > 2000) {
            toast("يرجى إدخال عدد صحيح بين 1 و 2000")
            return
        }
        prefs.edit().putInt(PREF_LAST_QTY, qty).apply()

        if (!printerManager.isConnected()) {
            toast("يرجى الاتصال بطابعة RPP320 أولاً عبر البلوتوث أو USB")
            onBluetoothConnectClicked()
            return
        }

        val config = readLabelConfig()
        val timeFormat = readTimeFormat()

        isPrinting.set(true)
        cancelRequested.set(false)
        setPrintingUiState(active = true, current = 0, total = qty)

        printExecutor.execute {
            var printedCount = 0
            var firstCode = ""
            var lastCode = ""
            try {
                // Send TSPL setup header once at start of batch (SIZE, GAP, SPEED, DENSITY, DIRECTION)
                val header = Rpp320CommandBuilder.buildBatchHeader(config)
                if (header.isNotEmpty()) {
                    printerManager.writeBytes(header)
                }

                // Generate unique time-based code right as each label is dispatched so every label
                // carries a fresh, strictly non-repeating timestamp!
                for (i in 1..qty) {
                    if (cancelRequested.get()) break
                    val code = barcodeGenerator.nextBatch(1, timeFormat).first()
                    if (i == 1) firstCode = code
                    lastCode = code

                    val cmd = Rpp320CommandBuilder.buildSingleLabelCommand(
                        code = code,
                        config = config,
                        includeHeader = false
                    )
                    printerManager.writeBytes(cmd)
                    printedCount = i

                    val stepIdx = i
                    uiHandler.post {
                        previewView.updatePreview(code, config.sensorSide)
                        nextNumberHint.text = "يطبع الآن: $stepIdx / $qty"
                        setPrintingUiState(active = true, current = stepIdx, total = qty)
                    }

                    // Smooth pacing for multi-label Bluetooth SPP buffer stability on RPP320
                    if (i < qty && !cancelRequested.get()) {
                        Thread.sleep(45L)
                    }
                }

                val wasCanceled = cancelRequested.get()
                val summary = if (printedCount > 0) {
                    if (printedCount == 1) {
                        "تمت طباعة ملصق واحد برقم: $firstCode"
                    } else {
                        "تمت طباعة $printedCount ملصق ($firstCode ← $lastCode)"
                    }
                } else {
                    "لم تتم طباعة أي ملصق"
                }
                prefs.edit().putString(PREF_LAST_BATCH_INFO, summary).apply()

                uiHandler.post {
                    isPrinting.set(false)
                    setPrintingUiState(active = false, current = printedCount, total = qty)
                    historyText.text = summary
                    nextNumberHint.text = "تحديث تلقائي بالوقت"
                    updateConnectionUi()
                    toast(if (wasCanceled) "تم الإيقاف بعد $printedCount ملصق" else "اكتملت الطباعة بنجاح ($printedCount)")
                }
            } catch (e: Exception) {
                uiHandler.post {
                    isPrinting.set(false)
                    setPrintingUiState(active = false, current = printedCount, total = qty)
                    nextNumberHint.text = "تحديث تلقائي بالوقت"
                    updateConnectionUi()
                    toast("خطأ أثناء الطباعة: ${e.message}")
                }
            }
        }
    }

    private fun calibrateGapSensor() {
        if (isPrinting.get()) return
        if (!printerManager.isConnected()) {
            toast("قم بالاتصال بطابعة RPP320 أولاً لمعايرة حساس GAP")
            onBluetoothConnectClicked()
            return
        }
        val config = readLabelConfig()
        printExecutor.execute {
            try {
                val cmd = Rpp320CommandBuilder.buildGapCalibrateCommand(config)
                printerManager.writeBytes(cmd)
                uiHandler.post {
                    toast("تم إرسال أمر معايرة وتغذية حساس GAP")
                }
            } catch (e: Exception) {
                uiHandler.post {
                    updateConnectionUi()
                    toast("تعذر إرسال أمر المعايرة: ${e.message}")
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Bluetooth / USB / Wi-Fi Connection Dialogs & Permissions
    // -------------------------------------------------------------------------

    private fun hasBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun onBluetoothConnectClicked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermissions()) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                ),
                REQ_BT_PERMS
            )
            return
        }
        showBluetoothDevicesDialog()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT_PERMS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                showBluetoothDevicesDialog()
            } else {
                toast("يلزم منح صلاحية البلوتوث للاتصال بطابعة RPP320")
            }
        }
    }

    private fun showBluetoothDevicesDialog() {
        val paired = printerManager.listPairedPrinters()
        if (paired.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("لا توجد طابعة مقترنة")
                .setMessage(
                    "تأكد من تشغيل البلوتوث على الهاتف، وتشغيل طابعة RPP320 ثم اقترانها من إعدادات البلوتوث (رمز الاقتران الافتراضي: 0000)."
                )
                .setPositiveButton("حسناً", null)
                .show()
            return
        }

        val labels = paired.map { item ->
            val badge = if (item.isRpp320Match) "★ " else ""
            "$badge${item.name}\n${item.address}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("اختر طابعة RPP320 (بلوتوث)")
            .setItems(labels) { _, which ->
                val chosen = paired[which]
                connectBluetoothAsync(chosen.address, chosen.name)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun connectBluetoothAsync(address: String, displayName: String) {
        statusText.text = "جاري الاتصال بـ $displayName..."
        statusDot.background = circleBg(COLOR_WARN)
        printExecutor.execute {
            val res = printerManager.connectBluetooth(address)
            uiHandler.post {
                res.onSuccess { title ->
                    prefs.edit().putString(PREF_LAST_BT_ADDR, address).apply()
                    updateConnectionUi()
                    toast("تم الاتصال: $title")
                }.onFailure { err ->
                    updateConnectionUi()
                    toast(err.message ?: "فشل الاتصال بالبلوتوث")
                }
            }
        }
    }

    private fun tryAutoConnectBluetooth(address: String) {
        printExecutor.execute {
            val res = printerManager.connectBluetooth(address)
            uiHandler.post {
                if (res.isSuccess) {
                    updateConnectionUi()
                }
            }
        }
    }

    private fun onUsbConnectClicked() {
        statusText.text = "بحث عن USB..."
        printerManager.connectUsb { res ->
            uiHandler.post {
                res.onSuccess { title ->
                    updateConnectionUi()
                    toast("تم الاتصال: $title")
                }.onFailure { err ->
                    updateConnectionUi()
                    toast(err.message ?: "تعذر الاتصال عبر USB")
                }
            }
        }
    }

    private fun onWifiConnectClicked() {
        val ipInput = EditText(this).apply {
            hint = "مثال: 192.168.1.100"
            setText(prefs.getString(PREF_LAST_WIFI_IP, ""))
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("اتصال Wi-Fi بطابعة RPP320 (منفذ 9100)")
            .setView(ipInput)
            .setPositiveButton("اتصال") { _, _ ->
                val ip = ipInput.text.toString().trim()
                if (ip.isNotEmpty()) {
                    statusText.text = "جاري الاتصال عبر الشبكة..."
                    printExecutor.execute {
                        val res = printerManager.connectWifi(ip, 9100)
                        uiHandler.post {
                            res.onSuccess { title ->
                                prefs.edit().putString(PREF_LAST_WIFI_IP, ip).apply()
                                updateConnectionUi()
                                toast("تم الاتصال: $title")
                            }.onFailure { err ->
                                updateConnectionUi()
                                toast(err.message ?: "فشل الاتصال عبر Wi-Fi")
                            }
                        }
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // -------------------------------------------------------------------------
    // Settings Dialogs & Persistence
    // -------------------------------------------------------------------------

    private fun showSensorSideDialog() {
        val options = Rpp320CommandBuilder.SensorSide.values()
        val titles = options.map { it.labelAr }.toTypedArray()
        val currentIdx = options.indexOf(readLabelConfig().sensorSide).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("موضع الملصق النصفي من جهة الحساس")
            .setSingleChoiceItems(titles, currentIdx) { dlg, which ->
                val selected = options[which]
                prefs.edit().putString(PREF_SENSOR_SIDE, selected.name).apply()
                sensorSideBtn.text = selected.labelAr
                refreshLivePreview()
                dlg.dismiss()
            }
            .show()
    }

    private fun showProtocolDialog() {
        val options = Rpp320CommandBuilder.Protocol.values()
        val titles = options.map { it.labelAr }.toTypedArray()
        val currentIdx = options.indexOf(readLabelConfig().protocol).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("نظام أوامر طابعة RPP320")
            .setSingleChoiceItems(titles, currentIdx) { dlg, which ->
                val selected = options[which]
                prefs.edit().putString(PREF_PROTOCOL, selected.name).apply()
                protocolBtn.text = selected.labelAr
                dlg.dismiss()
            }
            .show()
    }

    private fun showTimeFormatDialog() {
        val options = TimeBarcodeGenerator.TimeFormat.values()
        val titles = options.map { it.labelAr }.toTypedArray()
        val currentIdx = options.indexOf(readTimeFormat()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("صيغة الرقم الزمني الفريد")
            .setSingleChoiceItems(titles, currentIdx) { dlg, which ->
                val selected = options[which]
                prefs.edit().putString(PREF_TIME_FORMAT, selected.name).apply()
                timeFormatBtn.text = selected.labelAr
                refreshLivePreview()
                dlg.dismiss()
            }
            .show()
    }

    private fun readLabelConfig(): Rpp320CommandBuilder.LabelConfig {
        val sideName = prefs.getString(
            PREF_SENSOR_SIDE,
            Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR.name
        )
        val side = Rpp320CommandBuilder.SensorSide.values()
            .firstOrNull { it.name == sideName }
            ?: Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR

        val protoName = prefs.getString(
            PREF_PROTOCOL,
            Rpp320CommandBuilder.Protocol.TSPL.name
        )
        val proto = Rpp320CommandBuilder.Protocol.values()
            .firstOrNull { it.name == protoName }
            ?: Rpp320CommandBuilder.Protocol.TSPL

        return Rpp320CommandBuilder.LabelConfig(
            labelWidthMm = prefs.getInt(PREF_LABEL_WIDTH, 38),
            labelHeightMm = prefs.getInt(PREF_LABEL_HEIGHT, 25),
            gapMm = prefs.getInt(PREF_GAP_MM, 2),
            xOffsetMm = prefs.getInt(PREF_X_OFFSET_MM, 0),
            density = prefs.getInt(PREF_DENSITY, 10),
            speed = 3,
            sensorSide = side,
            protocol = proto
        )
    }

    private fun readTimeFormat(): TimeBarcodeGenerator.TimeFormat {
        val name = prefs.getString(
            PREF_TIME_FORMAT,
            TimeBarcodeGenerator.TimeFormat.DIGITS_14.name
        )
        return TimeBarcodeGenerator.TimeFormat.values()
            .firstOrNull { it.name == name }
            ?: TimeBarcodeGenerator.TimeFormat.DIGITS_14
    }

    private fun refreshLivePreview() {
        if (!::previewView.isInitialized) return
        val fmt = readTimeFormat()
        val cfg = readLabelConfig()
        val previewCode = barcodeGenerator.previewNext(fmt)
        previewView.updatePreview(previewCode, cfg.sensorSide)
    }

    private fun adjustQuantity(delta: Int) {
        val current = qtyEdit.text.toString().trim().toIntOrNull() ?: 1
        val next = (current + delta).coerceIn(1, 2000)
        qtyEdit.setText(next.toString())
        qtyEdit.setSelection(qtyEdit.text.length)
    }

    private fun updateConnectionUi() {
        if (!::statusText.isInitialized) return
        if (printerManager.isConnected()) {
            statusDot.background = circleBg(COLOR_ACCENT)
            statusText.text = printerManager.getConnectionTitle()
            statusText.setTextColor(COLOR_ACCENT)
        } else {
            statusDot.background = circleBg(COLOR_WARN)
            statusText.text = "غير متصل"
            statusText.setTextColor(COLOR_TEXT_SECONDARY)
        }
    }

    private fun setPrintingUiState(active: Boolean, current: Int, total: Int) {
        printBtn.isEnabled = !active
        printBtn.alpha = if (active) 0.5f else 1f
        calibrateBtn.isEnabled = !active
        cancelBtn.visibility = if (active && total > 1) View.VISIBLE else View.GONE
        progressContainer.visibility = if (active) View.VISIBLE else View.GONE
        if (active && total > 0) {
            progressBar.max = total
            progressBar.progress = current
            progressText.text = "جاري طباعة الملصق $current من $total..."
        }
    }

    // -------------------------------------------------------------------------
    // Small UI Helpers
    // -------------------------------------------------------------------------

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(COLOR_CARD, dp(16), COLOR_BORDER)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
    }

    private fun makeSecondaryButton(title: String, accentStroke: Boolean = false): Button {
        return Button(this).apply {
            text = title
            setTextColor(if (accentStroke) COLOR_ACCENT else COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setPadding(dp(8), 0, dp(8), 0)
            background = roundedBg(
                COLOR_SURFACE_DARK,
                dp(11),
                if (accentStroke) COLOR_ACCENT else COLOR_BORDER
            )
        }
    }

    private fun makeSelectorButton(initialText: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = initialText
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(12), 0, dp(12), 0)
            background = roundedBg(COLOR_SURFACE_DARK, dp(10), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(42)
            )
            setOnClickListener { onClick() }
        }
    }

    private fun makeFieldLabel(label: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(4))
        }
    }

    private fun makeSmallNumberInput(
        initial: String,
        prefKey: String,
        minVal: Int,
        maxVal: Int,
        allowNegative: Boolean = false
    ): EditText {
        return EditText(this).apply {
            setText(initial)
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            inputType = if (allowNegative) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
            filters = arrayOf(InputFilter.LengthFilter(4))
            background = roundedBg(COLOR_SURFACE_DARK, dp(10), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(40)
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.trim()?.toIntOrNull() ?: return
                    prefs.edit().putInt(prefKey, v.coerceIn(minVal, maxVal)).apply()
                    refreshLivePreview()
                }
            })
        }
    }

    private fun wrapLabeledInput(label: String, input: EditText, marginEndDp: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp)
            }
            addView(makeFieldLabel(label))
            addView(input)
        }
    }

    private fun roundedBg(fillColor: Int, radiusPx: Int, strokeColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun circleBg(fillColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
    }

    private fun space(heightDp: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(heightDp)
            )
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_BT_PERMS = 1001

        private const val PREF_LAST_BT_ADDR = "last_bt_addr"
        private const val PREF_LAST_WIFI_IP = "last_wifi_ip"
        private const val PREF_LAST_QTY = "last_qty"
        private const val PREF_LAST_BATCH_INFO = "last_batch_info"
        private const val PREF_SENSOR_SIDE = "sensor_side"
        private const val PREF_PROTOCOL = "printer_protocol"
        private const val PREF_TIME_FORMAT = "time_format"
        private const val PREF_LABEL_WIDTH = "label_width_mm"
        private const val PREF_LABEL_HEIGHT = "label_height_mm"
        private const val PREF_GAP_MM = "gap_mm"
        private const val PREF_X_OFFSET_MM = "x_offset_mm"
        private const val PREF_DENSITY = "density_level"

        private val COLOR_BG = Color.parseColor("#0F172A")
        private val COLOR_CARD = Color.parseColor("#1E293B")
        private val COLOR_SURFACE_DARK = Color.parseColor("#0B1120")
        private val COLOR_BORDER = Color.parseColor("#334155")
        private val COLOR_ACCENT = Color.parseColor("#10B981")
        private val COLOR_WARN = Color.parseColor("#F59E0B")
        private val COLOR_DANGER = Color.parseColor("#EF4444")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#F8FAFC")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#CBD5E1")
        private val COLOR_TEXT_MUTED = Color.parseColor("#94A3B8")
    }
}
