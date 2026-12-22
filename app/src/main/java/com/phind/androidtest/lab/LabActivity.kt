package com.phind.androidtest.lab

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.*
import com.phind.androidtest.R
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LabActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val stop = AtomicBoolean(false)
    private val modelFile get() = File(filesDir, "lab-model.bin")
    private val onnxFile get() = File(filesDir, "lab-model.onnx")
    private val csvFile get() = File(filesDir, "lab-data.csv")
    private var config = LabConfig(Architecture.MLP, 8, 1)
    private var model: LabModel? = null
    private lateinit var body: LinearLayout
    private var page = 0
    private var busy = false
    private val history = ArrayList<Epoch>()
    private val pages = listOf("首页", "设计器", "训练", "推理", "性能")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = if (modelFile.exists()) runCatching { LabModel.load(modelFile) }.getOrNull() else null
        model?.let { config = it.config }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nav = LinearLayout(this)
        val scroll = HorizontalScrollView(this).apply { addView(nav) }
        root.addView(scroll)
        for ((i, title) in pages.withIndex()) {
            nav.addView(Button(this).apply { text = title; setOnClickListener { show(i) } })
        }
        val content = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, p)
        }
        content.addView(body)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        show(savedInstanceState?.getInt("page") ?: 0)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun text(value: String, size: Float = 16f): TextView = TextView(this).apply {
        text = value; textSize = size; setPadding(0, dp(6), 0, dp(6)); body.addView(this)
    }
    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; setOnClickListener { action() }; body.addView(this)
    }
    private fun field(hintText: String, initial: String): EditText = EditText(this).apply {
        hint = hintText; setText(initial); body.addView(this)
    }
    private fun show(index: Int) {
        page = index
        body.removeAllViews()
        text(pages[index], 26f)
        when (index) {
            0 -> {
                text("移动神经网络实验室", 20f)
                text("网络结构：${config.architecture} · 宽度 ${config.width} · 深度 ${config.depth}")
                text("已保存模型：${if (modelFile.exists()) "是" else "否"}\nONNX 模型：${if (onnxFile.exists()) "是" else "否"}")
                text(deviceSummary())
                button("设计网络") { show(1) }
                button("在手机上训练") { show(2) }
            }
            1 -> designer()
            2 -> training()
            3 -> inference()
            4 -> performance()
        }
    }

    private fun designer() {
        text("选择小型分类网络。")
        val types = Spinner(this).apply {
            adapter = ArrayAdapter(this@LabActivity, android.R.layout.simple_spinner_dropdown_item, Architecture.entries.map { it.name })
            setSelection(config.architecture.ordinal)
            body.addView(this)
        }
        val width = field("宽度（4–16）", config.width.toString())
        val depth = field("深度（1–3）", config.depth.toString())
        width.inputType = 2; depth.inputType = 2
        val preview = text("")
        val diagram = LayerDiagram(this).apply { body.addView(this, -1, dp(120)) }
        fun update() {
            val arch = Architecture.entries[types.selectedItemPosition]
            preview.text = when (arch) {
                Architecture.MLP -> "4 个特征 → 全连接层 → 2 类"
                Architecture.CNN -> "4×4 图像 → 2×2 卷积 → 全连接 → 2 类"
                Architecture.TRANSFORMER -> "4 个标记 → 注意力与前馈层 → 池化 → 2 类"
            }
            diagram.values = when (arch) {
                Architecture.MLP -> floatArrayOf(4f, config.width.toFloat(), 2f)
                Architecture.CNN -> floatArrayOf(16f, config.width.toFloat() * 9, 2f)
                Architecture.TRANSFORMER -> floatArrayOf(4f, config.width.toFloat(), config.width.toFloat(), 2f)
            }
            diagram.invalidate()
        }
        types.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = update()
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        update()
        val status = text("")
        button("创建网络") {
            if (busy) { status.text = "请先停止训练。"; return@button }
            val w = width.text.toString().toIntOrNull()
            val d = depth.text.toString().toIntOrNull()
            if (w == null || w !in 4..16 || d == null || d !in 1..3) {
                status.text = "宽度须为 4–16，深度须为 1–3。"; return@button
            }
            config = LabConfig(Architecture.entries[types.selectedItemPosition], w, d)
            model = LabModel(config).also { it.forward(FloatArray(if (config.architecture == Architecture.CNN) 16 else 4)); it.save(modelFile) }
            history.clear()
            status.text = "网络已创建并保存。"
        }
    }

    private fun training() {
        text("使用合成数据训练当前网络，或导入 CSV。每行先填特征，最后填类别 0 或 1。")
        text("特征数量：${if (config.architecture == Architecture.CNN) 16 else 4}，数值范围 0–1。")
        button("导入 CSV") { pick(10, "text/*") }
        button("使用合成数据") {
            getSharedPreferences("lab", MODE_PRIVATE).edit().putBoolean("csv", false).apply()
            Toast.makeText(this, "已选择合成数据", Toast.LENGTH_SHORT).show()
        }
        val epochs = field("轮数（1–20）", "5").apply { inputType = 2 }
        val optimizer = Spinner(this).apply {
            adapter = ArrayAdapter(this@LabActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Adam", "SGD"))
            body.addView(this)
        }
        val status = text(if (busy) "训练进行中" else "就绪")
        val chart = LabChart(this).apply { values = history.map { it.loss }.toFloatArray(); body.addView(this, -1, dp(140)) }
        button("开始训练") {
            if (busy) { status.text = "训练正在运行。"; return@button }
            val n = epochs.text.toString().toIntOrNull()
            if (n == null || n !in 1..20) { status.text = "请输入 1–20 轮。"; return@button }
            val current = model ?: LabModel(config)
            val samples = runCatching { loadData(current.config.architecture) }.getOrElse {
                status.text = it.message ?: "数据集无效"; return@button
            }
            val split = (samples.size * 0.8).toInt().coerceIn(1, samples.size - 1)
            val adam = optimizer.selectedItemPosition == 0
            busy = true; stop.set(false); history.clear()
            status.text = "正在训练…"
            worker.execute {
                val result = runCatching {
                    current.train(samples.take(split), samples.drop(split), n, adam, { epoch ->
                        runOnUiThread {
                            history.add(epoch)
                            status.text = "轮次 ${history.size}/$n · 验证损失 ${fmt(epoch.loss)} · 准确率 ${(epoch.accuracy * 100).toInt()}%"
                            chart.values = history.map { it.loss }.toFloatArray(); chart.invalidate()
                        }
                    }, { stop.get() })
                    current.forward(samples.first().input)
                    current.save(modelFile)
                }
                runOnUiThread {
                    busy = false
                    if (result.isSuccess) { model = current; status.append(if (stop.get()) "\n已停止并保存。" else "\n已保存。") }
                    else status.text = "训练失败，请检查数据。"
                }
            }
        }
        button("停止训练") { stop.set(true) }
    }

    private fun loadData(arch: Architecture): List<Example> {
        if (!getSharedPreferences("lab", MODE_PRIVATE).getBoolean("csv", false)) return LabData.synthetic(arch, 160)
        val size = if (arch == Architecture.CNN) 16 else 4
        val rows = csvFile.useLines { lines -> lines.filter { it.isNotBlank() }.take(2001).map { line ->
            val parts = line.split(",").map { it.trim() }
            require(parts.size == size + 1) { "CSV 需要 ${size + 1} 列" }
            val input = FloatArray(size) { parts[it].toFloat().also { v -> require(v in 0f..1f) } }
            val label = parts.last().toInt()
            require(label in 0..1)
            Example(input, label)
        }.toList() }
        require(rows.size in 2..2000) { "CSV 需要 2–2000 行" }
        return rows.shuffled(kotlin.random.Random(42))
    }

    private fun inference() {
        val size = if (config.architecture == Architecture.CNN) 16 else 4
        text("输入 $size 个 0–1 之间的数，用逗号分隔。")
        val input = field("输入", List(size) { if (it == 0) "1" else "0" }.joinToString(","))
        val status = text("运行当前网络。")
        val heat = LabChart(this).apply { body.addView(this, -1, dp(120)) }
        val gpu = CheckBox(this).apply { text = "使用 GPU 进行矩阵计算"; body.addView(this) }
        button("预测并显示激活值") {
            if (busy) { status.text = "请先停止训练。"; return@button }
            val parsed = runCatching {
                val values = input.text.toString().split(",").map { it.trim().toFloat() }.toFloatArray()
                require(values.size == size && values.all { it in 0f..1f }) { "需要 $size 个 0–1 之间的数" }
                values
            }.getOrElse { status.text = it.message; return@button }
            val current = model ?: LabModel(config).also { model = it }
            val useGpu = gpu.isChecked
            status.text = "正在运行…"
            worker.execute {
                val prediction = try {
                    NativeMath.useGpu.set(useGpu)
                    runCatching { current.predict(parsed) }
                } finally { NativeMath.useGpu.remove() }
                runOnUiThread {
                    prediction.onSuccess {
                        status.text = "类别 0：${fmt(it.scores[0])}\n类别 1：${fmt(it.scores[1])}\n首层激活值或注意力"
                        heat.values = it.activations; heat.invalidate()
                    }.onFailure { status.text = it.message }
                }
            }
        }
        text("支持单个 float32 张量输入的 ONNX 模型。动态维度按 1 处理。")
        button("导入 ONNX") { pick(11, "*/*") }
        val onnxInput = field("可选，逗号分隔的浮点数", "")
        val onnxStatus = text(if (onnxFile.exists()) "模型已导入。" else "尚无 ONNX 模型。")
        fun runOnnx(nnapi: Boolean) {
            if (!onnxFile.exists()) { onnxStatus.text = "请先导入模型。"; return }
            val raw = onnxInput.text.toString()
            val values = runCatching { if (raw.isBlank()) null else raw.split(",").map { it.trim().toFloat() }.toFloatArray() }
                .getOrElse { onnxStatus.text = "输入无效。"; return }
            onnxStatus.text = "正在运行…"
            worker.execute {
                val report = runCatching { OnnxRunner.run(onnxFile, nnapi, values) }
                runOnUiThread { onnxStatus.text = report.fold(
                    { "${it.description}\n${fmt(it.milliseconds.toFloat())} ms\n${it.output}" },
                    { it.message ?: "ONNX 运行失败" }) }
            }
        }
        button("使用 CPU 运行 ONNX") { runOnnx(false) }
        button("使用 NNAPI 运行 ONNX") { runOnnx(true) }
    }

    private fun performance() {
        text(deviceSummary())
        text("矩阵测速包含 GPU 初始化和数据传输。设备支持时可通过 ONNX 使用 NNAPI。")
        val status = text("就绪")
        button("对比 CPU 和 GPU") {
            status.text = "正在测速…"
            worker.execute {
                val report = runCatching {
                    val n = 128
                    val a = FloatArray(n*n) { (it % 17) / 17f }
                    val b = FloatArray(n*n) { (it % 13) / 13f }
                    val start = System.nanoTime()
                    val cpu = NativeMath.multiply(a, b, n, n, n)
                    val cpuMs = (System.nanoTime() - start) / 1e6
                    val gpuStart = System.nanoTime()
                    val gpu = NativeMath.gpuMultiply(a, b, n, n, n)
                    val gpuMs = (System.nanoTime() - gpuStart) / 1e6
                    "CPU ${fmt(cpuMs.toFloat())} ms\n" + if (gpu == null) "GPU 计算不可用" else
                        "GPU ${fmt(gpuMs.toFloat())} ms\n最大误差 ${fmt(cpu.indices.maxOf { kotlin.math.abs(cpu[it] - gpu[it]) })}"
                }
                runOnUiThread { status.text = report.getOrElse { it.message ?: "测速失败" } }
            }
        }
        button("刷新设备数据") { show(4) }
    }

    private fun deviceSummary(): String {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val voltage = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val current = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val power = if (current != Int.MIN_VALUE && voltage > 0) fmt(kotlin.math.abs(current.toDouble()) * voltage / 1e9) + " W" else "不可用"
        val thermal = if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).currentThermalStatus.toString() else "不可用"
        val memory = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576
        return "${Build.MODEL} · ${Build.SUPPORTED_ABIS.first()}\n堆内存：$memory MB\n电池温度：${if (temp == Int.MIN_VALUE) "不可用" else "${temp / 10f} °C"}\n热状态：$thermal\n电池功耗估算：$power"
    }

    private fun pick(code: Int, mime: String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = mime }, code)
    }
    @Deprecated("Uses platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || requestCode !in 10..11) return
        val uri = data?.data ?: return
        val target = if (requestCode == 10) csvFile else onnxFile
        val result = runCatching {
            val temp = File(filesDir, "import.tmp")
            contentResolver.openInputStream(uri)!!.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 100L * 1024 * 1024) { "文件超过 100 MB" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            temp.copyTo(target, overwrite = true)
            temp.delete()
            if (requestCode == 10) getSharedPreferences("lab", MODE_PRIVATE).edit().putBoolean("csv", true).apply()
        }
        Toast.makeText(this, result.fold({ "已导入" }, { it.message ?: "导入失败" }), Toast.LENGTH_LONG).show()
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("page", page) }
    override fun onDestroy() { stop.set(true); worker.shutdown(); super.onDestroy() }
    private fun fmt(value: Float) = fmt(value.toDouble())
    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.3f", value)
}

