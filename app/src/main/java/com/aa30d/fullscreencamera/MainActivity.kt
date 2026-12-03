package com.aa30d.fullscreencamera

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.camera2.CameraCharacteristics
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.aa30d.fullscreencamera.camera.Aspect
import com.aa30d.fullscreencamera.camera.Background
import com.aa30d.fullscreencamera.camera.CameraEngine
import com.aa30d.fullscreencamera.camera.CameraInfo
import com.aa30d.fullscreencamera.camera.Quality
import com.aa30d.fullscreencamera.ui.ChipView
import com.aa30d.fullscreencamera.util.DiagLog
import com.aa30d.fullscreencamera.util.ImageStore
import com.aa30d.fullscreencamera.util.Lock

/**
 * The only screen of the app: the camera fills the window and a small row of controls sits
 * on top of it. The controls hide themselves after five seconds without touch and as soon as
 * a second display is connected.
 */
class MainActivity : Activity() {

    private companion object {
        const val TAG = "MainActivity"
        const val KEY_CAMERA = "camera_id"
        const val KEY_QUALITY = "quality"
        const val KEY_ASPECT = "aspect"
        const val KEY_BG_MODE = "bg_mode"
        const val KEY_BG_COLOR = "bg_color"
        const val KEY_BG_GRADIENT = "bg_gradient"
        const val KEY_BG_IMAGE = "bg_image"
        const val KEY_PIP = "pip"
        const val KEY_ROTATION = "rotation"
        const val KEY_PERMISSION_ASKED = "camera_permission_asked"
        const val REQ_PERMISSIONS = 1
        const val REQ_NOTIFICATION = 2
        const val REQ_PICK_IMAGE = 3
        const val REQ_UNLOCK = 4
        const val HIDE_DELAY_MS = 5000L
        const val HOLD_MS = 5000L
        const val HOLD_FEEDBACK_MS = 300L

        val DEFAULT_COLOR = 0xFF1E88E5.toInt()
        val PERSIAN_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        val COLOR_PRESETS = intArrayOf(
            0xFFF44336.toInt(), 0xFFE91E63.toInt(), 0xFF9C27B0.toInt(), 0xFF673AB7.toInt(),
            0xFF3F51B5.toInt(), 0xFF2196F3.toInt(), 0xFF03A9F4.toInt(), 0xFF00BCD4.toInt(),
            0xFF009688.toInt(), 0xFF4CAF50.toInt(), 0xFFCDDC39.toInt(), 0xFFFFEB3B.toInt(),
            0xFFFF9800.toInt(), 0xFFFF5722.toInt(), 0xFF795548.toInt(), 0xFF9E9E9E.toInt(),
            0xFF212121.toInt(), 0xFFFFFFFF.toInt(),
        )
    }

    private enum class BgMode(val key: String, val labelRes: Int) {
        OFF("off", R.string.bg_off),
        COLOR("color", R.string.bg_color),
        GRADIENT("gradient", R.string.bg_gradient),
        IMAGE("image", R.string.bg_image);

        companion object {
            fun fromKey(key: String?): BgMode = entries.firstOrNull { it.key == key } ?: OFF
        }
    }

    private data class Option(val label: String, val sub: String? = null, val swatch: Drawable? = null)

    private data class GradientPreset(val nameRes: Int, val start: Int, val end: Int)

    private val gradients = listOf(
        GradientPreset(R.string.gradient_sunset, 0xFFFF7E5F.toInt(), 0xFFFEB47B.toInt()),
        GradientPreset(R.string.gradient_ocean, 0xFF2193B0.toInt(), 0xFF6DD5ED.toInt()),
        GradientPreset(R.string.gradient_forest, 0xFF11998E.toInt(), 0xFF38EF7D.toInt()),
        GradientPreset(R.string.gradient_purple, 0xFF8E2DE2.toInt(), 0xFF4A00E0.toInt()),
        GradientPreset(R.string.gradient_peach, 0xFFFFB88C.toInt(), 0xFFDE6262.toInt()),
        GradientPreset(R.string.gradient_night, 0xFF0F2027.toInt(), 0xFF2C5364.toInt()),
        GradientPreset(R.string.gradient_gray, 0xFF3A3D40.toInt(), 0xFF181719.toInt()),
        GradientPreset(R.string.gradient_sky, 0xFF56CCF2.toInt(), 0xFF2F80ED.toInt()),
    )

