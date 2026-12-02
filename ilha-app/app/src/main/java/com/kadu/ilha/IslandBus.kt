package com.kadu.ilha

import android.app.PendingIntent

data class NotifInfo(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val intent: PendingIntent?,
    val time: Long,
)

/** Ponte simples (tudo na thread principal) entre o leitor de notificações e a ilha. */
object IslandBus {
    val notifs = ArrayList<NotifInfo>()
    var onPosted: ((NotifInfo) -> Unit)? = null
    var onChanged: (() -> Unit)? = null
    var onListenerConnected: (() -> Unit)? = null

    fun post(n: NotifInfo) {
        val prev = notifs.firstOrNull { it.key == n.key }
        val isNew = prev == null || prev.title != n.title || prev.text != n.text
        notifs.removeAll { it.key == n.key }
        notifs.add(0, n)
        while (notifs.size > 20) notifs.removeAt(notifs.size - 1)
        if (isNew) onPosted?.invoke(n)
        onChanged?.invoke()
    }

    fun remove(key: String) {
        if (notifs.removeAll { it.key == key }) onChanged?.invoke()
    }

    fun clear() {
        notifs.clear()
        onChanged?.invoke()
    }
}
