package com.kadu.ilha

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

private const val WRAP_S = -2
private const val MATCH_S = -1

@Suppress("DEPRECATION")
class SettingsActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var content: LinearLayout
    private lateinit var tilesBox: LinearLayout
    private val refreshers = ArrayList<() -> Unit>()
    private val accentUi = Color.parseColor("#3D8BFF")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        prefs = Config.prefs(this)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.setPadding(dp(20), dp(16), dp(20), dp(48))
        scroll.addView(content)
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                insets
            }
        } else {
            scroll.fitsSystemWindows = true
        }
        setContentView(scroll)
        build()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshers.forEach { it() }
        // se a ilha deveria estar ligada mas o sistema a fechou, religa
        if (prefs.getBoolean(K.ENABLED, false) && !IslandService.running && Settings.canDrawOverlays(this)) {
            try { IslandService.start(this) } catch (e: Exception) { }
        }
    }

    // ================================================================ tela

    private fun build() {
        content.addView(TextView(this).apply {
            text = "🏝️ Ilha"
            textSize = 32f
            typeface = PixelFont.get(this@SettingsActivity, true)
        })
        note(
            "Sua dynamic island com central de controle e assistente de IA. " +
                "Toque na ilha para abrir, deslize para baixo para abrir, toque e segure para vir aqui."
        )

        // ---- liga/desliga
        val master = Switch(this).apply {
            text = "Ilha ativa"
            textSize = 20f
            typeface = PixelFont.get(this@SettingsActivity, true)
            setPadding(0, dp(14), 0, dp(14))
        }
        lateinit var syncMaster: () -> Unit
        val listener = CompoundButton.OnCheckedChangeListener { _, checked ->
            if (checked) {
                if (!Settings.canDrawOverlays(this)) {
                    toast("Primeiro permita \"Sobrepor outros apps\"")
                    openOverlaySettings()
                    syncMaster()
                } else {
                    prefs.edit().putBoolean(K.ENABLED, true).apply()
                    try { IslandService.start(this) } catch (e: Exception) { toast("Erro: ${e.message}") }
                }
            } else {
                prefs.edit().putBoolean(K.ENABLED, false).apply()
                IslandService.stop(this)
            }
        }
        syncMaster = {
            master.setOnCheckedChangeListener(null)
            master.isChecked = prefs.getBoolean(K.ENABLED, false) && Settings.canDrawOverlays(this)
            master.setOnCheckedChangeListener(listener)
        }
        syncMaster()
        refreshers.add(syncMaster)
        content.addView(master, LinearLayout.LayoutParams(MATCH_S, WRAP_S))

        // ---- permissões
        section("Permissões")
        perm("Sobrepor outros apps", "Obrigatória: é o que desenha a ilha na tela.",
            { Settings.canDrawOverlays(this) }) { openOverlaySettings() }
        if (BuildConfig.NOTIFICATIONS) {
            perm("Acesso às notificações", "Pop-ups de notificação e controle de música.",
                { listenerEnabled() }) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        if (BuildConfig.NOTIFICATIONS) {
            perm("Ficar por cima da barra de status", "Acessibilidade → Apps instalados → Ilha. Deixa a ilha no topo de verdade e com toque fácil.",
                { IslandA11yService.instance != null || a11yEnabled() }) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        if (BuildConfig.NOTIFICATIONS) {
            perm("Barras de som", "Deixa as barrinhas da ilha seguirem o som do vídeo/música. Não grava nada.",
                { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            }
        }
        perm("Bateria sem restrições", "Impede a Samsung de fechar a ilha em segundo plano.",
            { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }) { requestBattery() }
        perm("Alterar configurações do sistema", "Controle de brilho e rotação.",
            { Settings.System.canWrite(this) }) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }
        perm("Acesso ao Não perturbe", "Botões Não perturbe e Silencioso.",
            { getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        if (!BuildConfig.NOTIFICATIONS) {
            note(
                "Versão Lite: sem pop-ups de notificação e sem controle de música, " +
                    "para instalar sem o bloqueio do Play Protect. Todo o resto funciona."
            )
        }
        note(
            "Se algum acesso aparecer cinza ou bloqueado (APK instalado fora da Play Store): " +
                "Configurações → Apps → Ilha → ⋮ no canto superior → Permitir configurações restritas.\n" +
                "Na Samsung, confira também Assistência do aparelho → Bateria → Limites de uso em segundo plano " +
                "e deixe a Ilha fora de \"Apps em suspensão\"."
        )

        // ---- tema
        section("Tema")
        choice(K.THEME, "nuvem", listOf(
            "nuvem" to "☁ Nuvem (azul-bebê com a ovelhinha em pixel art)",
            "classico" to "Clássico (cor fixa, escolha abaixo em Aparência)",
            "adaptativo" to "Adaptativo (pega a cor da tela atrás da ilha)",
        ))
        note("O adaptativo usa o modo \"Ficar por cima da barra de status\" (acessibilidade) para ver a cor do topo da tela a cada 3 segundos. Nada é guardado. Gasta um pouquinho mais de bateria.")
        switchRow("Mostrar a ovelhinha", K.MASCOT, true)
        seek("Ovelhinha fica com sono a partir de", K.NIGHT_START, 12, 23, D.NIGHT_START, "h")
        seek("E acorda às", K.NIGHT_END, 0, 11, D.NIGHT_END, "h")

        // ---- tela cheia
        section("Tela cheia")
        switchRow("Diminuir e sumir em tela cheia", K.FS_AUTOHIDE, true,
            "Em vídeos e jogos: hora e bateria, depois só a hora, depois vira bolinha e some. Toque no topo (no meio) para trazer de volta.")
        seek("Mostrar só a hora depois de", K.FS_T1, 2, 30, D.FS_T1, " s")
        seek("Sumir depois de mais", K.FS_T2, 3, 60, D.FS_T2, " s")

        // ---- pílula
        section("Pílula")
        seek("Arredondamento da pílula (0 = quadrada)", K.PILL_RADIUS, 0, 32, D.PILL_RADIUS, " dp")
        seek("Área de toque extra em volta", K.TOUCH_PAD, 0, 40, D.TOUCH_PAD, " dp")
        switchRow("Encostar a ilha no topo", K.ATTACH_TOP, false,
            "Desligado, a ilha fica flutuando. Ligado (com o modo acessibilidade), ela gruda no topo da tela.")

        // ---- aparência
        section("Aparência")
        seek("Largura da pílula", K.PILL_W, 100, 400, D.PILL_W, " dp")
        seek("Altura da pílula", K.PILL_H, 24, 64, D.PILL_H, " dp")
        seek("Largura do painel aberto", K.PANEL_W, 300, 1000, D.PANEL_W, " dp")
        seek("Distância do topo", K.OFF_Y, 0, 200, D.OFF_Y, " dp")
        seek("Posição horizontal (0 = centro)", K.OFF_X, -600, 600, D.OFF_X, " dp")
        seek("Arredondamento do painel", K.RADIUS, 0, 48, D.RADIUS, " dp")
        seek("Opacidade", K.OPACITY, 30, 100, D.OPACITY, "%")
        switchRow("Ficar abaixo da barra de status", K.BELOW_SB, true,
            "Desligado, a ilha fica sobre a barra de status (pode ficar difícil de tocar).")
        colors("Cor da ilha", K.BG, Config.DEFAULT_BG,
            listOf("#000000", "#1C1C1E", "#0B1A3A", "#2A1450", "#0F2A1E", "#3A0E1A", "#F2F2F7"))
        colors("Cor de destaque", K.ACCENT, Config.DEFAULT_ACCENT,
            listOf("#3D8BFF", "#34C759", "#FF9F0A", "#FF375F", "#BF5AF2", "#FFD60A", "#64D2FF"))

        // ---- conteúdo
        section("O que mostrar")
        switchRow("Relógio na pílula", K.SHOW_CLOCK, true)
        switchRow("Bateria na pílula", K.SHOW_BATTERY, true)
        if (BuildConfig.NOTIFICATIONS) {
            switchRow("Música tocando (pílula e painel)", K.SHOW_MEDIA, true)
            switchRow("Pop-up quando chega notificação", K.SHOW_POPUP, true)
            switchRow("Lista de notificações no painel", K.SHOW_NOTIF_LIST, true)
        }
        switchRow("Barras de brilho e volume", K.SHOW_SLIDERS, true)
        switchRow("Assistente de IA no painel", K.SHOW_AI, true)
        switchRow("Vibrar ao tocar", K.HAPTICS, true)

        // ---- atalhos
        section("Atalhos da central de controle")
        seek("Colunas", K.COLUMNS, 3, 6, D.COLUMNS, "")
        note("Marque os atalhos que quer ver e use ▲ ▼ para mudar a ordem.")
        tilesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(tilesBox)
        renderTiles()

        // ---- IA
        section("Assistente de IA (grátis)")
        note(
            "Usa a chave gratuita do Google AI Studio (Gemini). Com \"Pesquisar na web\" ligado, " +
                "o Gemini busca no Google e mostra as fontes. A chave fica só no seu tablet. " +
                "Evite mandar dados pessoais: planos gratuitos podem usar as conversas para treino."
        )
        linkButton("🔑 Pegar chave grátis do Gemini", "https://aistudio.google.com/apikey")
        field("Chave da API do Gemini", K.AI_GEMINI_KEY, "", secret = true)
        field("Modelo do Gemini", K.AI_GEMINI_MODEL, Config.DEFAULT_MODEL)
        switchRow("Pesquisar na web (Google)", K.AI_WEB_SEARCH, true)
        field("Personalidade do assistente", K.AI_PERSONA, Config.DEFAULT_PERSONA, multiline = true)

        content.addView(TextView(this).apply {
            text = "Reserva (opcional)"
            textSize = 16f
            typeface = PixelFont.get(this@SettingsActivity, true)
            setPadding(0, dp(18), 0, 0)
        })
        note(
            "Se o Gemini falhar ou bater o limite, a Ilha usa este provedor compatível com OpenAI.\n" +
                "Groq: https://api.groq.com/openai/v1\nOpenRouter: https://openrouter.ai/api/v1"
        )
        linkButton("🔑 Pegar chave grátis da Groq", "https://console.groq.com/keys")
        field("Endereço (base URL)", K.AI_FB_URL, Config.DEFAULT_FB_URL)
        field("Chave da API", K.AI_FB_KEY, "", secret = true)
        field("Modelo", K.AI_FB_MODEL, Config.DEFAULT_FB_MODEL)

        // ---- sistema
        section("Sistema")
        switchRow("Ligar junto com o tablet", K.START_ON_BOOT, true)
        button("Testar pop-up de notificação") {
            if (!IslandService.running) {
                toast("Ative a ilha primeiro")
            } else {
                val now = System.currentTimeMillis()
                IslandBus.post(NotifInfo("teste-$now", packageName, "Ilha", "Tudo funcionando!",
                    "É assim que as notificações aparecem ✨", null, now))
            }
        }
        button("Restaurar aparência e atalhos padrão") {
            val e = prefs.edit()
            K.VISUAL.forEach { e.remove(it) }
            e.apply()
            recreate()
        }
    }

    // ================================================================ componentes

    private fun section(title: String) {
        content.addView(TextView(this).apply {
            text = title.uppercase()
            textSize = 13f
            typeface = PixelFont.get(this@SettingsActivity, true)
            setTextColor(accentUi)
            letterSpacing = 0.08f
            setPadding(0, dp(28), 0, dp(6))
        })
    }

    private fun choice(key: String, def: String, options: List<Pair<String, String>>) {
        val group = android.widget.RadioGroup(this)
        val cur = prefs.getString(key, def) ?: def
        options.forEachIndexed { i, (value, label) ->
            val rb = android.widget.RadioButton(this).apply {
                id = 1000 + i
                text = label
                textSize = 15f
                isChecked = value == cur
                setPadding(0, dp(6), 0, dp(6))
            }
            group.addView(rb)
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val idx = checkedId - 1000
            if (idx in options.indices) prefs.edit().putString(key, options[idx].first).apply()
        }
        content.addView(group, LinearLayout.LayoutParams(MATCH_S, WRAP_S))
    }

    private fun note(text: String) {
        content.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(4), 0, dp(6))
        })
    }

    private fun perm(title: String, desc: String, check: () -> Boolean, onOpen: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val status = TextView(this).apply { textSize = 20f }
        row.addView(status, LinearLayout.LayoutParams(dp(36), WRAP_S))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f
        })
        texts.addView(TextView(this).apply {
            text = desc
            textSize = 13f
            alpha = 0.65f
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_S, 1f))
        val btn = Button(this).apply {
            setOnClickListener {
                try { onOpen() } catch (e: Exception) { toast("Não consegui abrir essa tela") }
            }
        }
        row.addView(btn)
        content.addView(row)

        val refresh: () -> Unit = {
            val ok = try { check() } catch (e: Exception) { false }
            status.text = if (ok) "✅" else "⚠️"
            btn.text = if (ok) "Ver" else "Permitir"
        }
        refresh()
        refreshers.add(refresh)
    }

    private fun seek(label: String, key: String, lo: Int, hi: Int, def: Int, unit: String) {
        val title = TextView(this).apply {
            textSize = 15f
            setPadding(0, dp(10), 0, 0)
        }
        val sb = SeekBar(this)
        sb.max = hi
        sb.min = lo
        sb.progress = prefs.getInt(key, def).coerceIn(lo, hi)
        title.text = "$label: ${sb.progress}$unit"
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                title.text = "$label: $progress$unit"
                if (fromUser) prefs.edit().putInt(key, progress).apply()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        content.addView(title)
        content.addView(sb, LinearLayout.LayoutParams(MATCH_S, WRAP_S))
    }

    private fun switchRow(label: String, key: String, def: Boolean, desc: String? = null) {
        val s = Switch(this).apply {
            text = label
            textSize = 15f
            isChecked = prefs.getBoolean(key, def)
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(key, c).apply() }
        }
        content.addView(s, LinearLayout.LayoutParams(MATCH_S, WRAP_S))
        if (desc != null) note(desc)
    }

    private fun colors(label: String, key: String, def: Int, hexes: List<String>) {
        content.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setPadding(0, dp(14), 0, dp(8))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val hs = HorizontalScrollView(this)
        hs.addView(row)
        val options = hexes.map { Color.parseColor(it) }
        lateinit var render: () -> Unit
        render = {
            row.removeAllViews()
            val cur = prefs.getInt(key, def)
            for (c in options) {
                val selected = c == cur
                val v = View(this)
                v.background = Ui.rounded(
                    c, dp(21).toFloat(),
                    if (selected) accentUi else Color.parseColor("#55888888"),
                    if (selected) dp(4) else dp(1)
                )
                v.setOnClickListener {
                    prefs.edit().putInt(key, c).apply()
                    render()
                }
                row.addView(v, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
            }
        }
        render()
        content.addView(hs)
    }

    private fun field(label: String, key: String, def: String, secret: Boolean = false, multiline: Boolean = false) {
        content.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setPadding(0, dp(12), 0, 0)
        })
        val et = EditText(this).apply {
            setText(prefs.getString(key, def) ?: def)
            when {
                secret -> {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setSingleLine(true)
                }
                multiline -> {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    minLines = 3
                }
                else -> {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    setSingleLine(true)
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString(key, s?.toString() ?: "").apply()
                }
            })
        }
        content.addView(et, LinearLayout.LayoutParams(MATCH_S, WRAP_S))
    }

    private fun button(label: String, onClick: () -> Unit) {
        content.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(MATCH_S, WRAP_S).apply { topMargin = dp(8) })
    }

    private fun linkButton(label: String, url: String) {
        button(label) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                toast("Abra no navegador: $url")
            }
        }
    }

    // ================================================================ editor de atalhos

    private fun tileOrder(): MutableList<String> {
        val saved = prefs.getString(K.TILE_ORDER, null)
            ?.split(',')?.map { it.trim() }?.filter { Tiles.byId(it) != null }
            ?: Config.load(this).tiles
        val out = saved.toMutableList()
        Tiles.ALL.forEach { if (it.id !in out) out.add(it.id) }
        return out
    }

    private fun saveTiles(order: List<String>, enabled: Set<String>) {
        prefs.edit()
            .putString(K.TILE_ORDER, order.joinToString(","))
            .putString(K.TILES, order.filter { it in enabled }.joinToString(","))
            .apply()
    }

    private fun renderTiles() {
        tilesBox.removeAllViews()
        val order = tileOrder()
        val enabled = Config.load(this).tiles.toMutableSet()
        order.forEachIndexed { i, id ->
            val t = Tiles.byId(id) ?: return@forEachIndexed
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val cb = CheckBox(this).apply {
                text = "${t.emoji}  ${t.label}"
                textSize = 15f
                isChecked = id in enabled
                setOnCheckedChangeListener { _, c ->
                    if (c) enabled.add(id) else enabled.remove(id)
                    saveTiles(order, enabled)
                }
            }
            row.addView(cb, LinearLayout.LayoutParams(0, WRAP_S, 1f))
            row.addView(arrow("▲", i > 0) {
                java.util.Collections.swap(order, i, i - 1)
                saveTiles(order, enabled)
                renderTiles()
            })
            row.addView(arrow("▼", i < order.size - 1) {
                java.util.Collections.swap(order, i, i + 1)
                saveTiles(order, enabled)
                renderTiles()
            })
            tilesBox.addView(row)
        }
    }

    private fun arrow(label: String, active: Boolean, onClick: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            alpha = if (active) 0.9f else 0.2f
            setPadding(dp(14), dp(8), dp(14), dp(8))
            if (active) setOnClickListener { onClick() }
        }

    // ================================================================ utilidades

    private fun a11yEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return flat.contains("$packageName/")
    }

    private fun listenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(packageName)
    }

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun requestBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
