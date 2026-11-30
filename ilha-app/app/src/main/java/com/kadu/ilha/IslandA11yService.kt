package com.kadu.ilha

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Só existe para dar à Ilha uma janela do tipo "acessibilidade", que fica
 * POR CIMA da barra de status (e recebe os toques ali). Não lê nada da tela.
 * Declarado apenas na versão "completo".
 */
class IslandA11yService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: IslandA11yService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // liga a Ilha automaticamente, a menos que você tenha desligado de propósito
        val enabled = Config.prefs(this).getBoolean(K.ENABLED, true)
        if (enabled && !IslandService.running && !IslandService.isStarting) {
            try { IslandService.start(this) } catch (e: Exception) { }
        }
        IslandService.current?.rebuildWindows()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        IslandService.current?.rebuildWindows()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