    private lateinit var prefs: SharedPreferences
    private lateinit var displayManager: DisplayManager
    private lateinit var root: View
    private lateinit var previewView: SurfaceView
    private lateinit var infoView: TextView
    private lateinit var controls: View
    private lateinit var permissionPanel: View
    private lateinit var permissionMessage: TextView
    private lateinit var permissionButton: Button
    private lateinit var chipCamera: ChipView
    private lateinit var chipQuality: ChipView
    private lateinit var chipAspect: ChipView
    private lateinit var chipBackground: ChipView
    private lateinit var chipPopup: ChipView
    private lateinit var topActions: View
    private lateinit var rotateButton: ImageButton
    private lateinit var lockButton: ImageButton
    private lateinit var holdPanel: View
    private lateinit var holdProgress: ProgressBar

    private val uiHandler = Handler(Looper.getMainLooper())
    private var engineState = CameraEngine.state()
    private var aspect = Aspect.AUTO
    private var backgroundMode = BgMode.OFF
    private var pipEnabled = false
    private var rotationOffset = 0
    private var started = false
    private var notificationAsked = false
    private var uiVisible = true
    private var popupOpen = false
    private var dialogOpen = false
    private var consumeTouch = false
    private var hadExternalDisplay = false
    private var mirroredRatio = 0f
    private var currentPopup: PopupWindow? = null
    private var previewWidth = 0
    private var previewHeight = 0
    private var previewRotation = -1
    private var locked = false
    private var holdStart = 0L

    private val hideRunnable = Runnable {
        if (uiVisible && !popupOpen && !dialogOpen) setUiVisible(false)
    }

    private val unlockRunnable = Runnable {
        holdPanel.visibility = View.GONE
        requestUnlock()
    }

    private val holdTick = object : Runnable {
        override fun run() {
            val progress = ((SystemClock.uptimeMillis() - holdStart) * 100 / HOLD_MS).toInt()
            holdPanel.visibility = View.VISIBLE
            holdProgress.progress = progress.coerceIn(0, 100)
            if (progress < 100) uiHandler.postDelayed(this, 50)
        }
    }

