package com.nexfile

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point as CvPoint
import org.opencv.core.Size as CvSize
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class DocumentScannerActivity : AppCompatActivity() {

    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var cameraControl: CameraControl? = null
    private var camera: androidx.camera.core.Camera? = null

    // Root & View Containers
    private lateinit var rootContainer: FrameLayout
    private lateinit var cameraContainer: FrameLayout
    private lateinit var reviewContainer: FrameLayout
    private lateinit var cropEditorContainer: FrameLayout

    private lateinit var previewView: PreviewView
    private lateinit var overlayContainer: FrameLayout
    private lateinit var flashOverlay: View
    private lateinit var gridView: View
    private lateinit var frameGuideView: View

    // Top Bar Actions
    private lateinit var flashButtonText: TextView
    private lateinit var autoManualToggle: TextView
    private lateinit var bookSplitBtn: TextView
    private lateinit var hdBadge: TextView
    private lateinit var filterBtn: TextView
    private lateinit var gridBtn: TextView
    private lateinit var settingsBtn: TextView

    // Center Guides & Overlays
    private lateinit var searchingDocPill: TextView
    private lateinit var bookInstructionText: TextView
    private lateinit var idCardIntroCard: LinearLayout
    private lateinit var qrTorchButton: LinearLayout
    private lateinit var qrTorchLabel: TextView
    private var isTorchOn = false
    private var qrLaserAnimator: ValueAnimator? = null
    private var isQrResultDialogShowing = false

    // ID Card Sub Mode Views
    private lateinit var singleSideBox: FrameLayout
    private lateinit var idCardBox: FrameLayout
    private lateinit var passportBox: FrameLayout
    private lateinit var singleSideLabel: TextView
    private lateinit var idCardLabel: TextView
    private lateinit var passportLabel: TextView

    // Bottom Controls
    private lateinit var captureRow: LinearLayout
    private lateinit var leftActionButton: FrameLayout
    private lateinit var shutterContainer: FrameLayout
    private lateinit var shutterOuterRing: FrameLayout
    private lateinit var rightActionButton: LinearLayout
    private lateinit var thumbnailImage: ImageView
    private lateinit var counterBadgeText: TextView

    // Mode Selector: Book | To Text | Docs | ID Card | QR Code
    private val modes = listOf(
        "book" to "Book",
        "totext" to "To Text",
        "doc" to "Docs",
        "idcard" to "ID Card",
        "qrcode" to "QR Code"
    )
    private val modePills = mutableMapOf<String, TextView>()
    private var scanMode = "doc" // "book", "totext", "doc", "idcard", "qrcode"

    // ID Card sub-modes: Single Side | ID Card | Passport
    private var idCardSubMode = "idcard" // "single", "idcard", "passport"
    private var isIdCardLiveScanning = false

    // Session Captured Paths & Target Directory
    private val capturedPaths = ArrayList<String>()
    private var targetDirectory = "/storage/emulated/0/google drive files"

    // Review / Edit Screen Components (Image 6)
    private var currentReviewIndex = 0
    private var documentTitle = ""
    private var applyToAllPages = false
    private val pageFilters = mutableMapOf<Int, String>()
    private val pageRotations = mutableMapOf<Int, Int>()
    private lateinit var reviewTitleText: TextView
    private lateinit var reviewImageView: ImageView
    private lateinit var reviewPageIndicator: TextView
    private lateinit var applyAllCheckbox: TextView
    private val filterCards = mutableMapOf<String, LinearLayout>()

    // Interactive 4-Corner Crop Editor
    private lateinit var interactiveCropView: View
    private val editCorners = Array(4) { PointF(0f, 0f) }
    private var activeCornerTouchIndex = -1
    private var cropBitmap: Bitmap? = null
    private var cropDisplayRect = RectF()

    // Real-Time 4-Corner Document Detection & Auto-Capture
    data class CornerPoint(var x: Float, var y: Float)
    @Volatile private var isDocumentDetected = false
    private val smoothedCorners = Array(4) { CornerPoint(0f, 0f) } // TL, TR, BR, BL
    private var stableDetectionFrames = 0
    private var isAutoCaptureTriggered = false
    private var lastAnalysisTimestamp = 0L

    // Manual vs Auto capture mode: Default FALSE (Manual - user controls when to click!)
    private var isAutoCaptureEnabled = false

    private var flashModeIndex = 0 // 0: Auto, 1: On, 2: Torch, 3: Off
    private var isGridVisible = false
    private var isCapturing = false

    companion object {
        private const val REQUEST_CAMERA_PERMISSION = 1001
        private const val REQUEST_GALLERY_PICK = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            if (OpenCVLoader.initLocal()) {
                android.util.Log.i("DocumentScanner", "OpenCV initialized successfully!")
            } else {
                android.util.Log.e("DocumentScanner", "OpenCV initLocal returned false")
            }
        } catch (e: Throwable) {
            android.util.Log.e("DocumentScanner", "OpenCV init error: ${e.message}")
        }

        val passedMode = intent.getStringExtra("mode") ?: "doc"
        scanMode = when (passedMode) {
            "batch", "document" -> "doc"
            "idcard" -> "idcard"
            "book" -> "book"
            "qrcode" -> "qrcode"
            "totext" -> "totext"
            else -> "doc"
        }

        val passedTarget = intent.getStringExtra("targetDirectory")
        if (!passedTarget.isNullOrEmpty()) {
            targetDirectory = passedTarget
        }

        val dateStr = SimpleDateFormat("MM-dd-yyyy HH.mm", Locale.US).format(Date())
        documentTitle = "New Doc $dateStr"

        cameraExecutor = Executors.newSingleThreadExecutor()

        initUi()
        hideSystemBars()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                REQUEST_CAMERA_PERMISSION
            )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Throwable) {
            try {
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
            } catch (_: Throwable) {}
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun initUi() {
        rootContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        // =====================================================================
        // VIEW 1: CAMERA SCANNER CONTAINER (Images 1, 2, 3, 4, 5)
        // =====================================================================
        cameraContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        cameraContainer.addView(previewView)

        gridView = createGridOverlay().apply {
            visibility = if (isGridVisible) View.VISIBLE else View.GONE
        }
        cameraContainer.addView(gridView)

        frameGuideView = createDocumentFrameGuide()
        cameraContainer.addView(frameGuideView)

        setupGestures(previewView)

        flashOverlay = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }
        cameraContainer.addView(flashOverlay)

        overlayContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = createTopBar()
        overlayContainer.addView(topBar)

        searchingDocPill = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            text = "Searching doc..."
            setTextColor(Color.parseColor("#1E293B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dpToPx(24), dpToPx(10), dpToPx(24), dpToPx(10))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dpToPx(24).toFloat()
            }
            visibility = if (scanMode == "doc" && capturedPaths.isEmpty()) View.VISIBLE else View.GONE
        }
        overlayContainer.addView(searchingDocPill)

        bookInstructionText = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                dpToPx(300),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL or Gravity.START
            ).apply {
                marginStart = -dpToPx(75)
            }
            rotation = -90f
            text = "Please hold the device horizontally and keep it parallel to the book, match the green line with the book's binding line"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dpToPx(14), dpToPx(8), dpToPx(14), dpToPx(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#99000000"))
                cornerRadius = dpToPx(8).toFloat()
            }
            gravity = Gravity.CENTER
            visibility = if (scanMode == "book") View.VISIBLE else View.GONE
        }
        overlayContainer.addView(bookInstructionText)

        qrTorchButton = createQrTorchButton()
        overlayContainer.addView(qrTorchButton)

        idCardIntroCard = createIdCardIntroCard()
        overlayContainer.addView(idCardIntroCard)

        val bottomSection = createBottomSection()
        overlayContainer.addView(bottomSection)

        cameraContainer.addView(overlayContainer)
        rootContainer.addView(cameraContainer)

        // =====================================================================
        // VIEW 2: REVIEW & EDIT CONTAINER (Image 6)
        // =====================================================================
        reviewContainer = createReviewScreen()
        reviewContainer.visibility = View.GONE
        rootContainer.addView(reviewContainer)

        // =====================================================================
        // VIEW 3: INTERACTIVE 4-CORNER CROP EDITOR
        // =====================================================================
        cropEditorContainer = createCropEditorScreen()
        cropEditorContainer.visibility = View.GONE
        rootContainer.addView(cropEditorContainer)

        setContentView(rootContainer)
        updateTopBarUi()
    }

    private fun createTopBar(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(56),
                Gravity.TOP
            ).apply {
                topMargin = dpToPx(12)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(14), 0, dpToPx(14), 0)

            // Flash Toggle
            flashButtonText = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(38), dpToPx(38))
                gravity = Gravity.CENTER
                text = "⚡A"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setOnClickListener { cycleFlashMode() }
            }
            addView(flashButtonText)

            // Manual / Auto Mode Pill Toggle
            autoManualToggle = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dpToPx(28)
                ).apply {
                    marginStart = dpToPx(8)
                }
                setPadding(dpToPx(12), 0, dpToPx(12), 0)
                gravity = Gravity.CENTER
                updateAutoManualToggleUi()
                setOnClickListener {
                    isAutoCaptureEnabled = !isAutoCaptureEnabled
                    updateAutoManualToggleUi()
                    stableDetectionFrames = 0
                    isAutoCaptureTriggered = false
                    val msg = if (isAutoCaptureEnabled) "⚡ Auto: Page complete & steady hone par hi snap hoga" else "✋ Manual: Apne aap click nahi hoga. Shutter dabayein."
                    Toast.makeText(this@DocumentScannerActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
            addView(autoManualToggle)

            bookSplitBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(40), dpToPx(36)).apply {
                    marginStart = dpToPx(6)
                }
                gravity = Gravity.CENTER
                text = "A⋮B"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setOnClickListener {
                    Toast.makeText(this@DocumentScannerActivity, "Two-Page Book Mode Active", Toast.LENGTH_SHORT).show()
                }
                visibility = if (scanMode == "book") View.VISIBLE else View.GONE
            }
            addView(bookSplitBtn)

            addView(View(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })

            hdBadge = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(34), dpToPx(22)).apply {
                    marginEnd = dpToPx(12)
                }
                gravity = Gravity.CENTER
                text = "HD"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dpToPx(1), Color.WHITE)
                    cornerRadius = dpToPx(4).toFloat()
                }
            }
            addView(hdBadge)

            filterBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(36), dpToPx(36)).apply {
                    marginEnd = dpToPx(8)
                }
                gravity = Gravity.CENTER
                text = "☵"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setOnClickListener {
                    Toast.makeText(this@DocumentScannerActivity, "Auto Magic Color active", Toast.LENGTH_SHORT).show()
                }
            }
            addView(filterBtn)

            gridBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(36), dpToPx(36)).apply {
                    marginEnd = dpToPx(8)
                }
                gravity = Gravity.CENTER
                text = "▦"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setOnClickListener {
                    isGridVisible = !isGridVisible
                    gridView.visibility = if (isGridVisible) View.VISIBLE else View.GONE
                }
            }
            addView(gridBtn)

            settingsBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(36), dpToPx(36))
                gravity = Gravity.CENTER
                text = "⚙"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            }
            addView(settingsBtn)
        }
    }

    private fun updateAutoManualToggleUi() {
        if (!::autoManualToggle.isInitialized) return
        if (isAutoCaptureEnabled) {
            autoManualToggle.text = "⚡ Auto"
            autoManualToggle.setTextColor(Color.parseColor("#00C853"))
            autoManualToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            autoManualToggle.typeface = Typeface.DEFAULT_BOLD
            autoManualToggle.background = GradientDrawable().apply {
                setColor(Color.parseColor("#2B00C853"))
                cornerRadius = dpToPx(14).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#00C853"))
            }
        } else {
            autoManualToggle.text = "✋ Manual"
            autoManualToggle.setTextColor(Color.parseColor("#DDDDDD"))
            autoManualToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            autoManualToggle.typeface = Typeface.DEFAULT
            autoManualToggle.background = GradientDrawable().apply {
                setColor(Color.parseColor("#55222222"))
                cornerRadius = dpToPx(14).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#666666"))
            }
        }
    }

    private fun updateTopBarUi() {
        bookSplitBtn.visibility = if (scanMode == "book") View.VISIBLE else View.GONE
        hdBadge.visibility = if (scanMode == "qrcode") View.GONE else View.VISIBLE
        filterBtn.visibility = if (scanMode == "doc" || scanMode == "totext") View.VISIBLE else View.GONE
        gridBtn.visibility = if (scanMode == "qrcode") View.GONE else View.VISIBLE
        settingsBtn.visibility = if (scanMode == "doc" || scanMode == "totext") View.VISIBLE else View.GONE
    }

    private fun createQrTorchButton(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpToPx(40),
                Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dpToPx(470)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(20), 0, dpToPx(20), 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#77333333"))
                cornerRadius = dpToPx(20).toFloat()
            }
            visibility = if (scanMode == "qrcode") View.VISIBLE else View.GONE

            val icon = TextView(this@DocumentScannerActivity).apply {
                text = "🔦"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, 0, dpToPx(6), 0)
            }
            qrTorchLabel = TextView(this@DocumentScannerActivity).apply {
                text = "Turn light on"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            addView(icon)
            addView(qrTorchLabel)

            setOnClickListener {
                isTorchOn = !isTorchOn
                cameraControl?.enableTorch(isTorchOn)
                qrTorchLabel.text = if (isTorchOn) "Turn light off" else "Turn light on"
            }
        }
    }

    private fun createIdCardIntroCard(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                dpToPx(320),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dpToPx(70)
            }
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = if (scanMode == "idcard" && !isIdCardLiveScanning && capturedPaths.isEmpty()) View.VISIBLE else View.GONE

            val paperFrame = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(310)
                )
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dpToPx(18), dpToPx(14), dpToPx(18), dpToPx(14))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dpToPx(12).toFloat()
                }

                val tag = TextView(this@DocumentScannerActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = Gravity.END
                        bottomMargin = dpToPx(6)
                    }
                    text = "A4 paper example"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setPadding(dpToPx(8), dpToPx(2), dpToPx(8), dpToPx(2))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#666666"))
                        cornerRadius = dpToPx(10).toFloat()
                    }
                }
                addView(tag)

                val frontCard = LinearLayout(this@DocumentScannerActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dpToPx(200), dpToPx(88)).apply {
                        bottomMargin = dpToPx(12)
                    }
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#B2DFDB"))
                        cornerRadius = dpToPx(8).toFloat()
                    }
                    val t = TextView(this@DocumentScannerActivity).apply {
                        text = "🪪 ID CARD (FRONT)"
                        setTextColor(Color.parseColor("#004D40"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    addView(t)
                }
                addView(frontCard)

                val backCard = LinearLayout(this@DocumentScannerActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dpToPx(200), dpToPx(88)).apply {
                        bottomMargin = dpToPx(10)
                    }
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#CFD8DC"))
                        cornerRadius = dpToPx(8).toFloat()
                    }
                    val t = TextView(this@DocumentScannerActivity).apply {
                        text = "💳 ID CARD (BACK)"
                        setTextColor(Color.parseColor("#37474F"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    addView(t)
                }
                addView(backCard)

                val desc = TextView(this@DocumentScannerActivity).apply {
                    text = "A must-have feature! You can make a 2-sided e-copy of an ID card in 1 min. 100% ready for printing. Watermark protection is also available. Store only, the content will not be automatically recognized"
                    setTextColor(Color.parseColor("#666666"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    gravity = Gravity.CENTER
                }
                addView(desc)
            }
            addView(paperFrame)

            val makeBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(44)
                ).apply {
                    topMargin = dpToPx(14)
                }
                gravity = Gravity.CENTER
                text = "Make it now"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00C853"))
                    cornerRadius = dpToPx(8).toFloat()
                }
                setOnClickListener {
                    isIdCardLiveScanning = true
                    idCardIntroCard.visibility = View.GONE
                    frameGuideView.invalidate()
                    val msg = when (idCardSubMode) {
                        "single" -> "Position ID Card"
                        "passport" -> "Position Passport Page"
                        else -> "Position Front Side of ID Card"
                    }
                    Toast.makeText(this@DocumentScannerActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
            addView(makeBtn)

            val subModesRow = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(14)
                }
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

            // 1. Single Side
            val singleItem = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(76), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dpToPx(16)
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener {
                    idCardSubMode = "single"
                    updateIdCardSubModesUi()
                }
            }
            singleSideBox = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(56), dpToPx(40))
                val icon = TextView(this@DocumentScannerActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    gravity = Gravity.CENTER
                    text = "🪪"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                }
                addView(icon)
            }
            singleSideLabel = TextView(this@DocumentScannerActivity).apply {
                text = "Single Side"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                gravity = Gravity.CENTER
            }
            singleItem.addView(singleSideBox)
            singleItem.addView(singleSideLabel)
            subModesRow.addView(singleItem)

            // 2. ID Card
            val idCardItem = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(76), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dpToPx(16)
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener {
                    idCardSubMode = "idcard"
                    updateIdCardSubModesUi()
                }
            }
            idCardBox = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(56), dpToPx(40))
                val icon = TextView(this@DocumentScannerActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    gravity = Gravity.CENTER
                    text = "📑"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                }
                addView(icon)
            }
            idCardLabel = TextView(this@DocumentScannerActivity).apply {
                text = "ID Card"
                setTextColor(Color.parseColor("#00C853"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }
            idCardItem.addView(idCardBox)
            idCardItem.addView(idCardLabel)
            subModesRow.addView(idCardItem)

            // 3. Passport
            val passportItem = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(76), ViewGroup.LayoutParams.WRAP_CONTENT)
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener {
                    idCardSubMode = "passport"
                    updateIdCardSubModesUi()
                }
            }
            passportBox = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(56), dpToPx(40))
                val icon = TextView(this@DocumentScannerActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    gravity = Gravity.CENTER
                    text = "📘"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                }
                addView(icon)
            }
            passportLabel = TextView(this@DocumentScannerActivity).apply {
                text = "Passport"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                gravity = Gravity.CENTER
            }
            passportItem.addView(passportBox)
            passportItem.addView(passportLabel)
            subModesRow.addView(passportItem)

            addView(subModesRow)
            updateIdCardSubModesUi()
        }
    }

    private fun updateIdCardSubModesUi() {
        val greenColor = Color.parseColor("#00C853")
        val normalBg = GradientDrawable().apply {
            setColor(Color.parseColor("#2A2C32"))
            cornerRadius = dpToPx(4).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#444444"))
        }
        val activeBg = GradientDrawable().apply {
            setColor(Color.parseColor("#2A2C32"))
            cornerRadius = dpToPx(4).toFloat()
            setStroke(dpToPx(2), greenColor)
        }

        singleSideBox.background = if (idCardSubMode == "single") activeBg else normalBg
        singleSideLabel.setTextColor(if (idCardSubMode == "single") greenColor else Color.WHITE)
        singleSideLabel.typeface = if (idCardSubMode == "single") Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        idCardBox.background = if (idCardSubMode == "idcard") activeBg else normalBg
        idCardLabel.setTextColor(if (idCardSubMode == "idcard") greenColor else Color.WHITE)
        idCardLabel.typeface = if (idCardSubMode == "idcard") Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        passportBox.background = if (idCardSubMode == "passport") activeBg else normalBg
        passportLabel.setTextColor(if (idCardSubMode == "passport") greenColor else Color.WHITE)
        passportLabel.typeface = if (idCardSubMode == "passport") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun createBottomSection(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dpToPx(20)
            }
            orientation = LinearLayout.VERTICAL

            val modeBar = createModeSelectorBar()
            addView(modeBar)

            captureRow = createCaptureRow()
            addView(captureRow)
        }
    }

    private fun createModeSelectorBar(): View {
        val scroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(42)
            ).apply {
                bottomMargin = dpToPx(8)
            }
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val container = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(24), 0, dpToPx(24), 0)
        }

        for ((id, label) in modes) {
            val pill = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dpToPx(14)
                    marginEnd = dpToPx(14)
                }
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)

                setOnClickListener {
                    selectMode(id)
                }
            }
            modePills[id] = pill
            container.addView(pill)
        }

        updateModePillsUi()
        scroll.addView(container)
        return scroll
    }

    private fun selectMode(newMode: String) {
        if (scanMode == newMode) return
        scanMode = newMode
        updateModePillsUi()
        updateTopBarUi()

        searchingDocPill.visibility = if (scanMode == "doc" && capturedPaths.isEmpty()) View.VISIBLE else View.GONE
        bookInstructionText.visibility = if (scanMode == "book") View.VISIBLE else View.GONE
        qrTorchButton.visibility = if (scanMode == "qrcode") View.VISIBLE else View.GONE
        idCardIntroCard.visibility = if (scanMode == "idcard" && !isIdCardLiveScanning && capturedPaths.isEmpty()) View.VISIBLE else View.GONE

        frameGuideView.invalidate()
        updateCaptureRowUi()

        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(30)
            }
        } catch (_: Exception) {}
    }

    private fun updateModePillsUi() {
        for ((id, pill) in modePills) {
            val isSelected = id == scanMode
            if (isSelected) {
                pill.setTextColor(Color.parseColor("#00C853"))
                pill.typeface = Typeface.DEFAULT_BOLD
            } else {
                pill.setTextColor(Color.parseColor("#CCCCCC"))
                pill.typeface = Typeface.DEFAULT
            }
            pill.background = null
        }
    }

    private fun createCaptureRow(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(90)
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(24), 0, dpToPx(24), 0)

            leftActionButton = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(60), dpToPx(60))
            }
            addView(leftActionButton)

            shutterContainer = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }

            shutterOuterRing = FrameLayout(this@DocumentScannerActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    dpToPx(76),
                    dpToPx(76),
                    Gravity.CENTER
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(dpToPx(4), Color.WHITE)
                }

                val shutterInnerBtn = View(this@DocumentScannerActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        dpToPx(62),
                        dpToPx(62),
                        Gravity.CENTER
                    )
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.WHITE)
                    }
                }
                addView(shutterInnerBtn)

                setOnClickListener { takePhoto() }
            }
            shutterContainer.addView(shutterOuterRing)
            addView(shutterContainer)

            rightActionButton = LinearLayout(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(rightActionButton)

            updateCaptureRowUi()
        }
    }

    private fun updateCaptureRowUi() {
        leftActionButton.removeAllViews()
        rightActionButton.removeAllViews()

        if (scanMode == "qrcode") {
            shutterContainer.visibility = View.INVISIBLE
            rightActionButton.visibility = View.INVISIBLE
        } else {
            shutterContainer.visibility = View.VISIBLE
            rightActionButton.visibility = View.VISIBLE
        }

        if (capturedPaths.isEmpty()) {
            val closeBtn = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                text = "✕"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                setOnClickListener { handleExit() }
            }
            leftActionButton.addView(closeBtn)

            val importBtn = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(55), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dpToPx(10)
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setOnClickListener { pickFromGallery() }

                val icon = TextView(this@DocumentScannerActivity).apply {
                    text = "🖼"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                }
                val label = TextView(this@DocumentScannerActivity).apply {
                    text = "Import"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                }
                addView(icon)
                addView(label)
            }
            rightActionButton.addView(importBtn)

            val importFilesBtn = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(60), ViewGroup.LayoutParams.WRAP_CONTENT)
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setOnClickListener { pickFromGallery() }

                val icon = TextView(this@DocumentScannerActivity).apply {
                    text = "📄↩"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                }
                val label = TextView(this@DocumentScannerActivity).apply {
                    text = "Import Files"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                }
                addView(icon)
                addView(label)
            }
            rightActionButton.addView(importFilesBtn)
        } else {
            val undoBtn = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                text = "↶"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                setOnClickListener {
                    if (capturedPaths.isNotEmpty()) {
                        val last = capturedPaths.removeAt(capturedPaths.size - 1)
                        try { File(last).delete() } catch (_: Exception) {}
                        Toast.makeText(this@DocumentScannerActivity, "Removed last capture", Toast.LENGTH_SHORT).show()
                        updateCaptureRowUi()
                        frameGuideView.invalidate()
                    }
                }
            }
            leftActionButton.addView(undoBtn)

            val thumbContainer = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(48), dpToPx(48))
                setOnClickListener { onThumbOrProceedClicked() }
            }

            thumbnailImage = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#333333"))
                    cornerRadius = dpToPx(6).toFloat()
                    setStroke(dpToPx(1), Color.WHITE)
                }
            }
            thumbContainer.addView(thumbnailImage)

            counterBadgeText = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    dpToPx(20),
                    dpToPx(20),
                    Gravity.TOP or Gravity.END
                )
                gravity = Gravity.CENTER
                text = "${capturedPaths.size}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#00C853"))
                }
            }
            thumbContainer.addView(counterBadgeText)
            rightActionButton.addView(thumbContainer)

            val arrowNext = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dpToPx(26),
                    ViewGroup.LayoutParams.MATCH_PARENT
                ).apply {
                    marginStart = dpToPx(6)
                }
                gravity = Gravity.CENTER
                text = "›"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                setOnClickListener { onThumbOrProceedClicked() }
            }
            rightActionButton.addView(arrowNext)

            if (capturedPaths.isNotEmpty()) {
                val lastPath = capturedPaths.last()
                try {
                    val bmp = BitmapFactory.decodeFile(lastPath)
                    thumbnailImage.setImageBitmap(bmp)
                } catch (_: Exception) {}
            }
        }
    }

    private fun onThumbOrProceedClicked() {
        if (capturedPaths.isEmpty()) return
        if (scanMode == "idcard" && capturedPaths.size >= 2) {
            createAndSaveIdCardPdf(capturedPaths[0], capturedPaths[1])
        } else {
            showReviewScreen()
        }
    }

    private fun createDocumentFrameGuide(): View {
        return object : View(this) {
            private var laserYRatio = 0.1f

            init {
                qrLaserAnimator = ValueAnimator.ofFloat(0.08f, 0.92f).apply {
                    duration = 1800
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        laserYRatio = it.animatedValue as Float
                        if (scanMode == "qrcode") {
                            invalidate()
                        }
                    }
                    start()
                }
            }

            private val greenFramePaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(3).toFloat()
            }

            private val greenFillPaint = Paint().apply {
                color = Color.parseColor("#1800C853")
                style = Paint.Style.FILL
            }

            private val cornerRingPaint = Paint().apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            private val cornerCenterPaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.FILL
            }

            private val greenDashedPaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(3).toFloat()
                pathEffect = DashPathEffect(floatArrayOf(30f, 20f), 0f)
            }

            private val cornerPaint = Paint().apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(4).toFloat()
            }

            private val qrLaserPaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(3).toFloat()
                maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat()
                val h = height.toFloat()

                // Real-Time 4-Corner Edge Tracking Overlay with Anchor Pins
                if (isDocumentDetected && scanMode != "qrcode") {
                    val polyPath = Path().apply {
                        moveTo(smoothedCorners[0].x, smoothedCorners[0].y)
                        lineTo(smoothedCorners[1].x, smoothedCorners[1].y)
                        lineTo(smoothedCorners[2].x, smoothedCorners[2].y)
                        lineTo(smoothedCorners[3].x, smoothedCorners[3].y)
                        close()
                    }
                    canvas.drawPath(polyPath, greenFillPaint)
                    canvas.drawPath(polyPath, greenFramePaint)

                    val ringR = dpToPx(9).toFloat()
                    val dotR = dpToPx(5).toFloat()
                    for (c in smoothedCorners) {
                        canvas.drawCircle(c.x, c.y, ringR, cornerRingPaint)
                        canvas.drawCircle(c.x, c.y, dotR, cornerCenterPaint)
                    }
                    return
                }

                when (scanMode) {
                    "book" -> {
                        val centerY = h / 2f
                        canvas.drawLine(0f, centerY, w, centerY, greenDashedPaint)
                    }
                    "qrcode" -> {
                        val size = dpToPx(240).toFloat()
                        val left = (w - size) / 2f
                        val right = left + size
                        val top = (h - size) / 2f - dpToPx(30)
                        val bottom = top + size
                        val cLen = dpToPx(30).toFloat()

                        canvas.drawLine(left, top, left + cLen, top, cornerPaint)
                        canvas.drawLine(left, top, left, top + cLen, cornerPaint)
                        canvas.drawLine(right, top, right - cLen, top, cornerPaint)
                        canvas.drawLine(right, top, right, top + cLen, cornerPaint)
                        canvas.drawLine(left, bottom, left + cLen, bottom, cornerPaint)
                        canvas.drawLine(left, bottom, left, bottom - cLen, cornerPaint)
                        canvas.drawLine(right, bottom, right - cLen, bottom, cornerPaint)
                        canvas.drawLine(right, bottom, right, bottom - cLen, cornerPaint)

                        val laserY = top + size * laserYRatio
                        canvas.drawLine(left + dpToPx(8), laserY, right - dpToPx(8), laserY, qrLaserPaint)
                    }
                    "idcard" -> {
                        if (isIdCardLiveScanning) {
                            val cardW = w - dpToPx(36).toFloat() * 2
                            val cardH = cardW / 1.586f
                            val top = (h - cardH) / 2f - dpToPx(20)
                            val bottom = top + cardH
                            val left = (w - cardW) / 2f
                            val right = left + cardW
                            canvas.drawRect(left, top, right, bottom, greenFramePaint)
                        }
                    }
                    else -> {
                        val marginH = dpToPx(22).toFloat()
                        val docW = w - marginH * 2
                        val docH = docW * 1.414f
                        val top = (h - docH) / 2f - dpToPx(20)
                        val bottom = top + docH
                        val left = marginH
                        val right = left + docW

                        canvas.drawRect(left, top, right, bottom, greenFramePaint)
                    }
                }
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    private fun createGridOverlay(): View {
        return object : View(this) {
            private val gridPaint = Paint().apply {
                color = Color.parseColor("#44FFFFFF")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(1).toFloat()
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat()
                val h = height.toFloat()
                canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
                canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
                canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
                canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    private fun setupGestures(view: View) {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val currentZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                    val delta = detector.scaleFactor
                    cameraControl?.setZoomRatio(currentZoom * delta)
                    return true
                }
            }
        )

        view.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scaleDetector.isInProgress) {
                val factory = previewView.meteringPointFactory
                val point = factory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point).build()
                cameraControl?.startFocusAndMetering(action)
            }
            true
        }
    }

    private fun cycleFlashMode() {
        val capture = imageCapture ?: return
        flashModeIndex = (flashModeIndex + 1) % 4
        when (flashModeIndex) {
            0 -> {
                capture.flashMode = ImageCapture.FLASH_MODE_AUTO
                cameraControl?.enableTorch(false)
                flashButtonText.text = "⚡A"
            }
            1 -> {
                capture.flashMode = ImageCapture.FLASH_MODE_ON
                cameraControl?.enableTorch(false)
                flashButtonText.text = "⚡"
            }
            2 -> {
                capture.flashMode = ImageCapture.FLASH_MODE_OFF
                cameraControl?.enableTorch(true)
                flashButtonText.text = "⚡ Torch"
            }
            3 -> {
                capture.flashMode = ImageCapture.FLASH_MODE_OFF
                cameraControl?.enableTorch(false)
                flashButtonText.text = "⚡ Off"
            }
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(ImageCapture.FLASH_MODE_AUTO)
                .build()

            imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build().also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        analyzeFrameForDocument(imageProxy)
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    cameraSelector,
                    preview,
                    imageCapture,
                    imageAnalysis
                )
                cameraControl = camera?.cameraControl
            } catch (exc: Exception) {
                Toast.makeText(this, "Failed to start camera: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // =========================================================================
    // ROBUST HIGH-PRECISION CORNER DETECTION & SMART SCANNING
    // =========================================================================
    private fun analyzeFrameForDocument(imageProxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (isCapturing || (scanMode == "idcard" && !isIdCardLiveScanning) || now - lastAnalysisTimestamp < 60) {
                imageProxy.close()
                return
            }
            lastAnalysisTimestamp = now

            if (scanMode == "qrcode") {
                val mediaImage = imageProxy.image
                if (mediaImage != null && !isQrResultDialogShowing) {
                    val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                    val scanner = BarcodeScanning.getClient()
                    scanner.process(inputImage)
                        .addOnSuccessListener { barcodes ->
                            if (barcodes.isNotEmpty() && !isQrResultDialogShowing) {
                                val first = barcodes[0]
                                val rawValue = first.rawValue ?: first.displayValue ?: ""
                                if (rawValue.isNotEmpty()) {
                                    isQrResultDialogShowing = true
                                    runOnUiThread {
                                        showQrResultDialog(rawValue)
                                    }
                                }
                            }
                        }
                        .addOnCompleteListener {
                            imageProxy.close()
                        }
                    return
                }
                imageProxy.close()
                return
            }

            val plane = imageProxy.planes[0]
            val buffer = plane.buffer
            val width = imageProxy.width
            val height = imageProxy.height
            val rowStride = plane.rowStride

            val yMat = Mat(height, width, CvType.CV_8UC1)
            if (rowStride == width) {
                val bytes = ByteArray(width * height)
                buffer.get(bytes)
                yMat.put(0, 0, bytes)
            } else {
                val row = ByteArray(width)
                for (r in 0 until height) {
                    buffer.position(r * rowStride)
                    buffer.get(row, 0, width)
                    yMat.put(r, 0, row)
                }
            }

            val rot = imageProxy.imageInfo.rotationDegrees
            val rotatedMat = Mat()
            when (rot) {
                90 -> Core.rotate(yMat, rotatedMat, Core.ROTATE_90_CLOCKWISE)
                180 -> Core.rotate(yMat, rotatedMat, Core.ROTATE_180)
                270 -> Core.rotate(yMat, rotatedMat, Core.ROTATE_90_COUNTERCLOCKWISE)
                else -> yMat.copyTo(rotatedMat)
            }
            yMat.release()

            val rotW = rotatedMat.cols().toFloat()
            val rotH = rotatedMat.rows().toFloat()
            val detectedCvCorners = detectDocumentCornersWithOpenCV(rotatedMat)
            rotatedMat.release()

            val viewW = previewView.width.toFloat()
            val viewH = previewView.height.toFloat()

            if (detectedCvCorners != null && detectedCvCorners.size == 4 && viewW > 0f && viewH > 0f) {
                val scale = Math.max(viewW / rotW, viewH / rotH)
                val scaledW = rotW * scale
                val scaledH = rotH * scale
                val offsetX = (viewW - scaledW) / 2f
                val offsetY = (viewH - scaledH) / 2f

                val finalTL = CornerPoint(offsetX + detectedCvCorners[0].x.toFloat() * scale, offsetY + detectedCvCorners[0].y.toFloat() * scale)
                val finalTR = CornerPoint(offsetX + detectedCvCorners[1].x.toFloat() * scale, offsetY + detectedCvCorners[1].y.toFloat() * scale)
                val finalBR = CornerPoint(offsetX + detectedCvCorners[2].x.toFloat() * scale, offsetY + detectedCvCorners[2].y.toFloat() * scale)
                val finalBL = CornerPoint(offsetX + detectedCvCorners[3].x.toFloat() * scale, offsetY + detectedCvCorners[3].y.toFloat() * scale)

                val topW = Math.hypot((finalTR.x - finalTL.x).toDouble(), (finalTR.y - finalTL.y).toDouble())
                val botW = Math.hypot((finalBR.x - finalBL.x).toDouble(), (finalBR.y - finalBL.y).toDouble())
                val leftH = Math.hypot((finalBL.x - finalTL.x).toDouble(), (finalBL.y - finalTL.y).toDouble())
                val rightH = Math.hypot((finalBR.x - finalTR.x).toDouble(), (finalBR.y - finalTR.y).toDouble())
                val avgW = (topW + botW) / 2.0
                val avgH = (leftH + rightH) / 2.0

                val isProperSize = avgW >= viewW * 0.20 && avgH >= viewH * 0.14
                val isProperAspect = (avgW / avgH) in 0.30..3.0
                val margin = dpToPx(10).toFloat()
                val isFullyInFrame = finalTL.x >= margin && finalTL.y >= margin &&
                                     finalTR.x <= viewW - margin && finalTR.y >= margin &&
                                     finalBR.x <= viewW - margin && finalBR.y <= viewH - margin &&
                                     finalBL.x >= margin && finalBL.y <= viewH - margin

                val movement = if (isDocumentDetected) {
                    Math.max(
                        Math.max(Math.hypot((finalTL.x - smoothedCorners[0].x).toDouble(), (finalTL.y - smoothedCorners[0].y).toDouble()),
                                 Math.hypot((finalTR.x - smoothedCorners[1].x).toDouble(), (finalTR.y - smoothedCorners[1].y).toDouble())),
                        Math.max(Math.hypot((finalBR.x - smoothedCorners[2].x).toDouble(), (finalBR.y - smoothedCorners[2].y).toDouble()),
                                 Math.hypot((finalBL.x - smoothedCorners[3].x).toDouble(), (finalBL.y - smoothedCorners[3].y).toDouble()))
                    )
                } else 999.0

                val alpha = 0.40f
                if (!isDocumentDetected) {
                    smoothedCorners[0].x = finalTL.x; smoothedCorners[0].y = finalTL.y
                    smoothedCorners[1].x = finalTR.x; smoothedCorners[1].y = finalTR.y
                    smoothedCorners[2].x = finalBR.x; smoothedCorners[2].y = finalBR.y
                    smoothedCorners[3].x = finalBL.x; smoothedCorners[3].y = finalBL.y
                } else {
                    smoothedCorners[0].x = smoothedCorners[0].x * (1 - alpha) + finalTL.x * alpha
                    smoothedCorners[0].y = smoothedCorners[0].y * (1 - alpha) + finalTL.y * alpha
                    smoothedCorners[1].x = smoothedCorners[1].x * (1 - alpha) + finalTR.x * alpha
                    smoothedCorners[1].y = smoothedCorners[1].y * (1 - alpha) + finalTR.y * alpha
                    smoothedCorners[2].x = smoothedCorners[2].x * (1 - alpha) + finalBR.x * alpha
                    smoothedCorners[2].y = smoothedCorners[2].y * (1 - alpha) + finalBR.y * alpha
                    smoothedCorners[3].x = smoothedCorners[3].x * (1 - alpha) + finalBL.x * alpha
                    smoothedCorners[3].y = smoothedCorners[3].y * (1 - alpha) + finalBL.y * alpha
                }

                isDocumentDetected = true

                runOnUiThread {
                    frameGuideView.invalidate()

                    if (!isProperSize || !isProperAspect || !isFullyInFrame) {
                        stableDetectionFrames = 0
                        searchingDocPill.text = "Fit full document inside screen"
                        searchingDocPill.visibility = View.VISIBLE
                    } else if (movement > 9.0) {
                        stableDetectionFrames = 0
                        searchingDocPill.text = if (isAutoCaptureEnabled) "Hold device steady..." else "Document Detected • Tap Shutter"
                        searchingDocPill.visibility = View.VISIBLE
                    } else {
                        stableDetectionFrames++
                        if (isAutoCaptureEnabled) {
                            if (stableDetectionFrames < 14) {
                                searchingDocPill.text = "Hold Steady... 1s"
                            } else if (stableDetectionFrames < 26) {
                                searchingDocPill.text = "Ready! Capturing..."
                            } else if (stableDetectionFrames >= 26 && !isCapturing && !isAutoCaptureTriggered) {
                                isAutoCaptureTriggered = true
                                takePhoto()
                            }
                            searchingDocPill.visibility = View.VISIBLE
                        } else {
                            searchingDocPill.text = "Page Ready • Tap Shutter Button"
                            searchingDocPill.visibility = View.VISIBLE
                        }
                    }
                }
            } else {
                stableDetectionFrames = 0
                isAutoCaptureTriggered = false
                if (isDocumentDetected) {
                    isDocumentDetected = false
                    runOnUiThread {
                        frameGuideView.invalidate()
                        if (capturedPaths.isEmpty()) {
                            searchingDocPill.text = "Searching doc..."
                            searchingDocPill.visibility = View.VISIBLE
                        } else {
                            searchingDocPill.visibility = View.GONE
                        }
                    }
                }
            }
        } catch (_: Exception) {} finally {
            imageProxy.close()
        }
    }

    // =========================================================================
    // OPENCV HIGH-RES PHOTO CORNER DETECTION & PERSPECTIVE WARP
    // =========================================================================
    private fun cropAndEnhancePhoto(originalFile: File): File {
        return try {
            val bmp = BitmapFactory.decodeFile(originalFile.absolutePath) ?: return originalFile
            val exif = try { ExifInterface(originalFile.absolutePath) } catch (_: Exception) { null }
            val rot = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                ?: ExifInterface.ORIENTATION_NORMAL
            val exifMatrix = Matrix()
            when (rot) {
                ExifInterface.ORIENTATION_ROTATE_90 -> exifMatrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> exifMatrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> exifMatrix.postRotate(270f)
            }
            val baseBmp = if (!exifMatrix.isIdentity) {
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, exifMatrix, true)
                bmp.recycle()
                rotated
            } else {
                bmp
            }

            // Convert to OpenCV Mat for high-res edge detection and perspective warping
            val highResMat = Mat()
            Utils.bitmapToMat(baseBmp, highResMat)
            val grayMat = Mat()
            Imgproc.cvtColor(highResMat, grayMat, Imgproc.COLOR_RGBA2GRAY)

            val detectedCorners = detectDocumentCornersWithOpenCV(grayMat)
            grayMat.release()

            val croppedBmp: Bitmap
            if (detectedCorners != null && detectedCorners.size == 4) {
                val pTL = detectedCorners[0]
                val pTR = detectedCorners[1]
                val pBR = detectedCorners[2]
                val pBL = detectedCorners[3]

                val widthA = Math.hypot(pBR.x - pBL.x, pBR.y - pBL.y)
                val widthB = Math.hypot(pTR.x - pTL.x, pTR.y - pTL.y)
                val targetW = Math.max(widthA, widthB).coerceAtLeast(300.0)

                val heightA = Math.hypot(pTR.x - pBR.x, pTR.y - pBR.y)
                val heightB = Math.hypot(pTL.x - pBL.x, pTL.y - pBL.y)
                val targetH = Math.max(heightA, heightB).coerceAtLeast(300.0)

                val srcMat = MatOfPoint2f(pTL, pTR, pBR, pBL)
                val dstMat = MatOfPoint2f(
                    CvPoint(0.0, 0.0),
                    CvPoint(targetW - 1.0, 0.0),
                    CvPoint(targetW - 1.0, targetH - 1.0),
                    CvPoint(0.0, targetH - 1.0)
                )

                val perspectiveMatrix = Imgproc.getPerspectiveTransform(srcMat, dstMat)
                val warpedMat = Mat()
                Imgproc.warpPerspective(highResMat, warpedMat, perspectiveMatrix, CvSize(targetW, targetH))

                val result = Bitmap.createBitmap(targetW.toInt(), targetH.toInt(), Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(warpedMat, result)

                warpedMat.release()
                perspectiveMatrix.release()
                srcMat.release()
                dstMat.release()
                baseBmp.recycle()
                croppedBmp = result
            } else {
                croppedBmp = baseBmp
            }
            highResMat.release()

            // Save cropped image
            val croppedFile = File(cacheDir, "scan_crop_${System.currentTimeMillis()}.jpg")
            FileOutputStream(croppedFile).use { out ->
                croppedBmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            croppedBmp.recycle()
            try { originalFile.delete() } catch (_: Exception) {}
            croppedFile
        } catch (_: Exception) {
            originalFile
        }
    }

    private fun detectDocumentCornersWithOpenCV(grayMat: Mat): Array<CvPoint>? {
        return try {
            val origW = grayMat.cols().toDouble()
            val origH = grayMat.rows().toDouble()
            if (origW < 50.0 || origH < 50.0) return null

            val targetW = 400.0
            val scale = targetW / origW
            val targetH = origH * scale
            val smallGray = Mat()
            Imgproc.resize(grayMat, smallGray, CvSize(targetW, targetH), 0.0, 0.0, Imgproc.INTER_AREA)

            val blurred = Mat()
            Imgproc.GaussianBlur(smallGray, blurred, CvSize(5.0, 5.0), 0.0)

            // 1. Canny edge detection
            val edges = Mat()
            Imgproc.Canny(blurred, edges, 40.0, 120.0)
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, CvSize(3.0, 3.0))
            Imgproc.dilate(edges, edges, kernel)

            val totalArea = targetW * targetH

            fun findBestPolygon(edgeOrThreshMat: Mat): MatOfPoint2f? {
                val contours = ArrayList<MatOfPoint>()
                val hierarchy = Mat()
                Imgproc.findContours(edgeOrThreshMat, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
                hierarchy.release()

                var candidateQuad: MatOfPoint2f? = null
                var curMaxArea = 0.0

                for (c in contours) {
                    val area = Imgproc.contourArea(c)
                    if (area < totalArea * 0.08 || area > totalArea * 0.98) {
                        c.release()
                        continue
                    }
                    val c2f = MatOfPoint2f(*c.toArray())
                    val peri = Imgproc.arcLength(c2f, true)

                    var quadFound: MatOfPoint2f? = null
                    for (epsRatio in doubleArrayOf(0.015, 0.02, 0.03, 0.04, 0.05)) {
                        val approx = MatOfPoint2f()
                        Imgproc.approxPolyDP(c2f, approx, epsRatio * peri, true)
                        if (approx.total() == 4L) {
                            val mop = MatOfPoint(*approx.toArray())
                            if (Imgproc.isContourConvex(mop)) {
                                quadFound = approx
                                mop.release()
                                break
                            }
                            mop.release()
                        }
                        approx.release()
                    }

                    if (quadFound != null && area > curMaxArea) {
                        candidateQuad?.release()
                        candidateQuad = quadFound
                        curMaxArea = area
                    }
                    c2f.release()
                    c.release()
                }
                return candidateQuad
            }

            var bestQuad = findBestPolygon(edges)
            edges.release()

            // 2. Fallback to Otsu threshold if Canny has broken lines
            if (bestQuad == null) {
                val thresh = Mat()
                Imgproc.threshold(blurred, thresh, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, CvSize(7.0, 7.0))
                val morphed = Mat()
                Imgproc.morphologyEx(thresh, morphed, Imgproc.MORPH_CLOSE, closeKernel)
                bestQuad = findBestPolygon(morphed)
                thresh.release()
                closeKernel.release()
                morphed.release()
            }

            blurred.release()
            smallGray.release()
            kernel.release()

            if (bestQuad == null) return null

            val pts = bestQuad.toArray()
            bestQuad.release()
            if (pts.size != 4) return null

            val unscaled = Array(4) { i ->
                CvPoint(pts[i].x / scale, pts[i].y / scale)
            }

            orderCvPoints(unscaled)
        } catch (_: Exception) {
            null
        }
    }

    private fun orderCvPoints(pts: Array<CvPoint>): Array<CvPoint> {
        if (pts.size != 4) return pts
        var cx = 0.0
        var cy = 0.0
        for (p in pts) {
            cx += p.x
            cy += p.y
        }
        cx /= 4.0
        cy /= 4.0

        val sortedClockwise = pts.sortedBy { Math.atan2(it.y - cy, it.x - cx) }

        var tlIdx = 0
        var minSum = Double.MAX_VALUE
        for (i in 0 until 4) {
            val sum = sortedClockwise[i].x + sortedClockwise[i].y
            if (sum < minSum) {
                minSum = sum
                tlIdx = i
            }
        }

        return Array(4) { i ->
            sortedClockwise[(tlIdx + i) % 4]
        }
    }

    private fun showQrResultDialog(content: String) {
        if (isFinishing || isDestroyed) return
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(70)
            }
        } catch (_: Exception) {}

        val builder = AlertDialog.Builder(this)
            .setTitle("QR Code Detected")
            .setMessage(content)
            .setPositiveButton("Copy Text") { dialog, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("QR Code", content))
                Toast.makeText(this, "Copied to clipboard!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                isQrResultDialogShowing = false
            }
            .setNegativeButton("Scan Again") { dialog, _ ->
                dialog.dismiss()
                isQrResultDialogShowing = false
            }

        if (content.startsWith("http://") || content.startsWith("https://")) {
            builder.setNeutralButton("Open Link") { dialog, _ ->
                dialog.dismiss()
                isQrResultDialogShowing = false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(content)))
                } catch (e: Exception) {
                    Toast.makeText(this, "Cannot open URL: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val dialog = builder.create()
        dialog.setOnDismissListener { isQrResultDialogShowing = false }
        dialog.show()
    }

    private fun extractTextAndShowDialog(photoFile: File) {
        val bmp = BitmapFactory.decodeFile(photoFile.absolutePath) ?: return
        val image = InputImage.fromBitmap(bmp, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val text = visionText.text
                if (text.isNullOrBlank()) {
                    Toast.makeText(this, "No readable text detected in photo", Toast.LENGTH_LONG).show()
                    showReviewScreen()
                } else {
                    showExtractedTextDialog(text)
                }
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, "OCR failed: ${e.message}", Toast.LENGTH_SHORT).show()
                showReviewScreen()
            }
    }

    private fun showExtractedTextDialog(text: String) {
        if (isFinishing || isDestroyed) return
        val scrollView = ScrollView(this).apply {
            setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8))
        }
        val textView = TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
        }
        scrollView.addView(textView)

        AlertDialog.Builder(this)
            .setTitle("Extracted Text (OCR)")
            .setView(scrollView)
            .setPositiveButton("Copy Text") { dialog, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Extracted Text", text))
                Toast.makeText(this, "Text copied to clipboard!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                showReviewScreen()
            }
            .setNegativeButton("Done") { dialog, _ ->
                dialog.dismiss()
                showReviewScreen()
            }
            .show()
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        if (isCapturing) return
        isCapturing = true

        triggerCaptureFeedback()

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val photoFile = File(cacheDir, "raw_${timeStamp}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val processedFile = cropAndEnhancePhoto(photoFile)
                    runOnUiThread {
                        isCapturing = false
                        isAutoCaptureTriggered = false
                        stableDetectionFrames = 0
                        capturedPaths.add(processedFile.absolutePath)
                        searchingDocPill.visibility = View.GONE
                        updateCaptureRowUi()
                        frameGuideView.invalidate()

                        if (scanMode == "idcard") {
                            if (idCardSubMode == "single" || idCardSubMode == "passport") {
                                onThumbOrProceedClicked()
                            } else {
                                if (capturedPaths.size == 1) {
                                    Toast.makeText(this@DocumentScannerActivity, "🪪 Front Saved! Now point camera at Back Side", Toast.LENGTH_LONG).show()
                                } else if (capturedPaths.size >= 2) {
                                    onThumbOrProceedClicked()
                                }
                            }
                        } else if (scanMode == "totext") {
                            extractTextAndShowDialog(processedFile)
                        }
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    runOnUiThread {
                        isCapturing = false
                        isAutoCaptureTriggered = false
                        Toast.makeText(this@DocumentScannerActivity, "Photo capture failed: ${exc.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    private fun triggerCaptureFeedback() {
        flashOverlay.visibility = View.VISIBLE
        val anim = AlphaAnimation(1f, 0f).apply {
            duration = 180
            setAnimationListener(object : Animation.AnimationListener {
                override fun onAnimationStart(animation: Animation?) {}
                override fun onAnimationEnd(animation: Animation?) {
                    flashOverlay.visibility = View.GONE
                }
                override fun onAnimationRepeat(animation: Animation?) {}
            })
        }
        flashOverlay.startAnimation(anim)

        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(50)
            }
        } catch (_: Exception) {}
    }

    private fun pickFromGallery() {
        val pickIntent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
            type = "image/*"
        }
        startActivityForResult(pickIntent, REQUEST_GALLERY_PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_GALLERY_PICK && resultCode == Activity.RESULT_OK && data != null) {
            val selectedUri: Uri? = data.data
            if (selectedUri != null) {
                val copiedPath = copyUriToCache(selectedUri)
                if (copiedPath != null) {
                    val processedFile = cropAndEnhancePhoto(File(copiedPath))
                    capturedPaths.add(processedFile.absolutePath)
                    updateCaptureRowUi()
                    frameGuideView.invalidate()
                    onThumbOrProceedClicked()
                }
            }
        }
    }

    private fun copyUriToCache(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val tempFile = File(cacheDir, "imported_${timeStamp}.jpg")
            val outputStream = FileOutputStream(tempFile)
            inputStream.copyTo(outputStream)
            inputStream.close()
            outputStream.close()
            tempFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    // =========================================================================
    // REVIEW & EDIT SCREEN IMPLEMENTATION (Exact OKEN Scanner Image 6)
    // =========================================================================
    private fun createReviewScreen(): FrameLayout {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#18191B"))
        }

        val mainColumn = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.VERTICAL
        }

        val topBar = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(56)
            ).apply {
                topMargin = dpToPx(12)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(16), 0, dpToPx(16), 0)

            val backBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(40), dpToPx(40))
                gravity = Gravity.CENTER
                text = "‹"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                setOnClickListener { hideReviewScreen() }
            }
            addView(backBtn)

            reviewTitleText = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dpToPx(10)
                    marginEnd = dpToPx(10)
                }
                text = documentTitle
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setSingleLine(true)
                setOnClickListener { showEditTitleDialog() }
            }
            addView(reviewTitleText)

            val doneBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(72), dpToPx(34))
                gravity = Gravity.CENTER
                text = "Done"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00C853"))
                    cornerRadius = dpToPx(6).toFloat()
                }
                setOnClickListener { finishAndSavePdf() }
            }
            addView(doneBtn)
        }
        mainColumn.addView(topBar)

        val previewContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                marginStart = dpToPx(24)
                marginEnd = dpToPx(24)
                topMargin = dpToPx(12)
                bottomMargin = dpToPx(6)
            }
        }

        reviewImageView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        previewContainer.addView(reviewImageView)

        val deleteBtn = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                dpToPx(36),
                dpToPx(36),
                Gravity.TOP or Gravity.START
            ).apply {
                topMargin = dpToPx(8)
                marginStart = dpToPx(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#99000000"))
            }
            val trashText = TextView(this@DocumentScannerActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                text = "🗑"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
            addView(trashText)
            setOnClickListener { deleteCurrentPage() }
        }
        previewContainer.addView(deleteBtn)

        mainColumn.addView(previewContainer)

        val pageNavRow = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpToPx(36)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dpToPx(6)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(14), 0, dpToPx(14), 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#44333333"))
                cornerRadius = dpToPx(18).toFloat()
            }

            val prevBtn = TextView(this@DocumentScannerActivity).apply {
                text = "‹"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(dpToPx(8), 0, dpToPx(8), 0)
                setOnClickListener {
                    if (currentReviewIndex > 0) {
                        currentReviewIndex--
                        updateReviewPage()
                    }
                }
            }
            addView(prevBtn)

            reviewPageIndicator = TextView(this@DocumentScannerActivity).apply {
                text = "1/1"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dpToPx(6), 0, dpToPx(6), 0)
            }
            addView(reviewPageIndicator)

            val nextBtn = TextView(this@DocumentScannerActivity).apply {
                text = "›"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(dpToPx(8), 0, dpToPx(8), 0)
                setOnClickListener {
                    if (currentReviewIndex < capturedPaths.size - 1) {
                        currentReviewIndex++
                        updateReviewPage()
                    }
                }
            }
            addView(nextBtn)
        }
        mainColumn.addView(pageNavRow)

        val applyAllRow = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpToPx(30)
            ).apply {
                gravity = Gravity.END
                marginEnd = dpToPx(16)
                bottomMargin = dpToPx(6)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                applyToAllPages = !applyToAllPages
                updateApplyAllUi()
            }

            val label = TextView(this@DocumentScannerActivity).apply {
                text = "Apply to all pages"
                setTextColor(Color.parseColor("#CCCCCC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, dpToPx(8), 0)
            }
            addView(label)

            applyAllCheckbox = TextView(this@DocumentScannerActivity).apply {
                text = "○"
                setTextColor(Color.parseColor("#CCCCCC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
            addView(applyAllCheckbox)
        }
        mainColumn.addView(applyAllRow)

        val filtersBar = createFiltersBar()
        mainColumn.addView(filtersBar)

        val bottomActionsBar = createReviewBottomActionsBar()
        mainColumn.addView(bottomActionsBar)

        root.addView(mainColumn)
        return root
    }

    private fun createFiltersBar(): View {
        val scroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(82)
            ).apply {
                bottomMargin = dpToPx(10)
            }
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val container = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(12), 0, dpToPx(12), 0)
        }

        val filtersList = listOf(
            Triple("no_shadow", "No shadow", true),
            Triple("original", "Original", false),
            Triple("lighten", "Lighten", false),
            Triple("magic", "Magic Color", false),
            Triple("grayscale", "Grayscale", false),
            Triple("bw", "B&W", false)
        )

        for ((id, name, isBeta) in filtersList) {
            val card = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(76), dpToPx(74)).apply {
                    marginStart = dpToPx(5)
                    marginEnd = dpToPx(5)
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#25272B"))
                    cornerRadius = dpToPx(6).toFloat()
                    setStroke(dpToPx(1), Color.parseColor("#383A40"))
                }
                setOnClickListener {
                    applyFilter(id)
                }
            }

            val thumbBox = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(68), dpToPx(42))
                background = GradientDrawable().apply {
                    setColor(when (id) {
                        "magic" -> Color.parseColor("#00C853")
                        "lighten" -> Color.parseColor("#81C784")
                        "grayscale" -> Color.parseColor("#9E9E9E")
                        "bw" -> Color.parseColor("#424242")
                        else -> Color.parseColor("#37474F")
                    })
                    cornerRadius = dpToPx(4).toFloat()
                }

                if (isBeta) {
                    val betaTag = TextView(this@DocumentScannerActivity).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.START
                        )
                        text = "Beta"
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
                        setPadding(dpToPx(4), dpToPx(1), dpToPx(4), dpToPx(1))
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#E53935"))
                            cornerRadius = dpToPx(2).toFloat()
                        }
                    }
                    addView(betaTag)
                }
            }
            card.addView(thumbBox)

            val lbl = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(4)
                }
                text = name
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setSingleLine(true)
            }
            card.addView(lbl)

            filterCards[id] = card
            container.addView(card)
        }

        scroll.addView(container)
        return scroll
    }

    private fun createReviewBottomActionsBar(): LinearLayout {
        return LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(68)
            ).apply {
                bottomMargin = dpToPx(14)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(8), 0, dpToPx(8), 0)

            val actions = listOf(
                Pair("📷↺", "Retake") to { retakeCurrentPage() },
                Pair("📄+", "Add") to { addMorePages() },
                Pair("↺", "Left") to { rotateCurrentPage() },
                Pair("⛶", "Crop") to { openCropEditor() }
            )

            for ((meta, onClick) in actions) {
                val (icon, label) = meta
                val btn = LinearLayout(this@DocumentScannerActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setOnClickListener { onClick() }

                    val iconView = TextView(this@DocumentScannerActivity).apply {
                        text = icon
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    }
                    val labelView = TextView(this@DocumentScannerActivity).apply {
                        text = label
                        setTextColor(Color.parseColor("#CCCCCC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(0, dpToPx(3), 0, 0)
                    }
                    addView(iconView)
                    addView(labelView)
                }
                addView(btn)
            }
        }
    }

    private fun showReviewScreen() {
        if (capturedPaths.isEmpty()) return
        currentReviewIndex = (capturedPaths.size - 1).coerceAtLeast(0)
        cameraContainer.visibility = View.GONE
        cropEditorContainer.visibility = View.GONE
        reviewContainer.visibility = View.VISIBLE
        updateReviewPage()
    }

    private fun hideReviewScreen() {
        reviewContainer.visibility = View.GONE
        cropEditorContainer.visibility = View.GONE
        cameraContainer.visibility = View.VISIBLE
        updateCaptureRowUi()
        frameGuideView.invalidate()
    }

    private fun updateReviewPage() {
        if (capturedPaths.isEmpty()) {
            hideReviewScreen()
            return
        }

        currentReviewIndex = currentReviewIndex.coerceIn(0, capturedPaths.size - 1)
        reviewPageIndicator.text = "${currentReviewIndex + 1}/${capturedPaths.size}"

        val path = capturedPaths[currentReviewIndex]
        val activeFilter = pageFilters[currentReviewIndex] ?: "original"
        val activeRotation = pageRotations[currentReviewIndex] ?: 0

        try {
            val bmp = BitmapFactory.decodeFile(path)
            if (bmp != null) {
                val processed = applyFilterAndRotation(bmp, activeFilter, activeRotation)
                reviewImageView.setImageBitmap(processed)
            }
        } catch (_: Exception) {}

        updateFilterCardsSelection(activeFilter)
        updateApplyAllUi()
    }

    private fun applyFilterAndRotation(src: Bitmap, filterName: String, rotDegrees: Int): Bitmap {
        var base = src
        if (rotDegrees != 0) {
            val matrix = Matrix().apply { postRotate(rotDegrees.toFloat()) }
            base = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        }

        val output = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        when (filterName) {
            "magic" -> {
                paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                    1.35f, 0f, 0f, 0f, -15f,
                    0f, 1.35f, 0f, 0f, -15f,
                    0f, 0f, 1.35f, 0f, -15f,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
            "no_shadow" -> {
                paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                    1.42f, 0f, 0f, 0f, 15f,
                    0f, 1.42f, 0f, 0f, 15f,
                    0f, 0f, 1.42f, 0f, 15f,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
            "lighten" -> {
                paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                    1.2f, 0f, 0f, 0f, 30f,
                    0f, 1.2f, 0f, 0f, 30f,
                    0f, 0f, 1.2f, 0f, 30f,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
            "grayscale" -> {
                val cm = ColorMatrix().apply { setSaturation(0f) }
                paint.colorFilter = ColorMatrixColorFilter(cm)
            }
            "bw" -> {
                val cm = ColorMatrix().apply {
                    setSaturation(0f)
                    val scale = 2.4f
                    val translate = (-128f * scale) + 128f
                    postConcat(ColorMatrix(floatArrayOf(
                        scale, 0f, 0f, 0f, translate,
                        0f, scale, 0f, 0f, translate,
                        0f, 0f, scale, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )))
                }
                paint.colorFilter = ColorMatrixColorFilter(cm)
            }
            else -> {}
        }

        canvas.drawBitmap(base, 0f, 0f, paint)
        return output
    }

    private fun applyFilter(filterName: String) {
        if (applyToAllPages) {
            for (i in capturedPaths.indices) {
                pageFilters[i] = filterName
            }
        } else {
            pageFilters[currentReviewIndex] = filterName
        }
        updateReviewPage()
    }

    private fun rotateCurrentPage() {
        val currentRot = pageRotations[currentReviewIndex] ?: 0
        val newRot = (currentRot + 270) % 360
        pageRotations[currentReviewIndex] = newRot
        updateReviewPage()
    }

    private fun deleteCurrentPage() {
        if (capturedPaths.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Delete Page")
            .setMessage("Do you want to delete this page?")
            .setPositiveButton("Delete") { _, _ ->
                val deleted = capturedPaths.removeAt(currentReviewIndex)
                try { File(deleted).delete() } catch (_: Exception) {}
                pageFilters.remove(currentReviewIndex)
                pageRotations.remove(currentReviewIndex)
                if (capturedPaths.isEmpty()) {
                    hideReviewScreen()
                } else {
                    currentReviewIndex = (currentReviewIndex - 1).coerceAtLeast(0)
                    updateReviewPage()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun retakeCurrentPage() {
        if (capturedPaths.isEmpty()) return
        val removed = capturedPaths.removeAt(currentReviewIndex)
        try { File(removed).delete() } catch (_: Exception) {}
        hideReviewScreen()
        Toast.makeText(this, "Camera ready to retake page", Toast.LENGTH_SHORT).show()
    }

    private fun addMorePages() {
        hideReviewScreen()
        Toast.makeText(this, "Ready to scan more pages", Toast.LENGTH_SHORT).show()
    }

    // =========================================================================
    // INTERACTIVE 4-CORNER CROP EDITOR (Adjust any of the 4 corners manually!)
    // =========================================================================
    private fun createCropEditorScreen(): FrameLayout {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#121214"))
        }

        interactiveCropView = object : View(this) {
            private val linePaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.STROKE
                strokeWidth = dpToPx(2).toFloat()
            }
            private val fillPaint = Paint().apply {
                color = Color.parseColor("#1800C853")
                style = Paint.Style.FILL
            }
            private val ringPaint = Paint().apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            private val centerDotPaint = Paint().apply {
                color = Color.parseColor("#00C853")
                style = Paint.Style.FILL
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val bmp = cropBitmap ?: return

                canvas.drawBitmap(bmp, null, cropDisplayRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

                val path = Path().apply {
                    moveTo(editCorners[0].x, editCorners[0].y)
                    lineTo(editCorners[1].x, editCorners[1].y)
                    lineTo(editCorners[2].x, editCorners[2].y)
                    lineTo(editCorners[3].x, editCorners[3].y)
                    close()
                }
                canvas.drawPath(path, fillPaint)
                canvas.drawPath(path, linePaint)

                val rRing = dpToPx(14).toFloat()
                val rDot = dpToPx(7).toFloat()
                for (p in editCorners) {
                    canvas.drawCircle(p.x, p.y, rRing, ringPaint)
                    canvas.drawCircle(p.x, p.y, rDot, centerDotPaint)
                }
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val touchX = event.x
                val touchY = event.y
                val hitDist = dpToPx(36).toFloat()

                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        activeCornerTouchIndex = -1
                        var minDist = Float.MAX_VALUE
                        for (i in 0..3) {
                            val d = Math.hypot((touchX - editCorners[i].x).toDouble(), (touchY - editCorners[i].y).toDouble()).toFloat()
                            if (d < hitDist && d < minDist) {
                                minDist = d
                                activeCornerTouchIndex = i
                            }
                        }
                        return activeCornerTouchIndex != -1
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (activeCornerTouchIndex in 0..3) {
                            editCorners[activeCornerTouchIndex].x = touchX.coerceIn(cropDisplayRect.left, cropDisplayRect.right)
                            editCorners[activeCornerTouchIndex].y = touchY.coerceIn(cropDisplayRect.top, cropDisplayRect.bottom)
                            invalidate()
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        activeCornerTouchIndex = -1
                    }
                }
                return super.onTouchEvent(event)
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(interactiveCropView)

        // Bottom Action Bar for Crop Editor: Cancel | Reset | Apply
        val bottomBar = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(60),
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dpToPx(16)
            }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(16), 0, dpToPx(16), 0)

            val cancelBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, dpToPx(44), 1f).apply { marginEnd = dpToPx(8) }
                gravity = Gravity.CENTER
                text = "Cancel"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#333333"))
                    cornerRadius = dpToPx(8).toFloat()
                }
                setOnClickListener { closeCropEditor() }
            }
            addView(cancelBtn)

            val resetBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, dpToPx(44), 1f).apply { marginEnd = dpToPx(8) }
                gravity = Gravity.CENTER
                text = "Auto Fit"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#444444"))
                    cornerRadius = dpToPx(8).toFloat()
                }
                setOnClickListener { resetCropCorners() }
            }
            addView(resetBtn)

            val applyBtn = TextView(this@DocumentScannerActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, dpToPx(44), 1f)
                gravity = Gravity.CENTER
                text = "✓ Apply"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#00C853"))
                    cornerRadius = dpToPx(8).toFloat()
                }
                setOnClickListener { applyCustomCrop() }
            }
            addView(applyBtn)
        }
        root.addView(bottomBar)

        return root
    }

    private fun openCropEditor() {
        if (capturedPaths.isEmpty()) return
        val currentPath = capturedPaths[currentReviewIndex]
        val rawBmp = BitmapFactory.decodeFile(currentPath) ?: return
        cropBitmap = rawBmp

        reviewContainer.visibility = View.GONE
        cameraContainer.visibility = View.GONE
        cropEditorContainer.visibility = View.VISIBLE

        interactiveCropView.post {
            val vw = interactiveCropView.width.toFloat()
            val vh = interactiveCropView.height.toFloat() - dpToPx(90)
            val bw = rawBmp.width.toFloat()
            val bh = rawBmp.height.toFloat()

            val scale = Math.min((vw - dpToPx(32)) / bw, (vh - dpToPx(32)) / bh)
            val dw = bw * scale
            val dh = bh * scale
            val l = (vw - dw) / 2f
            val t = (vh - dh) / 2f + dpToPx(20)

            cropDisplayRect.set(l, t, l + dw, t + dh)

            // Initialize corners with 10% inset or detected corners
            val insetX = dw * 0.08f
            val insetY = dh * 0.08f
            editCorners[0].set(l + insetX, t + insetY)
            editCorners[1].set(l + dw - insetX, t + insetY)
            editCorners[2].set(l + dw - insetX, t + dh - insetY)
            editCorners[3].set(l + insetX, t + dh - insetY)

            interactiveCropView.invalidate()
        }
    }

    private fun resetCropCorners() {
        val l = cropDisplayRect.left
        val t = cropDisplayRect.top
        val dw = cropDisplayRect.width()
        val dh = cropDisplayRect.height()
        val insetX = dw * 0.04f
        val insetY = dh * 0.04f
        editCorners[0].set(l + insetX, t + insetY)
        editCorners[1].set(l + dw - insetX, t + insetY)
        editCorners[2].set(l + dw - insetX, t + dh - insetY)
        editCorners[3].set(l + insetX, t + dh - insetY)
        interactiveCropView.invalidate()
    }

    private fun applyCustomCrop() {
        val bmp = cropBitmap ?: return
        val dw = cropDisplayRect.width()
        val dh = cropDisplayRect.height()
        if (dw <= 0f || dh <= 0f) return

        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()

        fun toBmp(p: PointF): PointF {
            val nx = ((p.x - cropDisplayRect.left) / dw).coerceIn(0f, 1f)
            val ny = ((p.y - cropDisplayRect.top) / dh).coerceIn(0f, 1f)
            return PointF(nx * bw, ny * bh)
        }

        val bTL = toBmp(editCorners[0])
        val bTR = toBmp(editCorners[1])
        val bBR = toBmp(editCorners[2])
        val bBL = toBmp(editCorners[3])

        val targetW = Math.max(
            Math.hypot((bTR.x - bTL.x).toDouble(), (bTR.y - bTL.y).toDouble()),
            Math.hypot((bBR.x - bBL.x).toDouble(), (bBR.y - bBL.y).toDouble())
        ).toFloat().coerceAtLeast(300f)

        val targetH = Math.max(
            Math.hypot((bBL.x - bTL.x).toDouble(), (bBL.y - bTL.y).toDouble()),
            Math.hypot((bBR.x - bTR.x).toDouble(), (bBR.y - bTR.y).toDouble())
        ).toFloat().coerceAtLeast(300f)

        val srcPts = floatArrayOf(bTL.x, bTL.y, bTR.x, bTR.y, bBR.x, bBR.y, bBL.x, bBL.y)
        val dstPts = floatArrayOf(0f, 0f, targetW, 0f, targetW, targetH, 0f, targetH)

        val warp = Matrix()
        if (warp.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
            val warped = Bitmap.createBitmap(targetW.toInt(), targetH.toInt(), Bitmap.Config.ARGB_8888)
            Canvas(warped).drawBitmap(bmp, warp, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

            val currentPath = capturedPaths[currentReviewIndex]
            FileOutputStream(File(currentPath)).use { out ->
                warped.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            warped.recycle()
        }

        closeCropEditor()
        updateReviewPage()
        Toast.makeText(this, "Document perspective updated!", Toast.LENGTH_SHORT).show()
    }

    private fun closeCropEditor() {
        cropBitmap?.recycle()
        cropBitmap = null
        cropEditorContainer.visibility = View.GONE
        reviewContainer.visibility = View.VISIBLE
    }

    private fun updateFilterCardsSelection(activeFilter: String) {
        val greenColor = Color.parseColor("#00C853")
        for ((id, card) in filterCards) {
            val isSelected = id == activeFilter
            card.background = GradientDrawable().apply {
                setColor(if (isSelected) Color.parseColor("#1B3322") else Color.parseColor("#25272B"))
                cornerRadius = dpToPx(6).toFloat()
                setStroke(dpToPx(if (isSelected) 2 else 1), if (isSelected) greenColor else Color.parseColor("#383A40"))
            }
        }
    }

    private fun updateApplyAllUi() {
        applyAllCheckbox.text = if (applyToAllPages) "●" else "○"
        applyAllCheckbox.setTextColor(if (applyToAllPages) Color.parseColor("#00C853") else Color.parseColor("#CCCCCC"))
    }

    private fun showEditTitleDialog() {
        val input = EditText(this).apply {
            setText(documentTitle)
            setSelection(documentTitle.length)
            setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Document Name")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newTitle = input.text.toString().trim()
                if (newTitle.isNotEmpty()) {
                    documentTitle = newTitle
                    reviewTitleText.text = documentTitle
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // =========================================================================
    // 3-PAGE ID CARD PDF CREATION (Page 1: Front+Back, Page 2: Front, Page 3: Back)
    // =========================================================================
    private fun createAndSaveIdCardPdf(frontPath: String, backPath: String) {
        try {
            val targetDir = File(targetDirectory).apply { mkdirs() }
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeName = documentTitle.replace(Regex("[^a-zA-Z0-9_.-]"), "_")
            val pdfFile = File(targetDir, "${safeName}_${timeStamp}.pdf")

            val pdfDoc = PdfDocument()
            val a4Width = 595
            val a4Height = 842

            val frontBmp = BitmapFactory.decodeFile(frontPath)
            val backBmp = BitmapFactory.decodeFile(backPath)

            // ---------- PAGE 1: COMBINED FRONT & BACK ON SINGLE A4 SHEET ----------
            val page1Info = PdfDocument.PageInfo.Builder(a4Width, a4Height, 1).create()
            val page1 = pdfDoc.startPage(page1Info)
            val c1 = page1.canvas
            c1.drawColor(Color.WHITE)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(100, 116, 139)
                textSize = 12f
                textAlign = Paint.Align.CENTER
            }

            c1.drawText("IDENTITY CARD COPY (FRONT & BACK)", a4Width / 2f, 50f, titlePaint)
            c1.drawText("Official Document Record • NexFile Cloud", a4Width / 2f, 70f, subPaint)

            val cardW = 460f
            val cardH = 290f
            val cardMarginX = (a4Width - cardW) / 2f

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.rgb(203, 213, 225)
            }
            val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(241, 245, 249)
            }
            val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            val frontTop = 100f
            c1.drawRoundRect(RectF(cardMarginX, frontTop, cardMarginX + cardW, frontTop + cardH), 12f, 12f, borderPaint)
            c1.drawRoundRect(RectF(cardMarginX + 12f, frontTop + 8f, cardMarginX + 110f, frontTop + 28f), 6f, 6f, badgeBg)
            c1.drawText("FRONT SIDE", cardMarginX + 22f, frontTop + 22f, badgeText)
            if (frontBmp != null) {
                val frontRect = RectF(cardMarginX + 12f, frontTop + 34f, cardMarginX + cardW - 12f, frontTop + cardH - 12f)
                c1.drawBitmap(frontBmp, null, frontRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }

            val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 232, 240)
                strokeWidth = 1f
                pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
            }
            c1.drawLine(cardMarginX, 420f, cardMarginX + cardW, 420f, dividerPaint)

            val backTop = 450f
            c1.drawRoundRect(RectF(cardMarginX, backTop, cardMarginX + cardW, backTop + cardH), 12f, 12f, borderPaint)
            c1.drawRoundRect(RectF(cardMarginX + 12f, backTop + 8f, cardMarginX + 105f, backTop + 28f), 6f, 6f, badgeBg)
            c1.drawText("BACK SIDE", cardMarginX + 22f, backTop + 22f, badgeText)
            if (backBmp != null) {
                val backRect = RectF(cardMarginX + 12f, backTop + 34f, cardMarginX + cardW - 12f, backTop + cardH - 12f)
                c1.drawBitmap(backBmp, null, backRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }

            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                textSize = 10f
                textAlign = Paint.Align.CENTER
            }
            c1.drawText("Page 1 of 3 • Combined Two-Sided Copy", a4Width / 2f, 790f, footerPaint)
            pdfDoc.finishPage(page1)

            // ---------- PAGE 2: FRONT SIDE ALONE ----------
            val page2Info = PdfDocument.PageInfo.Builder(a4Width, a4Height, 2).create()
            val page2 = pdfDoc.startPage(page2Info)
            val c2 = page2.canvas
            c2.drawColor(Color.WHITE)
            c2.drawText("ID CARD - FRONT SIDE", a4Width / 2f, 80f, titlePaint)
            if (frontBmp != null) {
                val scaleW = 510f
                val scaleH = scaleW * (frontBmp.height.toFloat() / frontBmp.width.toFloat()).coerceIn(0.5f, 0.8f)
                val posX = (a4Width - scaleW) / 2f
                val posY = (a4Height - scaleH) / 2f
                c2.drawRoundRect(RectF(posX, posY, posX + scaleW, posY + scaleH), 14f, 14f, borderPaint)
                c2.drawBitmap(frontBmp, null, RectF(posX + 4f, posY + 4f, posX + scaleW - 4f, posY + scaleH - 4f), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
            c2.drawText("Page 2 of 3 • Front Side", a4Width / 2f, 800f, footerPaint)
            pdfDoc.finishPage(page2)

            // ---------- PAGE 3: BACK SIDE ALONE ----------
            val page3Info = PdfDocument.PageInfo.Builder(a4Width, a4Height, 3).create()
            val page3 = pdfDoc.startPage(page3Info)
            val c3 = page3.canvas
            c3.drawColor(Color.WHITE)
            c3.drawText("ID CARD - BACK SIDE", a4Width / 2f, 80f, titlePaint)
            if (backBmp != null) {
                val scaleW = 510f
                val scaleH = scaleW * (backBmp.height.toFloat() / backBmp.width.toFloat()).coerceIn(0.5f, 0.8f)
                val posX = (a4Width - scaleW) / 2f
                val posY = (a4Height - scaleH) / 2f
                c3.drawRoundRect(RectF(posX, posY, posX + scaleW, posY + scaleH), 14f, 14f, borderPaint)
                c3.drawBitmap(backBmp, null, RectF(posX + 4f, posY + 4f, posX + scaleW - 4f, posY + scaleH - 4f), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
            c3.drawText("Page 3 of 3 • Back Side", a4Width / 2f, 800f, footerPaint)
            pdfDoc.finishPage(page3)

            frontBmp?.recycle()
            backBmp?.recycle()

            FileOutputStream(pdfFile).use { out ->
                pdfDoc.writeTo(out)
            }
            pdfDoc.close()

            Toast.makeText(this, "ID Card 3-Page PDF created successfully!", Toast.LENGTH_LONG).show()

            val resultIntent = Intent().apply {
                putExtra("saved_pdf_path", pdfFile.absolutePath)
                putStringArrayListExtra("scanned_images", capturedPaths)
                putExtra("scan_mode", scanMode)
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to save ID Card PDF: ${e.message}", Toast.LENGTH_LONG).show()
            val fallbackIntent = Intent().apply {
                putStringArrayListExtra("scanned_images", capturedPaths)
                putExtra("scan_mode", scanMode)
            }
            setResult(Activity.RESULT_OK, fallbackIntent)
            finish()
        }
    }

    private fun finishAndSavePdf() {
        if (capturedPaths.isEmpty()) {
            Toast.makeText(this, "Please scan at least 1 document page", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val targetDir = File(targetDirectory).apply { mkdirs() }
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeName = documentTitle.replace(Regex("[^a-zA-Z0-9_.-]"), "_")
            val pdfFile = File(targetDir, "${safeName}_${timeStamp}.pdf")

            val pdfDoc = PdfDocument()
            val a4Width = 595
            val a4Height = 842

            for (i in capturedPaths.indices) {
                val rawBmp = BitmapFactory.decodeFile(capturedPaths[i]) ?: continue
                val filter = pageFilters[i] ?: "original"
                val rotation = pageRotations[i] ?: 0
                val processedBmp = applyFilterAndRotation(rawBmp, filter, rotation)
                if (processedBmp !== rawBmp) {
                    rawBmp.recycle()
                }

                val pageInfo = PdfDocument.PageInfo.Builder(a4Width, a4Height, i + 1).create()
                val page = pdfDoc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val margin = 20f
                val availW = a4Width - margin * 2
                val availH = a4Height - margin * 2

                val aspect = processedBmp.width.toFloat() / processedBmp.height.toFloat()
                val pageAspect = availW / availH

                val drawW: Float
                val drawH: Float
                if (aspect > pageAspect) {
                    drawW = availW
                    drawH = availW / aspect
                } else {
                    drawH = availH
                    drawW = availH * aspect
                }
                val left = margin + (availW - drawW) / 2f
                val top = margin + (availH - drawH) / 2f

                canvas.drawBitmap(processedBmp, null, RectF(left, top, left + drawW, top + drawH), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                processedBmp.recycle()

                pdfDoc.finishPage(page)
            }

            FileOutputStream(pdfFile).use { out ->
                pdfDoc.writeTo(out)
            }
            pdfDoc.close()

            Toast.makeText(this, "PDF (${capturedPaths.size} pages) saved to Google Drive!", Toast.LENGTH_LONG).show()

            val resultIntent = Intent().apply {
                putExtra("saved_pdf_path", pdfFile.absolutePath)
                putStringArrayListExtra("scanned_images", capturedPaths)
                putExtra("scan_mode", scanMode)
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to save Document PDF: ${e.message}", Toast.LENGTH_LONG).show()
            val fallbackIntent = Intent().apply {
                putStringArrayListExtra("scanned_images", capturedPaths)
                putExtra("scan_mode", scanMode)
            }
            setResult(Activity.RESULT_OK, fallbackIntent)
            finish()
        }
    }

    private fun handleExit() {
        val builder = AlertDialog.Builder(this)
            .setTitle("Exit Scanner?")
            .setMessage("Do you want to resume scanning or discard?")
            .setPositiveButton("Resume") { dialog, _ ->
                dialog.dismiss()
            }
            .setNegativeButton("Discard") { dialog, _ ->
                dialog.dismiss()
                for (p in capturedPaths) {
                    try { File(p).delete() } catch (_: Exception) {}
                }
                setResult(Activity.RESULT_CANCELED)
                finish()
            }

        if (capturedPaths.isNotEmpty()) {
            builder.setNeutralButton("Save (${capturedPaths.size})") { dialog, _ ->
                dialog.dismiss()
                showReviewScreen()
            }
        }

        builder.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (cropEditorContainer.visibility == View.VISIBLE) {
            closeCropEditor()
        } else if (reviewContainer.visibility == View.VISIBLE) {
            hideReviewScreen()
        } else {
            handleExit()
        }
    }

    private fun allPermissionsGranted() = ContextCompat.checkSelfPermission(
        baseContext, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, "Camera permission is required to scan documents", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        qrLaserAnimator?.cancel()
        cameraExecutor.shutdown()
    }
}
