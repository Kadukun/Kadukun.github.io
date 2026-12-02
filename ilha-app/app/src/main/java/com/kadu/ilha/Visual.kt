package com.kadu.ilha

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

// =====================================================================
// Paleta de cada tema
// =====================================================================
class Palette(
    val pillBg: Int,
    val panelBg: Int,
    val line: Int,          // contorno da ilha (0 = sem contorno)
    val text: Int,
    val card: Int,
    val cardLine: Int,
    val tileBg: Int,
    val tileLine: Int,
    val tileShadow: Int,
    val tileOn: Int,
    val tileOnShadow: Int,
    val icon: Int,
    val iconOn: Int,
    val accent: Int,
    val soft: Int,          // tons suaves (estrelinhas, kaomoji, trilha)
    val cute: Boolean,      // detalhes fofos (estrelinhas, dias da semana, kaomoji)
) {
    companion object {
        fun c(hex: String) = Color.parseColor(hex)

        val NUVEM = Palette(
            pillBg = c("#F4F9FF"), panelBg = c("#F4F9FF"), line = c("#9DBBE6"),
            text = c("#4D6FA8"), card = Color.WHITE, cardLine = c("#E3EFFC"),
            tileBg = Color.WHITE, tileLine = c("#9DBBE6"), tileShadow = c("#E3EFFC"),
            tileOn = c("#7FA7DC"), tileOnShadow = c("#6189C2"),
            icon = c("#5C7DB5"), iconOn = Color.WHITE, accent = c("#7FA7DC"),
            soft = c("#B9D2F2"), cute = true,
        )

        fun classico(bg: Int, opacity: Int, accent: Int): Palette {
            val a = (opacity * 255 / 100).coerceIn(0, 255)
            val fg = Ui.foregroundFor(bg)
            return Palette(
                pillBg = Ui.withAlpha(bg, a), panelBg = Ui.withAlpha(bg, a), line = 0,
                text = fg, card = Ui.withAlpha(fg, 0x14), cardLine = 0,
                tileBg = Ui.withAlpha(fg, 0x22), tileLine = 0, tileShadow = 0,
                tileOn = accent, tileOnShadow = 0, icon = fg, iconOn = Ui.foregroundFor(accent),
                accent = accent, soft = Ui.withAlpha(fg, 0x66), cute = false,
            )
        }

        /** Tema adaptativo: a pílula pega a cor do fundo; a central usa um tom bem escuro dela. */
        fun adaptativo(sample: Int, panel: Boolean): Palette {
            val pill = mix(sample, Color.BLACK, 0.15f)
            val bg = if (panel) mix(sample, Color.BLACK, 0.62f) else pill
            val fg = Ui.foregroundFor(bg)
            val acc = mix(sample, Color.WHITE, 0.35f)
            return Palette(
                pillBg = pill, panelBg = bg, line = Ui.withAlpha(fg, 0x33),
                text = fg, card = Ui.withAlpha(fg, 0x18), cardLine = 0,
                tileBg = Ui.withAlpha(fg, 0x22), tileLine = 0, tileShadow = 0,
                tileOn = acc, tileOnShadow = 0, icon = fg, iconOn = Ui.foregroundFor(acc),
                accent = acc, soft = Ui.withAlpha(fg, 0x66), cute = false,
            )
        }

        fun mix(a: Int, b: Int, t: Float): Int {
            fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
            return Color.rgb(
                ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b))
            )
        }
    }
}

// =====================================================================
// Fonte pixel (Pixelify Sans, licença OFL)
// =====================================================================
object PixelFont {
    private var regular: Typeface? = null
    private var bold: Typeface? = null

    fun get(ctx: Context, isBold: Boolean = false): Typeface {
        if (regular == null) {
            regular = try { ctx.resources.getFont(R.font.pixelify_regular) } catch (e: Exception) { Typeface.DEFAULT }
            bold = try { ctx.resources.getFont(R.font.pixelify_bold) } catch (e: Exception) { Typeface.DEFAULT_BOLD }
        }
        return (if (isBold) bold else regular) ?: Typeface.DEFAULT
    }
}

// =====================================================================
// Ovelhinha em pixel art (sem suavizar ao ampliar)
// =====================================================================
object Sprites {
    private val cache = HashMap<Int, Bitmap>()