class LabChart(context: android.content.Context) : View(context) {
    var values = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.isEmpty()) return
        val max = values.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-6f)
        val step = width.toFloat() / values.size
        paint.color = Color.rgb(65, 110, 190)
        for (i in values.indices) {
            val h = height * kotlin.math.abs(values[i]) / max
            canvas.drawRect(i * step, height - h, (i + 1) * step - minOf(2f, step / 4), height.toFloat(), paint)
        }
    }
}

class LayerDiagram(context: android.content.Context) : View(context) {
    var values = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.size < 2) return
        fun x(layer: Int) = width * (layer + 1f) / (values.size + 1)
        fun y(node: Int) = height * (node + 1f) / 7f
        fun count(layer: Int) = values[layer].toInt().coerceIn(2, 5)
        paint.color = Color.GRAY
        paint.strokeWidth = 1f
        for (layer in 0 until values.lastIndex) {
            for (a in 0 until count(layer)) for (b in 0 until count(layer + 1))
                canvas.drawLine(x(layer), y(a), x(layer + 1), y(b), paint)
        }
        paint.color = Color.rgb(65, 110, 190)
        for (layer in values.indices) for (node in 0 until count(layer))
            canvas.drawCircle(x(layer), y(node), 5f * resources.displayMetrics.density, paint)
    }
}
