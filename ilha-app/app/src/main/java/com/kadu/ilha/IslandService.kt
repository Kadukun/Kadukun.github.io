package com.kadu.ilha

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.net.wifi.WifiManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.os.Vibrator
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast

data class MediaInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val playing: Boolean,
    val art: Bitmap?,
    val sessionActivity: PendingIntent?,
)

/**
 * Serviço em primeiro plano: mantém a ilha desenhada por cima de tudo, o tempo todo.
 */
class IslandService : Service() {

    companion object {
        const val CHANNEL = "ilha"
        const val ACTION_TOGGLE = "com.kadu.ilha.TOGGLE"
        const val ACTION_STOP = "com.kadu.ilha.STOP"

        @Volatile
        var running = false

        /** Instância em execução (para o serviço de acessibilidade avisar). */
        var current: IslandService? = null
            private set

        @Volatile
        var isStarting = false

        fun start(ctx: Context) {
            isStarting = true
            ctx.startForegroundService(Intent(ctx, IslandService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, IslandService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private lateinit var nm: NotificationManager
    private var lp: WindowManager.LayoutParams? = null
    private var view: IslandView? = null
    private var islandWm: WindowManager? = null
    private var strip: android.view.View? = null
    private var spy: android.view.View? = null
    private var stripWm: WindowManager? = null
    private var hiddenByUser = false
    lateinit var ai: AiClient
        private set

    private var batteryPct = -1
    private var charging = false

    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var mediaReady = false

    private var cameraManager: CameraManager? = null
    private var torchId: String? = null
    private var torchOn = false

    private val flagsBase =
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate() {
        super.onCreate()
        running = true
        isStarting = false
        current = this
        wm = getSystemService(WindowManager::class.java)
        audio = getSystemService(AudioManager::class.java)
        nm = getSystemService(NotificationManager::class.java)
        ai = AiClient(this)

        createChannel()
        startAsForeground()

        reg(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        reg(tickReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        reg(radioReceiver, IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        })
        Config.prefs(this).registerOnSharedPreferenceChangeListener(prefListener)

        IslandBus.onPosted = { n -> view?.peekNotif(n) }
        IslandBus.onChanged = { view?.onNotifsChanged() }
        IslandBus.onListenerConnected = { if (!mediaReady) setupMedia() }

        setupTorch()
        setupMedia()
        showIsland()
        showSpy()
        handler.postDelayed(sampleLoop, 2000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (view != null) {
                    hiddenByUser = true
                    removeIsland()
                    removeStrip()
                } else {
                    hiddenByUser = false
                    showStrip()
                    showIsland()
                }
            }
            ACTION_STOP -> {
                Config.prefs(this).edit().putBoolean(K.ENABLED, false).apply()
                stopSelf()
            }
            else -> {
                Config.prefs(this).edit().putBoolean(K.ENABLED, true).apply()
                showIsland()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (current === this) current = null
        removeIsland()
        removeStrip()
        removeSpy()
        try { unregisterReceiver(batteryReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(tickReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(radioReceiver) } catch (e: Exception) { }
        releaseVisualizer()
        Config.prefs(this).unregisterOnSharedPreferenceChangeListener(prefListener)
        IslandBus.onPosted = null
        IslandBus.onChanged = null
        IslandBus.onListenerConnected = null
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (e: Exception) { }
        try { controller?.unregisterCallback(mediaCallback) } catch (e: Exception) { }
        try { cameraManager?.unregisterTorchCallback(torchCallback) } catch (e: Exception) { }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        removeStrip()
        showStrip()
        view?.onScreenChanged()
        applyPosition()
    }

    // ---------------------------------------------------------------- janela

    /** Com o modo acessibilidade ligado, a Ilha fica POR CIMA da barra de status. */
    fun aboveStatusBar(): Boolean = IslandA11yService.instance != null

    /** Pílula encostada no topo, como continuação da barra. */
    fun attached(): Boolean = aboveStatusBar() && Config.load(this).attachTop

    private fun host(): Pair<WindowManager, Int> {
        val a = IslandA11yService.instance
        return if (a != null) {
            a.getSystemService(WindowManager::class.java) to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            wm to WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    fun rebuildWindows() {
        handler.post {
            removeIsland()
            removeStrip()
            showStrip()
            showIsland()
        }
    }

    /** Faixa preta que cobre a barra de status. Não recebe toques: deslizar ainda abre o painel da Samsung. */
    private fun showStrip() {
        if (strip != null || hiddenByUser) return
        val c = Config.load(this)
        if (!aboveStatusBar() || !c.hideStatusBar) return
        val (hwm, type) = host()
        val v = android.view.View(this)
        v.setBackgroundColor(c.bg or 0xFF000000.toInt())
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            statusBarHeight(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE
        )
        p.gravity = Gravity.TOP
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        p.title = "Ilha faixa"
        try {
            hwm.addView(v, p)
            strip = v
            stripWm = hwm
        } catch (e: Exception) { }
    }

    private fun removeStrip() {
        val v = strip ?: return
        strip = null
        try { stripWm?.removeView(v) } catch (e: Exception) { }
        stripWm = null
    }

    private fun showIsland() {
        if (view != null || hiddenByUser) return
        if (!aboveStatusBar() && !Settings.canDrawOverlays(this)) {
            updateNotification("Falta a permissão de sobreposição — toque para configurar")
            return
        }
        val (hwm, type) = host()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            flagsBase or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        params.title = "Ilha"
        lp = params
        computePosition(params)

        val v = IslandView(this)
        try {
            hwm.addView(v.root, params)
            view = v
            islandWm = hwm
            updateNotification(null)
        } catch (e: Exception) {
            updateNotification("Não foi possível mostrar a ilha: ${e.message}")
        }
    }

    private fun removeIsland() {
        val v = view ?: return
        view = null
        focusable = false
        v.dispose()
        try { islandWm?.removeView(v.root) } catch (e: Exception) { }
        islandWm = null
    }

    private fun computePosition(p: WindowManager.LayoutParams) {
        val c = Config.load(this)
        p.x = dp(c.offX)
        p.y = when {
            attached() -> 0
            aboveStatusBar() -> dp(c.offY)
            else -> dp(c.offY) + if (c.belowStatusBar) statusBarHeight() else 0
        }
    }

    fun applyPosition() {
        val p = lp ?: return
        val v = view ?: return
        computePosition(p)
        try { islandWm?.updateViewLayout(v.root, p) } catch (e: Exception) { }
    }

    fun windowY(): Int = lp?.y ?: 0

    // ---------------------------------------------------------------- janelinha espiã
    // Uma janela de 1 pixel, invisível e sem toque, que fica ABAIXO da barra de status.
    // Ela recebe a informação real de quando a barra some (tela cheia), coisa que a
    // ilha não recebe quando está por cima da barra (modo acessibilidade).

    private fun showSpy() {
        if (spy != null || Build.VERSION.SDK_INT < 30 || !Settings.canDrawOverlays(this)) return
        val v = android.view.View(this)
        val p = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.BOTTOM or Gravity.START
        p.alpha = 0f
        p.title = "Ilha espia"
        v.setOnApplyWindowInsetsListener { _, ins ->
            view?.onStatusBarHint(!ins.isVisible(android.view.WindowInsets.Type.statusBars()))
            ins
        }
        try {
            wm.addView(v, p)
            spy = v
        } catch (e: Exception) { }
    }

    private fun removeSpy() {
        val v = spy ?: return
        spy = null
        try { wm.removeView(v) } catch (e: Exception) { }
    }

    /** null = não dá para saber (sem a espiã). */
    fun isStatusBarHidden(): Boolean? {
        if (Build.VERSION.SDK_INT < 30) return null
        val ins = spy?.rootWindowInsets ?: return null
        return !ins.isVisible(android.view.WindowInsets.Type.statusBars())
    }

    /** Aberta = janela pode receber teclado e o botão voltar. */
    private var focusable = false

    /** Abrir a central NÃO pega o foco: o teclado do app de baixo continua aberto e nada treme. */
    fun setWindowExpanded(expanded: Boolean) {
        if (!expanded) setWindowFocusable(false)
    }

    fun isWindowFocusable() = focusable

    /** Só fica "focável" quando você toca no campo da IA (aí precisa do teclado). */
    fun setWindowFocusable(f: Boolean) {
        val p = lp ?: return
        val v = view ?: return
        if (focusable == f) return
        focusable = f
        p.flags = if (f) flagsBase else flagsBase or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        p.dimAmount = 0f
        try { islandWm?.updateViewLayout(v.root, p) } catch (e: Exception) { }
    }

    fun blurAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled

    fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    // ---------------------------------------------------------------- notificação fixa

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Ilha ativa", NotificationManager.IMPORTANCE_MIN)
        ch.setShowBadge(false)
        ch.description = "Mantém a ilha funcionando o tempo todo"
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String?): Notification {
        val f = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, SettingsActivity::class.java), f)
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, IslandService::class.java).setAction(ACTION_TOGGLE), f
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, IslandService::class.java).setAction(ACTION_STOP), f
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Ilha ativa")
            .setContentText(text ?: "Toque para personalizar")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Ocultar/mostrar", toggle).build())
            .addAction(Notification.Action.Builder(null as Icon?, "Desligar", stop).build())
            .build()
    }

    private fun startAsForeground() {
        val n = buildNotification(null)
        if (Build.VERSION.SDK_INT >= 34 && applicationInfo.targetSdkVersion >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    private fun updateNotification(text: String?) {
        try { nm.notify(1, buildNotification(text)) } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- receptores

    private fun reg(r: BroadcastReceiver, f: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(r, f)
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            batteryPct = if (level >= 0) level * 100 / scale else -1
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            view?.onBattery()
        }
    }

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            view?.onTick()
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == K.ENABLED -> if (!Config.load(this).enabled) stopSelf()
            key == K.HIDE_STATUSBAR || key == K.ATTACH_TOP || key == K.BG -> rebuildWindows()
            key != null && (key.startsWith("ai_") || key == K.START_ON_BOOT) -> Unit
            else -> {
                view?.applyConfig()
                applyPosition()
            }
        }
    }

    // ---------------------------------------------------------------- tema adaptativo (cor do fundo)

    /** Cor do fundo atrás da ilha (lida pelo modo acessibilidade). */
    var sampledColor: Int? = null
        private set

    private val sampleLoop = object : Runnable {
        override fun run() {
            sampleBackground()
            handler.postDelayed(this, 3000)
        }
    }

    private fun sampleBackground() {
        val v = view ?: return
        if (Build.VERSION.SDK_INT < 30) return
        if (Config.load(this).theme != "adaptativo" || v.expanded) return
        val a11y = IslandA11yService.instance ?: return
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) return
        try {
            a11y.takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val hb = result.hardwareBuffer
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                        if (hw != null) {
                            val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            val c = averageBesideIsland(bmp)
                            bmp.recycle()
                            if (c != null && c != sampledColor) {
                                sampledColor = c
                                view?.onSampledColor()
                            }
                        }
                    } catch (e: Exception) {
                    } finally {
                        hb.close()
                    }
                }

                override fun onFailure(errorCode: Int) {}
            })
        } catch (e: Exception) { }
    }