    private val engineListener = object : CameraEngine.Listener {
        override fun onEngineState(state: CameraEngine.State) {
            engineState = state
            state.cameraId?.let { prefs.edit().putString(KEY_CAMERA, it).apply() }
            if (state.running) {
                started = true
                if (hasCameraPermission()) permissionPanel.visibility = View.GONE
            } else {
                // The service was stopped, for example from the notification.
                started = false
                if (hasCameraPermission()) showStartPanel()
            }
            refreshChips()
        }

        override fun onEngineMessage(message: CameraEngine.Message) {
            if (message.resId == R.string.bg_failed) {
                setBackgroundMode(BgMode.OFF)
                onBackgroundFailed()
            }
            val text = if (message.arg != 0) getString(message.resId, message.arg) else getString(message.resId)
            Toast.makeText(this@MainActivity, text, Toast.LENGTH_SHORT).show()
        }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val frame = holder.surfaceFrame
            updatePreviewOutput(holder, frame.width(), frame.height())
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            updatePreviewOutput(holder, width, height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            CameraEngine.removeOutput(holder.surface)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = updateDisplays()
        override fun onDisplayRemoved(displayId: Int) = updateDisplays()
        override fun onDisplayChanged(displayId: Int) = updateDisplays()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences(Lock.PREFS, MODE_PRIVATE)

        root = findViewById(R.id.root)
        previewView = findViewById(R.id.preview)
        infoView = findViewById(R.id.info)
        controls = findViewById(R.id.controls)
        permissionPanel = findViewById(R.id.permission_panel)
        permissionMessage = findViewById(R.id.permission_message)
        permissionButton = findViewById(R.id.permission_button)
        chipCamera = findViewById(R.id.chip_camera)
        chipQuality = findViewById(R.id.chip_quality)
        chipAspect = findViewById(R.id.chip_aspect)
        chipBackground = findViewById(R.id.chip_background)
        chipPopup = findViewById(R.id.chip_popup)
        topActions = findViewById(R.id.top_actions)
        rotateButton = findViewById(R.id.rotate_button)
        lockButton = findViewById(R.id.lock_button)
        holdPanel = findViewById(R.id.hold_panel)
        holdProgress = findViewById(R.id.hold_progress)

        chipCamera.caption = getString(R.string.camera)
        chipQuality.caption = getString(R.string.quality)
        chipAspect.caption = getString(R.string.aspect)
        chipBackground.caption = getString(R.string.background)
        chipPopup.caption = getString(R.string.popup)
        chipCamera.setOnClickListener { showCameraOptions() }
        chipQuality.setOnClickListener { showQualityOptions() }
        chipAspect.setOnClickListener { showAspectOptions() }
        chipBackground.setOnClickListener { showBackgroundOptions() }
        chipPopup.setOnClickListener { togglePip() }
        rotateButton.setOnClickListener { onRotateButton() }
        lockButton.setOnClickListener { onLockButton() }
        permissionButton.setOnClickListener { onPermissionButton() }

        previewView.holder.addCallback(surfaceCallback)
        previewView.setOnClickListener { setUiVisible(false) }
        // The log of the app is one long press away, for when something else goes wrong.
        infoView.setOnLongClickListener {
            showLog()
            true
        }
        previewView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) updatePipParams()
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersive()
        applyInsets()

        displayManager = getSystemService(DisplayManager::class.java)
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        locked = Lock.isOn(this)
        updateDisplays()

        CameraEngine.addListener(engineListener)
        loadSettings()
        refreshChips()
        updatePipParams()
        scheduleHide()

        if (hasCameraPermission()) startCamera() else requestPermissions()
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        if (!started && hasCameraPermission()) startCamera()
        if (Lock.isOn(this) != locked) {
            // The service ended the lock, or it was turned on while the screen was away.
            if (locked) unlock() else locked = true
        }
        if (locked) {
            setUiVisible(false)
            pinApp(true)
        } else if (!isInPictureInPictureMode) {
            setUiVisible(true)
        }
        updatePipParams()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        CameraEngine.removeListener(engineListener)
        displayManager.unregisterDisplayListener(displayListener)
        dismissPopup()
        if (isFinishing) stopService(Intent(this, CameraService::class.java))
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            if (hasCameraPermission()) startCamera() else showPermissionPanel()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_UNLOCK) {
            // The device asked for its screen lock and the user passed it.
            if (resultCode == RESULT_OK) unlock()
            return
        }
        if (requestCode != REQ_PICK_IMAGE) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        Thread {
            val bitmap = ImageStore.importFromUri(this, uri)
            runOnUiThread {
                if (bitmap == null) {
                    toast(R.string.image_load_failed)
                } else {
                    CameraEngine.setBackground(Background.Image(bitmap))
                    setBackgroundMode(BgMode.IMAGE)
                }
            }
        }.start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (locked) {
            // Nothing reacts to touch while the lock is on, except holding the screen down.
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> startHold()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelHold()
            }
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!uiVisible) {
                    // The first touch only brings the controls back.
                    setUiVisible(true)
                    consumeTouch = true
                    return true
                }
                scheduleHide()
            }
            MotionEvent.ACTION_MOVE -> if (!consumeTouch) scheduleHide()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (consumeTouch) {
                    consumeTouch = false
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12 and newer enter picture-in-picture by themselves when it is enabled.
        if (pipEnabled && started && !locked && !isInPictureInPictureMode &&
            Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S
        ) {
            enterPip()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // The lock mode stays until the device confirms the unlock or the display is unplugged.
        if (!locked) super.onBackPressed()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        setUiVisible(!isInPictureInPictureMode && !locked)
    }

    // ---- Camera and permissions ----

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        prefs.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply()
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_PERMISSIONS)
    }

    private fun onPermissionButton() {
        if (hasCameraPermission()) {
            // The camera was stopped, for example from the notification: start it again.
            startCamera()
            return
        }
        val permanentlyDenied = prefs.getBoolean(KEY_PERMISSION_ASKED, false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        if (permanentlyDenied) {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } else {
            requestPermissions()
        }
    }

    private fun showPermissionPanel() {
        val permanentlyDenied = prefs.getBoolean(KEY_PERMISSION_ASKED, false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        permissionMessage.setText(R.string.permission_required)
        permissionButton.setText(if (permanentlyDenied) R.string.open_settings else R.string.grant)
        permissionPanel.visibility = View.VISIBLE
    }

    private fun showStartPanel() {
        permissionMessage.setText(R.string.camera_stopped)
        permissionButton.setText(R.string.start_camera)
        permissionPanel.visibility = View.VISIBLE
    }

    private fun startCamera() {
        started = true
        permissionPanel.visibility = View.GONE
        val intent = Intent(this, CameraService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start the camera service", e)
            toast(R.string.camera_error_generic)
        }
        if (!notificationAsked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationAsked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
        }
        // The service can refuse to start, for example when the system does not allow a
        // camera service right now. In that case offer a button to try again.
        uiHandler.postDelayed({
            if (started && !CameraEngine.state().running) {
                started = false
                showStartPanel()
            }
        }, 2500)
    }

    // ---- Settings ----

    private fun loadSettings() {
        aspect = Aspect.fromKey(prefs.getString(KEY_ASPECT, null))
        backgroundMode = BgMode.fromKey(prefs.getString(KEY_BG_MODE, null))
        pipEnabled = prefs.getBoolean(KEY_PIP, false)
        rotationOffset = ((prefs.getInt(KEY_ROTATION, 0) % 360) + 360) % 360
        CameraEngine.setCamera(prefs.getString(KEY_CAMERA, null))
        CameraEngine.setQuality(Quality.fromKey(prefs.getString(KEY_QUALITY, null)))
        CameraEngine.setAspect(aspect)
        CameraEngine.setRotation(rotationOffset)
        applyBackgroundToEngine()
    }

    private fun setBackgroundMode(mode: BgMode) {
        backgroundMode = mode
        prefs.edit().putString(KEY_BG_MODE, mode.key).apply()
        applyBackgroundToEngine()
        refreshChips()
    }

    private fun applyBackgroundToEngine() {
        when (backgroundMode) {
            BgMode.OFF -> CameraEngine.setBackground(Background.None)
            BgMode.COLOR -> CameraEngine.setBackground(
                Background.Solid(prefs.getInt(KEY_BG_COLOR, DEFAULT_COLOR)),
            )
            BgMode.GRADIENT -> {
                val gradient = gradients[prefs.getInt(KEY_BG_GRADIENT, 0).coerceIn(gradients.indices)]
                CameraEngine.setBackground(Background.Gradient(gradient.start, gradient.end))
            }
            BgMode.IMAGE -> {
                val file = ImageStore.file(this)
                if (!file.exists()) {
                    backgroundMode = BgMode.OFF
                    CameraEngine.setBackground(Background.None)
                    return
                }
                Thread {
                    val bitmap = ImageStore.load(file)
                    runOnUiThread {
                        if (bitmap == null) {
                            toast(R.string.image_load_failed)
                            setBackgroundMode(BgMode.OFF)
                        } else {
                            CameraEngine.setBackground(Background.Image(bitmap))
                        }
                    }
                }.start()
            }
        }
    }

    // ---- Controls ----

    private fun refreshChips() {
        val state = engineState
        val label = cameraLabel(state.cameras.firstOrNull { it.id == state.cameraId })
        chipCamera.value = label
        chipQuality.value = state.quality.shortLabel
        chipAspect.value = if (aspect == Aspect.AUTO) {
            getString(R.string.aspect_auto)
        } else {
            ltr(localize(aspect.key))
        }
        chipBackground.value = getString(backgroundMode.labelRes)
        chipPopup.value = getString(if (pipEnabled) R.string.popup_on else R.string.popup_off)

        val size = state.previewSize
        if (size != null) {
            infoView.text = localize(
                getString(
                    R.string.info_format,
                    label,
                    size.width.toString(),
                    size.height.toString(),
                    state.fps.toString(),
                ),
            )
        }
        infoView.visibility = if (uiVisible && size != null) View.VISIBLE else View.GONE
    }

    private fun showCameraOptions() {
        val state = engineState
        if (state.cameras.isEmpty()) return
        val options = state.cameras.map { Option(cameraLabel(it)) }
        val selected = state.cameras.indexOfFirst { it.id == state.cameraId }
        showPopup(getString(R.string.camera), options, selected) { index ->
            val info = state.cameras[index]
            prefs.edit().putString(KEY_CAMERA, info.id).apply()
            CameraEngine.setCamera(info.id)
        }
    }

    private fun showQualityOptions() {
        val state = engineState
        val sizes = state.cameras.firstOrNull { it.id == state.cameraId }?.sizes ?: return
        if (state.qualities.isEmpty()) return
        val options = state.qualities.map { quality ->
            val size = Quality.match(sizes, quality)
            Option(getString(quality.titleRes), size?.let { ltr(localize("${it.width}×${it.height}")) })
        }
        val selected = state.qualities.indexOf(state.quality)
        showPopup(getString(R.string.quality), options, selected) { index ->
            val quality = state.qualities[index]
            prefs.edit().putString(KEY_QUALITY, quality.key).apply()
            CameraEngine.setQuality(quality)
        }
    }

    private fun showAspectOptions() {
        val aspects = Aspect.entries
        val options = aspects.map { aspect ->
            Option(
                if (aspect == Aspect.AUTO) getString(R.string.aspect_auto) else ltr(localize(aspect.key)),
            )
        }
        showPopup(getString(R.string.aspect), options, aspects.indexOf(aspect)) { index ->
            aspect = aspects[index]
            prefs.edit().putString(KEY_ASPECT, aspect.key).apply()
            CameraEngine.setAspect(aspect)
            refreshChips()
        }
    }

    private fun showBackgroundOptions() {
        val modes = BgMode.entries
        val options = modes.map { Option(getString(it.labelRes)) }
        showPopup(getString(R.string.background), options, modes.indexOf(backgroundMode)) { index ->
            when (modes[index]) {
                BgMode.OFF -> setBackgroundMode(BgMode.OFF)
                BgMode.COLOR -> showColorDialog()
                BgMode.GRADIENT -> showGradientDialog()
                BgMode.IMAGE -> pickImage()
            }
        }
    }

    private fun showColorDialog() {
        val picker = ColorPickerView(this, prefs.getInt(KEY_BG_COLOR, DEFAULT_COLOR))
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.choose_color)
            .setView(picker)
            .setPositiveButton(R.string.ok) { _, _ ->
                prefs.edit().putInt(KEY_BG_COLOR, picker.color).apply()
                setBackgroundMode(BgMode.COLOR)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showDialog(dialog)
    }

    private fun showGradientDialog() {
        val selected = prefs.getInt(KEY_BG_GRADIENT, 0).coerceIn(gradients.indices)
        val options = gradients.map { gradient ->
            val colors = intArrayOf(gradient.start, gradient.end)
            Option(
                getString(gradient.nameRes),
                swatch = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                    cornerRadius = dp(6).toFloat()
                },
            )
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.choose_gradient)
            .setAdapter(OptionAdapter(options, selected)) { _, which ->
                prefs.edit().putInt(KEY_BG_GRADIENT, which).apply()
                setBackgroundMode(BgMode.GRADIENT)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showDialog(dialog)
    }

    private fun pickImage() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(MediaStore.ACTION_PICK_IMAGES)
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_IMAGE)
        } catch (e: Exception) {
            Log.w(TAG, "No image picker available", e)
            toast(R.string.image_load_failed)
        }
    }

    private fun togglePip() {
        pipEnabled = !pipEnabled
        prefs.edit().putBoolean(KEY_PIP, pipEnabled).apply()
        refreshChips()
        updatePipParams()
        if (pipEnabled) enterPip()
    }

    /** Turns the picture a quarter clockwise; for a camera that reports a wrong orientation. */
    private fun onRotateButton() {
        rotationOffset = (rotationOffset + 90) % 360
        prefs.edit().putInt(KEY_ROTATION, rotationOffset).apply()
        CameraEngine.setRotation(rotationOffset)
        toast(localize(getString(R.string.rotation_toast, rotationOffset)))
    }

    // ---- Lock mode ----

    private fun onLockButton() {
        if (isDeviceSecure()) {
            lock()
            return
        }
        // Leaving the mode is confirmed with the lock of the device, so one has to exist.
        val dialog = AlertDialog.Builder(this)
            .setMessage(R.string.lock_needs_screen_lock)
            .setPositiveButton(R.string.open_settings) { _, _ -> openSecuritySettings() }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showDialog(dialog)
    }

    /** Hides the controls and pins the app, so that only the unlock gesture is left. */
    private fun lock() {
        locked = true
        Lock.setOn(this, true)
        dismissPopup()
        setUiVisible(false)
        pinApp(true)
        toast(R.string.lock_on)
    }

    private fun unlock() {
        if (!locked) return
        locked = false
        Lock.setOn(this, false)
        cancelHold()
        pinApp(false)
        setUiVisible(true)
    }

    private fun pinApp(pin: Boolean) {
        try {
            if (pin) startLockTask() else stopLockTask()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to change the lock task mode", e)
        }
    }

    private fun startHold() {
        holdStart = SystemClock.uptimeMillis()
        uiHandler.removeCallbacks(unlockRunnable)
        uiHandler.removeCallbacks(holdTick)
        uiHandler.postDelayed(unlockRunnable, HOLD_MS)
        uiHandler.postDelayed(holdTick, HOLD_FEEDBACK_MS)
    }

    private fun cancelHold() {
        uiHandler.removeCallbacks(unlockRunnable)
        uiHandler.removeCallbacks(holdTick)
        holdPanel.visibility = View.GONE
    }

    private fun isDeviceSecure(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    private fun openSecuritySettings() {
        try {
            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open the security settings", e)
        }
    }

    /**
     * Asks the device who may leave the lock mode: a fingerprint, or the PIN, pattern or
     * password of its screen lock. The app sees none of it and stores nothing.
     */
    private fun requestUnlock() {
        if (!isDeviceSecure()) {
            // The screen lock was removed while the mode was on. There is nothing left to
            // ask for, so leaving the mode is confirmed with a plain question.
            val dialog = AlertDialog.Builder(this)
                .setMessage(R.string.lock_no_screen_lock)
                .setPositiveButton(R.string.ok) { _, _ -> unlock() }
                .setNegativeButton(R.string.cancel, null)
                .create()
            showDialog(dialog)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val builder = BiometricPrompt.Builder(this)
                .setTitle(getString(R.string.unlock_title))
                .setSubtitle(getString(R.string.unlock_subtitle))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }
            val prompt = try {
                builder.build()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to build the unlock prompt", e)
                return
            }
            try {
                prompt.authenticate(
                    CancellationSignal(),
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            Log.i(TAG, "Unlock was not confirmed ($errorCode): $errString")
                        }

                        override fun onAuthenticationHelp(helpCode: Int, helpString: CharSequence) = Unit

                        override fun onAuthenticationSucceeded(
                            result: BiometricPrompt.AuthenticationResult,
                        ) {
                            unlock()
                        }

                        override fun onAuthenticationFailed() = Unit
                    },
                )
            } catch (e: Exception) {
                Log.w(TAG, "Unable to show the unlock prompt", e)
            }
            return
        }
        // Android 9 and older: the prompt of the system knows only the screen lock.
        @Suppress("DEPRECATION")
        val intent = getSystemService(KeyguardManager::class.java)
            ?.createConfirmDeviceCredentialIntent(getString(R.string.unlock_title), null)
        if (intent == null) {
            toast(R.string.lock_needs_screen_lock)
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_UNLOCK)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to show the unlock prompt", e)
        }
    }

    // ---- Pop-up window (picture in picture) ----

    private fun pipParams(): PictureInPictureParams {
        val width = previewView.width.coerceAtLeast(1)
        val height = previewView.height.coerceAtLeast(1)
        val ratio = (width.toFloat() / height).coerceIn(0.45f, 2.2f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(pipEnabled && !locked)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            setPictureInPictureParams(pipParams())
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Picture-in-picture parameters rejected", e)
        }
    }

    private fun enterPip() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                enterPictureInPictureMode(pipParams())
            } else {
                @Suppress("DEPRECATION")
                enterPictureInPictureMode()
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to enter picture-in-picture", e)
        }
    }

    // ---- Fullscreen, insets and display handling ----

    private fun applyImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    /** Keeps the controls clear of the system bars and of the camera cutout. */
    private fun applyInsets() {
        root.setOnApplyWindowInsetsListener { _, insets ->
            var left = 0
            var top = 0
            var right = 0
            var bottom = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                left = safe.left
                top = safe.top
                right = safe.right
                bottom = safe.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    insets.displayCutout?.let { cutout ->
                        left = maxOf(left, cutout.safeInsetLeft)
                        top = maxOf(top, cutout.safeInsetTop)
                        right = maxOf(right, cutout.safeInsetRight)
                        bottom = maxOf(bottom, cutout.safeInsetBottom)
                    }
                }
            }
            controls.setPadding(left + dp(8), dp(8), right + dp(8), bottom + dp(8))
            val params = infoView.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = left + dp(12)
            params.topMargin = top + dp(12)
            infoView.layoutParams = params
            val actionParams = topActions.layoutParams as FrameLayout.LayoutParams
            actionParams.leftMargin = dp(8)
            actionParams.topMargin = top + dp(8)
            actionParams.rightMargin = right + dp(8)
            topActions.layoutParams = actionParams
            insets
        }
        root.requestApplyInsets()
    }

    /**
     * Hides the controls as soon as a second display is connected, ends the lock mode when
     * the last one is unplugged and tells the engine the shape of a display this screen is
     * mirrored to.
     */
    @Suppress("DEPRECATION")
    private fun updateDisplays() {
        val displays = displayManager.displays
        val external = displays.any { it.displayId != Display.DEFAULT_DISPLAY }
        if (external && !hadExternalDisplay && !locked) setUiVisible(false)
        // Unplugging the last display ends the lock mode; a lock turned on without any
        // display stays until the device confirms the unlock.
        if (!external && hadExternalDisplay && locked) unlock()
        hadExternalDisplay = external

        // The picture turns with the screen of the phone.
        if (previewRotation != -1 && pictureRotation() != previewRotation &&
            previewView.holder.surface.isValid
        ) {
            updatePreviewOutput(previewView.holder, previewWidth, previewHeight)
        }

        // A connected display that is not meant for presentations shows a copy of this
        // screen. Giving the preview the shape of that display makes the copy fill it.
        val presentationIds = displayManager
            .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .map { it.displayId }
        val mirrored = displays.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY && it.displayId !in presentationIds
        }
        val ratio = mirrored?.let { display ->
            val mode = display.mode
            val width = if (mode.physicalWidth > 0) mode.physicalWidth else display.width
            val height = if (mode.physicalHeight > 0) mode.physicalHeight else display.height
            if (width > 0 && height > 0) width.toFloat() / height else 0f
        } ?: 0f
        if (ratio != mirroredRatio) {
            mirroredRatio = ratio
            CameraEngine.setMirroredRatio(ratio)
        }
    }

    /**
     * Clockwise turn of the picture on the screen of the phone, in degrees. The picture
     * follows the phone: it is turned against the rotation of the screen, which keeps it
     * upright for the viewer however the phone is held.
     */
    private fun pictureRotation(): Int =
        (360 - (displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0) * 90) % 360

    private fun updatePreviewOutput(holder: SurfaceHolder, width: Int, height: Int) {
        previewWidth = width
        previewHeight = height
        previewRotation = pictureRotation()
        CameraEngine.addOutput(holder.surface, width, height, previewRotation)
    }

    // ---- Visibility of the controls ----

    private fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        controls.visibility = if (visible) View.VISIBLE else View.GONE
        topActions.visibility = if (visible) View.VISIBLE else View.GONE
        infoView.visibility = if (visible && engineState.previewSize != null) View.VISIBLE else View.GONE
        if (visible) {
            scheduleHide()
        } else {
            uiHandler.removeCallbacks(hideRunnable)
            dismissPopup()
        }
    }

    private fun scheduleHide() {
        uiHandler.removeCallbacks(hideRunnable)
        if (uiVisible && !popupOpen && !dialogOpen) {
            uiHandler.postDelayed(hideRunnable, HIDE_DELAY_MS)
        }
    }

    private fun showDialog(dialog: AlertDialog) {
        dialogOpen = true
        uiHandler.removeCallbacks(hideRunnable)
        dialog.setOnDismissListener {
            dialogOpen = false
            scheduleHide()
        }
        dialog.show()
    }

    /** Shows a list of options right above the row of controls. */
    private fun showPopup(title: String, options: List<Option>, selected: Int, onSelect: (Int) -> Unit) {
        dismissPopup()
        if (options.isEmpty()) return
        val width = dp(240)
        val list = ListView(this)
        list.addHeaderView(promptView(title), null, false)
        list.adapter = OptionAdapter(options, selected)
        list.divider = null
        list.setOnItemClickListener { _, _, position, _ ->
            val index = position - list.headerViewsCount
            if (index in options.indices) {
                onSelect(index)
                dismissPopup()
            }
        }
        val location = IntArray(2)
        controls.getLocationInWindow(location)
        val maxHeight = (location[1] - dp(16)).coerceAtLeast(dp(96))
        // Measured without a limit a list reports the height of a single row. Measured with
        // the space above the controls as the limit it reports the height of all of its rows,
        // and it scrolls inside the pop-up when they still do not fit.
        list.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
        )
        val height = minOf(list.measuredHeight, maxHeight)

        val popup = PopupWindow(list, width, height, true)
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(popupBackground())
        popup.setOnDismissListener {
            if (currentPopup === popup) {
                currentPopup = null
                popupOpen = false
                scheduleHide()
            }
        }
        currentPopup = popup
        popupOpen = true
        uiHandler.removeCallbacks(hideRunnable)
        popup.showAtLocation(
            root,
            Gravity.TOP or Gravity.START,
            dp(8),
            (location[1] - height - dp(8)).coerceAtLeast(dp(8)),
        )
        if (selected >= 0) list.setSelection(selected + list.headerViewsCount)
    }

    private fun popupBackground(): Drawable = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(0xF01E1E1E.toInt())
        setStroke(dp(1), 0x40FFFFFF)
    }

    private fun dismissPopup() {
        currentPopup?.dismiss()
        currentPopup = null
        popupOpen = false
    }

    private fun promptView(title: String): View {
        val view = TextView(this)
        view.text = title
        view.setTextColor(getColor(R.color.text_secondary))
        view.textSize = 12f
        view.isAllCaps = true
        view.setPadding(dp(16), dp(10), dp(16), dp(6))
        return view
    }

    // ---- Log ----

    /**
     * Background replacement could not start. The reason is only in the log, so the log is
     * stored and shown; while the lock mode is on it is only stored.
     */
    private fun onBackgroundFailed() {
        val show = !locked
        Thread {
            val text = DiagLog.read(this)
            val savedTo = DiagLog.save(this, text)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (savedTo == null) toast(R.string.log_save_failed)
                if (show && !locked) showLogDialog(text)
            }
        }.start()
    }

    /** Reads the log of the app and shows it. */
    private fun showLog() {
        Thread {
            val text = DiagLog.read(this)
            runOnUiThread { if (!isFinishing && !locked) showLogDialog(text) }
        }.start()
    }

    private fun showLogDialog(text: String) {
        val body = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(getColor(R.color.text_primary))
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val horizontal = HorizontalScrollView(this).apply {
            addView(
                body,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val scroll = ScrollView(this).apply { addView(horizontal) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.log_title)
            .setView(scroll)
            .setPositiveButton(R.string.log_save) { _, _ -> saveLog(text) }
            .setNeutralButton(R.string.log_share) { _, _ -> shareLog(text) }
            .setNegativeButton(R.string.close, null)
            .create()
        showDialog(dialog)
    }

    private fun saveLog(text: String) {
        Thread {
            val savedTo = DiagLog.save(this, text)
            runOnUiThread {
                if (savedTo != null) {
                    toast(getString(R.string.log_saved, savedTo))
                } else {
                    toast(R.string.log_save_failed)
                }
            }
        }.start()
    }

    private fun shareLog(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.log_title))
            putExtra(Intent.EXTRA_TEXT, DiagLog.shareText(text))
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.log_share)))
        } catch (e: Exception) {
            Log.w(TAG, "Nothing on this device can share the log", e)
            toast(R.string.log_share_failed)
        }
    }

    // ---- Helpers ----

    private fun cameraLabel(info: CameraInfo?): String = when {
        info == null -> "…"
        info.facing == CameraCharacteristics.LENS_FACING_FRONT -> getString(R.string.camera_front)
        info.facing == CameraCharacteristics.LENS_FACING_BACK -> getString(R.string.camera_back)
        info.facing == CameraCharacteristics.LENS_FACING_EXTERNAL -> getString(R.string.camera_external)
        else -> getString(R.string.camera_unknown, info.id)
    }

    /** Uses Persian digits when the app runs in Persian. */
    private fun localize(text: String): String {
        if (resources.configuration.locales[0].language != "fa") return text
        val builder = StringBuilder(text.length)
        for (c in text) builder.append(if (c in '0'..'9') PERSIAN_DIGITS[c - '0'] else c)
        return builder.toString()
    }

    /** Isolates a number so that it keeps its left-to-right order in right-to-left layouts. */
    private fun ltr(text: String): String = "\u2066$text\u2069"

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private inner class OptionAdapter(
        private val options: List<Option>,
        private val selected: Int,
    ) : BaseAdapter() {
        override fun getCount(): Int = options.size

        override fun getItem(position: Int): Any = options[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_option, parent, false)
            val option = options[position]
            view.findViewById<TextView>(R.id.label).text = option.label
            val sub = view.findViewById<TextView>(R.id.sub)
            sub.text = option.sub
            sub.visibility = if (option.sub == null) View.GONE else View.VISIBLE
            val swatch = view.findViewById<View>(R.id.swatch)
            swatch.background = option.swatch
            swatch.visibility = if (option.swatch == null) View.GONE else View.VISIBLE
            view.findViewById<View>(R.id.check).visibility =
                if (position == selected) View.VISIBLE else View.INVISIBLE
            return view
        }
    }

    /** A grid of preset colours plus hue, saturation and brightness sliders. */
    private inner class ColorPickerView(context: android.content.Context, initial: Int) :
        LinearLayout(context) {

        var color: Int = initial
            private set

        private val hsv = FloatArray(3)
        private val preview = View(context)
        private val hueBar = SeekBar(context)
        private val saturationBar = SeekBar(context)
        private val brightnessBar = SeekBar(context)

        init {
            Color.colorToHSV(initial, hsv)
            orientation = VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)

            preview.setBackgroundColor(initial)
            addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
            (preview.layoutParams as LayoutParams).bottomMargin = dp(12)

            val grid = GridLayout(context).apply { columnCount = COLOR_PRESETS.size / 3 }
            for (preset in COLOR_PRESETS) {
                val swatch = View(context)
                swatch.layoutParams = GridLayout.LayoutParams().apply {
                    width = dp(30)
                    height = dp(30)
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                swatch.setBackgroundColor(preset)
                swatch.isClickable = true
                swatch.setOnClickListener { select(preset) }
                grid.addView(swatch)
            }
            addView(grid)

            val listener = object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    hsv[0] = hueBar.progress.toFloat()
                    hsv[1] = saturationBar.progress / 100f
                    hsv[2] = brightnessBar.progress / 100f
                    color = Color.HSVToColor(hsv)
                    preview.setBackgroundColor(color)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit

                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            }
            addRow(R.string.hue, hueBar, 360, hsv[0].toInt(), listener)
            addRow(R.string.saturation, saturationBar, 100, (hsv[1] * 100).toInt(), listener)
            addRow(R.string.brightness, brightnessBar, 100, (hsv[2] * 100).toInt(), listener)
        }

        private fun select(preset: Int) {
            Color.colorToHSV(preset, hsv)
            hueBar.progress = hsv[0].toInt()
            saturationBar.progress = (hsv[1] * 100).toInt()
            brightnessBar.progress = (hsv[2] * 100).toInt()
            color = preset
            preview.setBackgroundColor(preset)
        }

        private fun addRow(
            labelRes: Int,
            bar: SeekBar,
            max: Int,
            progress: Int,
            listener: SeekBar.OnSeekBarChangeListener,
        ) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val label = TextView(context).apply {
                text = getString(labelRes)
                setTextColor(getColor(R.color.text_secondary))
                textSize = 13f
            }
            row.addView(label, LayoutParams(dp(96), LayoutParams.WRAP_CONTENT))
            bar.max = max
            bar.progress = progress
            bar.setOnSeekBarChangeListener(listener)
            row.addView(bar, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(row)
        }
    }
}