    fun isNight(cfg: Config): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val s = cfg.nightStart
        val e = cfg.nightEnd
        return if (s > e) (h >= s || h < e) else (h >= s && h < e)
    }

    fun sheep(ctx: Context, big: Boolean, night: Boolean): Drawable {
        val id = when {
            big && night -> R.drawable.ovelha_g_sono
            big -> R.drawable.ovelha_g
            night -> R.drawable.ovelha_p_sono
            else -> R.drawable.ovelha_p
        }
        val bmp = cache.getOrPut(id) {
            val o = BitmapFactory.Options().apply { inScaled = false }
            BitmapFactory.decodeResource(ctx.resources, id, o)
        }
        return BitmapDrawable(ctx.resources, bmp).apply {
            isFilterBitmap = false
            setAntiAlias(false)
        }
    }
}

// =====================================================================
// Ícones em pixel art: cada '#' vira um quadradinho
// =====================================================================
object PixelIcons {
    val ICONS: Map<String, Array<String>> = mapOf(
        "wifi" to arrayOf("..########..", ".#........#.", "#..######..#", "..#......#..", ".#..####..#.", "...#....#...", ".....##.....", ".....##....."),
        "bt" to arrayOf(".....#......", ".....##.....", "..#..#.#....", "...#.#..#...", "....##.#....", ".....#......", "....##.#....", "...#.#..#...", "..#..#.#....", ".....##.....", ".....#......"),
        "moon" to arrayOf("...####.....", ".####.......", ".###........", "####........", "####........", "####.......#", ".####.....#.", ".#########..", "..#######...", "....####...."),
        "rot" to arrayOf("...#####....", "..#.....#.#.", ".#.......##.", ".#......###.", ".#..........", ".#..........", "..........#.", "..........#.", ".###......#.", ".##.......#.", ".#.#.....#..", "....#####..."),
        "lock" to arrayOf("...####...", "..#....#..", "..#....#..", "##########", "#........#", "#...##...#", "#...##...#", "#........#", "##########"),
        "bell" to arrayOf(".....##.....", "....####....", "...######...", "...######...", "..########..", "..########..", ".##########.", "############", "............", ".....##....."),
        "bell_off" to arrayOf("#....##.....", ".#..####....", "..#.#####...", "...#.####...", "..#.#.####..", "..##..####..", ".####..###..", "#######.#...", "........#...", ".....##..#.."),
        "vibrate" to arrayOf("..######..", "..#....#..", "#.#....#.#", "#.#....#.#", "#.#....#.#", "#.#....#.#", "..#....#..", "..##..##..", "..######.."),
        "cam" to arrayOf("....####....", "############", "#..........#", "#...####...#", "#..#....#..#", "#..#....#..#", "#...####...#", "#..........#", "############"),
        "spark" to arrayOf(".....#......", ".....#......", "....###.....", "..#######...", "....###.....", ".....#......", ".....#....#.", ".........###", "..........#."),
        "gear" to arrayOf("....#..#....", "..#.####.#..", "...#....#...", ".##..##..##.", "..#.#..#.#..", "..#.#..#.#..", ".##..##..##.", "...#....#...", "..#.####.#..", "....#..#...."),
        "sun" to arrayOf(".....#.....", ".#...#...#.", "..#.....#..", "....###....", "...#####...", "##.#####.##", "...#####...", "....###....", "..#.....#..", ".#...#...#.", ".....#....."),
        "vol" to arrayOf(".....#......", "....##...#..", "###.##....#.", "#####..#..#.", "#####..#..#.", "###.##....#.", "....##...#..", ".....#......"),
        "prev" to arrayOf("#.....#....#", "#....##...##", "#...###..###", "#..####.####", "#...###..###", "#....##...##", "#.....#....#"),
        "next" to arrayOf("#....#.....#", "##...##....#", "###..###...#", "####.####..#", "###..###...#", "##...##....#", "#....#.....#"),
        "pause" to arrayOf(".###...###.", ".###...###.", ".###...###.", ".###...###.", ".###...###.", ".###...###.", ".###...###."),
        "play" to arrayOf("##.......", "####.....", "######...", "########.", "######...", "####.....", "##......."),
        "send" to arrayOf("#.........", "###.......", ".#####....", ".#######..", ".#########", ".#######..", ".#####....", "###.......", "#........."),
        "heart" to arrayOf(".##...##.", "####.####", "#########", "#########", ".#######.", "..#####..", "...###...", "....#...."),
        "star" to arrayOf("..#..", "..#..", "#####", ".###.", ".#.#."),
        "z" to arrayOf("#####", "...#.", "..#..", ".#...", "#####"),
        "up" to arrayOf("....##....", "...####...", "..##..##..", ".##....##.", "##......##"),
        "globe" to arrayOf("...####...", ".##.##.##.", "#..#..#..#", "##########", "#..#..#..#", "##########", "#..#..#..#", ".##.##.##.", "...####..."),
        "calc" to arrayOf("##########", "#........#", "#.######.#", "#........#", "#.#.#.#..#", "#........#", "#.#.#.#..#", "#........#", "##########"),
        "timer" to arrayOf("...####...", ".....#....", "..######..", ".#......#.", "#....#...#", "#....#...#", "#...#....#", ".#......#.", "..######.."),
        "island" to arrayOf("....##.....", "..######...", ".##.##.##..", ".....#.....", ".....#.....", "....###....", "..#######..", "###########"),
        "flash" to arrayOf("..######..", "..######..", "...####...", "...####...", "...#..#...", "...####...", "...####...", "...####..."),
    )

