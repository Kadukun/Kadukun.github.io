package com.kadu.ilha

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val WRAP = -2
private const val MATCH = -1

/** Raiz da janela: detecta toque fora e botão voltar. */
class IslandRoot(ctx: Context) : FrameLayout(ctx) {
    var onOutside: (() -> Unit)? = null
    var onBack: (() -> Unit)? = null
    var isBackEnabled: () -> Boolean = { false }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutside?.invoke()
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && isBackEnabled()) {
            if (event.action == KeyEvent.ACTION_UP) onBack?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/** ScrollView com altura máxima (o painel nunca passa de ~85% da tela). */
class MaxHeightScrollView(ctx: Context) : ScrollView(ctx) {
    var maxHeightPx = 1 shl 29

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST))
    }
}

/**
 * A ilha: pílula (hora, bateria, ovelhinha, música, pop-ups) que se
 * transforma na central de controle. Tema Nuvem com pixel art.
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class IslandView(private val svc: IslandService) {

    private enum class Mode { NORMAL, FS_FULL, FS_TIME, FS_HIDDEN }

    private class Peek(val text: String, val onTap: () -> Unit)

    private val ctx: Context = svc
    private val handler = Handler(Looper.getMainLooper())
    private val imm: InputMethodManager? = ctx.getSystemService(InputMethodManager::class.java)
    private var cfg = Config.load(ctx)
    private val iconCache = HashMap<String, Drawable?>()

    val root = IslandRoot(ctx)
    private val shell = MorphFrame(ctx)
    private val collapsedRow = LinearLayout(ctx)
    private val cSheepBox = FrameLayout(ctx)
    private val cSheep = ImageView(ctx)
    private val cZ = ImageView(ctx)
    private val cLeft = TextView(ctx)
    private val cCenter = TextView(ctx)
    private val cRight = TextView(ctx)
    private val cHeart = ImageView(ctx)
    private val cBars = SoundBars(ctx, { svc.barLevels() }, Color.parseColor("#7FA7DC"))
    private val scroll = MaxHeightScrollView(ctx)
    private val sticky = LinearLayout(ctx)
    private var stickyShown = false

    // referências do painel aberto
    private var headerClock: TextView? = null
    private var headerDate: TextView? = null
    private var headerBattery: TextView? = null
    private var mediaBox: LinearLayout? = null
    private var tilesBox: LinearLayout? = null
    private var notifBox: LinearLayout? = null
    private var aiInput: EditText? = null
    private var aiQuestionView: TextView? = null
    private var aiAnswerView: TextView? = null
    private var aiNewChat: TextView? = null
    private var aiDraft = ""
    private var aiQuestion = ""
    private var aiAnswer = ""
    private var aiBusy = false
    private var askedWrite = false

    var expanded = false
        private set
    private var peek: Peek? = null
    private var mode = Mode.NORMAL
    private var fullscreen = false
    private var night = false
    private var animator: ValueAnimator? = null
    private var sizeAnimator: ValueAnimator? = null

    private val endPeek = Runnable {
        peek = null
        refreshCollapsed()
    }
    /** Em tela cheia com som: primeiro hora + barras; depois de ocioso, hora + bateria. */
    private var fsIdle = false
    private var barsOn = false
    private val fsToTime = Runnable {
        if (mode == Mode.FS_FULL && !expanded) {
            if (barsOn && !fsIdle) {
                fsIdle = true
                refreshCollapsed()
                scheduleFullscreenTimers()
            } else setMode(Mode.FS_TIME)
        }
    }
    private val afterPause = Runnable { if (!expanded) refreshCollapsed() }
    private val fsToHidden = Runnable { if (mode == Mode.FS_TIME && !expanded) vanish() }
    private val pollFullscreen = object : Runnable {
        override fun run() {
            checkFullscreen()
            handler.postDelayed(this, 1200)
        }
    }

    init {
        root.isBackEnabled = { expanded }
        root.onBack = { collapse() }
        root.onOutside = { if (expanded) collapse() }

        shell.outlineProvider = ViewOutlineProvider.BACKGROUND
        root.addView(shell, FrameLayout.LayoutParams(ctx.dp(cfg.pillW), ctx.dp(cfg.pillH), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        setupCollapsed()
        shell.addView(collapsedRow, FrameLayout.LayoutParams(ctx.dp(cfg.pillW), ctx.dp(cfg.pillH), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.visibility = View.GONE
        shell.addView(scroll, FrameLayout.LayoutParams(panelWidth(), WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        sticky.orientation = LinearLayout.VERTICAL
        sticky.visibility = View.GONE
        shell.addView(sticky, FrameLayout.LayoutParams(panelWidth(), WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        scroll.setOnScrollChangeListener { _, _, y, _, _ -> updateSticky(y) }

        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { _, insets ->
                if (svc.isStatusBarHidden() == null && !svc.aboveStatusBar()) {
                    onFullscreen(!insets.isVisible(WindowInsets.Type.statusBars()))
                }
                insets
            }
        }
        handler.postDelayed(pollFullscreen, 1500)

        night = Sprites.isNight(cfg)
        applyConfig()
    }

    // ================================================================ tema

    private fun pal(panel: Boolean): Palette = when (cfg.theme) {
        "classico" -> Palette.classico(cfg.bg, cfg.opacity, cfg.accent)
        "adaptativo" -> Palette.adaptativo(svc.sampledColor ?: Color.BLACK, panel)
        else -> Palette.NUVEM
    }

    private fun pillPal() = pal(false)
    private fun panelPal() = pal(true)

    private fun applyPillLook() {
        val p = pillPal()
        shell.fillColor = p.pillBg
        shell.strokeColor = p.line
        shell.strokeWidthPx = if (p.line != 0) ctx.dpf(2f) else 0f
        listOf(cLeft, cCenter, cRight).forEach {
            it.setTextColor(p.text)
            it.typeface = PixelFont.get(ctx, true)
        }
        cCenter.typeface = PixelFont.get(ctx, false)
        cHeart.setImageDrawable(PixelIcons.of("heart", p.accent))
        cZ.setImageDrawable(zzzDrawable(p.accent))
        cBars.setColor(p.accent)
    }

    private fun font(bold: Boolean = false) = PixelFont.get(ctx, bold)

    // ================================================================ pílula recolhida

    private fun setupCollapsed() {
        collapsedRow.orientation = LinearLayout.HORIZONTAL
        collapsedRow.gravity = Gravity.CENTER_VERTICAL
        collapsedRow.setPadding(ctx.dp(6), 0, ctx.dp(14), 0)

        cSheep.scaleType = ImageView.ScaleType.FIT_CENTER
        cSheepBox.addView(cSheep, FrameLayout.LayoutParams(ctx.dp(40), ctx.dp(30), Gravity.CENTER))
        cSheepBox.addView(cZ, FrameLayout.LayoutParams(ctx.dp(9), ctx.dp(9), Gravity.TOP or Gravity.END))
        cSheepBox.clipChildren = false
        collapsedRow.addView(cSheepBox, LinearLayout.LayoutParams(ctx.dp(42), ctx.dp(34)).apply { marginEnd = ctx.dp(4) })

        cLeft.textSize = 14f
        cLeft.maxLines = 1
        collapsedRow.addView(cLeft, LinearLayout.LayoutParams(WRAP, WRAP))

        cCenter.textSize = 13f
        cCenter.setSingleLine(true)
        cCenter.ellipsize = TextUtils.TruncateAt.MARQUEE
        cCenter.marqueeRepeatLimit = -1
        cCenter.isSelected = true
        cCenter.gravity = Gravity.CENTER
        collapsedRow.addView(cCenter, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginStart = ctx.dp(6)
            marginEnd = ctx.dp(6)
        })

        cRight.textSize = 14f
        cRight.maxLines = 1
        collapsedRow.addView(cRight, LinearLayout.LayoutParams(WRAP, WRAP))
        collapsedRow.addView(cHeart, LinearLayout.LayoutParams(ctx.dp(14), ctx.dp(13)).apply { marginStart = ctx.dp(6) })
        cBars.visibility = View.GONE
        collapsedRow.addView(cBars, LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(18)).apply { marginStart = ctx.dp(6) })

        val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                onPillTap()
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (velocityY > 300 && mode != Mode.FS_HIDDEN) expand()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (mode == Mode.FS_HIDDEN) return
                haptic()
                svc.openIslandSettings()
            }
        })
        // A área de toque é a janela inteira (pílula + margem invisível em volta).
        root.setOnTouchListener { _, ev -> if (expanded) false else detector.onTouchEvent(ev) }
    }

    private fun onPillTap() {
        when (mode) {
            Mode.FS_HIDDEN -> reappear()
            else -> {
                val p = peek
                if (p != null) {
                    handler.removeCallbacks(endPeek)
                    endPeek.run()
                    p.onTap()
                } else {
                    expand()
                }
            }
        }
    }

    private fun refreshCollapsedContent() {
        val timeOnly = mode == Mode.FS_TIME || mode == Mode.FS_HIDDEN
        if (timeOnly) collapsedRow.setPadding(0, 0, 0, 0) else collapsedRow.setPadding(ctx.dp(6), 0, ctx.dp(14), 0)
        (cCenter.layoutParams as? LinearLayout.LayoutParams)?.let {
            val m = if (timeOnly) 0 else ctx.dp(6)
            if (it.marginStart != m) {
                it.marginStart = m
                it.marginEnd = m
                cCenter.layoutParams = it
            }
        }
        if (!timeOnly) {
            cCenter.textSize = 13f
            cCenter.ellipsize = TextUtils.TruncateAt.MARQUEE
        }
        val p = peek
        val m = if (cfg.showMedia) svc.mediaInfo() else null
        val pp = pillPal()
        cSheepBox.visibility = if (cfg.mascot && mode != Mode.FS_TIME) View.VISIBLE else View.GONE
        cSheep.setImageDrawable(Sprites.sheep(ctx, false, night))
        cZ.visibility = if (night) View.VISIBLE else View.GONE
        cHeart.visibility = if (pp.cute && cfg.showBattery && mode != Mode.FS_TIME && p == null) View.VISIBLE else View.GONE
        val playing = cfg.showMedia && m != null && m.playing
        val wasBars = cBars.visibility == View.VISIBLE
        val bars = playing && p == null && (mode == Mode.NORMAL || (mode == Mode.FS_FULL && !fsIdle))
        barsOn = bars
        cBars.visibility = if (bars) View.VISIBLE else View.GONE
        when {
            mode == Mode.FS_TIME -> {
                cLeft.visibility = View.GONE
                cCenter.text = timeText()
                cCenter.typeface = font(true)
                cCenter.textSize = 15f
                cCenter.ellipsize = null
                cRight.visibility = View.GONE
            }
            p != null -> {
                cLeft.visibility = View.GONE
                cCenter.text = p.text
                cCenter.typeface = font(false)
                cRight.visibility = View.GONE
            }
            bars -> {
                // vídeo ou música tocando: só a hora e as barras de som (sem o título)
                cLeft.visibility = View.VISIBLE
                cLeft.text = timeText()
                cCenter.text = ""
                cRight.visibility = View.GONE
                cHeart.visibility = View.GONE
            }
            else -> {
                cLeft.visibility = if (cfg.showClock) View.VISIBLE else View.GONE
                cLeft.text = timeText()
                cCenter.text = ""
                cRight.visibility = if (cfg.showBattery) View.VISIBLE else View.GONE
                cRight.text = svc.batteryText().replace(" ⚡", "")
                cRight.setTextColor(pp.text)
                if (wasBars && cRight.visibility == View.VISIBLE) {
                    cRight.alpha = 0f
                    cRight.translationY = ctx.dpf(4f)
                    cRight.animate().alpha(1f).translationY(0f).setDuration(260).start()
                }
            }
        }
    }

    private fun refreshCollapsed() {
        refreshCollapsedContent()
        if (!expanded) animatePillSize(collapsedWidth(), pillHeight())
    }

    private fun showPeek(p: Peek) {
        if (expanded || mode != Mode.NORMAL) return // em tela cheia, a ilha fica quietinha
        peek = p
        haptic()
        refreshCollapsed()
        handler.removeCallbacks(endPeek)
        handler.postDelayed(endPeek, 4500)
    }

    // ================================================================ tamanhos

    private fun screenW() = ctx.resources.displayMetrics.widthPixels
    private fun screenH() = ctx.resources.displayMetrics.heightPixels

    private fun pillHeight(): Int = when (mode) {
        Mode.FS_TIME, Mode.FS_HIDDEN -> ctx.dp(30)
        else -> {
            val h = ctx.dp(cfg.pillH)
            if (svc.attached()) maxOf(h, svc.statusBarHeight()) else h
        }
    }

    private fun collapsedWidth(): Int {
        if (mode == Mode.FS_TIME || mode == Mode.FS_HIDDEN) {
            val paint = android.text.TextPaint().apply {
                typeface = font(true)
                textSize = ctx.resources.displayMetrics.scaledDensity * 15f
            }
            return (paint.measureText(timeText()) + ctx.dp(30)).toInt().coerceAtLeast(ctx.dp(56))
        }
        val base = ctx.dp(cfg.pillW)
        val wide = peek != null
        val maxW = screenW() - ctx.dp(24)
        return (if (wide) (base * 1.8f).roundToInt() else base).coerceAtMost(maxW).coerceAtLeast(ctx.dp(60))
    }

    private fun pillRadius(): Float = minOf(ctx.dpf(cfg.pillRadius.toFloat()), pillHeight() / 2f)
    private fun panelRadius(): Float = ctx.dpf(cfg.radius.toFloat())
    private fun panelWidth(): Int = ctx.dp(cfg.panelW).coerceAtMost(screenW() - ctx.dp(24))
    private fun maxPanelHeight(): Int = ((screenH() * 0.85f).toInt() - svc.windowY()).coerceAtLeast(ctx.dp(200))

    private fun setRowSize(w: Int, h: Int) {
        val lp = collapsedRow.layoutParams as FrameLayout.LayoutParams
        lp.width = w
        lp.height = h
        collapsedRow.layoutParams = lp
    }

    /** Muda o tamanho da pílula recolhida (pop-up, música, modo tela cheia). */
    private fun animatePillSize(toW: Int, toH: Int, onEnd: (() -> Unit)? = null) {
        val lp = shell.layoutParams
        if (animator?.isRunning == true && !expanded) return // fechando: o fim da animação já acerta o tamanho
        val fromW = if (lp.width > 0) lp.width else shell.width
        val fromH = if (lp.height > 0) lp.height else shell.height
        shell.radius = pillRadius()
        if (sizeAnimator?.isRunning != true && fromW == toW && fromH == toH && lp.width == toW && lp.height == toH) {
            setRowSize(toW, toH)
            onEnd?.invoke()
            return
        }
        sizeAnimator?.cancel()
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 380
        a.interpolator = OvershootInterpolator(0.8f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            val w = (fromW + (toW - fromW) * f).roundToInt().coerceAtLeast(1)
            val h = (fromH + (toH - fromH) * f).roundToInt().coerceAtLeast(1)
            lp.width = w
            lp.height = h
            shell.layoutParams = lp
            setRowSize(w, h)
        }
        a.addListener(endListener { onEnd?.invoke() })
        sizeAnimator = a
        a.start()
    }

    /**
     * Quando a janela muda de largura, o Android às vezes mostra 1 quadro com o desenho
     * novo ainda na posição antiga (pulinho para a esquerda). Escondemos só esse quadro.
     */
    private fun resizeWindowQuietly(change: () -> Unit) {
        shell.alpha = 0f
        change()
        root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                root.viewTreeObserver.removeOnGlobalLayoutListener(this)
                root.postOnAnimation { root.postOnAnimation { shell.alpha = 1f } }
            }
        })
        handler.postDelayed({ shell.alpha = 1f }, 120) // segurança
    }

    private fun endListener(onEnd: () -> Unit) = object : AnimatorListenerAdapter() {
        var cancelled = false
        override fun onAnimationCancel(animation: Animator) {
            cancelled = true
        }

        override fun onAnimationEnd(animation: Animator) {
            if (!cancelled) onEnd()
        }
    }

    // ================================================================ abrir / fechar (fluido)

    fun expand(focusAi: Boolean = false) {
        if (expanded) {
            if (focusAi) focusAiInput()
            return
        }
        if (mode == Mode.FS_HIDDEN) return
        expanded = true
        handler.removeCallbacks(endPeek)
        handler.removeCallbacks(fsToTime)
        handler.removeCallbacks(fsToHidden)
        peek = null
        sizeAnimator?.cancel()
        animator?.cancel()

        // 1) monta TUDO antes, no tamanho final
        buildPanel()
        val w = panelWidth()
        val slp = scroll.layoutParams as FrameLayout.LayoutParams
        slp.width = w
        scroll.layoutParams = slp
        scroll.maxHeightPx = maxPanelHeight()
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxPanelHeight(), View.MeasureSpec.AT_MOST)
        )
        val h = scroll.measuredHeight

        // 2) forma de partida = a pílula atual, já dentro do tamanho final
        val curW = (if (shell.width > 0) shell.width else collapsedWidth()).toFloat()
        val curH = (if (shell.height > 0) shell.height else pillHeight()).toFloat()
        val l0 = (w - curW) / 2f
        val r0 = shell.radius
        shell.followBounds = false
        shell.setShape(l0, 0f, l0 + curW, curH, r0)
        val lp = shell.layoutParams
        lp.width = w
        lp.height = h
        shell.layoutParams = lp // a janela muda de tamanho UMA vez só

        val pp = pillPal()
        val panel = panelPal()
        shell.strokeColor = panel.line
        shell.strokeWidthPx = if (panel.line != 0) ctx.dpf(2.5f) else 0f

        scroll.visibility = View.VISIBLE
        scroll.alpha = 0f
        scroll.scaleX = 0.96f
        scroll.scaleY = 0.96f
        scroll.pivotX = w / 2f
        scroll.pivotY = 0f
        collapsedRow.animate().cancel()
        collapsedRow.animate().alpha(0f).setStartDelay(0).setDuration(110)
            .withEndAction { if (expanded) collapsedRow.visibility = View.INVISIBLE }.start()
        scroll.animate().cancel()
        scroll.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(70).setDuration(300)
            .setInterpolator(DecelerateInterpolator(1.6f)).start()

        svc.setWindowExpanded(true)
        haptic()

        val argb = ArgbEvaluator()
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 440
        a.interpolator = OvershootInterpolator(0.7f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            val fc = f.coerceIn(0f, 1f)
            shell.setShape(
                l0 * (1 - f), 0f,
                (l0 + curW) + (w - (l0 + curW)) * f,
                curH + (h - curH) * f,
                r0 + (panelRadius() - r0) * fc
            )
            shell.fillColor = argb.evaluate(fc, pp.pillBg, panel.panelBg) as Int
        }
        a.addListener(endListener {
            if (expanded) {
                shell.followBounds = true
                shell.radius = panelRadius()
                val l = shell.layoutParams
                l.height = ViewGroup.LayoutParams.WRAP_CONTENT
                shell.layoutParams = l
                shell.setShape(0f, 0f, shell.width.toFloat(), shell.height.toFloat(), panelRadius())
            }
        })
        animator = a
        a.start()
        if (focusAi) handler.postDelayed({ focusAiInput() }, 480)
    }

    fun collapse() {
        if (!expanded) return
        sticky.visibility = View.GONE
        stickyShown = false
        hideKeyboard()
        expanded = false
        svc.setWindowExpanded(false)
        animator?.cancel()

        if (fullscreen && mode == Mode.FS_FULL) mode = Mode.FS_TIME
        val w = shell.width.toFloat()
        val h = shell.height.toFloat()
        val lp = shell.layoutParams
        lp.height = h.toInt().coerceAtLeast(1)
        shell.layoutParams = lp

        val tw = collapsedWidth().toFloat()
        val th = pillHeight().toFloat()
        val l1 = (w - tw) / 2f
        val r0 = shell.radius
        val r1 = pillRadius()
        shell.followBounds = false

        refreshCollapsedContent()
        setRowSize(tw.toInt(), th.toInt())
        val panel = panelPal()
        val pp = pillPal()

        scroll.animate().cancel()
        scroll.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setStartDelay(0).setDuration(150).start()
        collapsedRow.animate().cancel()
        collapsedRow.visibility = View.VISIBLE
        collapsedRow.alpha = 0f
        collapsedRow.animate().alpha(1f).setStartDelay(200).setDuration(180).start()

        val argb = ArgbEvaluator()
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 380
        a.interpolator = DecelerateInterpolator(1.4f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            shell.setShape(l1 * f, 0f, w + (l1 + tw - w) * f, h + (th - h) * f, r0 + (r1 - r0) * f)
            shell.fillColor = argb.evaluate(f, panel.panelBg, pp.pillBg) as Int
        }
        a.addListener(endListener {
            if (!expanded) {
                scroll.visibility = View.GONE
                resizeWindowQuietly {
                    val l = shell.layoutParams
                    l.width = tw.toInt()
                    l.height = th.toInt()
                    shell.layoutParams = l
                    shell.followBounds = true
                    shell.setShape(l1, 0f, l1 + tw, th, r1) // continua no centro até o novo tamanho valer
                }
                applyPillLook()
                if (fullscreen && cfg.fsAutoHide) {
                    if (mode == Mode.NORMAL) setMode(Mode.FS_FULL) else scheduleFullscreenTimers()
                } else if (mode != Mode.NORMAL) {
                    setMode(Mode.NORMAL)
                }
            }
        })
        animator = a
        a.start()
    }

    // ================================================================ tela cheia

    private fun checkFullscreen() {
        if (Build.VERSION.SDK_INT < 30) return
        val hidden = svc.isStatusBarHidden() ?: run {
            if (svc.aboveStatusBar()) return // sem a espiã, não dá para saber com segurança
            val ins = root.rootWindowInsets ?: return
            !ins.isVisible(WindowInsets.Type.statusBars())
        }
        onFullscreen(hidden)
    }

    /** Chamado pela janelinha espiã quando a barra de status aparece ou some. */
    fun onStatusBarHint(hidden: Boolean) {
        onFullscreen(hidden)
    }

    private fun onFullscreen(fs: Boolean) {
        if (fs == fullscreen) return
        fullscreen = fs
        if (expanded) return
        if (fs && cfg.fsAutoHide) {
            setMode(Mode.FS_FULL)
        } else {
            handler.removeCallbacks(fsToTime)
            handler.removeCallbacks(fsToHidden)
            if (mode != Mode.NORMAL) {
                shell.animate().cancel()
                shell.alpha = 1f
                shell.scaleX = 1f
                shell.scaleY = 1f
                setMode(Mode.NORMAL)
            }
        }
    }

    private fun setMode(m: Mode) {
        if (m == Mode.FS_FULL && mode != Mode.FS_FULL) fsIdle = false
        mode = m
        handler.removeCallbacks(fsToTime)
        handler.removeCallbacks(fsToHidden)
        refreshCollapsedContent()
        animatePillSize(collapsedWidth(), pillHeight())
        scheduleFullscreenTimers()
    }

    private fun scheduleFullscreenTimers() {
        handler.removeCallbacks(fsToTime)
        handler.removeCallbacks(fsToHidden)
        when (mode) {
            Mode.FS_FULL -> handler.postDelayed(fsToTime, cfg.fsT1 * 1000L)
            Mode.FS_TIME -> handler.postDelayed(fsToHidden, cfg.fsT2 * 1000L)
            else -> Unit
        }
    }

    /** Encolhe até virar uma bolinha e some, numa animação só. */
    private fun vanish() {
        mode = Mode.FS_HIDDEN
        collapsedRow.animate().cancel()
        collapsedRow.animate().alpha(0f).setDuration(140).start()
        val w = shell.width.toFloat()
        val h = shell.height.toFloat()
        val dot = ctx.dpf(12f)
        val cx = w / 2f
        val cy = h / 2f
        shell.followBounds = false
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 520
        a.interpolator = DecelerateInterpolator(1.2f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            val f1 = (f / 0.65f).coerceAtMost(1f)          // 1ª parte: vira bolinha
            val f2 = ((f - 0.65f) / 0.35f).coerceIn(0f, 1f) // 2ª parte: some
            val cw = w + (dot - w) * f1
            val ch = h + (dot - h) * f1
            val s = 1f - f2
            shell.setShape(cx - cw * s / 2f, cy - ch * s / 2f, cx + cw * s / 2f, cy + ch * s / 2f, minOf(cw, ch) / 2f)
            shell.alpha = 1f - f2 * 0.9f
        }
        a.addListener(endListener {
            if (mode == Mode.FS_HIDDEN) shell.alpha = 0f // invisível, mas o toque ali traz de volta
        })
        animator = a
        a.start()
    }

    private fun reappear() {
        animator?.cancel()
        mode = Mode.FS_TIME
        refreshCollapsedContent()
        shell.followBounds = true
        shell.setShape(0f, 0f, shell.width.toFloat(), shell.height.toFloat(), pillRadius())
        shell.alpha = 1f
        shell.scaleX = 0.6f
        shell.scaleY = 0.6f
        shell.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(1.5f)).start()
        collapsedRow.animate().cancel()
        collapsedRow.alpha = 1f
        haptic()
        scheduleFullscreenTimers()
    }

    // ================================================================ painel aberto

    private fun tv(text: String, size: Float, bold: Boolean = false, alpha: Float = 1f, color: Int? = null): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(color ?: panelPal().text)
            typeface = font(bold)
            this.alpha = alpha
        }

    private fun icon(name: String, color: Int, wDp: Int, hDp: Int = wDp): ImageView = ImageView(ctx).apply {
        setImageDrawable(PixelIcons.of(name, color))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(wDp), ctx.dp(hDp))
    }

    private fun buildPanel() {
        val pal = panelPal()
        val p = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(14), ctx.dp(18), ctx.dp(16))
        }

        // ---- cabeçalho: ovelhinha, hora, data, dias da semana, bateria
        val headerWrap = FrameLayout(ctx)
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (cfg.mascot) {
            val box = FrameLayout(ctx).apply { clipChildren = false }
            box.addView(ImageView(ctx).apply { setImageDrawable(Sprites.sheep(ctx, true, night)) },
                FrameLayout.LayoutParams(ctx.dp(80), ctx.dp(60), Gravity.CENTER))
            if (night) {
                box.addView(ImageView(ctx).apply { setImageDrawable(zzzDrawable(pal.accent)) },
                    FrameLayout.LayoutParams(ctx.dp(15), ctx.dp(15), Gravity.TOP or Gravity.END).apply { topMargin = -ctx.dp(2) })
                box.addView(ImageView(ctx).apply { setImageDrawable(zzzDrawable(pal.soft)) },
                    FrameLayout.LayoutParams(ctx.dp(10), ctx.dp(10), Gravity.TOP or Gravity.END).apply { topMargin = -ctx.dp(10); marginEnd = -ctx.dp(12) })
            }
            header.addView(box, LinearLayout.LayoutParams(ctx.dp(84), ctx.dp(64)).apply { marginEnd = ctx.dp(14) })
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        headerClock = tv(timeText(), 32f, bold = true).also { col.addView(it) }
        headerDate = tv(dateText(), 13f, alpha = 0.75f).also { col.addView(it) }
        if (pal.cute) col.addView(weekDots(pal), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = ctx.dp(5) })
        header.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        right.addView(icon("up", Ui.withAlpha(pal.text, 0xAA), 14, 8).apply {
            (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.END
        })
        val batRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBattery = tv(svc.batteryText(), 15f, bold = true).also { batRow.addView(it) }
        if (pal.cute) batRow.addView(icon("heart", pal.accent, 18, 16).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = ctx.dp(6) })
        right.addView(batRow, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = ctx.dp(18) })
        header.addView(right)
        header.setOnClickListener { collapse() }
        headerWrap.addView(header, FrameLayout.LayoutParams(MATCH, WRAP))
        if (pal.cute) headerWrap.addView(starGarland(pal), FrameLayout.LayoutParams(ctx.dp(110), ctx.dp(42), Gravity.TOP or Gravity.END).apply {
            marginEnd = ctx.dp(70)
            topMargin = -ctx.dp(14)
        })
        p.addView(headerWrap)

        // ---- assistente
        aiInput = null
        aiQuestionView = null
        aiAnswerView = null
        aiNewChat = null
        if (cfg.showAi) {
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            buildAi(box, pal)
            p.addView(box, topMargin(12))
        }

        mediaBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(12)) }
        fillMedia()

        tilesBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(8)) }
        fillTiles()

        if (cfg.showSliders) {
            askedWrite = false
            p.addView(sliderRow("sun", 255, svc.brightness(), pal) { v ->
                if (!svc.setBrightness(v) && !askedWrite) {
                    askedWrite = true
                    svc.requestWriteSettings()
                    collapse()
                }
            }, topMargin(12))
            p.addView(sliderRow("vol", svc.volumeMax(), svc.volume(), pal) { v -> svc.setVolume(v) }, topMargin(6))
        }

        notifBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(12)) }
        fillNotifs()

        if (pal.cute) {
            p.addView(tv(if (night) "(｡-ω-)zzZ ☁" else "(｡•ᴗ•｡) ☁ ♡", 14f, color = pal.soft).apply {
                gravity = Gravity.CENTER
            }, topMargin(8))
        }

        scroll.removeAllViews()
        scroll.addView(p, FrameLayout.LayoutParams(MATCH, WRAP))
        scroll.scrollTo(0, 0)
    }

    private fun weekDots(pal: Palette): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val names = arrayOf("Dom", "Seg", "Ter", "Qua", "Qui", "Sex", "Sáb")
        val today = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1
        val order = intArrayOf(1, 2, 3, 4, 5, 6, 0)
        for (i in order) {
            val on = i == today
            row.addView(View(ctx).apply {
                background = Shapes.oval(if (on) pal.accent else Color.TRANSPARENT, pal.line, ctx.dp(1))
            }, LinearLayout.LayoutParams(ctx.dp(8), ctx.dp(8)).apply { marginEnd = ctx.dp(3) })
            row.addView(tv(names[i], 10f, bold = true, alpha = 0.8f), LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = ctx.dp(6) })
        }
        return row
    }

    private fun starGarland(pal: Palette): View {
        val f = FrameLayout(ctx)
        val pos = arrayOf(intArrayOf(8, 22), intArrayOf(36, 12), intArrayOf(64, 28), intArrayOf(92, 16))
        for (xy in pos) {
            f.addView(View(ctx).apply { setBackgroundColor(Ui.withAlpha(pal.soft, 0x99)) },
                FrameLayout.LayoutParams(ctx.dp(1), ctx.dp(xy[1])).apply { leftMargin = ctx.dp(xy[0] + 5) })
            f.addView(ImageView(ctx).apply { setImageDrawable(PixelIcons.of("star", pal.soft)) },
                FrameLayout.LayoutParams(ctx.dp(11), ctx.dp(11)).apply { leftMargin = ctx.dp(xy[0]); topMargin = ctx.dp(xy[1]) })
        }
        return f
    }

    private fun cardBg(pal: Palette, radiusDp: Float): Drawable =
        Shapes.rounded(pal.card, ctx.dpf(radiusDp), pal.cardLine, if (pal.cardLine != 0) ctx.dp(2) else 0)

    private fun circleBtn(name: String, pal: Palette, onClick: () -> Unit): View = FrameLayout(ctx).apply {
        background = Shapes.circleButton(if (pal.cute) pal.pillBg else pal.tileBg, pal.tileLine, if (pal.tileLine != 0) ctx.dp(2) else 0, pal.tileShadow, ctx.dp(2))
        addView(ImageView(ctx).apply { setImageDrawable(PixelIcons.of(name, pal.icon)) },
            FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(16), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(42), ctx.dp(44)).apply { marginStart = ctx.dp(6) }
        setOnClickListener {
            haptic()
            onClick()
        }
    }

    private fun fillMedia() {
        val box = mediaBox ?: return
        box.removeAllViews()
        val m = if (cfg.showMedia) svc.mediaInfo() else null
        if (m == null) {
            box.visibility = View.GONE
            return
        }
        val pal = panelPal()
        box.visibility = View.VISIBLE
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            background = cardBg(pal, 18f)
        }
        val art = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Shapes.rounded(if (pal.cute) Color.parseColor("#E3EFFC") else Ui.withAlpha(pal.text, 0x22), ctx.dpf(12f), pal.line, if (pal.line != 0) ctx.dp(2) else 0)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            val bmp = m.art
            if (bmp != null) {
                setImageBitmap(bmp)
            } else if (cfg.mascot) {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(ctx.dp(4), ctx.dp(6), ctx.dp(4), ctx.dp(6))
                setImageDrawable(Sprites.sheep(ctx, false, night))
            } else {
                setImageDrawable(appIcon(m.pkg))
            }
        }
        card.addView(art, LinearLayout.LayoutParams(ctx.dp(52), ctx.dp(52)))
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(12), 0, ctx.dp(8), 0)
        }
        texts.addView(tv(m.title, 15f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (m.artist.isNotBlank()) {
            texts.addView(tv(m.artist, 13f, alpha = 0.7f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(circleBtn("prev", pal) { svc.mediaPrev() })
        card.addView(circleBtn(if (m.playing) "pause" else "play", pal) { svc.mediaToggle() })
        card.addView(circleBtn("next", pal) { svc.mediaNext() })
        card.setOnClickListener { if (svc.sendPending(m.sessionActivity)) collapse() }
        box.addView(card)
    }

    private fun fillTiles() {
        val box = tilesBox ?: return
        box.removeAllViews()
        val defs = cfg.tiles.mapNotNull { Tiles.byId(it) }
        if (defs.isEmpty()) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val cols = cfg.columns.coerceIn(3, 6)
        for (rowDefs in defs.chunked(cols)) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until cols) {
                val v: View = if (i < rowDefs.size) tileView(rowDefs[i]) else View(ctx)
                row.addView(v, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            box.addView(row, topMargin(6))
        }
    }

    private fun tileView(t: TileDef): View {
        val pal = panelPal()
        val active = svc.isTileActive(t.id)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(4))
        }
        val sq = FrameLayout(ctx).apply {
            background = if (active) {
                Shapes.button(pal.tileOn, ctx.dpf(20f), pal.tileOnShadow, if (pal.tileOnShadow != 0) ctx.dp(2) else 0, pal.tileOnShadow, ctx.dp(3))
            } else {
                Shapes.button(pal.tileBg, ctx.dpf(20f), pal.tileLine, if (pal.tileLine != 0) ctx.dp(2) else 0, pal.tileShadow, ctx.dp(3))
            }
            addView(ImageView(ctx).apply {
                setImageDrawable(PixelIcons.of(PixelIcons.forTile(t.id, svc), if (active) pal.iconOn else pal.icon))
            }, FrameLayout.LayoutParams(ctx.dp(28), ctx.dp(28), Gravity.CENTER).apply { bottomMargin = ctx.dp(2) })
        }
        col.addView(sq, LinearLayout.LayoutParams(ctx.dp(60), ctx.dp(62)))
        col.addView(tv(svc.tileLabel(t), 11.5f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(4) })
        val state = svc.tileState(t.id)
        if (state != null) {
            col.addView(tv(state, 10f, alpha = 0.65f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        col.setOnClickListener { tileClick(t) }
        col.setOnLongClickListener {
            haptic()
            if (svc.openTileSettings(t.id)) collapse()
            true
        }
        return col
    }

    private fun tileClick(t: TileDef) {
        haptic()
        val close = svc.performTile(t.id)
        if (close) collapse() else handler.postDelayed({ if (expanded) fillTiles() }, 300)
    }

    private fun sliderRow(iconName: String, max: Int, value: Int, pal: Palette, onChange: (Int) -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(icon(iconName, pal.accent, 22, 20).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.dp(10)
        })
        row.addView(PixelSlider(ctx, max, value, pal, onChange), LinearLayout.LayoutParams(0, ctx.dp(26), 1f))
        return row
    }

    private fun fillNotifs() {
        val box = notifBox ?: return
        box.removeAllViews()
        val list = IslandBus.notifs.take(15)
        if (!cfg.showNotifList || list.isEmpty()) {
            box.visibility = View.GONE
            return
        }
        val pal = panelPal()
        box.visibility = View.VISIBLE
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv("Notificações (${IslandBus.notifs.size})", 13.5f, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(tv("Limpar", 13f, alpha = 0.7f).apply {
            setPadding(ctx.dp(12), ctx.dp(6), 0, ctx.dp(6))
            setOnClickListener { IslandBus.clear() }
        })
        box.addView(head)

        for (n in list) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
                background = cardBg(pal, 16f)
            }
            val ic = ImageView(ctx).apply {
                setImageDrawable(if (pal.cute) PixelIcons.of("heart", pal.accent) else appIcon(n.pkg))
            }
            row.addView(ic, LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(26)))
            val t = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(10), 0, 0, 0)
            }
            t.addView(tv("${n.app} · ${ago(n.time)}", 11f, alpha = 0.6f))
            if (n.title.isNotBlank()) {
                t.addView(tv(n.title, 13.5f, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (n.text.isNotBlank()) {
                t.addView(tv(n.text, 13.5f).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            row.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
            row.setOnClickListener {
                svc.openNotif(n)
                collapse()
            }
            box.addView(row, topMargin(6))
        }
    }

    /**
     * Central de notificações: quando você rola até as notificações, elas sobem por cima
     * dos atalhos e um cabeçalho fixo "Central de notificações" aparece no topo.
     * Puxando para baixo, os atalhos voltam.
     */
    private fun updateSticky(scrollY: Int) {
        val nb = notifBox
        val show = expanded && nb != null && nb.visibility == View.VISIBLE && scrollY >= nb.top - ctx.dp(2)
        if (show == stickyShown) return
        stickyShown = show
        if (show) {
            val pal = panelPal()
            sticky.removeAllViews()
            sticky.setBackgroundColor(pal.panelBg)
            sticky.setPadding(ctx.dp(18), ctx.dp(8), ctx.dp(18), ctx.dp(8))
            sticky.addView(View(ctx).apply { background = Shapes.rounded(if (pal.line != 0) pal.line else pal.soft, ctx.dpf(3f)) },
                LinearLayout.LayoutParams(ctx.dp(46), ctx.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ctx.dp(6) })
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(tv("Central de notificações (${IslandBus.notifs.size})", 14.5f, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
            row.addView(tv("Limpar tudo", 13f, alpha = 0.7f).apply {
                setPadding(ctx.dp(12), ctx.dp(4), 0, ctx.dp(4))
                setOnClickListener { IslandBus.clear() }
            })
            sticky.addView(row)
            sticky.addView(View(ctx).apply { setBackgroundColor(if (pal.line != 0) pal.line else pal.soft) },
                LinearLayout.LayoutParams(MATCH, ctx.dp(2)).apply { topMargin = ctx.dp(8) })
            val lp = sticky.layoutParams as FrameLayout.LayoutParams
            lp.width = panelWidth()
            sticky.layoutParams = lp
            sticky.alpha = 0f
            sticky.translationY = -ctx.dpf(8f)
            sticky.visibility = View.VISIBLE
            sticky.animate().alpha(1f).translationY(0f).setDuration(180).start()
        } else {
            sticky.animate().alpha(0f).translationY(-ctx.dpf(8f)).setDuration(140)
                .withEndAction { if (!stickyShown) sticky.visibility = View.GONE }.start()
        }
    }

    // ================================================================ assistente

    private fun buildAi(box: LinearLayout, pal: Palette) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditText(ctx).apply {
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            hint = if (cfg.mascot) (if (night) "Pergunte à ovelhinha (ela está com sono)…" else "Pergunte à ovelhinha…") else "Pergunte ou pesquise algo…"
            textSize = 14.5f
            typeface = font(false)
            setTextColor(pal.text)
            setHintTextColor(Ui.withAlpha(pal.text, 0x88))
            background = GradientDrawable().apply {
                setColor(if (pal.cute) Color.WHITE else Ui.withAlpha(pal.text, 0x1C))
                cornerRadius = ctx.dpf(22f)
                if (pal.cute) setStroke(ctx.dp(2), pal.line, ctx.dpf(6f), ctx.dpf(4f))
            }
            val spark = PixelIcons.of("spark", Ui.withAlpha(pal.text, 0x99))
            spark.setBounds(0, 0, ctx.dp(16), ctx.dp(13))
            setCompoundDrawablesRelative(spark, null, null, null)
            compoundDrawablePadding = ctx.dp(10)
            setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
            setText(aiDraft)
            setSelection(aiDraft.length)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    aiDraft = s?.toString() ?: ""
                }
            })
            setOnEditorActionListener { _, actionId, event ->
                val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_SEND || enter) {
                    sendAi()
                    true
                } else {
                    false
                }
            }
            // Só pega o teclado quando você toca aqui (não fecha o teclado do app de baixo à toa).
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN && !svc.isWindowFocusable()) {
                    svc.setWindowFocusable(true)
                    handler.postDelayed({
                        requestFocus()
                        imm?.showSoftInput(this, 0)
                    }, 120)
                }
                false
            }
        }
        aiInput = input
        row.addView(input, LinearLayout.LayoutParams(0, ctx.dp(44), 1f))

        val send = FrameLayout(ctx).apply {
            background = Shapes.circleButton(pal.accent, 0, 0, if (pal.cute) pal.tileOnShadow else 0, ctx.dp(3))
            addView(ImageView(ctx).apply { setImageDrawable(PixelIcons.of("send", Ui.foregroundFor(pal.accent))) },
                FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(18), Gravity.CENTER).apply { bottomMargin = ctx.dp(2) })
            setOnClickListener { sendAi() }
        }
        row.addView(send, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(47)).apply { marginStart = ctx.dp(8) })
        box.addView(row)

        val ansCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            background = cardBg(pal, 16f)
        }
        tv("", 12f, alpha = 0.65f).also {
            aiQuestionView = it
            ansCard.addView(it)
        }
        tv("", 14f).also {
            it.setLineSpacing(0f, 1.15f)
            aiAnswerView = it
            ansCard.addView(it)
        }
        tv("↺ Nova conversa", 12f, alpha = 0.6f).also {
            it.setPadding(0, ctx.dp(6), 0, ctx.dp(2))
            it.setOnClickListener {
                svc.ai.clear()
                aiQuestion = ""
                aiAnswer = ""
                updateAi()
            }
            aiNewChat = it
            ansCard.addView(it)
        }
        box.addView(ansCard, topMargin(10))
        updateAi()
    }

    private fun updateAi() {
        val card = aiAnswerView?.parent as? View
        card?.visibility = if (aiAnswer.isBlank() && aiQuestion.isBlank()) View.GONE else View.VISIBLE
        aiQuestionView?.apply {
            text = "Você: $aiQuestion"
            visibility = if (aiQuestion.isBlank()) View.GONE else View.VISIBLE
        }
        aiAnswerView?.apply {
            text = aiAnswer
            visibility = if (aiAnswer.isBlank()) View.GONE else View.VISIBLE
        }
        aiNewChat?.visibility = if (aiAnswer.isBlank() || aiBusy) View.GONE else View.VISIBLE
    }

    private fun sendAi() {
        val q = aiInput?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty() || aiBusy) return
        aiBusy = true
        aiDraft = ""
        aiInput?.setText("")
        aiQuestion = q
        aiAnswer = "Pensando…"
        updateAi()
        svc.ai.ask(q) { answer ->
            aiBusy = false
            aiAnswer = answer
            if (expanded) {
                updateAi()
            } else {
                showPeek(Peek("✨ Resposta pronta — toque para ver") { expand() })
            }
        }
    }

    fun focusAiInput() {
        if (!expanded) {
            expand(true)
            return
        }
        val i = aiInput
        if (i == null) {
            Toast.makeText(ctx, "Ative o assistente nas configurações da Ilha", Toast.LENGTH_SHORT).show()
            return
        }
        scroll.smoothScrollTo(0, 0)
        svc.setWindowFocusable(true)
        handler.postDelayed({
            i.requestFocus()
            imm?.showSoftInput(i, 0)
        }, 120)
    }

    private fun hideKeyboard() {
        try {
            imm?.hideSoftInputFromWindow(root.windowToken, 0)
        } catch (e: Exception) { }
        aiInput?.clearFocus()
    }

    // ================================================================ eventos do serviço

    fun applyConfig() {
        cfg = Config.load(ctx)
        val pad = ctx.dp(cfg.touchPad)
        root.setPadding(pad, 0, pad, pad)
        if (expanded) {
            buildPanel()
            val panel = panelPal()
            shell.fillColor = panel.panelBg
            shell.strokeColor = panel.line
            shell.strokeWidthPx = if (panel.line != 0) ctx.dpf(2.5f) else 0f
            val slp = scroll.layoutParams as FrameLayout.LayoutParams
            slp.width = panelWidth()
            scroll.layoutParams = slp
            scroll.maxHeightPx = maxPanelHeight()
            val lp = shell.layoutParams
            lp.width = panelWidth()
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            shell.layoutParams = lp
            shell.radius = panelRadius()
        } else {
            sizeAnimator?.cancel()
            applyPillLook()
            refreshCollapsedContent()
            val lp = shell.layoutParams
            lp.width = collapsedWidth()
            lp.height = pillHeight()
            shell.layoutParams = lp
            setRowSize(lp.width, lp.height)
            shell.followBounds = true
            shell.radius = pillRadius()
        }
    }

    /** O serviço avisa quando a cor do fundo muda (tema adaptativo). */
    fun onSampledColor() {
        if (cfg.theme != "adaptativo") return
        if (expanded) {
            shell.fillColor = panelPal().panelBg
        } else {
            applyPillLook()
            shell.fillColor = pillPal().pillBg
        }
    }

    fun peekNotif(n: NotifInfo) {
        if (expanded || !cfg.showPopup) return
        val text = listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString(": ")
        showPeek(Peek(text) { svc.openNotif(n) })
    }

    fun onNotifsChanged() {
        if (expanded) fillNotifs()
    }

    fun onMediaChanged() {
        if (expanded) {
            fillMedia()
            return
        }
        handler.removeCallbacks(afterPause)
        if (barsOn && !svc.isPlaying()) {
            // pausou: deixa as barras descerem e só então mostra a bateria
            handler.postDelayed(afterPause, 480)
            return
        }
        refreshCollapsed()
    }

    fun onTilesChanged() {
        if (expanded) fillTiles()
    }

    fun onBattery() {
        headerBattery?.text = svc.batteryText()
        if (!expanded) refreshCollapsedContent()
    }

    fun onTick() {
        val n = Sprites.isNight(cfg)
        val changed = n != night
        night = n
        headerClock?.text = timeText()
        headerDate?.text = dateText()
        if (!expanded) refreshCollapsedContent()
        else if (changed) buildPanel()
    }

    fun onScreenChanged() {
        if (expanded) collapse()
        handler.postDelayed({ if (!expanded) applyConfig() }, 500)
    }

    fun dispose() {
        animator?.cancel()
        sizeAnimator?.cancel()
        hideKeyboard()
        handler.removeCallbacksAndMessages(null)
    }

    // ================================================================ ajudantes

    private fun topMargin(v: Int) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(v) }

    private fun appIcon(pkg: String): Drawable? = iconCache.getOrPut(pkg) {
        try {
            ctx.packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
    }

    private fun haptic() {
        if (cfg.haptics) root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun timeText(): String = DateFormat.getTimeFormat(ctx).format(Date())

    private fun dateText(): String =
        SimpleDateFormat("EEEE, d 'de' MMMM", Locale.forLanguageTag("pt-BR")).format(Date())
            .replaceFirstChar { it.uppercase() }

    private fun ago(t: Long): String {
        val m = ((System.currentTimeMillis() - t) / 60000).toInt()
        return when {
            m < 1 -> "agora"
            m < 60 -> "$m min"
            else -> "${m / 60} h"
        }
    }
}
