package com.kadu.ilha

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val WRAP = -2 // ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = -1 // ViewGroup.LayoutParams.MATCH_PARENT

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
 * A ilha em si: pílula recolhida (relógio, bateria, música, pop-ups)
 * que se transforma no painel da central de controle.
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class IslandView(private val svc: IslandService) {

    private class Peek(val icon: Drawable?, val text: String, val onTap: () -> Unit)

    private val ctx: Context = svc
    private val handler = Handler(Looper.getMainLooper())
    private val imm: InputMethodManager? = ctx.getSystemService(InputMethodManager::class.java)
    private var cfg = Config.load(ctx)
    private val iconCache = HashMap<String, Drawable?>()

    val root = IslandRoot(ctx)
    private val shell = FrameLayout(ctx)
    private val bg = GradientDrawable()
    private val collapsedRow = LinearLayout(ctx)
    private val cIcon = ImageView(ctx)
    private val cLeft = TextView(ctx)
    private val cCenter = TextView(ctx)
    private val cRight = TextView(ctx)
    private val scroll = MaxHeightScrollView(ctx)

    // referências do painel aberto
    private var headerClock: TextView? = null
    private var headerDate: TextView? = null
    private var headerBattery: TextView? = null
    private var mediaBox: LinearLayout? = null
    private var tilesBox: LinearLayout? = null
    private var notifBox: LinearLayout? = null
    private var gridBox: LinearLayout? = null
    private var aiBox: LinearLayout? = null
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
    private var animator: ValueAnimator? = null

    private val endPeek = Runnable {
        peek = null
        refreshCollapsed()
    }

    private val fg: Int
        get() = Ui.foregroundFor(cfg.bg)

    private var rTop = 0f
    private var rBottom = 0f

    private fun setRadii(top: Float, bottom: Float) {
        rTop = top.coerceAtLeast(0f)
        rBottom = bottom.coerceAtLeast(0f)
        bg.cornerRadii = floatArrayOf(rTop, rTop, rTop, rTop, rBottom, rBottom, rBottom, rBottom)
    }

    /** Altura da pílula: encostada no topo, ela cobre a barra de status inteira. */
    private fun pillHeight(): Int {
        val h = ctx.dp(cfg.pillH)
        return if (svc.attached()) maxOf(h, svc.statusBarHeight()) else h
    }

    private fun pillRadius(): Float = minOf(ctx.dpf(cfg.pillRadius.toFloat()), pillHeight() / 2f)
    private fun pillTopRadius(): Float = if (svc.attached()) 0f else pillRadius()
    private fun panelTopRadius(): Float = if (svc.attached()) 0f else ctx.dpf(cfg.radius.toFloat())
    private fun panelBottomRadius(): Float = ctx.dpf(cfg.radius.toFloat())

    private fun pillColor(): Int = Ui.withAlpha(cfg.bg, (cfg.opacity * 255 / 100).coerceIn(0, 255))

    private fun panelColor(): Int {
        if (!cfg.iosStyle) return pillColor()
        val pct = if (svc.blurAvailable()) cfg.glassTint else maxOf(cfg.glassTint, 82)
        return Ui.withAlpha(cfg.bg, (pct * 255 / 100).coerceIn(0, 255))
    }

    private fun applyPanelLook() {
        bg.setColor(panelColor())
        if (cfg.iosStyle) bg.setStroke(ctx.dp(1), Ui.withAlpha(Color.WHITE, 0x40)) else bg.setStroke(0, 0)
    }

    private fun applyPillLook() {
        bg.setColor(pillColor())
        bg.setStroke(0, 0)
    }

    /** Fundo de vidro (estilo iOS) ou arredondado simples (clássico). */
    private fun surface(radiusDp: Float, alpha: Int = 0x18): Drawable =
        if (cfg.iosStyle) GlassDrawable(ctx.dpf(radiusDp), fg, ctx.dpf(1f))
        else Ui.rounded(Ui.withAlpha(fg, alpha), ctx.dpf(radiusDp))

    init {
        root.isBackEnabled = { expanded }
        root.onBack = { collapse() }
        root.onOutside = { if (expanded) collapse() }

        shell.background = bg
        shell.outlineProvider = ViewOutlineProvider.BACKGROUND
        shell.clipToOutline = true
        root.addView(
            shell,
            FrameLayout.LayoutParams(ctx.dp(cfg.pillW), pillHeight(), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        )

        setupCollapsed()
        shell.addView(collapsedRow, FrameLayout.LayoutParams(MATCH, MATCH))

        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.visibility = View.GONE
        shell.addView(scroll, FrameLayout.LayoutParams(panelWidth(), WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        applyConfig()
    }

    // ================================================================ pílula recolhida

    private fun setupCollapsed() {
        collapsedRow.orientation = LinearLayout.HORIZONTAL
        collapsedRow.gravity = Gravity.CENTER_VERTICAL
        collapsedRow.setPadding(ctx.dp(14), 0, ctx.dp(14), 0)

        val iconSize = ctx.dp(20)
        collapsedRow.addView(cIcon, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = ctx.dp(6) })

        cLeft.textSize = 13f
        cLeft.typeface = Typeface.DEFAULT_BOLD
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

        cRight.textSize = 12f
        cRight.maxLines = 1
        cRight.typeface = Typeface.DEFAULT_BOLD
        collapsedRow.addView(cRight, LinearLayout.LayoutParams(WRAP, WRAP))

        val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val p = peek
                if (p != null) {
                    handler.removeCallbacks(endPeek)
                    endPeek.run()
                    p.onTap()
                } else {
                    expand()
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (velocityY > 300) expand()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                haptic()
                svc.openIslandSettings()
            }
        })
        // A área de toque é a janela inteira (pílula + margem invisível em volta),
        // então não precisa acertar a pílula com precisão.
        root.setOnTouchListener { _, ev -> if (expanded) false else detector.onTouchEvent(ev) }
    }

    private fun refreshCollapsedContent() {
        val p = peek
        val m = if (cfg.showMedia) svc.mediaInfo() else null
        when {
            p != null -> {
                setIcon(p.icon)
                cLeft.visibility = View.GONE
                cCenter.text = p.text
                cRight.visibility = View.GONE
            }
            m != null && m.playing -> {
                setIcon(appIcon(m.pkg))
                cLeft.visibility = View.GONE
                cCenter.text = if (m.artist.isNotBlank()) "${m.title} — ${m.artist}" else m.title
                cRight.visibility = View.VISIBLE
                cRight.text = "♪"
                cRight.setTextColor(cfg.accent)
            }
            else -> {
                setIcon(null)
                cLeft.visibility = if (cfg.showClock) View.VISIBLE else View.GONE
                cLeft.text = timeText()
                cCenter.text = ""
                cRight.visibility = if (cfg.showBattery) View.VISIBLE else View.GONE
                cRight.text = svc.batteryText()
                cRight.setTextColor(fg)
            }
        }
    }

    private fun refreshCollapsed() {
        refreshCollapsedContent()
        if (!expanded) {
            animateShell(collapsedWidth(), pillHeight(), pillTopRadius(), pillRadius(), null)
        }
    }

    private fun setIcon(d: Drawable?) {
        cIcon.setImageDrawable(d)
        cIcon.visibility = if (d == null) View.GONE else View.VISIBLE
    }

    private fun showPeek(p: Peek) {
        if (expanded) return
        peek = p
        haptic()
        refreshCollapsed()
        handler.removeCallbacks(endPeek)
        handler.postDelayed(endPeek, 4500)
    }

    // ================================================================ tamanhos

    private fun screenW() = ctx.resources.displayMetrics.widthPixels
    private fun screenH() = ctx.resources.displayMetrics.heightPixels

    private fun collapsedWidth(): Int {
        val base = ctx.dp(cfg.pillW)
        val wide = peek != null || (cfg.showMedia && svc.mediaInfo()?.playing == true)
        val maxW = screenW() - ctx.dp(24)
        return (if (wide) (base * 1.9f).roundToInt() else base).coerceAtMost(maxW).coerceAtLeast(ctx.dp(60))
    }

    private fun panelWidth(): Int = ctx.dp(cfg.panelW).coerceAtMost(screenW() - ctx.dp(24))

    private fun maxPanelHeight(): Int =
        ((screenH() * 0.85f).toInt() - svc.windowY()).coerceAtLeast(ctx.dp(200))

    private fun setScrollSize() {
        val lp = scroll.layoutParams as FrameLayout.LayoutParams
        lp.width = panelWidth()
        scroll.layoutParams = lp
        scroll.maxHeightPx = maxPanelHeight()
    }

    // ================================================================ animação

    private fun animateShell(toW: Int, toH: Int, toTop: Float, toBottom: Float, onEnd: (() -> Unit)?) {
        val lp = shell.layoutParams
        val fromW = if (shell.width > 0) shell.width else lp.width
        val fromH = if (shell.height > 0) shell.height else lp.height
        if (animator?.isRunning != true && fromW == toW && fromH == toH && lp.width == toW && lp.height == toH) {
            setRadii(toTop, toBottom)
            onEnd?.invoke()
            return
        }
        animator?.cancel()
        val fromTop = rTop
        val fromBottom = rBottom
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 420
        a.interpolator = OvershootInterpolator(0.9f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            lp.width = (fromW + (toW - fromW) * f).roundToInt().coerceAtLeast(1)
            lp.height = (fromH + (toH - fromH) * f).roundToInt().coerceAtLeast(1)
            setRadii(fromTop + (toTop - fromTop) * f, fromBottom + (toBottom - fromBottom) * f)
            shell.layoutParams = lp
        }
        a.addListener(object : AnimatorListenerAdapter() {
            var cancelled = false
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled) onEnd?.invoke()
            }
        })
        animator = a
        a.start()
    }

    // ================================================================ abrir / fechar

    fun expand(focusAi: Boolean = false) {
        if (expanded) {
            if (focusAi) focusAiInput()
            return
        }
        expanded = true
        handler.removeCallbacks(endPeek)
        peek = null

        buildPanel()
        svc.setWindowExpanded(true)
        setScrollSize()

        val w = panelWidth()
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxPanelHeight(), View.MeasureSpec.AT_MOST)
        )
        val h = scroll.measuredHeight

        scroll.animate().cancel()
        collapsedRow.animate().cancel()
        scroll.visibility = View.VISIBLE
        scroll.alpha = 0f
        scroll.animate().alpha(1f).setStartDelay(100).setDuration(220).start()
        collapsedRow.animate().alpha(0f).setStartDelay(0).setDuration(120)
            .withEndAction { if (expanded) collapsedRow.visibility = View.INVISIBLE }
            .start()

        haptic()
        applyPanelLook()
        animateShell(w, h, panelTopRadius(), panelBottomRadius()) {
            if (expanded) {
                val lp = shell.layoutParams
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                shell.layoutParams = lp
            }
        }
        if (focusAi) handler.postDelayed({ focusAiInput() }, 450)
    }

    fun collapse() {
        if (!expanded) return
        hideKeyboard()
        expanded = false
        svc.setWindowExpanded(false)

        val lp = shell.layoutParams
        if (lp.height == ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = shell.height.coerceAtLeast(1)
            shell.layoutParams = lp
        }

        refreshCollapsedContent()
        applyPillLook()
        scroll.animate().cancel()
        collapsedRow.animate().cancel()
        collapsedRow.visibility = View.VISIBLE
        collapsedRow.alpha = 0f
        collapsedRow.animate().alpha(1f).setStartDelay(160).setDuration(200).start()
        scroll.animate().alpha(0f).setStartDelay(0).setDuration(140).start()

        animateShell(collapsedWidth(), pillHeight(), pillTopRadius(), pillRadius()) {
            if (!expanded) scroll.visibility = View.GONE
        }
    }

    // ================================================================ painel aberto

    private fun buildPanel() {
        val p = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(14), ctx.dp(18), ctx.dp(18))
        }

        // Cabeçalho: hora, data, bateria. Tocar fecha.
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        headerClock = tv(timeText(), 30f, bold = true).also { col.addView(it) }
        headerDate = tv(dateText(), 13f, alpha = 0.7f).also { col.addView(it) }
        header.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        headerBattery = tv(svc.batteryText(), 15f, bold = true).also { header.addView(it) }
        header.addView(tv("⌃", 24f, alpha = 0.7f).apply { setPadding(ctx.dp(16), 0, ctx.dp(4), 0) })
        header.setOnClickListener { collapse() }
        p.addView(header)

        // Assistente (fica no topo para o teclado nunca cobrir)
        aiBox = null
        aiInput = null
        aiQuestionView = null
        aiAnswerView = null
        aiNewChat = null
        if (cfg.showAi) {
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            aiBox = box
            buildAi(box)
            p.addView(box, topMargin(12))
        }

        mediaBox = null
        tilesBox = null
        gridBox = null
        if (cfg.iosStyle) {
            gridBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(14)) }
            fillGrid()
        } else {
            mediaBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(12)) }
            fillMedia()
            tilesBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(8)) }
            fillTiles()
        }

        if (cfg.showSliders && !cfg.iosStyle) {
            askedWrite = false
            p.addView(slider("☀️", 255, svc.brightness()) { v ->
                if (!svc.setBrightness(v) && !askedWrite) {
                    askedWrite = true
                    svc.requestWriteSettings()
                    collapse()
                }
            }, topMargin(12))
            p.addView(slider("🔊", svc.volumeMax(), svc.volume()) { v -> svc.setVolume(v) }, topMargin(2))
        }

        notifBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }.also { p.addView(it, topMargin(12)) }
        fillNotifs()

        scroll.removeAllViews()
        scroll.addView(p, FrameLayout.LayoutParams(MATCH, WRAP))
        scroll.scrollTo(0, 0)
    }

    private fun fillMedia() {
        val box = mediaBox ?: return
        box.removeAllViews()
        val m = if (cfg.showMedia) svc.mediaInfo() else null
        if (m == null) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            background = surface(18f)
        }
        val art = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(Ui.withAlpha(fg, 0x22), ctx.dpf(12f))
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            if (m.art != null) setImageBitmap(m.art) else setImageDrawable(appIcon(m.pkg))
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
        card.addView(roundButton("⏮") { svc.mediaPrev() })
        card.addView(roundButton(if (m.playing) "⏸" else "▶") { svc.mediaToggle() })
        card.addView(roundButton("⏭") { svc.mediaNext() })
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
        val active = svc.isTileActive(t.id)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(4))
        }
        val circle = TextView(ctx).apply {
            text = svc.tileEmoji(t)
            textSize = 22f
            gravity = Gravity.CENTER
            background = Ui.rounded(if (active) cfg.accent else Ui.withAlpha(fg, 0x22), ctx.dpf(20f))
        }
        col.addView(circle, LinearLayout.LayoutParams(ctx.dp(58), ctx.dp(58)))
        col.addView(tv(svc.tileLabel(t), 11f, alpha = 0.85f).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = ctx.dp(4) })
        col.setOnClickListener { tileClick(t) }
        return col
    }

    private fun slider(icon: String, max: Int, value: Int, onChange: (Int) -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(tv(icon, 18f), LinearLayout.LayoutParams(ctx.dp(34), WRAP))
        val sb = SeekBar(ctx)
        sb.max = max
        sb.progress = value.coerceIn(0, max)
        val tint = ColorStateList.valueOf(cfg.accent)
        sb.progressTintList = tint
        sb.thumbTintList = tint
        sb.progressBackgroundTintList = ColorStateList.valueOf(Ui.withAlpha(fg, 0x55))
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        row.addView(sb, LinearLayout.LayoutParams(0, WRAP, 1f))
        return row
    }

    private fun fillNotifs() {
        val box = notifBox ?: return
        box.removeAllViews()
        val list = IslandBus.notifs.take(4)
        if (!cfg.showNotifList || list.isEmpty()) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv("Notificações", 13f, bold = true, alpha = 0.7f), LinearLayout.LayoutParams(0, WRAP, 1f))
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
                background = surface(18f, 0x14)
            }
            row.addView(ImageView(ctx).apply { setImageDrawable(appIcon(n.pkg)) },
                LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)))
            val t = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(10), 0, 0, 0)
            }
            t.addView(tv("${n.app} · ${ago(n.time)}", 11f, alpha = 0.6f))
            if (n.title.isNotBlank()) {
                t.addView(tv(n.title, 13f, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            if (n.text.isNotBlank()) {
                t.addView(tv(n.text, 13f, alpha = 0.85f).apply {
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

    // ================================================================ assistente

    private fun buildAi(box: LinearLayout) {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditText(ctx).apply {
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            hint = "✨ Pergunte ou pesquise algo…"
            textSize = 15f
            setTextColor(fg)
            setHintTextColor(Ui.withAlpha(fg, 0x88))
            background = surface(22f, 0x1C)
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
        }
        aiInput = input
        row.addView(input, LinearLayout.LayoutParams(0, ctx.dp(44), 1f))

        val send = TextView(ctx).apply {
            text = "➤"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Ui.foregroundFor(cfg.accent))
            background = Ui.rounded(cfg.accent, ctx.dpf(22f))
            setOnClickListener { sendAi() }
        }
        row.addView(send, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply { marginStart = ctx.dp(8) })
        box.addView(row)

        tv("", 12f, alpha = 0.6f).also {
            aiQuestionView = it
            box.addView(it, topMargin(8))
        }
        tv("", 14f).also {
            it.setLineSpacing(0f, 1.15f)
            aiAnswerView = it
            box.addView(it, topMargin(2))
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
            box.addView(it)
        }
        updateAi()
    }

    private fun updateAi() {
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
                showPeek(Peek(null, "✨ Resposta pronta — toque para ver") { expand() })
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
        i.requestFocus()
        imm?.showSoftInput(i, 0)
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
        if (expanded) applyPanelLook() else applyPillLook()
        val c = fg
        cLeft.setTextColor(c)
        cCenter.setTextColor(c)
        cRight.setTextColor(c)
        if (expanded) {
            buildPanel()
            setScrollSize()
            val lp = shell.layoutParams
            lp.width = panelWidth()
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            shell.layoutParams = lp
            setRadii(panelTopRadius(), panelBottomRadius())
        } else {
            animator?.cancel()
            refreshCollapsedContent()
            val lp = shell.layoutParams
            lp.width = collapsedWidth()
            lp.height = pillHeight()
            shell.layoutParams = lp
            setRadii(pillTopRadius(), pillRadius())
        }
    }

    fun peekNotif(n: NotifInfo) {
        if (expanded || !cfg.showPopup) return
        val text = listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString(": ")
        showPeek(Peek(appIcon(n.pkg), text) { svc.openNotif(n) })
    }

    fun onNotifsChanged() {
        if (expanded) fillNotifs()
    }

    fun onMediaChanged() {
        if (!expanded) refreshCollapsed()
        else if (cfg.iosStyle) fillGrid() else fillMedia()
    }

    fun onTilesChanged() {
        if (!expanded) return
        if (cfg.iosStyle) fillGrid() else fillTiles()
    }

    private fun tileClick(t: TileDef) {
        haptic()
        val close = svc.performTile(t.id)
        if (close) collapse() else handler.postDelayed({ onTilesChanged() }, 300)
    }

    // ================================================================ central estilo iOS

    private fun hrow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /**
     * Grade da central como no iOS:
     *  [conectividade 2x2] [música]           (ou barras, se não houver música)
     *  [4 botões redondos] [brilho][volume]
     *  [demais botões, em linhas de 4]
     */
    private fun fillGrid() {
        val box = gridBox ?: return
        box.removeAllViews()
        val inner = panelWidth() - ctx.dp(36)
        val gap = ctx.dp(12)
        val half = (inner - gap) / 2
        val small = (half - gap) / 2

        val defs = cfg.tiles.mapNotNull { Tiles.byId(it) }
        val conn = defs.take(4)
        var rest = defs.drop(4)
        val mediaOn = BuildConfig.NOTIFICATIONS && cfg.showMedia
        val slidersOn = cfg.showSliders

        // linha 1
        val row1 = hrow()
        if (conn.isNotEmpty()) row1.addView(connModule(conn, half), LinearLayout.LayoutParams(half, half))
        val right: View? = when {
            mediaOn -> mediaModule()
            slidersOn -> slidersPair(small)
            else -> null
        }
        if (right != null) {
            row1.addView(right, LinearLayout.LayoutParams(half, half).apply {
                if (conn.isNotEmpty()) marginStart = gap
            })
        }
        if (row1.childCount > 0) box.addView(row1)

        // linha 2: quatro botões + barras grossas
        if (mediaOn && slidersOn) {
            val four = rest.take(4)
            rest = rest.drop(4)
            val row2 = hrow()
            val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            four.chunked(2).forEachIndexed { ri, pair ->
                val r = hrow()
                pair.forEachIndexed { i, t ->
                    r.addView(roundTile(t, small), LinearLayout.LayoutParams(small, small).apply {
                        if (i > 0) marginStart = gap
                    })
                }
                left.addView(r, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (ri > 0) topMargin = gap })
            }
            row2.addView(left, LinearLayout.LayoutParams(half, half))
            row2.addView(slidersPair(small), LinearLayout.LayoutParams(half, half).apply { marginStart = gap })
            box.addView(row2, LinearLayout.LayoutParams(MATCH, WRAP).apply { if (box.childCount > 0) topMargin = gap })
        }

        // demais botões
        for (chunk in rest.chunked(4)) {
            val r = hrow()
            chunk.forEachIndexed { i, t ->
                r.addView(roundTile(t, small), LinearLayout.LayoutParams(small, small).apply {
                    if (i > 0) marginStart = gap
                })
            }
            box.addView(r, LinearLayout.LayoutParams(MATCH, WRAP).apply { if (box.childCount > 0) topMargin = gap })
        }
    }

    /** Bloco de conectividade: até 4 círculos dentro de um quadrado de vidro. */
    private fun connModule(defs: List<TileDef>, size: Int): View {
        val m = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = surface(30f)
        }
        val c = (size * 0.33f).toInt()
        val g = (size * 0.09f).toInt()
        defs.chunked(2).forEachIndexed { ri, pair ->
            val r = hrow()
            pair.forEachIndexed { i, t ->
                r.addView(circle(t, c), LinearLayout.LayoutParams(c, c).apply { if (i > 0) marginStart = g })
            }
            m.addView(r, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (ri > 0) topMargin = g })
        }
        return m
    }

    private fun circle(t: TileDef, size: Int): View = TextView(ctx).apply {
        val active = svc.isTileActive(t.id)
        text = svc.tileEmoji(t)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.42f)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) cfg.accent else Ui.withAlpha(fg, 0x2A))
        }
        contentDescription = svc.tileLabel(t)
        setOnClickListener { tileClick(t) }
    }

    /** Botão redondo de vidro (controles pequenos do iOS). */
    private fun roundTile(t: TileDef, size: Int): View = TextView(ctx).apply {
        val active = svc.isTileActive(t.id)
        text = svc.tileEmoji(t)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.36f)
        gravity = Gravity.CENTER
        background = if (active) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cfg.accent)
            }
        } else {
            GlassDrawable(size / 2f, fg, ctx.dpf(1f))
        }
        contentDescription = svc.tileLabel(t)
        setOnClickListener { tileClick(t) }
        setOnLongClickListener {
            Toast.makeText(ctx, svc.tileLabel(t), Toast.LENGTH_SHORT).show()
            true
        }
    }

    /** Cartão de música quadrado. */
    private fun mediaModule(): View {
        val m = svc.mediaInfo()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = surface(30f)
            setPadding(ctx.dp(14), ctx.dp(14), ctx.dp(14), ctx.dp(10))
        }
        val top = hrow()
        val art = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(Ui.withAlpha(fg, 0x22), ctx.dpf(10f))
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            if (m != null) {
                val bmp = m.art
                if (bmp != null) setImageBitmap(bmp) else setImageDrawable(appIcon(m.pkg))
            }
        }
        top.addView(art, LinearLayout.LayoutParams(ctx.dp(46), ctx.dp(46)))
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(10), 0, 0, 0)
        }
        texts.addView(tv(m?.title ?: "Nada tocando", 14f, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (m != null && m.artist.isNotBlank()) {
            texts.addView(tv(m.artist, 12f, alpha = 0.7f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        top.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(top)
        card.addView(View(ctx), LinearLayout.LayoutParams(MATCH, 0, 1f))

        val controls = hrow()
        fun ctl(label: String, action: () -> Unit) {
            controls.addView(tv(label, 24f, alpha = if (m == null) 0.35f else 1f).apply {
                gravity = Gravity.CENTER
                setPadding(0, ctx.dp(6), 0, ctx.dp(6))
                if (m != null) setOnClickListener {
                    haptic()
                    action()
                }
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        ctl("⏮") { svc.mediaPrev() }
        ctl(if (m?.playing == true) "⏸" else "▶") { svc.mediaToggle() }
        ctl("⏭") { svc.mediaNext() }
        card.addView(controls)

        if (m != null) top.setOnClickListener { if (svc.sendPending(m.sessionActivity)) collapse() }
        return card
    }

    /** Brilho e volume em barras grossas verticais. */
    private fun slidersPair(w: Int): View {
        val row = hrow()
        askedWrite = false
        val bright = GlassSlider(ctx, "☀️", 255, svc.brightness(), fg) { v ->
            if (!svc.setBrightness(v) && !askedWrite) {
                askedWrite = true
                svc.requestWriteSettings()
                collapse()
            }
        }
        val vol = GlassSlider(ctx, "🔊", svc.volumeMax(), svc.volume(), fg) { v -> svc.setVolume(v) }
        val gap = ctx.dp(12)
        row.addView(bright, LinearLayout.LayoutParams(w, MATCH))
        row.addView(vol, LinearLayout.LayoutParams(w, MATCH).apply { marginStart = gap })
        return row
    }

    fun onBattery() {
        headerBattery?.text = svc.batteryText()
        if (!expanded) refreshCollapsedContent()
    }

    fun onTick() {
        headerClock?.text = timeText()
        headerDate?.text = dateText()
        if (!expanded) refreshCollapsedContent()
    }

    fun onScreenChanged() {
        if (expanded) collapse()
        handler.postDelayed({ if (!expanded) applyConfig() }, 500)
    }

    fun dispose() {
        animator?.cancel()
        hideKeyboard()
        handler.removeCallbacksAndMessages(null)
    }

    // ================================================================ ajudantes

    private fun tv(text: String, size: Float, bold: Boolean = false, alpha: Float = 1f): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(fg)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            this.alpha = alpha
        }

    private fun roundButton(label: String, onClick: () -> Unit): View =
        TextView(ctx).apply {
            text = label
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(fg)
            background = Ui.rounded(Ui.withAlpha(fg, 0x14), ctx.dpf(22f))
            layoutParams = LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)).apply { marginStart = ctx.dp(6) }
            setOnClickListener {
                haptic()
                onClick()
            }
        }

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
