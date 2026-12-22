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
    private val pages = listOf("Home", "Designer", "Training", "Inference", "Performance")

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
                text("Mobile Neural Network Lab", 20f)
                text("Architecture: ${config.architecture} · width ${config.width} · depth ${config.depth}")
                text("Saved model: ${if (modelFile.exists()) "yes" else "no"}\nONNX model: ${if (onnxFile.exists()) "yes" else "no"}")
                text(deviceSummary())
                button("Design a network") { show(1) }
                button("Train on this device") { show(2) }
            }
            1 -> designer()
            2 -> training()
            3 -> inference()
            4 -> performance()
        }
    }

    private fun designer() {
        text("Choose a small trainable classifier.")
        val types = Spinner(this).apply {
            adapter = ArrayAdapter(this@LabActivity, android.R.layout.simple_spinner_dropdown_item, Architecture.entries.map { it.name })
            setSelection(config.architecture.ordinal)
            body.addView(this)
        }
        val width = field("Width (4–16)", config.width.toString())
        val depth = field("Depth (1–3)", config.depth.toString())
        width.inputType = 2; depth.inputType = 2
        val preview = text("")
        val diagram = LayerDiagram(this).apply { body.addView(this, -1, dp(120)) }
        fun update() {
            val arch = Architecture.entries[types.selectedItemPosition]
            preview.text = when (arch) {
                Architecture.MLP -> "4 features → dense layers → 2 classes"
                Architecture.CNN -> "4×4 image → 2×2 convolution → dense → 2 classes"
                Architecture.TRANSFORMER -> "4 tokens → attention + feed forward → pooling → 2 classes"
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
        button("Create network") {
            if (busy) { status.text = "Stop training first."; return@button }
            val w = width.text.toString().toIntOrNull()
            val d = depth.text.toString().toIntOrNull()
            if (w == null || w !in 4..16 || d == null || d !in 1..3) {
                status.text = "Width must be 4–16 and depth 1–3."; return@button
            }
            config = LabConfig(Architecture.entries[types.selectedItemPosition], w, d)
            model = LabModel(config).also { it.forward(FloatArray(if (config.architecture == Architecture.CNN) 16 else 4)); it.save(modelFile) }
            history.clear()
            status.text = "Network created and saved."
        }
    }

    private fun training() {
        text("Train the current network on synthetic examples or import CSV. Each row contains features followed by a class (0 or 1).")
        text("Expected features: ${if (config.architecture == Architecture.CNN) 16 else 4}, values 0–1.")
        button("Import CSV") { pick(10, "text/*") }
        button("Use synthetic data") {
            getSharedPreferences("lab", MODE_PRIVATE).edit().putBoolean("csv", false).apply()
            Toast.makeText(this, "Synthetic data selected", Toast.LENGTH_SHORT).show()
        }
        val epochs = field("Epochs (1–20)", "5").apply { inputType = 2 }
        val optimizer = Spinner(this).apply {
            adapter = ArrayAdapter(this@LabActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Adam", "SGD"))
            body.addView(this)
        }
        val status = text(if (busy) "Training in progress" else "Ready")
        val chart = LabChart(this).apply { values = history.map { it.loss }.toFloatArray(); body.addView(this, -1, dp(140)) }
        button("Start training") {
            if (busy) { status.text = "Training already running."; return@button }
            val n = epochs.text.toString().toIntOrNull()
            if (n == null || n !in 1..20) { status.text = "Enter 1–20 epochs."; return@button }
            val current = model ?: LabModel(config)
            val samples = runCatching { loadData(current.config.architecture) }.getOrElse {
                status.text = it.message ?: "Invalid dataset"; return@button
            }
            val split = (samples.size * 0.8).toInt().coerceIn(1, samples.size - 1)
            val adam = optimizer.selectedItemPosition == 0
            busy = true; stop.set(false); history.clear()
            status.text = "Training…"
            worker.execute {
                val result = runCatching {
                    current.train(samples.take(split), samples.drop(split), n, adam, { epoch ->
                        runOnUiThread {
                            history.add(epoch)
                            status.text = "Epoch ${history.size}/$n · validation loss ${fmt(epoch.loss)} · accuracy ${(epoch.accuracy * 100).toInt()}%"
                            chart.values = history.map { it.loss }.toFloatArray(); chart.invalidate()
                        }
                    }, { stop.get() })
                    current.forward(samples.first().input)
                    current.save(modelFile)
                }
                runOnUiThread {
                    busy = false
                    if (result.isSuccess) { model = current; status.append(if (stop.get()) "\nStopped and saved." else "\nSaved.") }
                    else status.text = result.exceptionOrNull()?.message ?: "Training failed"
                }
            }
        }
        button("Stop training") { stop.set(true) }
    }

    private fun loadData(arch: Architecture): List<Example> {
        if (!getSharedPreferences("lab", MODE_PRIVATE).getBoolean("csv", false)) return LabData.synthetic(arch, 160)
        val size = if (arch == Architecture.CNN) 16 else 4
        val rows = csvFile.useLines { lines -> lines.filter { it.isNotBlank() }.take(2001).map { line ->
            val parts = line.split(",").map { it.trim() }
            require(parts.size == size + 1) { "CSV needs ${size + 1} columns" }
            val input = FloatArray(size) { parts[it].toFloat().also { v -> require(v in 0f..1f) } }
            val label = parts.last().toInt()
            require(label in 0..1)
            Example(input, label)
        }.toList() }
        require(rows.size in 2..2000) { "CSV needs 2–2000 rows" }
        return rows.shuffled(kotlin.random.Random(42))
    }

    private fun inference() {
        val size = if (config.architecture == Architecture.CNN) 16 else 4
        text("Enter $size comma separated values from 0 to 1.")
        val input = field("Input", List(size) { if (it == 0) "1" else "0" }.joinToString(","))
        val status = text("Run the current network.")
        val heat = LabChart(this).apply { body.addView(this, -1, dp(120)) }
        val gpu = CheckBox(this).apply { text = "Use GPU for matrix operations"; body.addView(this) }
        button("Predict and show activations") {
            if (busy) { status.text = "Stop training first."; return@button }
            val parsed = runCatching {
                val values = input.text.toString().split(",").map { it.trim().toFloat() }.toFloatArray()
                require(values.size == size && values.all { it in 0f..1f }) { "Expected $size values in 0–1" }
                values
            }.getOrElse { status.text = it.message; return@button }
            val current = model ?: LabModel(config).also { model = it }
            val useGpu = gpu.isChecked
            status.text = "Running…"
            worker.execute {
                val prediction = try {
                    NativeMath.useGpu.set(useGpu)
                    runCatching { current.predict(parsed) }
                } finally { NativeMath.useGpu.remove() }
                runOnUiThread {
                    prediction.onSuccess {
                        status.text = "Class 0: ${fmt(it.scores[0])}\nClass 1: ${fmt(it.scores[1])}\nFirst layer activations or attention"
                        heat.values = it.activations; heat.invalidate()
                    }.onFailure { status.text = it.message }
                }
            }
        }
        text("ONNX models with one float32 tensor input are supported. Dynamic dimensions use 1.")
        button("Import ONNX") { pick(11, "*/*") }
        val onnxInput = field("Optional comma separated floats", "")
        val onnxStatus = text(if (onnxFile.exists()) "Model imported." else "No ONNX model.")
        fun runOnnx(nnapi: Boolean) {
            if (!onnxFile.exists()) { onnxStatus.text = "Import a model first."; return }
            val raw = onnxInput.text.toString()
            val values = runCatching { if (raw.isBlank()) null else raw.split(",").map { it.trim().toFloat() }.toFloatArray() }
                .getOrElse { onnxStatus.text = "Invalid input."; return }
            onnxStatus.text = "Running…"
            worker.execute {
                val report = runCatching { OnnxRunner.run(onnxFile, nnapi, values) }
                runOnUiThread { onnxStatus.text = report.fold(
                    { "${it.description}\n${fmt(it.milliseconds.toFloat())} ms\n${it.output}" },
                    { it.message ?: "ONNX execution failed" }) }
            }
        }
        button("Run ONNX on CPU") { runOnnx(false) }
        button("Run ONNX with NNAPI") { runOnnx(true) }
    }

    private fun performance() {
        text(deviceSummary())
        text("Matrix multiplication benchmark includes GPU setup and data transfer. NNAPI is available through ONNX inference when supported.")
        val status = text("Ready")
        button("Benchmark CPU and GPU") {
            status.text = "Benchmarking…"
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
                    "CPU ${fmt(cpuMs.toFloat())} ms\n" + if (gpu == null) "GPU compute unavailable" else
                        "GPU ${fmt(gpuMs.toFloat())} ms\nMax difference ${fmt(cpu.indices.maxOf { kotlin.math.abs(cpu[it] - gpu[it]) })}"
                }
                runOnUiThread { status.text = report.getOrElse { it.message ?: "Benchmark failed" } }
            }
        }
        button("Refresh device readings") { show(4) }
    }

    private fun deviceSummary(): String {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val voltage = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val current = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val power = if (current != Int.MIN_VALUE && voltage > 0) fmt(kotlin.math.abs(current.toDouble()) * voltage / 1e9) + " W" else "Unavailable"
        val thermal = if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).currentThermalStatus.toString() else "Unavailable"
        val memory = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576
        return "${Build.MODEL} · ${Build.SUPPORTED_ABIS.first()}\nHeap: $memory MB\nBattery temperature: ${if (temp == Int.MIN_VALUE) "Unavailable" else "${temp / 10f} °C"}\nThermal status: $thermal\nBattery power estimate: $power"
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
                        require(total <= 100L * 1024 * 1024) { "File exceeds 100 MB" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            temp.copyTo(target, overwrite = true)
            temp.delete()
            if (requestCode == 10) getSharedPreferences("lab", MODE_PRIVATE).edit().putBoolean("csv", true).apply()
        }
        Toast.makeText(this, result.fold({ "Imported" }, { it.message ?: "Import failed" }), Toast.LENGTH_LONG).show()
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
