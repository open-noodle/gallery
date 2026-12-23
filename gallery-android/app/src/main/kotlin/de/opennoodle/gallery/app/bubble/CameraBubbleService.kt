package de.opennoodle.gallery.app.bubble

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.GalleryApp
import de.opennoodle.gallery.app.R
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The bubble over camera apps (Flutter's `CameraBubbleOverlayService`). It shows while a back camera is in use, by a camera app
 * where usage access says which app that is; a tap opens [CameraBubblePickerActivity], a drag moves it to an edge. What it shows
 * and what a photo goes into are [CameraBubble]'s, read here, so nothing is handed over in intents.
 */
class CameraBubbleService : Service() {
  private val graph by lazy { (application as GalleryApp).graph }

  // The window's moves run on the frames of the main thread, as Compose's own animations do.
  private val scope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
  private val handler = Handler(Looper.getMainLooper())
  private val windows by lazy { getSystemService(WindowManager::class.java) }
  private val cameras by lazy { getSystemService(CameraManager::class.java) }
  private val host = OverlayHost()

  private var bubble: CameraBubble? = null
  private var pictures: CollectionPictures = CollectionPictures.None

  /** The window's own view, and the bubble in it. */
  private var frame: FrameLayout? = null
  private var view: ComposeView? = null

  /**
   * Where the bubble is, its padding included: its left and top on the screen, `-1` until it is first shown. The window follows it
   * only while it stands still. A window that moves goes through the window manager, which moves it a frame or more after the app
   * drew it, and as it pleases while a camera keeps it busy; one that grows does the same, and its content is measured in the size
   * it had. So a drag or a fling moves the bubble inside a window over the whole screen ([free]), drawn by the app as the sheet is,
   * and only where it comes to rest does the window shrink around it again. Those two changes are the window's only ones.
   */
  private var left = -1
  private var top = -1
  private var free = false

  /** Docked and naming what is chosen: as wide as that name, from before it opens until it has closed. */
  private var wide = false
  private var pillWidth = 0
  private var peekPending = false
  private var settling: Job? = null
  private var landing: Pair<Int, Int>? = null

  private var idle by mutableStateOf(false)
  private var peeking by mutableStateOf(false)
  private var pulses by mutableIntStateOf(0)
  private var dockedRight by mutableStateOf(true)

  private var backCameras = emptySet<String>()
  private var cameraApps = emptySet<String>()
  private var watching: CameraManager.AvailabilityCallback? = null

  /** A back camera in use, by whatever. */
  private var openCamera: String? = null

  /** The one the bubble is shown for. */
  private var heldCamera: String? = null

  /** Until then a camera opening is a camera app's: the picker just closed, and usage access still names it. */
  private var trustCameraUntil = 0L
  private var saved: ContentObserver? = null
  private var lastPulse = 0L

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      ServiceCompat.startForeground(
        this, NOTIFICATION, notification(), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
      )
    } catch (e: RuntimeException) {
      problem("the service", e)
      stopSelf()
      return START_NOT_STICKY
    }
    if (intent?.action == TURN_OFF) {
      graph.coreNow()?.cameraBubble?.turnOff()
      stopSelf()
      return START_NOT_STICKY
    }
    if (bubble == null) scope.launch {
      try {
        val core = graph.core.await()
        val bubble = core.cameraBubble
        if (!bubble.wanted) return@launch stopSelf()
        this@CameraBubbleService.bubble = bubble
        pictures = core.collectionPictures
        watchCameras()
        follow(bubble)
      } catch (e: Exception) {
        if (e is CancellationException) throw e
        problem("the service", e)
        stopSelf()
      }
    }
    // Android starts it again after a death; the bubble then decides again whether it is wanted.
    return START_STICKY
  }

  private fun follow(bubble: CameraBubble) {
    scope.launch {
      bubble.pickerOpen.drop(1).collect { open ->
        if (open) return@collect hide()
        // A camera app takes its camera back as the picker closes, and usage access still names the picker for a moment.
        trustCameraUntil = SystemClock.uptimeMillis() + TRUST_MS
        openCamera?.let {
          heldCamera = it
          show()
        }
      }
    }
  }

  private fun notification() = run {
    val strings = graph.stringsNow()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL, strings.get(S.camera_bubble_title), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
    )
    NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.notification)
      .setContentTitle(strings.get(S.camera_bubble_title))
      .setContentText(strings.get(S.camera_bubble_notification))
      .setOngoing(true).setSilent(true).setShowWhen(false)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setContentIntent(PendingIntent.getActivity(this, 0, CameraBubblePickerActivity.intent(this), PendingIntent.FLAG_IMMUTABLE))
      .addAction(
        0, strings.get(S.camera_bubble_turn_off),
        PendingIntent.getService(this, 1, Intent(this, CameraBubbleService::class.java).setAction(TURN_OFF), PendingIntent.FLAG_IMMUTABLE),
      )
      .build()
  }

  /**
   * Two filters, the cheaper first. Back cameras only leaves out face unlock and video calls; with usage access, only apps that
   * take photos ([MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA], which every camera app declares) count. Without it, every use of a
   * back camera does.
   */
  private fun watchCameras() {
    if (watching != null) return
    backCameras = cameras.cameraIdList.filter { id ->
      runCatching { cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }.getOrDefault(false)
    }.toSet()
    cameraApps = packageManager.queryIntentActivities(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0).mapTo(mutableSetOf()) { it.activityInfo.packageName }
    val callback = object : CameraManager.AvailabilityCallback() {
      override fun onCameraUnavailable(cameraId: String) {
        if (cameraId !in backCameras) return
        openCamera = cameraId
        if (SystemClock.uptimeMillis() >= trustCameraUntil && !cameraAppInFront()) return
        heldCamera = cameraId
        show()
      }

      override fun onCameraAvailable(cameraId: String) {
        if (cameraId == openCamera) openCamera = null
        if (cameraId != heldCamera) return
        heldCamera = null
        hide()
      }
    }
    watching = callback
    cameras.registerAvailabilityCallback(callback, handler)
  }

  /** What usage access says is in front. True without it: then the cameras alone decide. */
  private fun cameraAppInFront(): Boolean {
    if (cameraApps.isEmpty()) return true
    val usage = getSystemService(UsageStatsManager::class.java) ?: return true
    val now = System.currentTimeMillis()
    val events = runCatching { usage.queryEvents(now - 10_000, now) }.getOrNull() ?: return true
    val event = UsageEvents.Event()
    var front: String? = null
    while (events.hasNextEvent()) {
      events.getNextEvent(event)
      if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) front = event.packageName
    }
    return front == null || front in cameraApps
  }

  @SuppressLint("ClickableViewAccessibility") // A touch beside the bubble is no click; the bubble itself has its own.
  private fun show() {
    val bubble = bubble ?: return
    if (frame != null || bubble.pickerOpen.value) return
    val bounds = windows.currentWindowMetrics.bounds
    // Where it was last time, the window goes whenever the camera closes; on the screen still, should it have turned since.
    if (left < 0) {
      left = rightX()
      top = bounds.height() / 3
      dockedRight = true
    }
    left = left.coerceIn(0, (bounds.width() - span()).coerceAtLeast(0))
    top = top.coerceIn(0, (bounds.height() - span()).coerceAtLeast(0))
    free = false
    wide = false
    val view = ComposeView(this).apply {
      setContent {
        val chosen by bubble.labels.collectAsStateWithLifecycle()
        ProvideMotionPolicy {
          // Docked, the window is the bubble's: on the side it is docked to, as the pill grows away from the edge.
          Box(Modifier.fillMaxSize(), if (dockedRight) Alignment.TopEnd else Alignment.TopStart) {
            Bubble(chosen, pictures, idle, peeking, pulses, dockedRight, onPillWidth = ::pillMeasured, onResized = ::pillResized)
          }
        }
      }
      contentDescription = graph.stringsNow().get(S.camera_bubble_picker_title)
      setOnClickListener { openPicker() }
      setOnTouchListener(Touch())
    }
    val frame = FrameLayout(this).apply {
      host.attach(this)
      addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      // Free, the window is the whole screen; a touch beside the bubble lands it where it was going.
      setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN && free) land()
        false
      }
    }
    this.frame = frame
    this.view = view
    try {
      windows.addView(frame, docked())
    } catch (e: RuntimeException) {
      // The permission was taken back while the service ran.
      this.frame = null
      this.view = null
      problem("the bubble", e)
      return
    }
    idle = false
    idleSoon()
    watchSaved()
    // "Something is still chosen", once as the camera opens. Nothing when nothing is, or it would be noise.
    if (bubble.chosen.value.isNotEmpty()) {
      peek()
      view.post { feel(view, Haptic.Tick) }
    }
  }

  private fun span() = dp(BUBBLE_DP + BUBBLE_PAD_DP * 2)

  private fun rightX() = windows.currentWindowMetrics.bounds.width() - dp(BUBBLE_DP + EDGE) - dp(BUBBLE_PAD_DP)

  /** The window around the bubble where it rests: measured from the edge it is docked to, so a pill grows away from that edge. */
  private fun docked() = layout().apply {
    val width = if (wide) maxOf(span(), pillWidth) + dp(PILL_OVERSHOOT_DP) else span()
    this.width = width
    height = span()
    gravity = Gravity.TOP or (if (dockedRight) Gravity.END else Gravity.START)
    x = if (dockedRight) windows.currentWindowMetrics.bounds.width() - left - span() else left
    y = top
  }

  /** The whole screen, while the bubble moves in it. */
  private fun whole() = layout().apply {
    width = WindowManager.LayoutParams.MATCH_PARENT
    height = WindowManager.LayoutParams.MATCH_PARENT
    gravity = Gravity.TOP or Gravity.START
  }

  private fun layout() = WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    // Never focused, so the camera's own buttons keep working while it is up.
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT,
  ).apply {
    // In the screen's own pixels, bars and cutout included, as the touches are: then the two windows agree where the bubble is.
    fitInsetsTypes = 0
    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    title = "Camera bubble"
  }

  /**
   * Into the whole screen, the bubble where it was: the window, the bubble's size in it and its place, in one go, so they are drawn in
   * one frame.
   */
  private fun loosen() {
    val view = view ?: return
    if (free) return
    free = true
    peeking = false
    peekPending = false
    wide = false
    view.layoutParams = FrameLayout.LayoutParams(span(), span())
    view.translationX = left.toFloat()
    view.translationY = top.toFloat()
    relayout(whole())
  }

  /** Back into a window of its own, where it came to rest. */
  private fun dock() {
    if (!free) return
    free = false
    val view = view ?: return
    view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    view.translationX = 0f
    view.translationY = 0f
    relayout(docked())
  }

  private fun moveTo(x: Int, y: Int) {
    left = x
    top = y
    view?.translationX = x.toFloat()
    view?.translationY = y.toFloat()
  }

  /** At once where it was going. */
  private fun land() {
    settling?.cancel()
    settling = null
    landing?.let { (x, y) -> moveTo(x, y) }
    landing = null
    dock()
  }

  private fun peek() {
    handler.removeCallbacks(endPeek)
    handler.postDelayed(endPeek, PEEK_MS)
    // Its width comes with the first frame: until then it waits, or it would open in a window too narrow for it.
    if (pillWidth == 0) {
      peekPending = true
      return
    }
    peekPending = false
    if (!wide) {
      wide = true
      relayout(docked())
    }
    peeking = true
  }

  private fun pillMeasured(width: Int) {
    pillWidth = width
    if (peekPending) peek()
    else if (wide && !free) relayout(docked())
  }

  /** The pill closed: the window shrinks back around the disc. */
  private fun pillResized() {
    if (peeking || !wide || free) return
    wide = false
    relayout(docked())
  }

  private val endPeek = Runnable {
    peekPending = false
    peeking = false
  }
  private val goIdle = Runnable { idle = true }

  private fun idleSoon() {
    handler.removeCallbacks(goIdle)
    handler.postDelayed(goIdle, IDLE_MS)
  }

  private fun hide() {
    unwatchSaved()
    peeking = false
    peekPending = false
    // Where it was going, so it shows there next time.
    settling?.cancel()
    settling = null
    landing?.let { (x, y) -> left = x; top = y }
    landing = null
    free = false
    wide = false
    handler.removeCallbacks(goIdle)
    handler.removeCallbacks(endPeek)
    frame?.let { runCatching { windows.removeView(it) } }
    frame = null
    view = null
  }

  /** A press of the shutter is not seen from here, the saved photo is. */
  private fun watchSaved() {
    if (saved != null) return
    val observer = object : ContentObserver(handler) {
      override fun onChange(selfChange: Boolean) {
        val view = view ?: return
        if (bubble?.chosen?.value.isNullOrEmpty()) return
        // The media store tells several times for one photo: as it is begun, and as it is done.
        val now = SystemClock.uptimeMillis()
        if (now - lastPulse < PULSE_GAP_MS) return
        lastPulse = now
        pulses += 1
        feel(view, Haptic.Confirm)
      }
    }
    saved = observer
    runCatching { contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer) }
  }

  private fun unwatchSaved() {
    saved?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
    saved = null
  }

  /** As the app's own haptics: off where its setting turned them off. */
  private fun feel(view: View, haptic: Haptic) = Haptics(view) { graph.coreNow()?.appSettings?.state?.value?.haptics != false }.play(haptic)

  /** A translucent activity of its own task, so whatever the app showed stays as it was. */
  private fun openPicker() {
    hide()
    runCatching { startActivity(CameraBubblePickerActivity.intent(this)) }.onFailure { problem("the picker", it) }
  }

  /** A tap or a drag by how far the finger went, not how long: a slow, careful tap is usual over a viewfinder. */
  private inner class Touch : View.OnTouchListener {
    private var startX = 0
    private var startY = 0
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var tracker: VelocityTracker? = null

    override fun onTouch(v: View, event: MotionEvent): Boolean {
      if (frame == null) return false
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          // Caught on its way: the finger has it now, where it is.
          settling?.cancel()
          settling = null
          landing = null
          tracker?.recycle()
          tracker = VelocityTracker.obtain().apply { addMovement(event) }
          startX = left
          startY = top
          downX = event.rawX
          downY = event.rawY
          // Caught while it flew, it was already moving: then it is a drag from the start.
          moved = free
          idle = false
          handler.removeCallbacks(goIdle)
          handler.removeCallbacks(endPeek)
          peekPending = false
          peeking = false
        }
        MotionEvent.ACTION_MOVE -> {
          tracker?.addMovement(event)
          val dx = (event.rawX - downX).toInt()
          val dy = (event.rawY - downY).toInt()
          if (!moved && (abs(dx) > dp(SLOP) || abs(dy) > dp(SLOP))) {
            moved = true
            // From where it is, not with the jump of the slop.
            startX = left - dx
            startY = top - dy
            loosen()
          }
          if (moved) moveTo(startX + dx, startY + dy)
        }
        MotionEvent.ACTION_UP -> {
          if (!moved) {
            v.performClick()
          } else {
            tracker?.addMovement(event)
            tracker?.computeCurrentVelocity(1000)
            settle(tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f)
            idleSoon()
          }
          tracker?.recycle()
          tracker = null
        }
        MotionEvent.ACTION_CANCEL -> {
          if (moved) settle(0f, 0f)
          idleSoon()
          tracker?.recycle()
          tracker = null
        }
      }
      return true
    }
  }

  /**
   * Across to the nearer side on a spring, or to the top when that is nearer still; up and down it coasts, and where it would coast
   * past the top or bottom it springs to that edge with the speed it had. A spring on both would overshoot the height and come back,
   * a detour shaped like an L.
   */
  private fun settle(velocityX: Float, velocityY: Float) {
    val bounds = windows.currentWindowMetrics.bounds
    val pad = dp(BUBBLE_PAD_DP)
    val span = span()
    val centerX = left + span / 2
    val centerY = top + span / 2
    val leftX = dp(EDGE) - pad
    val rightX = rightX()
    val topY = dp(TOP) - pad
    val bottomY = (bounds.height() - dp(BUBBLE_DP + BOTTOM) - pad).coerceAtLeast(topY)
    val toTop = (centerY - dp(TOP)).let { it < minOf(centerX, bounds.width() - centerX) && it < bounds.height() / 4 }
    val targetX = when {
      toTop -> (centerX - span / 2).coerceIn(leftX, rightX)
      centerX < bounds.width() / 2 -> leftX
      else -> rightX
    }
    dockedRight = targetX + span / 2 > bounds.width() / 2
    // Animations off in the system's settings: it goes to its place at once.
    val motion = MotionPolicy(Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f)
    // Without a bounce, as quick as Flutter's (stiffness 500): it comes to rest against the edge, not past it.
    val across = motion.movement<Float>(Spring.ChromeOut)
    val vx = velocityX.coerceIn(-MAX_FLING, MAX_FLING)
    val vy = velocityY.coerceIn(-MAX_FLING, MAX_FLING)
    val decay = exponentialDecay<Float>(FRICTION)
    val coast = decay.calculateTargetValue(top.toFloat(), vy)
    val targetY = when {
      toTop -> topY
      motion.reduced -> top.coerceIn(topY, bottomY)
      else -> coast.toInt().coerceIn(topY, bottomY)
    }
    val springY = toTop || motion.reduced || coast < topY || coast > bottomY
    landing = targetX to targetY
    settling?.cancel()
    settling = scope.launch {
      val x = Animatable(left.toFloat())
      val y = Animatable(top.toFloat())
      coroutineScope {
        launch { x.animateTo(targetX.toFloat(), across, vx) { moveTo(value.toInt(), y.value.toInt()) } }
        launch {
          if (springY) y.animateTo(targetY.toFloat(), across, vy) { moveTo(x.value.toInt(), value.toInt()) }
          else y.animateDecay(vy, decay) { moveTo(x.value.toInt(), value.toInt()) }
        }
      }
      // Not in a finally: caught by the finger it stays free, and [hide] and [land] see to the rest.
      moveTo(targetX, if (springY) targetY else y.value.toInt().coerceIn(topY, bottomY))
      landing = null
      settling = null
      dock()
    }
  }

  private fun relayout(params: WindowManager.LayoutParams) {
    val frame = frame ?: return
    runCatching { windows.updateViewLayout(frame, params) }
  }

  override fun onDestroy() {
    // First, so the camera cannot call into a service that is gone and add a window again.
    watching?.let(cameras::unregisterAvailabilityCallback)
    watching = null
    handler.removeCallbacksAndMessages(null)
    hide()
    scope.cancel()
    host.destroy()
    super.onDestroy()
  }

  private fun problem(what: String, e: Throwable) = graph.log.write(LogLevel.Warning, "bubble", what, e)

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

  companion object {
    private const val CHANNEL = "camera_bubble"
    private const val NOTIFICATION = 0xCA9
    private const val TURN_OFF = "de.opennoodle.gallery.CAMERA_BUBBLE_OFF"
    private const val IDLE_MS = 4_000L
    private const val PEEK_MS = 1_600L
    private const val TRUST_MS = 3_000L
    private const val PULSE_GAP_MS = 1_500L
    private const val SLOP = 8
    private const val EDGE = 6
    private const val TOP = 24
    private const val BOTTOM = 120
    private const val FRICTION = 1.6f
    private const val MAX_FLING = 8_000f
  }
}