    fun of(name: String, color: Int): Drawable = PixelDrawable(ICONS[name] ?: ICONS.getValue("star"), color)

    /** Ícone de cada atalho (com variações conforme o estado). */
    fun forTile(id: String, svc: IslandService): String = when (id) {
        "lanterna" -> "flash"
        "wifi" -> "wifi"
        "internet" -> "globe"
        "bluetooth" -> "bt"
        "nao_perturbe" -> "moon"
        "rotacao" -> if (svc.isTileActive("rotacao")) "rot" else "lock"
        "som" -> when (svc.ringerMode()) {
            android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            android.media.AudioManager.RINGER_MODE_SILENT -> "bell_off"
            else -> "bell"
        }
        "volume" -> "vol"
        "camera" -> "cam"
        "calculadora" -> "calc"
        "timer" -> "timer"
        "ia" -> "spark"
        "ajustes" -> "gear"
        "ilha" -> "island"
        else -> "star"
    }
}

class PixelDrawable(private val rows: Array<String>, color: Int) : Drawable() {
    private val paint = Paint().apply { this.color = color; isAntiAlias = false }
    private val w = rows.maxOf { it.length }
    private val h = rows.size

    override fun getIntrinsicWidth() = w * 3
    override fun getIntrinsicHeight() = h * 3

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cell = minOf(b.width().toFloat() / w, b.height().toFloat() / h)
        val ox = b.left + (b.width() - cell * w) / 2f
        val oy = b.top + (b.height() - cell * h) / 2f
        for (y in 0 until h) {
            val row = rows[y]
            for (x in row.indices) {
                if (row[x] == '#') {
                    val l = ox + x * cell
                    val t = oy + y * cell
                    canvas.drawRect(l, t, l + cell + 0.5f, t + cell + 0.5f, paint)
                }
            }
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// =====================================================================
// Fundos: botão com "sombrinha" embaixo e cartão com contorno
// =====================================================================
object Shapes {
    fun rounded(fill: Int, radius: Float, stroke: Int = 0, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
            if (strokePx > 0 && stroke != 0) setStroke(strokePx, stroke)
        }

    fun oval(fill: Int, stroke: Int = 0, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokePx > 0 && stroke != 0) setStroke(strokePx, stroke)
        }

    /** Botão com sombrinha de [shadowPx] embaixo (estilo do tema Nuvem). */
    fun button(fill: Int, radius: Float, stroke: Int, strokePx: Int, shadow: Int, shadowPx: Int): Drawable {
        if (shadow == 0 || shadowPx <= 0) return rounded(fill, radius, stroke, strokePx)
        val ld = LayerDrawable(arrayOf(rounded(shadow, radius), rounded(fill, radius, stroke, strokePx)))
        ld.setLayerInset(0, 0, shadowPx, 0, 0)
        ld.setLayerInset(1, 0, 0, 0, shadowPx)
        return ld
    }

    fun circleButton(fill: Int, stroke: Int, strokePx: Int, shadow: Int, shadowPx: Int): Drawable {
        if (shadow == 0 || shadowPx <= 0) return oval(fill, stroke, strokePx)
        val ld = LayerDrawable(arrayOf(oval(shadow), oval(fill, stroke, strokePx)))
        ld.setLayerInset(0, 0, shadowPx, 0, 0)
        ld.setLayerInset(1, 0, 0, 0, shadowPx)
        return ld
    }
}

// =====================================================================
// Barra listrada (brilho/volume) — arraste na horizontal
// =====================================================================
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PixelSlider(
    ctx: Context,
    private val maxValue: Int,
    start: Int,
    private val pal: Palette,
    private val onChange: (Int) -> Unit,
) : View(ctx) {
    private var value = start.coerceIn(0, maxValue.coerceAtLeast(1))
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2f); color = if (pal.line != 0) pal.line else pal.soft }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (pal.cute) Color.WHITE else Ui.withAlpha(pal.text, 0x22) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clip = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val s = context.dpf(6f)
        fill.shader = if (pal.cute) {
            LinearGradient(0f, 0f, s, s, intArrayOf(pal.accent, pal.accent, Palette.mix(pal.accent, Color.WHITE, 0.25f), Palette.mix(pal.accent, Color.WHITE, 0.25f)),
                floatArrayOf(0f, 0.5f, 0.5f, 1f), Shader.TileMode.REPEAT)
        } else null
        if (!pal.cute) fill.color = pal.accent
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val th = context.dpf(12f)
        val top = (height - th) / 2f
        rect.set(line.strokeWidth, top, width - line.strokeWidth, top + th)
        val r = th / 2f
        canvas.drawRoundRect(rect, r, r, track)
        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        val frac = value.toFloat() / maxValue.coerceAtLeast(1)
        canvas.drawRect(rect.left, rect.top, rect.left + rect.width() * frac, rect.bottom, fill)
        canvas.restore()
        canvas.drawRoundRect(rect, r, r, line)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val nv = ((event.x / width.coerceAtLeast(1)) * maxValue).toInt().coerceIn(0, maxValue)
                if (nv != value) {
                    value = nv
                    invalidate()
                    onChange(nv)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

// =====================================================================
// Moldura que "se transforma": desenha o fundo e recorta o conteúdo
// num retângulo arredondado animável, sem mudar o tamanho da janela a
// cada quadro (é isso que deixa a abertura fluida, sem tremer).
// =====================================================================
class MorphFrame(ctx: Context) : FrameLayout(ctx) {
    val shape = RectF()
    var radius = 0f
    var fillColor = Color.BLACK
        set(v) { field = v; fillPaint.color = v; invalidate() }
    var strokeColor = 0
        set(v) { field = v; strokePaint.color = v; invalidate() }
    var strokeWidthPx = 0f
        set(v) { field = v; strokePaint.strokeWidth = v; invalidate() }
    /** Quando true, a forma acompanha o tamanho da própria view. */
    var followBounds = true

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    init {
        setWillNotDraw(false)
        clipChildren = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (followBounds) shape.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    fun setShape(l: Float, t: Float, r: Float, b: Float, rad: Float) {
        shape.set(l, t, r, b)
        radius = rad
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val rad = radius.coerceAtMost(minOf(shape.width(), shape.height()) / 2f).coerceAtLeast(0f)
        canvas.drawRoundRect(shape, rad, rad, fillPaint)
        path.reset()
        path.addRoundRect(shape, rad, rad, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        super.dispatchDraw(canvas)
        canvas.restore()
        if (strokeWidthPx > 0f && strokeColor != 0) {
            val half = strokeWidthPx / 2f
            val inner = RectF(shape.left + half, shape.top + half, shape.right - half, shape.bottom - half)
            val r2 = (rad - half).coerceAtLeast(0f)
            canvas.drawRoundRect(inner, r2, r2, strokePaint)
        }
    }

    /** Toques fora da forma visível não contam (ex.: durante a animação). */
    fun shapeContains(x: Float, y: Float) = shape.contains(x, y)
}

/** Vários ícones pequenos de "z" para o sono. */
fun zzzDrawable(color: Int): Drawable = PixelDrawable(PixelIcons.ICONS.getValue("z"), color)

/** Utilitário para medir sem bounds. */
fun Drawable.boundsTo(r: Rect) { bounds = r }

// =====================================================================
// Barras de som em pixel (sobem e descem com o áudio)
// =====================================================================
class SoundBars(ctx: Context, private val source: () -> FloatArray, color: Int) : View(ctx) {
    private val paint = Paint().apply { this.color = color; isAntiAlias = false }
    private val shown = FloatArray(5)
    private val ticker = object : Runnable {
        override fun run() {
            val t = source()
            for (i in shown.indices) shown[i] += ((t.getOrElse(i) { 0f }) - shown[i]) * 0.55f
            invalidate()
            if (isAttachedToWindow && visibility == VISIBLE) postDelayed(this, 70)
        }
    }

    fun setColor(c: Int) {
        paint.color = c
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(ticker)
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        removeCallbacks(ticker)
        if (visibility == VISIBLE && isAttachedToWindow) post(ticker)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val blocks = 6
        // cabe sempre dentro da view: (blocos-1) passos de 2 células + o bloco de cima (1,4)
        val cell = height.toFloat() / ((blocks - 1) * 2 + 1.4f)
        val bw = width.toFloat() / (shown.size * 2 - 1)
        for (i in shown.indices) {
            val n = 1 + (shown[i].coerceIn(0f, 1f) * (blocks - 1)).toInt()
            val left = i * bw * 2
            for (b in 0 until n) {
                val bottom = height - b * cell * 2
                canvas.drawRect(left, bottom - cell * 1.4f, left + bw, bottom, paint)
            }
        }
    }
}
