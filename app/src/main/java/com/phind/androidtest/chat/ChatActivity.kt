package com.phind.androidtest.chat

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object LocalChat {
    init { System.loadLibrary("neural_lab") }
    external fun open(path: String, prompt: ByteArray): Long
    external fun next(handle: Long): ByteArray?
    external fun close(handle: Long)
}

class ChatActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    private val model get() = File(filesDir, "qwen.gguf")
    private val partial get() = File(filesDir, "qwen.part")
    private val turns = ArrayList<Pair<String, String>>()
    private lateinit var transcript: TextView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var action: Button
    private lateinit var stop: Button
    private lateinit var scroll: ScrollView
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        fun label(value: String, size: Float) = TextView(this).apply { text = value; textSize = size }
        root.addView(label("本地聊天机器人", 26f))
        status = label(if (model.exists()) "模型已就绪，可离线聊天" else "首次使用需下载约 1.12 GB 的通义千问模型", 15f)
        root.addView(status)
        action = Button(this).apply { text = if (model.exists()) "清空对话" else "下载模型" }
        root.addView(action)
        transcript = label("", 17f).apply { setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(transcript) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        input = EditText(this).apply { hint = "输入消息"; maxLines = 4 }
        root.addView(input)
        val row = LinearLayout(this)
        val send = Button(this).apply { text = "发送"; tag = "send" }
        stop = Button(this).apply { text = "停止"; isEnabled = false }
        row.addView(send, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(stop, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            findViewById<View>(android.R.id.content).setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
            }
        }
        action.setOnClickListener {
            if (!running) {
                if (model.exists()) { turns.clear(); transcript.text = ""; status.text = "对话已清空" }
                else download()
            }
        }
        send.setOnClickListener {
            val message = input.text.toString().trim()
            if (!running && model.exists() && message.isNotEmpty()) {
                input.text.clear()
                generate(message)
            }
        }
        stop.setOnClickListener { cancelled.set(true) }
    }

    private fun setRunning(value: Boolean) {
        running = value
        cancelled.set(false)
        action.isEnabled = !value
        stop.isEnabled = value
    }

    private fun download() {
        setRunning(true)
        status.text = "正在下载模型…"
        worker.execute {
            val result = runCatching {
                val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    connection.inputStream.use { source ->
                        partial.outputStream().use { target ->
                            val buffer = ByteArray(1024 * 1024)
                            var total = 0L
                            var last = 0L
                            while (true) {
                                check(!cancelled.get()) { "下载已取消" }
                                val n = source.read(buffer)
                                if (n < 0) break
                                target.write(buffer, 0, n); digest.update(buffer, 0, n); total += n
                                if (total - last >= 16 * 1024 * 1024) {
                                    last = total
                                    val percent = total * 100 / MODEL_SIZE
                                    runOnUiThread { status.text = "正在下载模型 $percent%" }
                                }
                            }
                        }
                    }
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    check(hash == MODEL_HASH) { "模型校验失败，请重新下载" }
                    check(partial.renameTo(model)) { "保存模型失败" }
                } finally { connection.disconnect() }
            }
            runOnUiThread {
                setRunning(false)
                action.text = if (model.exists()) "清空对话" else "下载模型"
                status.text = result.fold({ "模型已就绪，可离线聊天" }, { it.message ?: "下载失败" })
            }
        }
    }

    private fun generate(message: String) {
        turns.add("user" to message.take(1200))
        while (turns.size > 6) turns.removeAt(0)
        val prompt = buildString {
            append("<|im_start|>system\n你是一个友好、准确的中文助手。回答简洁清楚，不确定时如实说明。<|im_end|>\n")
            for ((role, content) in turns) append("<|im_start|>$role\n$content<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
        val prefix = transcript.text.toString() + "我：$message\n助手："
        transcript.text = prefix
        setRunning(true)
        status.text = "正在加载模型并生成…"
        worker.execute {
            val output = ByteArrayOutputStream()
            val result = runCatching {
                val handle = LocalChat.open(model.absolutePath, prompt.toByteArray(Charsets.UTF_8))
                check(handle != 0L) { "模型加载失败" }
                try {
                    while (!cancelled.get()) {
                        val piece = LocalChat.next(handle) ?: break
                        output.write(piece)
                        val visible = output.toString("UTF-8").trimEnd('\uFFFD')
                        runOnUiThread {
                            transcript.text = prefix + visible
                            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                        }
                    }
                } finally { LocalChat.close(handle) }
            }
            runOnUiThread {
                val answer = output.toString("UTF-8").trim()
                if (answer.isNotEmpty()) turns.add("assistant" to answer.take(1200))
                transcript.text = prefix + answer + "\n\n"
                status.text = result.fold({ if (cancelled.get()) "已停止" else "生成完成" }, { "生成失败，请缩短对话后重试" })
                setRunning(false)
            }
        }
    }

    override fun onDestroy() {
        cancelled.set(true)
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val MODEL_URL = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf"
        private const val MODEL_HASH = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"
        private const val MODEL_SIZE = 1117320736L
    }
}