    /** Média da cor dos dois lados da ilha (não embaixo dela, para não ler a própria ilha). */
    private fun averageBesideIsland(b: Bitmap): Int? {
        val c = Config.load(this)
        val cx = b.width / 2 + dp(c.offX)
        val half = dp(c.pillW) / 2 + dp(c.touchPad) + dp(8)
        val band = dp(56)
        val yEnd = ((lp?.y ?: 0) + dp(c.pillH)).coerceIn(1, b.height)
        val stepPx = dp(4).coerceAtLeast(1)
        var r = 0L
        var g = 0L
        var bl = 0L
        var n = 0
        val ranges = listOf((cx - half - band) until (cx - half), (cx + half) until (cx + half + band))
        for (range in ranges) {
            for (x in range step stepPx) {
                if (x < 0 || x >= b.width) continue
                for (y in 0 until yEnd step stepPx) {
                    val px = b.getPixel(x, y)
                    r += android.graphics.Color.red(px)
                    g += android.graphics.Color.green(px)
                    bl += android.graphics.Color.blue(px)
                    n++
                }
            }
        }
        if (n == 0) return null
        return android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    fun ringerMode(): Int = audio.ringerMode

    fun batteryText(): String =
        if (batteryPct < 0) "" else "$batteryPct%" + if (charging) " ⚡" else ""

    // ---------------------------------------------------------------- mídia

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> pickController(list) }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateVisualizer()
            view?.onMediaChanged()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            view?.onMediaChanged()
        }

        override fun onSessionDestroyed() {
            try { controller?.unregisterCallback(this) } catch (e: Exception) { }
            controller = null
            refreshSessions()
        }
    }

    private fun listenerComponent() = ComponentName(this, NotifListener::class.java)

    private fun setupMedia() {
        if (!BuildConfig.NOTIFICATIONS) return
        val m = getSystemService(MediaSessionManager::class.java) ?: return
        msm = m
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(), handler)
            mediaReady = true
            pickController(m.getActiveSessions(listenerComponent()))
        } catch (e: SecurityException) {
            mediaReady = false // falta o acesso às notificações
        }
    }

    private fun refreshSessions() {
        try {
            pickController(msm?.getActiveSessions(listenerComponent()))
        } catch (e: Exception) {
            view?.onMediaChanged()
        }
    }

    private fun pickController(list: List<MediaController>?) {
        val best = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()
        val current = controller
        if (best != null && current != null && best.sessionToken == current.sessionToken) {
            view?.onMediaChanged()
            return
        }
        try { current?.unregisterCallback(mediaCallback) } catch (e: Exception) { }
        controller = best
        best?.registerCallback(mediaCallback, handler)
        updateVisualizer()
        view?.onMediaChanged()
    }

    fun mediaInfo(): MediaInfo? {
        val c = controller ?: return null
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.description?.title?.toString() ?: ""
        if (title.isBlank()) return null
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        return MediaInfo(c.packageName, title, artist, playing, art, c.sessionActivity)
    }

    fun mediaToggle() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
        else c.transportControls.play()
    }

    fun mediaNext() { controller?.transportControls?.skipToNext() }
    fun mediaPrev() { controller?.transportControls?.skipToPrevious() }

    // ---------------------------------------------------------------- lanterna

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                view?.onTilesChanged()
            }
        }
    }

    private fun setupTorch() {
        try {
            val cm = getSystemService(CameraManager::class.java) ?: return
            cameraManager = cm
            torchId = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            cm.registerTorchCallback(torchCallback, handler)
        } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- barras de som

    private var visualizer: Visualizer? = null
    private val levels = FloatArray(5)
    private var lastRealSound = 0L
    private val fake = FloatArray(5)

    fun isPlaying(): Boolean = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun updateVisualizer() {
        val playing = isPlaying()
        if (playing && visualizer == null) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            try {
                val v = Visualizer(0)
                val range = Visualizer.getCaptureSizeRange()
                v.captureSize = range[0].coerceAtLeast(128).coerceAtMost(range[1])
                v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                    override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft != null) computeBands(fft)
                    }
                }, (Visualizer.getMaxCaptureRate() / 2).coerceAtMost(20000), false, true)
                v.enabled = true
                visualizer = v
            } catch (e: Exception) {
                visualizer = null
            }
        } else if (!playing) {
            releaseVisualizer()
        }
    }

    private fun releaseVisualizer() {
        try { visualizer?.enabled = false } catch (e: Exception) { }
        try { visualizer?.release() } catch (e: Exception) { }
        visualizer = null
        for (i in levels.indices) levels[i] = 0f
    }

    private var peak = 0.3f
    private var fakeLoud = 0.5f
    private val PROFILE = floatArrayOf(0.5f, 0.78f, 1f, 0.78f, 0.5f)

    /** Divide o espectro em 5 faixas (graves → agudos). */
    private fun computeBands(fft: ByteArray) {
        val n = fft.size / 2
        val edges = intArrayOf(1, 3, 6, 12, 24, n.coerceAtLeast(25))
        val raw = FloatArray(5)
        var any = false
        for (b in 0 until 5) {
            var sum = 0.0
            var cnt = 0
            var k = edges[b]
            while (k < edges[b + 1] && k < n) {
                val re = fft[2 * k].toDouble()
                val im = fft[2 * k + 1].toDouble()
                sum += Math.hypot(re, im)
                cnt++
                k++
            }
            val avg = if (cnt > 0) sum / cnt else 0.0
            val lv = (Math.log10(1.0 + avg) / 1.6).toFloat().coerceIn(0f, 1f)
            raw[b] = lv
            if (lv > 0.05f) any = true
        }
        if (any) lastRealSound = System.currentTimeMillis()
        // volume geral com ganho automático (o grave sozinho não trava mais a barra no máximo)
        val loud = raw[0] * 0.3f + raw[1] * 0.25f + raw[2] * 0.2f + raw[3] * 0.15f + raw[4] * 0.1f
        peak = maxOf(peak * 0.992f, loud, 0.05f)
        val l = (loud / peak).coerceIn(0f, 1f)
        val avg = (raw.sum() / 5f).coerceAtLeast(0.01f)
        // os picos maiores no centro, diminuindo para as laterais; cada lado usa uma faixa
        // diferente do som para as barras não ficarem iguais
        val src = intArrayOf(4, 2, 0, 1, 3)
        for (i in 0 until 5) {
            val vary = (raw[src[i]] / avg).coerceIn(0.75f, 1.15f)
            levels[i] = (l * PROFILE[i] * vary).coerceIn(0f, 1f)
        }
    }

    /** Altura de cada barra (0..1). Usa o som real; se não houver, dança sozinha. */
    fun barLevels(): FloatArray {
        if (!isPlaying()) {
            for (i in fake.indices) fake[i] = 0.08f
            return fake
        }
        if (visualizer != null && System.currentTimeMillis() - lastRealSound < 1500) return levels
        val beat = if (System.currentTimeMillis() % 560 < 120) 1f else 0.55f + Math.random().toFloat() * 0.35f
        fakeLoud += (beat - fakeLoud) * 0.5f
        for (i in fake.indices) {
            fake[i] = (fakeLoud * PROFILE[i] * (0.85f + Math.random().toFloat() * 0.3f)).coerceIn(0f, 1f)
        }
        return fake
    }

    // ---------------------------------------------------------------- Wi-Fi e Bluetooth

    private val radioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            view?.onTilesChanged()
        }
    }

    private fun wifi(): WifiManager? = applicationContext.getSystemService(WifiManager::class.java)

    private fun bt(): BluetoothAdapter? = try {
        getSystemService(BluetoothManager::class.java)?.adapter
    } catch (e: Exception) {
        null
    }

    /** Texto de estado embaixo do atalho (null = sem estado). */
    fun tileState(id: String): String? = when (id) {
        "wifi", "bluetooth", "nao_perturbe", "rotacao", "lanterna" -> if (isTileActive(id)) "ligado" else "desligado"
        else -> null
    }

    /** Segurar o atalho: abre o ajuste completo. */
    fun openTileSettings(id: String): Boolean = when (id) {
        "wifi" -> launch(Intent(Settings.ACTION_WIFI_SETTINGS))
        "bluetooth" -> launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        "internet" -> launch(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        "nao_perturbe" -> launch(Intent("android.settings.ZEN_MODE_SETTINGS"))
        "rotacao" -> launch(Intent(Settings.ACTION_DISPLAY_SETTINGS))
        "som", "volume" -> launch(Intent(Settings.ACTION_SOUND_SETTINGS))
        "lanterna", "camera", "calculadora", "timer", "ia" -> false
        else -> performTile(id)
    }

    // ---------------------------------------------------------------- atalhos

    fun isTileActive(id: String): Boolean = try {
        when (id) {
            "lanterna" -> torchOn
            "wifi" -> wifi()?.isWifiEnabled == true
            "bluetooth" -> bt()?.isEnabled == true
            "nao_perturbe" -> nm.currentInterruptionFilter.let {
                it != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            }
            "rotacao" -> Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
            "som" -> audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
            else -> false
        }
    } catch (e: Exception) {
        false
    }

    fun tileEmoji(t: TileDef): String = when (t.id) {
        "som" -> when (audio.ringerMode) {
            AudioManager.RINGER_MODE_VIBRATE -> "📳"
            AudioManager.RINGER_MODE_SILENT -> "🔕"
            else -> "🔔"
        }
        "rotacao" -> if (isTileActive("rotacao")) "🔄" else "🔒"
        else -> t.emoji
    }

    fun tileLabel(t: TileDef): String = when (t.id) {
        "som" -> when (audio.ringerMode) {
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrar"
            AudioManager.RINGER_MODE_SILENT -> "Silencioso"
            else -> "Som"
        }
        "rotacao" -> if (isTileActive("rotacao")) "Rotação" else "Travada"
        else -> t.label
    }

    /** Executa o atalho. Retorna true quando o painel deve fechar. */
    fun performTile(id: String): Boolean {
        when (id) {
            "lanterna" -> {
                val tid = torchId
                if (tid == null) {
                    toast("Este aparelho não tem lanterna")
                } else {
                    try {
                        cameraManager?.setTorchMode(tid, !torchOn)
                    } catch (e: Exception) {
                        toast("A lanterna está ocupada")
                    }
                }
                return false
            }
            "wifi" -> {
                // liga/desliga direto (funciona porque o app é compilado com alvo do Android 9)
                val w = wifi()
                @Suppress("DEPRECATION")
                val ok = try { if (w == null) false else w.setWifiEnabled(!w.isWifiEnabled) } catch (e: Exception) { false }
                if (!ok) return launch(Intent(Settings.Panel.ACTION_WIFI))
                handler.postDelayed({ view?.onTilesChanged() }, 900)
                return false
            }
            "internet" -> return launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            "bluetooth" -> {
                val a = bt()
                @Suppress("DEPRECATION")
                val ok = try {
                    if (a == null) false else if (a.isEnabled) a.disable() else a.enable()
                } catch (e: Exception) {
                    false
                }
                if (!ok) return launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                handler.postDelayed({ view?.onTilesChanged() }, 900)
                return false
            }
            "volume" -> return launch(Intent(Settings.Panel.ACTION_VOLUME))
            "camera" -> return launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            "calculadora" -> return launch(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
            )
            "timer" -> return launch(Intent(AlarmClock.ACTION_SHOW_TIMERS))
            "ajustes" -> return launch(Intent(Settings.ACTION_SETTINGS))
            "ilha" -> {
                openIslandSettings()
                return true
            }
            "ia" -> {
                view?.focusAiInput()
                return false
            }
            "nao_perturbe" -> {
                if (!nm.isNotificationPolicyAccessGranted) {
                    requestDnd()
                    return true
                }
                nm.setInterruptionFilter(
                    if (isTileActive("nao_perturbe")) NotificationManager.INTERRUPTION_FILTER_ALL
                    else NotificationManager.INTERRUPTION_FILTER_PRIORITY
                )
                return false
            }
            "rotacao" -> {
                if (!Settings.System.canWrite(this)) {
                    requestWriteSettings()
                    return true
                }
                Settings.System.putInt(
                    contentResolver, Settings.System.ACCELEROMETER_ROTATION,
                    if (isTileActive("rotacao")) 0 else 1
                )
                return false
            }
            "som" -> {
                @Suppress("DEPRECATION")
                val hasVib = getSystemService(Vibrator::class.java)?.hasVibrator() == true
                val next = when (audio.ringerMode) {
                    AudioManager.RINGER_MODE_NORMAL ->
                        if (hasVib) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_SILENT
                    AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                try {
                    audio.ringerMode = next
                } catch (e: SecurityException) {
                    requestDnd()
                    return true
                }
                return false
            }
        }
        return false
    }

    private fun requestDnd() {
        toast("Permita o acesso ao Não perturbe para a Ilha")
        launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
    }

    fun requestWriteSettings() {
        toast("Permita que a Ilha altere configurações do sistema")
        launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
    }

    fun openIslandSettings() {
        launch(Intent(this, SettingsActivity::class.java))
    }

    // ---------------------------------------------------------------- brilho e volume

    fun brightness(): Int = try {
        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    } catch (e: Exception) {
        128
    }

    fun setBrightness(v: Int): Boolean {
        if (!Settings.System.canWrite(this)) return false
        return try {
            Settings.System.putInt(
                contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, v.coerceIn(1, 255))
            true
        } catch (e: Exception) {
            false
        }
    }

    fun volumeMax(): Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    fun volume(): Int = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    fun setVolume(v: Int) {
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- abrir coisas

    /** Retorna true se abriu algo (o painel então fecha). */
    fun launch(i: Intent): Boolean {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(i)
            true
        } catch (e: Exception) {
            toast("Não disponível neste aparelho")
            false
        }
    }

    fun sendPending(pi: PendingIntent?): Boolean {
        if (pi == null) return false
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun openNotif(n: NotifInfo) {
        if (!sendPending(n.intent)) {
            packageManager.getLaunchIntentForPackage(n.pkg)?.let { launch(it) }
        }
    }

    fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
