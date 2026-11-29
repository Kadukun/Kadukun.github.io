package com.kadu.ilha

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Cliente de IA gratuito:
 *  1) Gemini (Google AI Studio), com pesquisa no Google opcional;
 *  2) reserva compatível com OpenAI (Groq, OpenRouter...).
 * Guarda um histórico curto para o assistente lembrar da conversa.
 */
class AiClient(private val ctx: Context) {
    private val history = ArrayList<Pair<String, String>>() // "user" | "model"
    private val main = Handler(Looper.getMainLooper())

    fun clear() {
        synchronized(history) { history.clear() }
    }

    fun ask(question: String, callback: (String) -> Unit) {
        val cfg = Config.load(ctx)
        val turns = synchronized(history) {
            history.add("user" to question)
            while (history.size > 16) history.removeAt(0)
            while (history.isNotEmpty() && history[0].first != "user") history.removeAt(0)
            history.toList()
        }

        Thread {
            var answer = ""
            var ok = false
            val errors = ArrayList<String>()

            if (cfg.geminiKey.isNotBlank()) {
                try {
                    answer = gemini(cfg, turns, cfg.webSearch)
                    ok = true
                } catch (e: Exception) {
                    if (cfg.webSearch) {
                        // a cota da pesquisa pode ter acabado: tenta sem pesquisa
                        try {
                            answer = gemini(cfg, turns, false)
                            ok = true
                        } catch (e2: Exception) {
                            errors.add("Gemini: ${e2.message}")
                        }
                    } else {
                        errors.add("Gemini: ${e.message}")
                    }
                }
            }

            if (!ok && cfg.fbKey.isNotBlank()) {
                try {
                    answer = openAi(cfg, turns)
                    ok = true
                } catch (e: Exception) {
                    errors.add("Reserva: ${e.message}")
                }
            }

            if (!ok) {
                answer = if (errors.isEmpty()) {
                    "Configure uma chave de IA gratuita nas configurações da Ilha (toque e segure na ilha)."
                } else {
                    "Não consegui responder.\n" + errors.joinToString("\n")
                }
            }

            synchronized(history) {
                if (ok) {
                    history.add("model" to answer)
                } else if (history.isNotEmpty() && history.last().first == "user") {
                    history.removeAt(history.size - 1)
                }
            }
            val finalAnswer = answer
            main.post { callback(finalAnswer) }
        }.start()
    }

    private fun systemPrompt(cfg: Config): String {
        val now = SimpleDateFormat("EEEE, dd/MM/yyyy HH:mm", Locale.forLanguageTag("pt-BR")).format(Date())
        return cfg.persona.ifBlank { Config.DEFAULT_PERSONA } +
            "\n\nVocê aparece numa pequena ilha flutuante no topo da tela de um tablet. " +
            "Responda em português do Brasil, de forma curta e direta (no máximo uns 5 parágrafos curtos), " +
            "sem tabelas e sem markdown pesado. Agora é $now."
    }

    private fun gemini(cfg: Config, turns: List<Pair<String, String>>, search: Boolean): String {
        val contents = JSONArray()
        for ((role, text) in turns) {
            contents.put(
                JSONObject().put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", text)))
            )
        }
        val body = JSONObject()
            .put("contents", contents)
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt(cfg))))
            )
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))

        val model = cfg.geminiModel.trim().ifBlank { Config.DEFAULT_MODEL }.removePrefix("models/")
        val json = post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            body,
            mapOf("x-goog-api-key" to cfg.geminiKey.trim())
        )

        val cands = json.optJSONArray("candidates")
        if (cands == null || cands.length() == 0) throw IOException("resposta vazia")
        val cand = cands.getJSONObject(0)
        val parts = cand.optJSONObject("content")?.optJSONArray("parts")
            ?: throw IOException("sem texto (${cand.optString("finishReason")})")

        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (!part.optBoolean("thought", false)) sb.append(part.optString("text"))
        }

        val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        if (chunks != null && chunks.length() > 0) {
            val titles = LinkedHashSet<String>()
            for (i in 0 until chunks.length()) {
                val t = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("title").orEmpty()
                if (t.isNotBlank()) titles.add(t)
            }
            if (titles.isNotEmpty()) sb.append("\n\nFontes: ").append(titles.take(4).joinToString(", "))
        }

        val out = sb.toString().trim()
        if (out.isEmpty()) throw IOException("resposta vazia")
        return out
    }

    private fun openAi(cfg: Config, turns: List<Pair<String, String>>): String {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt(cfg)))
        for ((role, text) in turns) {
            msgs.put(
                JSONObject().put("role", if (role == "model") "assistant" else "user").put("content", text)
            )
        }
        val body = JSONObject()
            .put("model", cfg.fbModel.trim().ifBlank { Config.DEFAULT_FB_MODEL })
            .put("messages", msgs)
        val base = cfg.fbUrl.trim().ifBlank { Config.DEFAULT_FB_URL }.trimEnd('/')
        val json = post("$base/chat/completions", body, mapOf("Authorization" to "Bearer ${cfg.fbKey.trim()}"))
        val raw = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        val text = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        if (text.isEmpty()) throw IOException("resposta vazia")
        return text
    }

    private fun post(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (e: Exception) {
                    null
                }
                val base = when (code) {
                    429 -> "limite gratuito atingido, tente daqui a pouco"
                    401, 403 -> "chave inválida ou sem permissão"
                    404 -> "modelo não encontrado — confira o nome do modelo"
                    else -> "erro $code"
                }
                val detail = if (msg.isNullOrBlank()) "" else " (${msg.take(160)})"
                throw IOException(base + detail)
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
